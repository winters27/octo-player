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
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectTrackKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
    private val markRemoteStart: () -> Unit,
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
) {
    private enum class Ended { Superseded, Abandoned, Expired }

    private class Start(val commandId: String?) {
        @Volatile var ended: Ended? = null
    }

    private sealed class Heard {
        data object Sound : Heard()
        data class Problem(val words: String) : Heard()
        data object Gone : Heard()
    }

    @Volatile private var live: Start? = null

    /** A play the person started here: a start in flight is let go and nothing it began is stopped. */
    fun supersede() = end(Ended.Superseded)

    /** The strip gave up waiting for a start here: it is stopped, even while it still loads. */
    fun abandon() = end(Ended.Abandoned)

    private fun begin(commandId: String?): Start {
        end(Ended.Superseded)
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

    /** Starts a stored place's plan here (take-here answered "local"): true once it sounds. */
    suspend fun startLocal(load: ConnectLoadTransfer): Boolean {
        val p = phone() ?: return false
        return withContext(main) { startLoad(p, load, null).ok }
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
                markRemoteStart()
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
                markRemoteStart()
                if (!p.playStation(action.stationId, action.stationUuid)) stationNotSaved() else started(p)
            }
            is ConnectAction.Unknown -> ConnectResult.failed("unsupported", strings()["connect.err_unsupported_this_phone"])
            is ConnectAction.SetVolume, is ConnectAction.StepVolume, ConnectAction.CancelSleepTimer, is ConnectAction.PauseSystem -> ConnectResult.Ok
        }
    }

    /**
     * The server stops this phone: quietly for an expired move, with one line otherwise. An
     * expired move that names its command stops only that move's start, never a play begun since.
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
        val start = live ?: return
        if (start.commandId != commandId) return
        end(Ended.Expired)
        p.abandonStart()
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
        markRemoteStart()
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
        markRemoteStart()
        val positionMs = action.positionMs?.coerceAtLeast(0) ?: 0
        val request = ServerPlay(ids, action.startIndex.coerceIn(ids.indices), { positionMs }, play = true, shuffle = action.shuffle)
        if (!p.playServerSongs(request)) return notOnServer()
        return started(p)
    }

    /**
     * Starts what a move carries ([command]) or a stored place's plan (null). A move is refused
     * once expired, marks its start as not the person's, and is answered only once the music
     * sounds; a stored place claims the music for this phone instead.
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
        val deadline = arrived + if (command == null) LOCAL_WAIT_MS else waitFor(load)
        if (command != null && load.play) markRemoteStart()
        if (command == null) claimPlayback()
        try {
            return carryOutLoad(p, load, command, start, deadline, ids, radio)
        } catch (e: CancellationException) {
            if (start.ended == Ended.Abandoned) withContext(NonCancellable) { p.abandonStart() }
            throw e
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
            if (command != null && load.play) clearRemoteStart()
            return endedWords(start) ?: if (radio) stationNotSaved() else notOnServer()
        }
        val result = if (!load.play) {
            ConnectResult.Ok
        } else {
            when (val heard = awaitSound(p, start, deadline, radio)) {
                Heard.Sound -> {
                    if (!radio) settlePlace(p, load)
                    sounded()
                    ConnectResult.Ok
                }
                is Heard.Problem -> {
                    clearRemoteStart()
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
        Ended.Superseded -> ConnectResult.failed(ConnectErrorCode.SUPERSEDED)
        Ended.Expired -> ConnectResult.failed(ConnectErrorCode.TRANSFER_EXPIRED)
        Ended.Abandoned -> ConnectResult.failed(ConnectErrorCode.TARGET_SLOW)
        null -> null
    }

    /** A start that ended without sound: a person's newer play keeps everything; otherwise it is stopped. */
    private fun stopped(p: PhonePlayer, start: Start): ConnectResult {
        clearRemoteStart()
        if (start.ended != Ended.Superseded) p.abandonStart()
        return endedWords(start) ?: ConnectResult.failed(ConnectErrorCode.TARGET_SLOW)
    }

    /** How long a move waits for sound from its arrival: the start wait, less what its expiry leaves. */
    private fun waitFor(load: ConnectLoadTransfer): Long {
        val expires = load.expiresAtServerMs ?: return startWaitMs
        return minOf(startWaitMs, expires - serverNow() - EXPIRY_MARGIN_MS).coerceAtLeast(0)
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
     * played steadily for 300 ms. Gone when the start was let go or the wait ran out (then the
     * start counts as abandoned).
     */
    private suspend fun awaitSound(p: PhonePlayer, start: Start, deadline: Long, radio: Boolean): Heard {
        var base: SoundRead? = null
        var baseAt = 0L
        var steadySince: Long? = null
        while (true) {
            if (start.ended != null) return Heard.Gone
            val now = monoNow()
            val read = p.sounding()
            val problem = p.now.value.problem
            if (problem != null && !read.playing) return Heard.Problem(problem)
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
        /** The longest a move waits for sound here before it is stopped and answered as too slow. */
        const val START_WAIT_MS = 6_000L

        /** How long other commands that start the music wait before they answer anyway. */
        const val OK_WAIT_MS = 1_500L

        /** A stored place taken here waits as long as the strip does before it gives up. */
        const val LOCAL_WAIT_MS = 8_000L
        const val EXPIRY_MARGIN_MS = 300L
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
