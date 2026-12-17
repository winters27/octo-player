package app.winters.octo.catalog

import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistLinksTest {
    private val band = ArtistRef("band", "A, B & C")
    private val song = Song("song", artist = band.name, artistId = band.id, albumArtists = listOf(ArtistRef("album", "Other")))

    @Test
    fun theArtistLineUsesWholeNamesInCreditOrder() {
        assertEquals("As listed", emptyList<ArtistRef>().artistLine("As listed"))
        assertEquals("As listed", listOf(band).artistLine("As listed"))
        assertEquals("A, B & C, Guest", listOf(band, ArtistRef(name = "Guest")).artistLine("A"))
    }

    @Test
    fun aCombinedNameStaysOneLinkEvenOnAnOlderServer() {
        assertEquals(listOf(band), song.linkedArtists())
        assertEquals(listOf(band), song.copy(artists = listOf(band)).linkedArtists())
        assertEquals(emptyList<ArtistRef>(), song.copy(artistId = null).linkedArtists())
    }

    @Test
    fun creditsReplaceTheCombinedLinkInServerOrder() {
        val first = ArtistRef("a", "A")
        val second = ArtistRef("b", "A")
        val guest = ArtistRef(name = "Guest")
        val other = ArtistRef(name = "Other")
        val credits = listOf(first, guest, ArtistRef("c", "  "), second, first.copy(name = "Alias"), other)
        assertEquals(listOf(first, guest, second, other), song.copy(artists = credits).linkedArtists())
        assertEquals(listOf(guest), song.copy(artists = listOf(guest)).linkedArtists())
        assertEquals(listOf(first), song.copy(artists = listOf(first)).linkedArtists())
    }
}
