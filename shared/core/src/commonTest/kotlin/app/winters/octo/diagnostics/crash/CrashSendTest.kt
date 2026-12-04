package app.winters.octo.diagnostics.crash

import app.winters.octo.subsonic.CrashAnswer
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import javax.net.ssl.SSLException

internal class FakeClient(
    override val main: HttpUrl = "http://main.example/".toHttpUrl(),
    override val home: HttpUrl? = null,
    override val http: OkHttpClient = OkHttpClient(),
) : CrashClient {
    var letGoCount = 0
    override fun sign(url: HttpUrl): HttpUrl = url
    override fun letGo() {
        letGoCount++
    }
}

internal class FakeClients(private val opener: (String) -> ClientOpen) : CrashClients {
    val opened = ArrayList<String>()
    override suspend fun open(serverId: String): ClientOpen {
        opened.add(serverId)
        return opener(serverId)
    }
}

internal class FakePoster(private val script: (String) -> CrashAnswer) : CrashPoster {
    val bodies = ArrayList<String>()
    override fun post(client: CrashClient, json: String): CrashAnswer {
        bodies.add(json)
        return script(json)
    }

    fun ids(): List<String> = bodies.map { Regex("\"id\":\"([^\"]+)\"").find(it)!!.groupValues[1] }
}

internal fun answer(code: Int, body: String = "", retry: String? = null, location: String? = null) = CrashAnswer(code, body, retry, location)

internal const val STORED = """{"stored":true}"""

class CrashSendTest {
    private var now = 1_000_000L
    private val day = 86_400_000L
    private val qualifying = ServerFacts("Home", signedIn = true, apiKey = false, octo = true)

    private fun newStore() = CrashReportStore.at(Files.createTempDirectory("crash-send").toFile()) { now }

    private fun report(id: String, at: String = "2026-12-03T10:00:00Z", kind: String = "crash", details: String = "d") = CrashReport(
        id = id, platform = "android", appVersion = "1.14.0", build = "1140", system = "Android 15", kind = kind, happenedAt = at,
        signature = "a1b2c3d4e5f60718", title = "t", problem = "p", place = "q", top = listOf("x"), details = details,
    )

    private class Rig(val store: CrashReportStore, val poster: FakePoster, val client: FakeClient, val clients: FakeClients, val send: CrashSend)

    private fun rig(
        poster: FakePoster,
        facts: (String) -> ServerFacts? = { qualifying },
        switchOn: () -> Boolean = { true },
        open: (FakeClient) -> ClientOpen = { ClientOpen.Ready(it) },
    ): Rig {
        val store = newStore()
        val client = FakeClient()
        val clients = FakeClients { open(client) }
        return Rig(store, poster, client, clients, CrashSend(store, clients, poster, facts, switchOn, clock = { now }))
    }

    private fun waiting(rig: Rig, vararg ids: String) = ids.forEach { rig.store.put(report(it), CrashState.Waiting, "s1") }

    @Test
    fun theTableClassifiesEveryRow() {
        fun c(a: CrashAnswer, resend: Boolean = true) = CrashAnswers.classify(a, 1_000, resend)
        assertEquals(CrashOutcome.Sent, c(answer(200, STORED)))
        assertEquals(CrashOutcome.Sent, c(answer(200, """{"stored":false}""")))
        assertEquals(CrashOutcome.Wait(Long.MAX_VALUE, false), c(answer(200, "<html>sign in</html>")))
        assertEquals(CrashOutcome.Wait(Long.MAX_VALUE, false), c(answer(200, """{"stored":"yes"}""")))
        for (code in listOf(301, 302, 307, 308, 399)) assertEquals(CrashOutcome.Wait(Long.MAX_VALUE, false), c(answer(code)))
        assertEquals(CrashOutcome.Wait(Long.MAX_VALUE, false), c(answer(401)))
        assertEquals(CrashOutcome.Wait(Long.MAX_VALUE, false), c(answer(403)))
        for (code in listOf(404, 405, 410)) assertEquals(CrashOutcome.TooOld, c(answer(code)))
        assertEquals(CrashOutcome.Resend, c(answer(413)))
        assertEquals(CrashOutcome.Refused(null), c(answer(413), resend = false))
        for (code in listOf(418, 500, 502, 503)) assertEquals(CrashOutcome.Wait(0, true), c(answer(code)))
    }

    @Test
    fun aRefusalKeepsTheServersWordsCutToThreeHundredUnits() {
        fun refused(body: String) = (CrashAnswers.classify(answer(400, body), 0, true) as CrashOutcome.Refused).words
        assertEquals("bad schema", refused("""{"message":"bad schema"}"""))
        assertEquals("only error", refused("""{"error":"only error"}"""))
        assertEquals("plain words", refused("plain words"))
        assertEquals(300, refused("""{"message":"${"w".repeat(500)}"}""")!!.length)
        assertNull(refused(""))
    }

    @Test
    fun aTooManyRequestsAnswerWaitsItsRetryAfterClamped() {
        fun until(a: CrashAnswer) = (CrashAnswers.classify(a, 1_000, true) as CrashOutcome.Wait).until
        assertEquals(1_000 + 120_000L, until(answer(429, """{"retryAfter":120}""")))
        assertEquals(1_000 + 30_000L, until(answer(429, "", retry = "30")))
        assertEquals(1_000 + 3_600_000L, until(answer(429)))
        assertEquals(1_000 + 7 * day, until(answer(429, """{"retryAfter":99999999}""")))
        assertEquals(1_000 + 1_000L, until(answer(429, """{"retryAfter":0.2}""")))
    }

    @Test
    fun aStoredAnswerMarksTheReportSentToTheServersLabel() = runTest {
        val rig = rig(FakePoster { answer(200, STORED) })
        waiting(rig, "aaaa0001")
        assertEquals(CrashSend.PassResult(1, false), rig.send.pass())
        val record = rig.store.get("aaaa0001")!!
        assertEquals(CrashState.Sent, record.state)
        assertEquals("Home", record.sentTo)
        assertEquals(now, record.sentAt)
        assertEquals(1, rig.client.letGoCount)
    }

    @Test
    fun withTheSwitchOffNothingIsSent() = runTest {
        val rig = rig(FakePoster { answer(200, STORED) }, switchOn = { false })
        waiting(rig, "aaaa0001")
        assertEquals(CrashSend.PassResult(0, false), rig.send.pass())
        assertTrue(rig.poster.bodies.isEmpty())
        assertTrue(rig.clients.opened.isEmpty())
    }

    @Test
    fun launchReportsGoFirstThenTheOldest() = runTest {
        val rig = rig(FakePoster { answer(200, STORED) })
        rig.store.put(report("aaaa0001", "2026-12-01T10:00:00Z"), CrashState.Waiting, "s1")
        rig.store.put(report("aaaa0002", "2026-12-02T10:00:00Z"), CrashState.Waiting, "s1")
        rig.store.put(report("aaaa0003", "2026-12-03T10:00:00Z", kind = "launch"), CrashState.Waiting, "s1")
        rig.send.pass()
        assertEquals(listOf("aaaa0003", "aaaa0001", "aaaa0002"), rig.poster.ids())
        assertEquals(listOf("s1"), rig.clients.opened)
    }

    @Test
    fun aReportWaitingOverThirtyDaysIsGivenUpAndNotSent() = runTest {
        val rig = rig(FakePoster { answer(200, STORED) })
        waiting(rig, "aaaa0001")
        now += 31 * day
        rig.send.pass()
        assertEquals(CrashState.GaveUp, rig.store.get("aaaa0001")!!.state)
        assertTrue(rig.poster.bodies.isEmpty())
    }

    @Test
    fun aRefusalIsKeptWithTheServersWords() = runTest {
        val rig = rig(FakePoster { answer(400, """{"message":"bad id"}""") })
        waiting(rig, "aaaa0001")
        rig.send.pass()
        val record = rig.store.get("aaaa0001")!!
        assertEquals(CrashState.Refused, record.state)
        assertEquals("bad id", record.words)
    }

    @Test
    fun aServerThatIsTooOldIsAskedOncePerProcessUntilASignIn() = runTest {
        val rig = rig(FakePoster { answer(404) })
        waiting(rig, "aaaa0001", "aaaa0002")
        rig.send.pass()
        assertEquals(CrashState.ServerTooOld, rig.store.get("aaaa0001")!!.state)
        assertEquals(CrashState.ServerTooOld, rig.store.get("aaaa0002")!!.state)
        assertEquals(2, rig.poster.bodies.size)
        rig.send.pass()
        assertEquals(2, rig.poster.bodies.size)
        rig.send.onSignIn()
        rig.send.pass()
        assertEquals(4, rig.poster.bodies.size)
    }

    @Test
    fun aTooLargeAnswerResendsOnceWithTheDetailsCutThenRefuses() = runTest {
        var calls = 0
        val rig = rig(FakePoster { if (++calls == 1) answer(413) else answer(200, STORED) })
        rig.store.put(report("aaaa0001", details = "x".repeat(300_000)), CrashState.Waiting, "s1")
        rig.send.pass()
        assertEquals(CrashState.Sent, rig.store.get("aaaa0001")!!.state)
        assertTrue(rig.poster.bodies[0].length > 300_000)
        assertTrue(rig.poster.bodies[1].length < 140_000)

        val twice = rig(FakePoster { answer(413) })
        twice.store.put(report("aaaa0002", details = "x".repeat(300_000)), CrashState.Waiting, "s1")
        twice.send.pass()
        assertEquals(CrashState.Refused, twice.store.get("aaaa0002")!!.state)
        assertNull(twice.store.get("aaaa0002")!!.words)
        assertEquals(2, twice.poster.bodies.size)
    }

    @Test
    fun aTooManyRequestsAnswerWaitsUntilItsTime() = runTest {
        val rig = rig(FakePoster { answer(429, """{"retryAfter":120}""") })
        waiting(rig, "aaaa0001")
        rig.send.pass()
        val record = rig.store.get("aaaa0001")!!
        assertEquals(CrashState.Waiting, record.state)
        assertEquals(now + 120_000, record.retryAfter)
        assertEquals(0, record.tries)
        rig.send.pass()
        assertEquals(1, rig.poster.bodies.size)
        now += 121_000
        rig.send.pass()
        assertEquals(2, rig.poster.bodies.size)
    }

    @Test
    fun aServerErrorCountsATryAndIsNotRetriedInTheSameProcess() = runTest {
        val rig = rig(FakePoster { answer(500) })
        waiting(rig, "aaaa0001")
        rig.send.pass()
        assertEquals(1, rig.store.get("aaaa0001")!!.tries)
        rig.send.pass()
        assertEquals(1, rig.poster.bodies.size)
        rig.send.onSignIn()
        rig.send.pass()
        assertEquals(2, rig.poster.bodies.size)
    }

    @Test
    fun theTenthFailedTryGivesTheReportUp() = runTest {
        val rig = rig(FakePoster { answer(500) })
        waiting(rig, "aaaa0001")
        rig.store.update("aaaa0001") { it.copy(tries = 9) }
        rig.send.pass()
        assertEquals(CrashState.GaveUp, rig.store.get("aaaa0001")!!.state)
    }

    @Test
    fun anUnreachableServerStopsThePassAndCountsNothing() = runTest {
        val rig = rig(FakePoster { throw IOException("down") })
        waiting(rig, "aaaa0001", "aaaa0002")
        assertEquals(CrashSend.PassResult(0, true), rig.send.pass())
        assertEquals(1, rig.poster.bodies.size)
        assertEquals(0, rig.store.get("aaaa0001")!!.tries)
        assertEquals(CrashState.Waiting, rig.store.get("aaaa0001")!!.state)
        assertEquals(1, rig.client.letGoCount)
    }

    @Test
    fun aTlsFailureCountsATry() = runTest {
        val rig = rig(FakePoster { throw SSLException("pin") })
        waiting(rig, "aaaa0001")
        rig.send.pass()
        assertEquals(1, rig.store.get("aaaa0001")!!.tries)
    }

    @Test
    fun aGatewaysSignInPageWaitsForTheNextSignIn() = runTest {
        var page = true
        val rig = rig(FakePoster { if (page) answer(200, "<html>sign in</html>") else answer(200, STORED) })
        waiting(rig, "aaaa0001")
        rig.send.pass()
        assertEquals(Long.MAX_VALUE, rig.store.get("aaaa0001")!!.retryAfter)
        page = false
        rig.send.pass()
        assertEquals(1, rig.poster.bodies.size)
        rig.send.onSignIn()
        rig.send.pass()
        assertEquals(CrashState.Sent, rig.store.get("aaaa0001")!!.state)
    }

    @Test
    fun aMissingPasswordWaitsForASignInAndAPlainAddressChangesNothing() = runTest {
        val noPassword = rig(FakePoster { answer(200, STORED) }, open = { ClientOpen.NoPassword })
        waiting(noPassword, "aaaa0001")
        noPassword.send.pass()
        assertEquals(Long.MAX_VALUE, noPassword.store.get("aaaa0001")!!.retryAfter)
        assertTrue(noPassword.poster.bodies.isEmpty())
        val plain = rig(FakePoster { answer(200, STORED) }, open = { ClientOpen.NeedsHttps })
        waiting(plain, "aaaa0002")
        plain.send.pass()
        assertEquals(CrashState.Waiting, plain.store.get("aaaa0002")!!.state)
        assertEquals(0L, plain.store.get("aaaa0002")!!.retryAfter)
    }

    @Test
    fun aServerThatDoesNotQualifyKeepsTheReports() = runTest {
        for (facts in listOf(null, qualifying.copy(octo = false), qualifying.copy(apiKey = true), qualifying.copy(signedIn = false))) {
            val rig = rig(FakePoster { answer(200, STORED) }, facts = { facts })
            waiting(rig, "aaaa0001")
            rig.send.pass()
            assertEquals(CrashState.Kept, rig.store.get("aaaa0001")!!.state)
            assertTrue(rig.poster.bodies.isEmpty())
        }
    }

    @Test
    fun theClientIsReleasedEvenWhenThePosterThrowsAnythingUnexpected() = runTest {
        val rig = rig(FakePoster { throw IllegalStateException("bug") })
        waiting(rig, "aaaa0001")
        try {
            rig.send.pass()
        } catch (e: IllegalStateException) {
            assertEquals(1, rig.client.letGoCount)
            return@runTest
        }
        throw AssertionError("the unexpected error was swallowed")
    }

    @Test
    fun sendNowSendsAKeptReportAndSaysNothingForARefusedAsk() = runTest {
        val rig = rig(FakePoster { answer(200, STORED) })
        rig.store.put(report("aaaa0001"), CrashState.Kept, "s1")
        assertEquals(CrashState.Sent, rig.send.sendNow("aaaa0001"))
        assertEquals("Home", rig.store.get("aaaa0001")!!.sentTo)
        assertNull(rig.send.sendNow("aaaa0009"))
        val off = rig(FakePoster { answer(200, STORED) }, switchOn = { false })
        off.store.put(report("aaaa0001"), CrashState.Kept, "s1")
        assertNull(off.send.sendNow("aaaa0001"))
        assertTrue(off.poster.bodies.isEmpty())
    }
}

class CrashClientsTest {
    private fun fake(handler: (okhttp3.Request) -> okhttp3.Response): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { handler(it.request()) }.build()

    private fun ok(request: okhttp3.Request) = okhttp3.Response.Builder()
        .request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
        .body(STORED.toResponseBody(null)).build()

    private fun client(delegate: OkHttpClient, homeText: String? = "http://home.example:4533/") = object : CrashClient {
        override val main = "http://main.example/".toHttpUrl()
        override val home = homeText?.toHttpUrl()
        override val http = delegate
        var signs = 0
        override fun sign(url: HttpUrl): HttpUrl = url.newBuilder().addQueryParameter("s", (++signs).toString()).build()
        override fun letGo() = Unit
    }

    @Test
    fun anUnreachableMainAddressFallsBackToTheHomeAddress() {
        val hosts = ArrayList<String>()
        val http = fake { request ->
            hosts.add(request.url.host)
            if (request.url.host == "main.example") throw IOException("unreachable") else ok(request)
        }
        val answer = CrashTransport.post(client(http), "{}")
        assertEquals(200, answer.code)
        assertEquals(listOf("main.example", "home.example"), hosts)
    }

    @Test
    fun aTlsFailureIsNotCuredByTheHomeAddress() {
        val hosts = ArrayList<String>()
        val http = fake { request ->
            hosts.add(request.url.host)
            throw SSLException("pin mismatch")
        }
        try {
            CrashTransport.post(client(http), "{}")
            throw AssertionError("no exception")
        } catch (e: SSLException) {
            assertEquals(listOf("main.example"), hosts)
        }
    }

    @Test
    fun whenBothFailTheFirstFailureCarriesTheSecond() {
        val http = fake { request -> throw IOException("down " + request.url.host) }
        try {
            CrashTransport.post(client(http), "{}")
            throw AssertionError("no exception")
        } catch (e: IOException) {
            assertEquals("down main.example", e.message)
            assertEquals("down home.example", e.suppressed.single().message)
        }
        try {
            CrashTransport.post(client(http, homeText = null), "{}")
            throw AssertionError("no exception")
        } catch (e: IOException) {
            assertEquals(0, e.suppressed.size)
        }
    }

    @Test
    fun theRequestIsSignedWithAFreshSalt() {
        val queries = ArrayList<String?>()
        val http = fake { request ->
            queries.add(request.url.query)
            ok(request)
        }
        CrashTransport.post(client(http), "{}")
        assertEquals(listOf("s=1"), queries)
    }

    @Test
    fun aTlsFailureIsFoundInTheCauseChainButOnlyEightDeep() {
        assertTrue(CrashTransport.isTls(IOException(java.security.cert.CertificateException())))
        assertTrue(CrashTransport.isTls(SSLException("x")))
        assertTrue(!CrashTransport.isTls(IOException("plain")))
        var deep: Throwable = SSLException("x")
        repeat(9) { deep = IOException(deep) }
        assertTrue(!CrashTransport.isTls(deep))
    }
}
