package app.winters.octo.playback

import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayingArtistsTest {
    private val lead = ArtistRef("lead", "A, B & C")
    private val guest = ArtistRef("guest", "Guest")
    private val credits = listOf(lead, guest)
    private val song = Song("one", artists = credits + lead, isExternal = true)

    @Test
    fun asksOnlyForMissingCreditsAndKeepsTheServersOrder() = runTest {
        val asked = mutableListOf<String>()
        val artists = PlayingArtists {
            asked += it
            song
        }
        assertNull(artists.learn("known", credits))
        assertEquals(credits, artists.learn(song.id, listOf(lead)))
        artists.endPlay()
        assertNull(artists.learn(song.id, emptyList()))
        assertEquals(listOf(song.id), asked)
        assertEquals(credits, artists.learned.value[song.id])
        artists.forget(song.id)
        assertTrue(artists.learned.value.isEmpty())
        assertEquals(credits, artists.learn(song.id, emptyList()))
        assertEquals(2, asked.size)
    }

    @Test
    fun aFailedLookupCanRetryOnTheNextPlayButNotOnResume() = runTest {
        var calls = 0
        val artists = PlayingArtists {
            if (++calls == 1) throw SubsonicException.NotFound("missing")
            song
        }
        assertNull(artists.learn(song.id, emptyList()))
        assertNull(artists.learn(song.id, emptyList()))
        assertEquals(1, calls)
        artists.endPlay()
        assertEquals(credits, artists.learn(song.id, emptyList()))
    }

    @Test
    fun movingToASongWithKnownArtistsAlsoDiscardsThePreviousAnswer() = runTest {
        val pending = CompletableDeferred<Song>()
        val artists = PlayingArtists { pending.await() }
        val first = async(start = CoroutineStart.UNDISPATCHED) { artists.learn(song.id, emptyList()) }
        assertNull(artists.learn("two", credits))
        pending.complete(song)
        assertNull(first.await())
        assertTrue(artists.learned.value.isEmpty())
    }

    @Test
    fun theOldPlayCannotOverwriteANewVersionOfTheSameSong() = runTest {
        val pending = CompletableDeferred<Song>()
        var calls = 0
        val artists = PlayingArtists {
            if (++calls == 1) pending.await() else song
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { artists.learn(song.id, emptyList()) }
        assertNull(artists.learn(song.id, emptyList()))
        artists.forget(song.id)
        assertEquals(credits, artists.learn(song.id, emptyList()))
        pending.complete(song.copy(artists = listOf(lead, ArtistRef("old", "Old guest"))))
        assertNull(first.await())
        assertEquals(credits, artists.learned.value[song.id])
    }

    @Test
    fun droppingAllVersionsClearsKnownArtistsAndDiscardsPendingAnswers() = runTest {
        val pending = CompletableDeferred<Song>()
        val artists = PlayingArtists { if (it == song.id) song else pending.await() }
        assertEquals(credits, artists.learn(song.id, emptyList()))
        val next = async(start = CoroutineStart.UNDISPATCHED) { artists.learn("two", emptyList()) }
        artists.forgetAll()
        pending.complete(song.copy(id = "two"))
        assertNull(next.await())
        assertTrue(artists.learned.value.isEmpty())
        assertEquals(credits, artists.learn(song.id, emptyList()))
    }

    @Test
    fun ignoresAnotherSongALibraryCopyAndIncompleteAnswers() = runTest {
        for (answer in listOf(
            song.copy(id = "other"),
            song.copy(isExternal = false),
            song.copy(artists = listOf(lead, lead)),
            song.copy(artists = listOf(ArtistRef(name = "A"), ArtistRef(name = "B"))),
        )) {
            val artists = PlayingArtists { answer }
            assertNull(artists.learn(song.id, listOf(lead)))
            assertTrue(artists.learned.value.isEmpty())
        }
    }
}
