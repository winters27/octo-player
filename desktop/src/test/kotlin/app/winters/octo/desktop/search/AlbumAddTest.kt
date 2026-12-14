package app.winters.octo.desktop.search

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.downloadGrantForTests
import app.winters.octo.desktop.songJson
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// How an album card's button reads the steps of the songs asked for.
class AlbumAddTest {
    private val w = FetchPhase.Waiting
    private val s = FetchPhase.Searching
    private val c = FetchPhase.Checking
    private val a = FetchPhase.Adding
    private val d = FetchPhase.Done

    @Test
    fun untilEverySongIsAskedForItWaitsOnlyWhileAsking() {
        assertEquals(FetchPhase.None, albumAddPhase(3, listOf(w), asking = false))
        assertEquals(FetchPhase.Waiting, albumAddPhase(3, listOf(w), asking = true))
        assertEquals(FetchPhase.None, albumAddPhase(2, listOf(FetchPhase.None, FetchPhase.None), asking = false))
    }

    @Test
    fun theSlowestStepShows() {
        assertEquals(FetchPhase.Waiting, albumAddPhase(2, listOf(w, w), false))
        assertEquals(FetchPhase.Searching, albumAddPhase(2, listOf(w, s), false))
        assertEquals(FetchPhase.Downloading(0.25f), albumAddPhase(2, listOf(FetchPhase.Downloading(0.5f), w), false))
        assertEquals(FetchPhase.Downloading(0.75f), albumAddPhase(2, listOf(FetchPhase.Downloading(0.5f), a), false))
        assertEquals(FetchPhase.Checking, albumAddPhase(2, listOf(c, a), false))
        assertEquals(FetchPhase.Checking, albumAddPhase(3, listOf(c, d, d), false))
        assertEquals(FetchPhase.Adding, albumAddPhase(2, listOf(a, d), false))
        assertEquals(FetchPhase.Done, albumAddPhase(2, listOf(d, d), false))
    }

    // A failed song waits for the rest: the album shows the step the others
    // are on, and fails only once none is still on its way.
    @Test
    fun aFailureWaitsForTheRest() {
        val gone = FetchPhase.Failed("gone")
        assertEquals(FetchPhase.Searching, albumAddPhase(3, listOf(gone, s, w), false))
        assertEquals(FetchPhase.Downloading(1f / 3f), albumAddPhase(3, listOf(gone, s, d), false))
        assertEquals(FetchPhase.Adding, albumAddPhase(3, listOf(gone, a, d), false))
        assertEquals(gone, albumAddPhase(3, listOf(gone, d, d), false))
        assertEquals(gone, albumAddPhase(2, listOf(d, gone), false))
    }

    @Test
    fun theFillIsTheWholeAlbumsAndUnknownUntilASongSays() {
        assertNull(albumFraction(listOf(FetchPhase.Downloading(null), w)))
        assertEquals(0.5f, albumFraction(listOf(FetchPhase.Downloading(null), d))!!, 0.001f)
        assertEquals(FetchPhase.Downloading(null), albumAddPhase(2, listOf(FetchPhase.Downloading(null), s), false))
    }

    @Test
    fun theButtonShowsUntilTheCheckHasHadItsMoment() {
        assertTrue(albumButtonShows(done = false, doneAtFirst = false, held = false))
        assertTrue(albumButtonShows(done = true, doneAtFirst = false, held = false))
        assertFalse(albumButtonShows(done = true, doneAtFirst = false, held = true))
        assertFalse(albumButtonShows(done = true, doneAtFirst = true, held = false))
    }

    // What the card waits for: this run's ask, else the songs the library
    // lacks. An empty ask reads Done; a partly owned album the server gave
    // no count for still finishes on what was asked.
    @Test
    fun theMissingCountIsWhatWasAsked() {
        assertEquals(2, albumMissing(setOf("a", "b"), songCount = 10, ownedCount = null))
        assertEquals(6, albumMissing(null, songCount = 10, ownedCount = 4))
        assertEquals(1, albumMissing(null, songCount = 3, ownedCount = 3))
        assertEquals(0, albumMissing(emptySet(), songCount = 10, ownedCount = null))
        assertEquals(FetchPhase.Done, albumAddPhase(0, emptyList(), asking = false))
        assertEquals(FetchPhase.Done, albumAddPhase(albumMissing(setOf("a", "b"), 10, null), listOf(FetchPhase.Done, FetchPhase.Done), asking = false))
    }
}

class AlbumAskTest {
    private val server = FakeServer()

    @After fun stop() = server.close()

    private fun stars() = server.calls.filter { it.url.pathSegments.last() == "star" }.mapNotNull { it.url.queryParameter("id") }
    private fun albumStars() = server.calls.filter { it.url.pathSegments.last() == "star" }.mapNotNull { it.url.queryParameter("albumId") }

    // A card's press reads the album, then asks for it in one album star call
    // instead of N separate song stars, and marks its missing songs as waiting.
    @Test
    fun aCardAsksOnlyForWhatIsNotOnItsWay() = runBlocking {
        server.answer("star")
        server.answer(
            "getAlbum",
            """"album":{"id":"al","name":"A","songCount":3,"song":[${songJson("own", "One", albumId = "al")},""" +
                """{"id":"x1","title":"Two","albumId":"al","isExternal":true},{"id":"x2","title":"Three","albumId":"al","isExternal":true}]}""",
        )
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val fetches = Fetches(server.client(), scope, pollMs = 60_000)
        fetches.request("x2", downloadGrantForTests())
        withTimeout(5_000) { while (stars().size < 1) delay(10) }
        fetches.requestAlbum("al", index = null, ok = downloadGrantForTests())
        assertEquals(true, "al" in fetches.askingAlbums.value)
        withTimeout(5_000) { fetches.askingAlbums.first { it.isEmpty() } }
        withTimeout(5_000) { while (albumStars().size < 1) delay(10) }
        delay(100)
        assertEquals(listOf("x2"), stars())
        assertEquals(listOf("al"), albumStars())
        assertEquals(setOf("x1", "x2"), fetches.albums.value["al"])
        assertEquals(FetchPhase.Waiting, fetches.phase("x1"))
        assertEquals(null, fetches.albumFailures.value["al"])
        scope.cancel()
    }

    @Test
    fun failedSongAndAlbumAsksSurfaceTheServerMessage() = runBlocking {
        server.fail("star", 50, "Album downloads are turned off")
        server.answer(
            "getAlbum",
            """"album":{"id":"al","name":"A","songCount":2,"song":[""" +
                """{"id":"x1","title":"One","albumId":"al","isExternal":true},{"id":"x2","title":"Two","albumId":"al","isExternal":true}]}""",
        )
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val fetches = Fetches(server.client(), scope, pollMs = 60_000)
        fetches.request("solo", downloadGrantForTests())
        val songPhase = withTimeout(5_000) { fetches.phases.first { it["solo"] is FetchPhase.Failed }["solo"] as FetchPhase.Failed }
        assertTrue(songPhase.reason.contains("Album downloads are turned off"))

        fetches.requestAlbum("al", index = null, ok = downloadGrantForTests())
        val albumErr = withTimeout(5_000) { fetches.albumFailures.first { "al" in it }["al"]!! }
        assertTrue(albumErr.contains("Album downloads are turned off"))
        assertEquals(FetchPhase.Failed(albumErr), fetches.phase("x1"))
        assertEquals(FetchPhase.Failed(albumErr), fetches.phase("x2"))
        scope.cancel()
    }

    // An album the server cannot list, or that lists no songs, fails before
    // anything is starred.
    @Test
    fun anAlbumThatCannotBeReadFailsBeforeStarring() = runBlocking {
        server.answer("star")
        server.fail("getAlbum", 70, "not found")
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val fetches = Fetches(server.client(), scope, pollMs = 60_000)
        fetches.requestAlbum("gone", index = null, ok = downloadGrantForTests())
        withTimeout(5_000) { fetches.albumFailures.first { "gone" in it } }
        server.answer("getAlbum", """"album":{"id":"empty","name":"E","songCount":0,"song":[]}""")
        fetches.requestAlbum("empty", index = null, ok = downloadGrantForTests())
        withTimeout(5_000) { fetches.albumFailures.first { "empty" in it } }
        assertEquals(emptyList<String>(), stars())
        assertEquals(emptySet<String>(), fetches.askingAlbums.value)
        scope.cancel()
    }

    // After a relaunch the first look at the server's list takes up each
    // album's songs still on their way, by name, and follows them; a song
    // listed alone is not an album's ask.
    @Test
    fun aRelaunchTakesUpTheAlbumFromTheFirstLook() = runBlocking {
        server.answer(
            "getAcquisitions",
            """"acquisitions":{"acquisition":[""" +
                """{"id":"x1","album":"Blue","artist":"Joni","state":"downloading","progress":0.5,"startedAt":"2026-12-03T10:00:00Z"},""" +
                """{"id":"x2","album":" blue","artist":"joni ","state":"queued","startedAt":"2026-12-03T10:00:00Z"},""" +
                """{"id":"x3","album":"Solo","artist":"Joni","state":"queued","startedAt":"2026-12-03T10:00:00Z"},""" +
                """{"id":"x4","album":"Blue","artist":"Joni","state":"done","startedAt":"2026-12-03T09:00:00Z"},""" +
                """{"id":"x5","album":"Blue","artist":"Other","state":"queued","startedAt":"2026-12-03T10:00:00Z"},""" +
                """{"id":"x6","album":"Blue","artist":"Other","state":"queued","startedAt":"2026-12-03T10:00:00Z"}]}""",
        )
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val fetches = Fetches(server.client(), scope, pollMs = 60_000)
        fetches.resume()
        withTimeout(5_000) { fetches.listedAlbums.first { it.isNotEmpty() } }
        assertEquals(
            mapOf(albumKey("Blue", "Joni") to setOf("x1", "x2"), albumKey("Blue", "Other") to setOf("x5", "x6")),
            fetches.listedAlbums.value,
        )
        assertEquals(FetchPhase.Downloading(0.5f), fetches.phase("x1"))
        assertEquals(FetchPhase.Waiting, fetches.phase("x2"))
        assertEquals(FetchPhase.None, fetches.phase("x4"))
        assertEquals(emptyList<String>(), stars())
        scope.cancel()
    }
}
