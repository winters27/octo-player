package app.winters.octo.desktop.pages

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.settings.AppSettings
import app.winters.octo.desktop.settings.themes
import app.winters.octo.playback.DownloadFormat
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.pickTheme
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

// The Audio quality page's Streaming format row in every theme, with each
// format, its menu open, and at the smallest window, kept as pictures for
// looking at. Only when asked: OCTO_SHOTS=1 ./gradlew :desktop:test --tests
// '*StreamFormatShotsTest*'; saved to OCTO_SHOTS_DIR, else build/shots.
class StreamFormatShotsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun look(theme: ThemeChoice, quality: String, format: DownloadFormat): (AppSettings) -> AppSettings = { settings ->
        val themes = pickTheme(settings.appearance.themes, theme)
        settings.copy(
            appearance = settings.appearance.copy(
                ambientGlow = false,
                accent = AccentChoice.Octo,
                theme = themes.theme,
                themeLight = themes.light,
                themeDark = themes.dark,
                themeMatch = themes.match,
            ),
            playback = settings.playback.copy(streamQuality = quality, streamFormat = format.name),
        )
    }

    private fun keep(image: Image, name: String) {
        val dir = File(System.getenv("OCTO_SHOTS_DIR") ?: "build/shots").apply { mkdirs() }
        File(dir, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    private fun shot(name: String, theme: ThemeChoice, quality: String, format: DownloadFormat, width: Int = 1440, menu: Boolean = false) {
        A11yScene(folder.newFolder(), width = width, height = 900, look = look(theme, quality, format)).use { s ->
            s.onUi { s.app.openSettings(SettingsKey.Quality) }
            keep(s.settle(1_500), name)
            if (menu) {
                val button = s.nodes(merged = true).first { node ->
                    node.config.getOrNull(SemanticsActions.OnClick) != null &&
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == format.label }
                }
                s.onUi { button.config[SemanticsActions.OnClick].action?.invoke() }
                keep(s.settle(1_200), "$name-menu")
            }
        }
    }

    @Test(timeout = 600_000)
    fun theStreamingFormatRowAsPictures() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        for (theme in ThemeChoice.entries) {
            shot("stream-format-${theme.name.lowercase()}", theme, "Standard", DownloadFormat.Opus, menu = theme == ThemeChoice.Octo || theme == ThemeChoice.Daylight)
        }
        shot("stream-format-original", ThemeChoice.Octo, "Original", DownloadFormat.Opus)
        shot("stream-format-narrow-mp3", ThemeChoice.Octo, "DataSaver", DownloadFormat.Mp3, width = 900, menu = true)
    }
}
