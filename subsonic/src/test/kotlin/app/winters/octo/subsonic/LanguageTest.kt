package app.winters.octo.subsonic

import app.winters.octo.subsonic.gateway.GatewayCookies
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

// The app's language goes to its own server on every request, the first sign-in and the family
// page included, and to no other host; the words a server answers with keep the language it
// answered in (Content-Language, English when it says none).
class LanguageTest {
    private val own = MockWebServer()
    private val other = MockWebServer()

    @Before
    fun start() {
        own.start()
        other.start()
        RequestLanguage.code = "ru"
    }

    @After
    fun stop() {
        RequestLanguage.code = ServerWords.ENGLISH
        own.close()
        other.close()
    }

    private fun ok(payload: String, language: String? = null) = own.enqueue(
        MockResponse.Builder()
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true,$payload}}""")
            .apply { language?.let { addHeader("Content-Language", it) } }
            .build(),
    )

    private fun client(http: OkHttpClient = OkHttpClient()) = SubsonicClient(own.url("/"), Credentials("alex", "secret"), http)

    @Test
    fun aClientWithNoServerScopeYetStillSaysTheLanguage() = runBlocking {
        ok(""""importAction":{"ok":true,"message":"Прочитано."}""", language = "ru-RU")
        val answer = client().importText("Список", "Кино - Группа крови")
        assertEquals("ru", own.takeRequest().headers[LANGUAGE_HEADER])
        assertEquals(ServerWords("Прочитано.", "ru"), answer.message)
    }

    @Test
    fun theLanguageFollowsTheApp() = runBlocking {
        ok(""""imports":{"lists":[],"trickle":{"state":"idle","label":"Nothing to fetch"}}""")
        RequestLanguage.code = "en"
        val overview = client().imports()
        assertEquals("en", own.takeRequest().headers[LANGUAGE_HEADER])
        assertEquals(ServerWords("Nothing to fetch", "en"), overview.trickle.label)
    }

    @Test
    fun theServersHeadersCarryItToItsOwnAddressesOnly() {
        val scope = HeaderScope(setOf(origin(own.url("/"))), emptyMap(), setOf(origin(own.url("/"))), GatewayCookies(), DeviceIdentity("6f1c2a9e-1111-4222-8333-944455556666", "Pixel 9"))
        val http = OkHttpClient.Builder().serverHeaders { scope }.build()
        own.enqueue(MockResponse.Builder().body("ok").build())
        other.enqueue(MockResponse.Builder().body("ok").build())
        http.newCall(Request.Builder().url(own.url("/rest/stream")).build()).execute().close()
        http.newCall(Request.Builder().url(other.url("/cover.jpg")).build()).execute().close()
        assertEquals("ru", own.takeRequest().headers[LANGUAGE_HEADER])
        assertNull(other.takeRequest().headers[LANGUAGE_HEADER])
    }

    @Test
    fun aClientNeverTellsAnotherHost() {
        other.enqueue(MockResponse.Builder().body("ok").build())
        val http = OkHttpClient().speakingTo(own.url("/"))
        http.newCall(Request.Builder().url(other.url("/x")).build()).execute().close()
        assertNull(other.takeRequest().headers[LANGUAGE_HEADER])
    }

    @Test
    fun joiningWithAnInviteSaysTheLanguage() = runBlocking {
        own.enqueue(MockResponse.Builder().body("""{"username":"alex"}""").build())
        FamilyWeb(own.url("/"), OkHttpClient()).join("tok", "a long password", "Alex")
        assertEquals("ru", own.takeRequest().headers[LANGUAGE_HEADER])
    }

    @Test
    fun anErrorKeepsTheServersWordsAndTheirLanguage() = runBlocking {
        own.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Language", "ru")
                .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"Нельзя."}}}""")
                .build(),
        )
        try {
            client().imports()
            fail("A refusal must not pass")
        } catch (e: SubsonicException) {
            assertEquals(ServerWords("Нельзя.", "ru"), e.words)
        }
    }

    @Test
    fun theLanguageIsItsPrimarySubtag() {
        assertEquals("ru", primaryLanguage("ru-RU, en;q=0.8"))
        assertEquals("en", primaryLanguage(" EN_gb "))
        assertEquals("en", primaryLanguage(null))
        assertEquals("en", primaryLanguage(""))
        assertEquals(true, ServerWords("x", "ru").speaks("RU-ru"))
    }

    @Test
    fun wordsReadAsPlainTextInEitherLanguage() {
        val json = Json { ignoreUnknownKeys = true }
        val read = json.readingWordsIn("ru").decodeFromString(ImportAnswer.serializer(), """{"ok":true,"message":"Готово."}""")
        assertEquals(ServerWords("Готово.", "ru"), read.message)
        assertEquals(ServerWords("Done."), json.decodeFromString(ImportAnswer.serializer(), """{"ok":true,"message":"Done."}""").message)
        assertEquals("\"Done.\"", json.encodeToString(ServerWords.serializer(), ServerWords("Done.")))
    }
}
