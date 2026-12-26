package app.winters.octo.discovery

import app.winters.octo.server.arriving
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.SearchResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalPlaylistsTest {
    @Test
    fun identifiesExternalPlaylistIdsWithoutMatchingLocalIds() {
        assertTrue(isExternalPlaylistId("pl-deezer-14443550623"))
        assertTrue(isExternalPlaylistId("pl-qobuz-789"))
        assertTrue(isExternalPlaylistId("PL-DEEZER-42"))

        assertFalse(isExternalPlaylistId(""))
        assertFalse(isExternalPlaylistId("pl-deezer-"))
        assertFalse(isExternalPlaylistId("pl-537ZU7V175Wt3j7HnoudRo"))
        assertFalse(isExternalPlaylistId("pl-123456"))
        assertFalse(isExternalPlaylistId("al-123"))
    }

    @Test
    fun identifiesExternalPlaylistAlbumsByIdOrExternalPlaylistGenre() {
        assertTrue(Album("pl-deezer-1", "Noel", genre = "Playlist", isExternal = true).isExternalPlaylist())
        // Older servers omitted isExternal on playlist rows; the id still identifies them.
        assertTrue(Album("pl-deezer-1", "Noel", genre = "Playlist", isExternal = false).isExternalPlaylist())
        assertTrue(Album("ext-pl-9", "Mix", genre = "Playlist", isExternal = true).isExternalPlaylist())

        assertFalse(Album("al-local-1", "Mix", genre = "Playlist", isExternal = false).isExternalPlaylist())
        assertFalse(Album("ext-al-1", "Kid A", genre = "Rock", isExternal = true).isExternalPlaylist())
    }

    @Test
    fun arrivingNeverTreatsExternalPlaylistsAsUnsyncedLibraryAlbums() {
        val sent = SearchResult(
            album = listOf(
                Album("pl-deezer-1", "Noel", genre = "Playlist", isExternal = false),
                Album("pl-deezer-2", "Winter", genre = "Playlist", isExternal = true),
                Album("al-real-new", "New Library Album", isExternal = false),
            ),
        )
        val found = arriving(sent, hasSong = { false }, hasAlbum = { false }, findsOnline = true)
        assertEquals(listOf("al-real-new"), found.albums.map { it.id })
    }
}
