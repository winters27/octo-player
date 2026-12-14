package app.winters.octo.playlists

import app.winters.octo.catalog.searchKey
import app.winters.octo.catalog.sortKey
import app.winters.octo.listening.timed
import app.winters.octo.playback.tracksByIds
import app.winters.octo.subsonic.Song
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// A server playlist's 180 s is the server's guess when an import matches a
// song to the library or keeps a find: a song listed at 180 s is the library
// song of its title and artist whatever that song's length, and a find
// listed at 180 s is kept with no length. A library song 3:00 long still
// plays and shows at 180,000 ms, since its length is the library's own.
@RunWith(RobolectricTestRunner::class)
class PlaylistSyncGuessedLengthTest {
    private fun imported(tracks: List<Triple<String, String, Long>>, songs: List<Triple<String, String, String>>, check: suspend SyncRig.(List<String>) -> Unit) = timed(60) {
        val world = PlaylistWorld(51, songs = 4)
        val like = world.tracks.first()
        for ((id, title, ms) in tracks) {
            world.tracks += like.copy(
                id = id, nativeId = id, title = title, searchKey = searchKey(title), sortKey = sortKey(title), artist = "Clock",
                artistId = "a:Clock", durationMs = ms, artwork = "art:$id", relinkKey = "k:$id",
            )
        }
        for ((id, title, artist) in songs) world.serverSongs[id] = Song(id, title, artist = artist, duration = 180)
        SyncRig(world).use { rig ->
            rig.library()
            rig.server.add("srv", "Mix", songs.map { it.first })
            rig.steps.run(rig.serverOf(false), PlaylistStep.Import("srv", "s"), null)
            rig.sets.idle()
            val rows = rig.db.strings(
                "SELECT i.trackId FROM playlist_item i JOIN playlist p ON p.id = i.playlistId AND i.itemSet = p.itemSet ORDER BY i.ord, i.itemKey",
            )
            rig.check(rows)
        }
    }

    @Test
    fun aGenuineThreeMinuteLibrarySongMatchesAndKeepsItsLength() = imported(
        listOf(Triple("t-three", "Three Minutes Flat", 180_000L)),
        listOf(Triple("g-three", "Three Minutes Flat", "Clock")),
    ) { rows ->
        assertEquals(listOf("t-three"), rows)
        assertEquals(listOf(180_000L), db.dao().tracksByIds(rows).map { it.durationMs })
    }

    @Test
    fun aGuessedThreeMinutesIsUnknownWhenMatchingAndForAFind() = imported(
        listOf(Triple("t-four", "Four Minutes Flat", 240_000L)),
        listOf(Triple("g-four", "Four Minutes Flat", "Clock"), Triple("g-lost", "Lost Forever", "Nobody")),
    ) { rows ->
        assertEquals(listOf("t-four", "find:g-lost"), rows)
        assertEquals(listOf("0"), db.strings("SELECT durationMs FROM online_song WHERE id = 'find:g-lost'"))
    }
}
