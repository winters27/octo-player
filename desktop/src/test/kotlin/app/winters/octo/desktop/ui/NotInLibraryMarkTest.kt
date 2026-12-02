package app.winters.octo.desktop.ui

import androidx.compose.ui.unit.dp
import app.winters.octo.desktop.pages.cardLineFit
import org.junit.Assert.assertEquals
import org.junit.Test

// The card marks and counts the polish pass measured on real screenshots.
class NotInLibraryMarkTest {
    // The mark sits where the phones put it: just clear of a square cover's
    // corner, and on a round picture along the diagonal, inside the circle.
    @Test
    fun theMarkSitsWhereThePhonesPutIt() {
        assertEquals(6.4f, notInLibraryMarkInset(160.dp, 20.dp, round = false).value, 0.01f)
        assertEquals(3f, notInLibraryMarkInset(40.dp, 12.dp, round = false).value, 0.01f)
        val round = notInLibraryMarkInset(160.dp, 20.dp, round = true).value
        assertEquals(25.03f, round, 0.01f)
        // Its far corner stays inside the circle.
        val centre = 80f - round - 10f
        assertEquals(true, kotlin.math.sqrt(2f) * centre + 10f <= 80f)
    }

    // The plus says something can be added, so an artist (round) never gets
    // one, and search marks where its finds begin with a divider, not a plus.
    @Test
    fun thePlusIsOnlyOnWhatCanBeAdded() {
        val card = java.io.File("src/main/kotlin/app/winters/octo/desktop/ui/Common.kt").readText()
        assertEquals(true, card.contains("if (online && !round && badge == null) NotInLibraryMark(round = false)"))
        val search = java.io.File("src/main/kotlin/app/winters/octo/desktop/pages/SearchPage.kt").readText()
        assertEquals(false, search.contains("OctoIcons.Add"))
        assertEquals(2, Regex("""splitGrid\(app, "(artist|album)-cards"""").findAll(search).count())
        assertEquals(true, search.contains("if (look == OutsideLook.Found) OutsideDividerWords() else OutsideWords(app, look, text, online)"))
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
