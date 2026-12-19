package app.winters.octo.ui.family

import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.FamilyRequest
import app.winters.octo.subsonic.FamilyRequestState
import app.winters.octo.subsonic.ServerWords
import app.winters.octo.subsonic.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// The short lines the Family page puts beside its headings, counted in the catalog's plurals, and
// a request's title when the server words it.
class FamilySummariesTest {
    @Test
    fun headingsCountWithTheCatalogsPlurals() {
        assertEquals("1 device", devicesSummary(1))
        assertEquals("3 devices", devicesSummary(3))
        assertEquals("Nothing saved yet", savedSummary(SavedOutside()))
        assertEquals("2 songs, 1 album", savedSummary(SavedOutside(listOf(Song(id = "a"), Song(id = "b")), listOf(Album(id = "c")))))
        assertEquals("None yet", requestsSummary(emptyList()))
        assertEquals("1 waiting", requestsSummary(listOf(FamilyRequest(state = FamilyRequestState.Pending), FamilyRequest(state = FamilyRequestState.Done))))
        assertEquals("2 requests", requestsSummary(listOf(FamilyRequest(state = FamilyRequestState.Done), FamilyRequest(state = FamilyRequestState.Done))))
        assertEquals("None waiting", inboxSummary(0))
        assertEquals("4 members, 2 playing now", membersSummary(4, 2))
        assertEquals("Your space: 5.4 of 10 GB", spaceLine(FamilyMe(storageUsedBytes = 5_400_000_000, abilities = app.winters.octo.subsonic.FamilyAbilities(storageLimitGb = 10))))
    }

    @Test
    fun aMemberBeingRemovedSaysSo() {
        assertEquals("Being removed from the family", memberRemovalLine(FamilyMember(removing = true)))
        assertEquals("Removing stopped: The music folder is read-only.", memberRemovalLine(FamilyMember(removeProblem = ServerWords("The music folder is read-only."))))
        assertNull(memberRemovalLine(FamilyMember()))
    }

    @Test
    fun aRequestForEveryListIsTitledInTheServersWords() {
        assertEquals("All your lists", requestTitle(FamilyRequest(title = "x", titleWords = ServerWords("All your lists"))))
        assertEquals("Angel · Massive Attack", requestTitle(FamilyRequest(title = "Angel", artist = "Massive Attack", titleWords = ServerWords("Все списки", "ru"))))
    }
}
