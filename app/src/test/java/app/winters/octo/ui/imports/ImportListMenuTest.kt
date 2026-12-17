package app.winters.octo.ui.imports

import app.winters.octo.subsonic.ImportTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class ImportListMenuTest {
    @Test
    fun theMenuLeadsWithPlayAndOpenTheListWhenTheListStreams() {
        assertEquals(
            listOf(
                ListMenu.Open, ListMenu.Play, ListMenu.OpenList, ListMenu.PlayFromWeb,
                ListMenu.KeepCopies, ListMenu.KeepAsPlaylist, ListMenu.ReadAgain, ListMenu.Remove,
            ),
            listMenu(readsAgain = true, streams = true, webSwitch = true),
        )
        assertEquals(
            listOf(ListMenu.Open, ListMenu.KeepCopies, ListMenu.KeepAsPlaylist, ListMenu.Remove),
            listMenu(readsAgain = false),
        )
        assertEquals(
            listOf(ListMenu.Open, ListMenu.Play, ListMenu.OpenList, ListMenu.KeepCopies, ListMenu.KeepAsPlaylist, ListMenu.Remove),
            listMenu(readsAgain = false, streams = true, webSwitch = false),
        )
    }

    @Test
    fun theOpenedListsButtonCountsWhatItKeeps() {
        assertEquals("Keep 1 song", getNowLabel(1))
        assertEquals("Keep 12 songs", getNowLabel(12))
        assertEquals("Keep 1,234 songs", getNowLabel(1_234))
    }

    @Test
    fun aRowPlaysFromItsPlaceAmongTheRowsTheServerListHolds() {
        val rows = listOf(
            ImportTrack(key = "a", songId = "s1", libraryId = "l1"),
            ImportTrack(key = "b", songId = null),
            ImportTrack(key = "c", songId = "s3"),
            ImportTrack(key = "d", songId = "s4", libraryId = "l4"),
        )
        assertEquals(0, playlistIndex(rows, 0, cleanOnly = false))
        assertEquals(1, playlistIndex(rows, 2, cleanOnly = false))
        assertEquals(2, playlistIndex(rows, 3, cleanOnly = false))
        assertEquals(1, playlistIndex(rows, 3, cleanOnly = true))
    }
}
