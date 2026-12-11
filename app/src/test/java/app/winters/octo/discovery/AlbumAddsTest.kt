package app.winters.octo.discovery

import app.winters.octo.catalog.TrackEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

// An album's add from a card, against stand-ins for the server's listing of
// the album and the downloads list.
class AlbumAddsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() = scope.cancel()

    private object TestOk : OutsideDownloadOk()

    // The listing holds `listing`; `owned` are finds already owned.
    private class Steps(val listing: List<String>, val owned: Set<String> = emptySet()) : AlbumSteps {
        override val phases = MutableStateFlow<Map<String, DownloadPhase>>(emptyMap())
        val stars = AtomicInteger()
        val said = CopyOnWriteArrayList<String>()
        var readFails = false
        // While set, the ask is refused with these words, never sent.
        var refused: String? = null
        // While set, a star waits for it.
        var gate: CompletableDeferred<Unit>? = null

        override fun owner() = "vm:test"
        override suspend fun read(albumId: String, owner: String): Boolean {
            if (readFails) throw IOException("offline")
            return true
        }
        override suspend fun findPages(owner: String, each: suspend (List<TrackEntity>) -> Unit) = each(listing.map(::track))
        override suspend fun clear(owner: String) = Unit
        override suspend fun requestAlbumPaged(albumId: String, title: String, ok: OutsideDownloadOk, pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit): Boolean {
            stars.incrementAndGet()
            gate?.await()
            pages { }
            return true
        }
        override suspend fun requestAlbumPagedResult(
            albumId: String,
            title: String,
            ok: OutsideDownloadOk,
            pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit,
        ): DownloadAskResult = refused?.let { DownloadAskResult(false, refused = it) } ?: DownloadAskResult(requestAlbumPaged(albumId, title, ok, pages))
        override fun owns(id: String) = id in owned
        override fun say(text: String) {
            said += text
        }
    }

    private fun adds(steps: Steps, settleMs: Long) = AlbumAdds(steps, flowOf(emptyList()), settleMs, scope)

    // A second tap while the first ask runs asks for nothing more.
    @Test
    fun aSecondTapWhileAskingStarsOnce() = runBlocking {
        val steps = Steps(listOf("find:1", "find:2")).apply { gate = CompletableDeferred() }
        val adds = adds(steps, settleMs = 0)
        adds.start("al", "Blue", TestOk)
        adds.start("al", "Blue", TestOk)
        steps.gate!!.complete(Unit)
        withTimeout(5_000) { adds.asking.first { "al" !in it } }
        assertEquals(1, steps.stars.get())
    }

    // An ask the account's add no longer allows stars nothing and says why
    // in the server's words.
    @Test
    fun aRefusedAskStarsNothingAndSaysWhy() = runBlocking {
        val steps = Steps(listOf("find:1")).apply { refused = "Songs found online are off on this server." }
        val adds = adds(steps, settleMs = 60_000)
        adds.start("al", "Blue", TestOk)
        withTimeout(5_000) { adds.asking.first { "al" !in it } }
        assertEquals(0, steps.stars.get())
        assertEquals(listOf("Could not add \"Blue\": Songs found online are off on this server."), steps.said.toList())
    }

    // A listing that cannot be read stars nothing and says so once.
    @Test
    fun anUnreadableAlbumStarsNothingAndSaysSoOnce() = runBlocking {
        val steps = Steps(listOf("find:1")).apply { readFails = true }
        val adds = adds(steps, settleMs = 60_000)
        adds.start("al", "Blue", TestOk)
        withTimeout(5_000) { adds.asking.first { "al" !in it } }
        assertEquals(0, steps.stars.get())
        assertEquals(listOf("Could not add \"Blue\""), steps.said.toList())
        assertNull(adds.expected.value["al"])
    }

    // The card waits for what the walk asked for (the listing's finds less
    // those owned; a library song is never asked for), and the album stays
    // asked for until the downloads list holds every one of them.
    @Test
    fun theAlbumWaitsForTheFindsItAskedForUntilTheListHoldsThem() = runBlocking {
        val steps = Steps(listOf("find:1", "find:2", "lib-3", "find:4"), owned = setOf("find:2"))
        val adds = adds(steps, settleMs = 60_000)
        adds.start("al", "Blue", TestOk)
        val expected = withTimeout(5_000) { adds.expected.first { "al" in it } }
        assertEquals(setOf("find:1", "find:4"), expected["al"])
        assertTrue("al" in adds.asking.value)
        steps.phases.value = mapOf("find:1" to DownloadPhase.Waiting)
        assertTrue("al" in adds.asking.value)
        steps.phases.value = mapOf("find:1" to DownloadPhase.Waiting, "find:4" to DownloadPhase.Waiting)
        withTimeout(5_000) { adds.asking.first { "al" !in it } }
        assertEquals(1, steps.stars.get())
        assertTrue(steps.said.isEmpty())
    }
}

// A song of the listing, in the shape `WholeAlbumTest` builds tracks.
private fun track(id: String) = TrackEntity(
    id = id, sourceId = "server:x", nativeId = id, title = id, searchKey = id, sortKey = id,
    artist = "Artist", artistId = "a", album = "Blue", albumId = "al", trackNo = null, discNo = null, year = null,
    durationMs = 200_000, addedAt = 0, mimeType = null, sizeBytes = null, artwork = null, uri = null,
)
