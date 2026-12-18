// The shared Connect engine against a pretend server on virtual time: the stream's life, sent
// commands and their answers, commands carried out here, steering another device, the choice
// each row offers, what this device reports, and the Connect words in English and Russian.
package app.winters.octo.connect

import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectCommandAck
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectControllerTest {
    private object End

    private class FakeTransport : ConnectTransport {
        val frames = Channel<Any>(Channel.UNLIMITED)
        var opened = 0
        val commands = mutableListOf<Triple<String, String, ConnectAction>>()
        val acks = mutableListOf<List<Any?>>()
        val reports = mutableListOf<ConnectReport>()
        var accept = true
        var left = 0
        var hold: CompletableDeferred<Unit>? = null
        var failReports = 0
        var ackReply = ConnectAckReply(ok = true)
        var transferHold: CompletableDeferred<Unit>? = null
        val transfers = mutableListOf<Pair<String, String?>>()

        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
            opened += 1
            for (frame in frames) {
                when (frame) {
                    End -> return
                    is Exception -> throw frame
                    is ConnectEvent -> onEvent(frame)
                }
            }
        }

        override suspend fun devices() = ConnectDevices()

        override suspend fun report(report: ConnectReport): ConnectStateReply {
            if (failReports > 0) {
                failReports -= 1
                throw SubsonicException.Unreachable(java.io.IOException("dropped"))
            }
            reports += report
            return ConnectStateReply(ok = true)
        }

        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction): ConnectCommandReply {
            commands += Triple(targetDeviceId, commandId, action)
            hold?.await()
            return if (accept) ConnectCommandReply(accepted = true, commandId = commandId) else ConnectCommandReply(errorCode = "target_offline")
        }

        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?): ConnectAckReply {
            acks += listOf(commandId, fromDeviceId, ok, errorCode)
            return ackReply
        }

        val progress = mutableListOf<Pair<String, String?>>()
        var progressReply = ConnectAckReply(ok = true)

        override suspend fun progress(commandId: String, fromDeviceId: String?): ConnectAckReply {
            progress += commandId to fromDeviceId
            return progressReply
        }

        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean): ConnectTransferResult {
            transfers += toDeviceId to fromDeviceId
            transferHold?.await()
            return ConnectTransferResult(ok = true)
        }

        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) =
            ConnectResumeReply(ok = true, mode = ConnectResumeReply.MOVED)

        override suspend fun leave() {
            left += 1
        }

        fun send(event: ConnectEvent) = frames.trySend(event)
    }

    private val pc = ConnectDevice(
        deviceId = "pc",
        name = "PC",
        playing = true,
        positionMs = 10_000,
        updatedAtServerMs = 1_000,
        revision = 5,
        queueIndex = 350,
        queueCount = 600,
        queueRevision = 9,
        current = ConnectNowPlaying(trackId = "t350", title = "Now", durationMs = 200_000),
        queueTracks = listOf(ConnectQueueRow(349, "t349"), ConnectQueueRow(350, "t350"), ConnectQueueRow(351, "t351")),
        queueTrackIds = (300 until 700).map { "t$it" },
        queueWindowOffset = 300,
    )

    private fun snapshot(vararg devices: ConnectDevice, active: String? = "pc", revision: Long = 1, serverNow: Long = 1_000) =
        ConnectEvent.Snapshot(ConnectDevices(serverNow, "me", active, revision, listOf(ConnectDevice("me", "This")) + devices))

    private class Rig(val scope: TestScope, val transport: FakeTransport, val handled: MutableList<ConnectCommand>, val controller: ConnectController)

    private fun TestScope.rig(onCommand: suspend (ConnectCommand) -> ConnectResult = { ConnectResult.Ok }): Rig {
        val transport = FakeTransport()
        val handled = mutableListOf<ConnectCommand>()
        val controller = ConnectController(
            scope = backgroundScope,
            transport = { transport },
            onCommand = { handled += it; onCommand(it) },
            monoNow = { testScheduler.currentTime },
            random = Random(1),
        )
        return Rig(this, transport, handled, controller)
    }

    private fun TestScope.remote(controller: ConnectController, changes: MutableList<RemoteChange>, failures: MutableList<RemoteFailure>) =
        ConnectRemote(controller, backgroundScope, { testScheduler.currentTime }, { changes += it }, { failures += it })

    @Test
    fun theStreamComesOnlineOnItsSnapshotAndAnUpdateKeepsAQueueItLeftOut() = runTest {
        val r = rig()
        r.controller.start()
        runCurrent()
        assertEquals(ConnectStatus.Connecting, r.controller.status.value)
        r.transport.send(snapshot(pc))
        runCurrent()
        assertEquals(ConnectStatus.Online, r.controller.status.value)
        assertEquals("me", r.controller.view.value.selfDeviceId)
        r.transport.send(ConnectEvent.Devices(ConnectDevices(2_000, null, "pc", 1, listOf(pc.copy(queueTrackIds = null, queueTracks = null, playing = false)))))
        runCurrent()
        val kept = r.controller.view.value.device("pc")!!
        assertEquals(400, kept.queueTrackIds!!.size)
        assertFalse(kept.playing)
        assertEquals("me", r.controller.view.value.selfDeviceId)
    }

    @Test
    fun aDroppedStreamGoesOfflineFirstThenRetriesWithBackoffAndARefusedSignInStopsForGood() = runTest {
        val r = rig()
        val seen = mutableListOf<Pair<ConnectStatus, Int>>()
        r.controller.addViewListener { seen += r.controller.status.value to it.devices.size }
        r.controller.start()
        r.transport.send(snapshot(pc))
        r.transport.frames.trySend(End)
        runCurrent()
        assertEquals(ConnectStatus.Offline, r.controller.status.value)
        assertEquals(ConnectStatus.Offline to 0, seen.last())
        assertEquals(1, r.transport.opened)
        advanceTimeBy(1_300)
        runCurrent()
        assertEquals(2, r.transport.opened)
        r.transport.frames.trySend(SubsonicException.WrongCredentials("no"))
        runCurrent()
        assertEquals(ConnectStatus.Stopped, r.controller.status.value)
        assertEquals(ConnectStopReason.SignedOut, r.controller.stopReason)
        r.controller.resume()
        advanceTimeBy(60_000)
        assertEquals(2, r.transport.opened)
    }

    @Test
    fun aRevokedDeviceStopsAndNeverReconnects() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        r.transport.send(ConnectEvent.Revoked("session_revoked"))
        runCurrent()
        assertEquals(ConnectStopReason.Revoked, r.controller.stopReason)
        advanceTimeBy(120_000)
        assertEquals(1, r.transport.opened)
    }

    @Test
    fun aCommandWaitsForItsAnswerGivesUpAfterFourSecondsAndSaysWhyARefusalHappened() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val answered = CompletableDeferred<ConnectResult>()
        backgroundScope.launchAndComplete(answered) { r.controller.command("pc", ConnectAction.Next) }
        runCurrent()
        val id = r.transport.commands.single().second
        r.transport.send(ConnectEvent.CommandAck(ConnectCommandAck(id, "pc", ok = true)))
        runCurrent()
        assertTrue(answered.await().ok)
        assertEquals(id, answered.await().commandId)

        val silent = CompletableDeferred<ConnectResult>()
        backgroundScope.launchAndComplete(silent) { r.controller.command("pc", ConnectAction.Next) }
        advanceTimeBy(ConnectController.ACK_TIMEOUT_MS + 1)
        runCurrent()
        assertEquals("timeout", silent.await().errorCode)

        r.transport.accept = false
        assertEquals("target_offline", r.controller.command("pc", ConnectAction.Next).errorCode)
        r.controller.stop()
        assertEquals("not_connected", r.controller.command("pc", ConnectAction.Next).errorCode)
    }

    @Test
    fun commandsHereRunOnceInOrderAreAnsweredToTheirSenderAndASystemPauseIsNotAnswered() = runTest {
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val r = rig { command ->
            if (command.action is ConnectAction.PlayNext) gate.await()
            order += command.action.type
            ConnectResult.Ok
        }
        r.controller.start()
        r.transport.send(snapshot(pc))
        val cmd = { id: String, action: ConnectAction -> ConnectEvent.Command(ConnectCommand(id, "phone", "Phone", 0, action)) }
        r.transport.send(cmd("a", ConnectAction.PlayNext(listOf("z"))))
        r.transport.send(cmd("b", ConnectAction.Next))
        r.transport.send(cmd("b", ConnectAction.Next))
        r.transport.send(cmd("s", ConnectAction.PauseSystem("transferred", "PC")))
        runCurrent()
        assertEquals(listOf("pauseSystem"), order)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("pauseSystem", "playNext", "next"), order)
        assertEquals(listOf(listOf<Any?>("a", "phone", true, null), listOf<Any?>("b", "phone", true, null)), r.transport.acks)
    }

    @Test
    fun theSeenListForgetsOnlyAfterSixtyFourAndASwitchedAccountForgetsAll() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        repeat(65) { r.transport.send(ConnectEvent.Command(ConnectCommand("c$it", "pc", "PC", 0, ConnectAction.Next))) }
        r.transport.send(ConnectEvent.Command(ConnectCommand("c1", "pc", "PC", 0, ConnectAction.Next)))
        r.transport.send(ConnectEvent.Command(ConnectCommand("c0", "pc", "PC", 0, ConnectAction.Next)))
        runCurrent()
        assertEquals(66, r.handled.size)
        r.controller.switchAccount()
        assertEquals(1, r.transport.left)
        assertEquals(ConnectStatus.Off, r.controller.status.value)
    }

    @Test
    fun progressRunsOnThisDevicesClockAndAServerClockThatJumpsNeverMovesTheBar() {
        val anchor = ConnectClock.anchorFor(pc, serverNowMs = 3_000, monoMs = 100)
        assertEquals(12_000, anchor.positionMs)
        assertEquals(17_000, ConnectClock.positionAt(pc, anchor, 5_100))
        val skewed = ConnectClock.anchorFor(pc.copy(updatedAtServerMs = 9_999_999), serverNowMs = 3_000, monoMs = 100)
        assertEquals(10_000, skewed.positionMs)
        assertEquals(200_000, ConnectClock.positionAt(pc, anchor, 10_000_000))
        assertEquals(12_000, ConnectClock.positionAt(pc.copy(playing = false), anchor, 9_000))
        assertEquals(12_000, ConnectClock.positionAt(pc.copy(online = false), anchor, 9_000))
        assertEquals(21_500, ConnectClock.positionAt(pc.copy(playbackRate = 2f), ConnectAnchor(12_000, 0), 4_750))
    }

    @Test
    fun aSeekShowsAtOnceHoldsUntilTheDeviceCatchesUpAndBatchesToOneCommandPerEightyMs() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val remote = remote(r.controller, mutableListOf(), mutableListOf())
        remote.control("pc")
        for (s in 1..10) remote.seek(s * 5_000L)
        assertEquals(50_000, remote.snapshot()!!.positionMs)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf<ConnectAction>(ConnectAction.Seek(5_000), ConnectAction.Seek(50_000)), r.transport.commands.map { it.third })
        assertEquals(51_000, remote.snapshot()!!.positionMs)
        advanceTimeBy(ConnectClock.SEEK_SETTLE_MS)
        runCurrent()
        assertTrue("the hold ends after 1.5 s", remote.snapshot()!!.positionMs != 52_500L)
    }

    @Test
    fun aSeekOrVolumeThatArrivesWhileTheLastWaitsForItsAnswerIsStillSent() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val remote = remote(r.controller, mutableListOf(), mutableListOf())
        remote.control("pc")
        val held = CompletableDeferred<Unit>()
        r.transport.hold = held
        remote.seek(5_000)
        remote.seek(6_000)
        advanceTimeBy(ConnectRemote.BATCH_MS + 1)
        runCurrent()
        assertEquals(listOf<ConnectAction>(ConnectAction.Seek(5_000), ConnectAction.Seek(6_000)), r.transport.commands.map { it.third })
        remote.seek(9_000)
        advanceTimeBy(1_000)
        runCurrent()
        remote.setVolume(0.2f)
        advanceTimeBy(ConnectRemote.BATCH_MS + 1)
        runCurrent()
        remote.setVolume(0.7f)
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse("every answer is still held open", held.isCompleted)
        val sent = r.transport.commands.map { it.third }
        assertEquals("the end of the drag is sent", ConnectAction.Seek(9_000), sent.filterIsInstance<ConnectAction.Seek>().last())
        assertEquals("the last volume is sent", 0.7f, sent.filterIsInstance<ConnectAction.SetVolume>().last().volume, 0.0001f)
        held.complete(Unit)
        advanceTimeBy(ConnectController.ACK_TIMEOUT_MS + 1)
        runCurrent()
    }

    @Test
    fun rowsThatComeUnderTheSameQueueRevisionAreTaken() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val remote = remote(r.controller, mutableListOf(), mutableListOf())
        remote.control("pc")
        val moved = listOf(ConnectQueueRow(390, "t390"), ConnectQueueRow(391, "t391"), ConnectQueueRow(392, "t392"))
        val next = pc.copy(queueIndex = 391, revision = 6, queueTrackIds = null, localTrackOffsets = null, queueTracks = moved)
        r.transport.send(ConnectEvent.Devices(ConnectDevices(2_000, null, "pc", 1, listOf(next))))
        runCurrent()
        val kept = r.controller.view.value.device("pc")!!
        assertEquals(moved, kept.queueTracks)
        assertEquals("the ids it left out are kept", 400, kept.queueTrackIds!!.size)
        assertEquals("the row playing there is found", 1, remote.snapshot()!!.rowIndex)
    }

    @Test
    fun thisDevicesOwnLeaveKeepsControlAndReadsAsReconnecting() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val changes = mutableListOf<RemoteChange>()
        val remote = remote(r.controller, changes, mutableListOf())
        remote.control("pc")
        remote.snapshot()
        r.controller.leave()
        runCurrent()
        assertEquals(1, r.transport.left)
        assertEquals("pc", remote.targetId)
        assertEquals(RemoteChange.Reconnecting, changes.last())
        assertTrue(remote.snapshot()!!.reconnecting)
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        assertEquals("pc", remote.targetId)
        assertFalse(remote.snapshot()!!.reconnecting)
        assertTrue(changes.none { it is RemoteChange.Lost })
    }

    @Test
    fun aLeaveGoesThroughTheServerItIsGivenAndAFreshSignInMayStartAgain() = runTest {
        val transport = FakeTransport()
        var on = true
        val controller = ConnectController(backgroundScope, { transport.takeIf { on } }, { ConnectResult.Ok }, { testScheduler.currentTime }, Random(1))
        controller.start()
        transport.send(snapshot(pc))
        runCurrent()
        on = false
        controller.leave(via = transport)
        runCurrent()
        assertEquals("Remote control turned off still signs this device off", 1, transport.left)

        on = true
        controller.start()
        transport.send(ConnectEvent.Revoked("session_revoked"))
        runCurrent()
        assertEquals(ConnectStopReason.Revoked, controller.stopReason)
        controller.resume()
        assertEquals(ConnectStatus.Stopped, controller.status.value)
        controller.forgetStop()
        controller.resume()
        runCurrent()
        assertEquals(ConnectStatus.Connecting, controller.status.value)
    }

    @Test
    fun aFailedCommandUndoesItsGuessAndRetriesUnderTheSameIdOrAsThePlayMeant() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val failures = mutableListOf<RemoteFailure>()
        val remote = remote(r.controller, mutableListOf(), failures)
        remote.control("pc")
        val pending = CompletableDeferred<ConnectResult>()
        backgroundScope.launchAndComplete(pending) { remote.togglePlay() }
        runCurrent()
        assertFalse("paused at once", remote.snapshot()!!.device.playing)
        advanceTimeBy(ConnectController.ACK_TIMEOUT_MS + 1)
        runCurrent()
        assertEquals("timeout", pending.await().errorCode)
        assertTrue("the guess is undone", remote.snapshot()!!.device.playing)
        val retry = CompletableDeferred<ConnectResult>()
        backgroundScope.launchAndComplete(retry) { failures.single().retry!!.invoke() }
        runCurrent()
        assertEquals(ConnectAction.Pause, r.transport.commands.last().third)

        r.transport.commands.clear()
        val late = CompletableDeferred<ConnectResult>()
        backgroundScope.launchAndComplete(late) { remote.next() }
        advanceTimeBy(ConnectController.ACK_TIMEOUT_MS + 1)
        runCurrent()
        val again = CompletableDeferred<ConnectResult>()
        backgroundScope.launchAndComplete(again) { failures.last().retry!!.invoke() }
        runCurrent()
        assertEquals(r.transport.commands[0].second, r.transport.commands[1].second)
    }

    @Test
    fun controlHoldsThroughThisDevicesOwnDropAndEndsWhenTheDeviceIsGoneAfterReconnecting() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val changes = mutableListOf<RemoteChange>()
        val remote = remote(r.controller, changes, mutableListOf())
        remote.control("pc")
        remote.snapshot()
        r.transport.frames.trySend(End)
        runCurrent()
        assertEquals("pc", remote.targetId)
        val frozen = remote.snapshot()!!
        assertTrue(frozen.reconnecting)
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(RemoteChange.Reconnecting, changes.last())
        assertEquals(frozen.positionMs, remote.snapshot()?.positionMs ?: frozen.positionMs)
        r.transport.send(snapshot())
        runCurrent()
        assertEquals("the first snapshot after reconnecting starts a fresh wait", "pc", remote.targetId)
        advanceTimeBy(ConnectRemote.LOST_AFTER_MS + 1)
        runCurrent()
        assertNull(remote.targetId)
        assertEquals(RemoteChange.Lost(null, "pc", "PC", null, null, null), changes.last())
    }

    @Test
    fun controlIsHandedBackAfterTenMinutesPausedOrFiveAwayWhilePaused() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc.copy(playing = false)))
        runCurrent()
        val changes = mutableListOf<RemoteChange>()
        val remote = remote(r.controller, changes, mutableListOf())
        remote.control("pc")
        advanceTimeBy(ConnectRemote.IDLE_UNLATCH_MS - 60_000)
        assertEquals("pc", remote.targetId)
        advanceTimeBy(120_000)
        assertNull(remote.targetId)
        assertEquals(RemoteChange.HandedBack("pc", "PC"), changes.last())

        remote.control("pc")
        remote.setAway(true)
        advanceTimeBy(ConnectRemote.AWAY_UNLATCH_MS + ConnectRemote.UNLATCH_CHECK_MS)
        assertNull(remote.targetId)
    }

    @Test
    fun comingBackAfterFiveMinutesAwayHandsControlBackEvenIfNoCheckRanMeanwhile() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc.copy(playing = false)))
        runCurrent()
        var clock = 0L
        val changes = mutableListOf<RemoteChange>()
        val remote = ConnectRemote(r.controller, backgroundScope, { clock }, { changes += it })
        remote.control("pc")
        remote.setAway(true)
        clock += 60_000
        remote.setAway(false)
        assertEquals("a minute away keeps control", "pc", remote.targetId)
        remote.setAway(true)
        clock += ConnectRemote.AWAY_UNLATCH_MS + 1_000
        remote.setAway(false)
        assertNull(remote.targetId)
        assertEquals(RemoteChange.HandedBack("pc", "PC"), changes.last())
    }

    @Test
    fun musicMovedAwayFromHereControlsTheDeviceItWentToButAnExpiredMoveOrAnotherDevicesOwnMusicDoesNot() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc, ConnectDevice("tv", "TV")))
        runCurrent()
        val remote = remote(r.controller, mutableListOf(), mutableListOf())
        val pause = { id: String, from: String, reason: String -> ConnectEvent.Command(ConnectCommand(id, from, "PC", 0, ConnectAction.PauseSystem(reason, "PC"))) }
        r.transport.send(pause("x1", "pc", "transfer_expired"))
        r.transport.send(pause("x2", "pc", "playing_elsewhere"))
        runCurrent()
        assertNull("only a real move hands control over", remote.targetId)
        r.transport.send(pause("x3", "pc", "transferred"))
        runCurrent()
        assertEquals("pc", remote.targetId)
        assertEquals("the pause itself still runs here", 3, r.handled.size)
        remote.control("tv")
        r.transport.send(pause("x4", "me", "transferred"))
        runCurrent()
        assertEquals("a move that names this device changes nothing", "tv", remote.targetId)
    }

    @Test
    fun aLongListPlaysOnTheOtherDeviceFromTheTappedSong() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val remote = remote(r.controller, mutableListOf(), mutableListOf())
        remote.control("pc")
        val done = CompletableDeferred<ConnectResult>()
        backgroundScope.launchAndComplete(done) { remote.playTracks((0 until 1000).map { "s$it" }, 450) }
        runCurrent()
        val sent = r.transport.commands.single().third as ConnectAction.PlayTracks
        assertEquals(400, sent.trackIds.size)
        assertEquals("s450", sent.trackIds[sent.startIndex])
        assertEquals(listOf("t351") + (352 until 700).map { "t$it" }, remote.upcomingIds())
    }

    @Test
    fun eachRowOffersTheRightTap() {
        fun choice(d: ConnectDevice, selfPlaying: Boolean = false, target: String? = null, active: String? = null) =
            ConnectChoice.forRow(d, "me", active, selfPlaying, target).tap
        val paused = pc.copy(playing = false)
        val empty = pc.copy(playing = false, current = null)
        assertEquals("a playing device with this one paused or empty is just controlled", ConnectTap.Control, choice(pc))
        assertEquals("both paused, songs loaded on both, is just controlled", ConnectTap.Control, choice(paused))
        assertEquals("both playing asks which is meant", ConnectTap.Choose, choice(pc, selfPlaying = true))
        assertEquals("this one playing and the other paused is just controlled", ConnectTap.Control, choice(paused, selfPlaying = true))
        assertEquals(ConnectTap.MoveThere, choice(empty, selfPlaying = true))
        assertEquals(ConnectTap.MoveThere, choice(empty))
        assertEquals(ConnectTap.None, choice(pc.copy(online = false)))
        assertEquals(ConnectTap.None, choice(pc, target = "pc"))
        assertEquals(ConnectTap.MoveHere, choice(ConnectDevice("me"), active = "pc"))
        assertEquals(ConnectTap.None, choice(ConnectDevice("me"), selfPlaying = true, active = "me"))
        val view = ConnectView(selfDeviceId = "me", activeDeviceId = "pc")
        assertEquals("me", ConnectChoice.moveSource(view, null, selfPlaying = true, selfLoaded = true))
        assertEquals("pc", ConnectChoice.moveSource(view, null, selfPlaying = false, selfLoaded = false))
        assertEquals("tv", ConnectChoice.moveSource(view, "tv", selfPlaying = true, selfLoaded = true))
    }

    @Test
    fun reportsCarryTheQueueOnlyWhenItChangedAndSayWhenPlayWasPressedHere() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var snap = LocalPlayback(queue = (0 until 3).map { LocalQueueItem("a$it", kind = if (it == 2) "local" else "library") }, index = 0)
        var wall = 1_000L
        val paused = mutableListOf<String>()
        val publisher = ConnectPublisher(
            r.controller, backgroundScope, { snap }, { DeviceAbout("Phone", "android", "1.18") },
            { app.winters.octo.subsonic.ConnectCapabilities(canReceivePlayback = true) }, { true }, { true }, { paused += it },
            heartbeatMs = ConnectPublisher.HEARTBEAT_PHONE_MS, wallNow = { wall },
        )
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        val first = r.transport.reports.last()
        assertTrue(first.explicitPlay)
        assertEquals(listOf("a0", "a1", "a2"), first.queueTrackIds)
        assertEquals(listOf(2), first.localTrackOffsets)
        assertFalse(first.queueTracks!![2].playableRemotely)
        snap = snap.copy(volume = 0.4f)
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertNull("an unchanged queue is left out", r.transport.reports.last().queueTrackIds)
        publisher.markRemoteStart()
        snap = snap.copy(playing = false)
        publisher.changed(snap)
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertFalse("a start another device asked for is not a press of play", r.transport.reports.last().explicitPlay)
        wall = 5_000
        snap = snap.copy(queue = snap.queue.reversed())
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals(5_000L, r.transport.reports.last().queueRevision)
    }

    @Test
    fun aSongsLengthBecomingKnownIsReportedOnceAndAWobbleInItIsNot() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var snap = LocalPlayback(current = ConnectNowPlaying(trackId = "x1", title = "Outside"), queue = listOf(LocalQueueItem("x1")), index = 0)
        val publisher = ConnectPublisher(
            r.controller, backgroundScope, { snap }, { DeviceAbout("PC", "desktop", "1") },
            { app.winters.octo.subsonic.ConnectCapabilities() }, { true }, { true }, { }, ConnectPublisher.HEARTBEAT_DESKTOP_MS,
        )
        publisher.connected()
        runCurrent()
        assertEquals(0L, r.transport.reports.last().current!!.durationMs)
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        val settled = r.transport.reports.size
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals("an unchanged snapshot sends nothing", settled, r.transport.reports.size)
        snap = snap.copy(current = snap.current!!.copy(durationMs = 213_000))
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals("the length is reported once it is known", 213_000L, r.transport.reports.last().current!!.durationMs)
        val sent = r.transport.reports.size
        snap = snap.copy(current = snap.current!!.copy(durationMs = 213_400))
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals("a length that only wobbles waits for the next report", sent, r.transport.reports.size)
    }

    @Test
    fun aQueueWhoseReportFailedGoesWithTheNextReport() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var snap = LocalPlayback(queue = (0 until 3).map { LocalQueueItem("a$it") }, index = 0)
        val publisher = ConnectPublisher(
            r.controller, backgroundScope, { snap }, { DeviceAbout("Phone", "android", "1") },
            { app.winters.octo.subsonic.ConnectCapabilities() }, { true }, { true }, { }, ConnectPublisher.HEARTBEAT_PHONE_MS,
        )
        r.transport.failReports = 1
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertTrue("the first report did not arrive", r.transport.reports.isEmpty())
        snap = snap.copy(volume = 0.3f)
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals(listOf("a0", "a1", "a2"), r.transport.reports.single().queueTrackIds)
    }

    @Test
    fun afterADropADeviceThatTookOverPausesThisOneUnlessPlayWasPressedHereOffline() = runTest {
        val r = rig()
        r.controller.start()
        val snap = LocalPlayback(playing = true)
        val paused = mutableListOf<String>()
        ConnectPublisher(
            r.controller, backgroundScope, { snap }, { DeviceAbout("Phone", "android", "1") },
            { app.winters.octo.subsonic.ConnectCapabilities() }, { true }, { true }, { paused += it }, ConnectPublisher.HEARTBEAT_PHONE_MS,
        )
        r.transport.send(snapshot(pc, active = "me", revision = 4))
        r.transport.send(ConnectEvent.Devices(ConnectDevices(0, null, "pc", 5, listOf(pc))))
        runCurrent()
        assertTrue("an ordinary update leaves it to the server's own pause", paused.isEmpty())
        r.transport.send(snapshot(pc, active = "pc", revision = 6))
        runCurrent()
        assertEquals(listOf("PC"), paused)
    }

    @Test
    fun finalReportSendsThePlaceNowAndNeverTriesAgain() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val publisher = phonePublisher(r, { LocalPlayback(playing = true, positionMs = 42_000, queue = listOf(LocalQueueItem("a0")), index = 0) })
        publisher.finalReport()
        assertEquals("the report is answered before finalReport returns", 42_000L, r.transport.reports.single().positionMs)
        r.transport.failReports = 1
        publisher.finalReport()
        advanceTimeBy(ConnectPublisher.PAUSED_HEARTBEAT_MS)
        runCurrent()
        assertEquals("a failed final report is not sent again", 1, r.transport.reports.size)
    }

    private fun phonePublisher(r: Rig, snap: () -> LocalPlayback, heartbeat: Long = ConnectPublisher.HEARTBEAT_PHONE_MS, wall: () -> Long = { 0L }) =
        ConnectPublisher(
            r.controller, r.scope.backgroundScope, snap, { DeviceAbout("Phone", "android", "1") },
            { ConnectCapabilities(canReceivePlayback = true) }, { true }, { true }, { },
            heartbeatMs = heartbeat, wallNow = wall,
        )

    private fun move(id: String, from: String) =
        ConnectEvent.Command(ConnectCommand(id, from, "PC", 0, ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("t1")))))

    private val pcPlace = ConnectPlace(
        baseDeviceId = "x_pc",
        deviceId = "pc",
        name = "PC",
        platform = "windows",
        live = true,
        playing = true,
        session = 7,
        playedAtServerMs = 1_000,
        positionMs = 10_000,
        positionAtServerMs = 1_000,
        current = pc.current,
        queueCount = 600,
    )

    private fun withPlaces(devices: List<ConnectDevice>, places: List<ConnectPlace>?, full: Boolean = true): ConnectEvent {
        val payload = ConnectDevices(1_000, "me", "pc", 1, listOf(ConnectDevice("me", "This", baseDeviceId = "x_me")) + devices, "x_me", places)
        return if (full) ConnectEvent.Snapshot(payload) else ConnectEvent.Devices(payload)
    }

    @Test
    fun staleFrameReconnectsWithin300ms() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        assertEquals(1, r.transport.opened)
        r.transport.send(ConnectEvent.Stale("stale"))
        advanceTimeBy(300)
        runCurrent()
        assertEquals("the stream opens again at once, not after the backoff", 2, r.transport.opened)
        assertEquals(ConnectStatus.Connecting, r.controller.status.value)
        assertEquals(ConnectStopReason.None, r.controller.stopReason)
    }

    @Test
    fun placesStayWhenAnUpdateLeavesThemOutAndTheSelfBaseIsKept() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(withPlaces(listOf(pc.copy(baseDeviceId = "x_pc")), listOf(pcPlace)))
        runCurrent()
        assertEquals("x_me", r.controller.view.value.selfBaseDeviceId)
        assertEquals(listOf(pcPlace), r.controller.view.value.places)
        r.transport.send(ConnectEvent.Devices(ConnectDevices(2_000, null, "pc", 1, listOf(pc), placesUnavailable = true)))
        runCurrent()
        assertEquals("a failed read keeps the places held", listOf(pcPlace), r.controller.view.value.places)
        assertTrue(r.controller.view.value.placesUnavailable)
        assertEquals("x_me", r.controller.view.value.selfBaseDeviceId)
        r.transport.send(ConnectEvent.Devices(ConnectDevices(3_000, null, "pc", 1, listOf(pc), places = emptyList())))
        runCurrent()
        assertEquals(emptyList<ConnectPlace>(), r.controller.view.value.places)
    }

    @Test
    fun moveHereFromTheControllingStripStillMoves() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val held = CompletableDeferred<Unit>()
        r.transport.transferHold = held
        backgroundScope.launch { r.controller.transfer("me", "pc") }
        runCurrent()
        assertTrue(r.controller.selfMoveInFlight)
        r.transport.send(move("t1", "me"))
        runCurrent()
        assertEquals("the move this device asked for plays here", listOf("loadTransfer"), r.handled.map { it.action.type })
        assertEquals(listOf<Any?>("t1", "me", true, null), r.transport.acks.single())
        held.complete(Unit)
        runCurrent()
        assertFalse(r.controller.selfMoveInFlight)
    }

    @Test
    fun lateSelfMoveAfterCancelIsRefused() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        r.transport.transferHold = CompletableDeferred()
        backgroundScope.launch { r.controller.transfer("me", "pc") }
        runCurrent()
        r.controller.cancelSelfMoves()
        r.transport.send(move("t2", "me"))
        r.transport.send(move("t3", "pc"))
        runCurrent()
        assertEquals("only the move another device sent plays", listOf("t3"), r.handled.map { it.commandId })
        assertEquals(listOf<Any?>("t2", "me", false, ConnectErrorCode.SUPERSEDED), r.transport.acks.first())
    }

    @Test
    fun unknownTransferAnswerClaimsPlayback() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var snap = LocalPlayback(queue = listOf(LocalQueueItem("t1")), index = 0)
        val publisher = phonePublisher(r, { snap })
        publisher.markRemoteStart()
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertFalse(r.transport.reports.last().explicitPlay)
        r.transport.send(move("m1", "pc"))
        runCurrent()
        assertFalse("a move the server knew claims nothing", r.transport.reports.last().explicitPlay)
        val before = r.transport.reports.size
        r.transport.ackReply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.UNKNOWN_COMMAND)
        r.transport.send(move("m2", "pc"))
        runCurrent()
        assertEquals(before + 1, r.transport.reports.size)
        assertTrue("an answer the server no longer knew claims the music here", r.transport.reports.last().explicitPlay)
        snap = snap.copy(volume = 0.5f)
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertFalse("the claim ends with an accepted playing report", r.transport.reports.last().explicitPlay)
    }

    @Test
    fun aProgressReplyNeverReachesTheWorkerOrTheUnknownCommandListener() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var claims = 0
        r.controller.addUnknownTransferListener { claims += 1 }
        r.transport.progressReply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.UNKNOWN_COMMAND)
        val command = ConnectCommand("m1", "pc", "PC", 0, ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("t1"), giveUpAtServerMs = 31_000)))
        val reply = r.controller.progress(command)
        runCurrent()
        assertEquals(ConnectErrorCode.UNKNOWN_COMMAND, reply?.errorCode)
        assertEquals(listOf<Pair<String, String?>>("m1" to "pc"), r.transport.progress)
        assertTrue("no answer is sent for a progress ack", r.transport.acks.isEmpty())
        assertTrue("the command worker never sees it", r.handled.isEmpty())
        assertEquals("an unknown_command progress reply claims nothing", 0, claims)
    }

    @Test
    fun aStartFirstPlayingAfter8sIsNotAnExplicitPlay() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var snap = LocalPlayback(queue = listOf(LocalQueueItem("t1")), index = 0)
        val publisher = phonePublisher(r, { snap })
        publisher.markRemoteStart(ConnectPublisher.TRANSFER_START_HOLD_MS)
        advanceTimeBy(9_000)
        runCurrent()
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertFalse("a move's start that first plays after 8 s is still the other device's", r.transport.reports.last().explicitPlay)

        snap = snap.copy(playing = false)
        publisher.changed(snap)
        publisher.markRemoteStart()
        advanceTimeBy(9_000)
        runCurrent()
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertTrue("any other start's mark lasts 8 s", r.transport.reports.last().explicitPlay)

        snap = snap.copy(playing = false)
        publisher.changed(snap)
        publisher.markRemoteStart(ConnectPublisher.TRANSFER_START_HOLD_MS)
        publisher.clearRemoteStart()
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertTrue("a cleared mark makes the next play the person's", r.transport.reports.last().explicitPlay)
    }

    @Test
    fun theStartWaitFollowsTheServersGiveUpTimeElseTheOldBound() {
        val withGiveUp = ConnectLoadTransfer(expiresAtServerMs = 11_000, giveUpAtServerMs = 40_300)
        assertEquals(30_000L, StartWait.waitMs(withGiveUp, fromCommand = true, serverNowMs = 10_000, oldBoundMs = 6_000))
        val old = ConnectLoadTransfer(expiresAtServerMs = 17_500)
        assertEquals(6_000L, StartWait.waitMs(old, fromCommand = true, serverNowMs = 10_000, oldBoundMs = 6_000))
        assertEquals(4_200L, StartWait.waitMs(old, fromCommand = true, serverNowMs = 13_000, oldBoundMs = 6_000))
        assertEquals(6_000L, StartWait.waitMs(ConnectLoadTransfer(), fromCommand = true, serverNowMs = 13_000, oldBoundMs = 6_000))
        assertEquals("a take-here planned here waits 30 s", 30_000L, StartWait.waitMs(withGiveUp, fromCommand = false, serverNowMs = 10_000, oldBoundMs = 6_000))
        assertTrue(StartWait.pings(withGiveUp, fromCommand = true))
        assertFalse("an older server hears no pings", StartWait.pings(old, fromCommand = true))
        assertFalse(StartWait.pings(withGiveUp, fromCommand = false))
        assertFalse(StartWait.pings(withGiveUp.copy(play = false), fromCommand = true))
    }

    @Test
    fun theStartWaitNeverRunsPast30_3sWhateverTheServerNames() {
        val far = ConnectLoadTransfer(expiresAtServerMs = 11_000, giveUpAtServerMs = 130_000)
        assertEquals(30_300L, StartWait.waitMs(far, fromCommand = true, serverNowMs = 10_000, oldBoundMs = 6_000))
    }

    @Test
    fun pingsGoAtOnceThenEveryTwoSecondsAndStopOnAnExpiredReply() = runTest {
        val sent = mutableListOf<Long>()
        var expired = 0
        var reply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.UNKNOWN_COMMAND)
        val job = backgroundScope.launch {
            StartWait.ping({ sent += testScheduler.currentTime; reply }, { expired += 1 })
        }
        runCurrent()
        advanceTimeBy(4_500)
        runCurrent()
        assertEquals(listOf(0L, 2_000L, 4_000L), sent)
        assertEquals("unknown_command is ignored", 0, expired)
        reply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.TRANSFER_EXPIRED)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, expired)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(4, sent.size)
        assertFalse(job.isActive)
    }

    @Test
    fun localStartClaimsPlaybackUntilAPlayingReport() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var snap = LocalPlayback(queue = listOf(LocalQueueItem("t1")), index = 0)
        val publisher = phonePublisher(r, { snap })
        publisher.markRemoteStart()
        publisher.claimPlayback()
        runCurrent()
        assertTrue("nothing is sent while paused", r.transport.reports.isEmpty())
        r.transport.failReports = 1
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        snap = snap.copy(volume = 0.4f)
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertTrue("the claim outlasts a report that did not arrive", r.transport.reports.single().explicitPlay)
        snap = snap.copy(volume = 0.6f)
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertFalse(r.transport.reports.last().explicitPlay)
    }

    @Test
    fun playedOfflineIsReportedWithItsTime() = runTest {
        val r = rig()
        var wall = 100_000L
        var snap = LocalPlayback(queue = listOf(LocalQueueItem("t1")), index = 0, playing = true)
        val publisher = phonePublisher(r, { snap }, wall = { wall })
        r.controller.start()
        r.transport.send(snapshot(pc, serverNow = 500_000))
        runCurrent()
        publisher.connected()
        runCurrent()
        assertFalse(r.transport.reports.last().playedOffline)
        r.transport.frames.trySend(End)
        runCurrent()
        assertEquals(ConnectStatus.Offline, r.controller.status.value)
        wall = 130_000
        publisher.ticked(snap)
        wall = 160_000
        snap = snap.copy(playing = false)
        publisher.changed(snap)
        wall = 200_000
        publisher.ticked(snap)
        advanceTimeBy(1_300)
        runCurrent()
        r.transport.send(snapshot(pc, serverNow = 600_000))
        runCurrent()
        publisher.connected()
        runCurrent()
        val back = r.transport.reports.last()
        assertTrue(back.playedOffline)
        assertEquals("when it last played, on the server's clock", 160_000L + 400_000L, back.playedOfflineAtServerMs)
        snap = snap.copy(volume = 0.2f)
        publisher.changed(snap)
        advanceTimeBy(ConnectPublisher.DEBOUNCE_MS + 1)
        runCurrent()
        assertFalse("said once", r.transport.reports.last().playedOffline)
    }

    @Test
    fun heartbeatsFollowTheAppsPaceWhilePlayingAndAMinuteWhilePausedAndAListSerialOnlyAfterAListStarts() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        var wall = 1_000L
        var snap = LocalPlayback(queue = listOf(LocalQueueItem("t1")), index = 0)
        val publisher = phonePublisher(r, { snap }, heartbeat = ConnectPublisher.HEARTBEAT_DESKTOP_MS, wall = { wall })
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertEquals(10_000, r.transport.reports.last().heartbeatMs)
        assertNull(r.transport.reports.last().listSerial)
        val playing = r.transport.reports.size
        advanceTimeBy(ConnectPublisher.HEARTBEAT_DESKTOP_MS + 1)
        runCurrent()
        assertEquals(playing + 1, r.transport.reports.size)
        snap = snap.copy(playing = false)
        publisher.changed(snap)
        runCurrent()
        assertEquals(60_000, r.transport.reports.last().heartbeatMs)
        val paused = r.transport.reports.size
        advanceTimeBy(ConnectPublisher.PAUSED_HEARTBEAT_MS - 1_000)
        runCurrent()
        assertEquals(paused, r.transport.reports.size)
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(paused + 1, r.transport.reports.size)
        wall = 5_000
        publisher.listStarted()
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertEquals(5_000L, r.transport.reports.last().listSerial)
        assertEquals(8_000L, ConnectPublisher.REMOTE_START_WINDOW_MS)
        assertEquals(20_000L, ConnectPublisher.HEARTBEAT_PHONE_MS)
    }

    @Test
    fun losingATargetOffersPlayHereAtItsRowPlace() = runTest {
        val r = rig()
        r.controller.start()
        val target = pc.copy(baseDeviceId = "x_pc")
        r.transport.send(withPlaces(listOf(target), listOf(pcPlace)))
        runCurrent()
        val changes = mutableListOf<RemoteChange>()
        val remote = remote(r.controller, changes, mutableListOf())
        remote.control("pc")
        remote.snapshot()
        r.transport.send(withPlaces(listOf(target.copy(online = false)), listOf(pcPlace), full = false))
        runCurrent()
        assertEquals("a blip is not a loss", "pc", remote.targetId)
        val kept = pcPlace.copy(deviceId = null, live = false, playing = false, positionMs = 61_000)
        r.transport.send(withPlaces(listOf(target.copy(online = false)), listOf(kept), full = false))
        runCurrent()
        assertNull(remote.targetId)
        val lost = changes.last() as RemoteChange.Lost
        assertEquals(RemoteChange.Lost("x_pc", "pc", "PC", "t350", "Now", 61_000), lost)
        assertTrue(lost.canPlayHere)
    }

    @Test
    fun aTargetGoneFromBothListsIsLostAfterFiveOnlineSecondsWithoutAPlace() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(withPlaces(listOf(pc.copy(baseDeviceId = "x_pc")), emptyList()))
        runCurrent()
        val changes = mutableListOf<RemoteChange>()
        val remote = remote(r.controller, changes, mutableListOf())
        remote.control("pc")
        remote.snapshot()
        r.transport.send(withPlaces(emptyList(), emptyList(), full = false))
        runCurrent()
        advanceTimeBy(ConnectRemote.LOST_AFTER_MS - 500)
        runCurrent()
        assertEquals("pc", remote.targetId)
        advanceTimeBy(1_000)
        runCurrent()
        val lost = changes.last() as RemoteChange.Lost
        assertEquals("x_pc", lost.base)
        assertFalse("a device that kept no place offers no Play here", lost.canPlayHere)
    }

    @Test
    fun ownDropIsNotLost() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(withPlaces(listOf(pc.copy(baseDeviceId = "x_pc")), listOf(pcPlace)))
        runCurrent()
        val changes = mutableListOf<RemoteChange>()
        val remote = remote(r.controller, changes, mutableListOf())
        remote.control("pc")
        remote.snapshot()
        r.transport.frames.trySend(End)
        runCurrent()
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals("pc", remote.targetId)
        assertTrue(changes.none { it is RemoteChange.Lost })
        r.transport.send(withPlaces(listOf(pc.copy(baseDeviceId = "x_pc")), listOf(pcPlace)))
        runCurrent()
        assertEquals("pc", remote.targetId)
        assertFalse(remote.snapshot()!!.reconnecting)
    }

    @Test
    fun ownRevocationIsNotLost() = runTest {
        for (ending in listOf<Any>(ConnectEvent.Revoked("session_revoked"), SubsonicException.NotSubsonic("gateway", 401))) {
            val r = rig()
            r.controller.start()
            r.transport.send(snapshot(pc))
            runCurrent()
            val changes = mutableListOf<RemoteChange>()
            val remote = remote(r.controller, changes, mutableListOf())
            remote.control("pc")
            remote.snapshot()
            r.transport.frames.trySend(ending)
            runCurrent()
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(ConnectStatus.Stopped, r.controller.status.value)
            assertNull("control ends with the sign-in", remote.targetId)
            assertTrue("$ending is never a lost device", changes.none { it is RemoteChange.Lost })
        }
    }

    @Test
    fun liveControlledPositionKeepsMovingWithoutEvents() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        runCurrent()
        val remote = remote(r.controller, mutableListOf(), mutableListOf())
        remote.control("pc")
        val first = remote.snapshot()!!.positionMs
        advanceTimeBy(25_000)
        runCurrent()
        assertEquals("no cap on a live device's clock", first + 25_000, remote.snapshot()!!.positionMs)
    }

    @Test
    fun playSeparatelyNeverSendsExplicitPlayOrClaimsPlayback() = runTest {
        val r = rig()
        r.controller.start()
        r.transport.send(snapshot(pc, active = "pc", revision = 4))
        runCurrent()
        var snap = LocalPlayback(queue = listOf(LocalQueueItem("a0")), index = 0)
        var pauseElsewhere = false
        val paused = mutableListOf<String>()
        val publisher = ConnectPublisher(
            r.controller, backgroundScope, { snap }, { DeviceAbout("Phone", "android", "1.18") },
            { ConnectCapabilities(canReceivePlayback = true) }, { true }, { pauseElsewhere }, { paused += it },
            heartbeatMs = ConnectPublisher.HEARTBEAT_PHONE_MS,
        )

        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertTrue(r.transport.reports.last().playing)
        assertFalse(r.transport.reports.last().explicitPlay)

        publisher.claimPlayback()
        runCurrent()
        assertTrue("claimPlayback stays silent while Play separately is on", r.transport.reports.none { it.explicitPlay })

        // Playing offline then reconnecting with Play separately on never sends explicitPlay.
        r.transport.frames.trySend(End)
        runCurrent()
        assertFalse(r.controller.isOnline)
        snap = snap.copy(playing = false)
        publisher.changed(snap)
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        advanceTimeBy(2_000)
        runCurrent()
        r.transport.send(snapshot(pc, active = "pc", revision = 5))
        runCurrent()
        assertTrue(r.controller.isOnline)
        publisher.connected()
        runCurrent()
        assertTrue(r.transport.reports.last().playing)
        assertTrue(r.transport.reports.none { it.explicitPlay })

        // A pending claim created before enabling Play separately is dropped rather than sent.
        pauseElsewhere = true
        r.transport.frames.trySend(End)
        runCurrent()
        assertFalse(r.controller.isOnline)
        publisher.claimPlayback()
        pauseElsewhere = false
        advanceTimeBy(2_000)
        runCurrent()
        r.transport.send(snapshot(pc, active = "pc", revision = 6))
        runCurrent()
        assertTrue(r.controller.isOnline)
        publisher.connected()
        runCurrent()
        assertTrue(r.transport.reports.none { it.explicitPlay })

        // Turning Play separately off restores explicitPlay on the next play press.
        pauseElsewhere = true
        snap = snap.copy(playing = false)
        publisher.changed(snap)
        snap = snap.copy(playing = true)
        publisher.changed(snap)
        runCurrent()
        assertTrue(r.transport.reports.last().explicitPlay)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun playSeparatelyAdvancesRevisionOnDeltaSoTurningOffLaterNeverCausesPhantomPause() = runTest {
        val r = rig()
        r.controller.start()
        var pauseElsewhere = true
        val paused = mutableListOf<String>()
        ConnectPublisher(
            r.controller, backgroundScope, { LocalPlayback(playing = true) }, { DeviceAbout("Phone", "android", "1.18") },
            { ConnectCapabilities() }, { true }, { pauseElsewhere }, { paused += it },
            heartbeatMs = ConnectPublisher.HEARTBEAT_PHONE_MS,
        )

        // Active here at rev 5 while Play separately is off.
        r.transport.send(snapshot(pc, active = "me", revision = 5))
        runCurrent()
        assertTrue(paused.isEmpty())

        // Turn Play separately on; PC takes over on a delta frame (rev 6).
        pauseElsewhere = false
        r.transport.send(ConnectEvent.Devices(ConnectDevices(2_000, null, "pc", 6, listOf(pc))))
        runCurrent()
        assertTrue(paused.isEmpty())

        // Turn Play separately back off and receive a full reconnect snapshot at rev 6: no phantom pause.
        pauseElsewhere = true
        r.transport.send(snapshot(pc, active = "pc", revision = 6))
        runCurrent()
        assertTrue(paused.isEmpty())
    }

    @Test
    fun songsLeftBehindReadRightInEnglishAndRussian() {
        val en = OctoStrings.forLocale(OctoLocale.En)
        val ru = OctoStrings.forLocale(OctoLocale.Ru)
        assertEquals("1 song stayed on PC.", en.plural("connect.songs_stayed", 1, "device" to "PC"))
        assertEquals("3 songs stayed on PC.", en.plural("connect.songs_stayed", 3, "device" to "PC"))
        assertEquals("1 песня осталась на устройстве «PC».", ru.plural("connect.songs_stayed", 1, "device" to "PC"))
        assertEquals("3 песни остались на устройстве «PC».", ru.plural("connect.songs_stayed", 3, "device" to "PC"))
        assertEquals("5 песен остались на устройстве «PC».", ru.plural("connect.songs_stayed", 5, "device" to "PC"))
        assertEquals("21 песня осталась на устройстве «PC».", ru.plural("connect.songs_stayed", 21, "device" to "PC"))
        assertEquals("Controlling PC", en["connect.controlling_device", "device" to "PC"])
    }

    private fun CoroutineScope.launchAndComplete(target: CompletableDeferred<ConnectResult>, block: suspend () -> ConnectResult) {
        launch { target.complete(block()) }
    }
}
