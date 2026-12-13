package app.winters.octo.ui.settings

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.playback.DownloadFormat
import app.winters.octo.playback.STREAM_FORMAT_HELP
import app.winters.octo.playback.STREAM_FORMAT_MP3_ONLY
import app.winters.octo.playback.STREAM_FORMAT_TITLE
import app.winters.octo.playback.StreamQuality
import app.winters.octo.player.StreamPrefs
import app.winters.octo.testing.DrawnIcons
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import app.winters.octo.ui.common.ChoiceRequest
import app.winters.octo.ui.common.ChoiceSheet
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.common.LocalIconVectors
import app.winters.octo.ui.settings.rows.SettingsGroup
import app.winters.octo.ui.settings.rows.SettingsPageFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

// The Streaming rows of Audio quality: what they say for each format and
// server, and, with OCTO_SHOTS=1, pictures of them in every theme, on a small
// phone and with large text (build/shots/streaming).
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class StreamFormatRowsTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val prefs = mutableStateOf(StreamPrefs())
    private lateinit var sheet: ChoiceSheet

    private fun open(start: StreamPrefs, startsPartway: Boolean = true, theme: ThemeChoice = ThemeChoice.Octo, text: Float = 1f) {
        prefs.value = start
        ui.compose.setContent {
            val density = LocalDensity.current.density
            PageLocals {
                CompositionLocalProvider(LocalIconVectors provides { DrawnIcons.of(it) }, LocalDensity provides Density(density, text)) {
                    ProvideOctoTheme(resolvePalette(theme, AccentChoice.Octo, null, false)) {
                        Box(Modifier.fillMaxSize().background(OctoColors.Background)) {
                            SettingsPageFrame("Audio quality", onBack = {}) {
                                SettingsGroup(title = "Streaming", icon = OctoIcons.Wifi) {
                                    StreamRows(
                                        prefs.value, startsPartway, wifiLimit = 0, mobileLimit = 0,
                                        setWifi = { prefs.value = prefs.value.copy(wifi = it) },
                                        setMobile = { prefs.value = prefs.value.copy(mobile = it) },
                                        setFormat = { prefs.value = prefs.value.copy(format = it) },
                                    )
                                }
                            }
                            sheet = LocalChoiceSheet.current
                        }
                    }
                }
            }
        }
        ui.compose.waitForIdle()
    }

    private fun has(text: String) = ui.compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun pickingAFormatRenamesTheSizesAndIsKept() {
        open(StreamPrefs(mobile = StreamQuality.Kbps128))
        assertTrue(has("128 kbps MP3") && has(STREAM_FORMAT_HELP))
        ui.compose.onNodeWithText(STREAM_FORMAT_TITLE, useUnmergedTree = true).performClick()
        ui.compose.waitForIdle()
        val asked = sheet.open as ChoiceRequest
        assertEquals(listOf("Opus", "AAC", "MP3"), asked.choices.map { it.label })
        assertEquals("MP3", asked.choices[asked.selected].label)
        ui.compose.runOnIdle { asked.onPick(0) }
        ui.compose.waitForIdle()
        assertEquals(DownloadFormat.Opus, prefs.value.format)
        assertTrue(has("128 kbps Opus"))
    }

    @Test
    fun aServerThatCannotStartPartwaySaysItSendsMp3() {
        open(StreamPrefs(mobile = StreamQuality.Kbps128, format = DownloadFormat.Opus), startsPartway = false)
        assertTrue(has("128 kbps MP3") && has(STREAM_FORMAT_MP3_ONLY))
    }

    private fun shot(name: String) {
        ui.compose.waitForIdle()
        val file = File("build/shots/streaming/$name.png").apply { parentFile.mkdirs() }
        file.outputStream().use { ui.compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun pictures(theme: ThemeChoice) {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        open(StreamPrefs(mobile = StreamQuality.Kbps128, format = DownloadFormat.Opus), theme = theme)
        shot("rows-${theme.name.lowercase()}")
    }

    @Test fun picturesOcto() = pictures(ThemeChoice.Octo)

    @Test fun picturesMoss() = pictures(ThemeChoice.Moss)

    @Test fun picturesDusk() = pictures(ThemeChoice.Dusk)

    @Test fun picturesDaylight() = pictures(ThemeChoice.Daylight)

    @Test fun picturesPaper() = pictures(ThemeChoice.Paper)

    @Test
    @Config(qualifiers = "w360dp-h640dp-320dpi")
    fun picturesSmallPhoneLargeTextMp3Only() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        open(StreamPrefs(wifi = StreamQuality.Kbps320, mobile = StreamQuality.Kbps128, format = DownloadFormat.Opus), startsPartway = false, text = 1.3f)
        shot("rows-small-mp3-only")
    }
}
