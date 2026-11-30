package app.winters.octo.ui.settings.rows

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TITLE = "Details for a bug report"
private const val HELPER = "Version, memory and how Octo started and stopped lately, to share in an issue."
private const val VALUE = "Share"

// A row with a value that is busy: the spinner takes the value's place, and
// the title and the words under it stay where they are.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class ActionRowBusyTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private fun bounds(text: String) = ui.compose.onNodeWithText(text, useUnmergedTree = true).getBoundsInRoot()

    // As a screen reader hears it: the merged tree, without what is cleared.
    private fun said(text: String) = ui.compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    // Red when the value lets its room go while the row is busy: the words
    // under the title rewrap and move.
    @Test
    fun theWordsStayPutWhileTheRowIsBusy() {
        val busy = mutableStateOf(false)
        // The spinner turns for as long as it shows.
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            PageLocals {
                Column { ActionRow(null, onClick = {}, helper = HELPER, trailing = VALUE, busy = busy.value, chevron = false, title = TITLE) }
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        val idle = listOf(TITLE, HELPER).map(::bounds)
        assertEquals("the value reads", 1, said(VALUE))
        // With the clock held, the change reaches the row only once sent.
        busy.value = true
        Snapshot.sendApplyNotifications()
        ui.compose.mainClock.advanceTimeBy(64)
        assertTrue("the value is not read while the spinner stands for it", said(VALUE) == 0)
        assertEquals("the words moved", idle, listOf(TITLE, HELPER).map(::bounds))
    }
}
