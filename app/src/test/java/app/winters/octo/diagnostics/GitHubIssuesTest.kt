package app.winters.octo.diagnostics

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val REPO = "winters27/octo-player"

class GitHubIssuesTest {
    private val web = MockWebServer()

    @After
    fun stop() = web.close()

    private fun item(number: Long, state: String, reason: String? = null, url: String = "https://github.com/$REPO/issues/$number", pull: Boolean = false) =
        buildString {
            append("""{"number":$number,"state":"$state","html_url":"$url"""")
            if (reason != null) append(""","state_reason":"$reason"""")
            if (pull) append(""","pull_request":{}""")
            append("}")
        }

    private fun body(vararg items: String) = """{"total_count":${items.size},"items":[${items.joinToString(",")}]}"""

    private fun found(vararg items: String) = GitHubIssues.parse(body(*items), REPO)

    @Test
    fun theLowestNumberedOpenIssueIsTheOneToCommentOn() {
        val pick = GitHubIssues.decide(found(item(30, "open"), item(12, "open"), item(40, "closed", "completed")))
        assertEquals(IssueLookup.Open(12, "https://github.com/$REPO/issues/12"), pick)
    }

    @Test
    fun withNoOpenOneTheHighestDuplicateOrNotPlannedClosedOneTakesTheComment() {
        val pick = GitHubIssues.decide(found(item(5, "closed", "duplicate"), item(9, "closed", "not_planned"), item(20, "closed", "completed")))
        assertEquals(IssueLookup.Comment(9, "https://github.com/$REPO/issues/9"), pick)
    }

    @Test
    fun withOnlyCompletedClosedOnesANewIssueSaysItLooksLikeTheHighest() {
        assertEquals(IssueLookup.LooksLike(20), GitHubIssues.decide(found(item(5, "closed", "completed"), item(20, "closed", "completed"), item(7, "closed"))))
    }

    @Test
    fun nothingFoundIsNone() {
        assertEquals(IssueLookup.None, GitHubIssues.decide(emptyList()))
    }

    @Test
    fun pullRequestsAndForeignAddressesAreDropped() {
        val list = found(
            item(1, "open", pull = true),
            item(2, "open", url = "https://evil.example.com/$REPO/issues/2"),
            item(3, "open", url = "https://github.com/other/repo/issues/3"),
            item(4, "open", url = "https://github.com/$REPO/issues/4/../5"),
            item(6, "open"),
        )
        assertEquals(listOf(6L), list.map { it.number })
    }

    @Test
    fun garbageAndMissingFieldsAreNothing() {
        assertTrue(GitHubIssues.parse("not json", REPO).isEmpty())
        assertTrue(GitHubIssues.parse("""{"items":[1,"a",{"number":3}]}""", REPO).isEmpty())
        assertTrue(GitHubIssues.parse("""{"message":"rate limited"}""", REPO).isEmpty())
    }

    private fun client(): OkHttpClient {
        val base = web.url("/")
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val original = chain.request()
                val url = original.url.newBuilder().scheme("http").host(base.host).port(base.port).build()
                chain.proceed(original.newBuilder().url(url).build())
            }
            .build()
    }

    private fun lookup(signature: String = "0123456789abcdef") = runBlocking { GitHubIssues.lookup(signature, REPO, client()) }

    @Test
    fun theLookupAsksOnceWithTheSignatureAndNoCredentials() {
        web.enqueue(MockResponse.Builder().body(body(item(8, "open"))).build())
        web.start()
        assertEquals(IssueLookup.Open(8, "https://github.com/$REPO/issues/8"), lookup())
        val request = checkNotNull(web.takeRequest(10, TimeUnit.SECONDS))
        assertEquals("GET", request.method)
        assertEquals("/search/issues", request.url.encodedPath)
        assertEquals("0123456789abcdef repo:$REPO is:issue", request.url.queryParameter("q"))
        assertNull(request.headers["Authorization"])
        assertNull(request.headers["Cookie"])
        assertEquals(1, web.requestCount)
    }

    @Test
    fun aFailureIsNone() {
        web.enqueue(MockResponse.Builder().code(403).body("""{"message":"rate limit"}""").build())
        web.start()
        assertEquals(IssueLookup.None, lookup())
    }

    @Test
    fun aRedirectIsNotFollowed() {
        web.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:1/x").build())
        web.start()
        assertEquals(IssueLookup.None, lookup())
        assertEquals(1, web.requestCount)
    }

    @Test
    fun aSlowAnswerIsNoneAfterAboutThreeSeconds() {
        web.enqueue(MockResponse.Builder().body(body(item(8, "open"))).headersDelay(6, TimeUnit.SECONDS).build())
        web.start()
        val started = System.nanoTime()
        assertEquals(IssueLookup.None, lookup())
        val seconds = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) / 1000.0
        assertTrue("took $seconds s", seconds < 5.5)
    }
}
