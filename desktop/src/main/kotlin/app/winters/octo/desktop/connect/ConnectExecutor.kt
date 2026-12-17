// What this computer does when another of the person's devices (or the server) asks it to: each
// Octo Connect action carried out on the desktop player and answered once it is done. A move here
// is answered once the music really sounds, at the place the other device has reached by then;
// each start holds a generation a later start, a person's play or pause here, the strip giving up or the
// server's backstop ends, so a start that is no longer wanted never sounds, and one that timed out
// goes quiet before it answers. A queue taken over is saved once it sounds.
package app.winters.octo.desktop.connect

import app.winters.octo.connect.ConnectPublisher
import app.winters.octo.connect.ConnectResult
import app.winters.octo.connect.StartWait
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.player.RepeatMode
import app.winters.octo.desktop.player.SavedQueue
import app.winters.octo.desktop.player.SleepTimer
import app.winters.octo.desktop.queue.ServerQueueSync
import app.winters.octo.i18n.OctoCatalog
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.isRadio
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectRepeat
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Why another device paused this one, for the one line that says so. */
enum class PausedBecause { MovedThere, PlayingThere }

/** Who asked for a start: another device's command (answered), or a take-here planned for this computer. */
sealed class StartOrigin {
    data class Command(val command: ConnectCommand) : StartOrigin()
    data object Local : StartOrigin()
}

/**
 * How a start ended before it sounded: a newer play took over (nothing is stopped), it was given
 * up (it is stopped), or the person cancelled it (it is stopped, and answered as superseded).
 */
private enum class StartEnd { Superseded, GivenUp, Cancelled }

class ConnectExecutor(
    private val player: DesktopPlayer,
    private val queueSync: ServerQueueSync,
    private val sleep: SleepTimer,
    private val scope: CoroutineScope,
    private val song: suspend (String) -> Song?,
    private val station: suspend (stationId: String?, stationUuid: String?) -> Song?,
    private val queueRevision: () -> Long,
    private val markRemoteStart: (windowMs: Long) -> Unit,
    private val clearRemoteStart: () -> Unit,
    private val claimPlayback: () -> Unit,
    private val enabled: () -> Boolean,
    private val pauseWhenElsewhere: () -> Boolean,
    private val serverNow: () -> Long,
    private val pausedBy: (name: String, because: PausedBecause) -> Unit,
    private val songsStayed: (count: Int, from: String) -> Unit,
    private val sounded: () -> Unit = {},
    private val startWaitMs: Long = COMMAND_WAIT_MS,
    private val soundWaitMs: Long = START_WAIT_MS,
    private val monoNow: () -> Long = { System.nanoTime() / 1_000_000 },
    private val strings: () -> OctoCatalog = { OctoStrings.current },
    private val progress: suspend (ConnectCommand) -> ConnectAckReply? = { null },
    private val startBegan: (fromDeviceId: String?) -> Unit = {},
    private val startEnded: (ConnectResult) -> Unit = {},
    private val localWaitMs: Long = StartWait.LOCAL_GIVE_UP_MS,
) {
    @Volatile private var generation = 0L
    @Volatile private var ended = StartEnd.Superseded
    @Volatile private var startCommandId: String? = null
    @Volatile private var inFlightGeneration = -1L
    @Volatile private var soundedGeneration = -1L
    @Volatile private var markedGeneration = -1L
    @Volatile private var lastSoundedCommandId: String? = null
    @Volatile private var stopSignal: Pair<Long, CompletableDeferred<Unit>>? = null

    suspend fun run(command: ConnectCommand): ConnectResult {
        val action = command.action
        if (action is ConnectAction.PauseSystem) return pauseSystem(action)
        if (!enabled()) return ConnectResult.failed("remote_off", strings()["connect.err_remote_off_this_computer"])
        val now = player.state.value
        if (startsOrReplaces(action, now)) supersede()
        return when (action) {
            is ConnectAction.LoadTransfer -> takeOver(command, action.load)
            ConnectAction.Play -> if (now.playing) ConnectResult.Ok else starting { player.resume() }
            ConnectAction.TogglePlay -> if (now.playing) done { pauseHere() } else starting { player.resume() }
            ConnectAction.Pause, ConnectAction.Stop -> done { pauseHere() }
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
            is ConnectAction.Unknown -> ConnectResult.failed("unsupported", strings()["connect.err_unsupported_this_computer"])
            is ConnectAction.PauseSystem -> ConnectResult.Ok
        }
    }

    private fun startsOrReplaces(action: ConnectAction, now: PlayerState): Boolean = when (action) {
        ConnectAction.Play, ConnectAction.TogglePlay -> !now.playing
        is ConnectAction.JumpTo, is ConnectAction.PlayTracks, is ConnectAction.PlayRadio -> true
        else -> false
    }

    /**
     * The server stops this computer: quietly for an expired move, with one line otherwise. An
     * expired move that names its command stops only that move's start, or pauses that move's
     * music when it sounded here after the server gave up on it, never a play begun since.
     */
    fun pauseSystem(action: ConnectAction.PauseSystem): ConnectResult {
        val by = action.byDeviceName?.takeIf { it.isNotBlank() }.orEmpty()
        when (action.reason) {
            REASON_EXPIRED -> {
                val moveId = action.commandId
                when {
                    moveId == null -> pauseQuietly()
                    moveId == startCommandId -> abandon()
                    moveId == lastSoundedCommandId -> {
                        lastSoundedCommandId = null
                        pauseQuietly()
                    }
                }
            }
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

    /**
     * The person started a play here: a start still on its way is let go, touching nothing, and
     * the next play here is the person's at once.
     */
    fun supersede() {
        ended = StartEnd.Superseded
        startCommandId = null
        lastSoundedCommandId = null
        generation += 1
        unmark()
    }

    /** A start still on its way is given up: it is stopped even while it is still opening. */
    fun abandon() = stopInFlight(StartEnd.GivenUp)

    /** The person cancelled a start here: it is stopped and answered as superseded, with no words. */
    fun cancel() = stopInFlight(StartEnd.Cancelled)

    private fun stopInFlight(why: StartEnd) {
        val gen = generation
        ended = why
        startCommandId = null
        generation += 1
        unmark()
        if (inFlightGeneration == gen) stopStart()
        stopSignal?.takeIf { it.first == gen }?.second?.complete(Unit)
    }

    private fun unmark() {
        markedGeneration = -1L
        clearRemoteStart()
    }

    private fun unmarkFor(gen: Long) {
        if (markedGeneration == gen) unmark()
    }

    private fun soundingOrWaiting(): Boolean = player.state.value.let { it.playing || it.buffering }

    private fun pauseHere() = player.personStarts.unprompted { player.pause() }

    private fun pauseQuietly() {
        queueSync.skipNextPauseSave()
        pauseHere()
    }

    private fun stopStart() {
        inFlightGeneration = -1L
        queueSync.skipNextPauseSave()
        pauseHere()
        player.clear()
    }

    private inline fun done(change: () -> Unit): ConnectResult {
        change()
        return ConnectResult.Ok
    }

    private suspend fun starting(start: () -> Unit): ConnectResult {
        markRemoteStart(ConnectPublisher.REMOTE_START_WINDOW_MS)
        player.personStarts.unprompted(start)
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
        if (from !in now.upcoming.indices || to !in now.upcoming.indices) return ConnectResult.failed("unsupported", strings()["connect.err_only_upcoming"])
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
        if (wanted.isEmpty()) return notOnServer()
        val first = song(wanted.first())
        val songs = if (first != null) listOf(first) + wanted.drop(1).map(::placeholder) else resolveAll(wanted)
        if (songs.isEmpty()) return notOnServer()
        add(songs)
        fillLater(songs)
        return ConnectResult.Ok
    }

    private suspend fun playTracks(action: ConnectAction.PlayTracks): ConnectResult {
        val ids = action.trackIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) return notOnServer()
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
        if (songs.isEmpty()) return notOnServer()
        val result = starting {
            player.play(songs, start, shuffle = action.shuffle == true)
            action.positionMs?.takeIf { it > 0 }?.let(player::seekTo)
        }
        fillLater(songs)
        return result
    }

    private suspend fun playRadio(stationId: String?, stationUuid: String?): ConnectResult {
        val found = station(stationId, stationUuid) ?: return stationNotSaved()
        return starting { player.play(listOf(found), 0) }
    }

    private fun notOnServer(): ConnectResult = ConnectResult.failed("not_found", strings()["connect.err_songs_not_on_server"])

    private fun stationNotSaved(): ConnectResult = ConnectResult.failed("station_not_found", strings()["connect.err_station_not_saved"])

    private suspend fun takeOver(command: ConnectCommand, load: ConnectLoadTransfer): ConnectResult {
        val expires = load.expiresAtServerMs
        if (expires != null && maxOf(command.serverNowMs, serverNow()) > expires) return ConnectResult.failed(ConnectErrorCode.TRANSFER_EXPIRED)
        return startLoad(load, StartOrigin.Command(command))
    }

    /** Starts a take-here planned for this computer; the result says whether it sounded, and why not. */
    suspend fun startLocal(load: ConnectLoadTransfer): ConnectResult = startLoad(load, StartOrigin.Local)

    /**
     * Loads [load] and, when it should play, answers once it sounds. A move from a server that
     * names its give-up time waits while it makes progress until just before then, telling the
     * server every 2 s that it goes on; a take-here planned here waits [localWaitMs]; a move from
     * an older server waits what its expiry leaves (at most [soundWaitMs]). Past the wait the
     * start is stopped and answered as too slow. A start a newer one or a person's play took over
     * answers superseded and stops nothing. A start given up or cancelled answers at once, even
     * while its song is still being looked up.
     */
    suspend fun startLoad(load: ConnectLoadTransfer, origin: StartOrigin): ConnectResult {
        val arrived = monoNow()
        val command = (origin as? StartOrigin.Command)?.command
        supersede()
        val gen = generation
        val stopped = CompletableDeferred<Unit>()
        stopSignal = gen to stopped
        var result: ConnectResult? = null
        if (load.play) startBegan(command?.fromDeviceId)
        val pings = command?.takeIf { StartWait.pings(load, fromCommand = true) }?.let { c ->
            scope.launch { StartWait.ping({ progress(c) }, { expiredByServer(c.commandId, gen) }) }
        }
        try {
            startCommandId = command?.commandId
            if (command != null) {
                markRemoteStart(if (load.play) ConnectPublisher.TRANSFER_START_HOLD_MS else ConnectPublisher.REMOTE_START_WINDOW_MS)
                markedGeneration = gen
            } else {
                claimPlayback()
            }
            val serverNowMs = command?.let { maxOf(it.serverNowMs, serverNow()) } ?: serverNow()
            val wait = StartWait.waitMs(load, command != null, serverNowMs, soundWaitMs, localWaitMs)
            val outcome = CompletableDeferred<ConnectResult>()
            val job = scope.launch { outcome.complete(load(load, gen, command)) }
            val left = (wait - (monoNow() - arrived)).coerceAtLeast(0)
            val answer = withTimeoutOrNull(left) {
                select<ConnectResult> {
                    outcome.onAwait { it }
                    stopped.onAwait { endedEarly() }
                }
            } ?: timedOut(gen)
            if (!answer.ok) {
                job.cancel()
                unmarkFor(gen)
            } else if (load.play && command != null) {
                lastSoundedCommandId = command.commandId
            }
            if (generation == gen) startCommandId = null
            result = answer
            return answer
        } finally {
            if (stopSignal?.first == gen) stopSignal = null
            pings?.cancel()
            if (inFlightGeneration == gen) inFlightGeneration = -1L
            if (result == null) unmarkFor(gen)
            if (load.play) startEnded(result ?: ConnectResult.failed(ConnectErrorCode.SUPERSEDED))
        }
    }

    /** The server answered a progress ping that the move [commandId] expired: it stops, unless it already sounded. */
    private fun expiredByServer(commandId: String, gen: Long) {
        if (soundedGeneration == gen) return
        pauseSystem(ConnectAction.PauseSystem(REASON_EXPIRED, null, commandId))
    }

    private fun timedOut(gen: Long): ConnectResult {
        if (generation != gen) return endedEarly()
        ended = StartEnd.GivenUp
        startCommandId = null
        generation += 1
        if (inFlightGeneration == gen) stopStart()
        return ConnectResult.failed(ConnectErrorCode.TARGET_SLOW)
    }

    private fun endedEarly(): ConnectResult =
        ConnectResult.failed(if (ended == StartEnd.GivenUp) ConnectErrorCode.TARGET_SLOW else ConnectErrorCode.SUPERSEDED)

    private suspend fun load(load: ConnectLoadTransfer, gen: Long, command: ConnectCommand?): ConnectResult {
        fun stillWanted() = generation == gen
        val current = load.current
        if (current?.kind == ConnectTrackKind.RADIO) {
            val found = station(current.stationId, current.stationUuid) ?: return stationNotSaved()
            if (!stillWanted()) return endedEarly()
            inFlightGeneration = gen
            player.personStarts.unprompted { player.play(listOf(found), 0) }
            if (!load.play) {
                pauseHere()
                return ConnectResult.Ok
            }
            return awaitSound(gen, radio = true, load = null)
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
        if (!stillWanted()) return endedEarly()
        val saved = SavedQueue(songs, songs.indices.toList(), start, placeNow(load), load.shuffle, repeatOf(load.repeat))
        inFlightGeneration = gen
        if (!load.play) {
            player.restore(saved)
            queueSync.saveNow()
            fillLater(songs)
            return ConnectResult.Ok
        }
        player.restore(saved)
        player.personStarts.unprompted { player.resume() }
        val result = awaitSound(gen, radio = isRadio(ids[start]), load = load)
        if (!result.ok || !stillWanted()) return result
        if (command != null) carrySleepTimer(load.sleepTimer)
        queueSync.saveNow()
        fillLater(songs)
        if (command != null && load.skippedLocalCount > 0) songsStayed(load.skippedLocalCount, load.fromDeviceName.orEmpty())
        return result
    }

    /** Where the other device's music has got to by now: its place, moved on by the time since. */
    private fun placeNow(load: ConnectLoadTransfer): Long {
        val at = load.positionAtServerMs ?: return load.positionMs.coerceAtLeast(0)
        return (load.positionMs + (serverNow() - at).coerceAtLeast(0)).coerceAtLeast(0)
    }

    /**
     * Waits until the music sounds: a song once its place moved on by [SOUND_ADVANCE_MS] from a
     * first look that was playing and not waiting (a jump further than the time gone is a seek
     * landing, not sound), a station once it plays without waiting for [RADIO_HOLD_MS]. After
     * sound, a place more than [LEFTOVER_SEEK_MS] off is put right with one seek. A player error
     * fails it at once (also one for the song it is starting while it still means to play), and
     * a player gone idle (not playing, not loading, no error) for [StartWait.IDLE_FAILS_MS]; both
     * leave the songs loaded and paused.
     */
    private suspend fun awaitSound(gen: Long, radio: Boolean, load: ConnectLoadTransfer?): ConnectResult {
        var base: Pair<Long, Long>? = null
        var idleSince: Long? = null
        while (true) {
            if (generation != gen) return endedEarly()
            val state = player.state.value
            val problem = state.problem
            val current = state.current?.song?.id
            val failedStarting = problem != null && current != null && problem.song?.id == current && !state.soundPlaying
            if (problem != null && (!state.playing || failedStarting)) return ConnectResult.failed(ConnectErrorCode.NOT_PLAYABLE, problem.words)
            val now = monoNow()
            if (!state.playing && !state.buffering) {
                val since = idleSince ?: now.also { idleSince = it }
                if (now - since >= StartWait.IDLE_FAILS_MS) return ConnectResult.failed(ConnectErrorCode.NOT_PLAYABLE)
            } else {
                idleSince = null
            }
            if (state.playing && state.soundPlaying && !state.buffering) {
                val position = player.positionMs()
                val first = base
                if (first == null) {
                    base = position to now
                } else {
                    val gone = now - first.second
                    val advance = position - first.first
                    when {
                        radio && gone >= RADIO_HOLD_MS -> return soundedNow(load, gen)
                        !radio && advance > gone + SEEK_LANDING_MS -> base = position to now
                        !radio && advance >= SOUND_ADVANCE_MS -> return soundedNow(load, gen)
                    }
                }
            } else {
                base = null
            }
            delay(SOUND_POLL_MS)
        }
    }

    private fun soundedNow(load: ConnectLoadTransfer?, gen: Long): ConnectResult {
        soundedGeneration = gen
        if (load?.positionAtServerMs != null) {
            val wanted = placeNow(load)
            val length = player.state.value.durationMs
            val off = abs(player.positionMs() - wanted)
            if (off > LEFTOVER_SEEK_MS && (length <= 0 || wanted < length)) player.seekTo(wanted)
        }
        sounded()
        return ConnectResult.Ok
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
        /** How long a command other than a move waits to see the music start before it answers. */
        const val COMMAND_WAIT_MS = 1_500L

        /** The longest a move here waits for sound when its server names no give-up time. */
        const val START_WAIT_MS = 6_000L
        const val SOUND_POLL_MS = 50L
        const val SOUND_ADVANCE_MS = 100L
        const val SEEK_LANDING_MS = 500L
        const val RADIO_HOLD_MS = 300L
        const val LEFTOVER_SEEK_MS = 750L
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
