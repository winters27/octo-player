package app.winters.octo.ui.downloads

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.subsonic.Acquisition
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A row's action line: Keep anyway for a held download and Remove for one
// the server flags, each only when offered, each its own tap, with the
// server's words under them when it said no.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class DownloadActionsLineTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private var kept = 0
    private var removed = 0

    private fun draw(keep: String? = null, keeping: Keeping? = null, remove: String? = null, removeError: String? = null) {
        ui.compose.setContent {
            ProvideOctoTheme(resolvePalette(ThemeChoice.entries.first(), AccentChoice.Octo, null, false)) {
                DownloadActionsLine(keep, keeping, remove, removeError, { kept++ }, { removed++ })
            }
        }
        ui.compose.waitForIdle()
    }

    @Test
    fun aHeldRemovableRowOffersBothAndEachTapIsItsOwn() {
        draw(keep = KEEP_ANYWAY, remove = REMOVE)
        ui.compose.onNode(hasText(KEEP_ANYWAY) and hasClickAction()).assertExists()
        ui.compose.onNode(hasText(REMOVE) and hasClickAction()).assertExists()

        ui.compose.onNodeWithText(REMOVE).performClick()
        assertEquals(1, removed)
        assertEquals(0, kept)
        ui.compose.onNodeWithText(KEEP_ANYWAY).performClick()
        assertEquals(1, kept)
        assertEquals(1, removed)
    }

    @Test
    fun aRowThatIsNotRemovableOffersNone() {
        draw(keep = KEEP_ANYWAY, remove = null)
        ui.compose.onNodeWithText(KEEP_ANYWAY).assertExists()
        ui.compose.onNodeWithText(REMOVE).assertDoesNotExist()
    }

    @Test
    fun removeAloneAndItsRefusal() {
        draw(keep = null, remove = REMOVE, removeError = "Sign in with a username to remove a download")
        ui.compose.onNodeWithText(REMOVE).assertExists().assertIsEnabled()
        ui.compose.onNodeWithText(KEEP_ANYWAY).assertDoesNotExist()
        // Its last two words kept together, so the last never wraps alone.
        ui.compose.onNodeWithText("Sign in with a username to remove a download").assertExists()
    }

    @Test
    fun keepAnywayIsOutOfReachWhileItIsSentButRemoveIsNot() {
        draw(keep = KEEP_ANYWAY, keeping = Keeping(sending = true), remove = REMOVE)
        ui.compose.onNodeWithText(KEEP_ANYWAY).assertIsNotEnabled()
        ui.compose.onNodeWithText(REMOVE).assertIsEnabled()
    }

    @Test
    fun theQuestionNamesWhatRemoveDoesAndAnswersBothWays() {
        val words = removeWords(rowOf(Acquisition(id = "a", title = "Help!", state = "searching", key = "s:a", kind = "download", removable = true)))
        ui.compose.setContent {
            ProvideOctoTheme(resolvePalette(ThemeChoice.entries.first(), AccentChoice.Octo, null, false)) {
                RemoveQuestion(words, onCancel = { kept++ }, onRemove = { removed++ })
            }
        }
        ui.compose.waitForIdle()
        ui.compose.onNodeWithText("Remove this download?").assertExists()
        ui.compose.onNodeWithText("Octo stops getting Help! for you.").assertExists()
        ui.compose.onNodeWithText(REMOVE_CANCEL).performClick()
        assertEquals(1, kept)
        assertEquals(0, removed)
        ui.compose.onNodeWithText(REMOVE).performClick()
        assertEquals(1, removed)
    }
}
