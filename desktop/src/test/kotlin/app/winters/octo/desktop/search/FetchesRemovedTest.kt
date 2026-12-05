package app.winters.octo.desktop.search

import app.winters.octo.desktop.FakeServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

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
        fetches.request("ext1")
        withTimeout(5_000) { fetches.phases.first { it["ext1"] is FetchPhase.Downloading } }

        fetches.forgetAsked(listOf("ext1", "never-asked"))
        assertEquals(FetchPhase.None, fetches.phase("ext1"))
        assertEquals(FetchPhase.None, fetches.phase("never-asked"))

        fetches.request("ext1")
        assertEquals(FetchPhase.Waiting, fetches.phase("ext1"))
        withTimeout(5_000) { while (server.calls.count { it.url.pathSegments.last() == "star" } < 2) kotlinx.coroutines.delay(20) }
    }

    @Test
    fun aSongAlreadyInTheLibraryStays() = runBlocking {
        server.answer("star")
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[{"id":"ext1","state":"done","libraryId":"lib1","startedAt":"2026-09-27T10:00:00Z"}]}""")
        val fetches = Fetches(server.client(), scope, pollMs = 50)
        fetches.request("ext1")
        withTimeout(5_000) { fetches.phases.first { it["ext1"] == FetchPhase.Done } }

        fetches.forgetAsked(listOf("ext1"))
        assertEquals(FetchPhase.Done, fetches.phase("ext1"))
        assertEquals("lib1", fetches.landedId("ext1"))
    }
}
