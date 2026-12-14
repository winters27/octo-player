package app.winters.octo.server

import app.winters.octo.radio.discoveryRowLook
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyAbilities
import app.winters.octo.subsonic.FixIssue
import app.winters.octo.ui.family.AbilityLine
import app.winters.octo.ui.family.abilityLines
import app.winters.octo.ui.family.familyPlanLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The pure rules both apps draw from the server's Outside music mode, each
// under every mode.
class OutsideMusicRulesTest {
    private val saving = listOf(OutsideMusic.StreamAndSave, OutsideMusic.Unreported)
    private val showing = listOf(OutsideMusic.StreamOnly, OutsideMusic.StreamAndSave, OutsideMusic.Unreported)

    @Test
    fun libraryOnlyHoldsWhileTheServerHasSongsFoundOnlineOff() {
        assertTrue(effectiveLibraryOnly(false, OutsideMusic.Off))
        assertTrue(effectiveLibraryOnly(true, OutsideMusic.Off))
        for (mode in showing) {
            assertFalse(effectiveLibraryOnly(false, mode))
            assertTrue(effectiveLibraryOnly(true, mode))
        }
    }

    @Test
    fun songsFoundOnlineLeaveTheQueueOnlyWhenTheServerHasThemOff() {
        val queue = listOf("s:1", "find:a", "s:2", "find:b")
        val off = queueAfterMode(queue, OutsideMusic.Off) { it.startsWith("find:") }
        assertEquals(listOf("s:1", "s:2"), off.kept)
        assertEquals(listOf("find:a", "find:b"), off.left)
        assertEquals(2, off.dropped)
        assertEquals("Songs found online are off on this server, so 2 songs left the queue.", off.notice)
        for (mode in showing) {
            val same = queueAfterMode(queue, mode) { it.startsWith("find:") }
            assertEquals(queue, same.kept)
            assertEquals(0, same.dropped)
            assertNull(same.notice)
        }
        assertEquals("Songs found online are off on this server, so 1 song left the queue.", queueModeNotice(1))
        assertNull(queueModeNotice(0))
        assertFalse(keepsInQueue(isFind = true, mode = OutsideMusic.Off))
        assertTrue(keepsInQueue(isFind = false, mode = OutsideMusic.Off))
        assertTrue(keepsInQueue(isFind = true, mode = OutsideMusic.StreamOnly))
    }

    @Test
    fun onlyAnAccountWhoseAddsDownloadGetsAlbumAdds() {
        assertTrue(albumAddShown(OutsideAdd.Download))
        assertFalse(albumAddShown(OutsideAdd.Save))
        assertFalse(albumAddShown(OutsideAdd.None))
    }

    @Test
    fun importsFetchOnlyWhileTheServerSaves() {
        for (mode in saving) {
            assertTrue(importGetMissingShown(mode))
            assertTrue(importRetryShown(mode))
            assertNull(importMissingNote(mode))
        }
        assertFalse(importGetMissingShown(OutsideMusic.StreamOnly))
        assertFalse(importRetryShown(OutsideMusic.StreamOnly))
        assertEquals("This server doesn't save songs found online, so missing songs play from the internet.", importMissingNote(OutsideMusic.StreamOnly))
        assertFalse(importGetMissingShown(OutsideMusic.Off))
        assertFalse(importRetryShown(OutsideMusic.Off))
        assertEquals("Songs found online are off on this server.", importMissingNote(OutsideMusic.Off))
    }

    @Test
    fun myPlanSaysWhatTheServerDoesWithSongsFoundOnline() {
        val can = FamilyAbilities(addToLibrary = AddToLibrary.Request)
        val usual = abilityLines(can)
        assertEquals(usual, familyPlanLines(can, OutsideMusic.StreamAndSave))
        assertEquals(usual, familyPlanLines(can, OutsideMusic.Unreported))
        val streamOnly = familyPlanLines(can, OutsideMusic.StreamOnly)
        assertEquals(AbilityLine("Songs you save play from the internet. This server doesn't keep copies."), streamOnly.first())
        assertEquals(usual.drop(4), streamOnly.drop(1))
        assertFalse(streamOnly.any { it.text.startsWith("Copies in") || it.text.contains("approv") || it.text.contains("a week") || it.text.contains("limit on requests") })
        assertEquals(AbilityLine("Songs found online are off on this server."), familyPlanLines(can, OutsideMusic.Off).first())
        val saveOnly = FamilyAbilities(addToLibrary = AddToLibrary.SaveOnly)
        assertEquals(abilityLines(saveOnly).drop(1), familyPlanLines(saveOnly, OutsideMusic.StreamOnly).drop(1))
    }

    @Test
    fun myPlanDropsApprovingRequestsWhileNothingIsSaved() {
        val can = FamilyAbilities(approveRequests = true)
        val approves = AbilityLine("Approves the family's requests")
        assertTrue(approves in familyPlanLines(can, OutsideMusic.StreamAndSave))
        assertTrue(approves in familyPlanLines(can, OutsideMusic.Unreported))
        assertFalse(approves in familyPlanLines(can, OutsideMusic.StreamOnly))
        assertFalse(approves in familyPlanLines(can, OutsideMusic.Off))
    }

    @Test
    fun settingsSongsFoundOnlineGroupFollowsTheServer() {
        assertEquals(FoundOnlineGroup(showsSwitch = false, note = "Songs found online are off on this server."), librarySongsFoundOnlineGroup(OutsideMusic.Off))
        assertEquals(
            FoundOnlineGroup(showsSwitch = true, note = "This server plays songs found online but doesn't save them."),
            librarySongsFoundOnlineGroup(OutsideMusic.StreamOnly),
        )
        for (mode in saving) assertEquals(FoundOnlineGroup(showsSwitch = true, note = null), librarySongsFoundOnlineGroup(mode))
    }

    @Test
    fun aHeldDiscoverySliderNamesWhatHoldsIt() {
        assertEquals(DiscoveryLock.Server, discoveryHelperCause(OutsideMusic.Off, choice = false))
        assertEquals(DiscoveryLock.Server, discoveryHelperCause(OutsideMusic.Off, choice = true))
        assertEquals(DiscoveryLock.Setting, discoveryHelperCause(OutsideMusic.StreamOnly, choice = true))
        assertNull(discoveryHelperCause(OutsideMusic.StreamAndSave, choice = false))
        val off = discoveryRowLook(60, libraryOnly = false, mode = OutsideMusic.Off, where = "Library settings")
        assertFalse(off.choosable)
        assertEquals("0% (Library)", off.value)
        assertEquals("Songs found online are off on this server.", off.helper)
        assertTrue(discoveryRowLook(60, libraryOnly = false, mode = OutsideMusic.StreamOnly, where = "Library settings").choosable)
    }

    @Test
    fun everyAddRoutesByWhatItDoes() {
        assertEquals(OutsideRoute.AskDownload, outsideRoute(OutsideAdd.Download))
        assertEquals(OutsideRoute.ToggleSave, outsideRoute(OutsideAdd.Save))
        assertEquals(OutsideRoute.Refuse, outsideRoute(OutsideAdd.None))
        assertTrue(mayDownloadOutside(OutsideAdd.Download))
        assertFalse(mayDownloadOutside(OutsideAdd.Save))
        assertFalse(mayDownloadOutside(OutsideAdd.None))
    }

    @Test
    fun aRefusalSaysWhyInTheServersWords() {
        assertEquals("This server plays songs found online but doesn't save them.", refusalNote(OutsideMusic.StreamOnly, OutsideAdd.None))
        assertEquals(STREAM_ONLY_SAVE_NOTE, refusalNote(OutsideMusic.StreamOnly, OutsideAdd.Save))
        assertTrue(STREAM_ONLY_SAVE_NOTE.contains("Saved"))
        assertEquals("Songs found online are off on this server.", refusalNote(OutsideMusic.Off, OutsideAdd.None))
        assertEquals(FAMILY_SAVES_NOTE, refusalNote(OutsideMusic.StreamAndSave, OutsideAdd.Save))
        assertEquals(FAMILY_SAVES_NOTE, refusalNote(OutsideMusic.Unreported, OutsideAdd.Save))
    }

    @Test
    fun aReadThatListsNothingKeepsTheExtensionsReadBefore() {
        assertEquals(setOf("octoOutsideMusic:2"), keepExtensions(setOf("octoOutsideMusic:2"), emptySet()))
        assertEquals(setOf("octoOutsideMusic:1"), keepExtensions(setOf("octoOutsideMusic:2"), setOf("octoOutsideMusic:1")))
        assertEquals(emptyList<String>(), keepExtensions(emptyList<String>(), emptyList()))
    }

    @Test
    fun comingBackReadsTheServerAtMostOnceAMinute() {
        val start = 1_000_000_000L
        val reads = ReturnReads()
        assertTrue(reads.due(start))
        assertTrue("a check alone never counts as a read", reads.due(start))
        reads.sent(start)
        assertFalse(reads.due(start + 59_000))
        assertTrue(reads.due(start + 60_000))
    }

    @Test
    fun whatTheServerOffersFollowsTheMode() {
        val saves = "Offers synced lyrics and adding songs you find online to your library."
        assertEquals(saves, serverOffers(lyrics = true, adds = true, mode = OutsideMusic.StreamAndSave))
        assertEquals(saves, serverOffers(lyrics = true, adds = true, mode = OutsideMusic.Unreported))
        assertEquals(
            "Offers synced lyrics. Plays songs found online. This server doesn't save them.",
            serverOffers(lyrics = true, adds = true, mode = OutsideMusic.StreamOnly),
        )
        assertEquals("Plays songs found online. This server doesn't save them.", serverOffers(lyrics = false, adds = true, mode = OutsideMusic.StreamOnly))
        assertEquals("Songs found online are off on this server.", serverOffers(lyrics = false, adds = true, mode = OutsideMusic.Off))
        assertNull(serverOffers(lyrics = false, adds = false, mode = OutsideMusic.StreamAndSave))
    }

    @Test
    fun aSongFoundOnlineIsCachedOnlyWhileTheServerSavesThem() {
        assertTrue(cachesFoundSongs(OutsideMusic.StreamAndSave))
        assertTrue(cachesFoundSongs(OutsideMusic.Unreported))
        assertFalse(cachesFoundSongs(OutsideMusic.StreamOnly))
        assertFalse(cachesFoundSongs(OutsideMusic.Off))
    }

    @Test
    fun fixThisSongKeepsOnlyTheDetailsWhileNothingIsSaved() {
        assertEquals(FixIssue.entries, songFixIssues(savesOutside = true))
        assertEquals(listOf(FixIssue.Metadata), songFixIssues(savesOutside = false))
        val order = listOf(FixIssue.Instrumental, FixIssue.Metadata, FixIssue.WrongVersion)
        assertEquals(order, songFixIssues(savesOutside = true, all = order))
        assertEquals(listOf(FixIssue.Metadata), songFixIssues(savesOutside = false, all = order))
    }

    @Test
    fun familyEmptyListsSayWhy() {
        assertEquals("Songs and albums found online that you save show here.", familySavedEmptyLine(OutsideMusic.StreamOnly))
        assertEquals("Saved songs found online are hidden while outside music is off.", familySavedEmptyLine(OutsideMusic.Off))
        assertTrue(familyRequestsEmptyLine(OutsideMusic.StreamAndSave).startsWith("No requests yet."))
        assertEquals("This server plays songs found online but doesn't save them.", familyRequestsEmptyLine(OutsideMusic.StreamOnly))
        assertEquals("Songs found online are off on this server.", familyRequestsEmptyLine(OutsideMusic.Off))
    }

    @Test
    fun searchHintSaysWhatAnAddDoes() {
        assertEquals("Tap + to add a song to your library.", searchAddHint(OutsideAdd.Download))
        assertEquals("Tap the heart to save a song.", searchAddHint(OutsideAdd.Save))
        assertNull(searchAddHint(OutsideAdd.None))
    }

    @Test
    fun emptyServerDownloadsSayWhyUnderEveryMode() {
        for (mode in saving) assertEquals("Nothing downloading. Songs you add show here, with every step on the way.", downloadsEmptyLine(mode))
        assertEquals("This server plays songs found online but doesn't save them.", downloadsEmptyLine(OutsideMusic.StreamOnly))
        assertEquals("Songs found online are off on this server.", downloadsEmptyLine(OutsideMusic.Off))
    }

    @Test
    fun serverDownloadsShowWhileTheServerSavesOrHasRows() {
        for (mode in saving) assertTrue(serverDownloadsShown(supported = true, mode = mode, hasRows = false))
        assertFalse(serverDownloadsShown(supported = true, mode = OutsideMusic.StreamOnly, hasRows = false))
        assertTrue(serverDownloadsShown(supported = true, mode = OutsideMusic.StreamOnly, hasRows = true))
        assertFalse(serverDownloadsShown(supported = true, mode = OutsideMusic.Off, hasRows = false))
        assertFalse(serverDownloadsShown(supported = false, mode = OutsideMusic.StreamAndSave, hasRows = true))
    }
}
