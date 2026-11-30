package app.winters.octo.diagnostics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// A line only the whole text holds.
private const val WHOLE_LINE = "Memory log (newest last): marker 7f3"

// The sheet says the words of words.json, lists the fifteen settings, keeps
// the whole text behind Show everything until asked, shares once and closes
// on Share, shares nothing on Cancel, and shows the not-ready and
// cannot-write states.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-mdpi")
class BugDetailsSheetTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val names = BugDetailsFiles.lines("settings-names.txt")
    private val shown = mutableStateOf<GatheredDetails?>(null)
    private var shares = 0

    private fun details(file: File? = File("octo-details.txt"), notReady: Boolean = false) =
        GatheredDetails("Octo 1.13.0 (113)\n$WHOLE_LINE\n", names.map { it to "value-$it" }, notReady, file)

    private fun show(details: GatheredDetails, fontScale: Float = 1f) {
        shown.value = details
        ui.compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                PageLocals {
                    Box(Modifier.fillMaxSize()) {
                        BugDetailsSheet(shown.value, onShare = { shares++ }, onDismiss = { shown.value = null })
                    }
                }
            }
        }
        ui.compose.waitForIdle()
    }

    private fun has(text: String) = ui.compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun tap(text: String) {
        ui.compose.onNodeWithText(text, useUnmergedTree = true).performClick()
        ui.compose.waitForIdle()
    }

    @Test
    fun theSheetSaysTheWordsAndListsTheSettings() {
        show(details())
        assertTrue(has(BugDetailsFiles.word("heading")))
        assertTrue(has(BugDetailsFiles.word("paragraphOne").replace("<device>", BugDetailsFiles.device("android"))))
        assertTrue(has(BugDetailsFiles.word("paragraphTwo")))
        assertEquals(15, names.size)
        names.forEach { assertTrue(it, has(it)) }
        assertTrue(has(BugDetailsFiles.word("showEverything")))
        assertTrue(has(BugDetailsFiles.word("cancel")))
        assertTrue(has(BugDetailsFiles.word("share")))
        assertFalse(has(WHOLE_LINE))
        assertFalse(has(BugDetailsFiles.word("notReady")))
        assertFalse(has(BugDetailsFiles.word("cannotWrite")))
    }

    @Test
    fun showEverythingOpensTheWholeTextInPlaceOfTheSettings() {
        show(details())
        tap(BugDetailsFiles.word("showEverything"))
        assertTrue(has(WHOLE_LINE))
        assertTrue(names.none { has("value-$it") })
    }

    @Test
    fun cancelSharesNothing() {
        show(details())
        tap(BugDetailsFiles.word("cancel"))
        assertEquals(0, shares)
        assertNull(shown.value)
    }

    @Test
    fun shareHandsTheFileOnOnceAndCloses() {
        show(details())
        tap(BugDetailsFiles.word("share"))
        assertEquals(1, shares)
        assertNull(shown.value)
    }

    @Test
    fun aPartNotReadySaysSo() {
        show(details(notReady = true))
        assertTrue(has(BugDetailsFiles.word("notReady")))
    }

    // Both buttons stand whole inside the screen, and every word above them
    // is reached by scrolling: the last setting, then Show everything, which
    // opens the text and closes it again.
    private fun assertAllInReach() {
        val screen = ui.compose.onRoot().getBoundsInRoot()
        listOf("cancel", "share").forEach { word ->
            val button = ui.compose.onNodeWithText(BugDetailsFiles.word(word), useUnmergedTree = true).getBoundsInRoot()
            assertTrue("$word at $button in $screen", button.bottom <= screen.bottom && button.height >= 14.dp)
        }
        val last = ui.compose.onNodeWithText("value-${names.last()}", useUnmergedTree = true)
        last.performScrollTo()
        last.assertIsDisplayed()
        val everything = ui.compose.onNodeWithText(BugDetailsFiles.word("showEverything"), useUnmergedTree = true)
        everything.performScrollTo()
        everything.performClick()
        ui.compose.waitForIdle()
        assertTrue(has(WHOLE_LINE))
        everything.performScrollTo()
        everything.performClick()
        ui.compose.waitForIdle()
        assertTrue(has("value-${names.last()}"))
    }

    // Red when the words hold their place on a screen too short for them and
    // push the buttons off it.
    @Test
    @Config(qualifiers = "w640dp-h360dp-mdpi")
    fun theButtonsStayInReachOnAShortScreen() {
        show(details())
        assertAllInReach()
    }

    // Red when the whole text, open on a short screen, covers everything
    // there is to drag: the way back to Show everything and the words would
    // then go through every line of it.
    @Test
    @Config(qualifiers = "w640dp-h360dp-mdpi")
    fun aLongTextLeavesSomewhereElseToDrag() {
        show(GatheredDetails(List(200) { "line $it" }.joinToString("\n"), names.map { it to "value-$it" }, false, File("octo-details.txt")))
        ui.compose.onNodeWithText(BugDetailsFiles.word("showEverything"), useUnmergedTree = true).performScrollTo().performClick()
        ui.compose.waitForIdle()
        val scrolls = ui.compose.onAllNodes(hasScrollAction(), useUnmergedTree = true)
        val heights = scrolls.fetchSemanticsNodes().indices.map { scrolls[it].getUnclippedBoundsInRoot().height }
        assertEquals("the words' scroll, and the text's in it: $heights", 2, heights.size)
        assertTrue("the text takes $heights", heights[1] <= heights[0] * 0.6f + 1.dp)
    }

    // Red when large words push the buttons off the screen.
    @Test
    fun theButtonsStayInReachWithLargeWords() {
        show(details(), fontScale = 2f)
        assertAllInReach()
    }

    // Red when the words scroll away on a screen with room for them.
    @Test
    fun theWordsStayWithRoomForThem() {
        show(details())
        ui.compose.onNodeWithText("value-${names.last()}", useUnmergedTree = true).performScrollTo()
        ui.compose.onNodeWithText(BugDetailsFiles.word("heading"), useUnmergedTree = true).assertIsDisplayed()
        ui.compose.onNodeWithText(BugDetailsFiles.word("showEverything"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aFileNotWrittenOpensTheTextAndOffersNoShare() {
        show(details(file = null))
        assertTrue(has(BugDetailsFiles.word("cannotWrite")))
        assertTrue(has(WHOLE_LINE))
        assertFalse(has(BugDetailsFiles.word("share")))
    }
}
