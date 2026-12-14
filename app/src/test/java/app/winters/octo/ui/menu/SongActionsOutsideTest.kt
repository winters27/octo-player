package app.winters.octo.ui.menu

import app.winters.octo.server.OutsideAdd
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// A song's menu under the server's Outside music: an account with no add
// gets the note where the add was, and a server that saves no song found
// online offers no better copy and no Find songs.
class SongActionsOutsideTest {
    @Test
    fun noAddPutsTheNoteWhereTheAddWas() {
        val actions = songActions(find = true, radio = true, requestCopy = true, outsideAdd = OutsideAdd.None)
        assertTrue(SongAction.OutsideNote in actions)
        assertFalse(SongAction.Download in actions)
        assertFalse(SongAction.RequestCopy in actions)
    }

    @Test
    fun aDownloadOrASaveKeepsTheAdd() {
        for (add in listOf(OutsideAdd.Download, OutsideAdd.Save)) {
            val actions = songActions(find = true, radio = true, requestCopy = true, outsideAdd = add)
            assertTrue(SongAction.Download in actions)
            assertTrue(SongAction.RequestCopy in actions)
            assertFalse(SongAction.OutsideNote in actions)
        }
    }

    @Test
    fun aServerThatSavesNothingOffersNoBetterCopyAndNoFindSongs() {
        val off = songActions(find = false, radio = true, upgrade = true, findSongs = true, savesOutside = false)
        assertFalse(SongAction.FindFlac in off)
        assertFalse(SongAction.FindSongs in off)
        val on = songActions(find = false, radio = true, upgrade = true, findSongs = true)
        assertTrue(SongAction.FindFlac in on)
        assertTrue(SongAction.FindSongs in on)
    }

    @Test
    fun aServerOwnedFindHasNoNote() {
        val actions = songActions(find = true, radio = true, owned = true, outsideAdd = OutsideAdd.None)
        assertFalse(SongAction.OutsideNote in actions)
    }
}
