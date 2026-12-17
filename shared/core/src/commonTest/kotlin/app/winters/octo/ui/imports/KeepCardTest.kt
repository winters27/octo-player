package app.winters.octo.ui.imports

import app.winters.octo.server.OutsideMusic
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyAbilities
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.ImportApproval
import app.winters.octo.subsonic.ImportListSummary
import app.winters.octo.subsonic.ImportOverview
import app.winters.octo.subsonic.ImportTotals
import app.winters.octo.subsonic.ImportTrack
import app.winters.octo.subsonic.KEEP_IN_SHARED_LIBRARY
import app.winters.octo.subsonic.ServerWords
import app.winters.octo.subsonic.TrickleStatus
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Play now, keep later: the Keep copies here card decided from the server's totals in the order
// the Family web page decides it, the approval notice, the result card, the clean-songs note, and
// what a song row offers.
class KeepCardTest {
    private val member = FamilyMe(username = "alex", managed = true, ownerName = "Sam")
    private val kid = member.copy(abilities = FamilyAbilities(cleanOnly = true))
    private val lists = listOf(ImportListSummary(id = "l1", total = 10, have = 4, missing = 6, streamWithoutDownloading = true, getMissing = false))

    private fun overview(
        totals: ImportTotals?,
        perHour: Int = 20,
        state: String = "idle",
        approval: ImportApproval? = null,
        list: List<ImportListSummary> = lists,
    ) = ImportOverview(lists = list, trickle = TrickleStatus(state = state, perHour = perHour), approval = approval, totals = totals)

    private val own = ImportTotals(onServer = 60, keepable = 40, etaHoursIfAll = 2, spaceUsedBytes = 5_400_000_000, spaceLimitBytes = 10_000_000_000, roomFor = 900)

    @Test
    fun readyInOwnSpaceSaysTheRoomAndTheTime() {
        val card = keepCard(overview(own), OutsideMusic.StreamAndSave, member)
        assertTrue(card is KeepCard.Ready)
        assertEquals(
            "They go into your space (5.4 GB of 10 GB used), which has room for about 900 more. Octo stops when it’s full. " +
                "Octo keeps up to 20 an hour, so this takes at least 2 hours. You can listen meanwhile.",
            card!!.line(),
        )
        assertEquals("Keep all 40", (card as KeepCard.Ready).keepAllLabel())
    }

    @Test
    fun readyInTheSharedLibraryOrWithNoLimit() {
        val shared = keepCard(overview(own.copy(destination = KEEP_IN_SHARED_LIBRARY, etaHoursIfAll = null)), OutsideMusic.StreamAndSave, member)
        assertEquals("They go into the family library, so everyone in the family can play them.", shared!!.line())
        val open = keepCard(overview(own.copy(spaceLimitBytes = 0, roomFor = null, etaHoursIfAll = 60)), OutsideMusic.StreamAndSave, member)
        assertEquals("They go into your space. Octo keeps up to 20 an hour, so this takes at least 3 days. You can listen meanwhile.", open!!.line())
    }

    @Test
    fun anApproverIsAskedFirst_ThenTheDayItWasAskedShows() {
        val asking = keepCard(overview(own, approval = ImportApproval(needed = true, by = "Sam")), OutsideMusic.StreamAndSave, member)
        assertEquals(KeepCard.Approval("Sam"), asking)
        assertEquals("Sam approves keeping copies first. Ask, and Octo starts as soon as they say yes.", asking!!.line())
        assertEquals("Ask Sam", (asking as KeepCard.Approval).askLabel())
        val nameless = keepCard(overview(own, approval = ImportApproval(needed = true, by = " ")), OutsideMusic.StreamAndSave, member)
        assertEquals("The owner approves keeping copies first. Ask, and Octo starts as soon as they say yes.", nameless!!.line())
        val asked = keepCard(overview(own, approval = ImportApproval(needed = true, by = "Sam", askedUtc = "2026-12-14T10:00:00Z")), OutsideMusic.StreamAndSave, member)
        assertEquals("Asked Sam on December 14, 2026. Octo starts once they say yes.", asked!!.line(ZoneOffset.UTC))
    }

    @Test
    fun keepingShowsWhatIsLeftAndHowLong() {
        val saving = overview(own.copy(saving = 12, etaHoursLeft = 50), state = "running")
        val card = keepCard(saving, OutsideMusic.StreamAndSave, member) as KeepCard.Progress
        assertEquals("12 still to keep · at least 3 days left", card.line())
        assertNull(card.statusWords())
        val paused = keepCard(overview(own.copy(saving = 12, etaHoursLeft = 50), state = "paused"), OutsideMusic.StreamAndSave, member) as KeepCard.Progress
        assertEquals("12 still to keep", paused.line())
        assertEquals("Paused", paused.statusWords())
    }

    @Test
    fun aFullSpaceNamesWhoToAsk() {
        val full = keepCard(overview(own.copy(spaceUsedBytes = 10_000_000_000)), OutsideMusic.StreamAndSave, member)
        assertEquals("Your space is full (10 GB of 10 GB). Ask Sam for more room.", full!!.line())
    }

    @Test
    fun nothingLeftToKeepIsDone_OnlyWhenAListKeeps() {
        val done = overview(ImportTotals(onServer = 58, noCopy = 2), list = listOf(ImportListSummary(id = "l1", getMissing = true)))
        assertEquals("Done: 58 on this server, 2 with no copy found.", keepCard(done, OutsideMusic.StreamAndSave, member)!!.line())
        assertNull(keepCard(overview(ImportTotals(onServer = 58)), OutsideMusic.StreamAndSave, member))
        assertNull(keepCard(overview(null), OutsideMusic.StreamAndSave, member))
    }

    @Test
    fun theServersSettingsDecideWhetherKeepingIsOffered() {
        assertEquals("Songs found online are off on this server.", keepCard(overview(own), OutsideMusic.Off, member)!!.line())
        assertEquals("This server plays songs from the web and doesn’t keep copies.", keepCard(overview(own), OutsideMusic.StreamOnly, member)!!.line())
        assertNull(keepCard(overview(own), OutsideMusic.StreamOnly, kid))
        assertEquals(
            "Keeping copies is off on this server, so songs play from the web only. Ask Sam to turn it on.",
            keepCard(overview(own, perHour = 0), OutsideMusic.StreamAndSave, member)!!.line(),
        )
        assertEquals(
            "Keeping copies is off on this server. Ask Sam to turn it on.",
            keepCard(overview(own, perHour = 0), OutsideMusic.StreamAndSave, kid)!!.line(),
        )
        assertNull(keepCard(overview(own), OutsideMusic.StreamAndSave, member.copy(abilities = FamilyAbilities(addToLibrary = AddToLibrary.SaveOnly))))
    }

    @Test
    fun aCleanSongsAccountIsToldWhyTheWebDoesNotPlay() {
        assertEquals(
            "Songs from the web can’t be checked for clean words, so they don’t play on accounts set to clean songs only.",
            kidNote(kid, OutsideMusic.StreamAndSave),
        )
        assertNull(kidNote(kid, OutsideMusic.Off))
        assertNull(kidNote(member, OutsideMusic.StreamAndSave))
    }

    @Test
    fun theNoticeAfterASendSaysWhoApproves() {
        val waiting = overview(own, approval = ImportApproval(needed = true, by = "Sam"))
        assertEquals("Your lists are in and play from the web now. Sam approves keeping copies.", approvalNotice(waiting, OutsideMusic.StreamAndSave, member))
        assertEquals("Your lists are in. Sam approves keeping copies.", approvalNotice(waiting, OutsideMusic.StreamAndSave, kid))
        assertNull(approvalNotice(overview(own), OutsideMusic.StreamAndSave, member))
    }

    @Test
    fun theResultCardCountsWhatIsHereAndWhatPlaysFromTheWeb() {
        val sent = ImportStep.Sent(ServerWords("Read 1 list."), listOf("l1"))
        val card = resultCard(sent, overview(own), OutsideMusic.StreamAndSave, member)!!
        assertEquals("Your 10 songs are in", card.title)
        assertEquals("4 are on this server. The other 6 play from the web when you press play, at lower quality, until a copy is kept.", card.line)
        assertEquals("4 of 10 on this server · 6 not here yet", resultCard(sent, overview(own), OutsideMusic.StreamAndSave, kid)!!.line)
        assertNull(resultCard(ImportStep.Sent(ServerWords("x"), listOf("other")), overview(own), OutsideMusic.StreamAndSave, member))
    }

    @Test
    fun theTimeLeftReadsInHoursThenDays() {
        assertEquals("1 hour", etaWords(0))
        assertEquals("47 hours", etaWords(47))
        assertEquals("2 days", etaWords(48))
        assertEquals("3 days", etaWords(49))
    }

    @Test
    fun aRowPlaysWhenItsSongIsHereOrItsListPlaysFromTheWeb() {
        val list = lists.single()
        val web = ImportTrack(key = "s:1", state = "missing", songId = "ext-1")
        assertTrue(web.playable(list, member, OutsideMusic.StreamAndSave))
        assertFalse(web.playable(list, kid, OutsideMusic.StreamAndSave))
        assertFalse(web.playable(list.copy(streamWithoutDownloading = false), member, OutsideMusic.StreamAndSave))
        assertFalse(ImportTrack(key = "s:2", state = "missing").playable(list, member, OutsideMusic.StreamAndSave))
        assertEquals("Keep a copy", rowKeepLabel(member.copy(abilities = FamilyAbilities(addToLibrary = AddToLibrary.Direct)), OutsideMusic.StreamAndSave, null))
        assertEquals("Ask Sam for a copy", rowKeepLabel(member.copy(abilities = FamilyAbilities(addToLibrary = AddToLibrary.Request)), OutsideMusic.StreamAndSave, "Sam"))
        assertNull(rowKeepLabel(member.copy(abilities = FamilyAbilities(addToLibrary = AddToLibrary.SaveOnly)), OutsideMusic.StreamAndSave, "Sam"))
    }
}
