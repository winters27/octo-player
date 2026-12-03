package app.winters.octo.subsonic

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

// What the server answered: the status, the start of the body, and the two
// headers that matter.
class CrashAnswer(val code: Int, val body: String, val retryAfterHeader: String?, val location: String?)

// POST {server}/api/apps/crash-reports?<signed>. `sign` adds the server's
// sign-in to an address (SubsonicClient.signed), with a fresh salt on every
// call. Redirects are never followed; a 3xx whose Location is the request's own
// https twin (the same host and path over https on 443) is sent once more
// there, built from the unsigned address and signed again.
class CrashUpload(http: OkHttpClient, private val sign: (HttpUrl) -> HttpUrl) {
    private val http = prepared(http)

    // Blocking; throws IOException when the server cannot be reached (an SSL
    // failure is an SSLException).
    @Throws(IOException::class)
    fun post(base: HttpUrl, json: String): CrashAnswer {
        val plain = base.newBuilder().addPathSegment("api").addPathSegment("apps").addPathSegment("crash-reports").build()
        val first = send(plain, json)
        if (first.code !in 300..399) return first
        val target = first.location?.let { plain.resolve(it) } ?: return first
        val twin = httpsTwin(plain)
        if (twin == null || origin(target) != twin || target.encodedPath != plain.encodedPath) return first
        return send(plain.newBuilder().scheme("https").port(443).build(), json)
    }

    private fun send(url: HttpUrl, json: String): CrashAnswer {
        val request = Request.Builder()
            .url(sign(url))
            .header("Accept", "application/json")
            .post(json.toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { response ->
            val body = if (response.isRedirect) "" else response.peekBody(MAX_BODY).string()
            return CrashAnswer(response.code, body, response.header("Retry-After"), response.header("Location"))
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val MAX_BODY = 64L * 1024

        // The client for a crash upload: the app's own (pins, gateway headers,
        // device id) with its own timeouts and no redirects.
        fun prepared(http: OkHttpClient): OkHttpClient = http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
