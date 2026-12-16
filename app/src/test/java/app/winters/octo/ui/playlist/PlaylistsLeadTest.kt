package app.winters.octo.ui.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistsLeadTest {
    // The lines that led the list are now one plus on the header.
    @Test
    fun thePlusMakesAPlaylistAFolderALiveListOrImportsOne() {
        assertEquals(listOf("New playlist", "New folder", "New live list", "Import a playlist file"), PlaylistsAdd.entries.map { it.label })
        assertEquals("M3U or M3U8", PlaylistsAdd.Import.detail)
    }

    @Test
    fun likedSongsIsNotOnThePlaylistsPage() {
        // Hearted songs live on the Favorites page, so the plus has no
        // Liked songs line of its own.
        assertFalse(PlaylistsAdd.entries.any { "liked" in it.label.lowercase() })
    }

    @Test
    fun theListHeaderSaysItsSizeLengthAndMore() {
        assertEquals(listOf("12 songs", "45 min", "3 of 12 downloaded"), listHeaderFacts(12, 45 * 60_000L, listOf("3 of 12 downloaded")))
        // An empty list has no length to give.
        assertEquals(listOf("0 songs"), listHeaderFacts(0, 0, emptyList()))
        // Before the count is known, only what else the page says shows.
        assertEquals(listOf("With “live”"), listHeaderFacts(null, 0, listOf("With “live”")))
    }

    @Test
    fun keepDownloadedSaysHowFarItHasGotUntilItIsDone() {
        assertEquals("3 of 12 on this phone", keepingNote(KeepCounts(serverOnly = 12, done = 3)))
        assertEquals(null, keepingNote(KeepCounts(serverOnly = 12, done = 12)))
        assertEquals(null, keepingNote(KeepCounts(serverOnly = 0, done = 0)))
        assertEquals("All 12 on this phone", keepDetail(checked = true, counts = KeepCounts(serverOnly = 12, done = 12)))
    }

    @Test
    fun anOffKeepSwitchSaysWhatItDoesAndWhatIsAlreadyThere() {
        assertEquals(
            "Download the songs only on your server, and keep them in step",
            keepDetail(checked = false, counts = KeepCounts(serverOnly = 12, done = 0)),
        )
        assertEquals(
            "4 of 12 already on this phone. Turn on to download the rest and keep them in step",
            keepDetail(checked = false, counts = KeepCounts(serverOnly = 12, done = 4)),
        )
        assertEquals(
            "2 of 14 already on this phone. Turn on to download the rest and keep them in step",
            keepDetail(checked = false, counts = KeepCounts(serverOnly = 12, done = 0, total = 14)),
        )
        assertEquals(
            "All 12 already on this phone. Turn on to keep them here",
            keepDetail(checked = false, counts = KeepCounts(serverOnly = 12, done = 12)),
        )
        assertEquals(
            "Its 1 song is already on this phone. Turn on to keep it here",
            keepDetail(checked = false, counts = KeepCounts(serverOnly = 1, done = 1)),
        )
    }

    @Test
    fun songsThatCouldNotDownloadAreSaidAndNeverLeftAsProgress() {
        val stuck = KeepCounts(serverOnly = 40, done = 38, failed = 2)
        assertEquals("38 of 40 on this phone. 2 couldn't download", keepingNote(stuck))
        assertEquals("38 of 40 on this phone. 2 couldn't download", keepDetail(checked = true, counts = stuck))
        assertEquals(0, stuck.onTheirWay)
        assertEquals("Try 2 songs again", keepRetryLabel(stuck))
        assertEquals("Try 1 song again", keepRetryLabel(KeepCounts(serverOnly = 3, done = 2, failed = 1)))
        assertEquals(null, keepRetryLabel(KeepCounts(serverOnly = 3, done = 3)))
    }

    @Test
    fun aKeptListWithOneSongOrNoneSaysSoInWords() {
        assertEquals("Its 1 song is on this phone", keptSummary(KeepCounts(serverOnly = 1, done = 1)))
        assertEquals("No songs yet", keptSummary(KeepCounts(serverOnly = 0, done = 0, total = 0)))
    }

    @Test
    fun downloadIsOfferedOnlyWhileSomethingIsLeftAndTheListIsNotKept() {
        assertFalse(offersDownload(kept = false, counts = KeepCounts(serverOnly = 12, done = 12)))
        assertFalse(offersDownload(kept = true, counts = KeepCounts(serverOnly = 12, done = 3)))
        assertFalse(offersDownload(kept = false, counts = null))
        assertTrue(offersDownload(kept = false, counts = KeepCounts(serverOnly = 12, done = 3)))
        assertTrue(offersDownload(kept = false, counts = KeepCounts(serverOnly = 12, done = 11, failed = 1)))
    }
}
