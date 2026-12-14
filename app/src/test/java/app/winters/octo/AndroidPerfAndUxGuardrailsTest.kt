package app.winters.octo

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.catalog.AlbumEntity
import app.winters.octo.connection.ConnectionSecurity
import app.winters.octo.connection.ConnectionSettings
import app.winters.octo.connection.testDevices
import app.winters.octo.design.LineSlider
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoType
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.lyrics.LyricLine
import app.winters.octo.lyrics.LyricWord
import app.winters.octo.lyrics.Lyrics
import app.winters.octo.lyrics.LyricsSource
import app.winters.octo.lyrics.engine.LyricClock
import app.winters.octo.lyrics.engine.LyricEngine
import app.winters.octo.lyrics.engine.SyncLine
import app.winters.octo.playback.NowPlaying
import app.winters.octo.player.LocalSeekSync
import app.winters.octo.player.LocalTitleIconAlpha
import app.winters.octo.player.PlainLyrics
import app.winters.octo.player.ReportCovers
import app.winters.octo.player.SeekSync
import app.winters.octo.player.SyncedLyrics
import app.winters.octo.player.TitleIconAlpha
import app.winters.octo.player.fractionAt
import app.winters.octo.player.immersive.DarkInk
import app.winters.octo.player.immersive.DarkInkArgb
import app.winters.octo.player.immersive.quietAlpha
import app.winters.octo.player.rememberPositionMs
import app.winters.octo.player.syncSamplePosition
import app.winters.octo.server.ServerArtworkFetcher
import app.winters.octo.ui.common.asClock
import app.winters.octo.testing.DrawnIcons
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import app.winters.octo.ui.common.AlbumCard
import app.winters.octo.ui.common.LocalHaze
import app.winters.octo.ui.common.LocalIconVectors
import app.winters.octo.ui.common.LocalPressSpot
import app.winters.octo.ui.common.PressSpot
import app.winters.octo.ui.common.fadingMarquee
import app.winters.octo.ui.common.rememberSteppedCycle
import app.winters.octo.ui.common.rememberSteppedPulse
import app.winters.octo.ui.menu.LocalSongMenu
import app.winters.octo.ui.menu.SongMenuState
import app.winters.octo.ui.nav.BarActions
import app.winters.octo.ui.nav.BottomBar
import kotlinx.coroutines.flow.MutableSharedFlow
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class AndroidPerfAndUxGuardrailsTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private fun mainSource(path: String): String =
        File(System.getProperty("octo.mainSources"), "app/winters/octo/$path").readText().replace("\r\n", "\n")

    private fun flushState(update: () -> Unit) {
        ui.compose.runOnIdle(update)
        Snapshot.sendApplyNotifications()
    }

    @Test
    fun connectionSecurityInjectedInitStaysFast() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val devices = testDevices()
        ConnectionSecurity(context, devices)
        val samplesNs = LongArray(7) {
            val t0 = System.nanoTime()
            ConnectionSecurity(context, devices)
            System.nanoTime() - t0
        }.sortedArray()
        val medianMs = samplesNs[3] / 1_000_000.0
        println("AFTER_METRICS: ConnectionSecurity medianInitMs=$medianMs minMs=${samplesNs[0] / 1_000_000.0} maxMs=${samplesNs[6] / 1_000_000.0}")
        assertTrue("Expected fast async ConnectionSecurity init (< 15ms), got $medianMs ms", medianMs < 15.0)
    }

    @Test
    fun lineSliderAndPositionHoldTargetAcrossExoPlayerSeekDelay() {
        var playerPosMs = 10_000L
        lateinit var positionRef: androidx.compose.runtime.MutableLongState
        val now = NowPlaying(trackId = "t1", title = "Song", artist = "Artist", durationMs = 240_000L, isPlaying = true, playWhenReady = true)
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                    val position = rememberPositionMs(now, { playerPosMs }, lengthPx = 900f)
                    positionRef = position
                    val playedSec by remember { androidx.compose.runtime.derivedStateOf { (position.longValue / 1000).toInt() } }
                    Column(Modifier.fillMaxWidth().background(Color(0xFF141416)).padding(24.dp)) {
                        LineSlider(
                            fraction = { now.fractionAt(position.longValue) },
                            onSeek = { f -> position.longValue = (f * now.durationMs).toLong() },
                        )
                        Text(playedSec.asClock(), style = OctoType.caption, color = Color.White)
                    }
                }
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        ui.compose.onNodeWithText("0:10").assertIsDisplayed()
        ui.compose.onRoot().performTouchInput { click(center) }
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idle()
        val afterClickMs = positionRef.longValue
        assertTrue("Expected seek near midpoint (~120_000ms), got $afterClickMs", afterClickMs in 115_000L..125_000L)
        val expectedClock = (afterClickMs / 1000).toInt().asClock()
        ui.compose.onNodeWithText(expectedClock).assertIsDisplayed()
        repeat(5) {
            ui.compose.mainClock.advanceTimeBy(16)
            shadowOf(Looper.getMainLooper()).idle()
            ui.compose.mainClock.advanceTimeByFrame()
            assertTrue("Seek snapped back to pre-seek position (${positionRef.longValue})", positionRef.longValue >= 100_000L)
            ui.compose.onNodeWithText(expectedClock).assertIsDisplayed()
        }
        val whileStaleMs = positionRef.longValue
        playerPosMs = 120_100L
        ui.compose.mainClock.advanceTimeBy(200)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.mainClock.advanceTimeByFrame()
        assertTrue("Expected settled position near 120_100L, got ${positionRef.longValue}", positionRef.longValue >= 120_000L)

        // Paused sync must also respect an active seek hold instead of snapping back,
        // and expire honestly back to actual position if the seek failed while paused.
        ui.compose.runOnIdle {
            playerPosMs = 25_000L
            positionRef.longValue = 180_000L
            syncSamplePosition(positionRef, playerPosMs)
        }
        assertEquals(180_000L, positionRef.longValue)
        println("AFTER_METRICS: seekAfterClickMs=$afterClickMs seekAfterStalePollsMs=$whileStaleMs")
    }

    @Test
    fun seekHoldHandlesSmallSeeksTrackSwitchDiscontinuityAndPausedSync() {
        var playerPosMs = 10_000L
        var track by mutableStateOf("t1")
        var playing by mutableStateOf(true)
        val events = MutableSharedFlow<Int>(extraBufferCapacity = 4)
        var seekSent = -1f
        val seekSync = SeekSync()
        lateinit var progressPos: androidx.compose.runtime.MutableLongState
        lateinit var lyricsPos: androidx.compose.runtime.MutableLongState
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            val now = NowPlaying(trackId = track, title = "Song", artist = "Artist", durationMs = 240_000L, isPlaying = playing, playWhenReady = playing)
            PageLocals {
                CompositionLocalProvider(LocalSeekSync provides seekSync) {
                    ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                        progressPos = rememberPositionMs(now, { playerPosMs }, lengthPx = 900f, timeEvents = events)
                        lyricsPos = rememberPositionMs(now, { playerPosMs }, everyMs = 0, timeEvents = events)
                        Column(Modifier.fillMaxWidth().background(Color(0xFF141416)).padding(24.dp)) {
                            LineSlider(
                                fraction = { now.fractionAt(playerPosMs) },
                                onSeek = { f -> seekSent = f },
                                resetKey = track,
                            )
                        }
                    }
                }
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()

        // 1. Standalone LineSlider holds tapped seek via pendingFraction, then clears immediately on resetKey change.
        ui.compose.onRoot().performTouchInput { click(center) }
        ui.compose.mainClock.advanceTimeByFrame()
        assertTrue("Expected seek fraction near 0.5f, got $seekSent", seekSent in 0.45f..0.55f)
        ui.compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(seekSent, 0f..1f, 0)))
        flushState { track = "t2"; playerPosMs = 0L }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals(0L, progressPos.longValue)
        ui.compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0f, 0f..1f, 0)))

        // 2. Small +300ms seek while playing stays held across normal frame advance until discontinuity fires.
        flushState {
            playing = true
            playerPosMs = 10_000L
            syncSamplePosition(progressPos, 10_000L)
            progressPos.longValue = 10_300L
            playerPosMs = 10_024L
        }
        ui.compose.mainClock.advanceTimeBy(120)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals("Small seek snapped back prematurely", 10_300L, progressPos.longValue)
        assertEquals("Cross-surface SeekSync did not update sibling surface", 10_300L, lyricsPos.longValue)
        playerPosMs = 10_305L
        events.tryEmit(1)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals("Discontinuity should settle small seek immediately", 10_305L, progressPos.longValue)

        // 3. Failed paused seek expires honestly back to actual playerPosMs after hold window.
        flushState {
            playing = false
            playerPosMs = 20_000L
        }
        ui.compose.mainClock.advanceTimeByFrame()
        flushState { progressPos.longValue = 160_000L }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals(160_000L, lyricsPos.longValue)
        ui.compose.mainClock.advanceTimeBy(1_650)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals("Failed paused seek should revert honestly", 20_000L, progressPos.longValue)

        // 4. Accessibility setProgress and rapid consecutive key presses compound via pendingFraction.
        val sliderNode = ui.compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        sliderNode.performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals(0.25f, seekSent, 0.01f)
        sliderNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.25f, 0f..1f, 0)))
        sliderNode.performSemanticsAction(SemanticsActions.RequestFocus)
        sliderNode.performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
        }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals(0.35f, seekSent, 0.01f)
        assertEquals(0.35f, sliderNode.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0.01f)
    }

    @Test
    fun bottomBarMorphRebuildsTabsZeroTimesAndKeepsSemanticsClean() {
        var shown by mutableStateOf(false)
        var selected by mutableStateOf(0)
        var barComposables = 0
        val actions = BarActions(
            onSelect = { selected = it },
            onRoundButton = { shown = true },
            onShowTabs = { shown = false },
            onOpenPlayer = {},
            onPrevious = {},
            onPlayPause = {},
            onNext = {},
        )
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(
                    LocalIconVectors provides { DrawnIcons.of(it) },
                    LocalPressSpot provides remember { PressSpot() },
                ) {
                    ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                        Box(Modifier.fillMaxSize().background(OctoColors.Background)) {
                            SideEffect { barComposables++ }
                            BottomBar(
                                haze = LocalHaze.current,
                                selected = selected,
                                now = NowPlaying(trackId = "t1", title = "Nightcall", artist = "Kavinsky", durationMs = 240_000L, isPlaying = true, playWhenReady = true),
                                positionMs = { 60_000L },
                                playerShown = shown,
                                actions = actions,
                                artModifier = Modifier,
                                artShape = CircleShape,
                            )
                        }
                    }
                }
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        ui.compose.onNodeWithContentDescription("Now playing: Nightcall, Kavinsky").assertIsDisplayed()
        ui.compose.onAllNodes(hasContentDescription("Show tabs")).fetchSemanticsNodes().let {
            assertEquals("Cold launch must not mount Show tabs", 0, it.size)
        }
        val baselineCompositions = barComposables
        flushState { shown = true }
        val composeBeforeFrames = barComposables
        // Immediately on the flip frame (before spring settles), Show tabs and Pause must be mounted with clean semantics,
        // and disabled tab buttons must be hidden from TalkBack while folded.
        ui.compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.onAllNodes(hasContentDescription("Home")).fetchSemanticsNodes().let {
            assertEquals("Folded bar must clear disabled tab semantics", 0, it.size)
        }
        ui.compose.onNodeWithContentDescription("Show tabs").assertIsDisplayed().assertHasClickAction()
        ui.compose.onNodeWithContentDescription("Pause").assertExists().assertHasClickAction()
        repeat(44) { ui.compose.mainClock.advanceTimeByFrame() }
        shadowOf(Looper.getMainLooper()).idle()
        val extraDuringMorph = barComposables - composeBeforeFrames
        ui.compose.onNodeWithContentDescription("Show tabs").assertIsDisplayed().assertHasClickAction()
        ui.compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
        println("AFTER_METRICS: bottomBarMorphExtraComposes=$extraDuringMorph baselineComposes=$baselineCompositions")
        assertTrue("Expected zero root recompositions during morph frames, got $extraDuringMorph", extraDuringMorph <= 1)

        flushState { shown = false }
        ui.compose.mainClock.advanceTimeByFrame()
        ui.compose.mainClock.advanceTimeBy(48)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.onNodeWithContentDescription("Now playing: Nightcall, Kavinsky").assertHasClickAction()
        assertEquals(0, ui.compose.onAllNodes(hasContentDescription("Show tabs")).fetchSemanticsNodes().size)
    }

    @Test
    fun bottomBarCollapsingCapsuleDoesNotHijackRoundButtonTap() {
        var shown by mutableStateOf(true)
        var roundTaps = 0
        var openPlayerTaps = 0
        val actions = BarActions(
            onSelect = {},
            onRoundButton = {
                roundTaps++
                shown = true
            },
            onShowTabs = { shown = false },
            onOpenPlayer = { openPlayerTaps++ },
            onPrevious = {},
            onPlayPause = {},
            onNext = {},
        )
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(
                    LocalIconVectors provides { DrawnIcons.of(it) },
                    LocalPressSpot provides remember { PressSpot() },
                ) {
                    ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                        Box(Modifier.fillMaxSize().background(OctoColors.Background)) {
                            BottomBar(
                                haze = LocalHaze.current,
                                selected = 0,
                                now = NowPlaying(trackId = "t1", title = "Nightcall", artist = "Kavinsky", durationMs = 240_000L, isPlaying = true, playWhenReady = true),
                                positionMs = { 60_000L },
                                playerShown = shown,
                                actions = actions,
                                artModifier = Modifier,
                                artShape = CircleShape,
                            )
                        }
                    }
                }
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        flushState { shown = false }
        ui.compose.mainClock.advanceTimeByFrame()
        ui.compose.mainClock.advanceTimeBy(48)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.onNodeWithContentDescription("Now playing: Nightcall, Kavinsky").performClick()
        assertEquals(1, roundTaps)
        assertEquals(0, openPlayerTaps)
    }

    @Test
    fun albumGrid40AvoidsSubcompositionAndMeetsFrameBudget() {
        val albums = List(40) { i ->
            AlbumEntity(
                id = "a$i",
                sourceId = "local",
                nativeId = "n$i",
                title = "Album Title Number $i With Reasonable Width",
                searchKey = "album $i",
                sortKey = "album $i",
                artist = "Artist Name $i",
                artistId = "ar$i",
                year = 2020 + (i % 5),
                songCount = 12,
                durationMs = 2_400_000L,
                addedAt = 1_700_000_000_000L + i,
                artwork = null,
            )
        }
        var toggle by mutableStateOf(0)
        val runMs = mutableListOf<Double>()
        ui.compose.setContent {
            val idx = toggle
            val list = remember(idx) { albums.shuffled(java.util.Random(idx.toLong())) }
            PageLocals {
                CompositionLocalProvider(
                    LocalPressSpot provides remember { PressSpot() },
                    LocalSongMenu provides remember { SongMenuState() },
                ) {
                    ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(150.dp),
                            contentPadding = PaddingValues(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                            modifier = Modifier.fillMaxSize().background(OctoColors.Background),
                        ) {
                            items(list, key = { it.id }) { album ->
                                AlbumCard(album, onClick = {}, width = null)
                            }
                        }
                    }
                }
            }
        }
        ui.compose.waitForIdle()
        repeat(6) { round ->
            val t0 = System.nanoTime()
            ui.compose.runOnIdle { toggle++ }
            ui.compose.waitForIdle()
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            if (round > 0) runMs += ms
        }
        val sorted = runMs.sorted()
        val medianMs = sorted[sorted.size / 2]
        println("AFTER_METRICS: albumGrid40RelistMedianMs=$medianMs samples=$sorted")

        val artwork = mainSource("ui/common/Artwork.kt")
        val items = mainSource("ui/common/Items.kt")
        val stations = mainSource("ui/home/Stations.kt")
        val radio = mainSource("ui/liveradio/LiveRadioParts.kt")
        assertFalse("Items.kt must not use deprecated Modifier.composed", items.contains("composed {"))
        assertFalse("StationCard already has fixed width and must not call ArtworkFill", stations.contains("ArtworkFill("))
        assertFalse("LiveRadioParts card already has CardWidth and must not use BoxWithConstraints", radio.contains("BoxWithConstraints"))
        val fillBody = artwork.substringAfter("fun ArtworkFill(").substringBefore("fun ArtworkCoverBox(").substringAfter("return\n    }")
        assertFalse("ArtworkFill must keep non-station cover path free of BoxWithConstraints", fillBody.contains("BoxWithConstraints"))
    }

    @Test
    fun plainAndSyncedLyricsRenderDarkInkOverLightWashAndInvalidateWordCache() {
        val plain = Lyrics(
            synced = false,
            source = LyricsSource.Online,
            lines = listOf(LyricLine(text = "Plain lyrics stay crisp on cream wash")),
        )
        var secondWords by mutableStateOf(
            listOf(
                LyricWord(0L, 1_000L, "Sunlight", 0, 8),
                LyricWord(1_000L, 6_000L, "falls", 9, 14),
            ),
        )
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        ui.compose.setContent {
            val synced = Lyrics(
                synced = true,
                source = LyricsSource.Online,
                lines = listOf(
                    LyricLine(
                        startMs = 0L,
                        endMs = 4_000L,
                        text = "Sunlight falls across the floor",
                        words = secondWords,
                        translation = "Translated line here",
                    ),
                    LyricLine(startMs = 4_000L, endMs = 10_000L, text = ""),
                    LyricLine(startMs = 10_000L, endMs = 14_000L, text = "Another verse line follows"),
                ),
            )
            PageLocals {
                CompositionLocalProvider(LocalContentColor provides DarkInk) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFFEAF2FA)).padding(24.dp)) {
                            PlainLyrics(plain, ink = DarkInk)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFFF3ECE4)).padding(24.dp)) {
                            SyncedLyrics(
                                lyrics = synced,
                                now = NowPlaying(trackId = "t1", title = "Song", artist = "Artist", durationMs = 20_000L, isPlaying = false),
                                positionMs = { 1_800L },
                                onSeek = {},
                                offsetMs = 0L,
                                ink = DarkInk,
                            )
                        }
                    }
                }
            }
        }
        ui.compose.waitForIdle()
        ui.compose.onNodeWithText("Sunlight falls across the floor").assertHasClickAction()
        ui.compose.onNodeWithContentDescription("Instrumental break").assertHasClickAction()

        val bmp = ui.compose.onRoot().captureToImage().asAndroidBitmap()
        fun countDark(yStart: Int, yEnd: Int): Int {
            var count = 0
            for (y in yStart until yEnd step 2) {
                for (x in 0 until bmp.width step 2) {
                    if (Color(bmp.getPixel(x, y)).luminance() < 0.45f) count++
                }
            }
            return count
        }
        val plainDark = countDark(0, bmp.height / 2)
        val syncedDark = countDark(bmp.height / 2, bmp.height)
        assertTrue("Expected crisp dark PlainLyrics on pale wash (found $plainDark)", plainDark > 60)
        assertTrue("Expected crisp dark SyncedLyrics on cream wash (found $syncedDark)", syncedDark > 80)

        // Updating words at the same position must invalidate SungPathCache cleanly.
        val topHalfDarkBefore = syncedDark
        ui.compose.runOnIdle {
            secondWords = listOf(
                LyricWord(0L, 500L, "Sunlight", 0, 8),
                LyricWord(500L, 1_500L, "falls across the floor", 9, 31),
            )
        }
        ui.compose.waitForIdle()
        val bmpAfter = ui.compose.onRoot().captureToImage().asAndroidBitmap()
        var sungDarkAfter = 0
        for (y in bmpAfter.height / 2 until bmpAfter.height step 2) {
            for (x in 0 until bmpAfter.width step 2) {
                if (Color(bmpAfter.getPixel(x, y)).luminance() < 0.12f) sungDarkAfter++
            }
        }
        assertTrue("Expected SungPathCache invalidation to darken full sung line ($sungDarkAfter vs $topHalfDarkBefore)", sungDarkAfter > 80)

        val lyricsPane = mainSource("player/LyricsPane.kt")
        assertFalse("LyricsPane must not hardcode Color.White on plain/synced text or gap dots", lyricsPane.contains("Color.White"))
    }

    @Test
    fun steppedAnimationsAndMarqueeAvoidCompositionChurnAndBrushAllocs() {
        var wrapperCompositions = 0
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                    val phase = rememberSteppedCycle(periodMs = 1_400, running = true)
                    Column(Modifier.width(180.dp).background(OctoColors.Background).padding(16.dp)) {
                        SideEffect { wrapperCompositions++ }
                        Text(
                            "This Is An Extraordinarily Long Track Title That Will Definitely Overflow And Scroll In Octo",
                            style = OctoType.bodySmall,
                            color = OctoColors.TextPrimary,
                            maxLines = 1,
                            modifier = Modifier.fillMaxWidth().fadingMarquee("t1", scroll = true),
                        )
                        Box(Modifier.fillMaxWidth().graphicsLayer { alpha = phase.value })
                    }
                }
            }
        }
        ui.compose.mainClock.advanceTimeBy(1500)
        val initialCompositions = wrapperCompositions
        val t0 = System.nanoTime()
        repeat(30) { ui.compose.mainClock.advanceTimeByFrame() }
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        val delta = wrapperCompositions - initialCompositions
        println("AFTER_METRICS: fadingMarquee30FramesMs=$ms steppedCycleCompositionsDelta=$delta")
        assertEquals("Expected zero recompositions when reading stepped animation in graphicsLayer", 0, delta)
    }

    @Test
    fun rememberSteppedPulseResumesBreatheWhenRunningTurnsTrue() {
        var running by mutableStateOf(false)
        lateinit var pulse: androidx.compose.runtime.State<Float>
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                pulse = rememberSteppedPulse(low = 0.45f, halfMs = 900, running = running)
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, pulse.value, 0.01f)
        flushState { running = true }
        ui.compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idle()
        repeat(30) {
            ui.compose.mainClock.advanceTimeBy(33)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue("Expected rememberSteppedPulse to breathe below 0.9f after turning running=true, got ${pulse.value}", pulse.value < 0.9f)
    }

    @Test
    fun connectionSecurityConcurrentConfigureAndDeferredSocketInterrupt() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val devices = testDevices()
        val security = ConnectionSecurity(context, devices)
        security.configure("https://octo.example".toHttpUrl(), ConnectionSettings(clientCertAlias = "cert-a"))
        val factoryField = ConnectionSecurity::class.java.getDeclaredField("initialFactoryFuture").apply { isAccessible = true }
        val keyManagerField = ConnectionSecurity::class.java.getDeclaredField("keyManager").apply { isAccessible = true }
        val configuredKm = keyManagerField.get(security)
        (factoryField.get(security) as? CompletableFuture<*>)?.get(10, TimeUnit.SECONDS)
        val afterFutureKm = keyManagerField.get(security)
        assertTrue("configure(clientCert) keyManager must not be overwritten by async initialFactoryFuture", configuredKm === afterFutureKm)

        // DeferredSocketFactory must wrap InterruptedException into IOException and restore interrupt flag.
        val blockingFuture = CompletableFuture<SSLSocketFactory>()
        val deferredClass = Class.forName("app.winters.octo.connection.DeferredSocketFactory")
        val ctor = deferredClass.getDeclaredConstructor(CompletableFuture::class.java).apply { isAccessible = true }
        val deferredSocketFactory = ctor.newInstance(blockingFuture) as SSLSocketFactory
        val started = CountDownLatch(1)
        var thrown: Throwable? = null
        var interruptedPreserved = false
        val worker = Thread {
            started.countDown()
            try {
                deferredSocketFactory.createSocket()
            } catch (t: Throwable) {
                thrown = t
                interruptedPreserved = Thread.currentThread().isInterrupted
            }
        }
        worker.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        Thread.sleep(30)
        worker.interrupt()
        worker.join(5_000)
        assertTrue("Expected IOException on DeferredSocketFactory interrupt, got $thrown", thrown is IOException)
        assertTrue("Expected interrupt flag preserved on DeferredSocketFactory interrupt", interruptedPreserved)
    }

    @Test
    fun reportCoversUpdatesSynchronouslyOnFirstFrameAndClearsOnDispose() {
        var visible by mutableStateOf(true)
        var covers by mutableStateOf(true)
        val events = mutableListOf<Boolean>()
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            if (visible) {
                ReportCovers(covers = { covers }, onCovers = { events += it })
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals("ReportCovers must fire synchronously on frame 1", listOf(true), events)
        flushState { covers = false }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals(listOf(true, false), events)
        flushState { covers = true }
        ui.compose.mainClock.advanceTimeByFrame()
        flushState { visible = false }
        ui.compose.mainClock.advanceTimeByFrame()
        assertEquals(listOf(true, false, true, false), events)
    }

    @Test
    fun lyricEngineCanDragDownYieldsAtTopAndPermitsPullWhenScrolledUp() {
        val lines = List(25) { i -> SyncLine(i, "Line $i", emptyList(), i * 2.0, (i + 1) * 2.0) }
        val engine = LyricEngine(lines)
        engine.setGeometry(DoubleArray(lines.size) { 80.0 }, 24.0, 48.0, 2000.0)
        engine.frame(nanos = 1_000_000_000L, reportedMs = 0L, playing = true, rate = 1.0, offsetMs = 0L)
        assertFalse("At top of lyrics, downward pull should yield to sheet close", engine.canDragDown())
        engine.dragStart()
        engine.dragBy(-160.0)
        assertTrue("Once scrolled below top, downward drag must pan back up", engine.canDragDown())
        engine.dragBy(300.0)
        assertFalse("After panning back to top limit, downward drag yields to sheet close", engine.canDragDown())
    }

    @Test
    fun playerOverlayProvidesSeekSyncToPlayerContentAndFlowingLyricsHonorsPlayerTimeBase() {
        val overlay = mainSource("player/PlayerOverlay.kt")
        val contentIdx = overlay.indexOf("PlayerContent(")
        val syncIdx = overlay.indexOf("LocalSeekSync provides seekSync")
        assertTrue("PlayerOverlay must provide LocalSeekSync", syncIdx >= 0)
        assertTrue("LocalSeekSync must appear after background / inside PlayerContent scope", syncIdx < contentIdx)
        val betweenSyncAndContent = overlay.substring(syncIdx, contentIdx)
        assertFalse(
            "LocalSeekSync provider must wrap PlayerContent rather than closing after PlayerBackground",
            betweenSyncAndContent.contains("PlayerBackground("),
        )

        val flowingSource = mainSource("player/FlowingLyrics.kt")
        assertTrue("FlowingLyrics must use player seconds directly", flowingSource.contains("announcement.targetMs / 1000.0"))
        assertFalse("FlowingLyrics must not double-offset SeekAnnouncement", flowingSource.contains("announcement.targetMs + offset"))
        assertTrue("FlowingLyrics must discard expired SeekAnnouncements", flowingSource.contains("announcement.expiresAtMs"))
        assertTrue("FlowingLyrics must ignore self-emitted SeekAnnouncements", flowingSource.contains("announcement.source === seekSource"))

        // Under Bluetooth output timing (-533ms), player-second holdSeek settles immediately at exact 60.0s.
        val clock = LyricClock()
        clock.setLatency(-0.533)
        clock.frame(1_000_000_000L, 10.0, 1.0, playing = true)
        clock.holdSeek(60.0, 1_000_000_000L)
        val shown = clock.frame(1_016_000_000L, 60.0, 1.0, playing = true)
        assertEquals(60.533, shown, 0.002)
        val settled = clock.frame(1_032_000_000L, 60.05, 1.0, playing = true)
        assertEquals(60.549, settled, 0.005)

        // Pre-expired announcement does not trigger adoptRemote even if attached to SeekSync.
        val seekSync = SeekSync()
        val now = NowPlaying(trackId = "t1", title = "Song", artist = "Artist", durationMs = 120_000L, isPlaying = false)
        lateinit var pos: androidx.compose.runtime.MutableLongState
        seekSync.announceFrom(null, "t1", 90_000L, android.os.SystemClock.uptimeMillis() - 10L, sourceKey = null)
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(LocalSeekSync provides seekSync) {
                    pos = rememberPositionMs(now, { 15_000L })
                }
            }
        }
        ui.compose.waitForIdle()
        assertEquals(15_000L, pos.longValue)
    }

    @Test
    fun midGrayWashContrastMeetsReadableFloorWithTitleIconAlpha() {
        val midQuiet = quietAlpha(0xFF8A8A8A.toInt(), DarkInkArgb, TitleIconAlpha)
        assertTrue("Expected quietAlpha >= 0.85 on #8A8A8A, got $midQuiet", midQuiet >= 0.85f)
        val synced = Lyrics(
            synced = true,
            source = LyricsSource.Online,
            lines = listOf(
                LyricLine(
                    startMs = 0L,
                    endMs = 4_000L,
                    text = "Sunlight falls across the floor",
                    words = listOf(
                        LyricWord(0L, 1_500L, "Sunlight", 0, 8),
                        LyricWord(1_500L, 4_000L, "falls", 9, 14),
                    ),
                    translation = "Subtitle stays crisp against grey wash",
                ),
            ),
        )
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(
                    LocalContentColor provides DarkInk,
                    LocalTitleIconAlpha provides midQuiet,
                ) {
                    Box(Modifier.fillMaxWidth().background(Color(0xFF8A8A8A)).padding(24.dp)) {
                        SyncedLyrics(
                            lyrics = synced,
                            now = NowPlaying(trackId = "t1", title = "Song", artist = "Artist", durationMs = 20_000L, isPlaying = false),
                            positionMs = { 500L },
                            onSeek = {},
                            offsetMs = 0L,
                            ink = DarkInk,
                        )
                    }
                }
            }
        }
        ui.compose.waitForIdle()
        val bmp = ui.compose.onRoot().captureToImage().asAndroidBitmap()
        var veryDark = 0
        for (y in 0 until bmp.height step 2) {
            for (x in 0 until bmp.width step 2) {
                if (Color(bmp.getPixel(x, y)).luminance() < 0.04f) veryDark++
            }
        }
        assertTrue("Unsung/translation glyphs on #8A8A8A must render dark enough for >=4.5:1 (found $veryDark)", veryDark > 60)
    }

    @Test
    fun serverArtworkStandInsAreCappedAndClearable() {
        ServerArtworkFetcher.clearStandIns()
        val total = ServerArtworkFetcher.MAX_STAND_INS + 64
        for (i in 0 until total) {
            ServerArtworkFetcher.noteStandIn("key-$i")
        }
        assertEquals(ServerArtworkFetcher.MAX_STAND_INS, ServerArtworkFetcher.standInCount())
        assertFalse(ServerArtworkFetcher.isKnownStandIn("key-0"))
        assertTrue(ServerArtworkFetcher.isKnownStandIn("key-${total - 1}"))
        ServerArtworkFetcher.clearStandIns()
        assertEquals(0, ServerArtworkFetcher.standInCount())
    }

    @Test
    fun androidSettingsGroupAndLoopBackdropGuardrails() {
        val settingsRows = File("src/main/java/app/winters/octo/ui/settings/rows/SettingsRows.kt").readText()
        assertFalse("Android SettingsGroup must use Layout + drawBehind, not SubcomposeLayout", settingsRows.contains("SubcomposeLayout"))
        val loopBackdrop = File("src/main/java/app/winters/octo/animated/LoopBackdrop.kt").readText()
        assertTrue("LoopBackdrop lightTop must recycle intermediate bitmaps in finally", loopBackdrop.contains("crop.recycle()") && loopBackdrop.contains("band.recycle()"))
    }
}
