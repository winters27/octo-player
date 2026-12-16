// How soon a move of 400 songs onto this phone is loaded, through the playback service's own
// path (ServicePhone over the real queue window): 100 of the songs are in the library, 300 are
// not and go through a song resolver that takes 100 ms. The server keeps a move only if its
// answer comes within 7.5 s, and the answer also waits up to the start wait for the music to
// sound. A lookup that comes back after the start wait ran out never hands the player anything,
// while the details fill for songs past the move's rows runs to its end however the start went.
package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.connect.ConnectResult
import app.winters.octo.connect.FixedVolume
import app.winters.octo.connect.PhoneExecutor
import app.winters.octo.data.Drains
import app.winters.octo.discovery.SERVER_SOURCE
import app.winters.octo.discovery.libraryTrack
import app.winters.octo.discovery.putLibrary
import app.winters.octo.discovery.resolveEachRead
import app.winters.octo.server.QueueSync
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.Credentials
import app.winters.octo.connect.ServerPlay
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class ConnectMoveTimingTest {
    @get:Rule val temp = TemporaryFolder()

    private val songs = (0 until SONGS).associate { "srv$it" to Song("srv$it", title = "Title ${wordOf(it)}", artist = "Artist ${it % 7}") }
    private val rig = ServerStartRig(songs)

    @After
    fun close() = rig.close()

    private fun row(i: Int) = ConnectQueueRow(i, "srv$i", "Title ${wordOf(i)}", "Artist ${i % 7}", durationMs = 200_000)

    @Test
    fun fourHundredSongsMovedHereAreAnsweredInsideTheServersCommitWindow() {
        rig.db.putLibrary((0 until LINKED).map { libraryTrack("t$it", "Title ${wordOf(it)}", "Artist ${it % 7}") }) { "srv${it.id.removePrefix("t")}" }
        val resolves = AtomicInteger()
        val queueSync = QueueSync(ApplicationProvider.getApplicationContext(), { null }, { null }, { _, _ -> emptyMap() }, Drains(temp.newFolder()))
        val phone = ServicePhone(
            ServiceParts(
                player = rig.player,
                window = rig.window,
                scope = rig.scope,
                queueSync = queueSync,
                sources = rig.db.sourceDao(),
                catalog = rig.db.dao(),
                online = rig.db.onlineDao(),
                finds = rig.finds,
                sourceId = { SERVER_SOURCE },
                client = { null },
                problem = { null },
                resolve = { source, list ->
                    resolves.incrementAndGet()
                    delay(RESOLVER_MS)
                    resolveEachRead(rig.db.sourceDao(), rig.db.dao(), rig.db.onlineDao(), rig.finds, source, list)
                },
            ),
        )
        val executor = PhoneExecutor(
            phone = { phone },
            volume = FixedVolume(),
            sleep = null,
            main = Dispatchers.Main,
            queueRevision = { 0L },
            markRemoteStart = {},
            enabled = { true },
            pauseWhenElsewhere = { true },
            serverNow = { 0L },
            pausedBy = { _, _ -> },
            songsStayed = { _, _ -> },
            startWaitMs = 0,
        )
        val start = 150
        val load = ConnectLoadTransfer(
            queueTrackIds = (0 until SONGS).map { "srv$it" },
            queueTracks = (start - 20 until start + 20).map(::row),
            current = ConnectNowPlaying("srv$start", "Title ${wordOf(start)}", "Artist ${start % 7}", durationMs = 200_000),
            startIndex = start,
            positionMs = 30_000,
            play = false,
        )
        var result: ConnectResult? = null
        val began = System.nanoTime()
        rig.scope.launch { result = executor.run(ConnectCommand("m1", "pc", "PC", 0, ConnectAction.LoadTransfer(load))) }
        rig.until("the move answers") { result != null }
        val workMs = (System.nanoTime() - began) / 1_000_000
        val answerMs = workMs + PhoneExecutor.START_WAIT_MS
        println("U1 spike: $SONGS ids ($LINKED linked, ${SONGS - LINKED} not), resolver $RESOLVER_MS ms x ${resolves.get()} call(s): work $workMs ms, answer at most $answerMs ms")
        assertTrue("the move was taken: $result", result!!.ok)
        assertEquals("the songs not in the library are resolved in one call", 1, resolves.get())
        assertTrue("a song is loaded here", rig.current() != null)
        assertTrue("answered in at most $answerMs ms, inside the server's $COMMIT_MS ms", answerMs < COMMIT_MS)
    }

    @Test
    fun lateLookupAfterTimeoutNeverStartsSound() {
        val queueSync = QueueSync(ApplicationProvider.getApplicationContext(), { null }, { null }, { _, _ -> emptyMap() }, Drains(temp.newFolder()))
        val released = AtomicInteger()
        val phone = ServicePhone(
            ServiceParts(
                player = rig.player,
                window = rig.window,
                scope = rig.scope,
                queueSync = queueSync,
                sources = rig.db.sourceDao(),
                catalog = rig.db.dao(),
                online = rig.db.onlineDao(),
                finds = rig.finds,
                sourceId = { SERVER_SOURCE },
                client = { null },
                problem = { null },
                resolve = { source, list ->
                    delay(LATE_LOOKUP_MS)
                    released.incrementAndGet()
                    resolveEachRead(rig.db.sourceDao(), rig.db.dao(), rig.db.onlineDao(), rig.finds, source, list)
                },
            ),
        )
        val executor = PhoneExecutor(
            phone = { phone },
            volume = FixedVolume(),
            sleep = null,
            main = Dispatchers.Main,
            queueRevision = { 0L },
            markRemoteStart = {},
            enabled = { true },
            pauseWhenElsewhere = { true },
            serverNow = { 0L },
            pausedBy = { _, _ -> },
            songsStayed = { _, _ -> },
            startWaitMs = SHORT_WAIT_MS,
        )
        val load = ConnectLoadTransfer(
            queueTrackIds = listOf("srv1", "srv2"),
            current = ConnectNowPlaying("srv1", "Title ${wordOf(1)}", "Artist 1", durationMs = 200_000),
            positionMs = 30_000,
        )
        var result: ConnectResult? = null
        rig.scope.launch { result = executor.run(ConnectCommand("m1", "pc", "PC", 0, ConnectAction.LoadTransfer(load))) }
        rig.until("the move answers") { result != null }
        assertEquals("the lookup came back after the wait ran out", 1, released.get())
        assertEquals(ConnectErrorCode.TARGET_SLOW, result!!.errorCode)
        assertNull("nothing was handed to the player", rig.current())
    }

    private fun slowSongs(): SubsonicClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Thread.sleep(SLOW_SONG_MS)
            val id = chain.request().url.queryParameter("id").orEmpty()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","song":{"id":"$id","title":"Far $id","artist":"Far"}}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return SubsonicClient("http://localhost/".toHttpUrl(), Credentials("u", "p"), http)
    }

    @Test
    fun detailsFillOutlivesTheStartsDeadlineAndAPersonsPlay() {
        val queueSync = QueueSync(ApplicationProvider.getApplicationContext(), { null }, { null }, { _, _ -> emptyMap() }, Drains(temp.newFolder()))
        val resolved = CopyOnWriteArrayList<Song>()
        val client = slowSongs()
        val phone = ServicePhone(
            ServiceParts(
                player = rig.player,
                window = rig.window,
                scope = rig.scope,
                queueSync = queueSync,
                sources = rig.db.sourceDao(),
                catalog = rig.db.dao(),
                online = rig.db.onlineDao(),
                finds = rig.finds,
                sourceId = { SERVER_SOURCE },
                client = { client },
                problem = { null },
                resolve = { source, list ->
                    resolved += list
                    resolveEachRead(rig.db.sourceDao(), rig.db.dao(), rig.db.onlineDao(), rig.finds, source, list)
                },
            ),
        )
        val wanted = java.util.concurrent.atomic.AtomicBoolean(true)
        val ids = (0 until ROWS + 10).map { "srv$it" }
        val request = ServerPlay(ids, rows = (0 until ROWS).associateWith(::row), play = false, stillWanted = { wanted.get() })
        var started: Boolean? = null
        rig.scope.launch { started = phone.playServerSongs(request) }
        rig.until("the start answers") { started != null }
        assertTrue(started!!)
        wanted.set(false)
        rig.until("the songs past the rows get their details from the server") { resolved.any { it.id == "srv${ROWS + 5}" && it.title == "Far srv${ROWS + 5}" } }
    }

    private companion object {
        const val ROWS = 40
        const val SLOW_SONG_MS = 400L
        const val SONGS = 400
        const val LINKED = 100
        const val RESOLVER_MS = 100L
        const val COMMIT_MS = 7_500L
        const val SHORT_WAIT_MS = 300L
        const val LATE_LOOKUP_MS = 700L
    }
}
