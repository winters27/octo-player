package app.winters.octo.ui.common

import app.winters.octo.catalog.isFind
import app.winters.octo.discovery.DownloadPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The quiet mark on artwork of what is not in the library.
class NotInLibraryTest {
    @Test
    fun onlyASongFoundOnlineAndNotYetInTheLibraryIsMarked() {
        assertTrue(isOutsideLibrary("find:e1", emptySet()))
        // A library song, from the phone or the server.
        assertFalse(isOutsideLibrary("t-42", emptySet()))
        assertFalse(isOutsideLibrary("server:x:mf-1", emptySet()))
        // Downloaded into the library since: the mark goes.
        assertFalse(isOutsideLibrary("find:e1", setOf("find:e1")))
        assertTrue(isOutsideLibrary("find:e2", setOf("find:e1")))
        assertFalse(isOutsideLibrary(null, emptySet()))
    }

    @Test
    fun addingAnAlbumsMissingSongsSaysHowMany() {
        assertEquals("Add the missing song", addMissingLabel(1))
        assertEquals("Add the 9 missing songs", addMissingLabel(9))
        assertEquals("2 of 11 in your library", albumLibraryNote(11, 9))
    }

    @Test
    fun onlyFinishedDownloadsCountAsInTheLibrary() {
        val phases = mapOf(
            "find:a" to DownloadPhase.Done,
            "find:b" to DownloadPhase.Waiting,
            "find:c" to DownloadPhase.Downloading(0.5f),
            "find:d" to DownloadPhase.Adding,
            "find:e" to DownloadPhase.Failed("gone"),
            "find:f" to DownloadPhase.None,
        )
        assertEquals(setOf("find:a"), adoptedFinds(phases))
        // Still on its way, so still marked.
        assertTrue(isOutsideLibrary("find:c", adoptedFinds(phases)))
    }

    @Test
    fun aRowThatOffersAddingShowsTheButtonAndNoMark() {
        assertEquals(AddSign.Button, rowAddSign("find:e1", emptySet(), offersAdd = true))
        // Kept once added, so its check shows before the page swaps the row.
        assertEquals(AddSign.Button, rowAddSign("find:e1", setOf("find:e1"), offersAdd = true))
        // A library song never gets either.
        assertEquals(AddSign.None, rowAddSign("t-42", emptySet(), offersAdd = true))
    }

    @Test
    fun aRowElsewhereShowsTheMarkUntilTheSongIsAdded() {
        assertEquals(AddSign.Spoken, rowAddSign("find:e1", emptySet(), offersAdd = false))
        assertEquals(AddSign.None, rowAddSign("find:e1", setOf("find:e1"), offersAdd = false))
        assertEquals(AddSign.None, rowAddSign("t-42", emptySet(), offersAdd = false))
        assertEquals(AddSign.None, rowAddSign("server:x:mf-1", emptySet(), offersAdd = false))
    }

    @Test
    fun aSongTheServerOwnsHasNeitherTheButtonNorTheMark() {
        val owned = setOf("find:s2")
        assertEquals(AddSign.None, rowAddSign("find:s2", owned, offersAdd = true, owned = owned))
        assertEquals(AddSign.None, rowAddSign("find:s2", owned, offersAdd = false, owned = owned))
        assertFalse(isOutsideLibrary("find:s2", owned))
        // A find beside it keeps its own.
        assertEquals(AddSign.Spoken, rowAddSign("find:e1", owned, offersAdd = false, owned = owned))
    }

    // What a row for this song holds in its status place.
    private fun status(
        trackId: String,
        offersAdd: Boolean = false,
        ownership: Boolean = false,
        owned: Set<String> = emptySet(),
        downloaded: Boolean = false,
        onPhone: Boolean = false,
    ) = rowStatus(rowAddSign(trackId, setOf("find:e1"), offersAdd, owned), isFind(trackId), trackId in owned, ownership, downloaded, onPhone)

    @Test
    fun everyRowHoldsExactlyOneOfAddCloudArrowOrNothingInOnePlace() {
        // A find the list lets you add: the plus, in search and in an album alike.
        assertEquals(RowStatus.Add, status("find:e2", offersAdd = true))
        assertEquals(RowStatus.Add, status("find:e2", ownership = true))
        // The find keeps its plus through the check.
        assertEquals(RowStatus.Add, status("find:e1", offersAdd = true))
        // A library song: the cloud when it streams, the arrow once kept here.
        assertEquals(RowStatus.Cloud, status("t-42"))
        assertEquals(RowStatus.Cloud, status("t-42", offersAdd = true))
        assertEquals(RowStatus.Cloud, status("t-42", ownership = true))
        assertEquals(RowStatus.Downloaded, status("t-42", downloaded = true))
        // A phone file has nothing to say there.
        assertEquals(RowStatus.Empty, status("t-42", onPhone = true))
        // A find in a list that does not offer adding: its artwork says it.
        assertEquals(RowStatus.Empty, status("find:e2"))
        // A find the server already owns is a library song.
        assertEquals(RowStatus.Cloud, status("find:s2", owned = setOf("find:s2"), ownership = true))
    }

    // No artwork draws a mark any more; a find is only said to be outside.
    @Test
    fun noArtworkDrawsTheMark() {
        val src = java.io.File("src/main/java/app/winters/octo/ui/common")
        val all = src.walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertFalse(all.contains("NotInLibraryMark"))
        assertFalse(all.contains("notInLibraryMarkSize"))
    }

    // A song in the library has the cloud; the check only shows as the add
    // button's own moment, and never stays.
    @Test
    fun aLibrarySongInAMixedListHasTheCloud() {
        val mark = java.io.File("src/main/java/app/winters/octo/ui/common/Items.kt").readText()
            .substringAfter("private fun StatusPlace").substringBefore("\n}\n")
        assertFalse(mark.contains("OctoIcons.Check"))
        assertEquals(2, Regex("""CloudMark\(""").findAll(mark).count())
        assertEquals(1, Regex("""FindSlotFace\(""").findAll(mark).count())
    }

    @Test
    fun talkBackHearsWhatIsNotInTheLibrary() {
        assertNull(artworkDescription(null, outside = false))
        assertEquals("Not in your library", artworkDescription(null, outside = true))
        assertEquals("Cover, not in your library", artworkDescription("Cover", outside = true))
        assertEquals("Cover", artworkDescription("Cover", outside = false))
    }

    @Test
    fun anAlbumPageSaysHowMuchIsInTheLibrary() {
        // None of it: the add button beside the note already says so.
        assertNull(albumLibraryNote(7, 7))
        assertEquals("3 of 7 in your library", albumLibraryNote(7, 4))
        assertNull(albumLibraryNote(7, 0))
    }
}
