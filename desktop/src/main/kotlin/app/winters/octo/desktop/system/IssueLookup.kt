package app.winters.octo.desktop.system

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class FoundIssue(val number: Long, val state: String, val reason: String?, val url: String)

sealed interface IssueLookup {
    data object None : IssueLookup

    // An open issue: the details go there as a comment.
    data class Open(val number: Long, val url: String) : IssueLookup

    // A closed issue a maintainer decided (a duplicate, or not planned): also a comment.
    data class Comment(val number: Long, val url: String) : IssueLookup

    // Closed issues only: a new issue that says it looks like #number again.
    data class LooksLike(val number: Long) : IssueLookup
}

object GitHubIssues {
    const val LIMIT_SECONDS = 3L

    fun searchUrl(signature: String, repo: String): HttpUrl =
        "https://api.github.com/search/issues".toHttpUrl().newBuilder()
            .addQueryParameter("q", "$signature repo:$repo is:issue")
            .build()

    fun parse(body: String, repo: String): List<FoundIssue> {
        val items = runCatching { Json.parseToJsonElement(body).jsonObject["items"]?.jsonArray }.getOrNull() ?: return emptyList()
        val prefix = "https://github.com/$repo/issues/"
        return items.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            if (o["pull_request"] != null) return@mapNotNull null
            val number = (o["number"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val url = (o["html_url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            if (url != prefix + number) return@mapNotNull null
            val state = (o["state"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            FoundIssue(number, state, (o["state_reason"] as? JsonPrimitive)?.contentOrNull, url)
        }
    }

    fun decide(found: List<FoundIssue>): IssueLookup {
        found.filter { it.state == "open" }.minByOrNull { it.number }?.let { return IssueLookup.Open(it.number, it.url) }
        found.filter { it.state == "closed" && (it.reason == "duplicate" || it.reason == "not_planned") }
            .maxByOrNull { it.number }?.let { return IssueLookup.Comment(it.number, it.url) }
        found.filter { it.state == "closed" }.maxByOrNull { it.number }?.let { return IssueLookup.LooksLike(it.number) }
        return IssueLookup.None
    }

    // The request, with no sign-in of any kind.
    fun request(signature: String, repo: String): Request =
        Request.Builder().url(searchUrl(signature, repo)).header("Accept", "application/vnd.github+json").header("User-Agent", "Octo").build()

    internal val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(LIMIT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    private fun send(request: Request): String? =
        http.newCall(request).execute().use { if (it.isSuccessful) it.body.string() else null }

    // Blocking: callers run it off the window's thread.
    fun lookup(signature: String, repo: String, get: (Request) -> String? = ::send): IssueLookup =
        runCatching { get(request(signature, repo))?.let { decide(parse(it, repo)) } ?: IssueLookup.None }.getOrDefault(IssueLookup.None)
}
