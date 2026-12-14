package app.winters.octo.desktop.ui

import androidx.compose.ui.unit.dp
import app.winters.octo.desktop.pages.cardLineFit
import org.junit.Assert.assertEquals
import org.junit.Test

// The card's add button, and the counts the polish pass measured on real screenshots.
class NotInLibraryMarkTest {
    // No cover draws a plus; an album found online has the add button, an artist never. Search marks where its finds begin with a divider, not a plus.
    @Test
    fun thePlusIsOnlyOnWhatCanBeAdded() {
        val card = java.io.File("src/main/kotlin/app/winters/octo/desktop/ui/Common.kt").readText()
        assertEquals(false, card.contains("NotInLibraryMark"))
        val parts = java.io.File("src/main/kotlin/app/winters/octo/desktop/pages/Parts.kt").readText()
        assertEquals(true, parts.contains("badge = badge ?: if (outside) ({ AlbumAddButton(app, album) }) else null,"))
        val search = java.io.File("src/main/kotlin/app/winters/octo/desktop/pages/SearchPage.kt").readText()
        assertEquals(false, search.contains("OctoIcons.Add"))
        assertEquals(2, Regex("""splitGrid\(app, "(artist|album)-cards"""").findAll(search).count())
        assertEquals(true, search.contains("if (look == OutsideLook.Found) OutsideDividerWords() else OutsideWords(app, look, text, online)"))
    }

    // A song in the library has the cloud; the check only shows as the add button's own moment, and never stays.
    @Test
    fun aLibrarySongInAMixedListHasTheCloud() {
        val mark = java.io.File("src/main/kotlin/app/winters/octo/desktop/ui/FetchButton.kt").readText().substringAfter("fun LibraryMark(")
        assertEquals(false, mark.contains("OctoIcons.Check"))
        assertEquals(true, mark.contains("OctoIcons.Cloud"))
    }

    // All's line holds every cover that fits: at a 1000 px window four covers
    // fit in 703 dp once the last card's own inset may sit in the margin.
    @Test
    fun allsLineCountsTheCoversThatFit() {
        assertEquals(4, cardLineFit(759.dp))
        assertEquals(3, cardLineFit(750.dp))
        assertEquals(6, cardLineFit(1200.dp))
        assertEquals(1, cardLineFit(10.dp))
    }
}
