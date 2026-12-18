// The desktop's Octo Connect bridge against a pretend server: commands from other devices carried
// out on the silent player and answered, a move taken over once it sounds and saved once, a start
// that is too slow or no longer wanted, a pause from the server that saves nothing, the strip's
// take-here, and every control going to the device controlled, never here.
package app.winters.octo.desktop.connect

import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.ConnectOfferFiles
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.RepeatMode
import app.winters.octo.desktop.player.SavedQueue
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.player.SleepTimer
import app.winters.octo.desktop.queue.ServerQueueSync
import app.winters.octo.desktop.server.Connection
import app.winters.octo.desktop.settings.SavedServer
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songJson
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.SleepState
import app.winters.octo.playback.radioId
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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
        val transfers = CopyOnWriteArrayList<String>()
        val transferPairs = CopyOnWriteArrayList<Pair<String, String?>>()
        val resumes = CopyOnWriteArrayList<Pair<String, String?>>()
        @Volatile var left = 0
        @Volatile var ackError: String? = null
        @Volatile var resumeReply = ConnectResumeReply(errorCode = "no_place")
        @Volatile var onTransfer: suspend (String) -> Unit = {}
        @Volatile var onResume: suspend () -> Unit = {}
        @Volatile var transferReply = ConnectTransferResult(ok = true)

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

        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?): ConnectAckReply {
            acks += listOf(commandId, fromDeviceId, ok, errorCode)
            return ConnectAckReply(ok = ackError == null, errorCode = ackError)
        }

        override suspend fun progress(commandId: String, fromDeviceId: String?) = ConnectAckReply(ok = true)

        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean): ConnectTransferResult {
            transfers += toDeviceId
            transferPairs += toDeviceId to fromDeviceId
            onTransfer(toDeviceId)
            return transferReply
        }

        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities): ConnectResumeReply {
            resumes += fromBaseDeviceId to expectTrackId
            onResume()
            return resumeReply
        }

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
        baseDeviceId = "phone-base",
    )

    private fun phonePlace(live: Boolean = true, playing: Boolean = true) = ConnectPlace(
        baseDeviceId = "phone-base",
        deviceId = "phone".takeIf { live },
        name = "Pixel",
        platform = "android",
        live = live,
        playing = playing,
        session = 7,
        playedAtServerMs = 900,
        positionMs = 61_000,
        positionAtServerMs = 900,
        current = ConnectNowPlaying(trackId = "s2", title = "Song 2", artist = "Artist", durationMs = 200_000),
        queueCount = 3,
    )

    @Volatile private var clockShift = 0L

    private fun clock(): Long = System.nanoTime() / 1_000_000 + clockShift

    private fun rig(
        enabled: Boolean = true,
        songDelayMs: Long = 0,
        extensions: List<String> = listOf("octoConnect:1"),
        places: List<ConnectPlace>? = null,
        soundWaitMs: Long = 3_000,
        saveAfterMs: Long = 0,
        station: suspend (String?, String?) -> Song? = { _, _ -> null },
        offerFolder: (Connection) -> File? = { null },
        wrap: (SilentPlayer) -> DesktopPlayer = { it },
    ): Rig {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        server.answerBy("getSong") { request ->
            if (songDelayMs > 0) Thread.sleep(songDelayMs)
            val id = request.url.queryParameter("id").orEmpty()
            server.ok(""""song":${songJson(id, "Song " + id.removePrefix("s"))}""")
        }
        val connection = server.connection(extensions)
        val settings = SettingsStore(File(temp.newFolder(), "settings.json"), 0)
        if (!enabled) settings.update { it.copy(playback = it.playback.copy(connect = it.playback.connect.copy(enabled = false))) }
        val player = SilentPlayer(clock = ::clock)
        val sync = ServerQueueSync(player, settings, { connection }, scope, Dispatchers.Unconfined, saveAfterMs = saveAfterMs, now = { 1_000_000 }).apply {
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
            station = station,
            serverStations = { emptyList() },
            computerName = { "Desk" },
            offerFolder = offerFolder,
            startWaitMs = 200,
            soundWaitMs = soundWaitMs,
            timing = {},
        )
        connect.notices = { notices += it.line }
        connect.start()
        connect.follow(connection)
        val devices = listOf(ConnectDevice("desk", "Desk", platform = "desktop", baseDeviceId = "desk-base"), phone)
        transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(1_000, "desk", null, 1, devices, selfBaseDeviceId = "desk-base", places = places)))
        if (enabled) waitFor { connect.controller.isOnline }
        return Rig(player, transport, connect, sync, settings, sleep, notices)
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue("waited 5 s", what())
    }

    private var next = 0

    private fun Rig.send(action: ConnectAction, serverNow: Long = 1_000, from: String = "phone"): String {
        val id = "c${next++}"
        transport.frames.trySend(ConnectEvent.Command(ConnectCommand(id, from, "Pixel", serverNow, action)))
        return id
    }

    private fun Rig.answer(id: String): List<Any?> {
        waitFor { transport.acks.any { it[0] == id } }
        return transport.acks.first { it[0] == id }
    }

    private fun Rig.answered(id: String) = transport.acks.any { it[0] == id }

    private fun saves() = server.endpoints().count { it == "savePlayQueue" }

    private fun load(ids: List<String>, start: Int = 0, positionMs: Long = 0, positionAtServerMs: Long? = null, expiresAtServerMs: Long? = null) = ConnectLoadTransfer(
        queueTrackIds = ids,
        queueTracks = ids.mapIndexed { i, id -> ConnectQueueRow(i, id, "Song ${id.removePrefix("s")}", durationMs = 200_000) },
        current = ConnectNowPlaying(trackId = ids[start], title = "Song ${ids[start].removePrefix("s")}", durationMs = 200_000),
        startIndex = start,
        positionMs = positionMs,
        positionAtServerMs = positionAtServerMs,
        expiresAtServerMs = expiresAtServerMs,
    )

    private class OpeningPlayer(private val inner: SilentPlayer, scope: CoroutineScope) : DesktopPlayer by inner {
        val sounding = MutableStateFlow(false)
        override val state: StateFlow<PlayerState> = combine(inner.state, sounding) { s, on -> s.copy(soundPlaying = s.playing && on) }
            .stateIn(scope, SharingStarted.Eagerly, inner.state.value)
    }

    private class LaggingPlayer(private val inner: SilentPlayer) : DesktopPlayer by inner {
        val seeks = CopyOnWriteArrayList<Long>()

        override fun restore(saved: SavedQueue) = inner.restore(saved.copy(positionMs = 0))

        override fun seekTo(positionMs: Long) {
            seeks += positionMs
            inner.seekTo(positionMs)
        }
    }

    @Test
    fun aPauseFromTheServerSavesNoQueueButAPauseHereDoes() {
        val r = rig()
        r.player.play(songs, 1)
        waitFor { saves() == 1 }
        clockShift += 20_000
        r.send(ConnectAction.PauseSystem("transferred", "Pixel"))
        waitFor { !r.player.state.value.playing }
        Thread.sleep(300)
        assertEquals("a pause another device made saves nothing", 1, saves())
        assertEquals(listOf("Playback moved to Pixel"), r.notices.toList())
        assertEquals("the music moved, so this computer now controls where it went", "phone", r.connect.target.value)
        r.player.resume()
        r.player.next()
        waitFor { saves() == 2 }
        clockShift += 30_000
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
        r.player.restore(SavedQueue(songs, songs.indices.toList(), 0))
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
    fun aMoveHereTakesTheQueuePlaceAndModesAndSavesItOnceItSounds() {
        val r = rig(saveAfterMs = 10_000)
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
        assertEquals(42_000.0, r.player.positionMs().toDouble(), 1_500.0)
        assertTrue(now.shuffle)
        assertEquals(RepeatMode.All, now.repeat)
        assertEquals(listOf("s1"), now.played.map { it.song.id })
        assertEquals(listOf("s3"), now.upcoming.map { it.song.id })
        assertEquals(SleepState.EndOfSong, r.sleep.state.value)
        waitFor { saves() == 1 }
        waitFor { r.player.state.value.upcoming.first().song.title == "Song 3" }
        Thread.sleep(300)
        assertEquals("one save for the queue taken over", 1, saves())
        assertTrue(r.notices.any { it == "2 songs stayed on Pixel." })
        r.abandonChangesNothing()
    }

    @Test
    fun aMoveThatArrivesTooLateIsRefusedAndNothingPlays() {
        val r = rig()
        val id = r.send(ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("s1"), expiresAtServerMs = 900)), serverNow = 1_000)
        assertEquals(listOf(false, "transfer_expired"), r.answer(id).drop(2))
        assertNull(r.player.state.value.current)
    }

    @Test
    fun onlyLoadTransferWaitsForSound() {
        var opening: OpeningPlayer? = null
        val r = rig(wrap = { OpeningPlayer(it, scope).also { p -> opening = p } })
        r.player.restore(SavedQueue(songs, songs.indices.toList(), 0))
        val play = r.send(ConnectAction.Play)
        assertEquals("a Play is answered after its short wait, sounding or not", true, r.answer(play)[2])
        r.player.pause()
        val move = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"), start = 1)))
        Thread.sleep(800)
        assertFalse("a move is not answered before the music sounds", r.answered(move))
        opening!!.sounding.value = true
        assertEquals(true, r.answer(move)[2])
    }

    @Test
    fun slowStartGoesQuietThenAnswersTargetSlow() {
        val r = rig(soundWaitMs = 600, wrap = { OpeningPlayer(it, scope) })
        val id = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"))))
        assertEquals(listOf(false, "target_slow"), r.answer(id).drop(2))
        assertFalse("the start that never sounded is stopped", r.player.state.value.playing)
        assertNull("its half-loaded queue is dropped", r.player.state.value.current)
    }

    @Test
    fun aPersonsPlayDuringTheWaitAnswersSupersededAndStopsNothing() {
        val r = rig(wrap = { OpeningPlayer(it, scope) })
        val id = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2", "s3"), start = 1)))
        waitFor { r.player.state.value.current?.song?.id == "s2" }
        r.connect.personPlayed(newList = true)
        r.player.play(songs, 4)
        assertEquals(listOf(false, "superseded"), r.answer(id).drop(2))
        Thread.sleep(200)
        assertTrue("the person's play goes on", r.player.state.value.playing)
        assertEquals("s5", r.player.state.value.current?.song?.id)
    }

    private fun Rig.abandonChangesNothing() {
        val before = player.state.value
        connect.executor.abandon()
        Thread.sleep(100)
        val after = player.state.value
        assertEquals("a give-up with nothing in flight keeps the queue", before.queue.map { it.song.id }, after.queue.map { it.song.id })
        assertEquals(before.current?.song?.id, after.current?.song?.id)
        assertEquals("and whether it plays", before.playing, after.playing)
    }

    @Test
    fun aGiveUpAfterAMoveSoundedLeavesTheMusicPlaying() {
        val r = rig()
        val id = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2", "s3"), start = 1)))
        assertEquals(true, r.answer(id)[2])
        r.abandonChangesNothing()
        assertTrue(r.player.state.value.playing)
        assertEquals("s2", r.player.state.value.current?.song?.id)
    }

    @Test
    fun titlesStillArriveAfterALaterPlayTakesOverMidFill() {
        val takeOvers = listOf<(Rig) -> Unit>(
            { it.connect.personPlayed(newList = false) },
            { it.answer(it.send(ConnectAction.JumpTo(1, "s2"))) },
        )
        for (takeOver in takeOvers) {
            val r = rig(songDelayMs = 400)
            val bare = ConnectLoadTransfer(
                queueTrackIds = listOf("s1", "s2", "s3"),
                current = ConnectNowPlaying(trackId = "s1", title = "Song 1", durationMs = 200_000),
            )
            assertEquals(true, r.answer(r.send(ConnectAction.LoadTransfer(bare)))[2])
            takeOver(r)
            waitFor { r.player.state.value.queue.all { it.song.title.isNotEmpty() } }
        }
    }

    @Test
    fun aQueueDoubleClickWhileATakeHereIsInFlightCancelsIt() {
        val r = rig(extensions = listOf("octoConnect:1", "octoConnect:2"), places = listOf(phonePlace(live = false, playing = false)))
        r.player.restore(SavedQueue(songs, songs.indices.toList(), 0))
        waitFor { r.connect.offer.value is ConnectOffer.Resume }
        val reply = CompletableDeferred<Unit>()
        r.transport.onResume = { reply.await() }
        r.transport.resumeReply = ConnectResumeReply(ok = true, mode = ConnectResumeReply.LOCAL, action = load(listOf("s4", "s5")))
        r.connect.offers.tap()
        waitFor { r.connect.controller.selfMoveInFlight }
        r.player.skipTo(r.player.state.value.upcoming[1].key)
        assertFalse("the person's double-click lets the take-here go", r.connect.controller.selfMoveInFlight)
        reply.complete(Unit)
        Thread.sleep(300)
        assertEquals("s3", r.player.state.value.current?.song?.id)
        assertFalse(r.connect.offer.value is ConnectOffer.Moving)
    }

    @Test
    fun aMoveHereNeverNamesThisComputerOnTheDevicesButton() {
        val r = rig()
        val release = CompletableDeferred<Unit>()
        r.transport.onTransfer = { to -> if (to == "desk") release.await() }
        r.connect.moveHere()
        waitFor { r.transport.transfers.contains("desk") }
        assertNull("a move here is not a move to a device named here", r.connect.moving.value)
        assertEquals(DevicesWords("connect.playing_on", "Pixel", lit = true), devicesWords(r.connect.view.value, r.connect.moving.value))
        r.connect.moveHere()
        Thread.sleep(100)
        assertEquals("a second tap while it moves sends nothing more", 1, r.transport.transfers.count { it == "desk" })
        release.complete(Unit)
    }

    @Test
    fun anAccountSwitchNeverDeletesTheLastAccountsPlaces() {
        val folder = temp.newFolder("offers")
        val r = rig(extensions = listOf("octoConnect:1", "octoConnect:2"), places = listOf(phonePlace()), offerFolder = { folder })
        val mine = ConnectOfferFiles(folder, server.address, "winters")
        waitFor { mine.cacheFile.exists() }
        r.connect.follow(Connection(server.client(), SavedServer(server.address, "guest", extensions = listOf("octoConnect:1"))))
        Thread.sleep(500)
        assertTrue("the account switched away from keeps its places for next time", mine.cacheFile.exists())
    }

    private fun Rig.hookRuns(): MutableList<Boolean> {
        val runs = CopyOnWriteArrayList<Boolean>()
        val hook = player.personStarts.listener!!
        player.personStarts.listener = { newList ->
            runs += newList
            hook(newList)
        }
        return runs
    }

    @Test
    fun personPlayHookRunsFromADirectPlayerCall() {
        val r = rig()
        val runs = r.hookRuns()
        r.player.restore(SavedQueue(songs, songs.indices.toList(), 0))
        r.player.togglePlay()
        assertEquals("Play from paused runs the hook once, on the list loaded", listOf(false), runs.toList())
        r.player.togglePlay()
        assertEquals("a pause runs nothing", listOf(false), runs.toList())
        r.player.togglePlay()
        assertEquals("Play once more runs it once more", listOf(false, false), runs.toList())
        r.player.resume()
        assertEquals("Play on music already playing runs nothing", listOf(false, false), runs.toList())
        r.player.play(songs, 2)
        assertEquals("a new list runs it once as a new list", listOf(false, false, true), runs.toList())
    }

    @Test
    fun connectStartsNeverRunThePersonHook() {
        val r = rig()
        val runs = r.hookRuns()
        val move = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"), start = 1)))
        assertEquals("a take-over is not superseded by its own start", true, r.answer(move)[2])
        r.player.pause()
        val play = r.send(ConnectAction.Play)
        assertEquals(true, r.answer(play)[2])
        val tracks = r.send(ConnectAction.PlayTracks(listOf("s3", "s4"), 0))
        assertEquals(true, r.answer(tracks)[2])
        assertEquals("s3", r.player.state.value.current?.song?.id)
        assertTrue("no start another device asked for ran the person hook", runs.isEmpty())
        r.player.pause()
        r.player.resume()
        assertEquals("the person's own Play after them still does", listOf(false), runs.toList())
    }

    @Test
    fun lateLookupAfterTimeoutNeverStartsSound() {
        val r = rig(songDelayMs = 1_500, soundWaitMs = 400)
        val before = saves()
        val id = r.send(ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("s1", "s2"))))
        assertEquals(listOf(false, "target_slow"), r.answer(id).drop(2))
        Thread.sleep(2_000)
        assertNull("the lookup that came back late loads nothing", r.player.state.value.current)
        assertFalse(r.player.state.value.playing)
        assertEquals("and saves nothing", before, saves())
    }

    @Test
    fun aGiveUpWhileTheTakeStillLooksUpLeavesThePersonsMusicPlaying() {
        val r = rig(songDelayMs = 1_500)
        r.player.play(songs, 4)
        waitFor { r.player.state.value.playing }
        val take = scope.async { r.connect.executor.startLocal(ConnectLoadTransfer(queueTrackIds = listOf("s1", "s2"))) }
        Thread.sleep(200)
        r.connect.executor.abandon()
        assertFalse(runBlocking { take.await() }.ok)
        Thread.sleep(200)
        assertTrue("the music already playing goes on", r.player.state.value.playing)
        assertEquals("s5", r.player.state.value.current?.song?.id)
    }

    @Test
    fun aSecondStartSupersedesTheFirst() {
        var opening: OpeningPlayer? = null
        val r = rig(wrap = { OpeningPlayer(it, scope).also { p -> opening = p } })
        val first = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"))))
        waitFor { r.player.state.value.current?.song?.id == "s1" }
        val second = scope.async { r.connect.executor.startLocal(load(listOf("s4", "s5"))) }
        assertEquals(listOf(false, "superseded"), r.answer(first).drop(2))
        opening!!.sounding.value = true
        assertTrue(runBlocking { second.await() }.ok)
        assertEquals("s4", r.player.state.value.current?.song?.id)
        r.abandonChangesNothing()
    }

    @Test
    fun transferExpiredForAnotherMoveStopsNothing() {
        var opening: OpeningPlayer? = null
        val r = rig(wrap = { OpeningPlayer(it, scope).also { p -> opening = p } })
        val slow = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"))))
        waitFor { r.player.state.value.current?.song?.id == "s1" }
        r.send(ConnectAction.PauseSystem("transfer_expired", "Pixel", commandId = slow))
        assertEquals("the backstop for this move stops its start", listOf(false, "target_slow"), r.answer(slow).drop(2))
        assertNull(r.player.state.value.current)
        opening!!.sounding.value = true
        val sounded = r.send(ConnectAction.LoadTransfer(load(listOf("s3", "s4"))))
        assertEquals(true, r.answer(sounded)[2])
        r.send(ConnectAction.PauseSystem("transfer_expired", "Pixel", commandId = "another-move"))
        Thread.sleep(300)
        assertTrue("another move's backstop stops nothing", r.player.state.value.playing)
        assertEquals("s3", r.player.state.value.current?.song?.id)
    }

    @Test
    fun startsAtInterpolatedPlace() {
        val r = rig()
        val id = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"), positionMs = 30_000, positionAtServerMs = -2_000)))
        assertEquals(true, r.answer(id)[2])
        val at = r.player.positionMs()
        assertTrue("started at $at, where the other device's music has got to", at in 33_000..34_500)
        r.abandonChangesNothing()
    }

    @Test
    fun leftoverOver750msIsSeekedOnce() {
        var lagging: LaggingPlayer? = null
        val r = rig(wrap = { LaggingPlayer(it).also { p -> lagging = p } })
        val id = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"), positionMs = 60_000, positionAtServerMs = 1_000)))
        assertEquals(true, r.answer(id)[2])
        Thread.sleep(300)
        assertEquals("one seek puts the place right", 1, lagging!!.seeks.size)
        assertEquals(60_000.0, lagging!!.seeks.single().toDouble(), 1_000.0)
        assertTrue(r.player.positionMs() >= 60_000)
    }

    @Test
    fun radioMoveAnswersOkOnceSounding() {
        var opening: OpeningPlayer? = null
        val stream = Song(radioId("http://radio.test/live", "Test FM"), "Test FM")
        val r = rig(station = { _, _ -> stream }, wrap = { OpeningPlayer(it, scope).also { p -> opening = p } })
        val load = ConnectLoadTransfer(current = ConnectNowPlaying(title = "Test FM", kind = ConnectTrackKind.RADIO, stationId = "st1", stationName = "Test FM"))
        val id = r.send(ConnectAction.LoadTransfer(load))
        Thread.sleep(800)
        assertFalse("no answer before the station sounds", r.answered(id))
        opening!!.sounding.value = true
        assertEquals(true, r.answer(id)[2])
    }

    @Test
    fun localStartClaimsPlaybackUntilAPlayingReport() {
        val r = rig()
        assertTrue(runBlocking { r.connect.executor.startLocal(load(listOf("s1", "s2"), positionMs = 5_000)) }.ok)
        waitFor { r.transport.reports.any { it.playing } }
        assertTrue("the first playing report claims the music", r.transport.reports.first { it.playing }.explicitPlay)
        val seen = r.transport.reports.size
        r.player.seekTo(120_000)
        waitFor { r.transport.reports.size > seen && r.transport.reports.last().playing }
        assertFalse("once claimed, later reports claim nothing", r.transport.reports.last().explicitPlay)
        r.abandonChangesNothing()
    }

    @Test
    fun unknownTransferAnswerClaimsPlayback() {
        val r = rig()
        r.transport.ackError = "unknown_command"
        val id = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"))))
        assertEquals(true, r.answer(id)[2])
        waitFor { r.transport.reports.any { it.playing && it.explicitPlay } }
    }

    @Test
    fun moveHereFromTheControllingStripStillMoves() {
        val r = rig()
        val move = "self-move"
        r.transport.onTransfer = { to ->
            if (to == "desk") {
                r.transport.frames.send(ConnectEvent.Command(ConnectCommand(move, "desk", "Desk", 1_000, ConnectAction.LoadTransfer(load(listOf("s1", "s2"), start = 1)))))
                while (!r.answered(move)) delay(10)
            }
        }
        r.connect.control("phone")
        r.connect.moveHere()
        assertEquals("a move asked for here is carried out", true, r.answer(move)[2])
        assertEquals("s2", r.player.state.value.current?.song?.id)
    }

    @Test
    fun lateSelfMoveAfterCancelIsRefused() {
        val r = rig()
        val release = CompletableDeferred<Unit>()
        r.transport.onTransfer = { to -> if (to == "desk") release.await() }
        r.connect.moveHere()
        waitFor { r.connect.controller.selfMoveInFlight }
        r.connect.personPlayed(newList = true)
        assertFalse("a play here cancels the move it was waiting for", r.connect.controller.selfMoveInFlight)
        val late = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2"))), from = "desk")
        assertEquals(listOf(false, "superseded"), r.answer(late).drop(2))
        assertNull("nothing plays from a move no one waits for", r.player.state.value.current)
        release.complete(Unit)
    }

    @Test
    fun theStripFollowsTheServersOctoConnectVersion() {
        val places = listOf(phonePlace())
        val withPlaces = rig(extensions = listOf("octoConnect:1", "octoConnect:2"), places = places)
        waitFor { withPlaces.connect.offer.value is ConnectOffer.Playing }
        val onlyTwo = rig(extensions = listOf("octoConnect:2"), places = places)
        assertTrue("a server listing only version 2 still has Connect", onlyTwo.connect.supported.value)
        val onlyOne = rig(extensions = listOf("octoConnect:1"), places = places)
        Thread.sleep(300)
        assertEquals("a server without places offers no place", ConnectOffer.None, onlyOne.connect.offer.value)
    }

    @Test
    fun aLostPhoneOffersPlayHereAndTakesItsPlaceHere() {
        val r = rig(extensions = listOf("octoConnect:1", "octoConnect:2"), places = listOf(phonePlace()))
        r.connect.control("phone")
        val gone = listOf(ConnectDevice("desk", "Desk", platform = "desktop", baseDeviceId = "desk-base"))
        r.transport.frames.trySend(ConnectEvent.Devices(ConnectDevices(2_000, "desk", null, 2, gone, selfBaseDeviceId = "desk-base", places = listOf(phonePlace(live = false, playing = false)))))
        waitFor { r.connect.offer.value is ConnectOffer.Lost }
        val lost = (r.connect.offer.value as ConnectOffer.Lost).lost
        assertEquals(61_000L, lost.positionMs)
        assertTrue(lost.canPlayHere)
        r.transport.resumeReply = ConnectResumeReply(ok = true, mode = ConnectResumeReply.LOCAL, action = load(listOf("s1", "s2", "s3"), start = 1, positionMs = 61_000))
        r.connect.offers.tap()
        waitFor { r.player.state.value.playing }
        assertEquals(listOf("phone-base" to "s2"), r.transport.resumes.toList())
        assertEquals("s2", r.player.state.value.current?.song?.id)
        assertTrue(r.player.positionMs() >= 61_000)
        waitFor { r.connect.offer.value == ConnectOffer.None }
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

    @Test
    fun aTakenOverSongThatIsStillOpeningIsReportedAsWaitingSoOtherDevicesDoNotRunItsClockOn() {
        var opening: OpeningPlayer? = null
        val r = rig(wrap = { OpeningPlayer(it, scope).also { p -> opening = p } })
        val outside = Song("ext-1", "From Autoplay", artist = "Someone", duration = 0, isExternal = true)
        val load = ConnectLoadTransfer(queueTrackIds = listOf("ext-1"), positionMs = 14_000, play = true, current = ConnectNowPlaying(trackId = "ext-1", title = outside.title, durationMs = 200_000))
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
        assertEquals("a computer beats every 10 s while playing", 10_000, r.transport.reports.first { it.playing }.heartbeatMs)
    }

    @Test
    fun movesAndCommandsSayWhatWentWrongInEnglishAndRussian() {
        val en = OctoStrings.current
        assertEquals("Pixel didn't respond. It may be asleep or offline.", ConnectWords.moveFailed(en, "target_unresponsive", "Pixel", "Desk"))
        assertEquals("These songs are only on Desk, so they can't play on Pixel.", ConnectWords.moveFailed(en, "all_tracks_local", "Pixel", "Desk"))
        assertEquals("Queue updated on Pixel. Try again.", ConnectWords.commandFailed(en, "stale_revision", "Pixel"))
        assertEquals("Pixel took too long to start, so the music stayed where it was.", ConnectWords.moveFailed(en, "target_slow", "Pixel", "Desk"))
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
    fun startingWordsShowAfter3s() {
        val en = OctoStrings.current
        assertEquals("Moving playback here...", ConnectWords.movingTitle(en, ConnectOffer.Moving(null)))
        assertEquals("Still starting here...", ConnectWords.movingTitle(en, ConnectOffer.Moving(null, slow = true)))
        assertEquals("Moving playback to Pixel...", ConnectWords.movingTitle(en, ConnectOffer.Moving("Pixel")))
        assertEquals("Still starting on Pixel...", ConnectWords.movingTitle(en, ConnectOffer.Moving("Pixel", slow = true)))
        OctoStrings.setLocale(OctoLocale.Ru)
        assertEquals("Еще идет запуск на устройстве «Pixel»...", ConnectWords.movingTitle(OctoStrings.current, ConnectOffer.Moving("Pixel", slow = true)))
    }

    @Test
    fun aMoveHereTooSlowNeverNamesADeviceAndAChosenChangeSaysNothing() {
        val en = OctoStrings.current
        val here = "This device took too long to start, so the music stayed where it was."
        assertEquals(here, ConnectWords.moveFailed(en, "target_slow", "Desk", "Pixel", here = true))
        assertEquals(here, ConnectWords.offerNotice(en, app.winters.octo.connect.OfferNotice("target_slow", null), "Desk"))
        assertEquals("Song can't play", ConnectWords.offerNotice(en, app.winters.octo.connect.OfferNotice("not_playable", null, "Song can't play"), "Desk"))
        assertTrue(ConnectWords.quiet("superseded"))
        assertTrue(ConnectWords.quiet("changed"))
        assertFalse(ConnectWords.quiet("target_slow"))
    }

    @Test
    fun aMoveThatCannotPlaySaysThePlayersWordsAndASlowTargetIsNamed() {
        val en = OctoStrings.current
        assertEquals("This song can't play", ConnectWords.moveFailed(en, "not_playable", "Pixel", "Desk", message = "This song can't play"))
        assertEquals("Playback couldn't move to Pixel.", ConnectWords.moveFailed(en, "not_playable", "Pixel", "Desk", message = " "))
        val r = rig()
        r.transport.transferReply = ConnectTransferResult(errorCode = "not_playable", message = "This song can't play")
        r.connect.moveTo("phone")
        waitFor { r.notices.isNotEmpty() && "This song can't play" in r.notices }
        r.notices.clear()
        r.transport.transferReply = ConnectTransferResult(errorCode = "target_slow")
        r.connect.moveTo("phone")
        waitFor { "Pixel took too long to start, so the music stayed where it was." in r.notices }
    }

    @Test
    fun aPersonsPauseDuringAStartIsAQuietSuperseded() {
        val r = rig(wrap = { OpeningPlayer(it, scope) })
        val id = r.send(ConnectAction.LoadTransfer(load(listOf("s1", "s2", "s3"), start = 1)))
        waitFor { r.player.state.value.current?.song?.id == "s2" && r.player.state.value.playing }
        r.player.pause()
        assertEquals(listOf(false, "superseded"), r.answer(id).drop(2))
        Thread.sleep(200)
        assertFalse("the person's pause holds", r.player.state.value.playing)
        assertNull("the start's queue is dropped", r.player.state.value.current)
        assertTrue("no words", r.notices.isEmpty())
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

    @Test
    fun playSeparatelyReleasesControlAndSendsNonExplicitPlay() {
        val r = rig()
        r.connect.control("phone")
        assertEquals("phone", r.connect.target.value)
        assertTrue(r.connect.routesControls)

        // Turning Play separately on releases remote control.
        r.settings.update { it.copy(playback = it.playback.copy(connect = it.playback.connect.copy(pauseWhenElsewhere = false))) }
        waitFor { r.connect.target.value == null }
        assertFalse(r.connect.routesControls)

        // Starting playback here never sends explicitPlay while Play separately is on.
        r.player.play(songs, 0)
        waitFor { r.transport.reports.any { it.playing } }
        assertFalse(r.transport.reports.last { it.playing }.explicitPlay)

        // Moving playback here while both Phone (active) and this desktop play pulls from Phone, never self.
        r.transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(1_500, "desk", "phone", 2, listOf(ConnectDevice("desk", "Desk", platform = "desktop", playing = true), phone))))
        waitFor { r.connect.view.value.activeDeviceId == "phone" }
        r.connect.moveHere()
        waitFor { r.transport.transferPairs.isNotEmpty() }
        assertEquals("desk" to "phone", r.transport.transferPairs.last())

        // Explicitly choosing Control while Play separately is on steers Phone and pauses local playback quietly.
        r.connect.control("phone")
        assertEquals("phone", r.connect.target.value)
        assertFalse(r.player.state.value.playing)
    }

    @Test
    fun theDevicesButtonIsLitOnlyWhileAnotherLiveDevicePlays() {
        val r = rig()
        val playing = devicesWords(r.connect.view.value, null)
        assertEquals(DevicesWords("connect.playing_on", "Pixel", lit = true), playing)
        val paused = r.connect.view.value.let { v -> v.copy(activeDeviceId = "phone", devices = v.devices.map { if (it.deviceId == "phone") it.copy(playing = false) else it }) }
        assertEquals(DevicesWords("connect.paused_on", "Pixel", lit = false), devicesWords(paused, null))
        assertEquals(DevicesWords("connect.moving_to", "Pixel", lit = false), devicesWords(paused, "Pixel"))
        val offline = r.connect.view.value.let { v -> v.copy(devices = v.devices.map { it.copy(online = false) }) }
        assertNull(devicesWords(offline, null))
    }
}
