// A slow first play on this computer, on virtual time: a start that keeps loading is waited on
// until just before the server's give-up time while the server hears every 2 s that it goes on, an
// idle player fails it, a move from an older server keeps its old bound, and the person's Cancel or
// own play lets it go with the next play counted as the person's.
package app.winters.octo.desktop.connect

import app.winters.octo.connect.ConnectController
import app.winters.octo.connect.ConnectPublisher
import app.winters.octo.connect.ConnectResult
import app.winters.octo.connect.DeviceAbout
import app.winters.octo.connect.LocalPlayback
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayProblem
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.player.SleepTimer
import app.winters.octo.desktop.queue.ServerQueueSync
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.playback.radioId
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SlowStartTest {
    @get:Rule val temp = TemporaryFolder()

    /**
     * The silent player, made to load (playing, no sound) until [sounding] is turned on; its
     * engine can stop by itself ([engineStopped]) or fail ([fault]) while it still means to play.
     */
    private class Loading(private val inner: SilentPlayer, scope: CoroutineScope) : DesktopPlayer by inner {
        val sounding = MutableStateFlow(false)
        val engineStopped = MutableStateFlow(false)
        val fault = MutableStateFlow<PlayProblem?>(null)
        override val state: StateFlow<PlayerState> = combine(inner.state, sounding, engineStopped, fault) { s, on, stopped, problem ->
            s.copy(playing = s.playing && !stopped, soundPlaying = s.playing && on && !stopped, problem = problem ?: s.problem)
        }.stateIn(scope, SharingStarted.Eagerly, inner.state.value)
    }

    private class Exec(
        val executor: ConnectExecutor,
        val player: Loading,
        val inner: SilentPlayer,
        val pings: MutableList<Long>,
        val marks: MutableList<Long>,
        val clears: MutableList<Long>,
        val began: MutableList<String?>,
        val ended: MutableList<ConnectResult>,
    ) {
        var reply = ConnectAckReply(ok = true)
        var lookupMs = 0L

        fun playEarlier() {
            inner.play(listOf(Song("s9", "Song 9", duration = 200)), 0)
            player.sounding.value = true
        }
    }

    private fun TestScope.exec(markRemoteStart: ((Long) -> Unit)? = null, clearRemoteStart: (() -> Unit)? = null): Exec {
        val inner = SilentPlayer(clock = { testScheduler.currentTime })
        val player = Loading(inner, backgroundScope)
        val settings = SettingsStore(File(temp.newFolder(), "settings.json"), 0)
        val io = StandardTestDispatcher(testScheduler)
        val sync = ServerQueueSync(player, settings, { null }, backgroundScope, io, now = { SERVER + testScheduler.currentTime })
        val pings = mutableListOf<Long>()
        val marks = mutableListOf<Long>()
        val clears = mutableListOf<Long>()
        val began = mutableListOf<String?>()
        val ended = mutableListOf<ConnectResult>()
        var exec: Exec? = null
        val executor = ConnectExecutor(
            player = player,
            queueSync = sync,
            sleep = SleepTimer(player, backgroundScope),
            scope = backgroundScope,
            song = { id ->
                delay(exec!!.lookupMs)
                Song(id, "Song $id", duration = 200)
            },
            station = { _, _ ->
                delay(exec!!.lookupMs)
                Song(radioId("http://radio.test/live", "Test FM"), "Test FM")
            },
            queueRevision = { 0L },
            markRemoteStart = { ms -> marks += ms; markRemoteStart?.invoke(ms) },
            clearRemoteStart = { clears += testScheduler.currentTime; clearRemoteStart?.invoke() },
            claimPlayback = {},
            enabled = { true },
            pauseWhenElsewhere = { true },
            serverNow = { SERVER + testScheduler.currentTime },
            pausedBy = { _, _ -> },
            songsStayed = { _, _ -> },
            monoNow = { testScheduler.currentTime },
            progress = {
                pings += testScheduler.currentTime
                exec!!.reply
            },
            startBegan = { began += it },
            startEnded = { ended += it },
        )
        return Exec(executor, player, inner, pings, marks, clears, began, ended).also { exec = it }
    }

    private fun TestScope.move(giveUp: Boolean = true): ConnectCommand {
        val now = SERVER + testScheduler.currentTime
        val load = ConnectLoadTransfer(
            queueTrackIds = listOf("s1", "s2"),
            expiresAtServerMs = now + 7_500,
            giveUpAtServerMs = if (giveUp) now + 30_300 else null,
        )
        return ConnectCommand("m1", "phone", "Pixel", now, ConnectAction.LoadTransfer(load))
    }

    private fun TestScope.run(e: Exec, command: ConnectCommand): Deferred<ConnectResult> = backgroundScope.async { e.executor.run(command) }

    @Test
    fun aSlowButProgressingStartIsNotGivenUp() = runTest {
        val e = exec()
        e.lookupMs = 12_000
        val answer = run(e, move())
        advanceTimeBy(14_000)
        runCurrent()
        assertFalse("12 s of lookup and 2 s of loading are still progress", answer.isCompleted)
        e.player.sounding.value = true
        advanceTimeBy(500)
        runCurrent()
        assertEquals(ConnectResult.Ok, answer.await())
        assertEquals("s1", e.player.state.value.current?.song?.id)
        assertEquals(listOf<String?>("phone"), e.began)
        assertEquals(listOf(ConnectResult.Ok), e.ended)
    }

    @Test
    fun anIdlePlayerFailsIn2s() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.player.engineStopped.value = true
        advanceTimeBy(1_900)
        runCurrent()
        assertFalse(answer.isCompleted)
        advanceTimeBy(300)
        runCurrent()
        assertEquals("not_playable", answer.await().errorCode)
        assertEquals("the songs stay loaded", "s1", e.player.state.value.current?.song?.id)
        assertFalse(e.player.state.value.playing)
    }

    @Test
    fun aStartStillLoadingIsNotGivenUpAt29_9sAndIsAt30s() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(29_900)
        runCurrent()
        assertFalse(answer.isCompleted)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(ConnectErrorCode.TARGET_SLOW, answer.await().errorCode)
        assertFalse("the start that never sounded is stopped", e.player.state.value.playing)

        val local = exec()
        val take = backgroundScope.async { local.executor.startLocal(ConnectLoadTransfer(queueTrackIds = listOf("s1"))) }
        advanceTimeBy(29_900)
        runCurrent()
        assertFalse("a take-here planned here waits 30 s too", take.isCompleted)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(ConnectErrorCode.TARGET_SLOW, take.await().errorCode)
        assertTrue("a take-here sends no pings", local.pings.isEmpty())
    }

    @Test
    fun progressAcksEvery2sWhileWaiting() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(6_500)
        runCurrent()
        assertEquals(listOf(0L, 2_000L, 4_000L, 6_000L), e.pings)
        e.player.sounding.value = true
        advanceTimeBy(500)
        runCurrent()
        assertTrue(answer.await().ok)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("the pings stop when the start ends", 4, e.pings.size)
    }

    @Test
    fun aMoveWithoutGiveUpAtKeepsTheOldBound() = runTest {
        val e = exec()
        val answer = run(e, move(giveUp = false))
        advanceTimeBy(5_900)
        runCurrent()
        assertFalse(answer.isCompleted)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(ConnectErrorCode.TARGET_SLOW, answer.await().errorCode)
        assertTrue("an older server hears no pings", e.pings.isEmpty())
    }

    @Test
    fun anExpiredProgressReplyStopsTheStartAndUnknownCommandIsIgnored() = runTest {
        val e = exec()
        e.reply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.UNKNOWN_COMMAND)
        val answer = run(e, move())
        advanceTimeBy(4_500)
        runCurrent()
        assertFalse("unknown_command changes nothing", answer.isCompleted)
        e.reply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.TRANSFER_EXPIRED)
        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(answer.await().ok)
        assertFalse("the expired move's start is stopped", e.player.state.value.playing)
    }

    @Test
    fun aProgressReplyAfterSoundStopsNothing() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.player.sounding.value = true
        advanceTimeBy(500)
        runCurrent()
        assertTrue(answer.await().ok)
        e.reply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.TRANSFER_EXPIRED)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(e.player.state.value.playing)
        assertEquals("s1", e.player.state.value.current?.song?.id)
    }

    @Test
    fun aMovesMarkHoldsUntilItEndsAndOtherStartsKeep8s() = runTest {
        val e = exec()
        val answer = run(e, move())
        runCurrent()
        assertEquals(listOf(ConnectPublisher.TRANSFER_START_HOLD_MS), e.marks)
        advanceTimeBy(30_500)
        runCurrent()
        assertFalse(answer.await().ok)
        val clears = e.clears.size
        val play = run(e, ConnectCommand("p1", "phone", "Pixel", SERVER, ConnectAction.PlayTracks(listOf("s1"))))
        advanceTimeBy(2_000)
        runCurrent()
        play.await()
        assertEquals(ConnectPublisher.REMOTE_START_WINDOW_MS, e.marks.last())
        assertTrue(e.clears.size >= clears)
    }

    @Test
    fun cancelOnAControllerDrivenMoveStopsItQuietly() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(5_000)
        runCurrent()
        val clearsBefore = e.clears.size
        e.executor.cancel()
        assertTrue("Cancel clears the mark at once", e.clears.size > clearsBefore)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(ConnectErrorCode.SUPERSEDED, answer.await().errorCode)
        assertFalse("the start is stopped", e.player.state.value.playing)
        assertNull(e.player.state.value.current)
    }

    private fun TestScope.station(): ConnectCommand {
        val now = SERVER + testScheduler.currentTime
        val load = ConnectLoadTransfer(
            current = ConnectNowPlaying(title = "Test FM", kind = ConnectTrackKind.RADIO, stationId = "st1", stationName = "Test FM"),
            expiresAtServerMs = now + 7_500,
            giveUpAtServerMs = now + 30_300,
        )
        return ConnectCommand("m2", "phone", "Pixel", now, ConnectAction.LoadTransfer(load))
    }

    @Test
    fun cancelWhileTheLookupIsOutPlaysNothing() = runTest {
        for (radio in listOf(false, true)) {
            val e = exec()
            e.lookupMs = 12_000
            e.playEarlier()
            val answer = run(e, if (radio) station() else move())
            advanceTimeBy(1_000)
            runCurrent()
            e.executor.cancel()
            advanceTimeBy(100)
            runCurrent()
            assertTrue("Cancel is answered within 100 ms", answer.isCompleted)
            assertEquals(ConnectErrorCode.SUPERSEDED, answer.await().errorCode)
            advanceTimeBy(12_000)
            runCurrent()
            assertEquals("no queue was set", listOf("s9"), e.player.state.value.queue.map { it.song.id })
            assertTrue("nothing was stopped", e.player.state.value.playing)
        }
    }

    @Test
    fun anEngineErrorWhileItStillMeansToPlayFailsAtOnce() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        val song = e.player.state.value.current!!.song
        e.player.fault.value = PlayProblem("This song can't play", song)
        advanceTimeBy(100)
        runCurrent()
        assertTrue("an error for the song it is starting fails at once", answer.isCompleted)
        assertEquals(ConnectResult.failed(ConnectErrorCode.NOT_PLAYABLE, "This song can't play"), answer.await())
    }

    @Test
    fun aLateExpiryAfterSoundPausesHere() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.player.sounding.value = true
        advanceTimeBy(500)
        runCurrent()
        assertTrue(answer.await().ok)
        e.executor.pauseSystem(ConnectAction.PauseSystem(ConnectExecutor.REASON_EXPIRED, null, "another-move"))
        runCurrent()
        assertTrue("another move's expiry pauses nothing", e.player.state.value.playing)
        e.executor.pauseSystem(ConnectAction.PauseSystem(ConnectExecutor.REASON_EXPIRED, null, "m1"))
        runCurrent()
        assertFalse("the move that sounded after the server gave up is paused", e.player.state.value.playing)
        assertEquals("s1", e.player.state.value.current?.song?.id)
    }

    private class Server : ConnectTransport {
        val frames = Channel<ConnectEvent>(Channel.UNLIMITED)
        val reports = mutableListOf<ConnectReport>()

        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
            for (frame in frames) onEvent(frame)
        }

        override suspend fun devices() = ConnectDevices()

        override suspend fun report(report: ConnectReport): ConnectStateReply {
            reports += report
            return ConnectStateReply(ok = true)
        }

        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction) = ConnectCommandReply(accepted = true, commandId = commandId)
        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?) = ConnectAckReply(ok = true)
        override suspend fun progress(commandId: String, fromDeviceId: String?) = ConnectAckReply(ok = true)
        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean) = ConnectTransferResult(ok = true)
        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) = ConnectResumeReply()
        override suspend fun leave() = Unit
    }

    @Test
    fun aPersonsPlayDuringASlowLookupIsReportedExplicit() = runTest {
        val server = Server()
        val controller = ConnectController(backgroundScope, { server }, { ConnectResult.Ok }, { testScheduler.currentTime })
        lateinit var publisher: ConnectPublisher
        val e = exec(markRemoteStart = { publisher.markRemoteStart(it) }, clearRemoteStart = { publisher.clearRemoteStart() })
        publisher = ConnectPublisher(
            controller, backgroundScope, { LocalPlayback(playing = e.inner.state.value.playing) }, { DeviceAbout("Desk", "desktop", "1") },
            { ConnectCapabilities(canReceivePlayback = true) }, { true }, { true }, { }, ConnectPublisher.HEARTBEAT_DESKTOP_MS,
        )
        controller.start()
        server.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(SERVER, "desk", null, 1)))
        runCurrent()
        e.lookupMs = 12_000
        run(e, move())
        advanceTimeBy(2_000)
        runCurrent()
        e.executor.supersede()
        e.inner.play(listOf(Song("s9", "Song 9", duration = 200)), 0)
        publisher.changed()
        runCurrent()
        assertTrue("the person's play here claims the music", server.reports.last { it.playing }.explicitPlay)
    }

    private companion object {
        const val SERVER = 10_000_000L
    }
}
