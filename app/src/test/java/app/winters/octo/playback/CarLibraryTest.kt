// The car's lead row from the strip's offer: music playing on (or last played on) another device
// leads Home as "Continue from {device}" with its song, the saved queue the same way when its
// device is known, and nothing leads while a move is under way.
package app.winters.octo.playback

import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.MovingTo
import app.winters.octo.connect.SavedQueueOffer
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarLibraryTest {
    @After
    fun english() = OctoStrings.setLocale(OctoLocale.En)

    private val home = ConnectPlace(
        baseDeviceId = "home",
        deviceId = "home-1",
        name = "Home PC",
        live = true,
        playing = true,
        session = 5,
        current = ConnectNowPlaying(trackId = "t1", title = "Night Bus Home"),
    )

    @Test
    fun leadRowContinuesFromHomeWhileItPlays() {
        val lead = carLeadOf(ConnectOffer.Playing(home))
        assertEquals(CarLead("Night Bus Home", "Home PC"), lead)
        assertEquals("Continue from Home PC", carResumeLine(lead!!.device!!))
        assertEquals(CarLead("Night Bus Home", "Home PC"), carLeadOf(ConnectOffer.Resume(home.copy(live = false, playing = false), live = false, ageMs = 60_000)))
        assertEquals(CarLead("Song", "Desk"), carLeadOf(ConnectOffer.Saved(SavedQueueOffer("s", 1, changedBy = "Desk", title = "Song"))))
        assertNull(carLeadOf(ConnectOffer.Moving(MovingTo().name)))
        assertNull(carLeadOf(ConnectOffer.None))
        OctoStrings.setLocale(OctoLocale.Ru)
        assertEquals("Продолжить: Home PC", carResumeLine("Home PC"))
    }
}
