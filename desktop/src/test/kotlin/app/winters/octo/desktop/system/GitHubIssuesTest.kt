package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GitHubIssuesTest {
    private fun item(n: Int, state: String, reason: String? = null, url: String = "https://github.com/o/r/issues/$n", pr: Boolean = false) =
        """{"html_url":"$url","number":$n,"state":"$state"${reason?.let { ""","state_reason":"$it"""" }.orEmpty()}${if (pr) ""","pull_request":{}""" else ""}}"""

    private fun body(vararg items: String) = """{"items":[${items.joinToString(",")}]}"""

    @Test
    fun theOpenMatchWinsThenTheHighestDeclinedClosedOneComments() {
        val open = GitHubIssues.decide(GitHubIssues.parse(body(item(9, "closed", "not_planned"), item(7, "open"), item(5, "open")), "o/r"))
        assertEquals(IssueLookup.Open(5, "https://github.com/o/r/issues/5"), open)
        val closed = GitHubIssues.decide(GitHubIssues.parse(body(item(3, "closed", "not_planned"), item(8, "closed", "duplicate"), item(9, "closed", "completed")), "o/r"))
        assertEquals(IssueLookup.Comment(8, "https://github.com/o/r/issues/8"), closed)
    }

    @Test
    fun aClosedMatchThatWasNotDeclinedLooksLikeAgain() {
        val found = GitHubIssues.decide(GitHubIssues.parse(body(item(3, "closed", "completed"), item(6, "closed", "completed")), "o/r"))
        assertEquals(IssueLookup.LooksLike(6), found)
    }

    @Test
    fun pullRequestsAndMovedLinksAreLeftOut() {
        val parsed = GitHubIssues.parse(body(item(4, "open", pr = true), item(5, "open", url = "https://github.com/other/place/issues/5"), item(6, "open")), "o/r")
        assertEquals(listOf(6L), parsed.map { it.number })
    }

    @Test
    fun theSearchHasNoBodyFilterNoSignInAndAnythingBrokenFindsNothing() {
        val request = GitHubIssues.request("0123456789abcdef", "o/r")
        assertEquals("0123456789abcdef repo:o/r is:issue", request.url.queryParameter("q"))
        assertEquals(null, request.header("Authorization"))
        assertEquals("application/vnd.github+json", request.header("Accept"))
        assertEquals(IssueLookup.None, GitHubIssues.lookup("0123456789abcdef", "o/r") { null })
        assertEquals(IssueLookup.None, GitHubIssues.lookup("0123456789abcdef", "o/r") { "not json" })
        assertEquals(IssueLookup.None, GitHubIssues.lookup("0123456789abcdef", "o/r") { error("timeout") })
        assertEquals(IssueLookup.Open(5, "https://github.com/o/r/issues/5"), GitHubIssues.lookup("0123456789abcdef", "o/r") { body(item(5, "open")) })
    }

    @Test
    fun sharesOneConfiguredHttpClientAcrossLookups() {
        assertSame(GitHubIssues.http, GitHubIssues.http)
        assertFalse(GitHubIssues.http.followRedirects)
        assertEquals((GitHubIssues.LIMIT_SECONDS * 1_000L).toInt(), GitHubIssues.http.callTimeoutMillis)
        val source = File("src/main/kotlin/app/winters/octo/desktop/system/IssueLookup.kt").readText()
        assertFalse("send() must reuse shared client instead of allocating OkHttpClient()", source.contains("OkHttpClient().newBuilder()"))
    }
}
