package app.winters.octo.subsonic

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class CrashUploadTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private var signs = 0
    private val sign: (HttpUrl) -> HttpUrl = { it.newBuilder().addQueryParameter("s", (++signs).toString()).build() }

    private fun reply(request: Request, code: Int, location: String? = null) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("m")
        .apply { location?.let { header("Location", it) } }
        .body("""{"stored":true}""".toResponseBody(null)).build()

    @Test
    fun theReportIsPostedSignedToTheCrashPathWithTheJsonBody() {
        server.enqueue(MockResponse.Builder().code(200).body("""{"stored":true}""").build())
        val answer = CrashUpload(OkHttpClient(), sign).post(server.url("/"), """{"id":"x"}""")
        assertEquals(200, answer.code)
        assertEquals("""{"stored":true}""", answer.body)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/apps/crash-reports", request.url.encodedPath)
        assertEquals("1", request.url.queryParameter("s"))
        assertEquals("""{"id":"x"}""", request.body!!.utf8())
        assertEquals("application/json", request.headers["Accept"])
    }

    @Test
    fun aRedirectToAnotherPlaceIsReturnedNotFollowed() {
        server.enqueue(MockResponse.Builder().code(301).addHeader("Location", "http://elsewhere.example/api/apps/crash-reports").build())
        val answer = CrashUpload(OkHttpClient(), sign).post(server.url("/"), "{}")
        assertEquals(301, answer.code)
        assertEquals("", answer.body)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun theRetryAfterHeaderIsPassedOn() {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120").body("{}").build())
        assertEquals("120", CrashUpload(OkHttpClient(), sign).post(server.url("/"), "{}").retryAfterHeader)
    }

    @Test
    fun theUploadsClientFollowsNoRedirectAndHasItsOwnTimeouts() {
        val client = CrashUpload.prepared(OkHttpClient())
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(10_000, client.connectTimeoutMillis)
        assertEquals(60_000, client.callTimeoutMillis)
    }

    @Test
    fun aRedirectToTheHttpsTwinIsPostedOnceMoreSignedAgainFromTheUnsignedAddress() {
        for (code in listOf(301, 302, 307, 308)) {
            val seen = ArrayList<HttpUrl>()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                seen.add(request.url)
                if (request.url.isHttps) {
                    reply(request, 200)
                } else {
                    reply(request, code, "https://music.example.com/api/apps/crash-reports?stale=1")
                }
            }.build()
            signs = 0
            val answer = CrashUpload(http, sign).post("http://music.example.com/".toHttpUrl(), "{}")
            assertEquals("code $code", 200, answer.code)
            assertEquals("code $code", 2, seen.size)
            assertEquals("code $code", "http://music.example.com/api/apps/crash-reports?s=1", seen[0].toString())
            assertEquals("code $code", "https://music.example.com/api/apps/crash-reports?s=2", seen[1].toString())
        }
    }

    @Test
    fun aRedirectToAnotherHostOrPathOrARelativeOneIsNotFollowed() {
        for (location in listOf(
            "https://other.example.com/api/apps/crash-reports",
            "https://music.example.com/login",
            "/api/apps/crash-reports",
            "https://music.example.com:8443/api/apps/crash-reports",
        )) {
            var requests = 0
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                requests++
                reply(chain.request(), 302, location)
            }.build()
            val answer = CrashUpload(http, sign).post("http://music.example.com/".toHttpUrl(), "{}")
            assertEquals(location, 302, answer.code)
            assertEquals(location, 1, requests)
        }
    }

    @Test
    fun anHttpsMainAddressIsNeverGivenATwin() {
        var requests = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            reply(chain.request(), 301, "https://music.example.com/api/apps/crash-reports")
        }.build()
        assertEquals(301, CrashUpload(http, sign).post("https://music.example.com/".toHttpUrl(), "{}").code)
        assertEquals(1, requests)
    }

    @Test
    fun aServerThatCannotBeReachedThrows() {
        val url = server.url("/")
        server.close()
        assertThrows(IOException::class.java) { CrashUpload(OkHttpClient(), sign).post(url, "{}") }
    }
}
