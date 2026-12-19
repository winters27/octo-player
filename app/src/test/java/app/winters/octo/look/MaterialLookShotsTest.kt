package app.winters.octo.look

import android.content.Context
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.winters.octo.covers.lchToArgb
import app.winters.octo.covers.toLch
import app.winters.octo.player.immersive.relativeLuminance
import app.winters.octo.theme.AppLook
import app.winters.octo.theme.MaterialColorChoice
import app.winters.octo.theme.ThemeChoice
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.experimental.LazyApplication
import kotlin.math.cbrt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LazyApplication(LazyApplication.LazyLoad.ON)
@Config(sdk = [35], qualifiers = LOOK_PHONE, shadows = [WallpaperColors::class, SongUnderWay::class], instrumentedPackages = ["androidx.compose.material3", "app.winters.octo.playback"])
class MaterialLookShotsTest {
    init {
        preparePhone()
    }

    @get:Rule
    val rule = createEmptyComposeRule()

    private val stage = LookStage(rule, softwareOverlays = true)

    @Before
    fun asked() = assumeTrue(shotsAsked())

    @After
    fun close() {
        RuntimeEnvironment.setFontScale(1.0f)
        stage.close()
    }

    @Test
    fun everyWallpaper() {
        stage.open { it.themes.pick(ThemeChoice.Octo) }
        stage.steadyHome(false)

        // Live wallpaper preview swatch on Appearance before Material You is picked.
        stage.turn(night = true) {
            Wallpaper.hue = COAST
            it.themes.pick(ThemeChoice.Octo)
        }
        stage.tab("Settings")
        stage.tab("Settings")
        stage.tap("Appearance")
        stage.shoot("look/material-swatch", "appearance-before-dark")

        stage.turn(night = false) {
            Wallpaper.hue = COAST
            it.themes.pick(ThemeChoice.Daylight)
        }
        stage.tab("Settings")
        stage.tab("Settings")
        stage.tap("Appearance")
        stage.shoot("look/material-swatch", "appearance-before-light")
        stage.back()

        // Switch into Material You (Wallpaper opt-in) and walk every screen in blue (coast) & red (rosewood), dark & light.
        for ((name, hue) in listOf("coast" to COAST, "rosewood" to ROSEWOOD)) {
            for (night in listOf(true, false)) {
                stage.turn(night) {
                    Wallpaper.hue = hue
                    it.themes.pickMaterialColor(MaterialColorChoice.Wallpaper)
                    it.themes.pickLook(AppLook.Material)
                }
                stage.setPlayingDefault()
                val folder = "look/material-$name-${if (night) "dark" else "light"}"
                stage.walk(folder)
                stage.shootExtras(folder)
                if (name == "coast") {
                    stage.tab("Home")
                    stage.setPlayingLiveRadio()
                    stage.shoot(folder, "bar-live-radio")
                    stage.setPlayingEmpty()
                    stage.shoot(folder, "bar-empty")
                    stage.setPlayingDefault()
                }
            }
        }

        // 200% font scale accessibility pass (dark & light).
        for (night in listOf(true, false)) {
            stage.turn(night) {
                Wallpaper.hue = COAST
                it.themes.pickMaterialColor(MaterialColorChoice.Wallpaper)
                it.themes.pickLook(AppLook.Material)
                RuntimeEnvironment.setFontScale(2.0f)
            }
            stage.setPlayingDefault()
            val folder = "look/material-200-${if (night) "dark" else "light"}"
            stage.tab("Home")
            stage.tab("Home")
            stage.shoot(folder, "home")
            stage.tap("Harbor Lights")
            stage.shoot(folder, "album")
            stage.tab("Settings")
            stage.tab("Settings")
            stage.shoot(folder, "settings")
            stage.scrollBy(500f)
            stage.tap("Appearance")
            stage.shoot(folder, "appearance")
        }
    }

    @Test
    fun materialColorPickerShots() {
        stage.open {
            it.themes.pickLook(AppLook.Material)
            it.themes.pickMaterialColor(MaterialColorChoice.Octo)
        }
        stage.steadyHome(false)

        // Default Octo Material You in dark mode: Appearance showing swatches + Custom color row.
        stage.turn(night = true) {
            Wallpaper.hue = ROSEWOOD
            it.themes.pickLook(AppLook.Material)
            it.themes.pickMaterialColor(MaterialColorChoice.Octo)
        }
        stage.tab("Settings")
        stage.tab("Settings")
        stage.tap("Appearance")
        stage.shoot("look/material-colors", "appearance-dark-octo")

        // Open Custom color sheet in dark mode.
        stage.tap("Custom color")
        stage.shoot("look/material-colors", "custom-sheet-dark")
        stage.tap("Cancel")

        // Coral preset in light mode + Home tinted in Coral.
        stage.turn(night = false) {
            Wallpaper.hue = COAST
            it.themes.pickLook(AppLook.Material)
            it.themes.pickMaterialColor(MaterialColorChoice.Coral)
        }
        stage.tab("Settings")
        stage.tab("Settings")
        stage.tap("Appearance")
        stage.shoot("look/material-colors", "appearance-light-coral")

        // Open Custom color sheet in light mode.
        stage.tap("Custom color")
        stage.shoot("look/material-colors", "custom-sheet-light")
        stage.tap("Use color")
        stage.shoot("look/material-colors", "appearance-light-custom-applied")

        // Monochrome preset in dark mode.
        stage.turn(night = true) {
            it.themes.pickLook(AppLook.Material)
            it.themes.pickMaterialColor(MaterialColorChoice.Slate)
        }
        stage.tab("Settings")
        stage.tab("Settings")
        stage.tap("Appearance")
        stage.shoot("look/material-colors", "appearance-dark-monochrome")

        // 200% font scale on Appearance scrolled to show Material color swatches + Custom color row + sheet.
        stage.turn(night = true) {
            it.themes.pickLook(AppLook.Material)
            it.themes.pickMaterialCustom(0xFF4E62D8.toInt())
            RuntimeEnvironment.setFontScale(2.0f)
        }
        stage.tab("Settings")
        stage.tab("Settings")
        stage.scrollBy(500f)
        stage.tap("Appearance")
        stage.scrollBy(700f)
        stage.shoot("look/material-colors", "appearance-200-dark")
        stage.tap("Custom color")
        stage.shoot("look/material-colors", "custom-sheet-200-dark")
        stage.tap("Cancel")
    }
}

private const val COAST = 235.0
private const val ROSEWOOD = 10.0

// Stand-ins for the colors Android makes from a wallpaper: each system role
// at Material's own tone (CIE lightness), in the wallpaper's hue.
object Wallpaper {
    var hue = COAST

    private val primary: (Int) -> Int = { tone(it, 0.095, hue) }
    private val secondary: (Int) -> Int = { tone(it, 0.035, hue) }
    private val tertiary: (Int) -> Int = { tone(it, 0.065, hue + 60) }
    private val neutral: (Int) -> Int = { tone(it, 0.008, hue) }
    private val variant: (Int) -> Int = { tone(it, 0.016, hue) }

    fun color(role: String): Int? {
        val night = role.endsWith("_dark")
        fun at(dark: Int, light: Int) = if (night) dark else light
        return when (role.removePrefix("system_").removeSuffix("_dark").removeSuffix("_light")) {
            "primary" -> primary(at(80, 40))
            "on_primary" -> primary(at(20, 100))
            "primary_container" -> primary(at(30, 90))
            "on_primary_container" -> primary(at(90, 10))
            "secondary" -> secondary(at(80, 40))
            "on_secondary" -> secondary(at(20, 100))
            "secondary_container" -> secondary(at(30, 90))
            "on_secondary_container" -> secondary(at(90, 10))
            "tertiary" -> tertiary(at(80, 40))
            "on_tertiary" -> tertiary(at(20, 100))
            "tertiary_container" -> tertiary(at(30, 90))
            "on_tertiary_container" -> tertiary(at(90, 10))
            "background", "surface" -> neutral(at(6, 98))
            "on_background", "on_surface" -> neutral(at(90, 10))
            "surface_variant" -> variant(at(30, 90))
            "on_surface_variant" -> variant(at(80, 30))
            "surface_dim" -> neutral(at(6, 87))
            "surface_bright" -> neutral(at(24, 98))
            "surface_container_lowest" -> neutral(at(4, 100))
            "surface_container_low" -> neutral(at(10, 96))
            "surface_container" -> neutral(at(12, 94))
            "surface_container_high" -> neutral(at(17, 92))
            "surface_container_highest" -> neutral(at(22, 90))
            "outline" -> variant(at(60, 50))
            "outline_variant" -> variant(at(30, 80))
            else -> null
        }
    }

    private fun tone(target: Int, chroma: Double, hue: Double): Int {
        if (target >= 100) return android.graphics.Color.WHITE
        var low = 0.0
        var high = 1.0
        val h = toLch(android.graphics.Color.HSVToColor(floatArrayOf(((hue + 360) % 360).toFloat(), 0.6f, 0.8f))).h
        repeat(24) {
            val middle = (low + high) / 2
            if (lightness(lchToArgb(middle, chroma, h)) < target) low = middle else high = middle
        }
        return lchToArgb(high, chroma, h)
    }

    private fun lightness(argb: Int): Double {
        val y = relativeLuminance(argb)
        return if (y > 216.0 / 24389.0) 116.0 * cbrt(y) - 16.0 else y * 24389.0 / 27.0
    }
}

@Implements(className = "androidx.compose.material3.ColorResourceHelper", isInAndroidSdk = false)
class WallpaperColors {
    @Implementation
    fun `getColor-WaAFU9c`(context: Context, id: Int): Long {
        val argb = Wallpaper.color(context.resources.getResourceEntryName(id)) ?: context.resources.getColor(id, context.theme)
        return androidx.compose.ui.graphics.Color(argb).value.toLong()
    }
}
