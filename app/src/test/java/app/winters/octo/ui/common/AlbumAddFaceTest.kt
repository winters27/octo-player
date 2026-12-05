package app.winters.octo.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.winters.octo.discovery.DownloadPhase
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AlbumAddFaceTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    @Test
    fun aTapOnTheButtonAddsAndNeverOpensTheCard() {
        var opened = 0
        var added = 0
        ui.compose.setContent {
            Box(Modifier.size(150.dp).clickable { opened++ }) {
                AlbumAddFace(DownloadPhase.None, calm = true, label = AlbumAddText, acts = true, actionLabel = null, modifier = Modifier.align(Alignment.BottomEnd), glyph = {}) { added++ }
            }
        }
        ui.compose.onNodeWithContentDescription(AlbumAddText).performClick()
        ui.compose.waitForIdle()
        assertEquals(1, added)
        assertEquals(0, opened)
    }

    // A button with nothing to do (on its way, no downloads sheet to follow
    // it in) still takes the tap: nothing happens, and the card stays shut.
    @Test
    fun aTapOnAButtonWithNoActionNeverOpensTheCard() {
        var opened = 0
        var added = 0
        ui.compose.setContent {
            Box(Modifier.size(150.dp).clickable { opened++ }) {
                AlbumAddFace(DownloadPhase.Searching, calm = true, label = AlbumAddText, acts = false, actionLabel = null, modifier = Modifier.align(Alignment.BottomEnd), glyph = {}) { added++ }
            }
        }
        ui.compose.onNodeWithContentDescription(AlbumAddText).performClick()
        ui.compose.waitForIdle()
        assertEquals(0, added)
        assertEquals(0, opened)
    }

    @Test
    fun theButtonShowsUntilTheCheckHasHadItsMoment() {
        assertTrue(albumButtonShows(done = false, doneAtFirst = false, held = false))
        assertTrue(albumButtonShows(done = true, doneAtFirst = false, held = false))
        assertFalse(albumButtonShows(done = true, doneAtFirst = false, held = true))
        assertFalse(albumButtonShows(done = true, doneAtFirst = true, held = false))
    }
}
