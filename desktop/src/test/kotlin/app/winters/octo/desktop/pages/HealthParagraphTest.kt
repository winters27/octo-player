package app.winters.octo.desktop.pages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.dp
import app.winters.octo.design.DesktopType
import app.winters.octo.design.OctoColors
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.health.CheckWords
import app.winters.octo.health.HealthCheck
import app.winters.octo.health.Refusal
import app.winters.octo.health.checkWords
import app.winters.octo.health.fixMeaning
import app.winters.octo.health.words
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
                "${check.meaning()} ${check.fixMeaning(2)}",
                "${check.meaning()} ${check.fixMeaning(2)} Right-click a song for the fixes for that song alone.",
                "${check.meaning(1)} ${check.fixMeaning(1)} Right-click a song for the fixes for that song alone.",
                check.handLine(null),
            )
        } + listOf(AlbumRule.Folder, AlbumRule.FolderOnly, AlbumRule.Tags).map { HealthCheck.SplitAlbums.handLine(it) }
        for (text in words) assertNoLoneWord(text.noLoneWord())
    }

    // Every text the page's words draw, top to bottom, with where each sits.
    private fun aboutTexts(about: CheckWords): List<Pair<String, Rect>> {
        val scene = ImageComposeScene(900, 600, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) { AboutText(about, null) }
        }
        try {
            scene.render(0L).close()
            scene.render(16_000_000L).close()
            val found = mutableListOf<Pair<String, Rect>>()
            fun walk(node: SemanticsNode) {
                node.config.getOrNull(SemanticsProperties.Text)?.let { texts -> found += texts.joinToString("") { it.text } to node.boundsInRoot }
                node.children.forEach(::walk)
            }
            scene.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) }
            return found.sortedBy { it.second.top }
        } finally {
            scene.close()
        }
    }

    // Red when a split albums page whose every album is kept apart by libraries says someone can
    // join it, under any refusal, or leaves an empty note where that line was: the meaning, then
    // the by-hand line right under it.
    @Test
    fun anAllCrossLibraryPageDrawsNoWhoLineAndNoGapWhereItWas() {
        val check = HealthCheck.SplitAlbums
        val meaning = check.meaning(1, crossLibrary = true).noLoneWord()
        val hand = "By hand: Move the album's songs into one library, then let the server rescan.".noLoneWord()
        val refusals = listOf(
            Refusal.OwnerOnly, Refusal.Unknown, Refusal.NoUsername, Refusal.OffListener, Refusal.CannotTags,
            Refusal.AdminBlockers(off = true, actionOff = false, notAllowed = true, rehearsal = true),
        )
        for (refusal in refusals) {
            val drawn = aboutTexts(checkWords(check, refusal, AlbumRule.Folder, fixable = false, count = 1, crossLibrary = true))
            assertEquals("$refusal", listOf(meaning, hand), drawn.map { it.first })
            val gap = drawn[1].second.top - drawn[0].second.bottom
            assertTrue("$refusal: the by-hand line starts $gap under the meaning", gap <= (Space.S + Space.Xs).value + 1f)
        }
        // Twin: a page with an album not kept apart by libraries keeps its who line between the two.
        val mixed = aboutTexts(checkWords(check, Refusal.OwnerOnly, AlbumRule.Folder, fixable = false, count = 1))
        assertEquals(Refusal.OwnerOnly.words(check, 1).noLoneWord(), mixed[1].first)
    }

    @Test
    fun theHelperJoinsOnlyTheLastTwoWordsForDisplay() {
        assertEquals("takes up space.", "takes up space.".noLoneWord())
        assertEquals("one", "one".noLoneWord())
        assertEquals("a b", "a b".noLoneWord())
        assertEquals("then let the server rescan.".replace("server rescan", "server rescan"), "then let the server rescan.".noLoneWord())
    }
}
