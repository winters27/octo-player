package app.winters.octo.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// A page title at the largest text size on a 360 dp phone. Since Android 14 a large font scale
// turns sp into pixels unevenly: the bigger the size, the less it grows. This density does the
// same at 200%, so a title shrunk by a share of its sp size would shrink by less than that
// share when drawn.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class HeaderLargeTextTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private object Uneven : Density {
        override val density = 1f
        override val fontScale = 2f

        override fun TextUnit.toDp(): Dp = (if (value <= 20f) value * 2f else value + 20f).dp

        override fun Dp.toSp(): TextUnit = (if (value <= 40f) value / 2f else value - 20f).sp
    }

    private fun rightEdgeOf(title: String): Float {
        ui.compose.setContent {
            CompositionLocalProvider(LocalDensity provides Uneven) {
                PageLocals { Box(Modifier.width(360.dp)) { PageHeader(title, onBack = {}) } }
            }
        }
        return ui.compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.right
    }

    // Red when a long title is again scaled in sp: its right edge then runs past the 16 dp margin.
    @Test
    fun aLongTitleAtTwiceTheTextSizeStaysInsideTheMargin() {
        val right = rightEdgeOf("Songs you have twice")
        assertTrue("the title ends at $right, the margin is at 344", right <= 344f)
    }

    @Test
    fun aGermanLengthTitleAtTwiceTheTextSizeStaysInsideTheMargin() {
        val right = rightEdgeOf("Zuletzt entfernte Titel")
        assertTrue("the title ends at $right, the margin is at 344", right <= 344f)
    }

    // Red when the fit scales the size in sp again: through this density a smaller sp draws
    // less than proportionally smaller, so the drawn width is what must fit, not the sp ratio.
    // The width here is 10 px for each dp of the font size, a title 30 characters long.
    @Test
    fun theFittedTitleIsNarrowEnoughAsDrawnNotAsScaledInSp() {
        val drawn = { style: androidx.compose.ui.text.TextStyle -> with(Uneven) { (style.fontSize.toDp().value * 10f).toInt() } }
        val base = HeaderTitle
        val room = drawn(base) * 6 / 10
        val style = fittedTitle(base, room, Uneven, drawn)
        assertTrue("drawn ${drawn(style)} in a room of $room", drawn(style) <= room)
        assertTrue("the title was not set smaller than it needs: ${drawn(style)} of $room", drawn(style) > room * 8 / 10)
    }

    // Positive twin: a short title keeps its full size, not set smaller than it needs.
    @Test
    fun aShortTitleKeepsItsSize() {
        val base = HeaderTitle
        val style = fittedTitle(base, room = 1000, density = Uneven) { 100 }
        assertTrue(style === base)
    }
}
