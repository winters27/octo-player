// The Connect strip: every case in fixtures/connect/offers.json (the file the iPhone and web apps
// read too, pinned by its sha256), then the state behind it against a pretend server on virtual
// time: taps online and while connecting, a take-here a newer play drops, the move that gives
// up, refusals, a lost device, dismissals and the per-account cache on disk.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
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
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectOffersTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Serializable
    private data class Cases(val version: Int, val about: String = "", val cases: List<Case>)

    @Serializable
    private data class Case(val name: String, val input: Input, val expect: Expect)

    @Serializable
    private data class LostRow(
        val base: String?,
        val deviceId: String,
        val name: String,
        val trackId: String?,
        val title: String?,
        val positionMs: Long?,
    )

    @Serializable
    private data class Input(
        val connect: String,
        val hasPlaces: Boolean,
        val status: String,
        val now: Long,
        val serverNow: Long? = null,
        val notOnlineSince: Long? = null,
        val selfBase: String? = null,
        val live: List<ConnectPlace>? = null,
        val held: HeldPlaces? = null,
        val cached: CachedPlaces? = null,
        val selfPlaying: Boolean = false,
        val controlling: Boolean = false,
        val moving: MovingTo? = null,
        val lost: LostRow? = null,
        val saved: SavedQueueOffer? = null,
        val dismissed: List<String> = emptyList(),
    ) {
        fun toOfferInput() = OfferInput(
            connect = when (connect) {
                "on" -> true
                "off" -> false
                else -> error("connect is on or off, not $connect")
            },
            hasPlaces = hasPlaces,
            status = when (status) {
                "online" -> OfferStatus.Online
                "connecting" -> OfferStatus.Connecting
                "offline" -> OfferStatus.Offline
                else -> error("unknown status $status")
            },
            nowMs = now,
            serverNowMs = serverNow,
            notOnlineSinceMs = notOnlineSince,
            selfBase = selfBase,
            live = live,
            held = held,
            cached = cached,
            selfPlaying = selfPlaying,
            controlling = controlling,
            moving = moving,
            lost = lost?.let { RemoteChange.Lost(it.base, it.deviceId, it.name, it.trackId, it.title, it.positionMs) },
            saved = saved,
            dismissed = dismissed.toSet(),
        )
    }

    @Serializable
    private data class Expect(
        val kind: String,
        val name: String? = null,
        val base: String? = null,
        val session: Long? = null,
        val ageMs: Long? = null,
        val changedMs: Long? = null,
        val playHere: Boolean? = null,
    )

    private fun describe(offer: ConnectOffer): Expect = when (offer) {
        ConnectOffer.None -> Expect("none")
        is ConnectOffer.Moving -> Expect("moving", name = offer.name)
        is ConnectOffer.Lost -> Expect("lost", base = offer.lost.base, playHere = offer.lost.canPlayHere)
        is ConnectOffer.Playing -> Expect("playing", base = offer.place.baseDeviceId, session = offer.place.session)
        is ConnectOffer.Resume -> Expect(
            if (offer.live) "paused" else "last_played",
            base = offer.place.baseDeviceId,
            session = offer.place.session,
            ageMs = offer.ageMs,
        )
        is ConnectOffer.Saved -> Expect("saved", changedMs = offer.saved.changedMs)
    }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "fixtures/connect").isDirectory) return dir
            dir = dir.parentFile
        }
        error("fixtures/connect is not above ${System.getProperty("user.dir")}")
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    @Test
    fun everySharedCaseDerivesItsOffer() {
        val dir = File(repoRoot(), "fixtures/connect")
        val text = File(dir, "offers.json").readBytes().decodeToString().replace("\r\n", "\n")
        val pin = File(dir, "offers.json.sha256").readText().trim().substringBefore(' ')
        assertEquals("offers.json matches its pin (the iPhone and web copies check the same hex)", pin, sha256(text))
        val cases = Json.decodeFromString(Cases.serializer(), text)
        assertEquals(1, cases.version)
        for (case in cases.cases) assertEquals(case.name, case.expect, describe(deriveOffer(case.input.toOfferInput())))
        assertEquals(
            "every branch of deriveOffer has a case",
            setOf("none", "moving", "lost", "playing", "paused", "last_played", "saved"),
            cases.cases.map { it.expect.kind }.toSet(),
        )
    }

    @Test
    fun theStatusEachAppReportsMapsToThreeStripStates() {
        assertEquals(OfferStatus.Online, offerStatus(ConnectStatus.Online))
        assertEquals(OfferStatus.Connecting, offerStatus(ConnectStatus.Connecting))
        for (status in listOf(ConnectStatus.Off, ConnectStatus.Offline, ConnectStatus.Stopped)) assertEquals(OfferStatus.Offline, offerStatus(status))
        assertEquals("connect.err_no_place", offerNoticeKey(ConnectErrorCode.NO_PLACE))
        assertEquals("connect.err_target_slow_here", offerNoticeKey(ConnectErrorCode.TARGET_SLOW))
        assertEquals("connect.cant_reach", offerNoticeKey(CANT_REACH))
        assertNull(offerNoticeKey("target_offline"))
    }

    private object End

    private class Server : ConnectTransport {
        val frames = Channel<Any>(Channel.UNLIMITED)
        var opened = 0
        val resumes = mutableListOf<Pair<String, String?>>()
        val transfers = mutableListOf<Pair<String, String?>>()
        var reply: suspend () -> ConnectResumeReply = { ConnectResumeReply(ok = true, mode = ConnectResumeReply.MOVED) }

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

        override suspend fun report(report: ConnectReport) = ConnectStateReply(ok = true)

        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction) =
            ConnectCommandReply(accepted = true, commandId = commandId)

        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?) = ConnectAckReply(ok = true)

        override suspend fun progress(commandId: String, fromDeviceId: String?) = ConnectAckReply(ok = true)

        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean): ConnectTransferResult {
            transfers += toDeviceId to fromDeviceId
            return ConnectTransferResult(ok = true)
        }

        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities): ConnectResumeReply {
            resumes += fromBaseDeviceId to expectTrackId
            return reply()
        }

        override suspend fun leave() = Unit

        fun send(event: ConnectEvent) = frames.trySend(event)
    }

    private class Rig(
        val server: Server,
        val controller: ConnectController,
        val offers: ConnectOffers,
        val started: MutableList<ConnectLoadTransfer>,
        val taken: MutableList<SavedQueueOffer>,
        val abandoned: MutableList<Unit>,
        val cancelled: MutableList<Unit>,
    ) {
        var startLocal: suspend () -> ConnectResult = { ConnectResult.Ok }
    }

    private val base = 1_800_000_000_000L
    private val session = 1_799_990_000_000L

    private fun TestScope.rig(clockReads: IntArray = IntArray(1), io: CoroutineContext = EmptyCoroutineContext): Rig {
        val server = Server()
        val controller = ConnectController(backgroundScope, { server }, { ConnectResult.Ok }, { testScheduler.currentTime }, Random(1))
        val started = mutableListOf<ConnectLoadTransfer>()
        val taken = mutableListOf<SavedQueueOffer>()
        val abandoned = mutableListOf<Unit>()
        val cancelled = mutableListOf<Unit>()
        var rig: Rig? = null
        val offers = ConnectOffers(
            controller = controller,
            scope = backgroundScope,
            capabilities = { ConnectCapabilities(canReceivePlayback = true) },
            startLocal = { started += it; rig!!.startLocal() },
            takeSaved = { taken += it },
            abandonStart = { abandoned += Unit },
            cancelStartHere = { cancelled += Unit },
            wallNow = {
                clockReads[0] += 1
                base + testScheduler.currentTime
            },
            io = io,
        )
        return Rig(server, controller, offers, started, taken, abandoned, cancelled).also { rig = it }
    }

    private fun localPlan() = ConnectResumeReply(ok = true, mode = ConnectResumeReply.LOCAL, action = ConnectLoadTransfer(queueTrackIds = listOf("s1")))

    private fun Rig.startsFor(ms: Long, end: ConnectResult): suspend () -> ConnectResult = {
        offers.startBegan(null)
        try {
            delay(ms)
            end
        } finally {
            offers.startEnded(end)
        }
    }

    private fun pc(
        live: Boolean = true,
        playing: Boolean = true,
        trackId: String = "s1",
        session: Long = this.session,
        positionMs: Long = 134_000,
        playedAt: Long = base,
    ) = ConnectPlace(
        baseDeviceId = "x_pc",
        deviceId = if (live) "c_pc" else null,
        name = "Home PC",
        platform = "windows",
        live = live,
        playing = playing,
        session = session,
        playedAtServerMs = playedAt,
        positionMs = positionMs,
        positionAtServerMs = playedAt,
        current = ConnectNowPlaying(trackId = trackId, title = "Song $trackId"),
        queueCount = 52,
    )

    private fun tv() = pc().copy(baseDeviceId = "x_tv", deviceId = "c_tv", name = "TV", session = 5)

    private fun TestScope.snapshot(vararg places: ConnectPlace, unavailable: Boolean = false, full: Boolean = true): ConnectEvent {
        val payload = ConnectDevices(
            serverNowMs = base + testScheduler.currentTime,
            selfDeviceId = "c_me",
            activeDeviceId = "c_pc",
            activeRevision = 1,
            devices = listOf(ConnectDevice("c_me", "This phone", baseDeviceId = "x_me"), ConnectDevice("c_pc", "Home PC", baseDeviceId = "x_pc")),
            selfBaseDeviceId = "x_me",
            places = if (unavailable) null else places.toList(),
            placesUnavailable = unavailable,
        )
        return if (full) ConnectEvent.Snapshot(payload) else ConnectEvent.Devices(payload)
    }

    private fun TestScope.online(r: Rig, vararg places: ConnectPlace) {
        r.offers.setConnect(on = true, hasPlaces = true)
        r.controller.start()
        r.server.send(snapshot(*places))
        runCurrent()
        assertEquals(ConnectStatus.Online, r.controller.status.value)
    }

    private fun TestScope.withCache(r: Rig, files: ConnectOfferFiles, vararg places: ConnectPlace) {
        files.writeCache(CachedPlaces(base - 3_600_000, base - 3_600_000, "x_me", places.toList()))
        r.offers.setConnect(on = true, hasPlaces = true)
        r.offers.setAccount(files)
        runCurrent()
    }

    private fun files(user: String = "winters") = ConnectOfferFiles(folder.root, "https://music.example", user)

    @Test
    fun aTapWhileOnlineTakesTheShownSongHere() = runTest {
        val r = rig()
        online(r, pc())
        assertTrue(r.offers.offer.value is ConnectOffer.Playing)
        r.offers.tap()
        runCurrent()
        assertEquals(listOf("x_pc" to "s1"), r.server.resumes)
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
        assertNull(r.offers.notice.value)
    }

    @Test
    fun cachedRowsShowBeforeConnectAsNotLive() = runTest {
        val r = rig()
        withCache(r, files(), pc(playedAt = base - 3_600_000))
        val shown = r.offers.offer.value as ConnectOffer.Resume
        assertFalse(shown.live)
        assertEquals(3_600_000L, shown.ageMs)
    }

    @Test
    fun aTapWhileConnectingTakesTheSameSessionWithItsFreshSong() = runTest {
        val r = rig()
        withCache(r, files(), pc(playedAt = base - 3_600_000))
        r.offers.tap()
        runCurrent()
        assertEquals(ConnectOffer.Moving(null), r.offers.offer.value)
        assertEquals(ConnectStatus.Connecting, r.controller.status.value)
        advanceTimeBy(1_000)
        r.server.send(snapshot(pc(trackId = "s2", positionMs = 4_000)))
        runCurrent()
        assertEquals("the song moved on in the same session", listOf("x_pc" to "s2"), r.server.resumes)
    }

    @Test
    fun aTapWhileConnectingPlaysNothingWhenTheSameDeviceStartedANewSession() = runTest {
        val r = rig()
        withCache(r, files(), pc(playedAt = base - 3_600_000))
        r.offers.tap()
        runCurrent()
        r.server.send(snapshot(pc(trackId = "s9", session = session + 60_000)))
        runCurrent()
        advanceTimeBy(10_000)
        assertTrue(r.server.resumes.isEmpty())
        assertEquals(session + 60_000, (r.offers.offer.value as ConnectOffer.Playing).place.session)
    }

    @Test
    fun aTapWhileConnectingPlaysNothingWhenAnotherDeviceLeads() = runTest {
        val r = rig()
        withCache(r, files(), pc(playedAt = base - 3_600_000))
        r.offers.tap()
        runCurrent()
        r.server.send(snapshot(tv(), pc(live = false, playing = false)))
        runCurrent()
        advanceTimeBy(10_000)
        assertTrue(r.server.resumes.isEmpty())
        assertEquals("x_tv", (r.offers.offer.value as ConnectOffer.Playing).place.baseDeviceId)
    }

    @Test
    fun aTapWhenTheReconnectFailsAtOnceSaysSoAtOnceAndNeverPlaysLater() = runTest {
        val r = rig()
        withCache(r, files(), pc(playedAt = base - 3_600_000))
        r.server.frames.trySend(SubsonicException.Unreachable(java.io.IOException("no network")))
        val started = testScheduler.currentTime
        r.offers.tap()
        runCurrent()
        assertEquals(CANT_REACH, r.offers.notice.value?.code)
        assertEquals("at once", started, testScheduler.currentTime)
        assertTrue("the strip stays", r.offers.offer.value is ConnectOffer.Resume)
        advanceTimeBy(5_000)
        r.server.send(snapshot(pc()))
        runCurrent()
        advanceTimeBy(10_000)
        assertTrue(r.server.resumes.isEmpty())
    }

    @Test
    fun aTapThatWaitsFiveSecondsGivesUpAndNeverPlaysLater() = runTest {
        val r = rig()
        withCache(r, files(), pc(playedAt = base - 3_600_000))
        r.offers.tap()
        runCurrent()
        advanceTimeBy(OfferRules.TAP_WAIT_MS - 100)
        runCurrent()
        assertNull(r.offers.notice.value)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(CANT_REACH, r.offers.notice.value?.code)
        r.server.send(snapshot(pc()))
        runCurrent()
        advanceTimeBy(10_000)
        assertTrue(r.server.resumes.isEmpty())
    }

    @Test
    fun aStoredPlaceStartsHereAndTheMoveEndsOnSound() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        r.server.reply = { ConnectResumeReply(ok = true, mode = ConnectResumeReply.LOCAL, action = ConnectLoadTransfer(queueTrackIds = listOf("s1"), positionMs = 134_000)) }
        val sounding = CompletableDeferred<Unit>()
        r.startLocal = {
            sounding.await()
            ConnectResult.Ok
        }
        r.offers.tap()
        runCurrent()
        assertEquals(listOf("s1"), r.started.single().queueTrackIds)
        assertEquals(ConnectOffer.Moving(null), r.offers.offer.value)
        r.offers.soundStarted()
        sounding.complete(Unit)
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
        advanceTimeBy(OfferRules.MOVING_GIVE_UP_MS + 1)
        runCurrent()
        assertTrue(r.abandoned.isEmpty())
    }

    @Test
    fun aPendingTakeHereIsDroppedByANewerPlayHere() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        val gate = CompletableDeferred<Unit>()
        r.server.reply = {
            gate.await()
            ConnectResumeReply(ok = true, mode = ConnectResumeReply.LOCAL, action = ConnectLoadTransfer(queueTrackIds = listOf("s1")))
        }
        r.offers.tap()
        runCurrent()
        assertEquals(1, r.server.resumes.size)
        assertTrue(r.controller.selfMoveInFlight)
        r.offers.personPlayed()
        assertFalse(r.controller.selfMoveInFlight)
        gate.complete(Unit)
        runCurrent()
        assertTrue("the late plan never starts", r.started.isEmpty())
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
    }

    @Test
    fun nothingStartedIn8sSaysCantReach() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        val never = CompletableDeferred<ConnectResumeReply>()
        r.server.reply = { never.await() }
        r.offers.tap()
        runCurrent()
        advanceTimeBy(OfferRules.MOVING_GIVE_UP_MS - 100)
        runCurrent()
        assertTrue(r.abandoned.isEmpty())
        assertTrue(r.offers.offer.value is ConnectOffer.Moving)
        advanceTimeBy(200)
        runCurrent()
        assertTrue("nothing started, so nothing is stopped", r.abandoned.isEmpty())
        assertEquals("the server or the stream did not answer", "connect.cant_reach", offerNoticeKey(r.offers.notice.value!!.code))
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
        assertFalse("a late move for it is refused", r.controller.selfMoveInFlight)
    }

    @Test
    fun stripGiveUpCancelledOnceALocalStartBegins() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        r.server.reply = { localPlan() }
        r.startLocal = r.startsFor(12_000, ConnectResult.Ok)
        r.offers.tap()
        runCurrent()
        advanceTimeBy(OfferRules.MOVING_GIVE_UP_MS + 100)
        runCurrent()
        assertTrue("a start that is loading is never given up by the strip", r.abandoned.isEmpty())
        assertNull(r.offers.notice.value)
        assertTrue(r.offers.offer.value is ConnectOffer.Moving)
        advanceTimeBy(4_000)
        runCurrent()
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
        assertNull("it sounded, so nothing is said", r.offers.notice.value)
        assertTrue(r.abandoned.isEmpty())
    }

    @Test
    fun aSelfRequestedMoveStartingHereCancelsTheGiveUpToo() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        val answer = CompletableDeferred<ConnectResumeReply>()
        r.server.reply = { answer.await() }
        r.offers.tap()
        runCurrent()
        advanceTimeBy(2_000)
        r.offers.startBegan("c_me")
        advanceTimeBy(OfferRules.MOVING_GIVE_UP_MS)
        runCurrent()
        assertTrue(r.abandoned.isEmpty())
        assertNull(r.offers.notice.value)
        r.offers.startEnded(ConnectResult.Ok)
        answer.complete(ConnectResumeReply(ok = true, mode = ConnectResumeReply.MOVED))
        runCurrent()
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
        assertNull(r.offers.notice.value)
    }

    @Test
    fun aCappedMoveHereSaysThisDeviceTookTooLong() = runTest {
        val local = rig()
        online(local, pc(live = false, playing = false, playedAt = base - 60_000))
        local.server.reply = { localPlan() }
        local.startLocal = local.startsFor(30_000, ConnectResult.failed(ConnectErrorCode.TARGET_SLOW))
        local.offers.tap()
        runCurrent()
        advanceTimeBy(30_100)
        runCurrent()
        assertEquals(OfferNotice(ConnectErrorCode.TARGET_SLOW, null), local.offers.notice.value)
        assertEquals("connect.err_target_slow_here", offerNoticeKey(local.offers.notice.value!!.code))
        assertFalse(local.offers.offer.value is ConnectOffer.Moving)

        val moved = rig()
        online(moved, pc(playedAt = base - 60_000))
        moved.server.reply = {
            moved.offers.startBegan("c_me")
            delay(30_000)
            moved.offers.startEnded(ConnectResult.failed(ConnectErrorCode.TARGET_SLOW))
            ConnectResumeReply(errorCode = ConnectErrorCode.TARGET_SLOW)
        }
        moved.offers.tap()
        runCurrent()
        advanceTimeBy(30_100)
        runCurrent()
        assertEquals("never the name of the device the music came from", OfferNotice(ConnectErrorCode.TARGET_SLOW, null), moved.offers.notice.value)
        assertEquals("a refused take-here stops any start for it", 1, moved.abandoned.size)
    }

    @Test
    fun aMovedTakeHereThatCannotPlayShowsThePlayersWordsAndNeverTheSourceName() = runTest {
        val moved = rig()
        online(moved, pc(playedAt = base - 60_000))
        moved.server.reply = {
            moved.offers.startBegan("c_me")
            delay(1_000)
            moved.offers.startEnded(ConnectResult.failed(ConnectErrorCode.NOT_PLAYABLE, "This song can't play"))
            ConnectResumeReply(errorCode = ConnectErrorCode.NOT_PLAYABLE, message = "This song can't play")
        }
        moved.offers.tap()
        runCurrent()
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(OfferNotice(ConnectErrorCode.NOT_PLAYABLE, null, "This song can't play"), moved.offers.notice.value)
    }

    @Test
    fun aLocalStartsOwnWordsShowAndANewerPlayHereSaysNothing() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        r.server.reply = { localPlan() }
        r.startLocal = r.startsFor(1_000, ConnectResult.failed("not_playable", "This song can't play"))
        r.offers.tap()
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(OfferNotice("not_playable", null, "This song can't play"), r.offers.notice.value)
        r.startLocal = r.startsFor(1_000, ConnectResult.failed(ConnectErrorCode.SUPERSEDED))
        r.offers.tap()
        advanceTimeBy(1_100)
        runCurrent()
        assertNull(r.offers.notice.value)
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
    }

    @Test
    fun aMoveArrivingHereShowsStartingAndOffersNoMoveHere() = runTest {
        val r = rig()
        online(r, pc())
        assertTrue(r.offers.offer.value is ConnectOffer.Playing)
        r.offers.startBegan("c_pc")
        assertEquals(ConnectOffer.Moving(null), r.offers.offer.value)
        assertTrue("a start here counts as playing here", r.offers.input().selfPlaying)
        r.offers.startEnded(ConnectResult.Ok)
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
    }

    @Test
    fun startingWordsShowAfter3s() = runTest {
        val r = rig()
        online(r, pc())
        r.offers.startBegan("c_pc")
        advanceTimeBy(2_900)
        runCurrent()
        assertEquals(ConnectOffer.Moving(null, slow = false), r.offers.offer.value)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(ConnectOffer.Moving(null, slow = true), r.offers.offer.value)
        r.offers.startEnded(ConnectResult.Ok)

        r.offers.movingTo("TV")
        advanceTimeBy(2_900)
        runCurrent()
        assertEquals(ConnectOffer.Moving("TV", slow = false), r.offers.offer.value)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(ConnectOffer.Moving("TV", slow = true), r.offers.offer.value)
    }

    @Test
    fun cancelStopsTheStartQuietly() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        r.server.reply = { localPlan() }
        r.startLocal = {
            r.offers.startBegan(null)
            try {
                awaitCancellation()
            } finally {
                r.offers.startEnded(ConnectResult.failed(ConnectErrorCode.SUPERSEDED))
            }
        }
        r.offers.tap()
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(r.offers.offer.value is ConnectOffer.Moving)
        r.offers.cancelStart()
        runCurrent()
        assertEquals("the start here is stopped", 1, r.cancelled.size)
        assertFalse(r.offers.offer.value is ConnectOffer.Moving)
        assertNull("no failure words", r.offers.notice.value)
        assertFalse("a late move for it is refused", r.controller.selfMoveInFlight)
        assertTrue("the music stays where it was", r.offers.offer.value is ConnectOffer.Resume)
        advanceTimeBy(OfferRules.MOVING_GIVE_UP_MS)
        runCurrent()
        assertNull(r.offers.notice.value)
        assertTrue(r.abandoned.isEmpty())
    }

    @Test
    fun cancelOnAControllerDrivenMoveStopsItQuietly() = runTest {
        val r = rig()
        online(r, pc())
        r.offers.startBegan("c_pc")
        assertEquals(ConnectOffer.Moving(null), r.offers.offer.value)
        r.offers.cancelStart()
        assertEquals(1, r.cancelled.size)
        assertTrue("the strip lets the start go at once", r.offers.offer.value is ConnectOffer.Playing)
        r.offers.startEnded(ConnectResult.failed(ConnectErrorCode.SUPERSEDED))
        runCurrent()
        assertNull(r.offers.notice.value)
        assertTrue(r.offers.offer.value is ConnectOffer.Playing)
    }

    @Test
    fun aRefusalSaysWhyAndAChangedPlacePlaysNothing() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        r.server.reply = { ConnectResumeReply(errorCode = ConnectErrorCode.NO_PLACE) }
        r.offers.tap()
        runCurrent()
        assertEquals(OfferNotice(ConnectErrorCode.NO_PLACE, "Home PC"), r.offers.notice.value)
        assertTrue("a refusal before any start stops nothing", r.abandoned.isEmpty())
        r.server.reply = { ConnectResumeReply(errorCode = ConnectErrorCode.CHANGED) }
        r.offers.tap()
        runCurrent()
        assertNull(r.offers.notice.value)
        assertTrue(r.started.isEmpty())
        assertTrue(r.offers.offer.value is ConnectOffer.Resume)
    }

    @Test
    fun aNoticeStaysThroughSongChangesAndClearsWhenTheOfferChanges() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false, playedAt = base - 60_000))
        r.server.reply = { ConnectResumeReply(errorCode = ConnectErrorCode.NO_PLACE) }
        r.offers.tap()
        runCurrent()
        assertEquals(OfferNotice(ConnectErrorCode.NO_PLACE, "Home PC"), r.offers.notice.value)
        r.server.send(snapshot(pc(live = false, playing = false, trackId = "s2", playedAt = base - 60_000), full = false))
        runCurrent()
        assertEquals("a new song in the same session keeps it", OfferNotice(ConnectErrorCode.NO_PLACE, "Home PC"), r.offers.notice.value)
        r.server.send(snapshot(tv(), pc(live = false, playing = false, playedAt = base - 60_000), full = false))
        runCurrent()
        assertTrue(r.offers.offer.value is ConnectOffer.Playing)
        assertNull("another device's music clears it", r.offers.notice.value)
    }

    @Test
    fun aCantReachNoticeClearsWhenConnectComesOnline() = runTest {
        val r = rig()
        withCache(r, files(), pc(playedAt = base - 3_600_000))
        r.server.frames.trySend(SubsonicException.Unreachable(java.io.IOException("no network")))
        r.offers.tap()
        runCurrent()
        assertEquals(CANT_REACH, r.offers.notice.value?.code)
        r.controller.reconnect()
        r.server.send(snapshot(pc(live = false, playing = false, playedAt = base - 3_600_000)))
        runCurrent()
        assertEquals(ConnectStatus.Online, r.controller.status.value)
        assertTrue(r.offers.offer.value is ConnectOffer.Resume)
        assertNull(r.offers.notice.value)
    }

    private class HeldDispatcher : CoroutineDispatcher() {
        val held = mutableListOf<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held += block
        }

        fun release() {
            val now = held.toList()
            held.clear()
            now.forEach { it.run() }
        }
    }

    @Test
    fun aCacheReadThatEndsAfterANewerViewKeepsTheNewerPlaces() = runTest {
        val io = HeldDispatcher()
        val r = rig(io = io)
        r.offers.setAccount(files())
        online(r, pc())
        assertEquals(listOf(pc()), r.offers.input().cached?.places)
        io.release()
        runCurrent()
        assertEquals("the late read of an empty file keeps the newer places", listOf(pc()), r.offers.input().cached?.places)
    }

    @Test
    fun aLostDeviceOffersPlayHereAndClearsWhenItIsLiveAgain() = runTest {
        val r = rig()
        online(r, pc(live = false, playing = false))
        r.offers.lost(RemoteChange.Lost("x_pc", "c_pc", "Home PC", "s1", "Song s1", 61_000))
        assertTrue(r.offers.offer.value is ConnectOffer.Lost)
        r.server.send(snapshot(pc(live = false, playing = false), full = false))
        runCurrent()
        assertTrue("a place that is not live keeps it lost", r.offers.offer.value is ConnectOffer.Lost)
        r.server.send(snapshot(pc(), full = false))
        runCurrent()
        assertTrue(r.offers.offer.value is ConnectOffer.Playing)

        r.offers.lost(RemoteChange.Lost("x_pc", "c_pc", "Home PC", "s1", "Song s1", 61_000))
        r.offers.tap()
        runCurrent()
        assertEquals("Play here takes the lost device's place", "x_pc" to "s1", r.server.resumes.last())

        r.offers.lost(RemoteChange.Lost("x_pc", "c_pc", "Home PC", "s1", "Song s1", 61_000))
        advanceTimeBy(OfferRules.LOST_CLEAR_MS + 1)
        runCurrent()
        assertFalse("ten minutes let it go", r.offers.offer.value is ConnectOffer.Lost)
    }

    @Test
    fun notNowHidesTheSessionAcrossRestartsAndRecordsTheSavedQueue() = runTest {
        val account = files()
        val r = rig()
        r.offers.setAccount(account)
        online(r, pc())
        r.offers.setSaved(SavedQueueOffer("s5", base - 30_000, "Old phone"))
        assertTrue(r.offers.offer.value is ConnectOffer.Playing)
        r.offers.notNow()
        runCurrent()
        assertEquals(ConnectOffer.None, r.offers.offer.value)
        assertEquals(listOf("x_pc|$session", "saved|${base - 30_000}"), account.readDismissed())

        val again = rig()
        again.offers.setAccount(files())
        online(again, pc(trackId = "s2"))
        again.offers.setSaved(SavedQueueOffer("s5", base - 30_000, "Old phone"))
        runCurrent()
        assertEquals("the same session stays hidden after a restart", ConnectOffer.None, again.offers.offer.value)
        again.server.send(snapshot(pc(session = session + 1), full = false))
        runCurrent()
        assertTrue("a new session shows", again.offers.offer.value is ConnectOffer.Playing)
    }

    @Test
    fun anAccountSwitchForgetsTheLostDeviceHeldPlacesAndDismissals() = runTest {
        val r = rig()
        val first = files("winters")
        r.offers.setAccount(first)
        online(r, pc())
        assertTrue(r.offers.offer.value is ConnectOffer.Playing)
        r.offers.notNow()
        r.offers.lost(RemoteChange.Lost("x_tv", "c_tv", "TV", null, null, null))
        r.server.frames.trySend(End)
        runCurrent()
        r.offers.setAccount(files("guest"))
        runCurrent()
        assertEquals(ConnectOffer.None, r.offers.offer.value)
        assertTrue(r.offers.input().dismissed.isEmpty())
        assertNull(r.offers.input().held)
        assertNull(r.offers.input().lost)
        r.offers.setAccount(first)
        runCurrent()
        assertEquals(setOf("x_pc|$session"), r.offers.input().dismissed)
    }

    @Test
    fun cacheIsPerAccountAndDeletedWithIt() = runTest {
        val mine = files("winters")
        val theirs = files("guest")
        assertTrue(mine.cacheFile.name != theirs.cacheFile.name)
        assertEquals(placesFileKey("https://music.example", "winters"), placesFileKey("https://music.example", "winters"))
        val r = rig()
        r.offers.setAccount(mine)
        online(r, pc())
        assertEquals(listOf(pc()), mine.readCache()!!.places)
        assertEquals("x_me", mine.readCache()!!.selfBase)
        assertNull(theirs.readCache())
        r.offers.forget(mine)
        runCurrent()
        assertFalse(mine.cacheFile.exists())
        assertFalse(mine.dismissedFile.exists())
    }

    @Test
    fun serverWithoutPlacesDeletesTheCache() = runTest {
        val account = files()
        val r = rig()
        r.offers.setAccount(account)
        online(r, pc())
        assertTrue(account.cacheFile.exists())
        r.offers.setConnect(on = true, hasPlaces = false)
        runCurrent()
        assertFalse(account.cacheFile.exists())
    }

    @Test
    fun placesUnavailableKeepsTheCache() = runTest {
        val account = files()
        val r = rig()
        r.offers.setAccount(account)
        online(r, pc())
        val before = account.cacheFile.readText()
        r.server.send(snapshot(unavailable = true, full = false))
        runCurrent()
        assertEquals(before, account.cacheFile.readText())
        r.server.frames.trySend(End)
        runCurrent()
        advanceTimeBy(1_300)
        r.server.send(snapshot(unavailable = true))
        runCurrent()
        assertEquals(before, account.cacheFile.readText())
        assertTrue("the held places still show", r.offers.offer.value !is ConnectOffer.None)
    }

    @Test
    fun cacheNotRewrittenWhenOnlyPositionsChange() = runTest {
        val account = files()
        val r = rig()
        r.offers.setAccount(account)
        online(r, pc())
        val first = account.cacheFile.readText()
        advanceTimeBy(15_000)
        r.server.send(snapshot(pc(positionMs = 149_000, playedAt = base + 15_000), full = false))
        runCurrent()
        assertEquals(first, account.cacheFile.readText())
        r.server.send(snapshot(pc(trackId = "s2"), full = false))
        runCurrent()
        assertTrue(first != account.cacheFile.readText())
    }

    @Test
    fun aSystemRouteTakesOnlyAPlaceThatIsNotLive() = runTest {
        val r = rig()
        online(r, pc())
        var took: Boolean? = null
        backgroundScope.launch { took = r.offers.systemResume() }
        runCurrent()
        assertEquals("music playing in another room is never taken", false, took)
        assertTrue(r.server.resumes.isEmpty())
        r.server.send(snapshot(pc(live = false, playing = false, playedAt = base - 60_000), full = false))
        runCurrent()
        backgroundScope.launch { took = r.offers.systemResume() }
        runCurrent()
        assertEquals(true, took)
        assertEquals(listOf("x_pc" to "s1"), r.server.resumes)
    }

    @Test
    fun nothingTicksWhileOnlineAndIdle() = runTest {
        val clockReads = IntArray(1)
        val r = rig(clockReads = clockReads)
        online(r, pc())
        runCurrent()
        val before = clockReads[0]
        advanceTimeBy(5 * 60_000L)
        runCurrent()
        assertEquals(ConnectStatus.Online, r.controller.status.value)
        assertEquals("no loop runs while nothing can change by time alone", before, clockReads[0])
    }

    @Test
    fun heldPlacesStopShowingLiveWithinATickOfTheBlip() = runTest {
        val r = rig()
        online(r, pc())
        r.server.frames.trySend(End)
        runCurrent()
        assertTrue("just after the drop the held place still plays", r.offers.offer.value is ConnectOffer.Playing)
        advanceTimeBy(OfferRules.BLIP_MS + ConnectOffers.TICK_MS + 1)
        runCurrent()
        assertFalse("past the blip it reads as not live", (r.offers.offer.value as ConnectOffer.Resume).live)
    }

    @Test
    fun musicElsewhereReadsLivePlacesThenHeldOrCachedOnesUnderAMinute() {
        val now = base
        val input = OfferInput(connect = true, hasPlaces = true, status = OfferStatus.Online, nowMs = now, selfBase = "x_me", live = listOf(pc()))
        assertTrue(musicPlaysElsewhere(input))
        assertFalse(musicPlaysElsewhere(input.copy(live = listOf(pc(playing = false)))))
        assertFalse("this install playing is not elsewhere", musicPlaysElsewhere(input.copy(live = listOf(pc().copy(baseDeviceId = "x_me")))))
        val offline = input.copy(status = OfferStatus.Connecting, live = null)
        assertTrue(musicPlaysElsewhere(offline.copy(held = HeldPlaces(listOf(pc()), now - 30_000))))
        assertFalse(musicPlaysElsewhere(offline.copy(held = HeldPlaces(listOf(pc()), now - 61_000))))
        assertTrue(musicPlaysElsewhere(offline.copy(cached = CachedPlaces(now - 10_000, now - 10_000, "x_me", listOf(pc())))))
        assertFalse(musicPlaysElsewhere(offline.copy(cached = CachedPlaces(now - 90_000, now - 90_000, "x_me", listOf(pc())))))
        assertFalse(musicPlaysElsewhere(input.copy(connect = false)))
    }

    @Test
    fun earlierListsOtherInstallsThatAreNotLiveForThirtyDays() {
        val now = base
        val day = 24 * 60 * 60 * 1000L
        val rows = listOf(
            pc(),
            tv().copy(live = false, playing = false, playedAtServerMs = now - 2 * day),
            pc().copy(baseDeviceId = "x_old", live = false, playedAtServerMs = now - 31 * day),
            pc().copy(baseDeviceId = "x_me", live = false, playedAtServerMs = now - day),
        )
        val input = OfferInput(connect = true, hasPlaces = true, status = OfferStatus.Online, nowMs = now, serverNowMs = now, selfBase = "x_me", live = rows)
        assertEquals(listOf("x_tv"), earlierPlaces(input).map { it.baseDeviceId })
    }
}
