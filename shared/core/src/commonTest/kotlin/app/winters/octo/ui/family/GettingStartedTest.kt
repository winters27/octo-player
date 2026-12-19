package app.winters.octo.ui.family

import app.winters.octo.subsonic.FamilyAbilities
import app.winters.octo.subsonic.FamilyDevice
import app.winters.octo.subsonic.FamilyMe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The Getting started checklist: who sees it, which item is current, the words for songs that
// cannot play yet, and the folded card once only the device item is left.
class GettingStartedTest {
    private val member = FamilyMe(username = "alex", roleName = "Member", managed = true, ownerName = "Sam", listsImported = 0, songsWaiting = 0)
    private val one = listOf(FamilyDevice(id = "d_1"))
    private val two = one + FamilyDevice(id = "d_2")

    @Test
    fun onlyAManagedMemberWhoHasNotHiddenItSeesIt() {
        assertNull(gettingStarted(member.copy(roleName = "Owner"), one, hidden = false))
        assertNull(gettingStarted(member.copy(managed = false), one, hidden = false))
        assertNull(gettingStarted(member, one, hidden = true))
    }

    @Test
    fun aNewMemberStartsWithBringingTheirMusic() {
        val start = gettingStarted(member, one, hidden = false)!!
        assertEquals(listOf(StartStep.Joined, StartStep.Music, StartStep.Devices), start.items.map { it.step })
        assertEquals("You’re in Sam’s family", start.items.first().title)
        assertEquals(StartStep.Music, start.current.step)
        assertEquals("Bring your music", start.current.title)
        assertEquals("Playlists and liked songs from Apple Music, Spotify and more.", start.current.detail)
        assertEquals("Bring my music", start.current.action)
        assertFalse(start.collapsed)
    }

    @Test
    fun songsThatCannotPlayYetSayWhatToDo() {
        val waiting = gettingStarted(member.copy(listsImported = 2, songsWaiting = 5), one, hidden = false)!!.current
        assertEquals("5 songs can’t play yet", waiting.title)
        assertEquals("Turn on Play from the web, or keep copies.", waiting.detail)
        val kid = member.copy(listsImported = 2, songsWaiting = 1, abilities = FamilyAbilities(cleanOnly = true))
        assertEquals("1 song can’t play yet", gettingStarted(kid, one, hidden = false)!!.current.title)
        assertEquals("Keep copies, or ask Sam.", gettingStarted(kid, one, hidden = false)!!.current.detail)
        assertEquals("Keep copies, or ask the owner.", gettingStarted(kid.copy(ownerName = null), one, hidden = false)!!.current.detail)
    }

    @Test
    fun onlyTheDeviceItemLeftFoldsTheCard_AndAllDoneHidesIt() {
        val folded = gettingStarted(member.copy(listsImported = 2), one, hidden = false)!!
        assertTrue(folded.collapsed)
        assertEquals("Using Octo on another device? Show a sign-in code", folded.collapsedLine)
        assertNull(gettingStarted(member.copy(listsImported = 2), two, hidden = false))
    }

    @Test
    fun anAccountThatCannotBringMusicSkipsThatItem() {
        val start = gettingStarted(member.copy(abilities = FamilyAbilities(importPlaylists = false)), one, hidden = false)!!
        assertEquals(listOf(StartStep.Joined, StartStep.Devices), start.items.map { it.step })
        assertEquals("You’re in the family", gettingStarted(member.copy(ownerName = " "), one, hidden = false)!!.items.first().title)
    }
}
