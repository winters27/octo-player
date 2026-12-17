// The strip's words for each offer, in English and Russian: playing elsewhere with Move here and
// Control, paused or last played there with its age and place, a lost device with Play here from
// its place (and without one when it kept none), a move under way, the saved queue by its device
// or by none, and the Devices pill's lit words from the facts.
package app.winters.octo.connect

import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferWordsTest {
    private val en = OctoStrings.forLocale(OctoLocale.En)
    private val ru = OctoStrings.forLocale(OctoLocale.Ru)

    private val pc = ConnectPlace(
        baseDeviceId = "pc",
        deviceId = "pc-1",
        name = "Desk PC",
        platform = "desktop",
        live = true,
        playing = true,
        session = 5,
        positionMs = 95_000,
        current = ConnectNowPlaying(trackId = "t1", title = "Night Bus", artist = "Juno"),
    )

    @Test
    fun aMoveTooSlowToStartSaysSo() {
        assertEquals(
            "Desk PC took too long to start, so the music stayed where it was.",
            ConnectWords.moveFailed(en, app.winters.octo.subsonic.ConnectErrorCode.TARGET_SLOW, "Desk PC", "Pixel"),
        )
    }

    @Test
    fun playingElsewhereOffersMoveHereAndControl() {
        val words = OfferWords.of(en, ConnectOffer.Playing(pc), "Device")!!
        assertEquals("Playing on Desk PC", words.title)
        assertEquals("Night Bus · Juno", words.detail)
        assertEquals("Move playback here", words.action)
        assertEquals("Control", words.second)
        assertEquals("Играет: Desk PC", OfferWords.of(ru, ConnectOffer.Playing(pc), "Device")!!.title)
    }

    @Test
    fun resumeSaysWhereWhenAndFromWhatPlace() {
        val stopped = OfferWords.of(en, ConnectOffer.Resume(pc.copy(live = false, playing = false), live = false, ageMs = 5 * 60_000), "Device")!!
        assertEquals("Last played on Desk PC · 5 min ago", stopped.title)
        assertEquals("Night Bus · 1:35 in", stopped.detail)
        assertEquals("Resume", stopped.action)
        val paused = OfferWords.of(en, ConnectOffer.Resume(pc.copy(playing = false), live = true, ageMs = null), "Device")!!
        assertEquals("Paused on Desk PC", paused.title)
        assertEquals("Недавнее прослушивание: Desk PC · 5 мин назад", OfferWords.of(ru, ConnectOffer.Resume(pc.copy(live = false), live = false, ageMs = 5 * 60_000), "Device")!!.title)
    }

    @Test
    fun aLostDevicePlaysHereFromItsPlaceOnlyWhenItKeptOne() {
        val kept = RemoteChange.Lost("pc", "pc-1", "Desk PC", "t1", "Night Bus", 95_000)
        val words = OfferWords.of(en, ConnectOffer.Lost(kept), "Device")!!
        assertEquals("Desk PC went offline", words.title)
        assertEquals("Play here from 1:35", words.action)
        val none = OfferWords.of(en, ConnectOffer.Lost(RemoteChange.Lost(null, "pc-1", "Desk PC", null, null, null)), "Device")!!
        assertNull(none.action)
        assertNull(none.detail)
    }

    @Test
    fun movesAndTheSavedQueue() {
        assertEquals("Moving playback here...", OfferWords.of(en, ConnectOffer.Moving(null), "Device")!!.title)
        assertNull(OfferWords.of(en, ConnectOffer.Moving("Desk PC"), "Device")!!.action)
        val saved = SavedQueueOffer("t1", 1_000, changedBy = null, title = "Night Bus", artist = "Juno")
        assertEquals("Last played on another device", OfferWords.of(en, ConnectOffer.Saved(saved), "Device")!!.title)
        assertEquals("Last played on Desk PC", OfferWords.of(en, ConnectOffer.Saved(saved.copy(changedBy = "Desk PC")), "Device")!!.title)
        assertNull(OfferWords.of(en, ConnectOffer.None, "Device"))
    }

    @Test
    fun startingWordsShowAfter3s() {
        assertEquals("Moving playback here...", OfferWords.of(en, ConnectOffer.Moving(null, slow = false), "Device")!!.title)
        assertEquals("Still starting here...", OfferWords.of(en, ConnectOffer.Moving(null, slow = true), "Device")!!.title)
        assertEquals("Still starting on Desk PC...", OfferWords.of(en, ConnectOffer.Moving("Desk PC", slow = true), "Device")!!.title)
        assertEquals("Еще идет запуск здесь...", OfferWords.of(ru, ConnectOffer.Moving(null, slow = true), "Device")!!.title)
        assertEquals("Еще идет запуск на устройстве «Desk PC»...", OfferWords.of(ru, ConnectOffer.Moving("Desk PC", slow = true), "Device")!!.title)
    }

    @Test
    fun aMoveHereOffersCancelAndAMoveThereDoesNot() {
        assertEquals("Cancel", OfferWords.of(en, ConnectOffer.Moving(null), "Device")!!.action)
        assertNull(OfferWords.of(en, ConnectOffer.Moving("Desk PC"), "Device")!!.action)
    }

    @Test
    fun aMoveHereTooSlowNeverNamesADeviceAndAChosenChangeSaysNothing() {
        assertEquals(
            "This device took too long to start, so the music stayed where it was.",
            ConnectWords.moveFailed(en, app.winters.octo.subsonic.ConnectErrorCode.TARGET_SLOW, "Pixel", "Desk PC", here = true),
        )
        assertEquals(
            "This device took too long to start, so the music stayed where it was.",
            ConnectWords.notice(en, OfferNotice(app.winters.octo.subsonic.ConnectErrorCode.TARGET_SLOW, null), "Desk PC"),
        )
        assertEquals("Song can't play", ConnectWords.notice(en, OfferNotice("not_playable", null, "Song can't play"), "Desk PC"))
        assertTrue(ConnectWords.quiet(app.winters.octo.subsonic.ConnectErrorCode.SUPERSEDED))
        assertTrue(ConnectWords.quiet(app.winters.octo.subsonic.ConnectErrorCode.CHANGED))
        assertFalse(ConnectWords.quiet(app.winters.octo.subsonic.ConnectErrorCode.TARGET_SLOW))
    }

    @Test
    fun aMoveThatCannotPlaySaysThePlayersWordsAndASlowTargetIsNamed() {
        val notPlayable = app.winters.octo.subsonic.ConnectErrorCode.NOT_PLAYABLE
        assertEquals("This song can't play", ConnectWords.moveFailed(en, notPlayable, "Desk PC", "Pixel", message = "This song can't play"))
        assertEquals("Playback couldn't move to Desk PC.", ConnectWords.moveFailed(en, notPlayable, "Desk PC", "Pixel", message = " "))
        assertEquals(
            "Desk PC took too long to start, so the music stayed where it was.",
            ConnectWords.moveFailed(en, app.winters.octo.subsonic.ConnectErrorCode.TARGET_SLOW, "Desk PC", "Pixel"),
        )
    }

    @Test
    fun aNoticeWithoutANameOrWordsNamesThisPhone() {
        assertEquals("Playback couldn't move to Pixel.", ConnectWords.notice(en, OfferNotice("failed", null), "Pixel"))
    }

    @Test
    fun thePillIsLitOnlyByFacts() {
        assertEquals(PillWords("Playing on Desk PC", lit = true), OfferWords.pill(en, null, listOf(pc), "me", "pc-1", "Device"))
        assertEquals(PillWords("Paused on Desk PC", lit = false), OfferWords.pill(en, null, listOf(pc.copy(playing = false)), "me", "pc-1", "Device"))
        assertNull("paused and not the active device says nothing", OfferWords.pill(en, null, listOf(pc.copy(playing = false)), "me", "me-1", "Device"))
        assertEquals(PillWords("Moving playback to Desk PC...", lit = true), OfferWords.pill(en, "Desk PC", null, "me", null, "Device"))
        assertNull("this install is never another device", OfferWords.pill(en, null, listOf(pc), "pc", "pc-1", "Device"))
    }
}
