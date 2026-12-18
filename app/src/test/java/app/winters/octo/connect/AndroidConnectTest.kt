// The phone's Octo Connect bridge against a pretend server: commands from other devices carried
// out on a stand-in player and answered, a move taken over (or refused when it came too late),
// the server's pauses, a stale queue edit refused, the volume keys stepping the controlled
// device, an account switch signing the old one off, no press while controlling playing here, and
// no once-a-second position check while Connect is offline.
package app.winters.octo.connect

import app.winters.octo.playback.SleepState
import app.winters.octo.playback.SleepTimer
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AndroidConnectTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var clock = 1_000L

    @After
    fun stop() = scope.cancel()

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

        @Volatile var ackReply = ConnectAckReply(ok = true)
        val resumes = CopyOnWriteArrayList<Pair<String, String?>>()
        val transfers = CopyOnWriteArrayList<Pair<String, String?>>()
        @Volatile var resumeReply: suspend () -> ConnectResumeReply = { ConnectResumeReply(ok = true, mode = ConnectResumeReply.MOVED) }
        @Volatile var transferReply: suspend () -> ConnectTransferResult = { ConnectTransferResult(ok = true) }

        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?): ConnectAckReply {
            acks += listOf(commandId, fromDeviceId, ok, errorCode)
            return ackReply
        }

        val progress = CopyOnWriteArrayList<String>()
        @Volatile var progressReply = ConnectAckReply(ok = true)

        override suspend fun progress(commandId: String, fromDeviceId: String?): ConnectAckReply {
            progress += commandId
            return progressReply
        }

        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean): ConnectTransferResult {
            transfers += toDeviceId to fromDeviceId
            return transferReply()
        }

        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities): ConnectResumeReply {
            resumes += fromBaseDeviceId to expectTrackId
            return resumeReply()
        }

        override suspend fun leave() {
            left += 1
        }
    }

    /**
     * A stand-in player with a sounding clock: while it plays and [audible] is on, its place moves
     * on in real time from where it started, as a real player's does once sound comes out.
     */
    private class FakePhone : PhonePlayer {
        override val now = MutableStateFlow(PhoneNow(loaded = true, queue = listOf(LocalQueueItem("s1", "One"), LocalQueueItem("s2", "Two")), index = 0))
        val plays = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<ServerPlay>()
        val positions = CopyOnWriteArrayList<Long>()
        val seeks = CopyOnWriteArrayList<Long>()
        @Volatile var quietPauses = 0
        @Volatile var saves = 0
        @Volatile var abandons = 0
        @Volatile var audible = true
        @Volatile var startedAt = 0L
        @Volatile var startPosition = 0L
        @Volatile var lookup: suspend () -> Unit = {}

        private fun set(playing: Boolean) {
            if (playing && !now.value.playing) startedAt = System.nanoTime()
            now.value = now.value.copy(playing = playing)
        }

        override fun sounding(): SoundRead {
            val playing = now.value.playing && audible
            val moved = if (playing) (System.nanoTime() - startedAt) / 1_000_000 else 0
            return SoundRead(playing = playing, buffering = now.value.playing && !audible, positionMs = startPosition + moved)
        }

        override fun abandonStart() {
            abandons += 1
            set(false)
        }

        fun playing() = set(true)

        override fun play() {
            plays += "play"
            set(true)
        }

        override fun pause() = set(false)

        override fun pauseQuietly() {
            quietPauses += 1
            set(false)
        }

        override fun next() {
            plays += "next"
        }

        override fun previous() {
            plays += "previous"
        }

        override fun seekTo(positionMs: Long) {
            seeks += positionMs
            startPosition = positionMs
            startedAt = System.nanoTime()
        }

        override fun setShuffle(on: Boolean) = Unit

        override fun setRepeat(mode: String) = Unit

        override fun jumpTo(index: Int, trackId: String?): Boolean = false

        override fun moveUpcoming(fromIndex: Int, toIndex: Int): Boolean = true

        override fun remove(index: Int, trackId: String?): Boolean = true

        override fun clearUpcoming() = Unit

        override suspend fun playServerSongs(request: ServerPlay): Boolean {
            lookup()
            if (!request.stillWanted()) return false
            requests += request
            startPosition = request.position()
            positions += startPosition
            startedAt = System.nanoTime()
            val id = request.ids.getOrNull(request.start)
            now.value = now.value.copy(current = id?.let { ConnectNowPlaying(trackId = it, title = it, durationMs = request.current?.durationMs ?: 0) })
            set(request.play)
            return true
        }

        override suspend fun addServerSongs(ids: List<String>, next: Boolean): Boolean = true

        @Volatile var stations = false
        @Volatile var stationLookup: suspend () -> Unit = {}

        override suspend fun playStation(stationId: String?, stationUuid: String?, stillWanted: () -> Boolean): Boolean {
            stationLookup()
            if (!stations || !stillWanted()) return false
            set(true)
            return true
        }

        override fun saveQueueNow() {
            saves += 1
        }
    }

    private class Rig(val connect: AndroidConnect, val transport: FakeTransport, val phone: FakePhone, val notices: MutableList<String>, val sleep: SleepTimer)

    private val pc = ConnectDevice(
        deviceId = "pc",
        name = "Living room PC",
        platform = "desktop",
        playing = true,
        revision = 3,
        updatedAtServerMs = 10_000,
        positionMs = 30_000,
        volume = 0.6f,
        current = ConnectNowPlaying(trackId = "p1", title = "On the PC", durationMs = 200_000),
        capabilities = ConnectCapabilities(canReceivePlayback = true, canControlVolume = true),
    )

    private val me = ConnectDevice(deviceId = "me", name = "Pixel", platform = "android")

    private fun rig(
        prefs: ConnectPrefs = ConnectPrefs(),
        active: String? = null,
        places: List<ConnectPlace>? = null,
        files: ConnectOfferStore? = null,
        startWaitMs: Long = 2_000,
    ): Rig {
        val transport = FakeTransport()
        val phone = FakePhone()
        val notices = CopyOnWriteArrayList<String>()
        val sleep = SleepTimer({ clock }, scope)
        val connect = AndroidConnect(
            settings = ConnectSettings.inMemory(prefs),
            volume = FixedVolume(),
            sleep = sleep,
            scope = scope,
            main = Dispatchers.Unconfined,
            hooks = ConnectHooks(say = { line, _, _ -> notices += line }, log = { line -> logs += line }),
            appVersion = "test",
            monoNow = { clock },
            startWaitMs = startWaitMs,
            attachWaitMs = 200,
            leaveGraceMs = 50,
            io = Dispatchers.Default,
        )
        connect.attach(phone)
        connect.foreground(true)
        connect.follow(ConnectAccount("a", supported = true, transport = transport, hasPlaces = places != null, files = files))
        transport.frames.trySend(
            ConnectEvent.Snapshot(
                ConnectDevices(serverNowMs = 10_000, selfDeviceId = "me", activeDeviceId = active, devices = listOf(me, pc), selfBaseDeviceId = "me-base".takeIf { places != null }, places = places),
            ),
        )
        eventually { connect.status.value == ConnectStatus.Online }
        return Rig(connect, transport, phone, notices, sleep)
    }

    private val logs = CopyOnWriteArrayList<String>()

    private fun command(id: String, action: ConnectAction, serverNowMs: Long = 10_000) =
        ConnectEvent.Command(ConnectCommand(id, "pc", "Living room PC", serverNowMs, action))

    private fun eventually(what: () -> Boolean) {
        repeat(400) {
            if (what()) return
            Thread.sleep(5)
        }
        assertTrue("never came", what())
    }

    private fun ackOf(rig: Rig, id: String): List<Any?> {
        eventually { rig.transport.acks.any { it[0] == id } }
        return rig.transport.acks.first { it[0] == id }
    }

    @Test
    fun positionsAreCheckedOnlyWhileConnectIsOnline() {
        val phone = FakePhone()
        val connect = AndroidConnect(ConnectSettings.inMemory(ConnectPrefs()), FixedVolume(), null, scope, Dispatchers.Unconfined, ConnectHooks(), monoNow = { clock }, leaveGraceMs = 50)
        connect.attach(phone)
        connect.foreground(true)
        phone.playing()
        Thread.sleep(50)
        assertFalse("ticks with no server to hear them", connect.ticking)

        val transport = FakeTransport()
        connect.follow(ConnectAccount("a", supported = true, transport = transport))
        transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 10_000, selfDeviceId = "me", devices = listOf(me))))
        eventually { connect.status.value == ConnectStatus.Online }
        eventually { connect.ticking }

        connect.follow(null)
        eventually { connect.status.value != ConnectStatus.Online }
        eventually { !connect.ticking }
    }

    @Test
    fun aCommandFromAnotherDeviceRunsHereAndIsAnswered() {
        val rig = rig()
        rig.transport.frames.trySend(command("c1", ConnectAction.Play))
        assertEquals(listOf("c1", "pc", true, null), ackOf(rig, "c1"))
        assertEquals(listOf("play"), rig.phone.plays)
        rig.transport.frames.trySend(command("c2", ConnectAction.Next))
        ackOf(rig, "c2")
        assertEquals(listOf("play", "next"), rig.phone.plays)
    }

    @Test
    fun aMoveIsTakenOverSavedOnceAndKeepsItsSleepTimer() {
        val rig = rig()
        val load = ConnectLoadTransfer(
            queueTrackIds = listOf("s1", "s2", "s3"),
            startIndex = 1,
            positionMs = 42_000,
            play = true,
            shuffle = true,
            repeat = "all",
            sleepTimer = ConnectSleepTimer(ConnectSleepTimer.TIME, endsAtServerMs = 10_000 + 600_000),
            expiresAtServerMs = 12_500,
        )
        rig.transport.frames.trySend(command("m1", ConnectAction.LoadTransfer(load)))
        assertEquals(true, ackOf(rig, "m1")[2])
        val asked = rig.phone.requests.single()
        assertEquals(listOf("s1", "s2", "s3"), asked.ids)
        assertEquals(1, asked.start)
        assertEquals(42_000L, asked.position())
        assertEquals(true, asked.shuffle)
        assertEquals("all", asked.repeat)
        assertEquals(1, rig.phone.saves)
        assertTrue(rig.sleep.state.value is SleepState.Counting)
    }

    @Test
    fun aMoveThatArrivesTooLateIsRefusedAndNothingPlays() {
        val rig = rig()
        val load = ConnectLoadTransfer(queueTrackIds = listOf("s1"), expiresAtServerMs = 9_000)
        rig.transport.frames.trySend(command("m2", ConnectAction.LoadTransfer(load)))
        assertEquals(listOf("m2", "pc", false, "transfer_expired"), ackOf(rig, "m2"))
        assertTrue(rig.phone.requests.isEmpty())
        assertEquals(0, rig.phone.saves)
    }

    @Test
    fun theServersPausesStopHereQuietlyOrWithOneLine() {
        val rig = rig()
        rig.phone.playing()
        rig.transport.frames.trySend(command("p1", ConnectAction.PauseSystem("transfer_expired", "Living room PC")))
        eventually { rig.phone.quietPauses == 1 }
        assertTrue(rig.notices.isEmpty())

        rig.phone.playing()
        rig.transport.frames.trySend(command("e1", ConnectAction.PauseSystem("playing_elsewhere", "Living room PC")))
        eventually { rig.phone.quietPauses == 2 }
        eventually { rig.notices.isNotEmpty() }
        assertEquals("Paused here. Living room PC started playing", rig.notices.single())
        assertEquals("its own music there is no reason to control it", null, rig.connect.target.value)

        rig.phone.playing()
        rig.transport.frames.trySend(command("p2", ConnectAction.PauseSystem("transferred", "Living room PC")))
        eventually { rig.phone.quietPauses == 3 }
        eventually { rig.notices.size == 2 }
        assertEquals("Playback moved to Living room PC", rig.notices.last())
        eventually { rig.connect.target.value == "pc" }
        assertTrue("controls now act where the music went", rig.connect.routesControls)
    }

    @Test
    fun aMoveHereSaysThisPhoneAndNeverItsName() {
        val rig = rig(active = "pc")
        rig.connect.moveHere()
        eventually { rig.notices.isNotEmpty() }
        assertEquals(listOf("Playing on this phone"), rig.notices.toList())
        assertEquals(
            "Играет на этом телефоне",
            ConnectWords.moved(app.winters.octo.i18n.OctoStrings.forLocale(app.winters.octo.i18n.OctoLocale.Ru), ConnectTransferResult(ok = true), "Pixel", "PC", here = true),
        )
    }

    @Test
    fun withPauseElsewhereOffMusicHereKeepsPlaying() {
        val rig = rig(ConnectPrefs(pauseWhenElsewhere = false))
        rig.phone.playing()
        rig.transport.frames.trySend(command("e1", ConnectAction.PauseSystem("playing_elsewhere", "Living room PC")))
        rig.transport.frames.trySend(command("e2", ConnectAction.Next))
        ackOf(rig, "e2")
        assertEquals(0, rig.phone.quietPauses)
        assertTrue(rig.phone.now.value.playing)
    }

    @Test
    fun anEditOfAnOlderQueueIsRefused() {
        val rig = rig()
        rig.transport.frames.trySend(command("q1", ConnectAction.MoveQueueItem(0, 1, expectedQueueRevision = 1)))
        assertEquals(listOf("q1", "pc", false, "stale_revision"), ackOf(rig, "q1"))
    }

    @Test
    fun aPressWhileControllingNeverPlaysHere() {
        val rig = rig(active = "pc")
        rig.connect.control("pc")
        assertTrue(rig.connect.routesControls)
        rig.connect.togglePlay()
        rig.connect.next()
        eventually { rig.transport.commands.size == 2 }
        assertEquals(setOf("pc" to ConnectAction.TogglePlay, "pc" to ConnectAction.Next), rig.transport.commands.toSet())
        assertTrue(rig.phone.plays.isEmpty())
        assertFalse(rig.phone.now.value.playing)
    }

    @Test
    fun theVolumeKeysStepTheControlledDeviceByFivePercent() {
        val rig = rig(active = "pc")
        assertFalse(rig.connect.volumeKey(up = true))
        rig.connect.control("pc")
        assertTrue(rig.connect.volumeKey(up = true))
        eventually { rig.transport.commands.isNotEmpty() }
        val sent = rig.transport.commands.single().second as ConnectAction.SetVolume
        assertEquals(0.65f, sent.volume, 0.001f)
        assertEquals(65, rig.connect.hud.value?.percent)
        assertEquals("Living room PC", rig.connect.hud.value?.name)
    }

    @Test
    fun earbudsGoingInWaitWhileAnotherDevicePlays() {
        val idle = rig()
        assertFalse(idle.connect.anotherDevicePlays())
        val busy = rig(active = "pc")
        assertTrue(busy.connect.anotherDevicePlays())
    }

    @Test
    fun goingIdleSignsOffButKeepsTheDeviceControlledForWhenThePhoneIsBack() {
        val rig = rig(active = "pc")
        rig.connect.control("pc")
        rig.connect.detach(rig.phone)
        rig.connect.foreground(false)
        eventually { rig.transport.left == 1 }
        Thread.sleep(50)
        assertEquals("pc", rig.connect.target.value)
        assertTrue("reads as reconnecting", rig.connect.remoteNow.value?.reconnecting == true)
        assertTrue("no line saying it went offline", rig.notices.isEmpty())

        rig.connect.foreground(true)
        rig.transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 11_000, selfDeviceId = "me", activeDeviceId = "pc", devices = listOf(me, pc))))
        eventually { rig.connect.status.value == ConnectStatus.Online }
        assertEquals("pc", rig.connect.target.value)
        eventually { rig.connect.remoteNow.value?.reconnecting == false }
    }

    @Test
    fun turningRemoteControlOffSignsThisPhoneOffAtOnce() {
        val rig = rig()
        rig.connect.settings.setEnabled(false)
        eventually { rig.transport.left == 1 }
        eventually { rig.connect.status.value == ConnectStatus.Off }
    }

    @Test
    fun aSignInTheServerEndedStartsAgainOnceThePersonSignsInAnew() {
        val rig = rig()
        rig.transport.frames.trySend(ConnectEvent.Revoked("session_revoked"))
        eventually { rig.connect.status.value == ConnectStatus.Stopped }
        rig.connect.follow(ConnectAccount("a", supported = true, transport = rig.transport))
        Thread.sleep(100)
        assertEquals("the same sign-in stays stopped", ConnectStatus.Stopped, rig.connect.status.value)

        rig.connect.signInRenewed()
        rig.transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 11_000, selfDeviceId = "me", devices = listOf(me, pc))))
        eventually { rig.connect.status.value == ConnectStatus.Online }

        rig.connect.signInRenewed()
        Thread.sleep(50)
        rig.transport.frames.trySend(ConnectEvent.Revoked("session_revoked"))
        rig.transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 12_000, selfDeviceId = "me", devices = listOf(me, pc))))
        eventually { rig.connect.status.value == ConnectStatus.Online && rig.connect.controller.stopReason == ConnectStopReason.None }

        rig.transport.frames.trySend(ConnectEvent.Revoked("session_revoked"))
        eventually { rig.connect.status.value == ConnectStatus.Stopped }
        rig.connect.follow(ConnectAccount("a", supported = true, transport = rig.transport, signIn = Any()))
        rig.transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 13_000, selfDeviceId = "me", devices = listOf(me, pc))))
        eventually { rig.connect.status.value == ConnectStatus.Online }
    }

    @Test
    fun theEngineRunsOnePieceOfWorkAtATime() = runBlocking {
        val inside = AtomicInteger()
        val most = AtomicInteger()
        List(8) {
            launch(AndroidConnect.ENGINE) {
                most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                Thread.sleep(20)
                inside.decrementAndGet()
            }
        }.joinAll()
        assertEquals(1, most.get())
    }

    @Test
    fun anotherAccountSignsThisPhoneOffTheLastOne() {
        val rig = rig()
        rig.connect.follow(ConnectAccount("b", supported = true, transport = FakeTransport()))
        eventually { rig.transport.left == 1 }
    }

    private fun load(id: String = "m1", positionAtServerMs: Long? = null, current: ConnectNowPlaying? = null) = ConnectLoadTransfer(
        queueTrackIds = listOf("s1", "s2"),
        positionMs = 30_000,
        positionAtServerMs = positionAtServerMs,
        current = current,
        expiresAtServerMs = 10_000 + 7_500,
    ).let { command(id, ConnectAction.LoadTransfer(it)) }

    private fun noAckFor(rig: Rig, id: String, ms: Long) {
        Thread.sleep(ms)
        assertTrue("$id was answered before the music sounded", rig.transport.acks.none { it[0] == id })
    }

    @Test
    fun onlyLoadTransferWaitsForSound() {
        val rig = rig()
        rig.phone.audible = false
        rig.transport.frames.trySend(command("p1", ConnectAction.Play))
        assertEquals(true, ackOf(rig, "p1")[2])
        rig.phone.pause()
        rig.transport.frames.trySend(load("m1"))
        noAckFor(rig, "m1", 800)
        rig.phone.audible = true
        assertEquals(listOf("m1", "pc", true, null), ackOf(rig, "m1"))
    }

    @Test
    fun slowStartGoesQuietThenAnswersTargetSlow() {
        val rig = rig(startWaitMs = 600)
        rig.phone.audible = false
        rig.transport.frames.trySend(load("m1"))
        assertEquals(listOf("m1", "pc", false, ConnectErrorCode.TARGET_SLOW), ackOf(rig, "m1"))
        assertEquals("the start it made was stopped", 1, rig.phone.abandons)
        assertFalse(rig.phone.now.value.playing)
        assertEquals("nothing saved for a start that never sounded", 0, rig.phone.saves)
    }

    @Test
    fun aPersonsPlayDuringTheWaitAnswersSupersededAndStopsNothing() {
        val rig = rig()
        rig.phone.audible = false
        rig.transport.frames.trySend(load("m1"))
        eventually { rig.phone.requests.isNotEmpty() }
        rig.connect.personPlayed(newList = true)
        assertEquals(listOf("m1", "pc", false, ConnectErrorCode.SUPERSEDED), ackOf(rig, "m1"))
        assertEquals("a person's play is left alone", 0, rig.phone.abandons)
        assertTrue(rig.phone.now.value.playing)
    }

    @Test
    fun aSecondStartSupersedesTheFirst() {
        val rig = rig()
        rig.phone.audible = false
        rig.transport.frames.trySend(load("m1"))
        eventually { rig.phone.requests.size == 1 }
        scope.launch { rig.connect.executor.startLocal(ConnectLoadTransfer(queueTrackIds = listOf("s9"))) }
        assertEquals(listOf("m1", "pc", false, ConnectErrorCode.SUPERSEDED), ackOf(rig, "m1"))
        eventually { rig.phone.requests.size == 2 }
    }

    @Test
    fun transferExpiredForAnotherMoveStopsNothing() {
        val rig = rig()
        rig.phone.audible = false
        rig.transport.frames.trySend(load("m1"))
        eventually { rig.phone.requests.isNotEmpty() }
        rig.transport.frames.trySend(command("x1", ConnectAction.PauseSystem("transfer_expired", null, commandId = "another-move")))
        Thread.sleep(200)
        assertEquals(0, rig.phone.abandons)
        assertEquals(0, rig.phone.quietPauses)
        assertTrue(rig.transport.acks.none { it[0] == "m1" })
        rig.transport.frames.trySend(command("x2", ConnectAction.PauseSystem("transfer_expired", null, commandId = "m1")))
        assertEquals(listOf("m1", "pc", false, ConnectErrorCode.TRANSFER_EXPIRED), ackOf(rig, "m1"))
        assertTrue(rig.phone.abandons >= 1)
    }

    @Test
    fun startsAtInterpolatedPlace() {
        val rig = rig()
        rig.transport.frames.trySend(load("m1", positionAtServerMs = 9_000, current = ConnectNowPlaying(trackId = "s1", title = "One", durationMs = 200_000)))
        assertEquals(true, ackOf(rig, "m1")[2])
        assertEquals("30 s plus the second since then", 31_000L, rig.phone.positions.single())
    }

    @Test
    fun thePlaceIsReadRightBeforePlayAtThePlayersRate() {
        val rig = rig()
        rig.phone.now.value = rig.phone.now.value.copy(speed = 2f)
        rig.phone.lookup = { clock += 1_000 }
        rig.transport.frames.trySend(load("m1", positionAtServerMs = 9_000, current = ConnectNowPlaying(trackId = "s1", title = "One", durationMs = 200_000)))
        ackOf(rig, "m1")
        assertEquals("30 s plus the 2 s since then, at twice the speed, counting the lookup", 34_000L, rig.phone.positions.single())
    }

    @Test
    fun aRadioMoveLetGoDuringTheStationLookupNeverSounds() {
        val rig = rig()
        rig.phone.stations = true
        rig.phone.stationLookup = { rig.connect.personPlayed(newList = true) }
        val radio = ConnectLoadTransfer(current = ConnectNowPlaying(title = "Jazz", kind = ConnectTrackKind.RADIO, stationId = "st1", stationName = "Jazz"), expiresAtServerMs = 17_500)
        rig.transport.frames.trySend(command("r1", ConnectAction.LoadTransfer(radio)))
        assertEquals(listOf("r1", "pc", false, ConnectErrorCode.SUPERSEDED), ackOf(rig, "r1"))
        assertFalse("the station never started", rig.phone.now.value.playing)
    }

    @Test
    fun theStripGivingUpWhileAStoredPlaceLoadsStopsIt() {
        val rig = rig()
        rig.phone.audible = false
        val loaded = scope.async { rig.connect.executor.startLocal(ConnectLoadTransfer(queueTrackIds = listOf("s1"))) }
        eventually { rig.phone.now.value.playing }
        Thread.sleep(100)
        rig.connect.executor.abandon()
        assertFalse(runBlocking { loaded.await() }.ok)
        eventually { rig.phone.abandons == 1 }

        val looking = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.phone.lookup = {
            looking.complete(Unit)
            release.await()
        }
        rig.phone.audible = true
        rig.phone.playing()
        val stillLooking = scope.async { rig.connect.executor.startLocal(ConnectLoadTransfer(queueTrackIds = listOf("s2"))) }
        runBlocking { looking.await() }
        rig.connect.executor.abandon()
        assertFalse(runBlocking { stillLooking.await() }.ok)
        release.complete(Unit)
        Thread.sleep(200)
        assertEquals("a give-up during the lookup stops nothing", 1, rig.phone.abandons)
        assertTrue("the earlier music plays on", rig.phone.now.value.playing)
        assertEquals("nothing from the start was set", 1, rig.phone.requests.size)
    }

    @Test
    fun aGiveUpWhileTheTakeStillLooksUpLeavesThePersonsMusicPlaying() {
        val rig = rig()
        rig.phone.now.value = rig.phone.now.value.copy(current = ConnectNowPlaying(trackId = "s5", title = "s5"))
        rig.phone.playing()
        val looking = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.phone.lookup = {
            looking.complete(Unit)
            release.await()
        }
        val take = scope.async { rig.connect.executor.startLocal(ConnectLoadTransfer(queueTrackIds = listOf("s1", "s2"))) }
        runBlocking { looking.await() }
        rig.connect.executor.abandon()
        assertFalse(runBlocking { take.await() }.ok)
        release.complete(Unit)
        Thread.sleep(200)
        assertTrue("the music already playing goes on", rig.phone.now.value.playing)
        assertEquals("s5", rig.phone.now.value.current?.trackId)
        assertEquals("nothing was stopped", 0, rig.phone.abandons)
        assertTrue("nothing from the take was set", rig.phone.requests.isEmpty())
    }

    @Test
    fun aCarTakeOfMusicThatChangedThereAsksForNoWords() {
        val rig = rig(places = listOf(place("pc-base", live = false, playing = false)))
        eventually { rig.connect.offer.value is ConnectOffer.Resume }
        rig.transport.resumeReply = { ConnectResumeReply(ok = false, errorCode = ConnectErrorCode.CHANGED) }
        assertEquals("the car's Home row reloads instead", null, runBlocking { rig.connect.takeShownHere() })
    }

    @Test
    fun leftoverOver750msIsSeekedOnce() {
        val rig = rig()
        val slow = object : PhonePlayer by rig.phone {
            override suspend fun playServerSongs(request: ServerPlay): Boolean {
                val ok = rig.phone.playServerSongs(request)
                rig.phone.startPosition = 0
                return ok
            }
        }
        rig.connect.attach(slow)
        rig.transport.frames.trySend(load("m1", positionAtServerMs = 9_000, current = ConnectNowPlaying(trackId = "s1", title = "One", durationMs = 200_000)))
        assertEquals(true, ackOf(rig, "m1")[2])
        assertEquals("one seek to where the music is", 1, rig.phone.seeks.size)
        assertEquals(31_000.0, rig.phone.seeks.single().toDouble(), 500.0)
    }

    @Test
    fun radioMoveAnswersOkOnceSounding() {
        val rig = rig()
        rig.phone.stations = true
        rig.phone.audible = false
        val radio = ConnectLoadTransfer(current = ConnectNowPlaying(title = "Jazz", kind = ConnectTrackKind.RADIO, stationId = "st1", stationName = "Jazz"), expiresAtServerMs = 17_500)
        rig.transport.frames.trySend(command("r1", ConnectAction.LoadTransfer(radio)))
        noAckFor(rig, "r1", 600)
        rig.phone.audible = true
        assertEquals(true, ackOf(rig, "r1")[2])
    }

    @Test
    fun localStartClaimsPlaybackUntilAPlayingReport() {
        val rig = rig()
        val started = runBlocking { rig.connect.executor.startLocal(ConnectLoadTransfer(queueTrackIds = listOf("s1"), positionMs = 5_000)) }
        assertTrue(started.ok)
        eventually { rig.transport.reports.any { it.playing && it.explicitPlay } }
        val claimed = rig.transport.reports.indexOfFirst { it.playing && it.explicitPlay }
        Thread.sleep(100)
        rig.phone.now.value = rig.phone.now.value.copy(positionMs = 90_000)
        rig.connect.publisher.ticked()
        eventually { rig.transport.reports.size > claimed + 1 }
        assertFalse("the claim ends once a playing report was taken", rig.transport.reports.drop(claimed + 1).any { it.explicitPlay })
    }

    @Test
    fun unknownTransferAnswerClaimsPlayback() {
        val rig = rig()
        rig.transport.ackReply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.UNKNOWN_COMMAND)
        rig.transport.frames.trySend(load("m1"))
        ackOf(rig, "m1")
        eventually { rig.transport.reports.any { it.playing && it.explicitPlay } }
    }

    @Test
    fun moveHereFromTheControllingStripStillMoves() {
        val rig = rig(active = "pc")
        rig.connect.control("pc")
        rig.transport.transferReply = {
            rig.transport.frames.trySend(ConnectEvent.Command(ConnectCommand("t1", "me", "Pixel", 10_000, ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("p1"), expiresAtServerMs = 17_500)))))
            eventually { rig.transport.acks.any { it[0] == "t1" } }
            ConnectTransferResult(ok = true)
        }
        rig.connect.moveHere()
        assertEquals(listOf("t1", "me", true, null), ackOf(rig, "t1"))
        assertEquals(listOf("p1"), rig.phone.requests.single().ids)
    }

    @Test
    fun lateSelfMoveAfterCancelIsRefused() {
        val rig = rig(active = "pc")
        rig.transport.transferReply = {
            rig.connect.personPlayed(newList = false)
            Thread.sleep(50)
            rig.transport.frames.trySend(ConnectEvent.Command(ConnectCommand("t2", "me", "Pixel", 10_000, ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("p1"), expiresAtServerMs = 17_500)))))
            eventually { rig.transport.acks.any { it[0] == "t2" } }
            ConnectTransferResult(ok = true)
        }
        rig.connect.moveHere()
        assertEquals(listOf("t2", "me", false, ConnectErrorCode.SUPERSEDED), ackOf(rig, "t2"))
        assertTrue(rig.phone.requests.isEmpty())
    }

    private fun place(base: String, live: Boolean, playing: Boolean, session: Long = 5, positionMs: Long = 95_000, deviceId: String? = "pc", playedAt: Long = 9_000) = ConnectPlace(
        baseDeviceId = base,
        deviceId = deviceId,
        name = "Living room PC",
        platform = "desktop",
        live = live,
        playing = playing,
        session = session,
        playedAtServerMs = playedAt,
        positionMs = positionMs,
        positionAtServerMs = playedAt,
        current = ConnectNowPlaying(trackId = "p1", title = "On the PC", durationMs = 200_000),
    )

    private fun devicesEvent(rig: Rig, vararg places: ConnectPlace, devices: List<ConnectDevice> = listOf(me, pc)) {
        rig.transport.frames.trySend(ConnectEvent.Devices(ConnectDevices(serverNowMs = 11_000, selfDeviceId = "me", activeDeviceId = "pc", devices = devices, selfBaseDeviceId = "me-base", places = places.toList())))
    }

    @Test
    fun losingATargetOffersPlayHereAtItsRowPlace() {
        val rig = rig(active = "pc", places = listOf(place("pc-base", live = true, playing = true)))
        rig.connect.control("pc")
        devicesEvent(rig, place("pc-base", live = false, playing = false, positionMs = 95_000), devices = listOf(me, pc.copy(baseDeviceId = "pc-base")))
        eventually { rig.connect.offer.value is ConnectOffer.Lost }
        val lost = (rig.connect.offer.value as ConnectOffer.Lost).lost
        assertEquals("pc-base", lost.base)
        assertEquals(95_000L, lost.positionMs)
        assertTrue(lost.canPlayHere)
        assertTrue("the lost moment is logged", logs.any { it.startsWith("connect-timing lost ") })
    }

    @Test
    fun ownDropIsNotLost() {
        val rig = rig(active = "pc", places = listOf(place("pc-base", live = true, playing = true)))
        rig.connect.control("pc")
        rig.transport.frames.close()
        eventually { rig.connect.status.value != ConnectStatus.Online }
        Thread.sleep(300)
        assertFalse(rig.connect.offer.value is ConnectOffer.Lost)
        assertEquals("pc", rig.connect.target.value)
    }

    @Test
    fun ownRevocationIsNotLost() {
        val rig = rig(active = "pc", places = listOf(place("pc-base", live = true, playing = true)))
        rig.connect.control("pc")
        rig.transport.frames.trySend(ConnectEvent.Revoked("session_revoked"))
        eventually { rig.connect.status.value == ConnectStatus.Stopped }
        Thread.sleep(300)
        assertFalse(rig.connect.offer.value is ConnectOffer.Lost)
    }

    @Test
    fun systemResumeWithFreshRowsOfMusicElsewhereHolds() {
        val busy = rig(places = listOf(place("pc-base", live = true, playing = true)))
        eventually { busy.connect.offer.value is ConnectOffer.Playing }
        assertTrue(busy.connect.holdsSystemStart())
        val idle = rig(places = listOf(place("pc-base", live = false, playing = false)))
        eventually { idle.connect.offer.value is ConnectOffer.Resume }
        assertFalse(idle.connect.holdsSystemStart())
    }

    @Test
    fun carConnectWhileConnectingHoldsWhenCachedRowsShowMusicElsewhere() {
        val cached = CachedPlaces(serverNowMs = 10_000, deviceWallMs = System.currentTimeMillis(), selfBase = "me-base", places = listOf(place("pc-base", live = true, playing = true)))
        val connect = AndroidConnect(ConnectSettings.inMemory(ConnectPrefs()), FixedVolume(), null, scope, Dispatchers.Unconfined, ConnectHooks(), monoNow = { clock }, leaveGraceMs = 50, io = Dispatchers.Default)
        connect.attach(FakePhone())
        connect.foreground(true)
        connect.follow(ConnectAccount("a", supported = true, transport = FakeTransport(), hasPlaces = true, files = MemoryStore(cached)))
        eventually { connect.offer.value is ConnectOffer.Playing }
        assertFalse("not online yet", connect.status.value == ConnectStatus.Online)
        assertTrue(connect.holdsSystemStart())
    }

    @Test
    fun systemResumeNeverWaits() {
        val connect = AndroidConnect(ConnectSettings.inMemory(ConnectPrefs()), FixedVolume(), null, scope, Dispatchers.Unconfined, ConnectHooks(), monoNow = { clock }, leaveGraceMs = 50, io = Dispatchers.Default)
        connect.attach(FakePhone())
        connect.foreground(true)
        connect.follow(ConnectAccount("a", supported = true, transport = FakeTransport(), hasPlaces = true))
        val began = System.nanoTime()
        connect.holdsSystemStart()
        assertTrue("answered at once while Connect is still on its way", (System.nanoTime() - began) / 1_000_000 < 100)
    }

    @Test
    fun systemResumeNeverClaimsPlayback() {
        val rig = rig()
        rig.connect.systemStarted()
        rig.phone.play()
        eventually { rig.transport.reports.any { it.playing } }
        assertFalse(rig.transport.reports.first { it.playing }.explicitPlay)
        rig.phone.pause()
        eventually { rig.transport.reports.last().playing.not() }
        rig.phone.play()
        eventually { rig.transport.reports.count { it.playing } >= 2 }
        assertTrue("a person's play still claims the music", rig.transport.reports.last { it.playing }.explicitPlay)
    }

    @Test
    fun widgetPlayWithNothingLoadedTakesANotLiveResume() {
        val rig = rig(places = listOf(place("pc-base", live = false, playing = false)))
        eventually { rig.connect.offer.value is ConnectOffer.Resume }
        assertTrue(runBlocking { rig.connect.systemResume() })
        assertEquals(listOf("pc-base" to "p1"), rig.transport.resumes.toList())
    }

    @Test
    fun widgetPlayNeverTakesALivePlayingOffer() {
        val rig = rig(places = listOf(place("pc-base", live = true, playing = true)))
        eventually { rig.connect.offer.value is ConnectOffer.Playing }
        assertFalse(runBlocking { rig.connect.systemResume() })
        assertTrue(rig.transport.resumes.isEmpty())
    }

    @Test
    fun playSeparatelyReleasesControlSkipsSystemStartHoldAndNeverClaimsPlayback() {
        val rig = rig(active = "pc", places = listOf(place("pc-base", live = true, playing = true)))
        eventually { rig.connect.holdsSystemStart() }

        rig.connect.control("pc")
        assertTrue(rig.connect.routesControls)

        // Turning Play separately on releases remote control and stops holding automatic starts.
        rig.connect.settings.setPauseWhenElsewhere(false)
        eventually { !rig.connect.routesControls }
        assertFalse(rig.connect.holdsSystemStart())

        // Playing locally with Play separately on never sends explicitPlay.
        rig.phone.play()
        eventually { rig.transport.reports.any { it.playing } }
        assertFalse(rig.transport.reports.last { it.playing }.explicitPlay)

        // Moving playback here while both PC (active) and this phone play pulls from PC, never self.
        rig.connect.moveHere()
        eventually { rig.transport.transfers.isNotEmpty() && rig.connect.moving.value == null }
        assertEquals("me" to "pc", rig.transport.transfers.last())

        // Explicitly choosing Control while Play separately is on steers PC and pauses local audio quietly.
        rig.connect.control("pc")
        assertTrue(rig.connect.routesControls)
        eventually { !rig.phone.now.value.playing }
        assertEquals(1, rig.phone.quietPauses)
        assertTrue(rig.connect.holdsSystemStart())
    }

    @Test
    fun connectAndPlacesFollowTheSettingTheServerAndTheSignIn() {
        val rig = rig(places = emptyList())
        eventually { rig.connect.offers.input().connect && rig.connect.offers.input().hasPlaces }
        rig.connect.settings.setEnabled(false)
        eventually { !rig.connect.offers.input().connect }
        val old = rig(places = null)
        eventually { old.connect.offers.input().connect }
        assertFalse("a server without octoConnect 2 keeps no places", old.connect.offers.input().hasPlaces)
        old.connect.follow(null)
        eventually { !old.connect.offers.input().connect }
    }

    private class MemoryStore(private var cache: CachedPlaces? = null) : ConnectOfferStore {
        private var keys: List<String> = emptyList()
        override fun readCache() = cache
        override fun writeCache(cache: CachedPlaces) {
            this.cache = cache
        }
        override fun deleteCache() {
            cache = null
        }
        override fun readDismissed() = keys
        override fun writeDismissed(keys: List<String>) {
            this.keys = keys
        }
        override fun forget() {
            cache = null
            keys = emptyList()
        }
    }
}
