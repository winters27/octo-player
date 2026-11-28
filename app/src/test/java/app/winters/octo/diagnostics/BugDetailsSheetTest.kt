package app.winters.octo.diagnostics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class BugDetailsSheetTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val names = BugDetailsFiles.lines("settings-names.txt")
    private val shown = mutableStateOf<GatheredDetails?>(null)
    private var shares = 0

    private fun details(file: File? = File("octo-details.txt"), notReady: Boolean = false) =
        GatheredDetails("Octo 1.13.0 (113)\n$WHOLE_LINE\n", names.map { it to "value-$it" }, notReady, file)

    private fun show(details: GatheredDetails) {
        shown.value = details
        ui.compose.setContent {
            PageLocals {
                Box(Modifier.fillMaxSize()) {
                    BugDetailsSheet(shown.value, onShare = { shares++ }, onDismiss = { shown.value = null })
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

    @Test
    fun aFileNotWrittenOpensTheTextAndOffersNoShare() {
        show(details(file = null))
        assertTrue(has(BugDetailsFiles.word("cannotWrite")))
        assertTrue(has(WHOLE_LINE))
        assertFalse(has(BugDetailsFiles.word("share")))
    }
}
