package app.winters.octo.desktop.i18n

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.i18n.AppLanguage
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import org.jetbrains.skia.EncodedImageFormat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

// Renders real Desktop screenshots in Russian into desktop/build/shots/ru/ when OCTO_SHOTS=1.
class RussianDesktopShotsTest {
    @get:Rule val folder = TemporaryFolder()

    @After
    fun restoreEnglish() {
        OctoStrings.setLocale(OctoLocale.En)
    }

    @Test(timeout = 180_000)
    fun captureRussianDesktopScreens() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        val out = File("build/shots/ru").apply { mkdirs() }
        OctoStrings.setLanguage(AppLanguage.Ru)
        A11yScene(
            folder.newFolder(),
            reduceMotion = true,
            width = 1440,
            height = 900,
            look = { it.copy(appearance = it.appearance.copy(language = AppLanguage.Ru.code)) },
        ).use { scene ->
            fun save(name: String) {
                val image = scene.settleStill(ms = 400, quiet = 120, most = 2_500)
                try {
                    File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                } finally {
                    image.close()
                }
            }

            // 1. Russian Home + Sidebar
            scene.render(8)
            save("ru_desktop_home")

            // 2. Russian Settings (Playback default page + Russian Settings Nav)
            scene.onUi { scene.app.openSettings(SettingsKey.Playback) }
            scene.render(8)
            save("ru_desktop_settings")

            // 3. Russian Appearance (ThemePicker + Language picker + Russian Settings Nav)
            scene.onUi { scene.app.openSettings(SettingsKey.Look) }
            scene.render(8)
            save("ru_desktop_appearance")

            // 4. Russian Appearance with Language dropdown menu open
            scene.onUi {
                val langButton = scene.nodes(merged = true).firstOrNull { node ->
                    val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                    val desc = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    (texts.any { it.contains("Русский") } || desc.any { it.contains("Русский") }) &&
                        node.config.getOrNull(SemanticsActions.OnClick) != null
                }
                langButton?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            }
            scene.render(8)
            save("ru_desktop_language_picker")

            // 5. Russian Appearance scrolled to lower section (Window background, Full player, Covers, Motion)
            scene.onUi { scene.app.openSettings(SettingsKey.Look, "motion.calm-motion") }
            scene.render(12)
            save("ru_desktop_appearance_bottom")
        }
    }
}
