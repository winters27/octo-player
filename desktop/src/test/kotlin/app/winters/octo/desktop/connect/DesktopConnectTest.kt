// The desktop's Octo Connect bridge against a pretend server: commands from other devices carried
// out on the silent player and answered, a move taken over and saved once, a pause from the
// server that saves nothing, and every control going to the device controlled, never here.
package app.winters.octo.desktop.connect

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.RepeatMode
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.player.SleepTimer
import app.winters.octo.desktop.queue.ServerQueueSync
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songJson
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.SleepState
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class DesktopConnectTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val songs = (1..5).map { Song("s$it", "Song $it", artist = "Artist", duration = 200) }

    @After
    fun stop() {
        scope.cancel()
        server.close()
        OctoStrings.setLocale(OctoLocale.En)
    }

    private class FakeTransport : ConnectTransport {
        val frames = Channel<ConnectEvent>(Channel.UNLIMITED)
        val commands = CopyOnWriteArrayList<Pair<String, ConnectAction>>()
        val acks = CopyOnWriteArrayList<List<Any?>>()
        val reports = CopyOnWriteArrayList<ConnectReport>()
        @Volatile var left = 0

        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
            for (frame in frames) onEvent(frame)
        }

        override suspend fun devices() = ConnectDevices()

        override suspend fun report(report: ConnectReport): ConnectStateReply {
            reports += report
            return ConnectStateReply(ok = true)
        }

        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction): ConnectCommandReply {
            commands += targetDeviceId to action
            return ConnectCommandReply(accepted = true, commandId = commandId)
        }

        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?) {
            acks += listOf(commandId, fromDeviceId, ok, errorCode)
        }

        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean) = ConnectTransferResult(ok = true)

        override suspend fun leave() {
            left += 1
        }
    }

    private class Rig(
        val player: SilentPlayer,
        val transport: FakeTransport,
        val connect: DesktopConnect,
        val sync: ServerQueueSync,
        val settings: SettingsStore,
        val sleep: SleepTimer,
        val notices: MutableList<String>,
    )

    private val phone = ConnectDevice(
        deviceId = "phone",
        name = "Pixel",
        platform = "android",
        playing = true,
        revision = 3,
        updatedAtServerMs = 1_000,
        positionMs = 30_000,
        volume = 0.6f,
        current = ConnectNowPlaying(trackId = "p1", title = "On the phone", durationMs = 200_000),
        queueIndex = 0,
        queueCount = 1,
        queueTracks = listOf(ConnectQueueRow(0, "p1", "On the phone")),
    )

    @Volatile private var clock = 0L

    private fun rig(enabled: Boolean = true, songDelayMs: Long = 0, wrap: (SilentPlayer) -> DesktopPlayer = { it }): Rig {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        server.answerBy("getSong") { request ->
            if (songDelayMs > 0) Thread.sleep(songDelayMs)
            val id = request.url.queryParameter("id").orEmpty()
            server.ok(""""song":${songJson(id, "Song " + id.removePrefix("s"))}""")
        }
        val connection = server.connection(listOf("octoConnect:1"))
        val settings = SettingsStore(File(temp.newFolder(), "settings.json"), 0)
        if (!enabled) settings.update { it.copy(playback = it.playback.copy(connect = it.playback.connect.copy(enabled = false))) }
        val player = SilentPlayer(clock = { clock })
        val sync = ServerQueueSync(player, settings, { connection }, scope, Dispatchers.Unconfined, saveAfterMs = 0, now = { 1_000_000 }).apply {
            folder = File(temp.root, "account")
        }
        sync.start()
        val sleep = SleepTimer(player, scope)
        val transport = FakeTransport()
        val notices = CopyOnWriteArrayList<String>()
        val connect = DesktopConnect(
            player = wrap(player),
            settings = settings,
            queueSync = sync,
            sleep = sleep,
            scope = scope,
            transportFor = { transport },
            station = { _, _ -> null },
            serverStations = { emptyList() },
            computerName = { "Desk" },
            startWaitMs = 200,
        )
        connect.notices = { notices += it.line }
        connect.start()
        connect.follow(connection)
        transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(1_000, "desk", null, 1, listOf(ConnectDevice("desk", "Desk", platform = "desktop"), phone))))
        if (enabled) waitFor { connect.controller.isOnline }
        return Rig(player, transport, connect, sync, settings, sleep, notices)
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue("waited 5 s", what())
    }

    private var next = 0

    private fun Rig.send(action: ConnectAction, serverNow: Long = 1_000): String {
        val id = "c${next++}"
        transport.frames.trySend(ConnectEvent.Command(ConnectCommand(id, "phone", "Pixel", serverNow, action)))
        return id
    }

    private fun Rig.answer(id: String): List<Any?> {
        waitFor { transport.acks.any { it[0] == id } }
        return transport.acks.first { it[0] == id }
    }

    private fun saves() = server.endpoints().count { it == "savePlayQueue" }

    @Test
    fun aPauseFromTheServerSavesNoQueueButAPauseHereDoes() {
        val r = rig()
        r.player.play(songs, 1)
        waitFor { saves() == 1 }
        clock += 20_000
        r.send(ConnectAction.PauseSystem("transferred", "Pixel"))
        waitFor { !r.player.state.value.playing }
        Thread.sleep(300)
        assertEquals("a pause another device made saves nothing", 1, saves())
        assertEquals(listOf("Playback moved to Pixel"), r.notices.toList())
        assertEquals("the music moved, so this computer now controls where it went", "phone", r.connect.target.value)
        r.player.resume()
        r.player.next()
        waitFor { saves() == 2 }
        clock += 30_000
        r.player.pause()
        waitFor { saves() == 3 }
    }

    @Test
    fun anExpiredMoveStopsQuietlyAndPlayingElsewhereFollowsTheSetting() {
        val r = rig()
        r.player.play(songs, 0)
        r.send(ConnectAction.PauseSystem("transfer_expired", "Pixel"))
        waitFor { !r.player.state.value.playing }
        assertTrue("no line for an expired move", r.notices.isEmpty())
        r.player.resume()
        r.settings.update { it.copy(playback = it.playback.copy(connect = it.playback.connect.copy(pauseWhenElsewhere = false))) }
        r.send(ConnectAction.PauseSystem("playing_elsewhere", "Pixel"))
        Thread.sleep(200)
        assertTrue("kept playing with the setting off", r.player.state.value.playing)
    }

    @Test
    fun aControlPressWhileControllingNeverPlaysHere() {
        val r = rig()
        r.player.restore(app.winters.octo.desktop.player.SavedQueue(songs, songs.indices.toList(), 0))
        r.connect.control("phone")
        val controls = PlayerControls(r.player, r.connect)
        assertTrue(controls.remote)
        controls.togglePlay()
        controls.play()
        controls.next()
        controls.seekTo(5_000)
        waitFor { r.transport.commands.size >= 4 }
        Thread.sleep(150)
        assertFalse("nothing plays on this computer", r.player.state.value.playing)
        assertEquals("s1", r.player.state.value.current?.song?.id)
        assertTrue(r.transport.commands.all { it.first == "phone" })
        assertEquals(ConnectAction.TogglePlay, r.transport.commands.first().second)
        assertTrue(r.transport.commands.any { it.second == ConnectAction.Seek(5_000) })
        r.connect.stopControlling()
        controls.togglePlay()
        assertTrue("back to this computer once released", r.player.state.value.playing)
    }

    @Test
    fun aMoveHereTakesTheQueuePlaceAndModesAndSavesItOnce() {
        val r = rig()
        val load = ConnectLoadTransfer(
            queueTrackIds = listOf("s1", "s2", "s3"),
            queueTracks = listOf(ConnectQueueRow(1, "s2", "Song 2", durationMs = 200_000)),
            current = ConnectNowPlaying(trackId = "s2", title = "Song 2", durationMs = 200_000),
            startIndex = 1,
            positionMs = 42_000,
            shuffle = true,
            repeat = "all",
            sleepTimer = ConnectSleepTimer(ConnectSleepTimer.END_OF_TRACK),
            fromDeviceName = "Pixel",
            skippedLocalCount = 2,
            expiresAtServerMs = 5_000,
        )
        val id = r.send(ConnectAction.LoadTransfer(load))
        assertEquals(true, r.answer(id)[2])
        val now = r.player.state.value
        assertEquals("s2", now.current?.song?.id)
        assertTrue(now.playing)
        assertEquals(42_000L, r.player.positionMs())
        assertTrue(now.shuffle)
        assertEquals(RepeatMode.All, now.repeat)
        assertEquals(listOf("s1"), now.played.map { it.song.id })
        assertEquals(listOf("s3"), now.upcoming.map { it.song.id })
        assertEquals(SleepState.EndOfSong, r.sleep.state.value)
        waitFor { saves() == 1 }
        waitFor { now.upcoming.isNotEmpty() && r.player.state.value.upcoming.first().song.title == "Song 3" }
        Thread.sleep(300)
        assertEquals("one save for the queue taken over", 1, saves())
        assertTrue(r.notices.any { it == "2 songs stayed on Pixel." })
    }

    @Test
    fun aMoveThatArrivesTooLateIsRefusedAndNothingPlays() {
        val r = rig()
        val id = r.send(ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("s1"), expiresAtServerMs = 900)), serverNow = 1_000)
        assertEquals(listOf(false, "transfer_expired"), r.answer(id).drop(2))
        assertNull(r.player.state.value.current)
    }

    @Test
    fun editsToTheQueueNameTheirRevisionAndTheSongTheyMean() {
        val r = rig()
        r.player.play(songs, 0)
        waitFor { r.connect.publisher.currentQueueRevision > 0 }
        val revision = r.connect.publisher.currentQueueRevision
        val stale = r.send(ConnectAction.RemoveQueueItem(2, "s3", revision - 1))
        assertEquals(listOf(false, "stale_revision"), r.answer(stale).drop(2))
        val wrongSong = r.send(ConnectAction.JumpTo(2, "s4"))
        assertEquals(listOf(false, "stale_revision"), r.answer(wrongSong).drop(2))
        val removed = r.send(ConnectAction.RemoveQueueItem(2, "s3", revision))
        assertEquals(true, r.answer(removed)[2])
        assertEquals(listOf("s2", "s4", "s5"), r.player.state.value.upcoming.map { it.song.id })
        val jumped = r.send(ConnectAction.JumpTo(3, "s5"))
        assertEquals(true, r.answer(jumped)[2])
        assertEquals("s5", r.player.state.value.current?.song?.id)
    }

    @Test
    fun remoteVolumeMutesAtZeroAndNeverUnmutesToSilence() {
        val r = rig()
        r.player.setVolume(0.7f)
        r.answer(r.send(ConnectAction.SetVolume(0f)))
        assertEquals(0f to true, r.player.state.value.let { it.volume to it.muted })
        r.answer(r.send(ConnectAction.SetVolume(0f, muted = false)))
        assertTrue("zero stays muted", r.player.state.value.muted)
        r.answer(r.send(ConnectAction.StepVolume(0.05f)))
        assertEquals(0.15f to false, r.player.state.value.let { it.volume to it.muted })
        r.answer(r.send(ConnectAction.SetVolume(0.5f, muted = true)))
        assertEquals(0.5f to true, r.player.state.value.let { it.volume to it.muted })
    }

    @Test
    fun songsAskedForPlayFromTheTappedOneAndRemoteControlOffRefuses() {
        val r = rig()
        val id = r.send(ConnectAction.PlayTracks(listOf("s1", "s2", "s3"), 1))
        assertEquals(true, r.answer(id)[2])
        assertEquals("s2", r.player.state.value.current?.song?.id)
        assertTrue(r.player.state.value.playing)
        val off = rig(enabled = false)
        assertFalse(off.connect.controller.isOnline)
        val refused = runBlocking { off.connect.executor.run(ConnectCommand("x", "phone", "Pixel", 1_000, ConnectAction.Play)) }
        assertEquals("remote_off", refused.errorCode)
        assertFalse(off.player.state.value.playing)
    }

    @Test
    fun fourHundredSongsPutInTheQueueAreAnsweredBeforeEachIsLookedUp() {
        val r = rig(songDelayMs = 100)
        r.player.play(songs, 0)
        val ids = (1..400).map { "n$it" }
        val started = System.nanoTime()
        val id = r.send(ConnectAction.PlayNext(ids))
        waitFor { r.transport.acks.any { it[0] == id } }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(true, r.transport.acks.first { it[0] == id }[2])
        assertTrue("answered in $ms ms, well inside the server's 4 s", ms < 2_000)
        assertEquals(ids, r.player.state.value.upcoming.take(400).map { it.song.id })
        assertEquals("Song n1", r.player.state.value.upcoming.first().song.title)
    }

    @Test
    fun turningRemoteControlOffSignsThisComputerOffAtOnce() {
        val r = rig()
        r.settings.update { it.copy(playback = it.playback.copy(connect = it.playback.connect.copy(enabled = false))) }
        waitFor { r.transport.left == 1 }
        assertFalse(r.connect.controller.isOnline)
    }

    private class MeasuringPlayer(private val inner: SilentPlayer, scope: CoroutineScope) : DesktopPlayer by inner {
        val measuredMs = MutableStateFlow(0L)
        override val state: StateFlow<PlayerState> = combine(inner.state, measuredMs) { s, ms -> if (ms > 0) s.copy(durationMs = ms) else s }
            .stateIn(scope, SharingStarted.Eagerly, inner.state.value)
    }

    @Test
    fun anOutsideSongListedWithNoLengthReportsTheLengthThePlayerMeasures() {
        var measuring: MeasuringPlayer? = null
        val r = rig(wrap = { MeasuringPlayer(it, scope).also { p -> measuring = p } })
        val outside = Song("ext-1", "From Autoplay", artist = "Someone", duration = 0, isExternal = true)
        r.player.play(listOf(outside, songs[0]), 0)
        r.player.pause()
        waitFor { r.transport.reports.any { it.current?.trackId == "ext-1" } }
        assertEquals("no length is known yet", 0L, r.transport.reports.last { it.current?.trackId == "ext-1" }.current!!.durationMs)
        measuring!!.measuredMs.value = 213_000
        waitFor { r.transport.reports.last().current?.durationMs == 213_000L }
        assertEquals("the next song keeps its listed length", 200_000L, r.transport.reports.last { it.queueTracks != null }.queueTracks!![1].durationMs)
    }

    private class OpeningPlayer(private val inner: SilentPlayer, scope: CoroutineScope) : DesktopPlayer by inner {
        val sounding = MutableStateFlow(false)
        override val state: StateFlow<PlayerState> = combine(inner.state, sounding) { s, on -> s.copy(soundPlaying = s.playing && on) }
            .stateIn(scope, SharingStarted.Eagerly, inner.state.value)
    }

    @Test
    fun aTakenOverSongThatIsStillOpeningIsReportedAsWaitingSoOtherDevicesDoNotRunItsClockOn() {
        var opening: OpeningPlayer? = null
        val r = rig(wrap = { OpeningPlayer(it, scope).also { p -> opening = p } })
        val outside = Song("ext-1", "From Autoplay", artist = "Someone", duration = 0, isExternal = true)
        val load = ConnectLoadTransfer(queueTrackIds = listOf("ext-1"), positionMs = 14_000, play = true, current = ConnectNowPlaying(trackId = "ext-1", title = outside.title))
        r.send(ConnectAction.LoadTransfer(load))
        waitFor { r.transport.reports.any { it.playing && it.current?.trackId == "ext-1" } }
        val first = r.transport.reports.first { it.playing && it.current?.trackId == "ext-1" }
        assertTrue("no sound yet, so the place holds at where the music stopped", first.buffering)
        assertEquals(14_000.0, first.positionMs.toDouble(), 500.0)
        opening!!.sounding.value = true
        waitFor { r.transport.reports.last().let { it.playing && !it.buffering } }
    }

    @Test
    fun theReportCarriesMuteSleepAndWhereItCameFrom() {
        val r = rig()
        r.player.play(songs + Song("file:///music/a.flac", "From a file"), 0)
        r.player.setMuted(true)
        r.sleep.start(10)
        waitFor { r.transport.reports.any { it.muted && it.sleepTimer?.kind == ConnectSleepTimer.TIME } }
        val first = r.transport.reports.first { it.queueTrackIds?.size == 6 }
        assertTrue("pressing play here says so", r.transport.reports.first { it.playing }.explicitPlay)
        assertEquals("desktop", first.platform)
        assertEquals("Desk", first.name)
        assertEquals(listOf(5), first.localTrackOffsets)
        assertEquals(6, first.queueCount)
    }

    @Test
    fun movesAndCommandsSayWhatWentWrongInEnglishAndRussian() {
        val en = OctoStrings.current
        assertEquals("Pixel didn't respond. It may be asleep or offline.", ConnectWords.moveFailed(en, "target_unresponsive", "Pixel", "Desk"))
        assertEquals("These songs are only on Desk, so they can't play on Pixel.", ConnectWords.moveFailed(en, "all_tracks_local", "Pixel", "Desk"))
        assertEquals("Queue updated on Pixel. Try again.", ConnectWords.commandFailed(en, "stale_revision", "Pixel"))
        assertEquals("Playing on Pixel. 1 song stayed on Desk. Sleep timer didn't move to Pixel.", ConnectWords.moved(en, ConnectTransferResult(ok = true, skippedLocalCount = 1, sleepTimerDropped = true), "Pixel", "Desk"))
        assertEquals("Playing on this computer", ConnectWords.moved(en, ConnectTransferResult(ok = true), "DESKTOP-K85C9O9", "Pixel", here = true))
        assertEquals("Playback moved to Pixel", ConnectWords.pausedBy(en, "Pixel", PausedBecause.MovedThere))
        assertEquals("Paused here. Pixel started playing", ConnectWords.pausedBy(en, "Pixel", PausedBecause.PlayingThere))
        OctoStrings.setLocale(OctoLocale.Ru)
        val ru = OctoStrings.current
        assertFalse(ConnectWords.commandFailed(ru, "stale_revision", "Pixel").contains("Queue"))
        assertTrue(ConnectWords.moved(ru, ConnectTransferResult(ok = true, skippedLocalCount = 3), "Pixel", "Desk").contains("Pixel"))
        assertEquals("Играет на этом компьютере", ConnectWords.moved(ru, ConnectTransferResult(ok = true), "DESKTOP-K85C9O9", "Pixel", here = true))
    }

    @Test
    fun aMoveHereSaysThisComputerAndNeverItsHostName() {
        val r = rig()
        r.connect.moveHere()
        waitFor { r.notices.isNotEmpty() }
        assertEquals(listOf("Playing on this computer"), r.notices.toList())
        assertNull(r.connect.target.value)
    }

    @Test
    fun musicMovedAwayFromHereControlsWhereItWentAndAnotherDevicesOwnMusicOnlyPausesHere() {
        val r = rig()
        r.player.play(songs, 0)
        r.send(ConnectAction.PauseSystem("playing_elsewhere", "Pixel"))
        waitFor { !r.player.state.value.playing }
        waitFor { r.notices.isNotEmpty() }
        assertEquals(listOf("Paused here. Pixel started playing"), r.notices.toList())
        assertNull("its own music there is no reason to control it", r.connect.target.value)
        r.player.resume()
        r.send(ConnectAction.PauseSystem("transferred", "Pixel"))
        waitFor { r.connect.target.value == "phone" }
        waitFor { !r.player.state.value.playing }
        assertTrue(r.connect.routesControls)
    }
}
