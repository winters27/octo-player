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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    private val reads = AtomicInteger(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var refusing = false
    @Volatile private var octoChanged: String? = null
    @Volatile private var serverChanged = SAVED_AT
    @Volatile private var clock = 1_000_000L

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val payload = when (request.url.pathSegments.last().removeSuffix(".view")) {
                    "savePlayQueue" -> {
                        if (refusing) {
                            return MockResponse.Builder().body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"busy"}}}""").build()
                        }
                        saves.incrementAndGet()
                        octoChanged?.let { ""","octoChanged":"$it"""" } ?: ""
                    }
                    "getPlayQueue" -> {
                        reads.incrementAndGet()
                        ""","playQueue":{"current":"sa","position":5000,"changed":"$serverChanged","changedBy":"Octo","entry":[{"id":"sa","title":"A"},{"id":"sb","title":"B"}]}"""
                    }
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
    private fun sync(id: String = "kept-${UUID.randomUUID()}"): QueueSync {
        val session = Session(
            SubsonicClient(server.url("/"), Credentials("winters", "pw"), OkHttpClient()),
            null,
            null,
            isOcto = true,
            adminReachable = false,
            extensions = emptySet(),
            id = id,
        )
        return QueueSync(
            ApplicationProvider.getApplicationContext(),
            { session },
            { session },
            { _, ids -> ids.associateWith { "s$it" } },
            Drains(temp.newFolder()),
            scope,
            saveAfterMs = 50,
            wallNow = { clock },
        )
    }

    private fun eventually(what: () -> Boolean) {
        repeat(400) {
            if (what()) return
            Thread.sleep(5)
        }
        assertTrue("never came", what())
    }

    @Test
    fun owedSaveOnLeaving() = runBlocking {
        val sync = sync()
        sync.played()
        sync.leavingApp(snapshot(1, 42_000))!!.join()
        assertEquals(1, saves.get())
        assertEquals(42_000L, sync.lastSaved?.positionMs)
        assertTrue("the music still plays, so its place stays owed", sync.owes)
        sync.paused(snapshot(1, 43_000))
        sync.settled()
        assertFalse("a pause's save pays it", sync.owes)
    }

    @Test
    fun swipeAwayMidSongAfterASongChangeSaveStillSends() = runBlocking {
        val sync = sync()
        sync.played()
        sync.changed(snapshot(1, 0))
        eventually { saves.get() == 1 }
        sync.settled()
        sync.leavingApp(snapshot(1, 42_000))?.join()
        assertEquals("the place the song reached goes out on leaving", 2, saves.get())
        assertEquals(42_000L, sync.lastSaved?.positionMs)
    }

    @Test
    fun ownQueueIsKnownAfterARestartOnAServerWithoutOctoChanged() = runBlocking {
        val id = "kept-${UUID.randomUUID()}"
        sync(id).floorTick(snapshot(0, 60_000))!!.join()
        assertEquals(1, saves.get())
        val restarted = sync(id)
        restarted.checkNow()
        assertNull("its own save is never offered back after a restart", restarted.offer.value)
        val other = sync()
        other.checkNow()
        assertNotNull("another account still sees the queue", other.offer.value)
    }

    @Test
    fun nothingOwedNothingSavedOnLeaving() = runBlocking {
        val sync = sync()
        assertNull(sync.leavingApp(snapshot(1, 42_000)))
        sync.settled()
        assertEquals(0, saves.get())
    }

    @Test
    fun onDestroySaveSurvivesScopeCancel() = runBlocking {
        val sync = sync()
        val service = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        sync.played()
        val save = service.async { sync.leavingApp(snapshot(0, 7_000)) }.await()
        service.cancel()
        save!!.join()
        assertEquals("the save outlives the service's work", 1, saves.get())
    }

    @Test
    fun owedSaveNeverOverwritesANewerQueue() = runBlocking {
        val sync = savedOnce()
        refusing = true
        sync.paused(snapshot(1, 9_000))
        sync.settled()
        assertTrue("a refused save stays owed", sync.owes)
        refusing = false
        sync.retryOwed()
        eventually { saves.get() == 2 && !sync.owes }

        refusing = true
        sync.paused(snapshot(0, 12_000))
        sync.settled()
        assertTrue(sync.owes)
        refusing = false
        serverChanged = "2100-01-01T00:00:00Z"
        sync.retryOwed()
        eventually { !sync.owes }
        assertEquals("a newer queue from elsewhere is never saved over", 2, saves.get())
    }

    @Test
    fun owedSaveDroppedAfterAnHour() = runBlocking {
        val sync = savedOnce()
        refusing = true
        sync.paused(snapshot(1, 6_000))
        sync.settled()
        refusing = false
        sync.retryOwed()
        eventually { saves.get() == 2 && !sync.owes }

        refusing = true
        sync.paused(snapshot(0, 7_000))
        sync.settled()
        refusing = false
        clock += OWED_SAVE_MAX_AGE_MS + 1
        sync.retryOwed()
        eventually { !sync.owes }
        assertEquals("an hour-old save is let go", 2, saves.get())
    }

    // A phone that saved once, so the server's queue is its own (by the time the save answered).
    private suspend fun savedOnce(): QueueSync {
        val sync = sync()
        octoChanged = SAVED_AT
        sync.paused(snapshot(0, 5_000))
        sync.settled()
        assertEquals(1, saves.get())
        return sync
    }

    @Test
    fun floorSavesOnlyWhileConnectIsNotOnline() = runBlocking {
        val sync = sync()
        sync.connectOnline = { true }
        assertNull(sync.floorTick(snapshot(0, 60_000)))
        sync.settled()
        assertEquals(0, saves.get())
        sync.connectOnline = { false }
        sync.floorTick(snapshot(0, 60_000))!!.join()
        assertEquals(1, saves.get())
    }

    @Test
    fun floorSaveWithoutOctoChangedSkipsTheRefetch() = runBlocking {
        val sync = sync()
        sync.floorTick(snapshot(0, 60_000))!!.join()
        assertEquals(1, saves.get())
        assertEquals("a floor save asks the server nothing more", 0, reads.get())
        sync.paused(snapshot(1, 61_000))
        sync.settled()
        assertEquals("a save from a server without octoChanged reads its time back", 1, reads.get())
        octoChanged = "2099-01-01T00:00:00Z"
        sync.paused(snapshot(0, 62_000))
        sync.settled()
        assertEquals("the save's own answer carries its time", 1, reads.get())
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
