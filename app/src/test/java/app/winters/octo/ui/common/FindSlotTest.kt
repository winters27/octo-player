package app.winters.octo.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.winters.octo.testing.RobolectricComposeRule
import org.junit.Assert.assertEquals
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
class FindSlotTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private fun shown(text: String) = ui.compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    // A find that lands while the player shows it keeps its check for the
    // whole moment (a frame either side), then turns into the heart of its
    // library song, and the heart likes the library song, not the find.
    @Test
    fun theHeartComesAfterTheWholeCheckMomentAndTogglesTheLibrarySong() {
        val adoptions = mutableStateOf<Map<String, String>>(emptyMap())
        val toggled = mutableListOf<String>()
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            CompositionLocalProvider(LocalAdoptions provides adoptions.value) {
                FindSlotFace(
                    findId = "find:1",
                    calm = true,
                    size = 40.dp,
                    add = { Text("add") },
                    heart = { libraryId -> Text("heart", Modifier.clickable { toggled += libraryId }) },
                )
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        assertTrue(shown("add"))
        adoptions.value = mapOf("find:1" to "lib:1")
        Snapshot.sendApplyNotifications()
        ui.compose.mainClock.advanceTimeByFrame()
        ui.compose.mainClock.advanceTimeBy(CHECK_MOMENT_MS - 32)
        assertTrue("the check still has its moment", shown("add") && !shown("heart"))
        ui.compose.mainClock.advanceTimeBy(64)
        ui.compose.mainClock.advanceTimeByFrame()
        assertTrue("the heart after the moment", shown("heart") && !shown("add"))
        ui.compose.onNodeWithText("heart").performClick()
        assertEquals(listOf("lib:1"), toggled)
    }

    // A song already in the library when the slot first draws shows the
    // heart on the first frame, with no check.
    @Test
    fun anOwnedSongShowsTheHeartOnTheFirstFrame() {
        ui.compose.mainClock.autoAdvance = false
        ui.compose.setContent {
            CompositionLocalProvider(LocalAdoptions provides mapOf("find:1" to "lib:1")) {
                FindSlotFace("find:1", calm = true, size = 40.dp, add = { Text("add") }, heart = { Text("heart") })
            }
        }
        ui.compose.mainClock.advanceTimeByFrame()
        assertTrue(shown("heart") && !shown("add"))
    }

    // A find that lands while shown: add button, the check (still the add
    // slot), then the heart.
    @Test
    fun aLandedFindEndsOnTheHeart() {
        var face = nextFindFace(null, adopted = false, offersAdd = true)
        assertEquals(FindSlot.Add, findSlot(face))
        face = nextFindFace(face, adopted = true, offersAdd = true)
        assertEquals(FindFace.Check, face)
        assertEquals(FindSlot.Add, findSlot(face))
        face = afterCheck(face)
        assertEquals(FindSlot.Library, findSlot(face))
    }

    // A song already in the library when the slot is first drawn shows the
    // heart at once, with no check and no fade.
    @Test
    fun anOwnedSongShowsTheHeartWithNoCheck() {
        val face = nextFindFace(null, adopted = true, offersAdd = true)
        assertEquals(FindFace.Library, face)
        assertEquals(FindSlot.Library, findSlot(face))
        assertEquals(0, swapFadeMs(sawFind = false, calm = false))
    }

    @Test
    fun nothingShowsUntilItIsKnown() {
        assertEquals(FindSlot.Empty, findSlot(nextFindFace(null, adopted = null, offersAdd = true)))
    }

    // The check's moment outlasts the glow, so the heart never cuts it short.
    @Test
    fun thePlayerWaitsForTheWholeCheckMoment() {
        assertEquals(1_500L, CHECK_MOMENT_MS)
    }
}
