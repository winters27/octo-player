package app.winters.octo.desktop.search

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.downloadGrantForTests
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

// A download the server took back (Remove) is no longer asked for here: the
// song's "+" asks for it again. A song already in the library stays.
class FetchesRemovedTest {
    private val server = FakeServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    @Test
    fun aSongWhoseAskWasTakenBackCanBeAskedForAgain() = runBlocking {
        server.answer("star")
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[{"id":"ext1","state":"downloading","progress":0.4,"startedAt":"2026-09-27T10:00:00Z"}]}""")
        val fetches = Fetches(server.client(), scope, pollMs = 50)
        fetches.request("ext1", downloadGrantForTests())
        withTimeout(5_000) { fetches.phases.first { it["ext1"] is FetchPhase.Downloading } }

        fetches.forgetAsked(listOf("ext1", "never-asked"))
        assertEquals(FetchPhase.None, fetches.phase("ext1"))
        assertEquals(FetchPhase.None, fetches.phase("never-asked"))

        fetches.request("ext1", downloadGrantForTests())
        assertEquals(FetchPhase.Waiting, fetches.phase("ext1"))
        withTimeout(5_000) { while (server.calls.count { it.url.pathSegments.last() == "star" } < 2) kotlinx.coroutines.delay(20) }
    }

    @Test
    fun aSongAlreadyInTheLibraryStays() = runBlocking {
        server.answer("star")
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[{"id":"ext1","state":"done","libraryId":"lib1","startedAt":"2026-09-27T10:00:00Z"}]}""")
        val fetches = Fetches(server.client(), scope, pollMs = 50)
        fetches.request("ext1", downloadGrantForTests())
        withTimeout(5_000) { fetches.phases.first { it["ext1"] == FetchPhase.Done } }

        fetches.forgetAsked(listOf("ext1"))
        assertEquals(FetchPhase.Done, fetches.phase("ext1"))
        assertEquals("lib1", fetches.landedId("ext1"))
    }

    @Test
    fun closeStopsPollingImmediately() = runBlocking {
        server.answer("star")
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[{"id":"ext1","state":"downloading","progress":0.4,"startedAt":"2026-09-27T10:00:00Z"}]}""")
        val fetches = Fetches(server.client(), scope, pollMs = 20)
        fetches.request("ext1", downloadGrantForTests())
        withTimeout(5_000) { fetches.phases.first { it["ext1"] is FetchPhase.Downloading } }

        fetches.close()
        assertTrue(fetches.isClosed)
        delay(60)
        val settled = server.calls.count { it.url.pathSegments.last() == "getAcquisitions" }
        delay(120)
        assertEquals(
            "no further acquisition polls after close()",
            settled,
            server.calls.count { it.url.pathSegments.last() == "getAcquisitions" },
        )
    }

    @Test
    fun timedOutKeysAreRemovedFromPhasesAndAskedAt() = runBlocking {
        val clock = AtomicLong(1_000_000)
        server.answer("star")
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[]}""")
        val fetches = Fetches(server.client(), scope, pollMs = 30, clock = { clock.addAndGet(10) })
        fetches.request("ext1", downloadGrantForTests())
        withTimeout(5_000) { fetches.phases.first { "ext1" !in it } }
        assertEquals(FetchPhase.None, fetches.phase("ext1"))
        assertEquals("askedAt must drop timed-out keys", 0, fetches.askedCount)
        fetches.close()
    }

    @Test
    fun sessionMapsStayBoundedWhileKeepingInFlightItems() = runBlocking {
        server.answer("star")
        // Seed MAX_TERMINAL_PHASES + 30 entries via one resume() call, plus one that stays in-flight.
        val totalFirst = MAX_TERMINAL_PHASES + 30
        val downloadingFirst = (1..totalFirst).joinToString(",") { i ->
            """{"id":"s$i","state":"downloading","progress":0.5,"startedAt":"2026-09-27T10:00:00Z"}"""
        } + """,{"id":"active-1","state":"downloading","progress":0.2,"startedAt":"2026-09-27T10:00:00Z"}"""
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[$downloadingFirst]}""")

        val fetches = Fetches(server.client(), scope, pollMs = 60_000)
        fetches.resume()
        withTimeout(5_000) { fetches.phases.first { "active-1" in it && "s$totalFirst" in it } }

        // Transition batch 1 to Done with libraryIds while active-1 remains in-flight.
        val doneFirst = (1..totalFirst).joinToString(",") { i ->
            """{"id":"s$i","state":"done","libraryId":"lib$i","startedAt":"2026-09-27T10:00:00Z"}"""
        } + """,{"id":"active-1","state":"downloading","progress":0.3,"startedAt":"2026-09-27T10:00:00Z"}"""
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[$doneFirst]}""")
        fetches.poll()

        val phasesAfterFirst = fetches.phases.value
        assertEquals(FetchPhase.Downloading(0.3f), phasesAfterFirst["active-1"])
        val terminalCount = phasesAfterFirst.values.count { !it.inFlight }
        assertEquals("terminal phases capped at MAX_TERMINAL_PHASES", MAX_TERMINAL_PHASES, terminalCount)
        assertEquals("only active-1 remains in askedAt", 1, fetches.askedCount)

        // Second batch pushes total landed above MAX_LANDED (2_000).
        val totalSecond = MAX_LANDED - totalFirst + 40
        val downloadingSecond = (1..totalSecond).joinToString(",") { i ->
            """{"id":"b$i","state":"downloading","progress":0.5,"startedAt":"2026-09-27T10:00:00Z"}"""
        } + """,{"id":"active-1","state":"downloading","progress":0.4,"startedAt":"2026-09-27T10:00:00Z"}"""
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[$downloadingSecond]}""")
        fetches.resume()
        withTimeout(5_000) { fetches.phases.first { "b$totalSecond" in it } }

        val doneSecond = (1..totalSecond).joinToString(",") { i ->
            """{"id":"b$i","state":"done","libraryId":"libb$i","startedAt":"2026-09-27T10:00:00Z"}"""
        } + """,{"id":"active-1","state":"downloading","progress":0.5,"startedAt":"2026-09-27T10:00:00Z"}"""
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[$doneSecond]}""")
        fetches.poll()

        assertTrue("landedCount ${fetches.landedCount} must be <= $MAX_LANDED", fetches.landedCount <= MAX_LANDED)

        // Cap _albums while keeping albums that still have an in-flight song.
        fetches.requestAlbum("active-album", listOf(Song("active-1", "Active")), setOf("active-1"), downloadGrantForTests())
        for (i in 1..(MAX_ALBUMS + 20)) {
            fetches.requestAlbum("done-album-$i", emptyList(), emptySet(), downloadGrantForTests())
        }
        assertTrue("albums size ${fetches.albums.value.size} must be <= $MAX_ALBUMS", fetches.albums.value.size <= MAX_ALBUMS)
        assertTrue("album with in-flight song must survive eviction", "active-album" in fetches.albums.value)

        // Cap _albumFailures at MAX_ALBUM_FAILURES.
        server.answer("getAlbum", """"album":{"id":"empty","name":"Empty","song":[]}""")
        fetches.requestAlbum("fail-1", null, downloadGrantForTests())
        withTimeout(5_000) { fetches.albumFailures.first { "fail-1" in it } }
        for (i in 2..(MAX_ALBUM_FAILURES + 15)) {
            fetches.requestAlbum("fail-$i", null, downloadGrantForTests())
        }
        withTimeout(10_000) {
            while (fetches.askingAlbums.value.isNotEmpty() || fetches.albumFailures.value.size < MAX_ALBUM_FAILURES) {
                delay(10)
            }
        }
        assertEquals(MAX_ALBUM_FAILURES, fetches.albumFailures.value.size)
        assertFalse("oldest album failure should have been evicted", "fail-1" in fetches.albumFailures.value)
        fetches.close()
    }
}
