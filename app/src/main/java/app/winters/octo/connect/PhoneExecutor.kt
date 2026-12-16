// What this phone does when another of the person's devices (or the server) asks it to: each
// Octo Connect action carried out on the phone's player, answered once it is done, a start
// answered once the music really plays, a move that came too late refused, the sleep timer
// carried over, a queue edit against an older queue refused, and a queue taken over saved once.
package app.winters.octo.connect

import app.winters.octo.playback.SleepState
import app.winters.octo.playback.SleepTimer
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectTrackKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
) {
    suspend fun run(command: ConnectCommand): ConnectResult {
        val action = command.action
        if (action is ConnectAction.PauseSystem) return pauseSystem(action)
        if (!enabled()) return ConnectResult.failed("remote_off", "Remote control is off on this phone.")
        if (action is ConnectAction.SetVolume || action is ConnectAction.StepVolume) return withContext(main) { volume(action) }
        if (action == ConnectAction.CancelSleepTimer) return withContext(main) { done { sleep?.cancel() } }
        val p = phone() ?: return ConnectResult.failed("target_failed", "Octo couldn't start its player on this phone.")
        return withContext(main) { carryOut(p, command, action) }
    }

    private suspend fun carryOut(p: PhonePlayer, command: ConnectCommand, action: ConnectAction): ConnectResult {
        val now = p.now.value
        return when (action) {
            is ConnectAction.LoadTransfer -> takeOver(p, command, action.load)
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
                !p.moveUpcoming(action.fromIndex, action.toIndex) -> ConnectResult.failed("unsupported", "Only songs still to come can move.")
                else -> ConnectResult.Ok
            }
            is ConnectAction.RemoveQueueItem -> when {
                stale(action.expectedQueueRevision) -> ConnectResult.failed(STALE)
                !p.remove(action.index, action.trackId) -> ConnectResult.failed(STALE)
                else -> ConnectResult.Ok
            }
            ConnectAction.ClearUpcoming -> done { p.clearUpcoming() }
            is ConnectAction.PlayRadio -> {
                markRemoteStart()
                if (!p.playStation(action.stationId, action.stationUuid)) ConnectResult.failed("station_not_found", "This station isn't saved on the server.") else started(p)
            }
            is ConnectAction.Unknown -> ConnectResult.failed("unsupported", "This phone can't do that yet.")
            is ConnectAction.SetVolume, is ConnectAction.StepVolume, ConnectAction.CancelSleepTimer, is ConnectAction.PauseSystem -> ConnectResult.Ok
        }
    }

    /** The server stops this phone: quietly for an expired move, with one line otherwise. */
    suspend fun pauseSystem(action: ConnectAction.PauseSystem): ConnectResult {
        val p = phone() ?: return ConnectResult.Ok
        val by = action.byDeviceName?.takeIf { it.isNotBlank() }.orEmpty()
        withContext(main) {
            val sounding = p.now.value.playing
            when (action.reason) {
                REASON_EXPIRED -> p.pauseQuietly()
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

    /** After a drop, the server says another device took over meanwhile: stop here as if told. */
    suspend fun playingElsewhere(by: String) = pauseSystem(ConnectAction.PauseSystem(REASON_ELSEWHERE, by))

    private fun volume(action: ConnectAction): ConnectResult {
        if (!volume.controllable) return ConnectResult.failed("unsupported", "This phone's volume is fixed.")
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

    private fun added(ok: Boolean): ConnectResult = if (ok) ConnectResult.Ok else ConnectResult.failed("not_found", "Those songs aren't on this server.")

    private suspend fun starting(p: PhonePlayer, start: () -> Unit): ConnectResult {
        markRemoteStart()
        start()
        return started(p)
    }

    /** Answers once the music plays here, or after a short wait; a song that cannot play says so. */
    private suspend fun started(p: PhonePlayer): ConnectResult {
        val settled = withTimeoutOrNull(startWaitMs) {
            p.now.first { (it.playing && !it.buffering) || it.problem != null }
        } ?: return ConnectResult.Ok
        val problem = settled.problem
        return if (!settled.playing && problem != null) ConnectResult.failed("not_playable", problem) else ConnectResult.Ok
    }

    private fun stale(expected: Long): Boolean = expected != queueRevision()

    private suspend fun playTracks(p: PhonePlayer, action: ConnectAction.PlayTracks): ConnectResult {
        val ids = action.trackIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) return ConnectResult.failed("not_found", "Those songs aren't on this server.")
        markRemoteStart()
        val request = ServerPlay(ids, action.startIndex.coerceIn(ids.indices), action.positionMs?.coerceAtLeast(0) ?: 0, play = true, shuffle = action.shuffle)
        if (!p.playServerSongs(request)) return ConnectResult.failed("not_found", "Those songs aren't on this server.")
        return started(p)
    }

    private suspend fun takeOver(p: PhonePlayer, command: ConnectCommand, load: ConnectLoadTransfer): ConnectResult {
        val expires = load.expiresAtServerMs
        if (expires != null && maxOf(command.serverNowMs, serverNow()) > expires) return ConnectResult.failed("transfer_expired")
        val current = load.current
        if (current?.kind == ConnectTrackKind.RADIO) {
            if (load.play) markRemoteStart()
            if (!p.playStation(current.stationId, current.stationUuid)) return ConnectResult.failed("station_not_found", "This station isn't saved on the server.")
            if (!load.play) p.pause()
            return if (load.play) started(p) else ConnectResult.Ok
        }
        val ids = load.queueTrackIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) return ConnectResult.failed("nothing_to_play")
        val start = load.startIndex.coerceIn(ids.indices)
        if (load.play) markRemoteStart()
        val request = ServerPlay(
            ids = ids,
            start = start,
            positionMs = load.positionMs.coerceAtLeast(0),
            play = load.play,
            shuffle = load.shuffle,
            repeat = load.repeat,
            rows = load.queueTracks.associateBy { it.index },
            current = current,
        )
        if (!p.playServerSongs(request)) return ConnectResult.failed("not_found", "Those songs aren't on this server.")
        val result = if (load.play) started(p) else ConnectResult.Ok
        carrySleepTimer(load.sleepTimer)
        p.saveQueueNow()
        if (load.skippedLocalCount > 0) songsStayed(load.skippedLocalCount, load.fromDeviceName.orEmpty())
        return result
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
        const val START_WAIT_MS = 1_500L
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
