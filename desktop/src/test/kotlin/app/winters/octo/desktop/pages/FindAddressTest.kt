package app.winters.octo.desktop.pages

import app.winters.octo.connection.SignInWords
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.server.FakeSecrets
import app.winters.octo.desktop.server.ServerSecurity
import app.winters.octo.desktop.server.TestOutcome
import app.winters.octo.desktop.settings.SavedServer
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.subsonic.Scheme
import java.io.File
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// The desktop's forms find how a typed address answers before a sign-in, at
// home and, behind a name that leads to the same test server, away from it.
class FindAddressTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = FakeServer().apply { answer("ping", type = "octo") }
    private val port = server.address.removeSuffix("/").substringAfterLast(':')
    private val settings by lazy { SettingsStore(File(folder.root, "settings.json")) }
    private val here = object : Dns {
        override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
    }
    private val accounts by lazy {
        Accounts(settings, FakeSecrets(), OkHttpClient(), ServerSecurity(settings), base = { OkHttpClient.Builder().dns(here) })
    }

    @After fun stop() = server.close()

    private fun typed(address: String) = SignInForm().apply {
        typeAddress(address)
        username = "mina"
        password = "bright-river"
        val row = addHeader()
        setHeaderName(row, "X-Token")
        setHeaderValue(row, "door-code")
    }

    private fun find(form: SignInForm) = runBlocking { form.findAddress(accounts) }

    @Test
    fun aServerAtHomeIsFoundOverHttpWithoutAsking() {
        val form = typed("127.0.0.1:$port")
        assertTrue(find(form))
        assertNull(form.plainAsk)
        assertEquals("http://127.0.0.1:$port/", form.attemptAddress)
        assertEquals("127.0.0.1:$port", form.address)
    }

    @Test
    fun httpAcrossTheInternetIsAskedAboutBeforeAnythingPrivateIsSent() {
        val form = typed("music.example.com:$port")
        assertEquals(Scheme.Https, form.scheme)
        assertFalse(find(form))
        val asked = form.plainAsk!!
        assertEquals("http://music.example.com:$port/", asked.url.toString())
        assertTrue(form.asking)
        assertEquals("the form keeps https until the person agrees", Scheme.Https, form.scheme)
        val sent = server.calls.joinToString("\n") { "${it.url} ${it.headers}" }
        assertTrue(sent, server.calls.isNotEmpty())
        for (private in listOf("mina", "bright-river", "X-Token", "door-code")) assertFalse(sent, private in sent)

        form.refusePlain()
        assertFalse(form.asking)
        assertEquals(false to SignInWords.plainRefused("music.example.com:$port"), form.result)
        assertEquals(Scheme.Https, form.scheme)
    }

    @Test
    fun agreeingToHttpSignsInThereWithoutAskingAgain() {
        val form = typed("music.example.com:$port")
        find(form)
        form.usePlain()
        assertEquals("http://music.example.com:$port/", form.attemptAddress)
        assertTrue(find(form))
        assertNull(form.plainAsk)
        form.typeAddress("other.example.com")
        assertEquals("a new address starts over", Scheme.Https, form.scheme)
    }

    @Test
    fun aKeptServerReachedOverHttpsIsNeverLookedForWithoutIt() {
        val secure = "https://music.example.com:$port/"
        settings.update { it.copy(servers = listOf(SavedServer(secure, "mina", id = "s1"))) }
        val form = typed("music.example.com:$port")
        assertTrue(find(form))
        assertNull(form.plainAsk)
        assertEquals(secure, form.attemptAddress)
        assertEquals(0, server.calls.size)
        assertEquals(false to SignInWords.usedHttps("music.example.com:$port"), form.failure(SignInWords.UNREACHABLE))
        assertEquals("other words stay", false to SignInWords.WRONG_PASSWORD, form.failure(SignInWords.WRONG_PASSWORD))
    }

    @Test
    fun theKeptServersOwnFormUsesItsAddressAsItIs() {
        val form = SignInForm(SavedServer("https://music.example.com:$port/", "mina", id = "s1"))
        assertTrue(find(form))
        assertEquals("https://music.example.com:$port/", form.attemptAddress)
        assertEquals(0, server.calls.size)
    }

    @Test
    fun anAddressWhereNothingAnswersSaysWhatWasTried() = runBlocking {
        val form = typed("127.0.0.1:1")
        assertTrue(form.findAddress(accounts))
        assertNull(form.plainAsk)
        val tested = accounts.test(form.request()) as TestOutcome.Failed
        assertEquals(false to SignInWords.nowhere("127.0.0.1:1"), form.failure(tested.message))
    }
}
