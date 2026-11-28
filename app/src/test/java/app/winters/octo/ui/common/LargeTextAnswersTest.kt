package app.winters.octo.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlazeButton
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.ui.family.Header
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Two answers and a sheet's header at the largest text on a 360 dp phone.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class LargeTextAnswersTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private fun answers(fontScale: Float) {
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale)) {
                    Box(Modifier.width(320.dp)) {
                        AnswerButtons(
                            first = { GlazeButton("Keep mine", {}, size = ButtonSize.Medium, modifier = it) },
                            second = { AccentButton("Replace anyway", onClick = {}, size = ButtonSize.Medium, modifier = it) },
                        )
                    }
                }
            }
        }
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val laid = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(laid)
        return laid.single()
    }

    // Red when the two answers share a row at twice the text size: "Replace anyway" then shows "Replace a…".
    @Test
    fun twoAnswersAtTwiceTheTextSizeAreStackedInOrderAndWhole() {
        answers(2f)
        val keep = ui.compose.onNodeWithText("Keep mine").fetchSemanticsNode()
        val replace = ui.compose.onNodeWithText("Replace anyway").fetchSemanticsNode()
        assertTrue("Replace anyway is at ${replace.boundsInRoot}, below Keep mine at ${keep.boundsInRoot}", replace.boundsInRoot.top >= keep.boundsInRoot.bottom)
        assertFalse("the label is cut: ${layoutOf(replace).size} in ${replace.boundsInRoot}, ${layoutOf(replace).layoutInput.constraints}", layoutOf(replace).hasVisualOverflow)
        assertEquals("the label shows whole", "Replace anyway", layoutOf(replace).layoutInput.text.text)
        assertFalse(layoutOf(keep).hasVisualOverflow)
    }

    // Positive twin: at the usual size they share the row, the first on the left.
    @Test
    fun twoAnswersAtTheUsualSizeShareARow() {
        answers(1f)
        val keep = ui.compose.onNodeWithText("Keep mine").fetchSemanticsNode().boundsInRoot
        val replace = ui.compose.onNodeWithText("Replace anyway").fetchSemanticsNode().boundsInRoot
        assertTrue("$keep, $replace", replace.left >= keep.right && Math.abs(replace.top - keep.top) < 8f)
    }

    private fun header(fontScale: Float) {
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale)) {
                    Box(Modifier.width(360.dp)) {
                        Header("Alice", "Invite a family member", "Good for 6 days", Color.Gray, clock = true, close = {})
                    }
                }
            }
        }
    }

    // Red when the header keeps its avatar at twice the text size, which leaves the title a few letters a line.
    @Test
    fun theFamilyHeaderLosesItsAvatarAndKeepsCloseOnTheTitlesFirstLineAtTwiceTheTextSize() {
        header(2f)
        ui.compose.onNodeWithText("A").assertDoesNotExist()
        val title = ui.compose.onNodeWithText("Invite a family member").fetchSemanticsNode().boundsInRoot
        val close = ui.compose.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot
        assertTrue("Close at $close is not on the title's first line at $title", close.top <= title.top + title.height / 2f)
    }

    @Test
    fun theFamilyHeaderKeepsItsAvatarAtTheUsualSize() {
        header(1f)
        ui.compose.onNodeWithText("A").assertExists()
    }
}
