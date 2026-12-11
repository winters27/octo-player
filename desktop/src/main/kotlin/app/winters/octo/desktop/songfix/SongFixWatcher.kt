package app.winters.octo.desktop.songfix

import app.winters.octo.songfix.SONG_FIX_MAX_POLL_TICKS
import app.winters.octo.songfix.SONG_FIX_POLL_INTERVAL_MS
import app.winters.octo.songfix.SongFixEvent
import app.winters.octo.songfix.SongFixSheetState
import app.winters.octo.songfix.SongFixSubmitKind
import app.winters.octo.songfix.SongFixTarget
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.songfix.on
import app.winters.octo.subsonic.SONG_FIX_ACTION_PUT_BACK
import app.winters.octo.subsonic.SONG_FIX_ACTION_REPLACE
import app.winters.octo.subsonic.SONG_FIX_ACTION_REQUEST_FIX
import app.winters.octo.subsonic.STREAM_VERSION_AUTO
import app.winters.octo.subsonic.StreamVersions
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.versions.StreamVersionWords
import app.winters.octo.versions.StreamVersionsEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

class SongFixSession internal constructor(
    val songId: String,
    initial: SongFixSheetState,
    private val watcher: SongFixWatcher,
) {
    internal val mutableState = MutableStateFlow(initial)
    val state: StateFlow<SongFixSheetState> = mutableState.asStateFlow()

    internal var attachedCount: Int = 0
    internal var loadJob: Job? = null
    internal var streamLoadJob: Job? = null
    internal var submitJob: Job? = null
    internal var pollJob: Job? = null
    internal var streamPickJob: Job? = null
    internal var handledDone: Boolean = false
    internal var handledManualPick: Boolean = false
    internal var canceled: Boolean = false

    fun dispatch(event: SongFixEvent): SongFixSheetState = watcher.dispatch(this, event)

    fun submit(kind: SongFixSubmitKind) = watcher.submit(this, kind)

    fun retry() = watcher.retry(this)

    fun chooseStreamVersion(
        video: String?,
        currentEntryId: String?,
        currentSongId: String?,
    ) = watcher.chooseStreamVersion(this, video, currentEntryId, currentSongId)

    fun detach() = watcher.detach(this)
}

class SongFixWatcher(
    private val scope: CoroutineScope,
    private val client: () -> SubsonicClient?,
    private val onDone: (target: SongFixTarget, done: SongFixSheetState.Done) -> Unit,
    private val onManualPick: (target: SongFixTarget, manual: SongFixSheetState.ManualPick) -> Unit,
    private val onDetachedTerminalNotice: (String) -> Unit = {},
    private val onStreamVersionPicked: (target: SongFixTarget, answer: StreamVersions) -> Unit = { _, _ -> },
    private val pollIntervalMs: Long = SONG_FIX_POLL_INTERVAL_MS,
    private val maxPollTicks: Int = SONG_FIX_MAX_POLL_TICKS,
) {
    private val lock = Any()
    private val sessions = HashMap<String, SongFixSession>()

    fun attach(target: SongFixTarget, openEvent: SongFixEvent): SongFixSession {
        val jobsToCancel = ArrayList<Job>()
        val session = synchronized(lock) {
            val existing = sessions[target.songId]
            if (existing != null && !existing.canceled && isBackgroundActiveLocked(existing)) {
                existing.attachedCount++
                val current = existing.mutableState.value
                if (current is SongFixSheetState.Working && current.shouldPoll) {
                    ensurePollingLocked(existing)
                }
                return@synchronized existing
            }
            if (existing != null) {
                collectAndClearJobsLocked(existing, jobsToCancel)
                existing.canceled = true
                sessions.remove(target.songId, existing)
            }
            val created = SongFixSession(target.songId, SongFixSheetState.Closed.on(openEvent), this)
            created.attachedCount = 1
            sessions[target.songId] = created
            when (val initial = created.mutableState.value) {
                is SongFixSheetState.Loading -> loadOptionsLocked(created, initial.target)
                is SongFixSheetState.StreamVersions -> loadStreamVersionsLocked(created, initial.target)
                else -> Unit
            }
            created
        }
        jobsToCancel.forEach { it.cancel() }
        return session
    }

    fun detach(session: SongFixSession) {
        val jobsToCancel = ArrayList<Job>()
        synchronized(lock) {
            if (session.attachedCount > 0) session.attachedCount--
            if (session.attachedCount == 0 && !isBackgroundActiveLocked(session)) {
                session.canceled = true
                collectAndClearJobsLocked(session, jobsToCancel)
                sessions.remove(session.songId, session)
            }
        }
        jobsToCancel.forEach { it.cancel() }
    }

    fun dispatch(session: SongFixSession, event: SongFixEvent): SongFixSheetState = synchronized(lock) {
        if (session.canceled) return@synchronized session.mutableState.value
        val after = updateStateLocked(session, event)
        if (after is SongFixSheetState.Working && after.shouldPoll) {
            ensurePollingLocked(session)
        }
        after
    }

    fun retry(session: SongFixSession) {
        synchronized(lock) {
            if (session.canceled) return
            val before = session.mutableState.value
            val after = updateStateLocked(session, SongFixEvent.Retry)
            if (after === before) return
            when (after) {
                is SongFixSheetState.Loading -> loadOptionsLocked(session, after.target)
                is SongFixSheetState.StreamVersions -> loadStreamVersionsLocked(session, after.target)
                else -> Unit
            }
        }
    }

    fun submit(session: SongFixSession, kind: SongFixSubmitKind) {
        val activeClient = client()
        synchronized(lock) {
            if (session.canceled) return
            if (session.submitJob?.isActive == true) return
            val before = session.mutableState.value
            val target = before.target ?: return
            val issue = when (before) {
                is SongFixSheetState.Chooser -> before.selectedIssue
                is SongFixSheetState.NotFound -> before.snapshot.issue
                is SongFixSheetState.Failed -> before.snapshot?.issue
                else -> null
            }
            val mismatch = when (before) {
                is SongFixSheetState.Chooser -> before.selectedMismatch
                is SongFixSheetState.NotFound -> before.snapshot.mismatch
                is SongFixSheetState.Failed -> before.snapshot?.mismatch
                else -> null
            }
            val note = (before as? SongFixSheetState.Chooser)?.requestNote?.trim()?.takeIf(String::isNotEmpty)
            val startEvent = when (kind) {
                SongFixSubmitKind.PutBack -> SongFixEvent.StartPutBack
                SongFixSubmitKind.Replace -> SongFixEvent.StartReplace
                SongFixSubmitKind.ManualPick -> SongFixEvent.StartManualPick
                SongFixSubmitKind.RequestFix -> SongFixEvent.StartRequestFix
            }
            val started = updateStateLocked(session, startEvent)
            if (started === before || started !is SongFixSheetState.Chooser || !started.submitting) return
            if (activeClient == null) {
                updateStateLocked(session, SongFixEvent.SubmitFailed(SongFixWords.OFFLINE))
                pruneIfIdleAndDetachedLocked(session)
                return
            }
            session.handledDone = false
            session.handledManualPick = false
            val action = when (kind) {
                SongFixSubmitKind.PutBack -> SONG_FIX_ACTION_PUT_BACK
                SongFixSubmitKind.Replace, SongFixSubmitKind.ManualPick -> SONG_FIX_ACTION_REPLACE
                SongFixSubmitKind.RequestFix -> SONG_FIX_ACTION_REQUEST_FIX
            }
            session.submitJob = scope.launch {
                val self = currentCoroutineContext()[Job]
                try {
                    val event = try {
                        val snapshot = withContext(Dispatchers.IO) {
                            activeClient.fixSong(
                                id = target.songId,
                                action = action,
                                issue = if (kind == SongFixSubmitKind.PutBack) null else issue,
                                mismatch = if (kind == SongFixSubmitKind.PutBack) null else mismatch,
                                manualPick = kind == SongFixSubmitKind.ManualPick,
                                note = if (kind == SongFixSubmitKind.RequestFix) note else null,
                            )
                        }
                        SongFixEvent.SnapshotReceived(snapshot)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SubsonicException.Unreachable) {
                        SongFixEvent.SubmitFailed(SongFixWords.SUBMIT_UNREACHABLE)
                    } catch (e: SubsonicException.NotSubsonic) {
                        SongFixEvent.SubmitFailed(SongFixWords.SUBMIT_UNREACHABLE)
                    } catch (e: SubsonicException) {
                        SongFixEvent.SubmitFailed(e.message?.takeIf(String::isNotBlank) ?: SongFixWords.SUBMIT_UNREACHABLE)
                    } catch (e: Exception) {
                        SongFixEvent.SubmitFailed(SongFixWords.SUBMIT_UNREACHABLE)
                    }
                    finishSubmit(session, self, target, event)
                } finally {
                    synchronized(lock) {
                        if (session.submitJob === self) session.submitJob = null
                        pruneIfIdleAndDetachedLocked(session)
                    }
                }
            }
        }
    }

    fun chooseStreamVersion(
        session: SongFixSession,
        video: String?,
        currentEntryId: String?,
        currentSongId: String?,
    ) {
        val activeClient = client() ?: return
        synchronized(lock) {
            if (session.canceled) return
            val before = session.mutableState.value
            val target = before.target ?: return
            val innerEvent = if (video == null) {
                StreamVersionsEvent.Undo(currentEntryId, currentSongId)
            } else {
                StreamVersionsEvent.Pick(video, currentEntryId, currentSongId)
            }
            val after = updateStateLocked(session, SongFixEvent.StreamVersions(innerEvent))
            if (after === before) return
            session.streamPickJob = scope.launch {
                val self = currentCoroutineContext()[Job]
                try {
                    val answer = try {
                        withContext(Dispatchers.IO) {
                            activeClient.setStreamVersion(target.songId, video ?: STREAM_VERSION_AUTO)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SubsonicException.Unreachable) {
                        finishStreamPick(session, self, target, StreamVersionsEvent.PickFailed(StreamVersionWords.PICK_UNREACHABLE), null)
                        return@launch
                    } catch (e: SubsonicException.NotSubsonic) {
                        finishStreamPick(session, self, target, StreamVersionsEvent.PickFailed(StreamVersionWords.PICK_UNREACHABLE), null)
                        return@launch
                    } catch (e: SubsonicException) {
                        finishStreamPick(session, self, target, StreamVersionsEvent.PickFailed(e.message ?: StreamVersionWords.PICK_UNREACHABLE), null)
                        return@launch
                    } catch (e: Exception) {
                        finishStreamPick(session, self, target, StreamVersionsEvent.PickFailed(StreamVersionWords.PICK_UNREACHABLE), null)
                        return@launch
                    }
                    finishStreamPick(session, self, target, StreamVersionsEvent.Picked(answer), answer)
                } finally {
                    synchronized(lock) {
                        if (session.streamPickJob === self) session.streamPickJob = null
                        pruneIfIdleAndDetachedLocked(session)
                    }
                }
            }
        }
    }

    fun cancelAll() {
        val jobsToCancel = ArrayList<Job>()
        synchronized(lock) {
            val all = sessions.values.toList()
            sessions.clear()
            for (session in all) {
                session.canceled = true
                session.attachedCount = 0
                collectAndClearJobsLocked(session, jobsToCancel)
                updateStateLocked(session, SongFixEvent.Close)
            }
        }
        jobsToCancel.forEach { it.cancel() }
    }

    internal fun activeSessionCount(): Int = synchronized(lock) { sessions.size }

    internal fun isPolling(songId: String): Boolean = synchronized(lock) { sessions[songId]?.pollJob?.isActive == true }

    private fun loadOptionsLocked(session: SongFixSession, target: SongFixTarget) {
        if (session.canceled) return
        val previous = session.loadJob
        val activeClient = client()
        session.loadJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                val event = if (activeClient == null) {
                    SongFixEvent.OptionsFailed(SongFixWords.OFFLINE, retryable = true)
                } else {
                    try {
                        val options = withContext(Dispatchers.IO) { activeClient.songFixOptions(target.songId) }
                        SongFixEvent.OptionsLoaded(options)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SubsonicException.Unreachable) {
                        SongFixEvent.OptionsFailed(SongFixWords.SERVER_UNREACHABLE, retryable = true)
                    } catch (e: SubsonicException.NotSubsonic) {
                        SongFixEvent.OptionsFailed(SongFixWords.SERVER_UNREACHABLE, retryable = true)
                    } catch (e: SubsonicException) {
                        SongFixEvent.OptionsFailed(e.message?.takeIf(String::isNotBlank) ?: SongFixWords.SERVER_UNREACHABLE, retryable = true)
                    } catch (e: Exception) {
                        SongFixEvent.OptionsFailed(SongFixWords.SERVER_UNREACHABLE, retryable = true)
                    }
                }
                synchronized(lock) {
                    if (session.loadJob === self) session.loadJob = null
                    if (session.canceled) return@synchronized
                    val before = session.mutableState.value
                    val after = updateStateLocked(session, event)
                    if (after is SongFixSheetState.Working && after.shouldPoll) {
                        ensurePollingLocked(session)
                    } else if (before !is SongFixSheetState.StreamVersions && after is SongFixSheetState.StreamVersions) {
                        loadStreamVersionsLocked(session, after.target)
                    }
                }
            } finally {
                synchronized(lock) {
                    if (session.loadJob === self) session.loadJob = null
                }
            }
        }
        previous?.cancel()
    }

    private fun loadStreamVersionsLocked(session: SongFixSession, target: SongFixTarget) {
        if (session.canceled) return
        val previous = session.streamLoadJob
        val activeClient = client()
        session.streamLoadJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                val event = if (activeClient == null) {
                    StreamVersionsEvent.ListFailed(null)
                } else {
                    try {
                        val answer = withContext(Dispatchers.IO) { activeClient.streamVersions(target.songId) }
                        StreamVersionsEvent.Listed(answer)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SubsonicException.Unreachable) {
                        StreamVersionsEvent.ListFailed(null)
                    } catch (e: SubsonicException.NotSubsonic) {
                        StreamVersionsEvent.ListFailed(null)
                    } catch (e: SubsonicException) {
                        StreamVersionsEvent.ListFailed(e.message ?: StreamVersionWords.SERVER_UNREACHABLE)
                    } catch (e: Exception) {
                        StreamVersionsEvent.ListFailed(null)
                    }
                }
                synchronized(lock) {
                    if (session.streamLoadJob === self) session.streamLoadJob = null
                    if (session.canceled) return@synchronized
                    updateStateLocked(session, SongFixEvent.StreamVersions(event))
                }
            } finally {
                synchronized(lock) {
                    if (session.streamLoadJob === self) session.streamLoadJob = null
                }
            }
        }
        previous?.cancel()
    }

    private fun canPollMore(state: SongFixSheetState.Working): Boolean =
        state.shouldPoll && state.pollCount < maxPollTicks

    private fun ensurePollingLocked(session: SongFixSession) {
        if (session.canceled) return
        val current = session.mutableState.value as? SongFixSheetState.Working ?: return
        if (!canPollMore(current)) return
        if (session.pollJob?.isActive == true) return
        session.pollJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                while (true) {
                    if (pollIntervalMs > 0L) delay(pollIntervalMs) else yield()
                    val toPoll = synchronized(lock) {
                        if (session.canceled) return@synchronized null
                        val active = session.mutableState.value as? SongFixSheetState.Working ?: return@synchronized null
                        if (!canPollMore(active)) return@synchronized null
                        updateStateLocked(session, SongFixEvent.PollTick) as? SongFixSheetState.Working
                    } ?: break

                    val activeClient = client()
                    val event = if (activeClient == null) {
                        SongFixEvent.PollTransientError
                    } else {
                        try {
                            val snapshot = withContext(Dispatchers.IO) {
                                activeClient.songFixStatus(
                                    fixId = toPoll.snapshot.fixId?.trim()?.takeIf(String::isNotEmpty),
                                    songId = toPoll.target.songId.takeIf(String::isNotBlank),
                                )
                            }
                            SongFixEvent.SnapshotReceived(snapshot)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            SongFixEvent.PollTransientError
                        }
                    }

                    if (!finishPollStep(session, self, toPoll.target, event)) break
                }
            } finally {
                synchronized(lock) {
                    if (session.pollJob === self) session.pollJob = null
                    pruneIfIdleAndDetachedLocked(session)
                }
            }
        }
    }

    private fun finishSubmit(
        session: SongFixSession,
        self: Job?,
        target: SongFixTarget,
        event: SongFixEvent,
    ) {
        var doneState: SongFixSheetState.Done? = null
        var manualState: SongFixSheetState.ManualPick? = null
        var detachedNotice: String? = null
        synchronized(lock) {
            if (session.submitJob === self) session.submitJob = null
            if (session.canceled) return
            val after = updateStateLocked(session, event)
            when (after) {
                is SongFixSheetState.Working -> if (after.shouldPoll) ensurePollingLocked(session)
                is SongFixSheetState.Done -> if (!session.handledDone) {
                    session.handledDone = true
                    doneState = after
                }
                is SongFixSheetState.ManualPick -> if (!session.handledManualPick) {
                    session.handledManualPick = true
                    manualState = after
                }
                is SongFixSheetState.Chooser -> if (session.attachedCount == 0 && after.errorMessage != null) {
                    detachedNotice = after.errorMessage
                }
                is SongFixSheetState.RequestSent -> if (session.attachedCount == 0) {
                    detachedNotice = SongFixWords.REQUEST_SENT_TITLE
                }
                is SongFixSheetState.NotFound -> if (session.attachedCount == 0) {
                    detachedNotice = SongFixWords.NOT_FOUND_TITLE
                }
                is SongFixSheetState.Failed -> if (session.attachedCount == 0) {
                    detachedNotice = after.message
                }
                else -> Unit
            }
            pruneIfIdleAndDetachedLocked(session)
        }
        doneState?.let { onDone(target, it) }
        manualState?.let { onManualPick(target, it) }
        detachedNotice?.let { onDetachedTerminalNotice(it) }
    }

    private fun finishPollStep(
        session: SongFixSession,
        self: Job?,
        target: SongFixTarget,
        event: SongFixEvent,
    ): Boolean {
        var doneState: SongFixSheetState.Done? = null
        var manualState: SongFixSheetState.ManualPick? = null
        var detachedNotice: String? = null
        val keepPolling = synchronized(lock) {
            if (session.canceled) return@synchronized false
            val after = updateStateLocked(session, event)
            when (after) {
                is SongFixSheetState.Done -> if (!session.handledDone) {
                    session.handledDone = true
                    doneState = after
                }
                is SongFixSheetState.ManualPick -> if (!session.handledManualPick) {
                    session.handledManualPick = true
                    manualState = after
                }
                is SongFixSheetState.NotFound -> if (session.attachedCount == 0) {
                    detachedNotice = SongFixWords.NOT_FOUND_TITLE
                }
                is SongFixSheetState.Failed -> if (session.attachedCount == 0) {
                    detachedNotice = after.message
                }
                else -> Unit
            }
            val more = after is SongFixSheetState.Working && canPollMore(after)
            if (!more) {
                if (session.pollJob === self) session.pollJob = null
                pruneIfIdleAndDetachedLocked(session)
            }
            more
        }
        doneState?.let { onDone(target, it) }
        manualState?.let { onManualPick(target, it) }
        detachedNotice?.let { onDetachedTerminalNotice(it) }
        return keepPolling
    }

    private fun finishStreamPick(
        session: SongFixSession,
        self: Job?,
        target: SongFixTarget,
        event: StreamVersionsEvent,
        answer: StreamVersions?,
    ) {
        val shouldNotify = synchronized(lock) {
            if (session.streamPickJob === self) session.streamPickJob = null
            if (session.canceled) return@synchronized false
            updateStateLocked(session, SongFixEvent.StreamVersions(event))
            pruneIfIdleAndDetachedLocked(session)
            answer != null
        }
        if (shouldNotify && answer != null) {
            onStreamVersionPicked(target, answer)
        }
    }

    private fun updateStateLocked(session: SongFixSession, event: SongFixEvent): SongFixSheetState {
        session.mutableState.update { it.on(event) }
        return session.mutableState.value
    }

    private fun isBackgroundActiveLocked(session: SongFixSession): Boolean {
        if (session.submitJob?.isActive == true) return true
        if (session.pollJob?.isActive == true) return true
        if (session.streamPickJob?.isActive == true) return true
        return when (val state = session.mutableState.value) {
            is SongFixSheetState.Working -> canPollMore(state)
            is SongFixSheetState.Chooser -> state.submitting
            else -> false
        }
    }

    private fun pruneIfIdleAndDetachedLocked(session: SongFixSession) {
        if (session.attachedCount == 0 && !isBackgroundActiveLocked(session)) {
            sessions.remove(session.songId, session)
        }
    }

    private fun collectAndClearJobsLocked(session: SongFixSession, out: MutableList<Job>) {
        session.loadJob?.let { out += it }
        session.streamLoadJob?.let { out += it }
        session.submitJob?.let { out += it }
        session.pollJob?.let { out += it }
        session.streamPickJob?.let { out += it }
        session.loadJob = null
        session.streamLoadJob = null
        session.submitJob = null
        session.pollJob = null
        session.streamPickJob = null
    }
}
