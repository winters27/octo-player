package app.winters.octo.desktop.pages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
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
import app.winters.octo.design.DesktopType
import app.winters.octo.design.OctoColors
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.design.Txt
import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.health.HealthCheck
import app.winters.octo.health.fixMeaning
import app.winters.octo.health.handLine
import app.winters.octo.health.meaning
import app.winters.octo.health.noLoneWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// A health page's paragraphs at the page's width (504 dp) in whichever face the machine has
// (Segoe UI on Windows, the system sans on Linux): none ends its last line on one word.
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class HealthParagraphTest {
    private fun find(node: SemanticsNode, text: String): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true) return node
        return node.children.firstNotNullOfOrNull { find(it, text) }
    }

    private fun laidOut(text: String): TextLayoutResult {
        val scene = ImageComposeScene(900, 400, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                Box(Modifier.width(504.dp)) { Txt(text, DesktopType.body, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE) }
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

    private fun lastLine(laid: TextLayoutResult): String {
        val last = laid.lineCount - 1
        return laid.layoutInput.text.text.substring(laid.getLineStart(last), laid.getLineEnd(last)).trim()
    }

    private fun assertNoLoneWord(shown: String) {
        val laid = laidOut(shown)
        val line = lastLine(laid)
        assertTrue("\"$line\" ends the paragraph on one word: $shown", laid.lineCount == 1 || line.split(' ', ' ').size > 1)
    }

    // Red when the display helper goes: "takes up / space." and "then let the server / rescan." come back.
    @Test
    fun noParagraphOfAPageEndsOnOneWord() {
        val words = HealthCheck.entries.flatMap { check ->
            listOf(
                "${check.meaning()} ${check.fixMeaning()}",
                "${check.meaning()} ${check.fixMeaning()} Right-click a song for the fixes for that song alone.",
                check.handLine(null),
            )
        } + listOf(AlbumRule.Folder, AlbumRule.FolderOnly, AlbumRule.Tags).map { HealthCheck.SplitAlbums.handLine(it) }
        for (text in words) assertNoLoneWord(text.noLoneWord())
    }

    @Test
    fun theHelperJoinsOnlyTheLastTwoWordsForDisplay() {
        assertEquals("takes up space.", "takes up space.".noLoneWord())
        assertEquals("one", "one".noLoneWord())
        assertEquals("a b", "a b".noLoneWord())
        assertEquals("then let the server rescan.".replace("server rescan", "server rescan"), "then let the server rescan.".noLoneWord())
    }
}
