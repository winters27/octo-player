package app.winters.octo.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.design.FrameSize
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.desktop.NoticeAction
import app.winters.octo.health.UNSURE_AFTER
import app.winters.octo.health.afterLine
import app.winters.octo.health.countText
import app.winters.octo.subsonic.MergeReason
import dev.chrisbanes.haze.HazeState
import org.jetbrains.skia.Typeface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

// The notice at its widest (`CardMax`, 640 dp) and at its narrowest (504 dp:
// the page at `PageMin`, 560 dp, as a side panel can leave it, less
// `PageSide` on each side), with an Undo beside its words. Two things: the
// 1.13.0 apps' own composition of a run that ends with the server's old-app
// line "Join it on Octo's dashboard." still shows whole in the two lines
// their notice had after a usual title, in every face, and what that notice
// shows of each shape is pinned at both widths for each system face measured
// (Segoe UI on Windows; DejaVu Sans and Noto Sans on Linux, each measured
// with only that face installed), with only the first line checked in any
// other; and a run's words and details now show whole instead of cut.
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class NoticeFitTest {
    private val oldLine = "Join it on Octo's dashboard."

    private val fortyCharacters = "A Song Title Of Forty Characters Long!!!"

    // FixTally.summary() as 1.13.0 composed it (android-v1.13.0,
    // shared/core health/HealthFixes.kt), for a run of joins: `joined` moved,
    // `failed` refused with the old line, the first of them `title`, and
    // " Stopped before the end." after the head when the run `stopped`.
    private fun summary1130(joined: Int, failed: Int, title: String, stopped: Boolean = false): String {
        val parts = ArrayList<String>()
        if (joined > 0) parts += "moved ${countText(joined, "song", "songs")} onto their album"
        val head = if (parts.isEmpty()) "Nothing was done." else parts.joinToString(", ").replaceFirstChar { it.titlecase(Locale.ROOT) } + "."
        val stop = if (stopped) " Stopped before the end." else ""
        val miss = if (failed == 1) " $title: $oldLine" else " ${countText(failed, "song", "songs")} could not be done, like $title: $oldLine"
        return "$head$stop$miss"
    }

    // The face the notice's words are drawn in, as the scene's own font
    // resolver resolved the family and weight the words ask for. The
    // resolver's answer carries the system typeface it found; its class is
    // not public, so the typeface is read by its getter's name.
    private fun face(laid: TextLayoutResult): String? {
        val style = laid.layoutInput.style
        val loaded = laid.layoutInput.fontFamilyResolver.resolve(style.fontFamily ?: FontFamily.Default, style.fontWeight ?: FontWeight.Normal).value
        val getter = loaded.javaClass.methods.firstOrNull { it.name == "getTypeface" || it.name == "getNativeTypeface" }
        assertTrue("the resolver answered ${loaded.javaClass.name}", getter != null)
        return (getter!!.invoke(loaded) as Typeface?)?.familyName
    }

    // What the 1.13.0 notice showed of the text laid out in `laid`: the same
    // words, style and width in at most two lines, cut with an ellipsis (its
    // words had `maxLines = 2`), up to the last shown character, with the
    // ellipsis when the words run past the two lines (the desktop's layout
    // does not mark the cut line itself).
    private fun shownInOldNotice(laid: TextLayoutResult): String {
        val input = laid.layoutInput
        val plain = input.text.text.replace(' ', ' ')
        val old = TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection).measure(
            AnnotatedString(plain), input.style, TextOverflow.Ellipsis, softWrap = true, maxLines = 2, constraints = input.constraints,
        )
        val last = old.lineCount - 1
        val shown = plain.substring(0, old.getLineEnd(last, visibleEnd = true))
        return if (old.hasVisualOverflow) "$shown…" else shown
    }

    // Each shape's shown words in the faces this test knows; in any other,
    // only that the first line is shown whole.
    private fun assertShown(laid: TextLayoutResult, pinned: Map<String, String>) {
        val shown = shownInOldNotice(laid)
        val face = face(laid)
        val expected = pinned[face]
        if (expected != null) {
            assertEquals("in $face", expected, shown)
        } else {
            val first = laid.layoutInput.text.text.substring(0, laid.getLineEnd(0))
            assertTrue("in $face the first line \"$first\" is cut: $shown", shown.startsWith(first))
        }
    }

    private fun find(node: SemanticsNode, text: String): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.replace(' ', ' ') == text } == true) return node
        return node.children.firstNotNullOfOrNull { find(it, text) }
    }

    // How the notice lays out `text` (with an Undo beside it when `undo`):
    // over a wide page, where it takes `CardMax`, or over a page `page` wide,
    // in from its sides by `PageSide` as the frame places it.
    private fun laidOut(text: String, undo: Boolean, page: Dp? = null): TextLayoutResult {
        val scene = ImageComposeScene(900, 300, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                val box = if (page == null) Modifier.fillMaxSize().padding(20.dp) else Modifier.width(page).padding(horizontal = PageSide)
                Box(box) {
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

    // The usual shape: a run that only met the old line, a title of ordinary
    // length. Shown whole at both widths in every face, the old line complete.
    @Test
    fun theOldLineAfterARunThatChangedNothingFitsTwoLines() {
        val text = summary1130(joined = 0, failed = 1, title = "The Less I Know the Better")
        for (page in listOf(null, FrameSize.PageMin)) {
            val laid = laidOut(text, undo = false, page = page)
            assertEquals("at ${page ?: FrameSize.CardMax} in ${face(laid)}", text, shownInOldNotice(laid))
        }
    }

    // The longest the 1.13.0 composition makes: songs moved and others
    // refused, a 40-character title, and an Undo beside the text.
    @Test
    fun theLongestOldComposedSummaryWithAnUndoShowsWhatItCanInTwoLines() {
        assertEquals(40, fortyCharacters.length)
        val text = summary1130(joined = 12, failed = 12, title = fortyCharacters)
        val dejaVu = "Moved 12 songs onto their album. 12 songs could not be done, like $fortyCharacters: Join it on Octo's das…"
        assertShown(laidOut(text, undo = true), mapOf(SEGOE_UI to text, DEJAVU_SANS to dejaVu, NOTO_SANS to text))
        val narrow = "Moved 12 songs onto their album. 12 songs could not be done, like "
        val atNarrowest = mapOf(
            SEGOE_UI to "$narrow$fortyCharacters: J…",
            DEJAVU_SANS to "${narrow}A Song Title Of Forty C…",
            NOTO_SANS to "$narrow$fortyCharacters…",
        )
        assertShown(laidOut(text, undo = true, page = FrameSize.PageMin), atNarrowest)
    }

    // A run that stopped before the end, as 1.13.0 says it: the stop comes
    // before the failures, so the two lines hold less of them.
    @Test
    fun aStoppedRunsOldSummaryShowsWhatItCanInTwoLines() {
        val text = summary1130(joined = 12, failed = 12, title = fortyCharacters, stopped = true)
        assertTrue(text, " Stopped before the end. " in text)
        val segoe = "Moved 12 songs onto their album. Stopped before the end. 12 songs could not be done, like $fortyCharacters: Join it on Octo's d…"
        val dejaVu = "Moved 12 songs onto their album. Stopped before the end. 12 songs could not be done, like A Song Title Of Forty Characters Lo…"
        val noto = "Moved 12 songs onto their album. Stopped before the end. 12 songs could not be done, like $fortyCharacters: Join it o…"
        assertShown(laidOut(text, undo = true), mapOf(SEGOE_UI to segoe, DEJAVU_SANS to dejaVu, NOTO_SANS to noto))
        val narrow = "Moved 12 songs onto their album. Stopped before the end. 12 songs could not be done, "
        val atNarrowest = mapOf(
            SEGOE_UI to "${narrow}like A Song Title Of F…",
            DEJAVU_SANS to "${narrow}li…",
            NOTO_SANS to "${narrow}like A Song Title O…",
        )
        assertShown(laidOut(text, undo = true, page = FrameSize.PageMin), atNarrowest)
    }

    // Counts of a thousand and more take their comma, and the longer numbers
    // push the failures further along.
    @Test
    fun aRunOfAThousandSongsShowsWhatItCanInTwoLines() {
        val text = summary1130(joined = 1_234, failed = 1_000, title = fortyCharacters)
        assertTrue(text, text.startsWith("Moved 1,234 songs onto their album. 1,000 songs could not be done"))
        val dejaVu = "Moved 1,234 songs onto their album. 1,000 songs could not be done, like $fortyCharacters: Join it on Oct…"
        assertShown(laidOut(text, undo = true), mapOf(SEGOE_UI to text, DEJAVU_SANS to dejaVu, NOTO_SANS to text))
        val narrow = "Moved 1,234 songs onto their album. 1,000 songs could not be done, like "
        val atNarrowest = mapOf(
            SEGOE_UI to "${narrow}A Song Title Of Forty Characters Long…",
            DEJAVU_SANS to "${narrow}A Song Title Of F…",
            NOTO_SANS to "${narrow}A Song Title Of Forty Charact…",
        )
        assertShown(laidOut(text, undo = true, page = FrameSize.PageMin), atNarrowest)
    }

    // Red when the notice is cut at two lines again.
    @Test
    fun aRunsWordsShowWholeInTheNotice() {
        val text = "Gave 4 songs their album's tags and 3 others could not be done, like A Song Title Of Forty Characters Long!!: " + oldLine + " " +
            afterLine(MergeReason.Folder, 1) + " " + UNSURE_AFTER
        val laid = laidOut(text, undo = true)
        assertTrue("${laid.lineCount} lines", laid.lineCount > 2)
        assertFalse(laid.hasVisualOverflow)
        assertEquals(text, laid.layoutInput.text.text.replace(' ', ' '))
    }

    // Red when Undo, Details and the cross are centered on the whole block of words again: over
    // words that wrap to several lines they sit beside the first line, not lines below it.
    @Test
    fun theControlsSitBesideTheFirstLineOfWordsThatWrap() {
        val text = "Gave 4 songs their album's tags and 3 others could not be done, like A Song Title Of Forty Characters Long!!: " + oldLine +
            " Put each album's songs in one folder, then let the server rescan."
        val scene = ImageComposeScene(900, 300, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                Box(Modifier.width(FrameSize.PageMin).padding(horizontal = PageSide)) {
                    Notice(text, "More about it.", NoticeAction(text, "Undo") {}, remember { HazeState() }, onHover = {}, onClose = {})
                }
            }
        }
        try {
            scene.render(0L).close()
            scene.render(16_000_000L).close()
            val words = scene.semanticsOwners.firstNotNullOf { find(it.unmergedRootSemanticsNode, text) }
            val laid = mutableListOf<TextLayoutResult>()
            words.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid)
            assertTrue("${laid.single().lineCount} lines", laid.single().lineCount >= 3)
            val firstLineBottom = words.boundsInRoot.top + words.boundsInRoot.height / laid.single().lineCount
            for (control in listOf("Undo", "Details")) {
                val node = scene.semanticsOwners.firstNotNullOf { find(it.unmergedRootSemanticsNode, control) }
                assertTrue("$control is centered at ${node.boundsInRoot.center.y}, the first line ends at $firstLineBottom", node.boundsInRoot.center.y <= firstLineBottom)
            }
        } finally {
            scene.close()
        }
    }
    // Red when a notice with details grows as they open: the cross, the Details button's right edge
    // and the notice itself stay where they were, and nothing but the button that now says "Hide
    // details" sits where "Details" was (Undo moves left, never onto it).
    @Test
    fun theControlsStayWhereTheyWereWhenDetailsOpen() {
        val text = "Gave 4 songs their album's tags."
        val detail = "These songs could not be done, so they are left as they were. " + oldLine
        val scene = ImageComposeScene(900, 300, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                Box(Modifier.width(FrameSize.PageMin).padding(horizontal = PageSide)) {
                    Notice(text, detail, NoticeAction(text, "Undo") {}, remember { HazeState() }, onHover = {}, onClose = {})
                }
            }
        }
        fun all(match: (SemanticsNode) -> Boolean): List<SemanticsNode> {
            val found = mutableListOf<SemanticsNode>()
            fun walk(n: SemanticsNode) { if (match(n)) found += n; n.children.forEach(::walk) }
            scene.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) }
            return found
        }
        fun settle() { scene.render(0L).close(); scene.render(16_000_000L).close(); scene.render(400_000_000L).close() }
        fun byText(label: String) = all { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }.first()
        try {
            settle()
            fun dismiss() = all { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Dismiss this notice") == true }.first().boundsInRoot
            fun notice() = all { it.config.getOrNull(SemanticsProperties.LiveRegion) != null }.first().boundsInRoot
            val noticeClosed = notice()
            val crossClosed = dismiss()
            val detailsClosed = byText("Details").parent!!.boundsInRoot
            val undoClosed = byText("Undo").parent!!.boundsInRoot
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Press, detailsClosed.center)
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Release, detailsClosed.center)
            settle()
            assertEquals("the details open", 1, all { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == detail } == true }.size)
            val noticeOpen = notice()
            val crossOpen = dismiss()
            val detailsOpen = byText("Hide details").parent!!.boundsInRoot
            val undoOpen = byText("Undo").parent!!.boundsInRoot
            assertEquals("the notice's right edge", noticeClosed.right, noticeOpen.right, 1f)
            assertEquals("the notice's left edge", noticeClosed.left, noticeOpen.left, 1f)
            assertEquals("the cross's x", crossClosed.left, crossOpen.left, 1f)
            assertEquals("the Details button's right edge", detailsClosed.right, detailsOpen.right, 1f)
            assertTrue("Undo at ${undoOpen.left}..${undoOpen.right} sits where Details was, ${detailsClosed.left}..${detailsClosed.right}", undoOpen.right <= detailsClosed.left + 1f)
            assertTrue("no hole before the cross: Details ends at ${detailsClosed.right}, the cross starts at ${crossClosed.left}", crossClosed.left - detailsClosed.right < 16f)
        } finally {
            scene.close()
        }
    }

    private companion object {
        const val SEGOE_UI = "Segoe UI"
        const val DEJAVU_SANS = "DejaVu Sans"
        const val NOTO_SANS = "Noto Sans"
    }
}
