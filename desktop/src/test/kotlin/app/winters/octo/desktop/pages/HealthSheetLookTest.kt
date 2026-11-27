package app.winters.octo.desktop.pages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.design.DesktopType
import app.winters.octo.design.ProvideWindowLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// How the Library health questions set their words: whole at any length,
// a title a step louder than the headings under it, and the note about how the
// server groups albums on the pop-up's own edge.
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class HealthSheetLookTest {
    private class Drawn(val laid: TextLayoutResult, val bounds: Rect)

    private fun find(node: SemanticsNode, text: String): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true) return node
        return node.children.firstNotNullOfOrNull { find(it, text) }
    }

    // The words `text` as drawn by `content`, in a box `width` wide.
    private fun drawn(width: Dp, text: String, content: @Composable () -> Unit): Drawn {
        val scene = ImageComposeScene(900, 900, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) { Box(Modifier.width(width).padding(16.dp)) { content() } }
        }
        try {
            scene.render(0L).close()
            scene.render(16_000_000L).close()
            val node = scene.semanticsOwners.firstNotNullOf { find(it.unmergedRootSemanticsNode, text) }
            val laid = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid)
            return Drawn(laid.single(), node.boundsInRoot)
        } finally {
            scene.close()
        }
    }

    private val rule = "Your library server groups albums by folder. Songs in other folders keep showing apart after this join; " +
        "to join them, put the album's songs in one folder or give them one MusicBrainz release id with a tag editor."

    // Red when a line is cut at a fixed number of lines again: the words
    // are the same whatever their length.
    @Test
    fun aLineOfAQuestionShowsWholeHoweverLongItRuns() {
        val text = (rule + " ").repeat(3).trim()
        for (muted in listOf(false, true)) {
            val shown = drawn(300.dp, text) { Line(text, muted = muted) }
            assertTrue("${shown.laid.lineCount} lines", shown.laid.lineCount > 4)
            assertFalse(shown.laid.hasVisualOverflow)
        }
    }

    // Red when the title is cut, or is no louder than an album's heading.
    @Test
    fun aQuestionsTitleWrapsWholeAndIsLouderThanTheHeadingsUnderIt() {
        val title = "Join 12 albums that were all filed apart in different folders"
        val shown = drawn(220.dp, title) { SheetTitle(title) }
        assertTrue("${shown.laid.lineCount} lines", shown.laid.lineCount > 1)
        assertFalse(shown.laid.hasVisualOverflow)
        assertTrue(DesktopType.section.fontSize.value > DesktopType.emphasis.fontSize.value)
        assertEquals(DesktopType.section.fontSize, shown.laid.layoutInput.style.fontSize)
    }

    // Red when the note takes the rows' inset inside a pop-up that has its own
    // edge, so it sits in from the words above it.
    @Test
    fun theRuleNoteSitsOnThePopupsEdgeNotInFromIt() {
        val flush = drawn(400.dp, rule) { FormNote(rule, NoteKind.Info, inset = 0.dp) }
        val inset = drawn(400.dp, rule) { FormNote(rule, NoteKind.Info) }
        assertEquals(RowInset.value, inset.bounds.left - flush.bounds.left, 0.5f)
    }
}
