package app.winters.octo.desktop.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// How search lays out one kind's cards: every card under a filter, one line
// under "All" with room kept for finds online, and empty places held while
// the server still looks.
class CardShowTest {
    @Test
    fun aFilterShowsEveryCard() {
        assertEquals(CardShow(30, 12, 0, cut = false), cardShow(30, 12, fit = 6, all = false, more = false))
    }

    @Test
    fun allKeepsRoomForOutside() {
        assertEquals(CardShow(4, 2, 0, cut = true), cardShow(10, 5, fit = 6, all = true, more = false))
        assertEquals(CardShow(6, 3, 0, cut = true), cardShow(10, 5, fit = 9, all = true, more = false))
    }

    @Test
    fun allLetsOutsideFillWhatTheLibraryLeaves() {
        assertEquals(CardShow(2, 4, 0, cut = true), cardShow(2, 10, fit = 6, all = true, more = false))
    }

    @Test
    fun seeAllWhenCutEvenUnderTheCap() {
        assertEquals(CardShow(6, 0, 0, cut = true), cardShow(8, 0, fit = 6, all = true, more = false))
        assertTrue("the library had more than it sent", cardShow(3, 0, fit = 6, all = true, more = true).cut)
    }

    @Test
    fun nothingCut() {
        assertEquals(CardShow(3, 2, 0, cut = false), cardShow(3, 2, fit = 6, all = true, more = false))
    }

    @Test
    fun oneCardAcrossIsTheLibrarys() {
        assertEquals(CardShow(1, 0, 0, cut = true), cardShow(3, 3, fit = 1, all = true, more = false))
    }

    // While the server looks, two places are held for its finds.
    @Test
    fun waitingHoldsTheOutsidePlaces() {
        assertEquals(CardShow(4, 0, 2, cut = false), cardShow(5, 0, fit = 6, all = true, more = false, waiting = true))
    }

    // The library's cards never shrink when the answer comes: what shows
    // while waiting is at most what shows with any answer.
    @Test
    fun theLibraryOnlyGrowsWhenTheAnswerComes() {
        for (library in 0..12) for (fit in 1..10) {
            val waiting = cardShow(library, 0, fit, all = true, more = false, waiting = true).library
            for (outside in 0..12) {
                val answered = cardShow(library, outside, fit, all = true, more = false).library
                assertTrue("$library $outside $fit", waiting <= answered)
            }
        }
    }

    // "See all" never shows while waiting and then goes once the answer
    // comes.
    @Test
    fun seeAllNeverComesAndGoes() {
        for (library in 0..12) for (fit in 1..10) for (more in listOf(false, true)) {
            if (!cardShow(library, 0, fit, all = true, more = more, waiting = true).cut) continue
            for (outside in 0..12) {
                assertTrue("$library $outside $fit $more", cardShow(library, outside, fit, all = true, more = more).cut)
            }
        }
    }
}
