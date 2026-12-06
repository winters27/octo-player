package app.winters.octo.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.winters.octo.subsonic.OCTO_BEATS_PARAM
import app.winters.octo.subsonic.OCTO_PLAYBACK_REPORT
import app.winters.octo.subsonic.PLAY_TOKEN_PARAM
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidPlaybackReporterTest {
    private fun streamItem(
        serverId: String,
        entryId: String,
        sourceId: String = "srv-1",
    ): MediaItem {
        val uri = streamUri(StreamRef(sourceId = sourceId, serverId = serverId, mimeType = "audio/flac", bitrate = 1000))
        return MediaItem.Builder()
            .setMediaId("s:$serverId")
            .setUri(uri)
            .build()
            .withEntry(entryId)
            .withPlayEntry()
    }

    @Test
    fun streamParamsCarriesOctoBeatsOnlyWhenPlayedWithToken() {
        val req = StreamRequest(null)
        val withBeats = streamParams("ext-1", req, "e1.0", beats = true)
        assertEquals("ext-1", withBeats["id"])
        assertEquals("e1.0", withBeats[PLAY_TOKEN_PARAM])
        assertEquals("1", withBeats[OCTO_BEATS_PARAM])

        val withoutBeats = streamParams("ext-1", req, "e1.0", beats = false)
        assertEquals("e1.0", withoutBeats[PLAY_TOKEN_PARAM])
        assertNull(withoutBeats[OCTO_BEATS_PARAM])

        // Even if beats=true is passed without a token (prefetch/tokenless cast),
        // octoBeats must never appear without octoPlay.
        val tokenless = streamParams("ext-1", req, null, beats = true)
        assertNull(tokenless[PLAY_TOKEN_PARAM])
        assertNull(tokenless[OCTO_BEATS_PARAM])
    }

    @Test
    fun remoteTunnelSessionWithPlaybackReportAttachesTokenAndBeatsEvenWhenIsOctoIsFalse() {
        val ref = StreamRef(
            sourceId = "srv-1",
            serverId = "ext-9",
            mimeType = "audio/flac",
            bitrate = 1000,
            entry = "q:run:4",
        )
        val (token, beats) = playStreamTokenAndBeats(
            played = true,
            scout = false,
            isOcto = false,
            extensions = setOf("$OCTO_PLAYBACK_REPORT:1"),
            ref = ref,
            restarts = { 0 },
        )
        assertEquals("q:run:4.0", token)
        assertTrue(beats)

        // Scout keeps token (so server knows the entry) but never sends octoBeats=1.
        val (scoutToken, scoutBeats) = playStreamTokenAndBeats(
            played = true,
            scout = true,
            isOcto = false,
            extensions = setOf("$OCTO_PLAYBACK_REPORT:1"),
            ref = ref,
            restarts = { 0 },
        )
        assertEquals("q:run:4.0", scoutToken)
        assertFalse(scoutBeats)

        // Prefetch/offline (`played = false`) sends neither token nor beats.
        val (prefetchToken, prefetchBeats) = playStreamTokenAndBeats(
            played = false,
            scout = false,
            isOcto = false,
            extensions = setOf("$OCTO_PLAYBACK_REPORT:1"),
            ref = ref,
            restarts = { 0 },
        )
        assertNull(prefetchToken)
        assertFalse(prefetchBeats)
    }

    @Test
    fun gaplessTransitionCarriesOutgoingPositionIntoStoppedReport() = runTest {
        var pos = 0L
        var playing = true
        val itemA = streamItem("ext-a", "q:run:10")
        val itemB = streamItem("ext-b", "q:run:11")
        var current: MediaItem? = itemA
        val sent = mutableListOf<PlaybackReport>()
        val reporter = AndroidPlaybackReporter(
            scope = backgroundScope,
            currentItem = { current },
            positionMs = { pos },
            isPlaying = { playing },
            speed = { 1.0 },
            session = { ReportSession("srv-1", "srv-1", setOf("$OCTO_PLAYBACK_REPORT:1")) },
            fromAnotherServer = { ref, inUse -> ref.sourceId != null && ref.sourceId != inUse },
            restartCount = { 0 },
            send = { _, r ->
                sent += r
                true
            },
            nowMs = { testScheduler.currentTime },
        )

        reporter.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        runCurrent()
        // Short 7.5s interlude finishes before any 10s beat; Media3 fires discontinuity then transition.
        advanceTimeBy(7_500L)
        val oldPos = Player.PositionInfo(null, 0, itemA, null, 0, 7_500L, 7_500L, -1, -1)
        val newPos = Player.PositionInfo(null, 1, itemB, null, 1, 0L, 0L, -1, -1)
        current = itemB
        pos = 0L
        reporter.onPositionDiscontinuity(oldPos, newPos, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        reporter.onMediaItemTransition(itemB, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        runCurrent()

        val stoppedA = sent.first { it.mediaId == "ext-a" && it.state == "stopped" }
        assertEquals(7_500L, stoppedA.positionMs)

        // Switching from itemB at 6s to a local file also preserves 6_000ms on stopped.
        advanceTimeBy(6_000L)
        val local = MediaItem.Builder().setMediaId("local-1").setUri("file:///sdcard/x.flac").build()
        val oldB = Player.PositionInfo(null, 1, itemB, null, 1, 6_000L, 6_000L, -1, -1)
        val newLocal = Player.PositionInfo(null, 2, local, null, 2, 0L, 0L, -1, -1)
        current = local
        pos = 0L
        reporter.onPositionDiscontinuity(oldB, newLocal, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        reporter.onMediaItemTransition(local, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        runCurrent()

        val stoppedB = sent.first { it.mediaId == "ext-b" && it.state == "stopped" }
        assertEquals(6_000L, stoppedB.positionMs)
        reporter.release()
    }

    @Test
    fun manualSkipToNextSongDoesNotEmitBogusSeekOnOutgoingSong() = runTest {
        var pos = 0L
        val itemA = streamItem("ext-a", "q:run:20")
        val itemB = streamItem("ext-b", "q:run:21")
        var current: MediaItem? = itemA
        val sent = mutableListOf<PlaybackReport>()
        val reporter = AndroidPlaybackReporter(
            scope = backgroundScope,
            currentItem = { current },
            positionMs = { pos },
            isPlaying = { true },
            speed = { 1.0 },
            session = { ReportSession("srv-1", "srv-1", setOf("$OCTO_PLAYBACK_REPORT:1")) },
            fromAnotherServer = { ref, inUse -> ref.sourceId != null && ref.sourceId != inUse },
            restartCount = { 0 },
            send = { _, r ->
                sent += r
                true
            },
            nowMs = { testScheduler.currentTime },
        )

        reporter.onMediaItemTransition(itemA, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        runCurrent()
        assertEquals(2, sent.size)

        // User skips from itemA at 45s to itemB at 0s: ExoPlayer emits DISCONTINUITY_REASON_SEEK
        // across items before onMediaItemTransition. Outgoing itemA must get stopped at 45s with
        // no spurious seek report at 0ms beforehand.
        advanceTimeBy(45_000L)
        sent.clear()
        val oldPos = Player.PositionInfo(null, 0, itemA, null, 0, 45_000L, 45_000L, -1, -1)
        val newPos = Player.PositionInfo(null, 1, itemB, null, 1, 0L, 0L, -1, -1)
        current = itemB
        pos = 0L
        reporter.onPositionDiscontinuity(oldPos, newPos, Player.DISCONTINUITY_REASON_SEEK)
        reporter.onMediaItemTransition(itemB, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        runCurrent()

        assertEquals(listOf("ext-a" to "stopped", "ext-b" to "starting", "ext-b" to "playing"), sent.map { it.mediaId to it.state })
        assertEquals(45_000L, sent[0].positionMs)
        reporter.release()
    }

    @Test
    fun reportsMatchStreamIdentityThroughRestartAndSuppressesTransientIdleOnly() = runTest {
        var pos = 0L
        var playing = false
        var speed = 1.0
        var restarts = 0
        var current: MediaItem? = streamItem("ext-42", "q:run:7")
        val sent = mutableListOf<PlaybackReport>()

        val reporter = AndroidPlaybackReporter(
            scope = backgroundScope,
            currentItem = { current },
            positionMs = { pos },
            isPlaying = { playing },
            speed = { speed },
            session = { ReportSession("srv-1", "srv-1", setOf("$OCTO_PLAYBACK_REPORT:1")) },
            fromAnotherServer = { ref, inUse -> ref.sourceId != null && ref.sourceId != inUse },
            restartCount = { restarts },
            send = { _, report ->
                sent += report
                true
            },
            nowMs = { testScheduler.currentTime },
        )

        val ref = parseStreamUri(current!!.localConfiguration!!.uri.toString())!!
        val expectedToken0 = playTokenOf(ref) { restarts }!!
        assertEquals("q:run:7.0", expectedToken0)

        reporter.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        advanceTimeBy(500L)
        playing = true
        pos = 100L
        reporter.onIsPlayingChanged(true)
        runCurrent()

        assertEquals(2, sent.size)
        assertEquals("ext-42", sent[0].mediaId)
        assertEquals(expectedToken0, sent[0].octoPlay)
        assertEquals("starting", sent[0].state)
        assertFalse(sent[0].mayStopBeats)
        assertEquals("playing", sent[1].state)
        assertTrue(sent[1].mayStopBeats)

        // Version-pick restartFresh bumps token, emits starting (no stopped), and
        // suppresses transient STATE_IDLE, isPlaying(false), and SEEK while restarting.
        advanceTimeBy(4_500L)
        restarts = 1
        val expectedToken1 = playTokenOf(ref) { restarts }!!
        assertEquals("q:run:7.1", expectedToken1)
        reporter.onRestart(current!!)
        reporter.whileRestarting {
            playing = false
            reporter.onPlaybackStateChanged(Player.STATE_IDLE)
            reporter.onIsPlayingChanged(false)
            val zeroPos = Player.PositionInfo(null, 0, current, null, 0, 0L, 0L, -1, -1)
            reporter.onPositionDiscontinuity(zeroPos, zeroPos, Player.DISCONTINUITY_REASON_SEEK)
        }
        runCurrent()
        assertEquals(3, sent.size)
        assertEquals("starting", sent[2].state)
        assertEquals(expectedToken1, sent[2].octoPlay)
        assertFalse(sent.any { it.state == "stopped" })

        // Audio starts on the restarted version -> playing with new token.
        advanceTimeBy(1_000L)
        playing = true
        pos = 250L
        reporter.onIsPlayingChanged(true)
        runCurrent()
        assertEquals(4, sent.size)
        assertEquals("playing", sent[3].state)
        assertEquals(expectedToken1, sent[3].octoPlay)

        // STATE_ENDED is NEVER suppressed even if restarting were true, and
        // subsequent onIsPlayingChanged(true) recovers via track(soundPlaying = true).
        advanceTimeBy(4_000L)
        pos = 4_250L
        reporter.whileRestarting {
            reporter.onPlaybackStateChanged(Player.STATE_ENDED)
        }
        runCurrent()
        assertEquals("stopped", sent.last().state)

        advanceTimeBy(5_000L)
        pos = 0L
        playing = true
        reporter.onIsPlayingChanged(true)
        runCurrent()
        assertEquals(listOf("starting", "playing"), sent.takeLast(2).map { it.state })
        assertEquals(expectedToken1, sent.last().octoPlay)

        // Speed change and beat fire on deadline.
        advanceTimeBy(1_000L)
        speed = 2.0
        pos = 1_000L
        reporter.onPlaybackParametersChanged(PlaybackParameters(2.0f))
        runCurrent()
        assertEquals(2.0, sent.last().rate, 0.001)

        pos = 21_000L
        advanceTimeBy(10_000L)
        runCurrent()
        assertTrue(sent.last().isBeat)
        assertEquals(21_000L, sent.last().positionMs)

        reporter.stop()
        reporter.release()
        runCurrent()
        assertEquals("stopped", sent.last().state)
    }

    @Test
    fun sendsNothingWithoutExtensionOnForeignServerLocalFileOrRadio() = runTest {
        val sent = mutableListOf<PlaybackReport>()
        var extensions = emptySet<String>()
        var current: MediaItem? = streamItem("ext-1", "q:run:1", sourceId = "srv-1")
        val reporter = AndroidPlaybackReporter(
            scope = backgroundScope,
            currentItem = { current },
            positionMs = { 0L },
            isPlaying = { true },
            speed = { 1.0 },
            session = { ReportSession("srv-1", "srv-1", extensions) },
            fromAnotherServer = { ref, inUse -> ref.sourceId != null && ref.sourceId != inUse },
            restartCount = { 0 },
            send = { _, r ->
                sent += r
                true
            },
            nowMs = { testScheduler.currentTime },
        )

        // Missing extension.
        reporter.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        reporter.onIsPlayingChanged(true)
        runCurrent()
        assertTrue(sent.isEmpty())

        // Enable extension, then test foreign server, local file, and radio.
        extensions = setOf("$OCTO_PLAYBACK_REPORT:1")
        current = streamItem("ext-2", "q:run:2", sourceId = "srv-other")
        reporter.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

        current = MediaItem.Builder().setMediaId("local-1").setUri("file:///sdcard/music/a.flac").build()
        reporter.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

        current = MediaItem.Builder().setMediaId(radioId("station-1", "FM")).setUri("https://stream.example/live.mp3").build()
        reporter.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

        runCurrent()
        assertTrue(sent.isEmpty())
        reporter.release()
    }

    @Test
    fun reportPlaysOffSuppressesPlaybackReportsAndStreamBeats() = runTest {
        val ref = StreamRef(sourceId = "srv-1", serverId = "ext-9", mimeType = "audio/flac", bitrate = 1000, entry = "q:run:4")
        val (_, beatsOff) = playStreamTokenAndBeats(
            played = true,
            scout = false,
            isOcto = true,
            extensions = setOf("$OCTO_PLAYBACK_REPORT:1"),
            ref = ref,
            restarts = { 0 },
            reportPlays = false,
        )
        assertFalse(beatsOff)

        var reportEnabled = false
        val item = streamItem("ext-a", "q:run:20")
        val sent = mutableListOf<PlaybackReport>()
        val reporter = AndroidPlaybackReporter(
            scope = backgroundScope,
            currentItem = { item },
            positionMs = { 0L },
            isPlaying = { true },
            speed = { 1.0 },
            session = { ReportSession("srv-1", "srv-1", setOf("$OCTO_PLAYBACK_REPORT:1")) },
            fromAnotherServer = { _, _ -> false },
            restartCount = { 0 },
            send = { _, r ->
                sent += r
                true
            },
            nowMs = { testScheduler.currentTime },
            reportPlays = { reportEnabled },
        )
        reporter.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        reporter.onIsPlayingChanged(true)
        runCurrent()
        assertTrue("reportPlayback must stay silent while reportPlays is off", sent.isEmpty())

        reportEnabled = true
        reporter.onIsPlayingChanged(true)
        runCurrent()
        assertEquals(listOf("starting", "playing"), sent.map { it.state })
        reporter.release()
    }
}
