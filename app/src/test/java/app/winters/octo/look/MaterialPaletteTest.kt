package app.winters.octo.look

import android.app.Application
import android.content.Context
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.covers.lchToArgb
import app.winters.octo.design.material.materialPalette
import app.winters.octo.design.material.materialSchemeForSeed
import app.winters.octo.design.material.materialSurfaceArgb
import app.winters.octo.design.material.materialSwatchPrimary
import app.winters.octo.theme.MaterialColorChoice
import app.winters.octo.theme.contrastOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35], application = Application::class, shadows = [WallpaperColors::class], instrumentedPackages = ["androidx.compose.material3"])
class MaterialPaletteTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun assertReadable(label: String, p: app.winters.octo.theme.ResolvedPalette) {
        val surfaces = mapOf("page" to p.page, "card" to p.card, "raised" to p.raised, "sheet" to p.sheet)
        val words = listOf(
            Triple("text", p.text, 7.0),
            Triple("secondary", p.secondary, 4.5),
            Triple("muted", p.muted, 4.5),
            Triple("accent", p.accents.accent, 4.5),
        )
        for ((where, surface) in surfaces) for ((name, ink, least) in words) {
            val contrast = contrastOn(ink, surface)
            assertTrue("$label: $name on $where reads $contrast", contrast >= least)
        }
        assertTrue("$label: words on a filled button", contrastOn(p.accents.onFill, p.accents.fill) >= 4.5)
        assertTrue("$label: words on a chosen row", contrastOn(p.accents.selectedWords, p.accents.selected) >= 4.5)
    }

    @Test
    fun everyWordReadsOnEverySurfaceWhateverTheWallpaper() {
        for (hue in 0 until 360 step 30) {
            Wallpaper.hue = hue.toDouble()
            for (light in listOf(true, false)) {
                val p = materialPalette(if (light) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context), light)
                assertReadable("wallpaper hue $hue ${if (light) "light" else "dark"}", p)
            }
        }
    }

    @Test
    fun everySeedHueChromaPresetAndExtremeReadsOnEverySurface() {
        val seeds = buildList {
            for (hue in 0 until 360 step 10) {
                for (chroma in listOf(0.03, 0.09, 0.22)) {
                    add("h=$hue c=$chroma" to lchToArgb(0.62, chroma, hue.toDouble()))
                }
            }
            MaterialColorChoice.Fixed.forEach { preset ->
                add("preset=${preset.name}" to preset.seedArgb!!)
            }
            listOf(
                "black" to 0xFF000000.toInt(),
                "white" to 0xFFFFFFFF.toInt(),
                "gray" to 0xFF808080.toInt(),
                "red" to 0xFFFF0000.toInt(),
                "green" to 0xFF00FF00.toInt(),
                "blue" to 0xFF0000FF.toInt(),
                "yellow" to 0xFFFFFF00.toInt(),
                "magenta" to 0xFFFF00FF.toInt(),
                "cyan" to 0xFF00FFFF.toInt(),
            ).forEach(::add)
        }
        for ((name, seed) in seeds) {
            for (dark in listOf(true, false)) {
                val scheme = materialSchemeForSeed(seed, dark)
                assertEquals("$name surface fast-path", scheme.surface.toArgb(), materialSurfaceArgb(seed, dark))
                assertEquals("$name swatch primary", scheme.primary, materialSwatchPrimary(seed, dark))
                val p = materialPalette(scheme, light = !dark)
                assertReadable("seed $name ${if (dark) "dark" else "light"}", p)
            }
        }
    }

    @Test
    fun monochromeSeedProducesTrueNeutralPaletteInLightAndDark() {
        val monoSeeds = listOf(MaterialColorChoice.Slate.seedArgb!!, 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF808080.toInt())
        for (seed in monoSeeds) {
            for (dark in listOf(true, false)) {
                val scheme = materialSchemeForSeed(seed, dark)
                val p = materialPalette(scheme, light = !dark)
                for (argb in listOf(p.page, p.card, p.text, p.accents.accent, p.overArt.accent)) {
                    val r = (argb shr 16) and 0xFF
                    val g = (argb shr 8) and 0xFF
                    val b = argb and 0xFF
                    assertEquals("neutral r==g for ${Integer.toHexString(argb)}", r, g)
                    assertEquals("neutral g==b for ${Integer.toHexString(argb)}", g, b)
                }
            }
        }
    }
}
