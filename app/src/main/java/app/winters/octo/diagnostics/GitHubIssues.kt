package app.winters.octo.diagnostics

import app.winters.octo.connection.letGo
import app.winters.octo.connection.phoneTls
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

data class FoundIssue(val number: Long, val state: String, val reason: String?, val url: String)

sealed interface IssueLookup {
    // No issue: a new one opens.
    data object None : IssueLookup

    // An open issue for this crash: the details go in as a comment.
    data class Open(val number: Long, val url: String) : IssueLookup

    // A closed issue a maintainer decided (a duplicate, or not planned): also a comment.
    data class Comment(val number: Long, val url: String) : IssueLookup

    // Closed issues only: a new issue that says it looks like #number again.
    data class LooksLike(val number: Long) : IssueLookup
}

object GitHubIssues {
    const val LIMIT_SECONDS = 3L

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

    // The search through a plain client with the phone's trust (never the app's,
    // whose headers belong to the person's server), cut off at three seconds.
    suspend fun lookup(signature: String, repo: String, http: OkHttpClient? = null): IssueLookup = withContext(Dispatchers.IO) {
        val own = if (http == null) {
            OkHttpClient.Builder()
                .phoneTls()
                .callTimeout(LIMIT_SECONDS, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
        } else {
            null
        }
        try {
            runCatching {
                val url = "https://api.github.com/search/issues".toHttpUrl().newBuilder()
                    .addQueryParameter("q", "$signature repo:$repo is:issue")
                    .build()
                val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").header("User-Agent", "Octo").build()
                val client = own ?: http!!.newBuilder().callTimeout(LIMIT_SECONDS, TimeUnit.SECONDS).followRedirects(false).build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) decide(parse(response.body.string(), repo)) else IssueLookup.None
                }
            }.getOrDefault(IssueLookup.None)
        } finally {
            own?.letGo()
        }
    }
}
