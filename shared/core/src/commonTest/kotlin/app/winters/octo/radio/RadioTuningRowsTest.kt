package app.winters.octo.radio

import app.winters.octo.discovery.LIBRARY_ONLY_SETTING
import app.winters.octo.server.OutsideMusic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// How the Discovery row reads, alone, with Library songs only on, and with
// songs found online off on the server.
class RadioTuningRowsTest {
    @Test
    fun discoveryShowsTheChoiceAndWhatItMeans() {
        val look = discoveryRowLook(75, libraryOnly = false, mode = OutsideMusic.StreamAndSave, where = "Playback")
        assertEquals(
            DiscoveryRowLook(
                choosable = true,
                value = "75% (Discovery)",
                helper = discoveryRatioCopy(75),
            ),
            look,
        )
    }

    @Test
    fun libraryOnlyTakesDiscoveryOverAndSaysWhereToTurnItOff() {
        val look = discoveryRowLook(75, libraryOnly = true, mode = OutsideMusic.StreamOnly, where = "Library settings")
        assertFalse(look.choosable)
        assertEquals("0% (Library)", look.value)
        assertTrue(look.helper.startsWith("$LIBRARY_ONLY_SETTING is on in Library settings"))
        assertTrue(look.helper.contains("Turn it off there to choose."))
    }

    @Test
    fun aServerWithSongsFoundOnlineOffHoldsDiscoveryAndSaysSo() {
        for (choice in listOf(false, true)) {
            val look = discoveryRowLook(75, libraryOnly = choice, mode = OutsideMusic.Off, where = "Library settings")
            assertFalse(look.choosable)
            assertEquals("0% (Library)", look.value)
            assertEquals("Songs found online are off on this server.", look.helper)
        }
    }
}
