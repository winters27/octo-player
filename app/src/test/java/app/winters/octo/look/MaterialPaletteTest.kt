package app.winters.octo.look

import android.app.Application
import android.content.Context
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.design.material.materialPalette
import app.winters.octo.theme.contrastOn
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35], application = Application::class, shadows = [WallpaperColors::class], instrumentedPackages = ["androidx.compose.material3"])
class MaterialPaletteTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyWordReadsOnEverySurfaceWhateverTheWallpaper() {
        for (hue in 0 until 360 step 30) {
            Wallpaper.hue = hue.toDouble()
            for (light in listOf(true, false)) {
                val p = materialPalette(if (light) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context), light)
                val surfaces = mapOf("page" to p.page, "card" to p.card, "raised" to p.raised, "sheet" to p.sheet)
                val words = listOf(Triple("text", p.text, 7.0), Triple("secondary", p.secondary, 4.5), Triple("muted", p.muted, 4.5), Triple("accent", p.accents.accent, 4.5))
                for ((where, surface) in surfaces) for ((name, ink, least) in words) {
                    val contrast = contrastOn(ink, surface)
                    assertTrue("hue $hue ${if (light) "light" else "dark"}: $name on $where reads $contrast", contrast >= least)
                }
                assertTrue("hue $hue: words on a filled button", contrastOn(p.accents.onFill, p.accents.fill) >= 4.5)
                assertTrue("hue $hue: words on a chosen row", contrastOn(p.accents.selectedWords, p.accents.selected) >= 4.5)
            }
        }
    }
}
