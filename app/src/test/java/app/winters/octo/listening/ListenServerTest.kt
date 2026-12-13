package app.winters.octo.listening

import app.winters.octo.subsonic.ScrobbleLinks
import app.winters.octo.subsonic.listens
import app.winters.octo.subsonic.overlap
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// A listen server of the listener's own: the rules shared with the iPhone
// (fixtures/listens/listen-servers.json), and the questions and plays
// themselves against a stand-in that answers as Koito does.
class ListenServerTest {
    private val root = Json.parseToJsonElement(fixture("listen-servers.json").readText()).jsonObject
    private val koito = MockWebServer()
    private val key = "Koito.key_1"
    private val play = Listen(1_700_000_000, "Roads", "Portishead", "Dummy", 305_000, 3)

    @Before
    fun start() {
        koito.dispatcher = KoitoAnswers(key)
        koito.start()
    }

    @After
    fun stop() = koito.close()

    private fun rows(name: String): List<JsonObject> = root.getValue(name).jsonArray.map { it.jsonObject }

    private fun JsonObject.text(name: String): String? = get(name)?.jsonPrimitive?.contentOrNull

    private fun look(words: String, url: okhttp3.HttpUrl): ListenLook = when (words.substringBefore(' ')) {
        "takes" -> ListenLook.Takes(possibleBases(url).first())
        "moved" -> ListenLook.Moved(words.substringAfter(' ').toHttpUrl())
        "trouble" -> ListenLook.Trouble(words.substringAfter(' ').toInt())
        "untrusted" -> ListenLook.Untrusted
        "other" -> ListenLook.Other
        else -> ListenLook.Nothing
    }

    @Test
    fun typedAddressesReadAsTheIphoneReadsThem() {
        val words = root.getValue("words").jsonObject
        for (row in rows("addresses")) {
            val typed = row.text("typed")!!
            val read = listenAddress(typed)
            when {
                "listenBrainz" in row -> assertEquals(typed, ListenAddress.ListenBrainz, read)
                "refused" in row -> assertEquals(typed, ListenAddress.Refused(words.text(row.text("refused")!!)!!), read)
                else -> {
                    read as ListenAddress.Own
                    assertEquals(typed, row.getValue("tries").jsonArray.map { it.jsonPrimitive.content }, read.tries.map { it.toString() })
                    assertEquals(typed, row.getValue("home").jsonPrimitive.boolean, read.home)
                    assertEquals(typed, row.getValue("asksForPlain").jsonPrimitive.boolean, read.asksForPlain)
                    assertEquals(typed, row.text("name"), read.name)
                }
            }
        }
    }

    @Test
    fun basesAndNamesMatchTheIphone() {
        for (row in rows("bases")) {
            assertEquals(row.getValue("bases").jsonArray.map { it.jsonPrimitive.content }, possibleBases(row.text("address")!!.toHttpUrl()).map { it.toString() })
        }
        for (row in rows("shown")) {
            assertEquals(row.text("address"), shownListenAddress(row.text("base")!!))
            assertEquals(row.text("name"), listenServerName(row.text("base")!!))
        }
    }

    @Test
    fun answersReadAsTheIphoneReadsThem() {
        val base = "http://koito.lan/apis/listenbrainz/".toHttpUrl()
        val asked = base.resolve("1/validate-token")!!
        for (row in rows("answers")) {
            val read = readListenLook(base, asked, row.getValue("status").jsonPrimitive.int, row.text("body")!!, row.text("location"))
            val said = when (read) {
                is ListenLook.Takes -> "takes"
                is ListenLook.Trouble -> "trouble ${read.status}"
                is ListenLook.Moved -> "moved ${read.to.scheme}://${listenServerName(read.to)}"
                else -> "next"
            }
            assertEquals(row.toString(), row.text("look"), said)
        }
    }

    @Test
    fun aSearchSettlesAsOnTheIphone() {
        for (row in rows("settles")) {
            val address = listenAddress(row.text("typed")!!) as ListenAddress.Own
            val looks = address.tries.associateWith { look(row.text(it.scheme)!!, it) }
            val said = when (val found = address.settle(looks)) {
                is ListenServerFound.Found -> "found" to found.base.toString()
                is ListenServerFound.AsksFirst -> "asks" to found.base.toString()
                is ListenServerFound.Missed -> "missed" to found.words
            }
            assertEquals(row.toString(), row.text(said.first), said.second)
        }
    }

    @Test
    fun theWordsMatchTheIphone() {
        val name = "koito.lan"
        val said = mapOf(
            "address" to ListenWords.NOT_AN_ADDRESS,
            "signIn" to ListenWords.SIGN_IN_IN_ADDRESS,
            "keyNote" to ListenWords.KEY_NOTE,
            "keyRefused" to ListenWords.keyRefused(name),
            "keyStopped" to ListenWords.keyStopped(name),
            "notAnswering" to ListenWords.notAnswering(name),
            "answersOtherwise" to ListenWords.answersOtherwise(name),
            "serverSendsHere" to ListenWords.serverSendsHere(name),
            "serverSendsMaybeHere" to ListenWords.serverSendsMaybeHere(name),
            "serverSendsItsOwn" to ListenWords.serverSendsItsOwn(name),
        )
        assertEquals(root.getValue("words").jsonObject.mapValues { it.value.jsonPrimitive.content }, said)
    }

    @Test
    fun whatTheMusicServerSendsIsComparedAsOnTheIphone() {
        val json = Json { ignoreUnknownKeys = true }
        for (row in rows("overlaps")) {
            val links = json.decodeFromJsonElement(ScrobbleLinks.serializer(), row.getValue("links"))
            assertEquals(row.toString(), row.text("overlap"), links.listens().overlap(row.text("server")!!, row.text("account")!!).name.lowercase())
        }
    }

    private fun typed(server: MockWebServer = koito, path: String = "") = "http://localhost:${server.port}$path"

    private fun search(address: String): ListenServerFound = runBlocking {
        (listenAddress(address) as ListenAddress.Own).find(listenLookClient(OkHttpClient(), "Octo/test"))
    }

    @Test
    fun koitoIsFoundBelowItsAddressAndNoKeyIsPartOfTheQuestion() {
        for (path in listOf("", "/", "/apis/listenbrainz", "/apis/listenbrainz/1/validate-token")) {
            val found = search(typed(path = path)) as ListenServerFound.Found
            assertEquals("http://localhost:${koito.port}/apis/listenbrainz/", found.base.toString())
        }
        repeat(koito.requestCount) { assertNull(koito.takeRequest().headers["Authorization"]) }
    }

    @Test
    fun aRedirectIsNamedAndNeverFollowed() {
        val gateway = MockWebServer()
        gateway.enqueue(MockResponse.Builder().code(302).addHeader("Location", typed(path = "/apis/listenbrainz/1/validate-token")).build())
        gateway.start()
        val found = search(typed(gateway))
        assertTrue("$found", (found as ListenServerFound.Missed).words.startsWith("localhost:${gateway.port} sends callers on to http://localhost:${koito.port}."))
        assertEquals(0, koito.requestCount)
        gateway.close()
    }

    private fun own(base: String = "/apis/listenbrainz/"): ListenBrainzApi {
        val url = koito.url(base)
        return ListenBrainzApi(ownServerClient(OkHttpClient(), "Octo/test", url), url, ownServer = true)
    }

    @Test
    fun itsKeyIsCheckedAndItsPlaysTaken() = runTest {
        assertEquals(TokenCheck.Valid("admin"), own().validate(key))
        assertEquals(TokenCheck.Invalid, own().validate("another-key"))
        assertEquals(SubmitResult.Sent, own().submit(key, listOf(play), "1"))
        assertEquals(SubmitResult.Unauthorized, own().submit("another-key", listOf(play), "1"))
    }

    @Test
    fun aPageThatAnswersOkIsNotTakenForAPlayKept() = runTest {
        assertEquals(SubmitResult.NotListening, own("/").submit(key, listOf(play), "1"))
        assertEquals(TokenCheck.Unreachable, own("/").validate(key))
    }

    @Test
    fun aPlayTheServerAlreadyHasIsLetGo() = runTest {
        (koito.dispatcher as KoitoAnswers).submit = { MockResponse.Builder().code(409).body("""{"error":"Scrobble exists"}""").build() }
        assertEquals(SubmitResult.Rejected, own().submit(key, listOf(play), "1"))
    }

    @Test
    fun anErrorOrAMissingPathKeepsThePlays() = runTest {
        val answers = koito.dispatcher as KoitoAnswers
        answers.submit = { MockResponse.Builder().code(503).body("<h1>starting</h1>").build() }
        assertEquals(SubmitResult.Failed, own().submit(key, listOf(play), "1"))
        answers.submit = { MockResponse.Builder().code(404).body("""{"error":"not found"}""").build() }
        assertEquals(SubmitResult.NotListening, own().submit(key, listOf(play), "1"))
    }
}
