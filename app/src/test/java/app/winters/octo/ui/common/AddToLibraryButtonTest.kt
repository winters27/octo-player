package app.winters.octo.ui.common

import app.winters.octo.discovery.DownloadPhase
import org.junit.Assert.assertEquals
import org.junit.Test

// What TalkBack says the add button is and is doing.
class AddToLibraryButtonTest {
    @Test
    fun theButtonIsNamedForWhatItDoes() {
        assertEquals("Add to your library", AddToLibraryText)
    }

    @Test
    fun eachPhaseIsSaidPlainly() {
        assertEquals("Not in your library", downloadStateText(DownloadPhase.None))
        assertEquals("Waiting its turn", downloadStateText(DownloadPhase.Waiting))
        assertEquals("Searching for a source", downloadStateText(DownloadPhase.Searching))
        assertEquals("Downloading, 42 percent", downloadStateText(DownloadPhase.Downloading(0.42f)))
        assertEquals("Downloading", downloadStateText(DownloadPhase.Downloading(null)))
        assertEquals("Checking it's the right song", downloadStateText(DownloadPhase.Checking))
        assertEquals("Adding to your library", downloadStateText(DownloadPhase.Adding))
        assertEquals("In your library", downloadStateText(DownloadPhase.Done))
        assertEquals("Could not download", downloadStateText(DownloadPhase.Failed("No source had this song")))
    }

    // Each step of a download has its own glyph inside the ring.
    @Test
    fun eachStepHasItsGlyph() {
        assertEquals(RingGlyph.Plus, ringGlyph(DownloadPhase.Waiting))
        assertEquals(RingGlyph.Search, ringGlyph(DownloadPhase.Searching))
        assertEquals(RingGlyph.Arrow, ringGlyph(DownloadPhase.Downloading(0.3f)))
        assertEquals(RingGlyph.Arrow, ringGlyph(DownloadPhase.Downloading(null)))
        assertEquals(RingGlyph.Wave, ringGlyph(DownloadPhase.Checking))
        assertEquals(RingGlyph.Library, ringGlyph(DownloadPhase.Adding))
        assertEquals(RingGlyph.Check, ringGlyph(DownloadPhase.Done))
        assertEquals(RingGlyph.Alert, ringGlyph(DownloadPhase.Failed("x")))
    }

    // No two steps look or sound the same.
    @Test
    fun theStepsDifferInGlyphAndWords() {
        val steps = listOf(DownloadPhase.Waiting, DownloadPhase.Searching, DownloadPhase.Downloading(0.5f), DownloadPhase.Checking, DownloadPhase.Adding, DownloadPhase.Done, DownloadPhase.Failed("x"))
        assertEquals(steps.size, steps.map(::ringGlyph).toSet().size)
        assertEquals(steps.size, steps.map(::downloadStateText).toSet().size)
    }
}
