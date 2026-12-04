package app.winters.octo.diagnostics

import androidx.test.core.app.ApplicationProvider
import app.winters.octo.connection.ConnectionSettings
import app.winters.octo.connection.ServerClients
import app.winters.octo.connection.ServerHeader
import app.winters.octo.connection.StoredConnection
import app.winters.octo.connection.encodeConnection
import app.winters.octo.connection.sealed
import app.winters.octo.connection.startHome
import app.winters.octo.connection.testDevices
import app.winters.octo.data.CredentialVault
import app.winters.octo.data.StoredServer
import app.winters.octo.data.installTestKeystore
import app.winters.octo.diagnostics.crash.ClientOpen
import app.winters.octo.subsonic.AuthMode
import app.winters.octo.subsonic.DEVICE_ID_HEADER
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidCrashClientsTest {
    private val web = MockWebServer()
    private val devices = testDevices()
    private lateinit var vault: CredentialVault

    @Before
    fun keys() {
        installTestKeystore()
        vault = CredentialVault()
    }

    @After
    fun stop() = web.close()

    private fun server(url: String, sealed: String = vault.seal("secret"), connection: String? = null): StoredServer =
        octoServer(url = url).copy(passwordSealed = sealed, connection = connection)

    private fun open(server: StoredServer, id: String = server.id): ClientOpen = runBlocking {
        AndroidCrashClients({ kept(server) }, vault, ServerClients(ApplicationProvider.getApplicationContext(), devices)).open(id)
    }

    private fun home(): HttpUrl = web.startHome()

    @Test
    fun aClientSignsWithTheStoredSignInAndCarriesThisPhonesId() {
        web.enqueue(MockResponse.Builder().body("ok").build())
        val main = home()
        val ready = open(server(main.toString().trimEnd('/'))) as ClientOpen.Ready
        val signed = ready.client.sign(main.resolve("/api/apps/crash-reports")!!)
        assertEquals("winters", signed.queryParameter("u"))
        assertNotNull(signed.queryParameter("t"))
        assertNotNull(signed.queryParameter("s"))
        assertTrue("the password must never be in the address", "secret" !in signed.toString())
        ready.client.http.newCall(Request.Builder().url(signed).build()).execute().use { assertEquals(200, it.code) }
        val seen = checkNotNull(web.takeRequest(10, TimeUnit.SECONDS))
        assertEquals(devices.current().id, seen.headers[DEVICE_ID_HEADER])
        ready.client.letGo()
        assertTrue(ready.client.http.dispatcher.executorService.isShutdown)
    }

    @Test
    fun theClientsAddressIsTheServersAndItsHomeAddressIsTheStoredOne() {
        val main = home()
        val stored = encodeConnection(StoredConnection(homeUrl = "http://192.168.1.5:4533/"))
        val ready = open(server(main.toString().trimEnd('/'), connection = stored)) as ClientOpen.Ready
        assertEquals(main.host, ready.client.main.host)
        assertEquals("192.168.1.5", ready.client.home?.host)
        ready.client.letGo()
    }

    @Test
    fun aRedirectIsNotFollowed() {
        web.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:1/elsewhere").build())
        val main = home()
        val ready = open(server(main.toString().trimEnd('/'))) as ClientOpen.Ready
        ready.client.http.newCall(Request.Builder().url(main.resolve("/api/apps/crash-reports")!!).build()).execute().use { assertEquals(302, it.code) }
        assertEquals(1, web.requestCount)
        ready.client.letGo()
    }

    @Test
    fun aSignedOutServerAnUnreadablePasswordAnUnknownServerAndABadAddressAreNoPassword() {
        val base = server("https://music.example.com")
        assertEquals(ClientOpen.NoPassword, open(base.copy(signedOut = true)))
        assertEquals(ClientOpen.NoPassword, open(base.copy(passwordSealed = "")))
        assertEquals(ClientOpen.NoPassword, open(base.copy(passwordSealed = "not sealed by this vault")))
        assertEquals(ClientOpen.NoPassword, open(base, id = "nobody"))
        assertEquals(ClientOpen.NoPassword, open(base.copy(serverUrl = "not an address")))
    }

    @Test
    fun aGatewaySignInOnPlainHttpOutsideTheHomeNetworkNeedsHttps() {
        val settings = ConnectionSettings(headers = listOf(ServerHeader("Authorization", "Basic abc"))).sealed(vault::seal)
        val result = open(server("http://music.example.com:4533", connection = encodeConnection(settings)))
        assertEquals(ClientOpen.NeedsHttps, result)
    }

    @Test
    fun anApiKeySignInSignsWithTheKey() {
        val main = home()
        val stored = encodeConnection(StoredConnection(authMode = AuthMode.ApiKey))
        val ready = open(server(main.toString().trimEnd('/'), connection = stored)) as ClientOpen.Ready
        val signed = ready.client.sign(main.resolve("/api/apps/crash-reports")!!)
        assertNotNull(signed.queryParameter("apiKey"))
        ready.client.letGo()
    }
}
