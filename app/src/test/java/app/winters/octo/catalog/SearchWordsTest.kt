package app.winters.octo.catalog

import app.winters.octo.testing.openTestCatalog
import app.winters.octo.ui.paging.SearchLoader
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SearchWordsTest {
    private val db = openTestCatalog()

    @After
    fun close() = db.close()

    private fun song(id: String, title: String, artist: String, album: String) = TrackEntity(
        id = id, sourceId = "device", nativeId = id, title = title, searchKey = title.lowercase(), sortKey = title.lowercase(),
        artist = artist, artistId = "ar", album = album, albumId = "al", trackNo = null, discNo = null, year = null,
        durationMs = 0, addedAt = 0, mimeType = null, sizeBytes = null, artwork = null, uri = null,
    )

    private suspend fun found(words: String): List<String> {
        val listed = db.dao().searchTracks(words, 50).map { it.id }
        // "See all" reads the same songs in the same order.
        val loader = SearchLoader(db.listsDao(), words, 50)
        assertEquals(listed, loader.after(null, 50).map { it.row.id })
        assertEquals(listed.size, loader.count())
        return listed
    }

    @Test
    fun wordsAreFoundAcrossTitleArtistAndAlbum() = runBlocking {
        db.dao().insertTracks(
            listOf(
                song("device:a", "Harbor", "J. Doe", "Yours, Truly"),
                song("device:b", "Lantern", "J. Doe", "Yours, Truly"),
                song("device:c", "Harbor", "Someone", "Elsewhere"),
            ),
        )
        assertEquals(listOf("device:a"), found("harbor j doe"))
        assertEquals(listOf("device:a", "device:b"), found("yours truly j. doe"))
        assertEquals(listOf("device:a", "device:c"), found("harbor"))
        assertEquals(emptyList<String>(), found("harbor nobody"))
    }
}
