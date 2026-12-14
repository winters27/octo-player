package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.winters.octo.discovery.libraryTrack
import app.winters.octo.discovery.putLibrary
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A server list's 180 s is the server's guess when it matches a song to the
// library or keeps a find: a song listed at 180 s is the library song of its
// title and artist whatever that song's length, and a find listed at 180 s
// is kept with no length. A library song 3:00 long still plays and shows
// at 180,000 ms, since its length is the library's own.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class ServerStartGuessedLengthTest {
    private val songs = LinkedHashMap<String, Song>()
    private val rig = ServerStartRig(songs)
    private var lists = 0

    @After
    fun close() = rig.close()

    private fun song(id: String, title: String, artist: String) =
        Song(id, title = title, artist = artist, duration = 180).also { songs[id] = it }

    private fun whole(entries: List<String>): StartRead.Whole {
        val id = "G${lists++}"
        rig.server.lists[id] = entries
        return runBlocking { rig.starts.read(ListSpec.Online(OnlineKind.List, id), null, false, false, null, 500L + lists) }.expect()
    }

    @Test
    fun aGenuineThreeMinuteLibrarySongMatchesAndKeepsItsLength() {
        rig.db.putLibrary(listOf(libraryTrack("t-linked", "Clock Linked", "Clock", durationMs = 180_000)))
        rig.db.putLibrary(listOf(libraryTrack("t-three", "Three Minutes Flat", "Clock", durationMs = 180_000)), serverId = { null })
        song("t-linked", "Clock Linked", "Clock")
        song("s-three", "Three Minutes Flat", "Clock")
        val read = whole(listOf("t-linked", "s-three"))
        assertEquals(listOf("t-linked", "t-three"), read.ids)
        val played = runBlocking { rig.items(read.ids) }.map { it!!.mediaMetadata.durationMs }
        assertEquals(listOf(180_000L, 180_000L), played)
    }

    @Test
    fun aGuessedThreeMinutesIsUnknownWhenMatchingAndForAFind() {
        rig.db.putLibrary(listOf(libraryTrack("t-four", "Four Minutes Flat", "Clock", durationMs = 240_000)), serverId = { null })
        song("s-four", "Four Minutes Flat", "Clock")
        song("s-lost", "Lost Forever", "Nobody")
        val read = whole(listOf("s-four", "s-lost"))
        assertEquals(listOf("t-four", "find:s-lost"), read.ids)
        assertEquals(listOf(0L), read.finds.map { it.durationMs })
    }
}
