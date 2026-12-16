// The server's copy of the queue under Octo Connect: a pause the server asked for (another
// device took the music) saves nothing, a pause made here still saves, and a queue taken over
// from another device is saved exactly once, with the server's stamp kept so it is never
// offered back as someone else's.
package app.winters.octo.server

import androidx.test.core.app.ApplicationProvider
import app.winters.octo.data.Drains
import app.winters.octo.data.Session
import app.winters.octo.playback.QueueSnapshot
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.SubsonicClient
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueSyncConnectTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val saves = AtomicInteger(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val payload = when (request.url.pathSegments.last().removeSuffix(".view")) {
                    "savePlayQueue" -> {
                        saves.incrementAndGet()
                        ""
                    }
                    "getPlayQueue" -> ""","playQueue":{"current":"sa","position":5000,"changed":"$SAVED_AT","changedBy":"Octo","entry":[{"id":"sa","title":"A"},{"id":"sb","title":"B"}]}"""
                    else -> ""
                }
                return MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$payload}}""").build()
            }
        }
        server.start()
    }

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    // A kept server of its own for each test, so what one test keeps is not another's.
    private fun sync(): QueueSync {
        val session = Session(
            SubsonicClient(server.url("/"), Credentials("winters", "pw"), OkHttpClient()),
            null,
            null,
            isOcto = true,
            adminReachable = false,
            extensions = emptySet(),
            id = "kept-${UUID.randomUUID()}",
        )
        return QueueSync(
            ApplicationProvider.getApplicationContext(),
            { session },
            { session },
            { _, ids -> ids.associateWith { "s$it" } },
            Drains(temp.newFolder()),
            scope,
            saveAfterMs = 50,
        )
    }

    private fun snapshot(index: Int, positionMs: Long) = QueueSnapshot(listOf("a", "b"), emptyList(), index, positionMs, repeatMode = 0, shuffle = false)

    @Test
    fun aPauseTheServerAskedForSavesNoQueueButAPauseHereDoes() = runBlocking {
        val sync = sync()
        sync.skipNextPauseSave()
        sync.paused(snapshot(0, 5_000))
        sync.settled()
        assertEquals(0, saves.get())
        assertNull(sync.lastSaved)

        sync.paused(snapshot(0, 9_000))
        sync.settled()
        assertEquals(1, saves.get())
    }

    @Test
    fun aQueueTakenOverIsSavedOnceAndNeverOfferedBack() = runBlocking {
        val sync = sync()
        sync.saveNow(snapshot(0, 5_000))
        sync.settled()
        // The move's new song comes on and the queue settles, as the player reports it.
        sync.changed(snapshot(0, 5_400))
        sync.settled()
        assertEquals(1, saves.get())
        assertNotNull(sync.lastSaved)
        // The server's copy is newer than anything saved here, but it is this phone's own.
        sync.checkNow()
        assertNull(sync.offer.value)
    }

    @Test
    fun anOfferWaitsWhileAnotherDevicePlays() = runBlocking {
        val sync = sync()
        sync.holdOffers = { true }
        sync.checkNow()
        assertNull(sync.offer.value)
        sync.holdOffers = { false }
        sync.checkNow()
        assertNotNull(sync.offer.value)
    }

    private companion object {
        // Later than any save made here, so only the kept stamp tells it apart.
        const val SAVED_AT = "2099-01-01T00:00:00Z"
    }
}
