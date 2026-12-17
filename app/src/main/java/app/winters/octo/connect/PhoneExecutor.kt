// What this phone does when another of the person's devices (or the server) asks it to: each
// Octo Connect action carried out on the phone's player, answered once it is done, a move
// answered only once the music really sounds here (or stopped and answered as too slow), a start
// a person's own play took over left alone, a move that came too late refused, the place a move
// carries started where the music is now, the sleep timer carried over, a queue edit against an
// older queue refused, and a queue taken over saved once. A stored place taken here starts the
// same way and claims the music for this phone.
package app.winters.octo.connect

import app.winters.octo.i18n.OctoCatalog
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.SleepState
import app.winters.octo.playback.SleepTimer
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectTrackKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Why another device paused this one, for the one line that says so. */
enum class PausedBecause { MovedThere, PlayingThere }

class PhoneExecutor(
    private val phone: suspend () -> PhonePlayer?,
    private val volume: PhoneVolume,
    private val sleep: SleepTimer?,
    private val main: CoroutineDispatcher,
    private val queueRevision: () -> Long,
    private val markRemoteStart: (windowMs: Long) -> Unit,
    private val enabled: () -> Boolean,
    private val pauseWhenElsewhere: () -> Boolean,
    private val serverNow: () -> Long,
    private val pausedBy: (name: String, because: PausedBecause) -> Unit,
    private val songsStayed: (count: Int, from: String) -> Unit,
    private val startWaitMs: Long = START_WAIT_MS,
    private val clearRemoteStart: () -> Unit = {},
    private val claimPlayback: () -> Unit = {},
    private val sounded: () -> Unit = {},
    private val okWaitMs: Long = OK_WAIT_MS,
    private val monoNow: () -> Long = { System.nanoTime() / 1_000_000 },
    private val strings: () -> OctoCatalog = { OctoStrings.current },
    private val progress: suspend (ConnectCommand) -> ConnectAckReply? = { null },
    private val startBegan: (fromDeviceId: String?) -> Unit = {},
    private val startEnded: (ConnectResult) -> Unit = {},
    private val localWaitMs: Long = StartWait.LOCAL_GIVE_UP_MS,
) {
    private enum class Ended { Superseded, Abandoned, Expired, Cancelled }

    private class Start(val commandId: String?) {
        @Volatile var ended: Ended? = null
        @Volatile var sounded = false
        @Volatile var loaded = false
        @Volatile var stopped = false
        val stoppedEarly = CompletableDeferred<Unit>()
    }

    private sealed class Heard {
        data object Sound : Heard()
        data class Problem(val words: String?) : Heard()
        data object Gone : Heard()
    }

    @Volatile private var live: Start? = null
    @Volatile private var markedBy: Start? = null
    @Volatile private var lastSoundedCommandId: String? = null

    /** A play or pause the person made here: a start in flight is let go and nothing it began is stopped. */
    fun supersede() {
        lastSoundedCommandId = null
        end(Ended.Superseded)
    }

    /** A start here is given up (its take-here was refused): it is answered at once and stopped, even while it still loads. */
    fun abandon() = stopEarly(Ended.Abandoned)

    /**
     * The person cancelled a start here: it is answered as superseded at once and stopped once it
     * has loaded; one still being looked up never touches the music here.
     */
    fun cancel() = stopEarly(Ended.Cancelled)

    private fun stopEarly(why: Ended) {
        val start = live
        end(why)
        unmark()
        start?.stoppedEarly?.complete(Unit)
    }

    private fun expire(start: Start) {
        if (live !== start) return
        end(Ended.Expired)
        start.stoppedEarly.complete(Unit)
    }

    private fun markStart() {
        lastSoundedCommandId = null
        markRemoteStart(ConnectPublisher.REMOTE_START_WINDOW_MS)
    }

    private fun stopOnce(p: PhonePlayer, start: Start) {
        if (start.stopped) return
        start.stopped = true
        p.abandonStart()
    }

    private fun unmark() {
        markedBy = null
        clearRemoteStart()
    }

    private fun unmarkFor(start: Start) {
        if (markedBy === start) unmark()
    }

    private fun begin(commandId: String?): Start {
        end(Ended.Superseded)
        lastSoundedCommandId = null
        return Start(commandId).also { live = it }
    }

    private fun end(why: Ended) {
        val start = live ?: return
        if (start.ended == null) start.ended = why
        live = null
    }

    private fun finish(start: Start) {
        if (live === start) live = null
    }

    suspend fun run(command: ConnectCommand): ConnectResult {
        val action = command.action
        if (action is ConnectAction.PauseSystem) return pauseSystem(action)
        if (!enabled()) return ConnectResult.failed("remote_off", strings()["connect.err_remote_off_this_phone"])
        if (action is ConnectAction.SetVolume || action is ConnectAction.StepVolume) return withContext(main) { volume(action) }
        if (action == ConnectAction.CancelSleepTimer) return withContext(main) { done { sleep?.cancel() } }
        val p = phone() ?: return ConnectResult.failed("target_failed", strings()["connect.err_no_player_this_phone"])
        return withContext(main) { carryOut(p, command, action) }
    }

    /** Starts a stored place's plan here (take-here answered "local"); the result says whether it sounded, and why not. */
    suspend fun startLocal(load: ConnectLoadTransfer): ConnectResult {
        val p = phone() ?: return ConnectResult.failed("target_failed", strings()["connect.err_no_player_this_phone"])
        return withContext(main) { startLoad(p, load, null) }
    }

    private suspend fun carryOut(p: PhonePlayer, command: ConnectCommand, action: ConnectAction): ConnectResult {
        val now = p.now.value
        return when (action) {
            is ConnectAction.LoadTransfer -> startLoad(p, action.load, command)
            ConnectAction.Play -> if (now.playing) ConnectResult.Ok else starting(p) { p.play() }
            ConnectAction.TogglePlay -> if (now.playing) done { p.pause() } else starting(p) { p.play() }
            ConnectAction.Pause, ConnectAction.Stop -> done { p.pause() }
            ConnectAction.Next -> done { p.next() }
            ConnectAction.Previous -> done { p.previous() }
            is ConnectAction.Seek -> done { p.seekTo(action.positionMs.coerceAtLeast(0)) }
            is ConnectAction.SetShuffle -> done { p.setShuffle(action.enabled) }
            is ConnectAction.SetRepeat -> done { p.setRepeat(action.mode) }
            is ConnectAction.JumpTo -> {
                markStart()
                if (!p.jumpTo(action.index, action.trackId)) ConnectResult.failed(STALE) else started(p)
            }
            is ConnectAction.PlayTracks -> playTracks(p, action)
            is ConnectAction.PlayNext -> added(p.addServerSongs(action.trackIds.filter { it.isNotBlank() }, next = true))
            is ConnectAction.AddToQueue -> added(p.addServerSongs(action.trackIds.filter { it.isNotBlank() }, next = false))
            is ConnectAction.MoveQueueItem -> when {
                stale(action.expectedQueueRevision) -> ConnectResult.failed(STALE)
                !p.moveUpcoming(action.fromIndex, action.toIndex) -> ConnectResult.failed("unsupported", strings()["connect.err_only_upcoming"])
                else -> ConnectResult.Ok
            }
            is ConnectAction.RemoveQueueItem -> when {
                stale(action.expectedQueueRevision) -> ConnectResult.failed(STALE)
                !p.remove(action.index, action.trackId) -> ConnectResult.failed(STALE)
                else -> ConnectResult.Ok
            }
            ConnectAction.ClearUpcoming -> done { p.clearUpcoming() }
            is ConnectAction.PlayRadio -> {
                end(Ended.Superseded)
                markStart()
                if (!p.playStation(action.stationId, action.stationUuid)) stationNotSaved() else started(p)
            }
            is ConnectAction.Unknown -> ConnectResult.failed("unsupported", strings()["connect.err_unsupported_this_phone"])
            is ConnectAction.SetVolume, is ConnectAction.StepVolume, ConnectAction.CancelSleepTimer, is ConnectAction.PauseSystem -> ConnectResult.Ok
        }
    }

    /**
     * The server stops this phone: quietly for an expired move, with one line otherwise. An
     * expired move that names its command stops only that move's start (once it has loaded), or
     * pauses that move's music when it sounded here after the server gave up on it, never a play
     * begun since.
     */
    suspend fun pauseSystem(action: ConnectAction.PauseSystem): ConnectResult {
        val p = phone() ?: return ConnectResult.Ok
        val by = action.byDeviceName?.takeIf { it.isNotBlank() }.orEmpty()
        withContext(main) {
            val sounding = p.now.value.playing
            when (action.reason) {
                REASON_EXPIRED -> expired(p, action.commandId)
                REASON_ELSEWHERE -> if (pauseWhenElsewhere() && sounding) {
                    p.pauseQuietly()
                    pausedBy(by, PausedBecause.PlayingThere)
                }
                else -> if (sounding) {
                    p.pauseQuietly()
                    pausedBy(by, PausedBecause.MovedThere)
                }
            }
        }
        return ConnectResult.Ok
    }

    private fun expired(p: PhonePlayer, commandId: String?) {
        if (commandId == null) {
            p.pauseQuietly()
            return
        }
        if (commandId == lastSoundedCommandId) {
            lastSoundedCommandId = null
            p.pauseQuietly()
            return
        }
        live?.takeIf { it.commandId == commandId }?.let(::expire)
    }

    /** After a drop, the server says another device took over meanwhile: stop here as if told. */
    suspend fun playingElsewhere(by: String) = pauseSystem(ConnectAction.PauseSystem(REASON_ELSEWHERE, by))

    private fun volume(action: ConnectAction): ConnectResult {
        if (!volume.controllable) return ConnectResult.failed("unsupported", strings()["connect.err_volume_fixed_this_phone"])
        val now = VolumeLevel(volume.level, volume.muted)
        val next = when (action) {
            is ConnectAction.SetVolume -> when (action.muted) {
                true -> now.copy(muted = true)
                false -> now.set(action.volume.takeIf { it > 0f } ?: VolumeLevel.UNMUTE_FLOOR)
                null -> now.set(action.volume)
            }
            is ConnectAction.StepVolume -> now.step(action.delta)
            else -> now
        }
        if (next.level != now.level && next.level > 0f) volume.set(next.level)
        if (next.muted != now.muted) volume.setMuted(next.muted)
        return ConnectResult.Ok
    }

    private inline fun done(change: () -> Unit): ConnectResult {
        change()
        return ConnectResult.Ok
    }

    private fun added(ok: Boolean): ConnectResult = if (ok) ConnectResult.Ok else notOnServer()

    private fun notOnServer(): ConnectResult = ConnectResult.failed("not_found", strings()["connect.err_songs_not_on_server"])

    private fun stationNotSaved(): ConnectResult = ConnectResult.failed("station_not_found", strings()["connect.err_station_not_saved"])

    private suspend fun starting(p: PhonePlayer, start: () -> Unit): ConnectResult {
        markStart()
        start()
        return started(p)
    }

    /** Answers once the music plays here, or after a short wait; a song that cannot play says so. */
    private suspend fun started(p: PhonePlayer): ConnectResult {
        val settled = withTimeoutOrNull(okWaitMs) {
            p.now.first { (it.playing && !it.buffering) || it.problem != null }
        } ?: return ConnectResult.Ok
        val problem = settled.problem
        return if (!settled.playing && problem != null) ConnectResult.failed("not_playable", problem) else ConnectResult.Ok
    }

    private fun stale(expected: Long): Boolean = expected != queueRevision()

    private suspend fun playTracks(p: PhonePlayer, action: ConnectAction.PlayTracks): ConnectResult {
        val ids = action.trackIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) return notOnServer()
        end(Ended.Superseded)
        markStart()
        val positionMs = action.positionMs?.coerceAtLeast(0) ?: 0
        val request = ServerPlay(ids, action.startIndex.coerceIn(ids.indices), { positionMs }, play = true, shuffle = action.shuffle)
        if (!p.playServerSongs(request)) return notOnServer()
        return started(p)
    }

    /**
     * Starts what a move carries ([command]) or a stored place's plan (null). A move is refused
     * once expired, marks its start as not the person's until it plays or ends, and is answered
     * only once the music sounds; a stored place claims the music for this phone instead. A move
     * from a server that names its give-up time waits while it makes progress until just before
     * then, telling the server every 2 s that it goes on; a stored place waits [localWaitMs]; a
     * move from an older server waits what its expiry leaves (at most [startWaitMs]).
     */
    private suspend fun startLoad(p: PhonePlayer, load: ConnectLoadTransfer, command: ConnectCommand?): ConnectResult {
        val arrived = monoNow()
        val expires = load.expiresAtServerMs
        if (command != null && expires != null && maxOf(command.serverNowMs, serverNow()) > expires) return ConnectResult.failed(ConnectErrorCode.TRANSFER_EXPIRED)
        val ids = load.queueTrackIds.filter { it.isNotBlank() }
        val current = load.current
        val radio = current?.kind == ConnectTrackKind.RADIO
        if (!radio && ids.isEmpty()) return ConnectResult.failed("nothing_to_play")
        val start = begin(command?.commandId)
        val serverNowMs = command?.let { maxOf(it.serverNowMs, serverNow()) } ?: serverNow()
        val deadline = arrived + StartWait.waitMs(load, command != null, serverNowMs, startWaitMs, localWaitMs)
        if (command != null && load.play) {
            markRemoteStart(ConnectPublisher.TRANSFER_START_HOLD_MS)
            markedBy = start
        }
        if (command == null) claimPlayback()
        if (load.play) startBegan(command?.fromDeviceId)
        var result: ConnectResult? = null
        try {
            val answer = coroutineScope {
                val pings = command?.takeIf { StartWait.pings(load, fromCommand = true) }?.let { c ->
                    launch { StartWait.ping({ progress(c) }, { if (!start.sounded) expire(start) }) }
                }
                val work = async(Job()) { carryOutLoad(p, load, command, start, deadline, ids, radio) }
                try {
                    select<ConnectResult> {
                        work.onAwait { it }
                        start.stoppedEarly.onAwait { answerEarly(p, start) }
                    }
                } catch (e: CancellationException) {
                    work.cancel()
                    throw e
                } finally {
                    pings?.cancel()
                }
            }
            result = answer
            return answer
        } catch (e: CancellationException) {
            if (start.ended == Ended.Abandoned || start.ended == Ended.Cancelled) withContext(NonCancellable) { stopOnce(p, start) }
            unmarkFor(start)
            throw e
        } finally {
            if (load.play) startEnded(result ?: ConnectResult.failed(ConnectErrorCode.SUPERSEDED))
        }
    }

    private suspend fun carryOutLoad(p: PhonePlayer, load: ConnectLoadTransfer, command: ConnectCommand?, start: Start, deadline: Long, ids: List<String>, radio: Boolean): ConnectResult {
        val current = load.current
        val loaded = if (radio) {
            p.playStation(current?.stationId, current?.stationUuid) { start.ended == null }.also { if (it && !load.play) p.pause() }
        } else {
            val request = ServerPlay(
                ids = ids,
                start = load.startIndex.coerceIn(ids.indices),
                position = { placeNow(load, p.now.value.speed) },
                play = load.play,
                shuffle = load.shuffle,
                repeat = load.repeat,
                rows = load.queueTracks.associateBy { it.index },
                current = current,
                stillWanted = { start.ended == null && (!load.play || monoNow() < deadline) },
            )
            p.playServerSongs(request)
        }
        if (!loaded) {
            if (load.play && monoNow() >= deadline && live === start) end(Ended.Abandoned)
            finish(start)
            unmarkFor(start)
            return endedWords(start) ?: if (radio) stationNotSaved() else notOnServer()
        }
        start.loaded = true
        val result = if (!load.play) {
            ConnectResult.Ok
        } else {
            when (val heard = awaitSound(p, start, deadline, radio)) {
                Heard.Sound -> {
                    start.sounded = true
                    if (command != null) lastSoundedCommandId = command.commandId
                    if (!radio) settlePlace(p, load)
                    sounded()
                    ConnectResult.Ok
                }
                is Heard.Problem -> {
                    unmarkFor(start)
                    if (p.now.value.playing) p.pauseQuietly()
                    ConnectResult.failed("not_playable", heard.words)
                }
                Heard.Gone -> stopped(p, start)
            }
        }
        finish(start)
        if (result.ok && command != null) {
            carrySleepTimer(load.sleepTimer)
            p.saveQueueNow()
            if (load.skippedLocalCount > 0) songsStayed(load.skippedLocalCount, load.fromDeviceName.orEmpty())
        }
        return result
    }

    private fun endedWords(start: Start): ConnectResult? = when (start.ended) {
        Ended.Superseded, Ended.Cancelled -> ConnectResult.failed(ConnectErrorCode.SUPERSEDED)
        Ended.Expired -> ConnectResult.failed(ConnectErrorCode.TRANSFER_EXPIRED)
        Ended.Abandoned -> ConnectResult.failed(ConnectErrorCode.TARGET_SLOW)
        null -> null
    }

    /** A start that ended without sound: a person's newer play keeps everything; otherwise it is stopped. */
    private fun stopped(p: PhonePlayer, start: Start): ConnectResult {
        unmarkFor(start)
        if (start.ended != Ended.Superseded) stopOnce(p, start)
        return endedWords(start) ?: ConnectResult.failed(ConnectErrorCode.TARGET_SLOW)
    }

    /**
     * A start given up, cancelled or expired, answered at once: a given-up one is stopped even
     * while it still loads, a cancelled or expired one only once it has loaded.
     */
    private fun answerEarly(p: PhonePlayer, start: Start): ConnectResult {
        if (start.loaded || start.ended == Ended.Abandoned) stopOnce(p, start)
        unmarkFor(start)
        return endedWords(start) ?: ConnectResult.failed(ConnectErrorCode.SUPERSEDED)
    }

    /** Where the song is on the device the music comes from now, at [rate], kept inside its length when that is known. */
    private fun placeNow(load: ConnectLoadTransfer, rate: Float): Long {
        val at = load.positionAtServerMs ?: return load.positionMs.coerceAtLeast(0)
        val place = load.positionMs + ((serverNow() - at).coerceAtLeast(0) * (rate.takeIf { it > 0f } ?: 1f)).toLong()
        val length = load.current?.durationMs ?: 0
        return (if (length > 0) place.coerceAtMost(length) else place).coerceAtLeast(0)
    }

    /** Once it sounds, a place more than a moment off where the music is now is put right with one seek. */
    private fun settlePlace(p: PhonePlayer, load: ConnectLoadTransfer) {
        if (load.positionAtServerMs == null) return
        val trackId = load.current?.trackId ?: return
        if (p.now.value.current?.trackId != trackId) return
        val want = placeNow(load, p.now.value.speed)
        if (abs(want - p.sounding().positionMs) > LEFTOVER_MS) p.seekTo(want)
    }

    /**
     * Waits for the music to sound: a song once its place moved on 100 ms from the first steady
     * read (never more than the time passed, so a seek landing is not sound), a station once it
     * played steadily for 300 ms. A player error is a problem at once, and so is a player gone
     * idle (not playing, not loading, no error) for [StartWait.IDLE_FAILS_MS]. Gone when the start
     * was let go or the wait ran out (then the start counts as abandoned).
     */
    private suspend fun awaitSound(p: PhonePlayer, start: Start, deadline: Long, radio: Boolean): Heard {
        var base: SoundRead? = null
        var baseAt = 0L
        var steadySince: Long? = null
        var idleSince: Long? = null
        while (true) {
            if (start.ended != null) return Heard.Gone
            val now = monoNow()
            val read = p.sounding()
            val problem = p.now.value.problem
            if (problem != null && !read.playing) return Heard.Problem(problem)
            if (!read.playing && !read.buffering) {
                val since = idleSince ?: now.also { idleSince = it }
                if (now - since >= StartWait.IDLE_FAILS_MS) return Heard.Problem(null)
            } else {
                idleSince = null
            }
            val steady = read.playing && !read.buffering
            when {
                !steady -> {
                    base = null
                    steadySince = null
                }
                radio -> {
                    val since = steadySince ?: now.also { steadySince = it }
                    if (now - since >= RADIO_HOLD_MS) return Heard.Sound
                }
                else -> {
                    val b = base
                    if (b == null) {
                        base = read
                        baseAt = now
                    } else {
                        val advanced = read.positionMs - b.positionMs
                        val most = now - baseAt + SEEK_SLACK_MS
                        if (advanced in SOUND_ADVANCE_MS..most) return Heard.Sound
                        if (advanced < 0 || advanced > most) {
                            base = read
                            baseAt = now
                        }
                    }
                }
            }
            if (now >= deadline) {
                if (live === start) end(Ended.Abandoned)
                return Heard.Gone
            }
            delay(SOUND_POLL_MS)
        }
    }

    private fun carrySleepTimer(timer: ConnectSleepTimer?) {
        val s = sleep ?: return
        when (timer?.kind) {
            ConnectSleepTimer.TIME -> timer.endsAtServerMs?.let { ends ->
                val left = ends - serverNow()
                if (left > 0) s.startFor(left)
            }
            ConnectSleepTimer.END_OF_TRACK -> s.startEndOfSong()
            ConnectSleepTimer.AFTER_SONGS -> timer.remainingSongs?.takeIf { it > 0 }?.let(s::startAfterSongs)
        }
    }

    companion object {
        /** The longest a move waits for sound here, when its server names no give-up time, before it is stopped and answered as too slow. */
        const val START_WAIT_MS = 6_000L

        /** How long other commands that start the music wait before they answer anyway. */
        const val OK_WAIT_MS = 1_500L
        const val SOUND_POLL_MS = 50L
        const val SOUND_ADVANCE_MS = 100L
        const val SEEK_SLACK_MS = 500L
        const val RADIO_HOLD_MS = 300L
        const val LEFTOVER_MS = 750L
        const val STALE = "stale_revision"
        const val REASON_EXPIRED = "transfer_expired"
        const val REASON_ELSEWHERE = "playing_elsewhere"
        const val REASON_TRANSFERRED = "transferred"

        /** The sleep timer as a report carries it. */
        fun sleepOf(state: SleepState, remainingToServer: (Long) -> Long): ConnectSleepTimer? = when (state) {
            is SleepState.Counting -> ConnectSleepTimer(ConnectSleepTimer.TIME, endsAtServerMs = remainingToServer(state.remainingMs))
            SleepState.EndOfSong -> ConnectSleepTimer(ConnectSleepTimer.END_OF_TRACK)
            is SleepState.Songs -> ConnectSleepTimer(ConnectSleepTimer.AFTER_SONGS, remainingSongs = state.left)
            else -> null
        }
    }
}
