package app.winters.octo.animated

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import app.winters.octo.testing.RobolectricComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// The tall loop's lower edge under the melt: a lavender box standing in for
// the loop down to its own bottom (fullScreenLoopBottom for a 3:4 loop on
// the screen the test draws), the melt holding a brown fill at half
// strength (the dimmed background) over the base. Just above and just below
// the loop's edge the screen must be the same color.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-mdpi")
class MeltMaskTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    // Red when the loop shows through the dimmed background: the row above
    // the loop's edge is then half lavender, the row below half base.
    @Test
    fun theLoopsBottomEdgeLeavesNoLine() {
        val base = Color(0xFF202030)
        var bottom = 0f
        ui.compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize().background(base)) {
                bottom = fullScreenLoopBottom(0.75f, maxWidth / maxHeight)
                Box(Modifier.fillMaxWidth().fillMaxHeight(bottom).background(Color(0xFFC8B4F0)))
                Box(Modifier.fillMaxSize().meltMask(0.75f, base) { 0f }) {
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = 0.5f }.background(Color(0xFF6B4226)))
                }
            }
        }
        val shot = ui.compose.onRoot().captureToImage().asAndroidBitmap()
        val x = shot.width / 2
        val above = shot.getPixel(x, (shot.height * (bottom - 0.005f)).toInt())
        val below = shot.getPixel(x, (shot.height * (bottom + 0.005f)).toInt())
        for ((name, shift) in listOf("red" to 16, "green" to 8, "blue" to 0)) {
            assertEquals(name, ((above shr shift) and 0xFF).toFloat(), ((below shr shift) and 0xFF).toFloat(), 2f)
        }
    }

    // The base inside the brightened melt comes out as the base.
    @Test
    fun theBaseIsDarkenedByTheGainItIsBrightenedBy() {
        val base = Color(0xFF406080)
        val dark = meltBase(base, brightened = true)
        assertEquals(base.red, dark.red * FULL_SCREEN_BACKGROUND_GAIN, 0.004f)
        assertEquals(base.blue, dark.blue * FULL_SCREEN_BACKGROUND_GAIN, 0.004f)
        assertEquals(base, meltBase(base, brightened = false))
    }
}
