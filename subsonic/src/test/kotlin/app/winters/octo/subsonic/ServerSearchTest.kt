package app.winters.octo.subsonic

import app.winters.octo.subsonic.gateway.AUTHENTIK_PAGE
import app.winters.octo.subsonic.gateway.HTML
import app.winters.octo.subsonic.gateway.PING
import app.winters.octo.subsonic.gateway.gatewayFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

class ServerSearchTest {
    private val root = Json.parseToJsonElement(gatewayFixture("address-search.json").readText()).jsonObject
    private val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    private val servers = ArrayList<MockWebServer>()

    @After
    fun close() {
        servers.forEach(MockWebServer::close)
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun hosts(key: String) = root.getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private fun look(text: String): AddressLook =
        AddressLook(AddressAnswer.valueOf(text.substringBefore('>')), text.substringAfter('>', "").ifEmpty { null }?.toHttpUrl())

    private fun searchOf(case: JsonObject) = addressSearch(
        case.text("typed"),
        Scheme.valueOf(case.text("scheme")),
        SchemeSource.valueOf(case.text("source")),
        case.getValue("kept").jsonArray.map { it.jsonPrimitive.content.toHttpUrl() },
        case.getValue("plainRefused").jsonPrimitive.boolean,
    )

    @Test
    fun homeAndPublicAddressesMatchTheSharedFile() {
        hosts("home").forEach { assertTrue(it, isPrivateHost("http://$it/".toHttpUrl())) }
        hosts("public").forEach { assertFalse(it, isPrivateHost("http://$it/".toHttpUrl())) }
    }

    @Test
    fun theSchemeShownWhileTypingMatchesTheSharedFile() {
        root.getValue("automatic").jsonObject.forEach { (typed, scheme) -> assertEquals(typed, Scheme.valueOf(scheme.jsonPrimitive.content), automaticScheme(typed)) }
    }

    @Test
    fun whereTheSchemeComesFromAfterTypingMatchesTheSharedFile() {
        for (case in root.getValue("typing").jsonArray.map { it.jsonObject }) {
            val named = case.getValue("named").takeIf { it !is JsonNull }?.let { Scheme.valueOf(it.jsonPrimitive.content) }
            val after = SchemeSource.valueOf(case.text("source")).afterTyping(case.text("rest"), named, Scheme.valueOf(case.text("scheme")))
            assertEquals(case.toString(), case.text("then"), after.name)
        }
    }

    @Test
    fun everySearchMatchesTheSharedFile() {
        for (case in root.getValue("searches").jsonArray.map { it.jsonObject }) {
            val name = case.text("name")
            val search = searchOf(case)
            if (case.getValue("tries") is JsonNull) {
                assertNull(name, search)
                continue
            }
            assertEquals(name, case.getValue("tries").jsonArray.map { it.jsonPrimitive.content }, search!!.tries.map(HttpUrl::toString))
            val looks = case.getValue("looks").jsonObject.entries.associate { it.key.toHttpUrl() to look(it.value.jsonPrimitive.content) }
            val settled = search.settle(looks)
            assertEquals(name, case["kind"]?.jsonPrimitive?.contentOrNull, settled?.let { it::class.simpleName })
            assertEquals(name, case["url"]?.jsonPrimitive?.contentOrNull, settled?.url?.toString())
        }
    }

    @Test
    fun aBetterPlaceIsWaitedForOnlyAMoment() = runTest {
        val search = addressSearch("192.168.1.50", Scheme.Http, SchemeSource.Automatic)!!
        val found = search.run { url -> if (url.port == 5274) AddressLook(AddressAnswer.Music) else awaitCancellation() }
        assertEquals(AddressResult.Found("http://192.168.1.50:5274/".toHttpUrl()), found)
        assertEquals(BETTER_ANSWER_MS, testScheduler.currentTime)
    }

    @Test
    fun httpsAcrossTheInternetIsAlwaysWaitedFor() = runTest {
        val https = CompletableDeferred<AddressLook>()
        val search = addressSearch("music.example.com:5274", Scheme.Https, SchemeSource.Automatic)!!
        var asked = 0
        val found = search.run { url ->
            asked++
            if (url.isHttps) https.await() else AddressLook(AddressAnswer.Music).also { kotlinx.coroutines.delay(60_000); https.complete(AddressLook(AddressAnswer.Guarded)) }
        }
        assertEquals(2, asked)
        assertEquals(AddressResult.Found("https://music.example.com:5274/".toHttpUrl()), found)
    }

    private fun serve(answer: MockResponse): HttpUrl {
        val server = MockWebServer().also(servers::add)
        server.start()
        repeat(4) { server.enqueue(answer) }
        return server.url("/")
    }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    @Test
    fun theQuestionNamesNobody() = runBlocking {
        val base = serve(json("""{"subsonic-response":{"status":"failed","error":{"code":10,"message":"missing parameter: 'u'"}}}"""))
        assertEquals(AddressLook(AddressAnswer.Music), lookAt(base, http))
        val asked = servers.single().takeRequest()
        assertEquals(setOf("v", "c", "f"), asked.url.queryParameterNames)
        assertNull(asked.headers["Authorization"])
        assertNull(asked.headers["Cookie"])
    }

    @Test
    fun aPlainServerAskedOverHttpsIsNotTakenForOneThatSpeaksIt() = runBlocking {
        val plain = serve(json(PING))
        assertEquals(AddressAnswer.Nothing, lookAt(plain.newBuilder().scheme("https").build(), http).answer)
    }

    @Test
    fun whatElseCanAnswer() = runBlocking {
        assertEquals(AddressAnswer.Other, lookAt(serve(MockResponse.Builder().addHeader("Content-Type", HTML).body("<html>My router</html>").build()), http).answer)
        assertEquals(AddressAnswer.Other, lookAt(serve(MockResponse.Builder().code(404).build()), http).answer)
        assertEquals(AddressAnswer.Guarded, lookAt(serve(MockResponse.Builder().code(401).addHeader("Content-Type", HTML).body(AUTHENTIK_PAGE).build()), http).answer)
        assertEquals(AddressAnswer.Guarded, lookAt(serve(MockResponse.Builder().code(502).build()), http).answer)
        assertEquals(AddressAnswer.Nothing, lookAt("http://127.0.0.1:1/".toHttpUrl(), http).answer)
    }

    @Test
    fun onlyACertificateOrAnAlertCountsAsHttpsStandingThere() {
        assertTrue(metTls(SSLHandshakeException("no").initCause(java.security.cert.CertificateException("self-signed"))))
        assertTrue(metTls(SSLHandshakeException("Received fatal alert: certificate_required")))
        assertTrue(metTls(SSLException("Read error: TLSV13_ALERT_CERTIFICATE_REQUIRED")))
        assertTrue(metTls(IOException("first address").apply { addSuppressed(SSLHandshakeException("Received fatal alert: handshake_failure")) }))
        assertFalse(metTls(SSLException("Unsupported or unrecognized SSL message")))
        assertFalse(metTls(SSLHandshakeException("Remote host terminated the handshake")))
    }
}
