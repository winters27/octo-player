// The phone's Octo Connect bridge against a pretend server: commands from other devices carried
// out on a stand-in player and answered, a move taken over (or refused when it came too late),
// the server's pauses, a stale queue edit refused, the volume keys stepping the controlled
// device, an account switch signing the old one off, no press while controlling playing here, and
// no once-a-second position check while Connect is offline.
package app.winters.octo.connect

import app.winters.octo.playback.SleepState
import app.winters.octo.playback.SleepTimer
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    private var clock = 1_000L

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

        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?) {
            acks += listOf(commandId, fromDeviceId, ok, errorCode)
        }

        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean) = ConnectTransferResult(ok = true)

        override suspend fun leave() {
            left += 1
        }
    }

    private class FakePhone : PhonePlayer {
        override val now = MutableStateFlow(PhoneNow(loaded = true, queue = listOf(LocalQueueItem("s1", "One"), LocalQueueItem("s2", "Two")), index = 0))
        val plays = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<ServerPlay>()
        @Volatile var quietPauses = 0
        @Volatile var saves = 0

        private fun set(playing: Boolean) {
            now.value = now.value.copy(playing = playing)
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

        override fun seekTo(positionMs: Long) = Unit

        override fun setShuffle(on: Boolean) = Unit

        override fun setRepeat(mode: String) = Unit

        override fun jumpTo(index: Int, trackId: String?): Boolean = false

        override fun moveUpcoming(fromIndex: Int, toIndex: Int): Boolean = true

        override fun remove(index: Int, trackId: String?): Boolean = true

        override fun clearUpcoming() = Unit

        override suspend fun playServerSongs(request: ServerPlay): Boolean {
            requests += request
            set(request.play)
            return true
        }

        override suspend fun addServerSongs(ids: List<String>, next: Boolean): Boolean = true

        override suspend fun playStation(stationId: String?, stationUuid: String?): Boolean = false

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

    private fun rig(prefs: ConnectPrefs = ConnectPrefs(), active: String? = null): Rig {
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
            hooks = ConnectHooks(say = { line, _, _ -> notices += line }),
            appVersion = "test",
            monoNow = { clock },
            startWaitMs = 200,
            attachWaitMs = 200,
            leaveGraceMs = 50,
        )
        connect.attach(phone)
        connect.foreground(true)
        connect.follow(ConnectAccount("a", supported = true, transport = transport))
        transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 10_000, selfDeviceId = "me", activeDeviceId = active, devices = listOf(me, pc))))
        eventually { connect.status.value == ConnectStatus.Online }
        return Rig(connect, transport, phone, notices, sleep)
    }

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
        assertEquals(42_000L, asked.positionMs)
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
}
