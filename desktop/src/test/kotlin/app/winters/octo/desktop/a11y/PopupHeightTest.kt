package app.winters.octo.desktop.a11y

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.winters.octo.design.POPUP_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// How tall a floating menu may grow before it scrolls.
class PopupHeightTest {
    @get:Rule val folder = TemporaryFolder()

    private fun SemanticsNode.inPopup(): Boolean =
        generateSequence(this) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == POPUP_TAG }

    // Red when a menu about 600 dp tall (the right-click menu of a song on the
    // desktop is about 595) scrolls again, which cut its last row in half.
    @Test
    fun aMenuOfSixHundredDpShowsAllOfItWithoutScrolling() {
        A11yScene(folder.root).use { s ->
            s.onUi { s.app.popups.showAt(IntOffset(400, 30)) { _ -> Box(Modifier.fillMaxWidth().height(590.dp)) } }
            s.render(8)
            val scrolling = s.nodes().firstOrNull { it.inPopup() && it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
            assertNotNull("the menu holds a scroll", scrolling)
            val range = scrolling!!.config[SemanticsProperties.VerticalScrollAxisRange]
            assertEquals("the menu scrolls by ${range.maxValue()}", 0f, range.maxValue(), 0.5f)
        }
    }
}
