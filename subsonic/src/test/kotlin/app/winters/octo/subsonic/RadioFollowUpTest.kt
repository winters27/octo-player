package app.winters.octo.subsonic

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// Octo's two-part radio against a pretend server: the first part is handed
// over while the follow-up is still on its way, the rest never repeats it,
// a lost answer is claimed again, and anything else falls back to one list.
class RadioFollowUpTest {
    private val server = MockWebServer()
    private val calls = CopyOnWriteArrayList<RecordedRequest>()
    private val http = OkHttpClient.Builder().retryOnConnectionFailure(false).build()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun client() = SubsonicClient(server.url("/"), Credentials("winters", "secret"), http)

    private fun song(id: String, title: String = id, artist: String = "Artist") = """{"id":"$id","title":"$title","artist":"$artist"}"""

    private fun similar(vararg songs: String, token: String? = null): MockResponse {
        val follow = token?.let { "\"octoFollowUp\":\"$it\"," }.orEmpty()
        return MockResponse.Builder()
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","similarSongs2":{$follow"song":[${songs.joinToString(",")}]}}}""")
            .build()
    }

    private val expired = MockResponse.Builder()
        .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"No such radio"}}}""")
        .build()

    private fun RecordedRequest.kind() = when {
        url.queryParameter("octoFollowUp") != null -> "followUp"
        url.queryParameter("octoProgressive") == "true" -> "start"
        else -> "whole"
    }

    private fun answer(start: () -> MockResponse, followUp: (Int) -> MockResponse, whole: () -> MockResponse = { similar() }) {
        val claims = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls += request
                return when (request.kind()) {
                    "followUp" -> followUp(claims.incrementAndGet())
                    "start" -> start()
                    else -> whole()
                }
            }
        }
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.yield()
        assertTrue("waited too long", what())
    }

    @Test
    fun aStartAsksForTwoPartsAndTheFollowUpSendsOnlyItsToken() = runBlocking {
        answer({ similar(song("h1"), token = "tok-1") }, { similar(song("r1")) })
        client().radioInParts("seed", 100, 50, progressive = true) { _, _ -> }
        val start = calls[0].url
        assertEquals("true", start.queryParameter("octoProgressive"))
        assertEquals("client", start.queryParameter("octoMix"))
        assertEquals("seed", start.queryParameter("id"))
        assertEquals("50", start.queryParameter("octoDiscovery"))
        val followUp = calls[1].url
        assertEquals("tok-1", followUp.queryParameter("octoFollowUp"))
        assertNull(followUp.queryParameter("id"))
        assertNull(followUp.queryParameter("octoProgressive"))
        assertEquals(listOf("start", "followUp"), calls.map { it.kind() })
    }

    @Test
    fun theFirstPartIsHandedOverWhileTheFollowUpIsStillOnItsWay() = runBlocking {
        val asked = CountDownLatch(1)
        val answerIt = CountDownLatch(1)
        val followUpAnswered = AtomicBoolean(false)
        answer({ similar(song("h1"), song("h2"), token = "tok-1") }, {
            asked.countDown()
            answerIt.await(10, TimeUnit.SECONDS)
            followUpAnswered.set(true)
            similar(song("r1"))
        })
        var handed: List<String> = emptyList()
        var partial = false
        var followUpWaiting = false
        val rest = withTimeout(30_000) {
            client().radioInParts("seed", 100, 50, progressive = true) { songs, isPartial ->
                handed = songs.map { it.id }
                partial = isPartial
                followUpWaiting = asked.await(10, TimeUnit.SECONDS) && !followUpAnswered.get()
                answerIt.countDown()
            }
        }
        assertEquals(listOf("h1", "h2"), handed)
        assertTrue(partial)
        assertTrue("the follow-up was asked at once and had not answered yet", followUpWaiting)
        assertEquals(listOf("r1"), rest.map { it.id })
    }

    @Test
    fun theRestLeavesOutTheFirstPartAndTheSeed() = runBlocking {
        answer({ similar(song("h1", "Halo", "Beyonce"), token = "tok-1") }, {
            similar(song("seed"), song("h1", "Halo", "Beyonce"), song("h1-copy", " halo ", "BEYONCE"), song("r1"), song("r1"))
        })
        val rest = client().radioInParts("seed", 100, 50, progressive = true) { _, _ -> }
        assertEquals(listOf("r1"), rest.map { it.id })
    }

    @Test
    fun aDroppedFollowUpIsClaimedAgainWithTheSameToken() = runBlocking {
        answer({ similar(song("h1"), token = "tok-1") }, { claim ->
            if (claim == 1) MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() else similar(song("r1"))
        })
        val rest = client().radioInParts("seed", 100, 50, progressive = true) { _, _ -> }
        assertEquals(listOf("r1"), rest.map { it.id })
        assertEquals(listOf("tok-1", "tok-1"), calls.mapNotNull { it.url.queryParameter("octoFollowUp") })
        assertFalse(calls.any { it.kind() == "whole" })
    }

    @Test
    fun anExpiredFollowUpFallsBackToOneListWithoutTheFirstPart() = runBlocking {
        answer({ similar(song("h1"), token = "tok-1") }, { expired }, { similar(song("h1"), song("r1")) })
        val rest = client().radioInParts("seed", 100, 50, progressive = true) { _, _ -> }
        assertEquals(listOf("r1"), rest.map { it.id })
        assertEquals(listOf("start", "followUp", "whole"), calls.map { it.kind() })
        val whole = calls.last().url
        assertEquals("seed", whole.queryParameter("id"))
        assertEquals("100", whole.queryParameter("count"))
        assertEquals("50", whole.queryParameter("octoDiscovery"))
        assertEquals("client", whole.queryParameter("octoMix"))
    }

    @Test
    fun anEmptyFollowUpFallsBackToOneListToo() = runBlocking {
        answer({ similar(song("h1"), token = "tok-1") }, { similar() }, { similar(song("r1")) })
        val rest = client().radioInParts("seed", 100, 50, progressive = true) { _, _ -> }
        assertEquals(listOf("r1"), rest.map { it.id })
        assertEquals(listOf("start", "followUp", "whole"), calls.map { it.kind() })
    }

    @Test
    fun anOldServerAnswersOneListAndIsNeverFollowedUp() = runBlocking {
        answer({ similar(song("w1")) }, { MockResponse.Builder().code(500).build() }, { similar(song("w1"), song("w2")) })
        var handed = emptyList<String>()
        var partial = true
        val rest = client().radioInParts("seed", 100, 50, progressive = true) { songs, isPartial ->
            handed = songs.map { it.id }
            partial = isPartial
        }
        assertEquals(listOf("w1"), handed)
        assertFalse(partial)
        assertTrue(rest.isEmpty())
        assertEquals(listOf("start"), calls.map { it.kind() })

        calls.clear()
        client().radioInParts("seed", 100, 50, progressive = false) { songs, isPartial ->
            handed = songs.map { it.id }
            partial = isPartial
        }
        assertEquals(listOf("w1", "w2"), handed)
        assertFalse(partial)
        assertEquals(listOf("whole"), calls.map { it.kind() })
    }

    @Test
    fun cancellingTheRadioStopsItsFollowUp() = runBlocking {
        val asked = CountDownLatch(1)
        val answerIt = CountDownLatch(1)
        answer({ similar(song("h1"), token = "tok-1") }, {
            asked.countDown()
            answerIt.await(10, TimeUnit.SECONDS)
            expired
        })
        val handed = CompletableDeferred<Unit>()
        var rest: List<Song>? = null
        val radio = launch(Dispatchers.IO) {
            rest = client().radioInParts("seed", 100, 50, progressive = true) { _, _ -> handed.complete(Unit) }
        }
        handed.await()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        radio.cancel()
        radio.join()
        waitFor { http.dispatcher.runningCallsCount() == 0 }
        answerIt.countDown()
        assertTrue(radio.isCancelled)
        assertNull(rest)
        assertFalse(calls.any { it.kind() == "whole" })
    }

    @Test
    fun theFollowUpWaitsLongerThanTheServerHoldsIt() {
        val short = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        val client = SubsonicClient(server.url("/"), Credentials("winters", "secret"), short)
        assertTrue(client.radioFollowUpHttp.readTimeoutMillis >= 30_000)
    }
}
