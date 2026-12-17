package app.winters.octo.design

import androidx.compose.foundation.layout.width
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

class CapsuleLabelTest {
    private fun heightOf(label: String, width: Dp, quiet: Boolean = false): Int {
        var height = 0
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(480, 240, Density(1f)) {
                ProvideOctoTheme(resolvePalette(ThemeChoice.Daylight, AccentChoice.Coral, null, false)) {
                    GlazeCapsule(null, label, {}, Modifier.width(width).onSizeChanged { height = it.height }, quiet = quiet)
                }
            }
            try {
                scene.render(0)
                scene.render(16_000_000)
            } finally {
                scene.close()
            }
        }
        return height
    }

    @Test
    fun aShortLabelKeepsTheCapsuleAtItsHeight() {
        assertEquals(40, heightOf("Done", 200.dp))
        assertEquals(40, heightOf("Done", 200.dp, quiet = true))
    }

    @Test
    fun aLabelTooLongForOneLineWrapsAndTheCapsuleGrowsToHoldIt() {
        val long = "Use the file I just downloaded from TuneMyMusic"
        val tall = heightOf(long, 180.dp)
        assertTrue("a two-line label makes the capsule taller than 40, got $tall", tall > 40)
        val quietTall = heightOf(long, 180.dp, quiet = true)
        assertTrue("a quiet capsule grows too, got $quietTall", quietTall > 40)
    }
}
