// A slow first play on the phone, on virtual time: a start that keeps loading is waited on until
// just before the server's give-up time while the server hears every 2 s that it goes on, an idle
// player or a player error fails it, a move from an older server keeps its old bound, the person's
// Cancel (at once, even mid-lookup), own play or pause lets it go quietly, an expiry mid-lookup
// leaves the earlier music alone, a late expiry after sound pauses here, and the car's lead row
// reports a start as played once it begins.
package app.winters.octo.connect

import app.winters.octo.i18n.OctoStrings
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
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SlowStartTest {
    /** A player on the test clock: it loads until [sound] is called, then its place moves on. */
    private class Phone(private val clock: () -> Long) : PhonePlayer {
        override val now = MutableStateFlow(PhoneNow(loaded = true))
        var lookupMs = 0L
        var loading = true
        var idle = false
        var stations = false
        var soundFrom = 0L
        var abandons = 0
        var quietPauses = 0
        var saves = 0

        fun sound() {
            loading = false
            soundFrom = clock()
        }

        fun goIdle() {
            idle = true
        }

        fun playEarlier() {
            now.value = now.value.copy(current = ConnectNowPlaying(trackId = "s9", title = "s9"), playing = true)
            loading = false
        }

        override fun sounding(): SoundRead {
            val sounds = now.value.playing && !loading && !idle
            return SoundRead(playing = sounds, buffering = now.value.playing && loading && !idle, positionMs = if (sounds) clock() - soundFrom else 0)
        }

        override fun abandonStart() {
            abandons += 1
            now.value = now.value.copy(playing = false)
        }

        override fun play() {
            now.value = now.value.copy(playing = true)
        }

        override fun pause() {
            now.value = now.value.copy(playing = false)
        }

        override fun pauseQuietly() {
            quietPauses += 1
            pause()
        }

        override fun next() = Unit
        override fun previous() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun setShuffle(on: Boolean) = Unit
        override fun setRepeat(mode: String) = Unit
        override fun jumpTo(index: Int, trackId: String?) = false
        override fun moveUpcoming(fromIndex: Int, toIndex: Int) = true
        override fun remove(index: Int, trackId: String?) = true
        override fun clearUpcoming() = Unit

        override suspend fun playServerSongs(request: ServerPlay): Boolean {
            delay(lookupMs)
            if (!request.stillWanted()) return false
            val id = request.ids[request.start]
            now.value = now.value.copy(current = ConnectNowPlaying(trackId = id, title = id), playing = request.play)
            return true
        }

        override suspend fun addServerSongs(ids: List<String>, next: Boolean) = true
        override suspend fun playStation(stationId: String?, stationUuid: String?, stillWanted: () -> Boolean): Boolean {
            delay(lookupMs)
            if (!stations || !stillWanted()) return false
            now.value = now.value.copy(current = ConnectNowPlaying(trackId = stationId, title = stationId.orEmpty(), kind = ConnectTrackKind.RADIO, stationId = stationId), playing = true)
            return true
        }

        override fun saveQueueNow() {
            saves += 1
        }
    }

    private class Exec(val executor: PhoneExecutor, val phone: Phone, val pings: MutableList<Long>, val marks: MutableList<Long>, val clears: MutableList<Long>, val began: MutableList<String?>, val ended: MutableList<ConnectResult>) {
        var reply: ConnectAckReply = ConnectAckReply(ok = true)
    }

    private fun TestScope.exec(): Exec {
        val phone = Phone { testScheduler.currentTime }
        val pings = mutableListOf<Long>()
        val marks = mutableListOf<Long>()
        val clears = mutableListOf<Long>()
        val began = mutableListOf<String?>()
        val ended = mutableListOf<ConnectResult>()
        var exec: Exec? = null
        val executor = PhoneExecutor(
            phone = { phone },
            volume = FixedVolume(),
            sleep = null,
            main = StandardTestDispatcher(testScheduler),
            queueRevision = { 0L },
            markRemoteStart = { marks += it },
            enabled = { true },
            pauseWhenElsewhere = { true },
            serverNow = { SERVER + testScheduler.currentTime },
            pausedBy = { _, _ -> },
            songsStayed = { _, _ -> },
            clearRemoteStart = { clears += testScheduler.currentTime },
            monoNow = { testScheduler.currentTime },
            progress = {
                pings += testScheduler.currentTime
                exec!!.reply
            },
            startBegan = { began += it },
            startEnded = { ended += it },
        )
        return Exec(executor, phone, pings, marks, clears, began, ended).also { exec = it }
    }

    private fun TestScope.move(giveUp: Boolean = true): ConnectCommand {
        val now = SERVER + testScheduler.currentTime
        val load = ConnectLoadTransfer(
            queueTrackIds = listOf("s1", "s2"),
            current = ConnectNowPlaying(trackId = "s1", title = "s1"),
            expiresAtServerMs = now + 7_500,
            giveUpAtServerMs = if (giveUp) now + 30_300 else null,
        )
        return ConnectCommand("m1", "pc", "PC", now, ConnectAction.LoadTransfer(load))
    }

    private fun TestScope.run(e: Exec, command: ConnectCommand): Deferred<ConnectResult> = backgroundScope.async { e.executor.run(command) }

    @Test
    fun aSlowButProgressingStartIsNotGivenUp() = runTest {
        val e = exec()
        e.phone.lookupMs = 12_000
        val answer = run(e, move())
        advanceTimeBy(14_000)
        runCurrent()
        assertFalse("12 s of lookup and 2 s of loading are still progress", answer.isCompleted)
        e.phone.sound()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(ConnectResult.Ok, answer.await())
        assertEquals(0, e.phone.abandons)
        assertEquals(listOf<String?>("pc"), e.began)
        assertEquals(listOf(ConnectResult.Ok), e.ended)
    }

    @Test
    fun anIdlePlayerFailsIn2s() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.phone.goIdle()
        advanceTimeBy(1_900)
        runCurrent()
        assertFalse(answer.isCompleted)
        advanceTimeBy(300)
        runCurrent()
        assertEquals("not_playable", answer.await().errorCode)
        assertEquals("the songs stay loaded", "s1", e.phone.now.value.current?.trackId)
        assertEquals(0, e.phone.abandons)
        assertFalse(e.phone.now.value.playing)
    }

    @Test
    fun aPlayerErrorFailsAtOnceAndLeavesTheSongsLoadedAndPaused() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.phone.now.value = e.phone.now.value.copy(problem = "This song can't play")
        e.phone.goIdle()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(ConnectResult.failed("not_playable", "This song can't play"), answer.await())
        assertEquals("s1", e.phone.now.value.current?.trackId)
        assertEquals(0, e.phone.abandons)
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
        assertEquals("the start that never sounded is stopped", 1, e.phone.abandons)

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
        e.phone.sound()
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
        assertEquals(ConnectErrorCode.TRANSFER_EXPIRED, answer.await().errorCode)
        assertTrue(e.phone.abandons >= 1)
    }

    @Test
    fun aProgressReplyAfterSoundStopsNothing() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.phone.sound()
        advanceTimeBy(500)
        runCurrent()
        assertTrue(answer.await().ok)
        e.reply = ConnectAckReply(ok = false, errorCode = ConnectErrorCode.TRANSFER_EXPIRED)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(0, e.phone.abandons)
        assertEquals(0, e.phone.quietPauses)
        assertTrue(e.phone.now.value.playing)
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
        assertTrue("a start that ended without sound clears its mark", e.clears.isNotEmpty())
        val play = backgroundScope.async { e.executor.run(ConnectCommand("p1", "pc", "PC", SERVER, ConnectAction.PlayTracks(listOf("s1")))) }
        advanceTimeBy(2_000)
        runCurrent()
        play.await()
        assertEquals(ConnectPublisher.REMOTE_START_WINDOW_MS, e.marks.last())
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
        assertEquals("the start is stopped", 1, e.phone.abandons)
    }

    private fun TestScope.station(): ConnectCommand {
        val now = SERVER + testScheduler.currentTime
        val load = ConnectLoadTransfer(
            current = ConnectNowPlaying(trackId = "r1", title = "r1", kind = ConnectTrackKind.RADIO, stationId = "r1"),
            expiresAtServerMs = now + 7_500,
            giveUpAtServerMs = now + 30_300,
        )
        return ConnectCommand("m2", "pc", "PC", now, ConnectAction.LoadTransfer(load))
    }

    @Test
    fun cancelWhileTheLookupIsOutPlaysNothing() = runTest {
        for (radio in listOf(false, true)) {
            val e = exec()
            e.phone.stations = true
            e.phone.lookupMs = 12_000
            e.phone.playEarlier()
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
            assertEquals("no queue was set", "s9", e.phone.now.value.current?.trackId)
            assertTrue("the earlier music plays on", e.phone.now.value.playing)
            assertEquals("nothing was stopped", 0, e.phone.abandons)
            assertEquals(0, e.phone.quietPauses)
        }
    }

    @Test
    fun anExpiryDuringTheLookupLeavesTheEarlierMusicAlone() = runTest {
        val e = exec()
        e.phone.lookupMs = 12_000
        e.phone.playEarlier()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.executor.pauseSystem(ConnectAction.PauseSystem(PhoneExecutor.REASON_EXPIRED, null, "m1"))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(ConnectErrorCode.TRANSFER_EXPIRED, answer.await().errorCode)
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals("s9", e.phone.now.value.current?.trackId)
        assertTrue("the earlier music plays on", e.phone.now.value.playing)
        assertEquals(0, e.phone.abandons)
    }

    @Test
    fun aLateExpiryAfterSoundPausesHere() = runTest {
        val e = exec()
        val answer = run(e, move())
        advanceTimeBy(1_000)
        runCurrent()
        e.phone.sound()
        advanceTimeBy(500)
        runCurrent()
        assertTrue(answer.await().ok)
        e.executor.pauseSystem(ConnectAction.PauseSystem(PhoneExecutor.REASON_EXPIRED, null, "another-move"))
        runCurrent()
        assertTrue("another move's expiry pauses nothing", e.phone.now.value.playing)
        assertEquals(0, e.phone.quietPauses)
        e.executor.pauseSystem(ConnectAction.PauseSystem(PhoneExecutor.REASON_EXPIRED, null, "m1"))
        runCurrent()
        assertFalse("the move that sounded after the server gave up is paused", e.phone.now.value.playing)
        assertEquals(1, e.phone.quietPauses)
        assertEquals(0, e.phone.abandons)
    }

    private class Server : ConnectTransport {
        val frames = Channel<ConnectEvent>(Channel.UNLIMITED)
        val acks = mutableListOf<List<Any?>>()
        val reports = mutableListOf<ConnectReport>()
        var resumeReply: suspend () -> ConnectResumeReply = { ConnectResumeReply(errorCode = ConnectErrorCode.NO_PLACE) }

        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
            for (frame in frames) onEvent(frame)
        }

        override suspend fun devices() = ConnectDevices()

        override suspend fun report(report: ConnectReport): ConnectStateReply {
            reports += report
            return ConnectStateReply(ok = true)
        }

        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction) = ConnectCommandReply(accepted = true, commandId = commandId)

        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?): ConnectAckReply {
            acks += listOf(commandId, ok, errorCode)
            return ConnectAckReply(ok = true)
        }

        override suspend fun progress(commandId: String, fromDeviceId: String?) = ConnectAckReply(ok = true)

        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean) = ConnectTransferResult(ok = true)

        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) = resumeReply()

        override suspend fun leave() = Unit
    }

    private class Rig(val connect: AndroidConnect, val server: Server, val phone: Phone, val notices: MutableList<String>)

    private val me = ConnectDevice(deviceId = "me", name = "Pixel", platform = "android")
    private val pc = ConnectDevice(deviceId = "pc", name = "Desk PC", platform = "desktop")

    private fun TestScope.rig(places: List<ConnectPlace>? = null): Rig {
        val server = Server()
        val phone = Phone { testScheduler.currentTime }
        val notices = mutableListOf<String>()
        val main = StandardTestDispatcher(testScheduler)
        val connect = AndroidConnect(
            settings = ConnectSettings.inMemory(ConnectPrefs()),
            volume = FixedVolume(),
            sleep = null,
            scope = backgroundScope,
            main = main,
            hooks = ConnectHooks(say = { line, _, _ -> notices += line }),
            appVersion = "test",
            monoNow = { testScheduler.currentTime },
            attachWaitMs = 200,
            leaveGraceMs = 50,
            io = main,
        )
        connect.attach(phone)
        connect.foreground(true)
        connect.follow(ConnectAccount("a", supported = true, transport = server, hasPlaces = places != null))
        runCurrent()
        server.frames.trySend(
            ConnectEvent.Snapshot(ConnectDevices(serverNowMs = SERVER, selfDeviceId = "me", devices = listOf(me, pc), selfBaseDeviceId = "me-base".takeIf { places != null }, places = places)),
        )
        runCurrent()
        assertEquals(ConnectStatus.Online, connect.status.value)
        return Rig(connect, server, phone, notices)
    }

    @Test
    fun aPersonsPlayDuringASlowLookupIsReportedExplicit() = runTest {
        val r = rig()
        r.phone.lookupMs = 12_000
        r.server.frames.trySend(ConnectEvent.Command(move()))
        advanceTimeBy(2_000)
        runCurrent()
        r.connect.personPlayed(newList = true)
        r.phone.play()
        runCurrent()
        assertTrue("the person's play here claims the music", r.server.reports.last { it.playing }.explicitPlay)
    }

    @Test
    fun aPersonsPauseDuringAStartIsAQuietSuperseded() = runTest {
        val r = rig()
        r.server.frames.trySend(ConnectEvent.Command(move()))
        advanceTimeBy(1_000)
        runCurrent()
        r.connect.personPaused()
        r.phone.pause()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(listOf<Any?>("m1", false, ConnectErrorCode.SUPERSEDED)), r.server.acks)
        assertEquals("the person's pause is left alone", 0, r.phone.abandons)
        assertTrue("no words", r.notices.isEmpty())
    }

    @Test
    fun aRefusedTakeHereThatCannotPlayNamesThisPhoneNeverTheSourceOrDevices() = runTest {
        val place = ConnectPlace(
            baseDeviceId = "pc-base",
            name = "Desk PC",
            platform = "desktop",
            session = 5,
            playedAtServerMs = SERVER - 60_000,
            positionMs = 95_000,
            positionAtServerMs = SERVER - 60_000,
            current = ConnectNowPlaying(trackId = "s1", title = "s1"),
        )
        val r = rig(places = listOf(place))
        r.server.resumeReply = { ConnectResumeReply(errorCode = ConnectErrorCode.NOT_PLAYABLE) }
        val words = CompletableDeferred<String?>()
        backgroundScope.async { words.complete(r.connect.takeShownHere()) }
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(OctoStrings.current["connect.err_move_generic", "device" to r.connect.deviceName()], words.await())
    }

    @Test
    fun aMoveArrivingHereShowsStartingWithCancelAndCancelStopsIt() = runTest {
        val r = rig(places = emptyList())
        r.server.frames.trySend(ConnectEvent.Command(move()))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(ConnectOffer.Moving(null), r.connect.offer.value)
        r.connect.stripCancel()
        advanceTimeBy(200)
        runCurrent()
        assertEquals(listOf<Any?>("m1", false, ConnectErrorCode.SUPERSEDED), r.server.acks.single())
        assertEquals(1, r.phone.abandons)
        assertFalse(r.connect.offer.value is ConnectOffer.Moving)
        assertNull(r.connect.notice.value)
        assertTrue("no failure words", r.notices.isEmpty())
    }

    @Test
    fun carLeadRowSlowStartIsNotRefusedAt9s() = runTest {
        val place = ConnectPlace(
            baseDeviceId = "pc-base",
            name = "Desk PC",
            platform = "desktop",
            session = 5,
            playedAtServerMs = SERVER - 60_000,
            positionMs = 95_000,
            positionAtServerMs = SERVER - 60_000,
            current = ConnectNowPlaying(trackId = "s1", title = "s1"),
        )
        val r = rig(places = listOf(place))
        assertTrue(r.connect.offer.value is ConnectOffer.Resume)
        r.server.resumeReply = { ConnectResumeReply(ok = true, mode = ConnectResumeReply.LOCAL, action = ConnectLoadTransfer(queueTrackIds = listOf("s1"), positionMs = 95_000)) }
        r.phone.lookupMs = 12_000
        val taken = CompletableDeferred<String?>()
        backgroundScope.async { taken.complete(r.connect.takeShownHere()) }
        advanceTimeBy(9_000)
        runCurrent()
        assertTrue("the car shows the song loading, not a refusal", taken.isCompleted)
        assertNull(taken.await())
    }

    private companion object {
        const val SERVER = 10_000_000L
    }
}
