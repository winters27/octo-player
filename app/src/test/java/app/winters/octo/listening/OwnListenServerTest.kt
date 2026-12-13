package app.winters.octo.listening

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.catalog.CatalogDatabase
import app.winters.octo.connection.MemoryPrefs
import app.winters.octo.connection.startHome
import app.winters.octo.data.CredentialVault
import app.winters.octo.data.KeptServers
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionStore
import app.winters.octo.data.StoredServer
import app.winters.octo.data.installTestKeystore
import app.winters.octo.data.testSessions
import app.winters.octo.playback.FindMap
import app.winters.octo.playback.RealLengths
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.testing.waitOnWork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal fun listenSync(store: ListenBrainzStore, db: CatalogDatabase, scope: CoroutineScope, sessions: SessionRepository) = ListenBrainzSync(
    ApplicationProvider.getApplicationContext(), OkHttpClient(), store, db.dao(), db.sourceDao(), db.onlineDao(), db.userDao(),
    RealLengths(), FindMap(db.onlineDao(), RealLengths(), scope), sessions,
)

// Signed in to an Octo server, `server`, that says `links` of what it sends on.
internal fun sessionsSending(server: MockWebServer, links: String): SessionRepository {
    server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val more = if ("getScrobbleLinks" in request.url.encodedPath) ""","scrobbleLinks":$links""" else ""
            return MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo"$more}}""").build()
        }
    }
    val home = server.startHome()
    val vault = CredentialVault()
    val stored = StoredServer(home.toString(), "alice", vault.seal("pw"), serverType = "octo", isOcto = true, extensions = setOf("octoLists:1"), id = "a")
    val kept = SessionStore(MemoryPrefs())
    runBlocking { kept.update { KeptServers(listOf(stored), "a") } }
    return testSessions(kept, vault)
}

internal fun linked(server: String, account: String) =
    """{"listenBrainz":{"linked":true,"server":"$server","sending":true,"valid":true,"account":"$account"}}"""

// Plays on their way to a listen server of the listener's own: connecting,
// waiting while it is down, moving to another, and never sending a key
// anywhere but where it was typed for. With OCTO_KOITO (its address) and
// OCTO_KOITO_KEY set, the same against a real Koito.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OwnListenServerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = openTestCatalog()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val koito = KoitoAnswers("key-1")
    private val other = KoitoAnswers("key-2", user = "mina")
    private val servers = ArrayList<MockWebServer>()
    private lateinit var store: ListenBrainzStore

    @Before
    fun start() {
        installTestKeystore()
        store = ListenBrainzStore(context)
        runBlocking {
            store.disconnect()
            store.restoreChoices(enabled = false, SendPlays.All, nowPlaying = true)
        }
    }

    @After
    fun close() {
        scope.cancel()
        servers.forEach(MockWebServer::close)
        db.close()
    }

    private fun serve(answers: Dispatcher): MockWebServer = MockWebServer().apply {
        dispatcher = answers
        start()
        servers += this
    }

    private fun sync(sessions: SessionRepository = testSessions()) = listenSync(store, db, scope, sessions)

    private fun ListenBrainzSync.join(address: String, key: String): TokenCheck = runBlocking {
        val found = find(listenAddress(address) as ListenAddress.Own) as ListenServerFound.Found
        connect(key, found.base.toString())
    }

    private fun address(server: MockWebServer) = "localhost:${server.port}"

    private fun play(at: Long) = Listen(at, "Roads", "Portishead", "Dummy", 305_000, 3)

    private fun wait(plays: LongRange) = runBlocking { plays.forEach { store.addListen(play(it)) } }

    private fun prefs() = runBlocking { store.current() }

    private fun until(what: String, done: () -> Boolean) = waitOnWork(what, 30_000, { store.queued.value }, {}, done)

    @Test
    fun playsGoToTheServerInSmallBatches() {
        val server = serve(koito)
        val sync = sync()
        assertEquals(TokenCheck.Valid("admin"), sync.join(address(server), "key-1"))
        wait(1_700_000_001L..1_700_000_023L)
        sync.setEnabled(true)
        until("every play there") { store.queued.value == 0 && koito.batches.sumOf { it.size } >= 23 }
        assertEquals((1_700_000_001L..1_700_000_023L).toSet(), koito.batches.flatten().toSet())
        assertTrue("${koito.batches.map { it.size }}", koito.batches.all { it.size <= MAX_LISTENS_TO_OWN_SERVER })
        assertEquals("localhost:${server.port}", prefs().serverName)
        assertNull(sync.waiting.value)
    }

    @Test
    fun playsWaitForAServerThatIsDownAndThePageSaysWhy() {
        val server = serve(koito)
        val sync = sync()
        sync.join(address(server), "key-1")
        koito.down = true
        wait(1_700_000_001L..1_700_000_003L)
        sync.setEnabled(true)
        val name = address(server)
        until("the reason") { sync.waiting.value == ListenWords.notAnswering(name) }
        assertEquals(3, store.queued.value)
        assertTrue(prefs().sends)
        koito.down = false
        sync.setEnabled(true)
        until("the plays there") { store.queued.value == 0 && sync.waiting.value == null }
        assertEquals(3, koito.batches.flatten().toSet().size)
    }

    @Test
    fun aRefusedKeyAsksForANewOneAndKeepsThePlays() {
        val server = serve(koito)
        val sync = sync()
        sync.join(address(server), "key-1")
        koito.submit = { MockResponse.Builder().code(401).body("""{"error":"unauthorized"}""").build() }
        wait(1_700_000_001L..1_700_000_002L)
        sync.setEnabled(true)
        until("the refusal") { prefs().needsAttention }
        assertEquals(2, store.queued.value)
        assertEquals(address(server), prefs().serverName)
    }

    @Test
    fun aMoveTakesTheWaitingPlaysAlongAndEachKeyStaysWithItsServer() {
        val first = serve(koito)
        val second = serve(other)
        val sync = sync()
        sync.join(address(first), "key-1")
        koito.down = true
        wait(1_700_000_001L..1_700_000_002L)
        assertEquals(TokenCheck.Invalid, sync.join(address(second), "wrong"))
        assertEquals(address(first), prefs().serverName)
        assertEquals(TokenCheck.Valid("mina"), sync.join(address(second), "key-2"))
        until("the plays at the new server") { store.queued.value == 0 }
        assertEquals(2, other.batches.flatten().toSet().size)
        assertEquals(setOf("Token key-1"), koito.keysSeen.toSet())
        assertEquals(setOf("Token wrong", "Token key-2"), other.keysSeen.toSet())
    }

    @Test
    fun someoneElseOnTheSameServerStartsWithNoPlays() = runBlocking {
        store.connect("key-1", "admin", "http://koito.lan/")
        store.addListen(play(1_700_000_001))
        store.connect("key-2", "mina", "http://koito.lan/")
        assertEquals(emptyList<Listen>(), store.queue())
    }

    @Test
    fun aBackupNeverMovesASavedKeyAndOnlyFillsTheFormOtherwise() = runBlocking {
        store.connect("key-1", "admin", "http://koito.lan/apis/listenbrainz/")
        store.restoreChoices(enabled = true, SendPlays.PhoneOnly, nowPlaying = false, server = "http://elsewhere.example")
        assertEquals("http://koito.lan/apis/listenbrainz/", store.destination()!!.server)
        assertEquals(SendPlays.PhoneOnly, prefs().sendPlays)
        store.disconnect()
        store.restoreChoices(enabled = true, SendPlays.All, nowPlaying = true, server = "http://koito.lan")
        assertNull(store.destination())
        assertEquals("http://koito.lan", prefs().server)
        assertEquals(false, prefs().connected)
    }

    @Test
    fun aListenBrainzLinkFromBeforeStaysOne() = runBlocking {
        store.connect("3fa85f64-5717-4562-b3fc-2c963f66afa6", "winters")
        val to = store.destination()!!
        assertEquals("", to.server)
        assertEquals("3fa85f64-5717-4562-b3fc-2c963f66afa6", to.token)
        assertEquals(LISTENBRAINZ_NAME, prefs().serverName)
        assertEquals(SendPlays.All, prefs().sendPlays)
    }

    private fun octo(links: String) = sessionsSending(MockWebServer().also(servers::add), links)

    @Test
    fun aMusicServerThatAlreadySendsToTheSameAccountLeavesThePhoneItsOwnSongs() {
        val server = serve(koito)
        val sync = sync(octo(linked(address(server), "admin")))
        sync.join(address(server), "key-1")
        assertEquals(SendPlays.PhoneOnly, prefs().sendPlays)
        runBlocking { store.setSendPlays(SendPlays.All) }
        sync.join(address(server), "key-1")
        assertEquals("a choice made since is kept", SendPlays.All, prefs().sendPlays)
    }

    @Test
    fun aMusicServerThatSendsToAnotherAccountChangesNothing() {
        val server = serve(koito)
        sync(octo(linked(address(server), "someone"))).join(address(server), "key-1")
        assertEquals(SendPlays.All, prefs().sendPlays)
    }

    @Test
    fun aRealKoitoTakesThePlays() {
        val address = System.getenv("OCTO_KOITO")
        val key = System.getenv("OCTO_KOITO_KEY")
        assumeTrue(address != null && key != null)
        val sync = sync()
        assertEquals(TokenCheck.Invalid, sync.join(address, "not-the-key"))
        assertEquals(TokenCheck.Valid("admin"), sync.join(address, key))
        val start = System.currentTimeMillis() / 1000 - 30_000
        wait(start..start + 11)
        wait(start..start + 11)
        sync.setEnabled(true)
        until("every play at Koito") { store.queued.value == 0 }
        assertNull(sync.waiting.value)
        assertEquals(false, prefs().needsAttention)
    }
}
