package app.winters.octo.discovery

import app.winters.octo.subsonic.AlbumWithSongs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumFillInTest {
    private data class Listing(val songs: List<String>, val pending: Boolean)

    @Test
    fun albumFillInPendingDecodesTrueFalseAndAbsent() {
        val json = Json { ignoreUnknownKeys = true }
        assertTrue(json.decodeFromString(AlbumWithSongs.serializer(), """{"id":"a","octoFillInPending":true}""").octoFillInPending)
        assertFalse(json.decodeFromString(AlbumWithSongs.serializer(), """{"id":"a","octoFillInPending":false}""").octoFillInPending)
        assertFalse(json.decodeFromString(AlbumWithSongs.serializer(), """{"id":"a"}""").octoFillInPending)
    }

    @Test
    fun pollStopsImmediatelyWhenNotPending() = runTest {
        val askedAt = mutableListOf<Long>()
        val shown = mutableListOf<List<String>>()
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                Listing(listOf("s1", "s2"), pending = false)
            },
            show = { shown += it.songs },
        )
        assertEquals(listOf(0L), askedAt)
        assertEquals(listOf(listOf("s1", "s2")), shown)
        assertEquals(0L, currentTime)
    }

    @Test
    fun pollRetriesUpToThreeTimesAtGapWhenAlwaysPending() = runTest {
        val askedAt = mutableListOf<Long>()
        val shown = mutableListOf<List<String>>()
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                Listing(listOf("s1"), pending = true)
            },
            show = { shown += it.songs },
        )
        assertEquals(listOf(0L, 1_500L, 3_000L, 4_500L), askedAt)
        assertEquals(4, shown.size)
    }

    @Test
    fun pollStopsOnceFilledInSongsArrive() = runTest {
        val answers = ArrayDeque(
            listOf(
                Listing(listOf("lib1"), pending = true),
                Listing(listOf("lib1"), pending = true),
                Listing(listOf("lib1", "find2", "find3"), pending = false),
                Listing(listOf("should-not-read"), pending = false),
            ),
        )
        val askedAt = mutableListOf<Long>()
        var latest = emptyList<String>()
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                answers.removeFirst()
            },
            show = { latest = it.songs },
        )
        assertEquals(listOf(0L, 1_500L, 3_000L), askedAt)
        assertEquals(listOf("lib1", "find2", "find3"), latest)
    }

    @Test
    fun pollStopsOnErrorWithoutWipingExistingSongs() = runTest {
        val answers = ArrayDeque<Listing?>(
            listOf(
                Listing(listOf("lib1"), pending = true),
                null,
                Listing(listOf("never-asked"), pending = false),
            ),
        )
        var asks = 0
        var latest = listOf("existing")
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                asks++
                answers.removeFirst()
            },
            show = { latest = it.songs },
        )
        assertEquals(2, asks)
        assertEquals(listOf("lib1"), latest)
    }

    @Test
    fun pollPropagatesCancellationAndStopsAsking() = runTest {
        var asks = 0
        var latest = emptyList<String>()
        val job = launch {
            pollAlbumFillIn(
                pending = { it.pending },
                ask = {
                    asks++
                    Listing(listOf("lib1"), pending = true)
                },
                show = { latest = it.songs },
            )
        }
        advanceTimeBy(1_501L)
        assertEquals(2, asks)
        job.cancel()
        advanceUntilIdle()
        assertEquals(2, asks)
        assertEquals(listOf("lib1"), latest)
    }

    @Test
    fun followSkipsAskingWhenInitialAnswerIsNotPending() = runTest {
        followAlbumFillIn(
            first = Listing(listOf("lib1", "find2"), pending = false),
            pending = { it.pending },
            ask = { error("must not ask") },
            show = { error("must not show") },
        )
        assertEquals(0L, currentTime)
    }

    @Test
    fun followRetriesUpToThreeTimesAndStopsOnDoneOrNull() = runTest {
        val askedAt = mutableListOf<Long>()
        followAlbumFillIn(
            first = Listing(listOf("lib1"), pending = true),
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                Listing(listOf("lib1"), pending = true)
            },
            show = {},
        )
        assertEquals(listOf(1_500L, 3_000L, 4_500L), askedAt)

        var kept = Listing(listOf("lib1"), pending = true)
        var nullAsks = 0
        followAlbumFillIn(
            first = kept,
            pending = { it.pending },
            ask = {
                nullAsks++
                null
            },
            show = { kept = it },
        )
        assertEquals(1, nullAsks)
        assertEquals(listOf("lib1"), kept.songs)
    }

    @Test
    fun followStopsEarlyOnceFilledInSongsArrive() = runTest {
        val answers = ArrayDeque(
            listOf(
                Listing(listOf("lib1", "find2", "find3"), pending = false),
                Listing(listOf("never-asked"), pending = false),
            ),
        )
        val askedAt = mutableListOf<Long>()
        var latest = listOf("lib1")
        followAlbumFillIn(
            first = Listing(listOf("lib1"), pending = true),
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                answers.removeFirst()
            },
            show = { latest = it.songs },
        )
        assertEquals(listOf(1_500L), askedAt)
        assertEquals(listOf("lib1", "find2", "find3"), latest)
        assertEquals(1, answers.size)
    }

    @Test
    fun followPropagatesCancellationFromAsk() = runTest {
        var caught: CancellationException? = null
        try {
            followAlbumFillIn(
                first = Listing(listOf("lib1"), pending = true),
                pending = { it.pending },
                ask = { throw CancellationException("left page") },
                show = { error("must not show") },
            )
        } catch (e: CancellationException) {
            caught = e
        }
        assertTrue(caught != null)
    }
}
