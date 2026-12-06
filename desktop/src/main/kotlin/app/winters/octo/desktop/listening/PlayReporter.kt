package app.winters.octo.desktop.listening

import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.server.Connection
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.system.isOpenedFile
import app.winters.octo.playback.PlaybackReportSender
import app.winters.octo.playback.PlaybackReports
import app.winters.octo.playback.isRadio
import app.winters.octo.listening.PendingPlay
import app.winters.octo.listening.worthRetrying
import app.winters.octo.subsonic.OCTO_PLAYBACK_REPORT
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

// How often plays that could not be sent are tried again.
private const val RETRY_EVERY_MS = 5 * 60_000L

// Tells the signed-in server what is played here, as the phone does: the
// song playing now as soon as it is heard, and each play the moment it
// counts.
// Every counted play also goes in this computer's own play log. A play the
// server cannot take right now waits on disk and is sent later, oldest
// first. Nothing here ever holds up playback or shows an error.
class PlayReporter(
    private val player: DesktopPlayer,
    private val settings: SettingsStore,
    private val connection: () -> Connection?,
    // The settings folder; each account's listening goes in its own folder
    // there. Null keeps nothing.
    private val root: File?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    wallClock: () -> Long = System::currentTimeMillis,
    // The most plays each account's log keeps.
    private val logMax: Int = MAX_LOGGED_PLAYS,
    // Waits that long; tests hold it.
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val counter = PlayCounter(::started, ::counted, clock, wallClock)
    private val sending = Mutex()

    // Real playing-time reports (octoPlaybackReport v1): follows the user's
    // "Tell the server what you play" setting, never cancelled by volume/UI state churn.
    private val reportLock = Any()
    private val playbackReports = PlaybackReports()
    private val reportSender = PlaybackReportSender.forSubsonic(
        scope = scope,
        nowMs = clock,
        onAnswer = { report, listening ->
            synchronized(reportLock) {
                playbackReports.answer(report.mediaId, report.octoPlay, report.mayStopBeats, listening)
                rescheduleBeatLocked()
            }
        },
    )
    private var activeReportClient: SubsonicClient? = null
    private var lastMoves: Int = 0
    private var lastRounds: Int = 0
    private var lastShown: Long = 0L
    private var lastSpeed: Double = 1.0
    private var wasQueueEnded: Boolean = false
    private var beatJob: Job? = null

    // Guards the waiting-plays file: a play finishing while an older one is
    // being taken off must not lose either.
    private val pendingFile = Any()

    // Plays the server has had (or refused) that could not be taken off the
    // waiting file yet, by that file: they are taken off, never sent again.
    // Only touched while `sending` is held.
    private val done = HashSet<Pair<File, PendingPlay>>()

    // While quitting, a counted play is written at once rather than later.
    private var quitting = false

    // Follows the player, and tries waiting plays again now and then.
    fun start(): Job = scope.launch {
        launch {
            player.state.collectLatest { state ->
                counter.update(state)
                // A play goes to the server the moment it counts, not when the
                // song moves on. A new state calls the wait off.
                while (true) {
                    val left = counter.msUntilCounted() ?: break
                    pause(maxOf(left, 1))
                    counter.check()
                }
            }
        }
        launch {
            player.state.collect { state ->
                handlePlaybackReportState(state)
            }
        }
        launch {
            settings.state.map { it.listening.reportPlays }.distinctUntilChanged().drop(1).collect { on ->
                if (!on) stopPlaybackReports() else handlePlaybackReportState(player.state.value)
            }
        }
        while (isActive) {
            delay(RETRY_EVERY_MS)
            sendWaiting()
        }
    }

    // A server was signed in to: plays from before may be waiting for it.
    fun signedIn() = sendWaiting()

    // Octo is quitting or signing out: the song playing counts now, if it
    // was heard long enough. Written before this returns.
    fun flush() {
        stopPlaybackReports()
        quitting = true
        try {
            counter.flush()
        } finally {
            quitting = false
        }
    }

    private fun handlePlaybackReportState(state: PlayerState) {
        val now = clock()
        val pos = player.positionMs().coerceAtLeast(0L)
        val spd = state.speed.toDouble()
        val conn = connection()
        synchronized(reportLock) {
            val prevQueueEnded = wasQueueEnded
            wasQueueEnded = state.queueEnded
            val movesChanged = state.moves != lastMoves
            lastMoves = state.moves
            val roundsChanged = state.rounds != lastRounds
            lastRounds = state.rounds

            val playId = state.playId
            val playToken = state.playToken
            val supported = reports() && conn != null && conn.supports(OCTO_PLAYBACK_REPORT, 1)
            if (state.queueEnded || state.current == null || playId == null || playToken == null || !supported) {
                val stopPos = when {
                    state.queueEnded && state.current != null -> maxOf(pos, lastShown, state.outgoingPositionMs ?: 0L)
                    state.outgoingPositionMs != null -> state.outgoingPositionMs
                    else -> lastShown
                }
                stopPlaybackReportLocked(now, stopPos, lastSpeed)
                lastShown = pos
                lastSpeed = spd
                return
            }

            val client = conn.client
            val active = playbackReports.current
            val identityChanged = active == null || active.id != playId || active.token != playToken
            if (identityChanged) {
                if (active != null && active.id == playId && PlaybackReports.isRestartToken(active.token, playToken)) {
                    activeReportClient = client
                    reportSender.enqueue(client, playbackReports.restart(now, playId, playToken, pos, spd))
                    if (state.soundPlaying) {
                        reportSender.enqueue(client, playbackReports.sound(now, pos, spd))
                    }
                } else {
                    val previousClient = activeReportClient
                    val emitted = playbackReports.track(
                        nowMs = now,
                        id = playId,
                        token = playToken,
                        positionMs = pos,
                        soundPlaying = state.soundPlaying,
                        rate = spd,
                        previousPositionMs = state.outgoingPositionMs ?: lastShown,
                    )
                    for (report in emitted) {
                        val targetClient = if (report.state == "stopped") previousClient ?: client else client
                        reportSender.enqueue(targetClient, report)
                    }
                    activeReportClient = client
                }
            } else {
                activeReportClient = client
                if (roundsChanged) {
                    reportSender.enqueue(
                        client,
                        playbackReports.track(now, playId, playToken, pos, state.soundPlaying, spd),
                    )
                } else if (state.soundPlaying) {
                    reportSender.enqueue(client, playbackReports.sound(now, pos, spd))
                } else {
                    reportSender.enqueue(client, playbackReports.pause(now, pos, spd))
                }
                if (movesChanged && !prevQueueEnded) {
                    reportSender.enqueue(client, playbackReports.seek(now, pos, spd))
                }
                reportSender.enqueue(client, playbackReports.rate(now, pos, spd))
            }
            lastShown = pos
            lastSpeed = spd
            rescheduleBeatLocked()
        }
    }

    private fun stopPlaybackReports() {
        val now = clock()
        val pos = player.positionMs().coerceAtLeast(0L)
        synchronized(reportLock) {
            stopPlaybackReportLocked(now, pos, lastSpeed)
        }
    }

    private fun stopPlaybackReportLocked(now: Long, pos: Long, spd: Double) {
        val client = activeReportClient
        val emitted = playbackReports.stop(now, pos, spd)
        if (client != null) {
            reportSender.enqueue(client, emitted)
        }
        activeReportClient = null
        rescheduleBeatLocked()
    }

    private fun rescheduleBeatLocked() {
        beatJob?.cancel()
        val dueAt = playbackReports.nextBeatAtMs()
        if (dueAt == null) {
            beatJob = null
            return
        }
        val waitMs = (dueAt - clock()).coerceAtLeast(0L)
        beatJob = scope.launch {
            delay(waitMs)
            onBeatDue()
        }
    }

    private fun onBeatDue() {
        val now = clock()
        val pos = player.positionMs().coerceAtLeast(0L)
        val spd = player.state.value.speed.toDouble()
        synchronized(reportLock) {
            if (!reports()) {
                stopPlaybackReportLocked(now, pos, spd)
                return
            }
            val client = activeReportClient ?: return
            val emitted = playbackReports.tick(now, pos, spd)
            reportSender.enqueue(client, emitted)
            lastShown = pos
            rescheduleBeatLocked()
        }
    }

    // One log for each account folder, kept, so it knows how long it is.
    private val logs = HashMap<File, PlayLog>()

    // The play log of the signed-in account, if there is one.
    fun log(): PlayLog? = folder()?.let(::logIn)

    private fun logIn(folder: File): PlayLog = synchronized(logs) { logs.getOrPut(folder) { PlayLog(File(folder, "plays.jsonl"), logMax) } }

    private fun folder(): File? = folderOf(connection())

    private fun folderOf(connection: Connection?): File? = root?.let { dir -> connection?.let { listeningFolder(dir, it.server) } }

    private fun reports(): Boolean = settings.current.listening.reportPlays

    private fun started(song: Song) {
        val client = connection()?.client ?: return
        if (!reports() || isOpenedFile(song.id) || isRadio(song.id)) return
        scope.launch(io) {
            try {
                client.scrobble(song.id, System.currentTimeMillis(), submission = false)
            } catch (e: SubsonicException) {
                // Only "playing now"; nothing to keep.
            }
        }
    }

    private fun counted(play: HeardPlay) {
        val folder = folder() ?: return
        val send = reports() && !isOpenedFile(play.song.id)
        // The log and the waiting file each go in on their own, so trouble
        // with one never keeps the play out of the other.
        val write = {
            runCatching { logIn(folder).add(LoggedPlay(play.startedAt, play.heardMs, play.song.logged())) }
            if (send) runCatching { synchronized(pendingFile) { PendingPlays(File(folder, "pending.txt")).add(PendingPlay(play.song.id, play.startedAt)) } }
        }
        if (quitting) {
            write()
            return
        }
        scope.launch(io) {
            write()
            if (send) sendWaiting()
        }
    }

    // Sends the waiting plays oldest first, and stops at the first one the
    // server cannot take right now. A play the server refused outright is
    // dropped, since it would refuse it again.
    private fun sendWaiting() = scope.launch(io) {
        if (!reports()) return@launch
        // The client and the folder of one server, read once: a switch to
        // another server in between must not send one's plays to the other.
        val now = connection() ?: return@launch
        val client = now.client
        val folder = folderOf(now) ?: return@launch
        val file = File(folder, "pending.txt")
        val pending = PendingPlays(file)
        sending.withLock {
            // A file that cannot be read now is tried again next time.
            val waiting = try {
                synchronized(pendingFile) { pending.all() }
            } catch (e: IOException) {
                return@withLock
            }
            for (play in waiting) {
                if ((file to play) !in done) {
                    val failure = try {
                        client.scrobble(play.serverId, play.startedAt, submission = true)
                        null
                    } catch (e: SubsonicException) {
                        e
                    }
                    if (failure != null && worthRetrying(failure)) break
                    done += file to play
                }
                try {
                    synchronized(pendingFile) { pending.remove(play) }
                } catch (e: IOException) {
                    // Still in the file; it comes off next time, unsent.
                    break
                }
                done -= file to play
            }
        }
    }
}
