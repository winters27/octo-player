package app.winters.octo.catalog

import app.winters.octo.data.forgetRemovedAsks
import app.winters.octo.listening.timed
import app.winters.octo.subsonic.Acquisition
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.ui.downloads.rowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// A download the server took back (Remove) is no longer asked for here: the
// song's own find and the not yet arrived finds of an album with that id lose
// their ask. A find already in the library, another album's find and another
// server's keep what they had.
@RunWith(RobolectricTestRunner::class)
class FindsForgetAskedTest {
    private val db = openTestCatalog()

    @After
    fun close() = db.close()

    private suspend fun find(id: String, albumId: String? = null, adoptedId: String = "", sourceId: String = "server:h") =
        db.onlineDao().insert(
            listOf(
                OnlineSongEntity(
                    id = id, sourceId = sourceId, nativeId = id.removePrefix(FIND_PREFIX), title = id, artist = "", album = "",
                    albumId = albumId, artistId = null, durationMs = 0, coverId = null, mimeType = null, bitrate = null, seenAt = 0,
                    requestedAt = 5, adoptedId = adoptedId,
                ),
            ),
        )

    private fun asked(): Map<String, Long> =
        db.query("SELECT id, requestedAt FROM online_song", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getLong(1)) }
        }

    @Test
    fun aSongsFindLosesItsAsk() = timed {
        find("find:a")
        find("find:b")
        find("find:c", adoptedId = "t1")
        find("find:d", sourceId = "server:k")

        // A song's row, as the app helper that runs after a Remove reads it.
        forgetRemovedAsks(db.onlineDao(), "server:h", rowOf(Acquisition(id = "a", key = "deezer:a", kind = "download", removable = true)))

        assertEquals(mapOf("find:a" to 0L, "find:b" to 5L, "find:c" to 5L, "find:d" to 5L), asked())
    }

    // The server's album row id is the bare tracker id; the phone keeps an
    // album's finds under the outside id.
    @Test
    fun anAlbumsFindsNotYetInTheLibraryLoseTheirAsk_UnderTheOutsideId() = timed {
        find("find:a", albumId = "ext-deezer-album-1")
        find("find:b", albumId = "ext-deezer-album-1")
        find("find:c", albumId = "ext-deezer-album-1", adoptedId = "t1")
        find("find:d", albumId = "ext-deezer-album-2")
        find("find:e", albumId = "ext-deezer-album-1", sourceId = "server:k")
        find("find:f", albumId = "1")

        forgetRemovedAsks(db.onlineDao(), "server:h", rowOf(Acquisition(id = "1", key = "deezer:1", kind = "album", removable = true)))

        assertEquals(
            mapOf("find:a" to 0L, "find:b" to 0L, "find:c" to 5L, "find:d" to 5L, "find:e" to 5L, "find:f" to 0L),
            asked(),
        )
    }

    @Test
    fun aRowAskedForWithNoIdForgetsNothing() = timed {
        find("find:a")
        forgetRemovedAsks(db.onlineDao(), "server:h", rowOf(Acquisition(id = "", key = "deezer:x", kind = "download", removable = true)))
        assertEquals(mapOf("find:a" to 5L), asked())
    }
}
