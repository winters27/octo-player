package app.winters.octo.ui.common

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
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
// and its longest shape still says in those two lines that songs could not be
// done (T61); and this app's notice, for a run's outcome, shows its
// after-lines whole.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class RunNoticeFitTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val oldLine = "Join it on Octo's dashboard."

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

    // The notice's text as laid out, shown the way `wraps` says; with an Undo
    // beside it when `undo` (a run that changed something offers one).
    private fun laidOut(text: String, wraps: Boolean, undo: Boolean): TextLayoutResult {
        val feedback = Feedback()
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent { PageLocals(feedback) { FeedbackHost(feedback) } }
        if (undo) feedback.show(text, action = "Undo", onAction = {}, wraps = wraps) else feedback.show(text, wraps = wraps)
        ui.compose.mainClock.advanceTimeBy(500)
        val node = ui.compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val laid = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid)
        return laid.single()
    }

    // T61, the usual shape: a run that only met the old line, no Undo, a song
    // title of ordinary length.
    @Test
    fun theOldLineAfterARunThatChangedNothingFitsTwoLines() {
        val text = summary1130(joined = 0, failed = 1, title = "The Less I Know the Better")
        val laid = laidOut(text, wraps = true, undo = false)
        assertTrue("${laid.lineCount} lines: $text", laid.lineCount <= 2)
    }

    // T61, the longest the 1.13.0 composition makes: songs moved and others
    // refused, a 40-character title, and an Undo beside the text. No line
    // fits that in two lines on a phone; the two the old notice shows still
    // say what moved and that others could not be done.
    @Test
    fun theLongestOldComposedSummaryWithAnUndoSaysWhatFailedInTwoLines() {
        val text = summary1130(joined = 12, failed = 12, title = "A Song Title Of Forty Characters Long!!!")
        assertEquals(40, "A Song Title Of Forty Characters Long!!!".length)
        val laid = laidOut(text, wraps = true, undo = true)
        val shown = text.substring(0, laid.getLineEnd(minOf(1, laid.lineCount - 1)))
        assertTrue("shown: $shown", "Moved 12 songs" in shown && "could not be done" in shown)
    }

    // Red when the run's outcome is cut at two lines again.
    @Test
    fun aRunsAfterLinesShowWholeInTheNewNotice() {
        val text = "Gave 4 songs their album's tags. " + afterLine(MergeReason.Folder, 1) + " " + afterLine(MergeReason.ReleaseIds, 1) + " " + UNSURE_AFTER
        val laid = laidOut(text, wraps = true, undo = true)
        assertTrue("${laid.lineCount} lines", laid.lineCount > 2)
        assertFalse(laid.hasVisualOverflow)
        assertEquals(text, laid.layoutInput.text.text)
    }

    // Positive twin: every other notice keeps its two lines and its ellipsis.
    @Test
    fun anotherNoticeStaysAtTwoLines() {
        val text = "Gave 4 songs their album's tags. " + afterLine(MergeReason.Folder, 1) + " " + CROSS_LIBRARY_LINE
        val laid = laidOut(text, wraps = false, undo = false)
        assertEquals(2, laid.lineCount)
        assertTrue(laid.hasVisualOverflow)
    }
}
