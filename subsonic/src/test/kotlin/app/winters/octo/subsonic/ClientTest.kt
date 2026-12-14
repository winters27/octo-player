package app.winters.octo.subsonic

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

private const val NO_EXTENSIONS =
    """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","serverVersion":"1","openSubsonic":true,"openSubsonicExtensions":[]}}"""

class ClientTest {
    private val server = MockWebServer()
    private val password = "correct horse battery staple"

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun client(base: String = "/") =
        SubsonicClient(server.url(base), Credentials("winters", password), OkHttpClient())

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResource("/fixtures/$name.json")).readText(Charsets.UTF_8)

    private fun answer(name: String) = server.enqueue(MockResponse.Builder().body(fixture(name)).build())

    private inline fun <reified E : SubsonicException> assertThrowsAsync(block: () -> Unit) {
        try {
            block()
            fail("Expected ${E::class.simpleName}")
        } catch (e: SubsonicException) {
            assertTrue("Got ${e::class.simpleName}", e is E)
        }
    }

    @Test
    fun everyCallIsSignedAndNeverSendsThePassword() = runTest {
        answer("ping")
        client().ping()
        val url = server.takeRequest().url
        listOf("u", "t", "s", "v", "c", "f").forEach { assertTrue(it, url.queryParameter(it) != null) }
        assertEquals(32, url.queryParameter("t")!!.length)
        assertNull(url.queryParameter("p"))
        assertFalse(url.toString().contains("horse"))
        assertEquals("json", url.queryParameter("f"))
    }

    @Test
    fun anAdminAddressIsSignedLikeASubsonicCall() {
        val admin = server.url("/api/admin/status")
        val url = client().signed(admin)
        assertEquals("/api/admin/status", url.encodedPath)
        listOf("u", "t", "s", "v", "c").forEach { assertTrue(it, url.queryParameter(it) != null) }
        assertEquals("winters", url.queryParameter("u"))
        assertNull(url.queryParameter("p"))
        assertFalse(url.toString().contains("horse"))
        assertNotEquals(url.queryParameter("s"), client().signed(admin).queryParameter("s"))
    }

    @Test
    fun saltChangesPerCall() = runTest {
        answer("ping")
        answer("ping")
        client().ping()
        client().ping()
        val first = server.takeRequest().url
        val second = server.takeRequest().url
        assertNotEquals(first.queryParameter("s"), second.queryParameter("s"))
        assertNotEquals(first.queryParameter("t"), second.queryParameter("t"))
    }

    @Test
    fun anEmptyExtensionsAnswerIsAskedOnceMore() = runTest {
        server.enqueue(MockResponse.Builder().body(NO_EXTENSIONS).build())
        answer("getOpenSubsonicExtensions")
        assertEquals(6, client().extensionsWithRetry().size)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aFailedExtensionsAnswerIsAskedOnceMore() = runTest {
        server.enqueue(MockResponse.Builder().code(503).build())
        answer("getOpenSubsonicExtensions")
        assertEquals(6, client().extensionsWithRetry().size)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aListedExtensionsAnswerIsAskedOnce() = runTest {
        answer("getOpenSubsonicExtensions")
        assertEquals(6, client().extensionsWithRetry().size)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun parsesEachFixture() = runTest {
        val c = client()

        answer("ping")
        val info = c.ping()
        assertEquals("navidrome", info.type)
        assertTrue(info.openSubsonic)

        answer("getOpenSubsonicExtensions")
        assertEquals(6, c.extensions().size)

        answer("getUser")
        assertTrue(c.user("winters").adminRole)

        answer("getAlbumList2")
        val albums = c.albumList(AlbumListType.NEWEST, 2)
        assertEquals(2, albums.size)
        assertEquals("27olR01OlsFec4YYFzCF6M", albums.first().id)

        answer("getAlbum")
        val album = c.album("7wsVynyqPtHmsFWz6wUDCj")
        assertEquals("Nightcall", album.name)
        assertEquals("flac", album.song.first().suffix)

        answer("getArtist")
        assertEquals(1, c.artist("1mNJ8hAlbt4jJc2dFaf38y").album.size)

        answer("getArtists")
        val index = c.artists()
        assertEquals(2, index.size)
        assertTrue(index.all { it.artist.size == 2 })

        answer("getStarred2")
        assertEquals(2, c.starred().song.size)
    }

    @Test
    fun error40IsWrongCredentials() = runTest {
        answer("error40")
        assertThrowsAsync<SubsonicException.WrongCredentials> { client().ping() }
    }

    @Test
    fun error70IsNotFound() = runTest {
        answer("error70")
        assertThrowsAsync<SubsonicException.NotFound> { client().album("missing") }
    }

    @Test
    fun htmlIsNotSubsonic() = runTest {
        server.enqueue(MockResponse.Builder().body("<html><body>Welcome</body></html>").build())
        assertThrowsAsync<SubsonicException.NotSubsonic> { client().ping() }
    }

    // An answer of the wrong shape throws only SubsonicException, so callers
    // that catch it see every way an answer can be wrong.
    @Test
    fun anAnswerOfTheWrongShapeIsASubsonicException() = runTest {
        val shapes = listOf(
            // Not an object at all, or its "subsonic-response" is not one.
            "[1, 2]" to SubsonicException.NotSubsonic::class,
            """{"subsonic-response": "ok"}""" to SubsonicException.NotSubsonic::class,
            // A status or error that is not a value.
            """{"subsonic-response": {"status": {"ok": true}}}""" to SubsonicException.Server::class,
            """{"subsonic-response": {"status": "failed", "error": [40]}}""" to SubsonicException.Server::class,
            """{"subsonic-response": {"status": "failed", "error": {"code": {}, "message": []}}}""" to SubsonicException.Server::class,
            // An "ok" answer whose album does not read as one.
            """{"subsonic-response": {"status": "ok", "album": "Nightcall"}}""" to SubsonicException.Server::class,
            """{"subsonic-response": {"status": "ok", "album": {"id": "a", "song": {"id": 1}}}}""" to SubsonicException.Server::class,
        )
        for ((body, expected) in shapes) {
            server.enqueue(MockResponse.Builder().body(body).build())
            val thrown = runCatching { client().album("a") }.exceptionOrNull()
            assertTrue("$body threw $thrown", expected.isInstance(thrown))
        }
    }

    @Test
    fun http404IsNotSubsonic() = runTest {
        server.enqueue(MockResponse.Builder().code(404).body("Not found").build())
        assertThrowsAsync<SubsonicException.NotSubsonic> { client().ping() }
    }

    // A tunnel's error page while the server behind it restarts is the
    // server being busy, not a wrong address; a 404 still is.
    @Test
    fun aProxysBadGatewayIsTheServerBeingBusy() = runTest {
        server.enqueue(MockResponse.Builder().code(502).body("<html>Bad gateway</html>").build())
        server.enqueue(MockResponse.Builder().code(404).body("Not found").build())
        val busy = runCatching { client().ping() }.exceptionOrNull() as SubsonicException.NotSubsonic
        assertEquals(502, busy.status)
        assertTrue(busy.serverBusy)
        val wrong = runCatching { client().ping() }.exceptionOrNull() as SubsonicException.NotSubsonic
        assertFalse(wrong.serverBusy)
    }

    @Test
    fun deadServerIsUnreachable() = runTest {
        val c = client()
        server.close()
        assertThrowsAsync<SubsonicException.Unreachable> { c.ping() }
    }

    @Test
    fun searchSendsCounts() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","searchResult3":{}}}""").build())
        val result = client().search("portishead")
        assertTrue(result.album.isEmpty())
        val url = server.takeRequest().url
        assertEquals("portishead", url.queryParameter("query"))
        listOf("artistCount", "albumCount", "songCount").forEach { assertTrue(it, url.queryParameter(it) != null) }
    }

    private fun answerOk() =
        server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build())

    @Test
    fun starSendsEveryId() = runTest {
        answerOk()
        client().star(listOf("a1", "b2", "c3"))
        val url = server.takeRequest().url
        assertEquals("/rest/star", url.encodedPath)
        assertEquals(listOf("a1", "b2", "c3"), url.queryParameterValues("id"))
        assertNotNull(url.queryParameter("t"))
    }

    @Test
    fun unstarSendsEveryId() = runTest {
        answerOk()
        client().unstar(listOf("a1", "b2"))
        val url = server.takeRequest().url
        assertEquals("/rest/unstar", url.encodedPath)
        assertEquals(listOf("a1", "b2"), url.queryParameterValues("id"))
    }

    @Test
    fun albumsAndArtistsStarAndUnstarByTheirOwnParameter() = runTest {
        repeat(4) { answerOk() }
        val c = client()
        c.starAlbums(listOf("al1", "al2"))
        c.unstarAlbums(listOf("al1"))
        c.starArtists(listOf("ar1", "ar2"))
        c.unstarArtists(listOf("ar2"))
        val calls = List(4) { server.takeRequest().url }
        assertEquals(listOf("/rest/star", "/rest/unstar", "/rest/star", "/rest/unstar"), calls.map { it.encodedPath })
        assertEquals(listOf("al1", "al2"), calls[0].queryParameterValues("albumId"))
        assertEquals(listOf("al1"), calls[1].queryParameterValues("albumId"))
        assertEquals(listOf("ar1", "ar2"), calls[2].queryParameterValues("artistId"))
        assertEquals(listOf("ar2"), calls[3].queryParameterValues("artistId"))
        // Never as a song id, which would star something else.
        calls.forEach { assertTrue(it.queryParameterValues("id").isEmpty()) }
    }

    @Test
    fun scrobbleSendsTheStartAndKind() = runTest {
        answerOk()
        answerOk()
        val c = client()
        c.scrobble("p6sB", 1_790_000_000_123, submission = true)
        c.scrobble("p6sB", 1_790_000_300_000, submission = false)
        val played = server.takeRequest().url
        assertEquals("/rest/scrobble", played.encodedPath)
        assertEquals("p6sB", played.queryParameter("id"))
        assertEquals("1790000000123", played.queryParameter("time"))
        assertEquals("true", played.queryParameter("submission"))
        assertEquals("false", server.takeRequest().url.queryParameter("submission"))
    }

    @Test
    fun aRefusedStarIsAnError() = runTest {
        answer("error70")
        assertThrowsAsync<SubsonicException.NotFound> { client().star(listOf("missing")) }
    }

    @Test
    fun aScrobbleToADeadServerIsUnreachable() = runTest {
        val c = client()
        server.close()
        assertThrowsAsync<SubsonicException.Unreachable> { c.scrobble("p6sB", 0, submission = true) }
    }

    @Test
    fun aPlaylistsPathsComeInItsOrder() = runTest {
        val body = """{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p1","name":"Late night","entry":[""" +
            """{"id":"s2","title":"Two","path":"Radiohead/OK Computer/02 - Two.flac"},{"id":"s1","title":"One"}]}}}"""
        server.enqueue(MockResponse.Builder().body(body).build())
        val paths = client().playlistPaths("p1")
        assertEquals(listOf(SongPath("s2", "Radiohead/OK Computer/02 - Two.flac"), SongPath("s1", null)), paths)
        assertEquals("p1", server.takeRequest().url.queryParameter("id"))
    }

    @Test
    fun subPathBaseKeepsItsPath() = runTest {
        answer("ping")
        client("/music/").ping()
        assertEquals("/music/rest/ping", server.takeRequest().url.encodedPath)
    }
}
