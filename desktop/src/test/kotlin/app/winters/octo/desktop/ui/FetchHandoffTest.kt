package app.winters.octo.desktop.ui

import app.winters.octo.desktop.search.FetchPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class FetchHandoffTest {
    // A song that lands while shown: the "+", the check, then the heart.
    @Test
    fun aLandedSongEndsOnTheHeart() {
        var face = nextSlotFace(null, FetchPhase.Downloading(0.5f), landed = false)
        assertEquals(SlotFace.Add, face)
        face = nextSlotFace(face, FetchPhase.Done, landed = false)
        assertEquals(SlotFace.Add, face)
        face = nextSlotFace(face, FetchPhase.Done, landed = true)
        assertEquals(SlotFace.Check, face)
        assertEquals(SlotFace.Settled, afterCheck(face))
    }

    // One already in when the slot first draws shows the heart, no check.
    @Test
    fun anOwnedSongShowsTheHeartWithNoCheck() {
        assertEquals(SlotFace.Settled, nextSlotFace(null, FetchPhase.Done, landed = true))
    }

    // The check holds its whole moment before the slot settles, and the full
    // player's heart is the library copy's. The desktop has no Compose test
    // clock, so this reads the sources, as NotInLibraryMarkTest does.
    @Test
    fun theCheckHoldsItsMomentThenTheLibraryHeartShows() {
        assertEquals(1_500L, CHECK_MOMENT_MS)
        val handoff = java.io.File("src/main/kotlin/app/winters/octo/desktop/ui/FetchHandoff.kt").readText()
        assertEquals(true, handoff.contains("delay(CHECK_MOMENT_MS)"))
        val player = java.io.File("src/main/kotlin/app/winters/octo/desktop/ui/FullPlayer.kt").readText()
        assertEquals(true, player.contains("rememberSlotFace(song.id, phases[song.id] ?: FetchPhase.None, landed != null)"))
        assertEquals(true, player.contains("val copy = song.copy(id = landed)"))
    }
}
