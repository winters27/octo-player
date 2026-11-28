package app.winters.octo.ui.common

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import app.winters.octo.health.noLoneWord
import app.winters.octo.health.CROSS_LIBRARY_LINE
import app.winters.octo.health.UNSURE_AFTER
import app.winters.octo.health.afterLine
import app.winters.octo.health.countText
import app.winters.octo.subsonic.MergeReason
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

// The run notice on a 360 dp phone. Two things: the 1.13.0 apps' own
// composition of a run that ends with the server's old-app line "Join it on
// Octo's dashboard." fits the two lines their notice has after a usual title,
// and in its longer shapes those two lines still say that songs could not be
// done, each shape's shown words pinned as measured in Robolectric's bundled
// Roboto at the default text size; and this app's notice, for a run's
// outcome, shows its after-lines whole.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class RunNoticeFitTest {
    @get:Rule
    val ui = RobolectricComposeRule()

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

    // The words the 1.13.0 notice shows of `text`: this notice laid out as
    // that one was (two lines, cut with an ellipsis), up to the last shown
    // character, with the ellipsis when the second line is cut.
    private fun shownInOldNotice(text: String, undo: Boolean): String {
        val laid = laidOut(text, wraps = false, undo = undo)
        val last = laid.lineCount - 1
        val shown = text.substring(0, laid.getLineEnd(last, visibleEnd = true))
        return if (laid.isLineEllipsized(last)) "$shown…" else shown
    }

    // The notice's text as laid out, shown the way `wraps` says; with an Undo
    // beside it when `undo` (a run that changed something offers one).
    private fun laidOut(text: String, wraps: Boolean, undo: Boolean): TextLayoutResult {
        val feedback = Feedback()
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent { PageLocals(feedback) { FeedbackHost(feedback) } }
        if (undo) feedback.show(text, action = "Undo", onAction = {}, wraps = wraps) else feedback.show(text, wraps = wraps)
        ui.compose.mainClock.advanceTimeBy(500)
        val node = ui.compose.onNodeWithText(text.noLoneWord(), useUnmergedTree = true).fetchSemanticsNode()
        val laid = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid)
        return laid.single()
    }

    // The usual shape: a run that only met the old line, no Undo, a song
    // title of ordinary length.
    @Test
    fun theOldLineAfterARunThatChangedNothingFitsTwoLines() {
        val text = summary1130(joined = 0, failed = 1, title = "The Less I Know the Better")
        // Shown whole: in two lines, nothing cut.
        assertEquals(text, shownInOldNotice(text, undo = false))
    }

    // The longest the 1.13.0 composition makes: songs moved and others
    // refused, a 40-character title, and an Undo beside the text. No line
    // fits that in two lines on a phone; the two the old notice shows still
    // say what moved and that others could not be done.
    @Test
    fun theLongestOldComposedSummaryWithAnUndoSaysWhatFailedInTwoLines() {
        val text = summary1130(joined = 12, failed = 12, title = fortyCharacters)
        assertEquals(40, fortyCharacters.length)
        val shown = shownInOldNotice(text, undo = true)
        assertTrue("shown: $shown", "Moved 12 songs" in shown && "could not be done" in shown)
        assertEquals(SHOWN_LONGEST, shown)
    }

    // A run that stopped before the end, as 1.13.0 says it: the stop comes
    // before the failures, so the two lines hold less of them.
    @Test
    fun aStoppedRunsOldSummaryShowsWhatItCanInTwoLines() {
        val text = summary1130(joined = 12, failed = 12, title = fortyCharacters, stopped = true)
        assertTrue(text, " Stopped before the end. " in text)
        assertEquals(SHOWN_STOPPED, shownInOldNotice(text, undo = true))
    }

    // Counts of a thousand and more take their comma, and the longer numbers
    // push the failures further along.
    @Test
    fun aRunOfAThousandSongsShowsWhatItCanInTwoLines() {
        val text = summary1130(joined = 1_234, failed = 1_000, title = fortyCharacters)
        assertTrue(text, text.startsWith("Moved 1,234 songs onto their album. 1,000 songs could not be done"))
        assertEquals(SHOWN_THOUSANDS, shownInOldNotice(text, undo = true))
    }

    // Red when the run's outcome is cut at two lines again.
    @Test
    fun aRunsAfterLinesShowWholeInTheNewNotice() {
        val text = "Gave 4 songs their album's tags. " + afterLine(MergeReason.Folder, 1) + " " + afterLine(MergeReason.ReleaseIds, 1) + " " + UNSURE_AFTER
        val laid = laidOut(text, wraps = true, undo = true)
        assertTrue("${laid.lineCount} lines", laid.lineCount > 2)
        assertFalse(laid.hasVisualOverflow)
        assertEquals(text.noLoneWord(), laid.layoutInput.text.text)
    }

    // Positive twin: every other notice keeps its two lines and its ellipsis.
    @Test
    fun anotherNoticeStaysAtTwoLines() {
        val text = "Gave 4 songs their album's tags. " + afterLine(MergeReason.Folder, 1) + " " + CROSS_LIBRARY_LINE
        val laid = laidOut(text, wraps = false, undo = false)
        assertEquals(2, laid.lineCount)
        assertTrue(laid.hasVisualOverflow)
    }

    // Red when a wrapped notice goes back to a pill (an oval at that height), or a
    // one-line notice loses its pill.
    @Test
    fun aWrappedNoticeIsARoundedRectangleAndAnotherIsAPill() {
        assertEquals(RoundedCornerShape(24.dp), noticeShape(wraps = true))
        assertEquals(CircleShape, noticeShape(wraps = false))
    }

    // Red when the glass may grow past half of its host again, or a notice too long for it
    // stops scrolling: the words are the same either way, the glass keeps to half the screen.
    @Test
    fun aVeryLongOutcomeKeepsToHalfTheScreenAndScrolls() {
        assertEquals(320.dp, noticeMaxHeight(640.dp))
        val text = (1..60).joinToString(" ") { "Song $it could not be done, it already has another album's tags." }
        val feedback = Feedback()
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent { PageLocals(feedback) { FeedbackHost(feedback) } }
        feedback.show(text, action = "Undo", onAction = {}, wraps = true)
        ui.compose.mainClock.advanceTimeBy(500)
        val node = ui.compose.onNodeWithText(text.noLoneWord(), useUnmergedTree = true).fetchSemanticsNode()
        val density = ui.compose.density.density
        val height = node.boundsInRoot.height / density
        assertTrue("the words' box is $height dp tall", height <= 320f)
        val range = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("the words scroll", range != null && range.maxValue() > 0f)
    }

    // Red when the action keeps its own column at large text, or leaves the words' side at normal
    // sizes: at twice the size Undo goes under the words, and at the usual size it stays beside.
    @Test
    fun aLongNoticesActionGoesUnderItsWordsAtLargeTextAndBesideThemOtherwise() {
        assertTrue(noticeStacksAction(wraps = true, fontScale = 2f))
        assertTrue(noticeStacksAction(wraps = true, fontScale = 1.5f))
        assertFalse(noticeStacksAction(wraps = true, fontScale = 1.3f))
        assertFalse(noticeStacksAction(wraps = false, fontScale = 2f))
    }

    private val longRun = (1..30).joinToString(" ") { "Song $it could not be done, it already has another album's tags." }

    // The words' box and Undo's, in a long outcome's notice at `scale` of the text size.
    private fun wordsAndUndo(scale: Float): Pair<androidx.compose.ui.geometry.Rect, androidx.compose.ui.geometry.Rect> {
        val feedback = Feedback()
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = scale)) {
                PageLocals(feedback) { FeedbackHost(feedback) }
            }
        }
        feedback.show(longRun, action = "Undo", onAction = {}, wraps = true)
        ui.compose.mainClock.advanceTimeBy(500)
        val words = ui.compose.onNodeWithText(longRun.noLoneWord(), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val undo = ui.compose.onNodeWithText("Undo", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        return words to undo
    }

    @Test
    fun atTwiceTheTextSizeUndoIsUnderTheWords() {
        val (words, undo) = wordsAndUndo(2f)
        assertTrue("Undo starts at ${undo.top}, the words end at ${words.bottom}", undo.top >= words.bottom - 1f)
    }

    @Test
    fun atTheUsualTextSizeUndoIsBesideTheWords() {
        val (words, undo) = wordsAndUndo(1f)
        assertTrue("Undo starts at ${undo.left}, the words end at ${words.right}", undo.left >= words.right - 1f)
    }

    // Red when the fade is shorter than a line again, so a cut reads as an end.
    @Test
    fun aScrollingNoticesFadeIsAtLeastALineAndAHalf() {
        assertEquals(49.5f, noticeFade(33.dp).value, 0.01f)
        assertEquals(16f, noticeFade(5.dp).value, 0f)
        assertEquals(16f, noticeFade(10.dp).value, 0f)
    }

    // Red when a fade shows at the edge itself or never reaches full strength.
    @Test
    fun aScrollEdgesFadeEasesInOverItsLength() {
        assertEquals(0f, fadeShare(0f, 12f), 0f)
        assertEquals(0.5f, fadeShare(6f, 12f), 0f)
        assertEquals(1f, fadeShare(40f, 12f), 0f)
    }

    private companion object {
        // What the 1.13.0 notice shows of each longer shape at 360 dp, as measured.
        const val SHOWN_LONGEST = "Moved 12 songs onto their album. 12 songs could not be done, like …"
        const val SHOWN_STOPPED = "Moved 12 songs onto their album. Stopped before the end. 12 son…"
        const val SHOWN_THOUSANDS = "Moved 1,234 songs onto their album. 1,000 songs could not be…"
    }
}
