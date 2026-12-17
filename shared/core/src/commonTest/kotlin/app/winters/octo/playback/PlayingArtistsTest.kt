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
        assertEquals(credits, artists.learned.value[song.id]?.artists)
        artists.forget(setOf(song.id))
        assertTrue(artists.learned.value.getValue(song.id).artists.isEmpty())
        assertEquals(credits, artists.learn(song.id, emptyList()))
        assertEquals(2, asked.size)
    }

    @Test
    fun aChangedVersionReplacesEvenAFullListingAndCanHaveJustOneArtist() = runTest {
        var calls = 0
        val artists = PlayingArtists {
            if (++calls == 1) throw SubsonicException.NotFound("missing")
            song.copy(artists = listOf(lead))
        }
        assertNull(artists.learn(song.id, credits))
        artists.forget(setOf(song.id))
        assertNull(artists.learn(song.id, credits))
        assertNull(artists.learn(song.id, credits))
        assertEquals(1, calls)
        artists.endPlay()
        assertEquals(listOf(lead), artists.learn(song.id, credits))
        val answer = artists.learned.value.getValue(song.id)
        assertEquals(listOf(lead), answer.links(credits))
        assertEquals(lead.name, answer.line("Old duet", credits))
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
        artists.forget(setOf(song.id))
        val old = listOf(lead, ArtistRef("old", "Old guest"))
        assertEquals(credits, artists.learn(song.id, old))
        pending.complete(song.copy(artists = old))
        assertNull(first.await())
        assertEquals(credits, artists.learned.value.getValue(song.id).links(old))
    }

    @Test
    fun droppingAllVersionsClearsKnownArtistsAndDiscardsPendingAnswers() = runTest {
        val pending = CompletableDeferred<Song>()
        val artists = PlayingArtists { if (it == song.id) song else pending.await() }
        assertEquals(credits, artists.learn(song.id, emptyList()))
        val next = async(start = CoroutineStart.UNDISPATCHED) { artists.learn("two", emptyList()) }
        artists.forget(null)
        pending.complete(song.copy(id = "two"))
        assertNull(next.await())
        assertTrue(artists.learned.value.values.all { it.artists.isEmpty() })
        assertEquals(credits, artists.learn(song.id, credits))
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
