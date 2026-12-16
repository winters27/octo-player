// What this computer does when another of the person's devices (or the server) asks it to: each
// Octo Connect action carried out on the desktop player, answered once it is done, a start
// answered once the music really plays, and a queue taken over from another device saved once.
package app.winters.octo.desktop.connect

import app.winters.octo.connect.ConnectResult
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.player.RepeatMode
import app.winters.octo.desktop.player.SavedQueue
import app.winters.octo.desktop.player.SleepTimer
import app.winters.octo.desktop.queue.ServerQueueSync
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectRepeat
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Why another device paused this one, for the one line that says so. */
enum class PausedBecause { MovedThere, PlayingThere }

class ConnectExecutor(
    private val player: DesktopPlayer,
    private val queueSync: ServerQueueSync,
    private val sleep: SleepTimer,
    private val scope: CoroutineScope,
    private val song: suspend (String) -> Song?,
    private val station: suspend (stationId: String?, stationUuid: String?) -> Song?,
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
        if (!enabled()) return ConnectResult.failed("remote_off", "Remote control is off on this computer.")
        val now = player.state.value
        return when (action) {
            is ConnectAction.LoadTransfer -> takeOver(command, action.load)
            ConnectAction.Play -> if (now.playing) ConnectResult.Ok else starting { player.resume() }
            ConnectAction.TogglePlay -> if (now.playing) done { player.pause() } else starting { player.resume() }
            ConnectAction.Pause, ConnectAction.Stop -> done { player.pause() }
            ConnectAction.Next -> done { player.next() }
            ConnectAction.Previous -> done { player.previous() }
            is ConnectAction.Seek -> done { player.seekTo(action.positionMs.coerceAtLeast(0)) }
            is ConnectAction.SetVolume -> done { setVolume(action) }
            is ConnectAction.StepVolume -> done { player.stepVolume(action.delta) }
            is ConnectAction.SetShuffle -> done { player.setShuffle(action.enabled) }
            is ConnectAction.SetRepeat -> done { player.setRepeat(repeatOf(action.mode)) }
            is ConnectAction.JumpTo -> jumpTo(now, action)
            is ConnectAction.PlayTracks -> playTracks(action)
            is ConnectAction.PlayNext -> putIn(action.trackIds) { player.playNext(it) }
            is ConnectAction.AddToQueue -> putIn(action.trackIds) { player.addToQueue(it) }
            is ConnectAction.MoveQueueItem -> moveItem(now, action)
            is ConnectAction.RemoveQueueItem -> removeItem(now, action)
            ConnectAction.ClearUpcoming -> done { player.clearUpcoming() }
            is ConnectAction.PlayRadio -> playRadio(action.stationId, action.stationUuid)
            ConnectAction.CancelSleepTimer -> done { sleep.cancel() }
            is ConnectAction.Unknown -> ConnectResult.failed("unsupported", "This computer can't do that yet.")
            is ConnectAction.PauseSystem -> ConnectResult.Ok
        }
    }

    /** The server stops this computer: quietly for an expired move, with one line otherwise. */
    fun pauseSystem(action: ConnectAction.PauseSystem): ConnectResult {
        val by = action.byDeviceName?.takeIf { it.isNotBlank() }.orEmpty()
        when (action.reason) {
            REASON_EXPIRED -> pauseQuietly()
            REASON_ELSEWHERE -> if (pauseWhenElsewhere() && soundingOrWaiting()) {
                pauseQuietly()
                pausedBy(by, PausedBecause.PlayingThere)
            }
            else -> if (soundingOrWaiting()) {
                pauseQuietly()
                pausedBy(by, PausedBecause.MovedThere)
            }
        }
        return ConnectResult.Ok
    }

    /** After a drop, the server says another device took over meanwhile: stop here as if told. */
    fun playingElsewhere(by: String) = pauseSystem(ConnectAction.PauseSystem(REASON_ELSEWHERE, by))

    private fun soundingOrWaiting(): Boolean = player.state.value.let { it.playing || it.buffering }

    private fun pauseQuietly() {
        queueSync.skipNextPauseSave()
        player.pause()
    }

    private inline fun done(change: () -> Unit): ConnectResult {
        change()
        return ConnectResult.Ok
    }

    private suspend fun starting(start: () -> Unit): ConnectResult {
        markRemoteStart()
        start()
        return started()
    }

    /** Answers once the music plays here, or after a short wait; a song that cannot play says so. */
    private suspend fun started(): ConnectResult {
        val settled = withTimeoutOrNull(startWaitMs) {
            player.state.first { it.playing || it.problem != null }
        } ?: return ConnectResult.Ok
        val problem = settled.problem
        return if (!settled.playing && problem != null) ConnectResult.failed("not_playable", problem.words) else ConnectResult.Ok
    }

    private fun setVolume(action: ConnectAction.SetVolume) {
        player.setVolume(action.volume)
        when (action.muted) {
            true -> player.setMuted(true)
            false -> if (action.volume > 0f) player.setMuted(false)
            null -> Unit
        }
    }

    private fun order(state: PlayerState): List<QueueEntry> = state.played + listOfNotNull(state.current) + state.upcoming

    private suspend fun jumpTo(now: PlayerState, action: ConnectAction.JumpTo): ConnectResult {
        val entry = order(now).getOrNull(action.index) ?: return ConnectResult.failed(STALE)
        if (action.trackId != null && entry.song.id != action.trackId) return ConnectResult.failed(STALE)
        return starting { player.skipTo(entry.key) }
    }

    private fun stale(expected: Long): Boolean = expected != queueRevision()

    private fun moveItem(now: PlayerState, action: ConnectAction.MoveQueueItem): ConnectResult {
        if (stale(action.expectedQueueRevision)) return ConnectResult.failed(STALE)
        val first = now.played.size + 1
        val from = action.fromIndex - first
        val to = action.toIndex - first
        if (from !in now.upcoming.indices || to !in now.upcoming.indices) return ConnectResult.failed("unsupported", "Only songs still to come can move.")
        return done { player.moveUpcoming(from, to) }
    }

    private fun removeItem(now: PlayerState, action: ConnectAction.RemoveQueueItem): ConnectResult {
        if (stale(action.expectedQueueRevision)) return ConnectResult.failed(STALE)
        val entry = order(now).getOrNull(action.index) ?: return ConnectResult.failed(STALE)
        if (action.trackId != null && entry.song.id != action.trackId) return ConnectResult.failed(STALE)
        return done { player.remove(entry.key) }
    }

    private suspend fun putIn(ids: List<String>, add: (List<Song>) -> Unit): ConnectResult {
        val wanted = ids.filter { it.isNotBlank() }
        if (wanted.isEmpty()) return ConnectResult.failed("not_found", "Those songs aren't on this server.")
        val first = song(wanted.first())
        val songs = if (first != null) listOf(first) + wanted.drop(1).map(::placeholder) else resolveAll(wanted)
        if (songs.isEmpty()) return ConnectResult.failed("not_found", "Those songs aren't on this server.")
        add(songs)
        fillLater(songs)
        return ConnectResult.Ok
    }

    private suspend fun playTracks(action: ConnectAction.PlayTracks): ConnectResult {
        val ids = action.trackIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) return ConnectResult.failed("not_found", "Those songs aren't on this server.")
        val wanted = action.startIndex.coerceIn(ids.indices)
        val first = song(ids[wanted])
        val songs: List<Song>
        val start: Int
        if (first != null) {
            songs = ids.mapIndexed { i, id -> if (i == wanted) first else placeholder(id) }
            start = wanted
        } else {
            songs = resolveAll(ids.drop(wanted))
            start = 0
        }
        if (songs.isEmpty()) return ConnectResult.failed("not_found", "Those songs aren't on this server.")
        val result = starting {
            player.play(songs, start, shuffle = action.shuffle == true)
            action.positionMs?.takeIf { it > 0 }?.let(player::seekTo)
        }
        fillLater(songs)
        return result
    }

    private suspend fun playRadio(stationId: String?, stationUuid: String?): ConnectResult {
        val found = station(stationId, stationUuid) ?: return ConnectResult.failed("station_not_found", "This station isn't saved on the server.")
        return starting { player.play(listOf(found), 0) }
    }

    private suspend fun takeOver(command: ConnectCommand, load: ConnectLoadTransfer): ConnectResult {
        val expires = load.expiresAtServerMs
        if (expires != null && maxOf(command.serverNowMs, serverNow()) > expires) return ConnectResult.failed("transfer_expired")
        val current = load.current
        if (current?.kind == ConnectTrackKind.RADIO) {
            val found = station(current.stationId, current.stationUuid) ?: return ConnectResult.failed("station_not_found", "This station isn't saved on the server.")
            return if (load.play) starting { player.play(listOf(found), 0) } else done { player.play(listOf(found), 0); player.pause() }
        }
        val ids = load.queueTrackIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) return ConnectResult.failed("nothing_to_play")
        val start = load.startIndex.coerceIn(ids.indices)
        val rows = load.queueTracks.associateBy { it.index }
        val songs = ids.mapIndexed { i, id ->
            rows[i]?.takeIf { it.trackId == id }?.let(::songOf)
                ?: current?.takeIf { i == start && it.trackId == id }?.let { Song(id, it.title, album = it.album, artist = it.artist, coverArt = it.coverArtId, duration = seconds(it.durationMs)) }
                ?: placeholder(id)
        }.toMutableList()
        if (songs[start].duration <= 0) song(ids[start])?.let { songs[start] = it }
        val saved = SavedQueue(songs, songs.indices.toList(), start, load.positionMs.coerceAtLeast(0), load.shuffle, repeatOf(load.repeat))
        val result = if (load.play) {
            starting {
                player.restore(saved)
                player.resume()
            }
        } else {
            done { player.restore(saved) }
        }
        carrySleepTimer(load.sleepTimer)
        queueSync.saveNow()
        fillLater(songs)
        if (load.skippedLocalCount > 0) songsStayed(load.skippedLocalCount, load.fromDeviceName.orEmpty())
        return result
    }

    private fun carrySleepTimer(timer: ConnectSleepTimer?) {
        when (timer?.kind) {
            ConnectSleepTimer.TIME -> timer.endsAtServerMs?.let { ends ->
                val left = ends - serverNow()
                if (left > 0) sleep.startFor(left)
            }
            ConnectSleepTimer.END_OF_TRACK -> sleep.endOfSong()
            ConnectSleepTimer.AFTER_SONGS -> timer.remainingSongs?.takeIf { it > 0 }?.let(sleep::afterSongs)
        }
    }

    private fun fillLater(songs: List<Song>) {
        val waiting = songs.filter { it.title.isEmpty() }.map { it.id }.distinct()
        if (waiting.isEmpty()) return
        scope.launch {
            val found = resolveAll(waiting)
            if (found.isNotEmpty()) player.fillSongs(found)
        }
    }

    private suspend fun resolveAll(ids: List<String>): List<Song> {
        val gate = Semaphore(RESOLVE_AT_ONCE)
        val byId = ids.distinct().map { id -> scope.async { gate.withPermit { id to song(id) } } }.awaitAll().toMap()
        return ids.mapNotNull { byId[it] }
    }

    private fun placeholder(id: String) = Song(id)

    private fun songOf(row: ConnectQueueRow): Song? {
        val id = row.trackId ?: return null
        return Song(id, row.title, album = row.album.ifEmpty { null }, artist = row.artist.ifEmpty { null }, coverArt = row.coverArtId, duration = seconds(row.durationMs))
    }

    private fun seconds(ms: Long): Int = ((ms + 500) / 1_000).toInt()

    companion object {
        const val START_WAIT_MS = 1_500L
        const val RESOLVE_AT_ONCE = 4
        const val STALE = "stale_revision"
        const val REASON_EXPIRED = "transfer_expired"
        const val REASON_ELSEWHERE = "playing_elsewhere"
        const val REASON_TRANSFERRED = "transferred"

        fun repeatOf(mode: String): RepeatMode = when (mode) {
            ConnectRepeat.ALL -> RepeatMode.All
            ConnectRepeat.ONE -> RepeatMode.One
            else -> RepeatMode.Off
        }

        fun wireRepeat(mode: RepeatMode): String = when (mode) {
            RepeatMode.All -> ConnectRepeat.ALL
            RepeatMode.One -> ConnectRepeat.ONE
            RepeatMode.Off -> ConnectRepeat.OFF
        }
    }
}
