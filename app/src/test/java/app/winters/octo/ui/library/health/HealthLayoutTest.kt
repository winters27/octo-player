package app.winters.octo.ui.library.health

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.health.CROSS_LIBRARY_LINE
import app.winters.octo.health.CheckWords
import app.winters.octo.health.HealthCheck
import app.winters.octo.health.Refusal
import app.winters.octo.health.checkWords
import app.winters.octo.health.meaning
import app.winters.octo.subsonic.AlbumRule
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
import kotlin.math.abs

// How the Library health pages and sheets lay out on a 360 dp phone: a
// heading's button on its title's line, a sheet's buttons at large text, and
// what a check's page says while the server's answer is on its way.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class HealthLayoutTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val longDetail = "Something else in the tags differs, and the album's parts are in different folders, so the server shows them as more than one album. " +
        "Put the album's songs in one folder, then let the server rescan."

    // Red when the button is centered on the whole block again: with a long
    // line under the title it would sit lines below the title.
    @Test
    fun aHeadingsButtonSitsOnTheTitlesLineHoweverLongTheWordsUnderIt() = buttonSitsOnTitle(longDetail)

    @Test
    fun aHeadingsButtonSitsOnTheTitlesLineOverOneShortLine() = buttonSitsOnTitle("Short.")

    private fun buttonSitsOnTitle(detail: String) {
        ui.compose.setContent {
            PageLocals { HeadingLine("Blue by Beta", detail) { RowButton("Join", "Join this album") {} } }
        }
        val title = ui.compose.onNodeWithText("Blue by Beta").fetchSemanticsNode().boundsInRoot
        val button = ui.compose.onNodeWithText("Join").fetchSemanticsNode().boundsInRoot
        assertTrue("${button.center.y} against ${title.center.y} with a ${detail.length}-character line", abs(button.center.y - title.center.y) <= 1.5f)
    }

    // Red when an album with no words still leaves a gap of an empty line between its title and
    // the library note.
    @Test
    fun anAlbumWithNoWordsHasNoGapBetweenItsTitleAndTheNote() {
        ui.compose.setContent { PageLocals { HeadingLine("Blue by Beta", "", CROSS_LIBRARY_LINE) {} } }
        val title = ui.compose.onNodeWithText("Blue by Beta").fetchSemanticsNode().boundsInRoot
        val note = ui.compose.onNodeWithText(CROSS_LIBRARY_LINE).fetchSemanticsNode().boundsInRoot
        assertTrue("the note starts ${note.top - title.bottom} below the title", note.top - title.bottom <= 3f)
    }

    // Red when the library note runs on inside the muted words again: it is a line of its own.
    @Test
    fun aCrossLibraryNoteIsALineOfItsOwnUnderTheWords() {
        ui.compose.setContent { PageLocals { HeadingLine("Blue by Beta", "Folder words.", CROSS_LIBRARY_LINE) {} } }
        val words = ui.compose.onNodeWithText("Folder words.").fetchSemanticsNode().boundsInRoot
        val note = ui.compose.onNodeWithText(CROSS_LIBRARY_LINE).fetchSemanticsNode().boundsInRoot
        assertTrue("the note starts at ${note.top}, the words end at ${words.bottom}", note.top >= words.bottom)
        assertEquals(words.left, note.left, 0.5f)
    }

    // Red when the sheet's buttons go back to one row: at twice the text size
    // the second is squeezed to what the first leaves, so it is no longer a
    // button that says its word.
    @Test
    fun aSheetsButtonsWrapUnderOneAnotherAtLargeText() {
        ui.compose.setContent {
            PageLocals {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(360.dp)) {
                        SheetPage(title = "Join these", buttons = { SheetButtons("Join 12 albums", onConfirm = {}, onCancel = {}) }) {}
                    }
                }
            }
        }
        val join = ui.compose.onNodeWithText("Join 12 albums", useUnmergedTree = false).fetchSemanticsNode().boundsInRoot
        val cancel = ui.compose.onNodeWithText("Cancel").fetchSemanticsNode().boundsInRoot
        assertTrue("Cancel is at ${cancel.top}, Join ends at ${join.bottom}", cancel.top >= join.bottom)
        assertTrue("Cancel is ${cancel.width} wide", cancel.width > 90f)
    }

    // Red when a sheet whose words run past it stops saying there is more below, or says it
    // with nothing more to show.
    @Test
    fun aSheetWhoseWordsRunPastItSaysThereIsMoreBelow() {
        ui.compose.setContent {
            PageLocals {
                Box(Modifier.width(360.dp).height(300.dp)) {
                    SheetPage(title = "Join these", buttons = { SheetButtons("Join", onConfirm = {}, onCancel = {}) }) {
                        repeat(40) { Text("A line of the sheet's words, number $it.") }
                    }
                }
            }
        }
        ui.compose.onNodeWithText("More below").assertExists()
    }

    // Red when the health sheet's pill gets a flat-colored veil again (the sheet is frosted glass, so it
    // is a rectangle of the wrong color), or its words stop fading over the last 56 dp above it.
    @Test
    fun theHealthSheetsPillHasNoVeilAndItsWordsFadeAtLeast56dpAboveIt() {
        assertEquals(null, HealthSheetPillVeil)
        assertEquals(56.dp, sheetBottomFade(24.dp))
        assertEquals(80.dp, sheetBottomFade(80.dp))
    }

    // Red when the pill sits on the words with no sheet-colored veil behind it again: it then
    // rests 4 dp, not 6 dp, above the foot of the words, where the veil's fade ends.
    @Test
    fun theMoreBelowPillRestsSixAboveTheFootOfTheWordsLikeTheOtherSheets() {
        ui.compose.setContent {
            PageLocals {
                Box(Modifier.width(360.dp).height(300.dp)) {
                    SheetPage(title = "Join these", buttons = { SheetButtons("Join", onConfirm = {}, onCancel = {}) }) {
                        repeat(40) { Text("A line of the sheet's words, number $it.") }
                    }
                }
            }
        }
        val pill = ui.compose.onNodeWithText("More below", useUnmergedTree = false).fetchSemanticsNode().boundsInRoot
        val join = ui.compose.onNodeWithText("Join", useUnmergedTree = false).fetchSemanticsNode().boundsInRoot
        // The buttons start 16 dp under the words' foot (1 px a dp at mdpi), and the pill's own row
        // keeps 6 dp under it.
        val gap = join.top - 16f - pill.bottom
        assertEquals("the pill is $gap above the foot of the words", 6f, gap, 1.5f)
    }

    @Test
    fun aSheetWhoseWordsFitSaysNothingIsBelow() {
        ui.compose.setContent {
            PageLocals {
                Box(Modifier.width(360.dp).height(600.dp)) {
                    SheetPage(title = "Join these", buttons = { SheetButtons("Join", onConfirm = {}, onCancel = {}) }) { Text("One short line.") }
                }
            }
        }
        ui.compose.onNodeWithText("More below").assertDoesNotExist()
    }

    // Red when each paragraph of a run's outcome is its own live region: a screen reader would
    // announce them one by one instead of the outcome once.
    @Test
    fun aRunsOutcomeIsOneLiveRegion() {
        ui.compose.setContent { PageLocals { DoneWords(listOf("Gave 3 songs their album's tags.", "1 album still shows apart.", "Another line.")) } }
        ui.compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)).assertCountEquals(1)
        ui.compose.onNodeWithText("1 album still shows apart.").assertExists()
    }

    // Red when the page draws a spinner for what only needs the server's
    // answer: the check's meaning shows at once, alone, then the rest.
    @Test
    fun aPageWaitingOnTheServerSaysOnlyWhatTheCheckMeans() {
        val check = HealthCheck.SplitAlbums
        assertEquals(CheckWords(check.meaning(), null), pageParagraphs(check, null, fixable = true))
        // One finding: "this album", while waiting too.
        assertEquals(CheckWords(check.meaning(1), null), pageParagraphs(check, null, fixable = true, count = 1))
        val answered = pageParagraphs(check, PageWords(Refusal.Unknown, null, mixed = false), fixable = false)
        assertTrue(answered.primary, answered.primary.startsWith(check.meaning()) && answered.primary.length > check.meaning().length)
        assertEquals(checkWords(check, Refusal.Unknown, null, fixable = false), answered)
    }

    // Red when the page stops passing its count and its libraries to the words, or a page whose
    // every album is kept apart by libraries says someone can join it, under any refusal, or
    // leaves an empty paragraph where that line was: the meaning, then the by-hand line right under it.
    @Test
    fun aPageWhoseAlbumsAreAllKeptApartByLibrariesHasNoWhoLineAndNoGap() {
        val check = HealthCheck.SplitAlbums
        val meaning = check.meaning(1, crossLibrary = true)
        val hand = "By hand: Move the album's songs into one library, then let the server rescan."
        val refusals = listOf(
            Refusal.OwnerOnly, Refusal.Unknown, Refusal.NoUsername, Refusal.OffListener, Refusal.CannotTags,
            Refusal.AdminBlockers(off = true, actionOff = false, notAllowed = true, rehearsal = true),
        )
        for (refusal in refusals) {
            val one = pageParagraphs(check, PageWords(refusal, AlbumRule.Folder, mixed = false, allCross = true), fixable = false, count = 1)
            assertEquals("$refusal", CheckWords(meaning, hand, null), one)
        }
        ui.compose.setContent { PageLocals { Column { CheckPageWords(null, pageParagraphs(check, PageWords(Refusal.OwnerOnly, AlbumRule.Folder, mixed = false, allCross = true), fixable = false, count = 1)) } } }
        val texts = ui.compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
        assertEquals(listOf(meaning, hand), texts.sortedBy { it.boundsInRoot.top }.map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } })
        val drawnMeaning = ui.compose.onNodeWithText(meaning).fetchSemanticsNode().boundsInRoot
        val drawnHand = ui.compose.onNodeWithText(hand).fetchSemanticsNode().boundsInRoot
        val gap = drawnHand.top - drawnMeaning.bottom
        // Two paragraphs' own 6 dp padding at most (1 px a dp at mdpi): no empty paragraph between them.
        assertTrue("the by-hand line starts $gap under the meaning", gap in -1f..13f)
        // Twin: a page with an album not kept apart by libraries keeps its who line.
        val many = pageParagraphs(check, PageWords(Refusal.OwnerOnly, null, mixed = false, allCross = false), fixable = false, count = 4)
        assertTrue(many.primary, "can join these albums" in many.primary)
    }

    // Red when a fill-in check with one song still says "the others can be looked up".
    @Test
    fun aNoYearPageWithOneSongSaysThatSongCanBeLookedUp() {
        val words = pageParagraphs(HealthCheck.NoYear, PageWords(null, null, mixed = false), fixable = true, count = 1)
        assertEquals(
            "${HealthCheck.NoYear.meaning(1)} Fills in the tag where the rest of the album agrees on it. " +
                "If it does not, the song can be looked up the way a download is tagged, and every change is shown before it is written.",
            words.primary,
        )
    }
}
