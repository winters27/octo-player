package app.winters.octo.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.desktop.NoticeAction
import app.winters.octo.health.UNSURE_AFTER
import app.winters.octo.health.afterLine
import app.winters.octo.health.countText
import app.winters.octo.subsonic.MergeReason
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

// The notice at its widest (`CardMax`, 640 dp) with an Undo beside its words.
// Two things: the 1.13.0 apps' own composition of a run that ends with the
// older server's line "Not joined; join it on Octo's dashboard." still fits
// the two lines their notice had (T61), and a run's words and details now
// show whole instead of cut.
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class NoticeFitTest {
    private val oldLine = "Not joined; join it on Octo's dashboard."

    // FixTally.summary() as 1.13.0 composed it (android-v1.13.0,
    // shared/core health/HealthFixes.kt), for a run of joins: `joined` moved,
    // `failed` refused with the old line, the first of them `title`.
    private fun summary1130(joined: Int, failed: Int, title: String): String {
        val parts = ArrayList<String>()
        if (joined > 0) parts += "moved ${countText(joined, "song", "songs")} onto their album"
        val head = if (parts.isEmpty()) "Nothing was done." else parts.joinToString(", ").replaceFirstChar { it.titlecase(Locale.ROOT) } + "."
        val miss = if (failed == 1) " $title: $oldLine" else " ${countText(failed, "song", "songs")} could not be done, like $title: $oldLine"
        return "$head$miss"
    }

    private fun find(node: SemanticsNode, text: String): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true) return node
        return node.children.firstNotNullOfOrNull { find(it, text) }
    }

    // How the notice lays out `text` (with an Undo beside it when `undo`).
    private fun laidOut(text: String, undo: Boolean): TextLayoutResult {
        val scene = ImageComposeScene(900, 300, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                Box(Modifier.fillMaxSize().padding(20.dp)) {
                    Notice(text, null, if (undo) NoticeAction(text, "Undo") {} else null, remember { HazeState() }, onHover = {}, onClose = {})
                }
            }
        }
        try {
            scene.render(0L).close()
            scene.render(16_000_000L).close()
            val node = scene.semanticsOwners.firstNotNullOf { find(it.unmergedRootSemanticsNode, text) }
            val laid = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid)
            return laid.single()
        } finally {
            scene.close()
        }
    }

    // T61, the usual shape: a run that only met the old line, a title of ordinary length.
    @Test
    fun theOldLineAfterARunThatChangedNothingFitsTwoLines() {
        val text = summary1130(joined = 0, failed = 1, title = "The Less I Know the Better")
        val laid = laidOut(text, undo = false)
        assertTrue("${laid.lineCount} lines: $text", laid.lineCount <= 2)
    }

    // T61, the longest the 1.13.0 composition makes: songs moved and others
    // refused, a 40-character title, and an Undo beside the text.
    @Test
    fun theLongestOldComposedSummaryWithAnUndoFitsTwoLines() {
        val title = "A Song Title Of Forty Characters Long!!"
        assertEquals(40, title.length)
        val text = summary1130(joined = 12, failed = 12, title = title)
        val laid = laidOut(text, undo = true)
        assertTrue("${laid.lineCount} lines: $text", laid.lineCount <= 2)
    }

    // Red when the notice is cut at two lines again.
    @Test
    fun aRunsWordsShowWholeInTheNotice() {
        val text = "Gave 4 songs their album's tags and 3 others could not be done, like A Song Title Of Forty Characters Long!!: " + oldLine + " " +
            afterLine(MergeReason.Folder, 1) + " " + UNSURE_AFTER
        val laid = laidOut(text, undo = true)
        assertTrue("${laid.lineCount} lines", laid.lineCount > 2)
        assertFalse(laid.hasVisualOverflow)
        assertEquals(text, laid.layoutInput.text.text)
    }
}
