package app.winters.octo

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import app.winters.octo.catalog.AlbumEntity
import app.winters.octo.design.LineSlider
import app.winters.octo.design.OctoColors
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.lyrics.LyricLine
import app.winters.octo.lyrics.LyricWord
import app.winters.octo.lyrics.Lyrics
import app.winters.octo.lyrics.LyricsSource
import app.winters.octo.playback.NowPlaying
import app.winters.octo.player.LocalTitleIconAlpha
import app.winters.octo.player.PlainLyrics
import app.winters.octo.player.SyncedLyrics
import app.winters.octo.player.TitleIconAlpha
import app.winters.octo.player.fractionAt
import app.winters.octo.player.immersive.DarkInk
import app.winters.octo.player.immersive.DarkInkArgb
import app.winters.octo.player.immersive.quietAlpha
import app.winters.octo.player.rememberPositionMs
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
import app.winters.octo.ui.menu.LocalSongMenu
import app.winters.octo.ui.menu.SongMenuState
import app.winters.octo.ui.nav.BarActions
import app.winters.octo.ui.nav.BottomBar
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class AndroidPerfShotsTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    @Before
    fun start() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    }

    private fun save(name: String) {
        ui.compose.waitForIdle()
        val file = File("build/shots/android-perf/$name.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { ui.compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun lineSliderAfterSeekHold() {
        val playerPosMs = 10_000L
        val now = NowPlaying(trackId = "t1", title = "Song", artist = "Artist", durationMs = 240_000L, isPlaying = true, playWhenReady = true)
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                    val position = rememberPositionMs(now, { playerPosMs }, lengthPx = 900f)
                    Column(Modifier.fillMaxWidth().background(Color(0xFF141416)).padding(24.dp)) {
                        LineSlider(
                            fraction = { now.fractionAt(position.longValue) },
                            onSeek = { f -> position.longValue = (f * now.durationMs).toLong() },
                        )
                    }
                }
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        ui.compose.onRoot().performTouchInput { click(center) }
        ui.compose.mainClock.advanceTimeBy(160)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.mainClock.advanceTimeByFrame()
        val file = File("build/shots/android-perf/lineslider-after.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { ui.compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun lineSliderActiveDragShot() {
        val interaction = MutableInteractionSource()
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                    Column(Modifier.fillMaxWidth().background(Color(0xFF141416)).padding(24.dp)) {
                        LineSlider(
                            fraction = { 0.56f },
                            onSeek = {},
                            interactionSource = interaction,
                        )
                    }
                }
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        runBlocking { interaction.emit(DragInteraction.Start()) }
        ui.compose.mainClock.advanceTimeBy(320)
        shadowOf(Looper.getMainLooper()).idle()
        ui.compose.mainClock.advanceTimeByFrame()
        save("lineslider-drag-after")
    }

    @Test
    fun albumGridAfterDark() {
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
        ui.compose.setContent {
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
                            items(albums, key = { it.id }) { album ->
                                AlbumCard(album, onClick = {}, width = null)
                            }
                        }
                    }
                }
            }
        }
        save("album-grid-after")
    }

    @Test
    fun bottomBarTabsAndPlayer() {
        val now = NowPlaying(trackId = "t1", title = "Nightcall", artist = "Kavinsky", durationMs = 240_000L, isPlaying = true, playWhenReady = true)
        val actions = BarActions({}, {}, {}, {}, {}, {}, {})
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(
                    LocalIconVectors provides { DrawnIcons.of(it) },
                    LocalPressSpot provides remember { PressSpot() },
                ) {
                    ProvideOctoTheme(resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)) {
                        Column(
                            Modifier.fillMaxWidth().background(OctoColors.Background).padding(vertical = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            BottomBar(
                                haze = LocalHaze.current,
                                selected = 2,
                                now = now,
                                positionMs = { 96_000L },
                                playerShown = false,
                                actions = actions,
                                artModifier = Modifier,
                                artShape = CircleShape,
                            )
                            BottomBar(
                                haze = LocalHaze.current,
                                selected = 2,
                                now = now,
                                positionMs = { 96_000L },
                                playerShown = true,
                                actions = actions,
                                artModifier = Modifier,
                                artShape = CircleShape,
                            )
                        }
                    }
                }
            }
        }
        save("bottombar-states-after")
    }

    @Test
    fun lyricsContrastLightAndDarkWashes() {
        val plain = Lyrics(
            synced = false,
            source = LyricsSource.Online,
            lines = listOf(
                LyricLine(text = "First verse on a clear morning sky"),
                LyricLine(text = "Every word stays sharp and readable"),
                LyricLine(text = ""),
                LyricLine(text = "Dark ink when the wash is bright"),
            ),
        )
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
                    translation = "Subtitle stays crisp against pale wash",
                ),
                LyricLine(startMs = 4_000L, endMs = 10_000L, text = ""),
                LyricLine(startMs = 10_000L, endMs = 14_000L, text = "Resting lines fade clearly"),
            ),
        )
        ui.compose.setContent {
            PageLocals {
                Column(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalContentColor provides DarkInk) {
                        CompositionLocalProvider(
                            LocalTitleIconAlpha provides quietAlpha(0xFFEAF2FA.toInt(), DarkInkArgb, TitleIconAlpha),
                        ) {
                            Column(Modifier.weight(0.88f).fillMaxWidth().background(Color(0xFFEAF2FA)).padding(horizontal = 16.dp)) {
                                PlainLyrics(plain, ink = DarkInk)
                            }
                        }
                        CompositionLocalProvider(
                            LocalTitleIconAlpha provides quietAlpha(0xFFF3ECE4.toInt(), DarkInkArgb, TitleIconAlpha),
                        ) {
                            Box(Modifier.weight(1.04f).fillMaxWidth().background(Color(0xFFF3ECE4)).padding(horizontal = 16.dp, vertical = 8.dp)) {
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
                        CompositionLocalProvider(
                            LocalTitleIconAlpha provides quietAlpha(0xFF8A8A8A.toInt(), DarkInkArgb, TitleIconAlpha),
                        ) {
                            Box(Modifier.weight(1.04f).fillMaxWidth().background(Color(0xFF8A8A8A)).padding(horizontal = 16.dp, vertical = 8.dp)) {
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
                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                        Box(Modifier.weight(1.04f).fillMaxWidth().background(Color(0xFF141416)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                            SyncedLyrics(
                                lyrics = synced,
                                now = NowPlaying(trackId = "t1", title = "Song", artist = "Artist", durationMs = 20_000L, isPlaying = false),
                                positionMs = { 1_800L },
                                onSeek = {},
                                offsetMs = 0L,
                                ink = Color.White,
                            )
                        }
                    }
                }
            }
        }
        save("lyrics-contrast-after")
    }
}
