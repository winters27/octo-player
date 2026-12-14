package app.winters.octo.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.winters.octo.OctoApp
import app.winters.octo.catalog.FIND_PREFIX
import app.winters.octo.catalog.isFind
import app.winters.octo.data.FixDone
import app.winters.octo.data.LibraryFiles
import app.winters.octo.data.ServerDownloads
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.health.FixStep
import app.winters.octo.lyrics.LyricsSong
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.playback.SongFixReloader
import app.winters.octo.playback.StreamVersionFeed
import app.winters.octo.playback.Streams
import app.winters.octo.playback.VersionDropper
import app.winters.octo.playback.VersionDrops
import app.winters.octo.songfix.SONG_FIX_MAX_POLL_TICKS
import app.winters.octo.songfix.SONG_FIX_POLL_INTERVAL_MS
import app.winters.octo.songfix.SongFixEvent
import app.winters.octo.songfix.SongFixSheetState
import app.winters.octo.songfix.SongFixTarget
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.server.OutsideMusic
import app.winters.octo.songfix.on
import app.winters.octo.subsonic.FixIssue
import app.winters.octo.subsonic.ReloadMode
import app.winters.octo.subsonic.SONG_FIX_ACTION_PUT_BACK
import app.winters.octo.subsonic.SONG_FIX_ACTION_REPLACE
import app.winters.octo.subsonic.SONG_FIX_ACTION_REQUEST_FIX
import app.winters.octo.subsonic.STREAM_VERSION_AUTO
import app.winters.octo.subsonic.SongFixOptions
import app.winters.octo.subsonic.SongFixSnapshot
import app.winters.octo.subsonic.StreamVersions
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.WrongVersionKind
import app.winters.octo.ui.common.Feedback
import app.winters.octo.ui.menu.SongFixRequest
import app.winters.octo.versions.StreamVersionWords
import app.winters.octo.versions.StreamVersionsEvent
import app.winters.octo.versions.StreamVersionsSheetState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

interface SongFixPort {
    val playing: StateFlow<PlayingSong?>

    fun online(): Boolean

    suspend fun options(songId: String): SongFixOptions

    suspend fun fixSong(
        id: String,
        action: String,
        issue: FixIssue? = null,
        mismatch: WrongVersionKind? = null,
        manualPick: Boolean = false,
        note: String? = null,
    ): SongFixSnapshot

    suspend fun status(fixId: String?, songId: String): SongFixSnapshot

    suspend fun listStreamVersions(songId: String): StreamVersions

    suspend fun chooseStreamVersion(songId: String, video: String): StreamVersions

    suspend fun dropNow(ids: List<String>)

    fun restartStream(entryId: String)

    suspend fun readFeed()

    fun followManualPick(songId: String, title: String, searchId: String)

    suspend fun onSongReplaced(
        songId: String,
        title: String,
        reloadMode: ReloadMode,
        wasPutBack: Boolean,
        putBackAvailable: Boolean,
    )

    suspend fun lookUpTags(songId: String, title: String): String?

    suspend fun fixCoverArt(songId: String, title: String): String?
}

internal data class WatchedFix(
    val target: SongFixTarget,
    val options: SongFixOptions,
    val snapshot: SongFixSnapshot,
    val pollCount: Int = 0,
    val connectionLost: Boolean = false,
) {
    fun asWorkingState(overrideTarget: SongFixTarget = target): SongFixSheetState.Working =
        SongFixSheetState.Working(
            target = overrideTarget,
            options = options,
            snapshot = snapshot,
            pollCount = pollCount,
            connectionLost = connectionLost,
        )
}

internal sealed interface SongFixWatchUpdate {
    data class Progress(val fix: WatchedFix) : SongFixWatchUpdate

    data class Terminal(
        val songId: String,
        val fixId: String?,
        val snapshot: SongFixSnapshot,
    ) : SongFixWatchUpdate
}

internal suspend fun handleTerminalFixSnapshot(
    target: SongFixTarget,
    snapshot: SongFixSnapshot,
    wasPutBack: Boolean,
    wasRequestFix: Boolean,
    port: SongFixPort,
) {
    val searchId = snapshot.searchId?.trim()?.takeIf(String::isNotEmpty)
    when {
        searchId != null -> port.followManualPick(target.songId, target.title, searchId)
        snapshot.isRequested || (wasRequestFix && snapshot.isDone) -> Unit
        snapshot.isDone -> {
            val fixedId = snapshot.id.ifBlank { target.songId }
            port.onSongReplaced(
                songId = fixedId,
                title = target.title,
                reloadMode = snapshot.reloadMode,
                wasPutBack = wasPutBack,
                putBackAvailable = snapshot.putBackAvailable,
            )
        }
        else -> Unit
    }
}

@Singleton
class SongFixWatcher internal constructor(
    internal val appScope: CoroutineScope,
    sessionKeys: Flow<String?> = emptyFlow(),
    private val pollIntervalMs: Long = SONG_FIX_POLL_INTERVAL_MS,
) {
    @Inject constructor(sessions: SessionRepository) : this(
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        sessionKeys = sessions.state
            .map { (it as? SessionState.SignedIn)?.session?.let { s -> s.id.ifEmpty { s.sourceId } } }
            .distinctUntilChanged(),
        pollIntervalMs = SONG_FIX_POLL_INTERVAL_MS,
    )

    private val lock = Any()
    private val detachedJobs = HashSet<Job>()
    private val watchedJobs = HashMap<String, Job>()
    private val _activeFixes = MutableStateFlow<Map<String, WatchedFix>>(emptyMap())
    internal val activeFixes: StateFlow<Map<String, WatchedFix>> = _activeFixes
    private val _updates = MutableSharedFlow<SongFixWatchUpdate>(extraBufferCapacity = 32)
    internal val updates: SharedFlow<SongFixWatchUpdate> = _updates

    init {
        appScope.launch {
            var seen = false
            var previous: String? = null
            sessionKeys.distinctUntilChanged().collect { key ->
                if (seen && key != previous) {
                    cancelAll()
                }
                seen = true
                previous = key
            }
        }
    }

    internal fun activeFix(songId: String): WatchedFix? = _activeFixes.value[songId]

    internal fun launchDetached(block: suspend CoroutineScope.() -> Unit): Job {
        val job = appScope.launch(start = CoroutineStart.LAZY, block = block)
        synchronized(lock) { detachedJobs += job }
        job.invokeOnCompletion { synchronized(lock) { detachedJobs.remove(job) } }
        job.start()
        return job
    }

    internal fun watch(
        target: SongFixTarget,
        options: SongFixOptions,
        initialSnapshot: SongFixSnapshot,
        port: SongFixPort,
        initialPollCount: Int = 0,
    ) {
        val songId = target.songId
        if (songId.isBlank() || !initialSnapshot.isActive) return
        val fix = WatchedFix(
            target = target,
            options = options,
            snapshot = initialSnapshot,
            pollCount = initialPollCount,
            connectionLost = false,
        )
        var jobToStart: Job? = null
        synchronized(lock) {
            val existing = _activeFixes.value[songId]
            val existingJob = watchedJobs[songId]
            val existingFixId = existing?.snapshot?.fixId.normalizedFixId()
            val incomingFixId = initialSnapshot.fixId.normalizedFixId()
            if (existing != null &&
                existingJob?.isActive == true &&
                (existingFixId == null || incomingFixId == null || existingFixId == incomingFixId)
            ) {
                val merged = existing.copy(target = target, options = options, snapshot = initialSnapshot)
                _activeFixes.value = _activeFixes.value + (songId to merged)
                return
            }
            existingJob?.cancel()
            _activeFixes.value = _activeFixes.value + (songId to fix)
            val job = appScope.launch(start = CoroutineStart.LAZY) {
                pollWatchedFix(songId, port)
            }
            watchedJobs[songId] = job
            job.invokeOnCompletion {
                synchronized(lock) {
                    if (watchedJobs[songId] === job) {
                        watchedJobs.remove(songId)
                        _activeFixes.value = _activeFixes.value - songId
                    }
                }
            }
            jobToStart = job
        }
        jobToStart?.start()
    }

    fun cancelAll() {
        val toCancel = synchronized(lock) {
            val jobs = ArrayList<Job>(watchedJobs.size + detachedJobs.size)
            jobs += watchedJobs.values
            jobs += detachedJobs
            watchedJobs.clear()
            detachedJobs.clear()
            _activeFixes.value = emptyMap()
            jobs
        }
        toCancel.forEach { it.cancel() }
    }

    private suspend fun pollWatchedFix(songId: String, port: SongFixPort) {
        while (currentCoroutineContext().isActive) {
            val current = synchronized(lock) { _activeFixes.value[songId] } ?: return
            if (!current.snapshot.isActive || current.pollCount >= SONG_FIX_MAX_POLL_TICKS) return
            delay(pollIntervalMs)
            val afterDelay = synchronized(lock) { _activeFixes.value[songId] } ?: return
            if (!afterDelay.snapshot.isActive || afterDelay.pollCount >= SONG_FIX_MAX_POLL_TICKS) return
            val ticked = afterDelay.copy(pollCount = afterDelay.pollCount + 1)
            synchronized(lock) {
                if (_activeFixes.value[songId] == null) return
                _activeFixes.value = _activeFixes.value + (songId to ticked)
            }
            _updates.tryEmit(SongFixWatchUpdate.Progress(ticked))
            val currentFixId = ticked.snapshot.fixId.normalizedFixId()
            val snapshot = try {
                port.status(currentFixId, ticked.target.songId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val lost = ticked.copy(connectionLost = true)
                synchronized(lock) {
                    if (_activeFixes.value[songId] == null) return
                    _activeFixes.value = _activeFixes.value + (songId to lost)
                }
                _updates.tryEmit(SongFixWatchUpdate.Progress(lost))
                continue
            }
            val matchesSong = snapshot.id.isBlank() || snapshot.id == ticked.target.songId
            val incomingFixId = snapshot.fixId.normalizedFixId()
            val matchesFix = incomingFixId == null || currentFixId == null || incomingFixId == currentFixId
            if (!matchesSong || !matchesFix) continue
            if (snapshot.isActive) {
                val updated = ticked.copy(snapshot = snapshot, connectionLost = false)
                synchronized(lock) {
                    if (_activeFixes.value[songId] == null) return
                    _activeFixes.value = _activeFixes.value + (songId to updated)
                }
                _updates.tryEmit(SongFixWatchUpdate.Progress(updated))
                continue
            }
            synchronized(lock) {
                _activeFixes.value = _activeFixes.value - songId
            }
            _updates.tryEmit(SongFixWatchUpdate.Terminal(songId, currentFixId, snapshot))
            handleTerminalFixSnapshot(
                target = ticked.target,
                snapshot = snapshot,
                wasPutBack = false,
                wasRequestFix = false,
                port = port,
            )
            return
        }
    }
}

class SongFixController(
    private val scope: CoroutineScope,
    private val port: SongFixPort,
    private val pollIntervalMs: Long = SONG_FIX_POLL_INTERVAL_MS,
    private val watcher: SongFixWatcher = SongFixWatcher(scope, pollIntervalMs = pollIntervalMs),
) {
    private val _state = MutableStateFlow<SongFixSheetState>(SongFixSheetState.Closed)
    val state: StateFlow<SongFixSheetState> = _state

    private val _shown = MutableStateFlow<SongFixSheetState>(SongFixSheetState.Closed)
    val shown: StateFlow<SongFixSheetState> = _shown

    private val _lyricsTarget = MutableStateFlow<LyricsSong?>(null)
    val lyricsTarget: StateFlow<LyricsSong?> = _lyricsTarget

    private val _metadataBusy = MutableStateFlow(false)
    val metadataBusy: StateFlow<Boolean> = _metadataBusy

    private val _metadataNotice = MutableStateFlow<String?>(null)
    val metadataNotice: StateFlow<String?> = _metadataNotice

    private var activeRequest: SongFixRequest? = null
    private var loadJob: Job? = null
    private var sessionId = 0L

    init {
        scope.launch {
            port.playing.map { it?.entryId }.distinctUntilChanged().collect { entryId ->
                send(SongFixEvent.EntryChanged(entryId))
            }
        }
        scope.launch {
            watcher.updates.collect { update ->
                when (update) {
                    is SongFixWatchUpdate.Progress -> {
                        val current = _state.value as? SongFixSheetState.Working ?: return@collect
                        if (current.target.songId != update.fix.target.songId) return@collect
                        val currentFixId = current.snapshot.fixId.normalizedFixId()
                        val nextFixId = update.fix.snapshot.fixId.normalizedFixId()
                        if (currentFixId != null && nextFixId != null && currentFixId != nextFixId) return@collect
                        val next = current.copy(
                            snapshot = update.fix.snapshot,
                            pollCount = update.fix.pollCount,
                            connectionLost = update.fix.connectionLost,
                        )
                        _state.value = next
                        _shown.value = next
                    }
                    is SongFixWatchUpdate.Terminal -> {
                        val current = _state.value as? SongFixSheetState.Working ?: return@collect
                        if (current.target.songId != update.songId) return@collect
                        val currentFixId = current.snapshot.fixId.normalizedFixId()
                        val updateFixId = update.fixId.normalizedFixId()
                        if (currentFixId != null && updateFixId != null && currentFixId != updateFixId) return@collect
                        send(SongFixEvent.SnapshotReceived(update.snapshot))
                        if (_state.value is SongFixSheetState.ManualPick) close()
                    }
                }
            }
        }
    }

    fun open(request: SongFixRequest) {
        sessionId++
        cancelLoad()
        activeRequest = request
        _lyricsTarget.value = null
        _metadataBusy.value = false
        _metadataNotice.value = null
        val target = SongFixTarget(
            songId = request.serverSongId,
            title = request.title,
            artist = request.artist,
            entryId = request.entryId,
            isFind = request.isFind,
        )
        if (!request.useStreamFallback) {
            val watched = watcher.activeFix(target.songId)
            if (watched != null) {
                val reattached = watched.asWorkingState(overrideTarget = target)
                _state.value = reattached
                _shown.value = reattached
                return
            }
        }
        if (request.useStreamFallback) {
            send(SongFixEvent.OpenStreamFallback(target))
            loadStreamVersions(target.songId)
        } else {
            val isOnline = port.online()
            send(SongFixEvent.Open(target, online = isOnline))
            if (isOnline) loadOptions(target.songId)
        }
    }

    fun retry() {
        when (val current = _state.value) {
            is SongFixSheetState.LoadFailed -> {
                if (send(SongFixEvent.Retry)) loadOptions(current.target.songId)
            }
            is SongFixSheetState.Offline -> {
                if (port.online()) {
                    if (send(SongFixEvent.Retry)) loadOptions(current.target.songId)
                }
            }
            is SongFixSheetState.StreamVersions -> {
                if (send(SongFixEvent.Retry)) loadStreamVersions(current.target.songId)
            }
            else -> Unit
        }
    }

    fun selectIssue(issue: FixIssue) {
        _metadataNotice.value = null
        send(SongFixEvent.SelectIssue(issue))
    }

    fun selectMismatch(mismatch: WrongVersionKind?) {
        send(SongFixEvent.SelectMismatch(mismatch))
    }

    fun updateRequestNote(note: String) {
        send(SongFixEvent.UpdateRequestNote(note))
    }

    fun backToChooser() {
        send(SongFixEvent.BackToChooser)
    }

    fun putBack() {
        val chooser = _state.value as? SongFixSheetState.Chooser ?: return
        if (!send(SongFixEvent.StartPutBack)) return
        submitFix(
            target = chooser.target,
            options = chooser.options,
            action = SONG_FIX_ACTION_PUT_BACK,
            issue = null,
            mismatch = null,
            manualPick = false,
            note = null,
            wasPutBack = true,
            wasRequestFix = false,
        )
    }

    fun findAndReplace() {
        val chooser = _state.value as? SongFixSheetState.Chooser ?: return
        val issue = chooser.selectedIssue ?: return
        val mismatch = chooser.selectedMismatch
        if (!send(SongFixEvent.StartReplace)) return
        submitFix(
            target = chooser.target,
            options = chooser.options,
            action = SONG_FIX_ACTION_REPLACE,
            issue = issue,
            mismatch = mismatch,
            manualPick = false,
            note = null,
            wasPutBack = false,
            wasRequestFix = false,
        )
    }

    fun pickManually() {
        val current = _state.value
        val target = current.target ?: return
        val (options, issue, mismatch) = when (current) {
            is SongFixSheetState.Chooser -> Triple(current.options, current.selectedIssue, current.selectedMismatch)
            is SongFixSheetState.NotFound -> Triple(current.options, current.snapshot.issue, current.snapshot.mismatch)
            is SongFixSheetState.Failed -> Triple(current.options, current.snapshot?.issue, current.snapshot?.mismatch)
            else -> return
        }
        if (!send(SongFixEvent.StartManualPick)) return
        submitFix(
            target = target,
            options = options,
            action = SONG_FIX_ACTION_REPLACE,
            issue = issue,
            mismatch = mismatch,
            manualPick = true,
            note = null,
            wasPutBack = false,
            wasRequestFix = false,
        )
    }

    fun requestFix() {
        val chooser = _state.value as? SongFixSheetState.Chooser ?: return
        val issue = chooser.selectedIssue ?: return
        val mismatch = chooser.selectedMismatch
        val note = chooser.requestNote.trim().takeIf(String::isNotEmpty)
        if (!send(SongFixEvent.StartRequestFix)) return
        submitFix(
            target = chooser.target,
            options = chooser.options,
            action = SONG_FIX_ACTION_REQUEST_FIX,
            issue = issue,
            mismatch = mismatch,
            manualPick = false,
            note = note,
            wasPutBack = false,
            wasRequestFix = true,
        )
    }

    fun pickStreamVersion(videoId: String) {
        val now = port.playing.value
        val event = SongFixEvent.StreamVersions(StreamVersionsEvent.Pick(videoId, now?.entryId, now?.songId))
        if (send(event)) chooseStreamVersion(videoId)
    }

    fun undoStreamVersion() {
        val now = port.playing.value
        val event = SongFixEvent.StreamVersions(StreamVersionsEvent.Undo(now?.entryId, now?.songId))
        if (send(event)) chooseStreamVersion(STREAM_VERSION_AUTO)
    }

    fun openLyricsChooser() {
        val req = activeRequest ?: return
        _lyricsTarget.value = LyricsSong(
            id = req.trackId,
            title = req.title,
            artist = req.artist,
            album = req.album,
            durationMs = req.durationMs,
        )
    }

    fun closeLyricsChooser() {
        _lyricsTarget.value = null
    }

    fun lookUpTags() {
        val target = _state.value.target ?: return
        if (_metadataBusy.value) return
        val startedSession = sessionId
        _metadataBusy.value = true
        _metadataNotice.value = null
        scope.launch {
            try {
                val note = port.lookUpTags(target.songId, target.title)
                if (this@SongFixController.sessionId == startedSession) {
                    if (note != null) {
                        _metadataNotice.value = note
                    } else {
                        close()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (this@SongFixController.sessionId == startedSession) {
                    _metadataNotice.value = e.message?.takeIf(String::isNotBlank) ?: SongFixWords.SERVER_UNREACHABLE
                }
            } finally {
                if (this@SongFixController.sessionId == startedSession) {
                    _metadataBusy.value = false
                }
            }
        }
    }

    fun fixCoverArt() {
        val target = _state.value.target ?: return
        if (_metadataBusy.value) return
        val startedSession = sessionId
        _metadataBusy.value = true
        _metadataNotice.value = null
        scope.launch {
            try {
                val note = port.fixCoverArt(target.songId, target.title)
                if (this@SongFixController.sessionId == startedSession) {
                    if (note != null) {
                        _metadataNotice.value = note
                    } else {
                        close()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (this@SongFixController.sessionId == startedSession) {
                    _metadataNotice.value = e.message?.takeIf(String::isNotBlank) ?: SongFixWords.SERVER_UNREACHABLE
                }
            } finally {
                if (this@SongFixController.sessionId == startedSession) {
                    _metadataBusy.value = false
                }
            }
        }
    }

    fun close() {
        sessionId++
        cancelLoad()
        _lyricsTarget.value = null
        _metadataBusy.value = false
        _metadataNotice.value = null
        send(SongFixEvent.Close)
    }

    private fun cancelLoad() {
        loadJob?.cancel()
        loadJob = null
    }

    private fun send(event: SongFixEvent): Boolean {
        val before = _state.value
        val after = before.on(event)
        if (after === before) return false
        _state.value = after
        if (after !is SongFixSheetState.Closed) _shown.value = after
        return true
    }

    private fun loadOptions(songId: String) {
        val startedSession = sessionId
        loadJob?.cancel()
        loadJob = scope.launch {
            val event = try {
                SongFixEvent.OptionsLoaded(port.options(songId))
            } catch (e: CancellationException) {
                throw e
            } catch (_: SubsonicException.Unreachable) {
                SongFixEvent.OptionsFailed(SongFixWords.SERVER_UNREACHABLE, retryable = true)
            } catch (_: SubsonicException.NotSubsonic) {
                SongFixEvent.OptionsFailed(SongFixWords.SERVER_UNREACHABLE, retryable = true)
            } catch (e: SubsonicException) {
                SongFixEvent.OptionsFailed(e.message ?: SongFixWords.SERVER_UNREACHABLE, retryable = true)
            } catch (_: Exception) {
                SongFixEvent.OptionsFailed(SongFixWords.SERVER_UNREACHABLE, retryable = true)
            }
            if (this@SongFixController.sessionId != startedSession) return@launch
            send(event)
            when (val now = _state.value) {
                is SongFixSheetState.StreamVersions -> loadStreamVersions(now.target.songId)
                is SongFixSheetState.Working -> watcher.watch(
                    target = now.target,
                    options = now.options,
                    initialSnapshot = now.snapshot,
                    port = port,
                    initialPollCount = now.pollCount,
                )
                else -> Unit
            }
        }
    }

    private fun submitFix(
        target: SongFixTarget,
        options: SongFixOptions,
        action: String,
        issue: FixIssue?,
        mismatch: WrongVersionKind?,
        manualPick: Boolean,
        note: String?,
        wasPutBack: Boolean,
        wasRequestFix: Boolean,
    ) {
        val startedSession = sessionId
        watcher.launchDetached {
            val snapshot = try {
                port.fixSong(
                    id = target.songId,
                    action = action,
                    issue = issue,
                    mismatch = mismatch,
                    manualPick = manualPick,
                    note = note,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: SubsonicException.Unreachable) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.SubmitFailed(SongFixWords.SUBMIT_UNREACHABLE))
                }
                return@launchDetached
            } catch (_: SubsonicException.NotSubsonic) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.SubmitFailed(SongFixWords.SUBMIT_UNREACHABLE))
                }
                return@launchDetached
            } catch (e: SubsonicException) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.SubmitFailed(e.message?.takeIf(String::isNotBlank) ?: SongFixWords.SUBMIT_UNREACHABLE))
                }
                return@launchDetached
            } catch (_: Exception) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.SubmitFailed(SongFixWords.SUBMIT_UNREACHABLE))
                }
                return@launchDetached
            }
            if (this@SongFixController.sessionId == startedSession) {
                send(SongFixEvent.SnapshotReceived(snapshot))
            }
            val searchId = snapshot.searchId?.trim()?.takeIf(String::isNotEmpty)
            when {
                searchId != null -> {
                    port.followManualPick(target.songId, target.title, searchId)
                    if (this@SongFixController.sessionId == startedSession) close()
                }
                snapshot.isActive -> {
                    watcher.watch(
                        target = target,
                        options = options,
                        initialSnapshot = snapshot,
                        port = port,
                    )
                }
                else -> {
                    handleTerminalFixSnapshot(
                        target = target,
                        snapshot = snapshot,
                        wasPutBack = wasPutBack,
                        wasRequestFix = wasRequestFix,
                        port = port,
                    )
                }
            }
        }
    }

    private fun loadStreamVersions(songId: String) {
        val startedSession = sessionId
        loadJob?.cancel()
        loadJob = scope.launch {
            val event = try {
                StreamVersionsEvent.Listed(port.listStreamVersions(songId))
            } catch (e: CancellationException) {
                throw e
            } catch (_: SubsonicException.Unreachable) {
                StreamVersionsEvent.ListFailed(null)
            } catch (_: SubsonicException.NotSubsonic) {
                StreamVersionsEvent.ListFailed(null)
            } catch (e: SubsonicException) {
                StreamVersionsEvent.ListFailed(e.message ?: StreamVersionWords.SERVER_UNREACHABLE)
            } catch (_: Exception) {
                StreamVersionsEvent.ListFailed(null)
            }
            if (this@SongFixController.sessionId != startedSession) return@launch
            send(SongFixEvent.StreamVersions(event))
        }
    }

    private fun chooseStreamVersion(video: String) {
        val shown = (_state.value as? SongFixSheetState.StreamVersions)?.versions as? StreamVersionsSheetState.Shown ?: return
        val song = shown.song
        val startedSession = sessionId
        watcher.launchDetached {
            val answer = try {
                port.chooseStreamVersion(song.songId, video)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SubsonicException.Unreachable) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.StreamVersions(StreamVersionsEvent.PickFailed(StreamVersionWords.PICK_UNREACHABLE)))
                }
                return@launchDetached
            } catch (_: SubsonicException.NotSubsonic) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.StreamVersions(StreamVersionsEvent.PickFailed(StreamVersionWords.PICK_UNREACHABLE)))
                }
                return@launchDetached
            } catch (e: SubsonicException) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.StreamVersions(StreamVersionsEvent.PickFailed(e.message ?: StreamVersionWords.PICK_UNREACHABLE)))
                }
                return@launchDetached
            } catch (_: Exception) {
                if (this@SongFixController.sessionId == startedSession) {
                    send(SongFixEvent.StreamVersions(StreamVersionsEvent.PickFailed(StreamVersionWords.PICK_UNREACHABLE)))
                }
                return@launchDetached
            }
            if (this@SongFixController.sessionId == startedSession) {
                send(SongFixEvent.StreamVersions(StreamVersionsEvent.Picked(answer)))
            }
            try {
                port.dropNow((answer.ids + song.songId).distinct())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            val nowPlaying = port.playing.value
            val entryId = song.entryId
            if (entryId != null && nowPlaying?.entryId == entryId) {
                port.restartStream(entryId)
            } else if (entryId == null && nowPlaying?.entryId != null && nowPlaying.songId == song.songId) {
                port.restartStream(nowPlaying.entryId)
            }
            port.readFeed()
        }
    }
}

private fun String?.normalizedFixId(): String? = this?.trim()?.takeIf(String::isNotEmpty)

internal suspend fun runPutBackUndo(
    sourceId: String,
    songId: String,
    putBack: suspend () -> SongFixSnapshot,
    onReverted: suspend (sourceId: String, songId: String, reloadMode: ReloadMode) -> Unit,
    showDone: (String) -> Unit,
    showMessage: (String) -> Unit,
) {
    try {
        val reverted = putBack()
        if (reverted.isDone) {
            onReverted(sourceId, reverted.id.ifBlank { songId }, reverted.reloadMode)
            showDone(SongFixWords.PUT_BACK_DONE)
        } else {
            showMessage(reverted.detail?.takeIf(String::isNotBlank) ?: SongFixWords.FAILED_DETAIL)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: SubsonicException.Unreachable) {
        showMessage(SongFixWords.SUBMIT_UNREACHABLE)
    } catch (_: SubsonicException.NotSubsonic) {
        showMessage(SongFixWords.SUBMIT_UNREACHABLE)
    } catch (e: SubsonicException) {
        showMessage(e.message?.takeIf(String::isNotBlank) ?: SongFixWords.SUBMIT_UNREACHABLE)
    } catch (_: Exception) {
        showMessage(SongFixWords.SUBMIT_UNREACHABLE)
    }
}

@Singleton
class AppSongFixPort internal constructor(
    private val sessions: SessionRepository,
    private val streams: Streams,
    private val playback: PlaybackConnection,
    private val drops: VersionDropper,
    private val feed: StreamVersionFeed,
    private val serverDownloads: ServerDownloads,
    private val files: LibraryFiles,
    private val feedback: Feedback,
    private val reloader: SongFixReloader,
    private val scope: CoroutineScope,
) : SongFixPort {
    @Inject constructor(
        sessions: SessionRepository,
        streams: Streams,
        playback: PlaybackConnection,
        drops: VersionDrops,
        feed: StreamVersionFeed,
        serverDownloads: ServerDownloads,
        files: LibraryFiles,
        feedback: Feedback,
        reloader: SongFixReloader,
        watcher: SongFixWatcher,
    ) : this(
        sessions = sessions,
        streams = streams,
        playback = playback,
        drops = drops,
        feed = feed,
        serverDownloads = serverDownloads,
        files = files,
        feedback = feedback,
        reloader = reloader,
        scope = watcher.appScope,
    )

    override val playing: StateFlow<PlayingSong?> = playback.now
        .map { now -> now.trackId?.let { PlayingSong(now.entryId, it.takeIf(::isFind)?.removePrefix(FIND_PREFIX)) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    private fun signedIn() = (sessions.state.value as? SessionState.SignedIn)?.session

    private fun client(): SubsonicClient =
        signedIn()?.client ?: throw SubsonicException.Unreachable(IOException("No server signed in"))

    override fun online(): Boolean = streams.online()

    override suspend fun options(songId: String): SongFixOptions = client().songFixOptions(songId)

    override suspend fun fixSong(
        id: String,
        action: String,
        issue: FixIssue?,
        mismatch: WrongVersionKind?,
        manualPick: Boolean,
        note: String?,
    ): SongFixSnapshot = client().fixSong(
        id = id,
        action = action,
        issue = issue,
        mismatch = mismatch,
        manualPick = manualPick,
        note = note,
    )

    override suspend fun status(fixId: String?, songId: String): SongFixSnapshot =
        client().songFixStatus(fixId = fixId, songId = songId)

    override suspend fun listStreamVersions(songId: String): StreamVersions = client().streamVersions(songId)

    override suspend fun chooseStreamVersion(songId: String, video: String): StreamVersions =
        client().setStreamVersion(songId, video)

    override suspend fun dropNow(ids: List<String>) {
        val sourceId = signedIn()?.sourceId ?: return
        dropStreamVersionsNow(sourceId, ids, feed, drops)
    }

    override fun restartStream(entryId: String) {
        playback.restartFresh(entryId)
    }

    override suspend fun readFeed() = feed.refreshAfterChange()

    override fun followManualPick(songId: String, title: String, searchId: String) {
        serverDownloads.follow(songId, title, searchId)
    }

    override suspend fun onSongReplaced(
        songId: String,
        title: String,
        reloadMode: ReloadMode,
        wasPutBack: Boolean,
        putBackAvailable: Boolean,
    ) {
        val sourceId = signedIn()?.sourceId
        if (sourceId != null) {
            feed.noteHandled(sourceId, songId)
            reloader.onSongReplaced(
                sourceId = sourceId,
                songId = songId,
                preservePosition = reloadMode == ReloadMode.KeepPosition,
                reloadIfPlaying = reloadMode != ReloadMode.None,
            )
            feed.refreshAfterChangeSoon()
        }
        when {
            wasPutBack -> feedback.done(SongFixWords.PUT_BACK_DONE)
            putBackAvailable && sourceId != null -> {
                val toastClient = signedIn()?.client
                feedback.undoable(SongFixWords.replacedToast(title)) {
                    scope.launch {
                        runPutBackUndo(
                            sourceId = sourceId,
                            songId = songId,
                            putBack = {
                                (toastClient ?: client()).fixSong(
                                    id = songId,
                                    action = SONG_FIX_ACTION_PUT_BACK,
                                )
                            },
                            onReverted = { revertedSource, revertedSongId, revertedMode ->
                                feed.noteHandled(revertedSource, revertedSongId)
                                reloader.onSongReplaced(
                                    sourceId = revertedSource,
                                    songId = revertedSongId,
                                    preservePosition = revertedMode == ReloadMode.KeepPosition,
                                    reloadIfPlaying = revertedMode != ReloadMode.None,
                                )
                                feed.refreshAfterChangeSoon()
                            },
                            showDone = feedback::done,
                            showMessage = { message -> feedback.show(message) },
                        )
                    }
                }
            }
            else -> feedback.done(SongFixWords.replacedToast(title))
        }
    }

    override suspend fun lookUpTags(songId: String, title: String): String? {
        val lookup = files.lookUp(songId)
        if (!lookup.found) {
            return lookup.detail?.takeIf(String::isNotBlank) ?: "No tag updates found for this song."
        }
        val changes = lookup.suggested.mapNotNull { (key, value) ->
            val clean = value?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            if (clean == lookup.current[key]?.trim()) return@mapNotNull null
            key to clean
        }.toMap()
        if (changes.isEmpty()) {
            return "Tags already match what your server found."
        }
        files.launch(listOf(FixStep.Retag(songId, title, changes)))
        return null
    }

    override suspend fun fixCoverArt(songId: String, title: String): String? {
        val clearCovers: (FixDone) -> Unit = { done ->
            if (done.tally.done > 0) {
                scope.launch(Dispatchers.IO) {
                    OctoApp.coverLoader?.memoryCache?.clear()
                    OctoApp.coverLoader?.diskCache?.clear()
                }
            }
        }
        files.launch(
            steps = listOf(FixStep.AddCover(songId, title)),
            onUndo = clearCovers,
        ) { done ->
            clearCovers(done)
            false
        }
        return null
    }
}

@HiltViewModel
class SongFixViewModel @Inject constructor(
    port: AppSongFixPort,
    watcher: SongFixWatcher,
    sessions: SessionRepository,
) : ViewModel() {
    // The server's Outside music: while it saves no song found online the
    // chooser keeps only the details fix.
    val outsideMusic: StateFlow<OutsideMusic> = sessions.outsideMusic

    private val controller = SongFixController(
        scope = viewModelScope,
        port = port,
        watcher = watcher,
    )

    val state: StateFlow<SongFixSheetState> = controller.state
    val shown: StateFlow<SongFixSheetState> = controller.shown
    val lyricsTarget: StateFlow<LyricsSong?> = controller.lyricsTarget
    val metadataBusy: StateFlow<Boolean> = controller.metadataBusy
    val metadataNotice: StateFlow<String?> = controller.metadataNotice

    fun open(request: SongFixRequest) = controller.open(request)

    fun retry() = controller.retry()

    fun selectIssue(issue: FixIssue) = controller.selectIssue(issue)

    fun selectMismatch(mismatch: WrongVersionKind?) = controller.selectMismatch(mismatch)

    fun updateRequestNote(note: String) = controller.updateRequestNote(note)

    fun backToChooser() = controller.backToChooser()

    fun putBack() = controller.putBack()

    fun findAndReplace() = controller.findAndReplace()

    fun pickManually() = controller.pickManually()

    fun requestFix() = controller.requestFix()

    fun pickStreamVersion(videoId: String) = controller.pickStreamVersion(videoId)

    fun undoStreamVersion() = controller.undoStreamVersion()

    fun openLyricsChooser() = controller.openLyricsChooser()

    fun closeLyricsChooser() = controller.closeLyricsChooser()

    fun lookUpTags() = controller.lookUpTags()

    fun fixCoverArt() = controller.fixCoverArt()

    fun close() = controller.close()
}
