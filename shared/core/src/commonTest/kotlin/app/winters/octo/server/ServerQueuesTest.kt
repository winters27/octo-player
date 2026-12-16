// The saved queue as every app judges it: offered on the server's clock alone and for a week at
// most, standing for listening only when no place of another install stands for it, named by a
// device and never by an app, and a save owed after a failure sent, skipped or dropped.
package app.winters.octo.server

import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerQueuesTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_800_000_000_000L

    private fun saved(changedAt: Long?, by: String? = "Home PC", ids: List<String> = listOf("s1", "s2"), index: Int = 0) =
        RemoteQueue(ids.map { Song(it) }, index, 30_000, changedAt, by)

    private fun place(base: String, trackId: String, playedAt: Long) =
        ConnectPlace(baseDeviceId = base, name = base, playedAtServerMs = playedAt, current = ConnectNowPlaying(trackId = trackId))

    @Test
    fun aSavedQueueIsOfferedForAWeekAndNoLonger() {
        assertTrue(shouldOfferSavedQueue(saved(now - 6 * day), ownStamp = null, answeredUpTo = 0, serverNowMs = now))
        assertTrue(shouldOfferSavedQueue(saved(now - 7 * day), ownStamp = null, answeredUpTo = 0, serverNowMs = now))
        assertFalse(shouldOfferSavedQueue(saved(now - 7 * day - 1), ownStamp = null, answeredUpTo = 0, serverNowMs = now))
    }

    @Test
    fun clockSkewDoesNotHideOffer() {
        val changed = now - 60_000
        assertTrue(
            "a later save is judged against this device's own save on the server's clock",
            shouldOfferSavedQueue(saved(changed), ownStamp = changed - 1_000, answeredUpTo = 0, serverNowMs = now),
        )
        assertFalse("its own save is never offered", shouldOfferSavedQueue(saved(changed), ownStamp = changed, answeredUpTo = 0, serverNowMs = now))
        assertFalse("an answered offer stays answered", shouldOfferSavedQueue(saved(changed), ownStamp = null, answeredUpTo = changed, serverNowMs = now))
        assertFalse(shouldOfferSavedQueue(saved(null), ownStamp = null, answeredUpTo = 0, serverNowMs = now))
        assertFalse(shouldOfferSavedQueue(saved(changed, ids = emptyList()), ownStamp = null, answeredUpTo = 0, serverNowMs = now))
    }

    @Test
    fun resumeSourceNameNeverReturnsAClientName() {
        val browser = ConnectDevice("web", "Chrome on Windows", current = ConnectNowPlaying(trackId = "s7"))
        assertEquals("Chrome on Windows", resumeSourceName("s7", "OctoWeb", listOf(browser)))
        assertEquals("Old phone", resumeSourceName("s8", "Old phone", listOf(browser)))
        assertNull(resumeSourceName("s8", "OctoWeb", listOf(browser)))
        assertNull(resumeSourceName("s8", "Octo", emptyList()))
        assertNull(resumeSourceName(null, "octo", emptyList()))
        assertNull(resumeSourceName("s8", null, emptyList()))
        assertNull(resumeSourceName("s8", "  ", emptyList()))
    }

    @Test
    fun aSavedQueueStandsAloneOnlyWhenNoPlaceStandsForIt() {
        val pc = place("x_pc", "s1", now - 3_600_000)
        assertTrue("no other install has a place", savedQueueStandsAlone("s1", now, emptyList()))
        assertFalse("its song is the song a place has", savedQueueStandsAlone("s1", now, listOf(pc)))
        assertFalse("saved within a minute of a place's last play", savedQueueStandsAlone("s5", now - 3_600_000 + 60_000, listOf(pc)))
        assertTrue("saved over a minute after every place's last play", savedQueueStandsAlone("s5", now - 3_600_000 + 60_001, listOf(pc)))
        assertFalse(
            "judged against the newest other place",
            savedQueueStandsAlone("s5", now - 3_000_000, listOf(pc, place("x_tab", "s9", now - 2_990_000))),
        )
    }

    @Test
    fun anOwedSaveIsSentSkippedWhenTheServersIsNewerAndDroppedAfterAnHour() {
        val owed = now - 10_000
        assertEquals("the retry happens", OwedSaveStep.Send, owedSaveStep(owed, now, serverChangedMs = now - 50_000, ownStampMs = now - 50_000))
        assertEquals(OwedSaveStep.Send, owedSaveStep(owed, now, serverChangedMs = null, ownStampMs = null))
        assertEquals(
            "another device saved after this one's last save",
            OwedSaveStep.Skip,
            owedSaveStep(owed, now, serverChangedMs = now - 5_000, ownStampMs = now - 50_000),
        )
        assertEquals(OwedSaveStep.Send, owedSaveStep(now - OWED_SAVE_MAX_AGE_MS, now, null, null))
        assertEquals(OwedSaveStep.Drop, owedSaveStep(now - OWED_SAVE_MAX_AGE_MS - 1, now, null, null))
    }

    @Test
    fun anOwedSaveIsSentWhenTheServerHoldsThisDevicesOwnLastSave() {
        val owed = now - 10_000
        assertEquals(
            "the server's queue is this device's own last save, whatever its time",
            OwedSaveStep.Send,
            owedSaveStep(owed, now, serverChangedMs = now - 5_000, ownStampMs = null, ownByContent = true),
        )
        assertEquals(OwedSaveStep.Drop, owedSaveStep(now - OWED_SAVE_MAX_AGE_MS - 1, now, now - 5_000, null, ownByContent = true))
    }

    @Test
    fun anOwedSaveIsJudgedAgainstTheOwedTimeInServerTime() {
        val owed = now - 10_000
        assertEquals(
            "a save elsewhere before the owed change is older than it",
            OwedSaveStep.Send,
            owedSaveStep(owed, now, serverChangedMs = now - 20_000, ownStampMs = now - 50_000, owedAtServerMs = owed),
        )
        assertEquals(
            "a save elsewhere after the owed change is newer",
            OwedSaveStep.Skip,
            owedSaveStep(owed, now, serverChangedMs = now - 5_000, ownStampMs = now - 1_000, owedAtServerMs = owed),
        )
    }

    @Test
    fun aSaveIsKnownAsThisDevicesOwnByItsSongsAndPlaceWhenTheServerGivesNoTime() {
        assertTrue(isOwnSaveByContent(saved(null, ids = listOf("a", "b"), index = 1), listOf("a", "b"), 1))
        assertFalse(isOwnSaveByContent(saved(null, ids = listOf("a", "b"), index = 0), listOf("a", "b"), 1))
        assertFalse(isOwnSaveByContent(saved(null, ids = listOf("a", "c"), index = 1), listOf("a", "b"), 1))
        assertFalse(isOwnSaveByContent(null, listOf("a"), 0))
        assertEquals(15_000L, FLOOR_SAVE_COMPUTER_MS)
        assertEquals(60_000L, FLOOR_SAVE_PHONE_MS)
    }
}
