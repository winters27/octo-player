package app.winters.octo.discovery

import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.ui.album.found
import app.winters.octo.ui.album.listed
import app.winters.octo.ui.paging.WHOLE_ALBUM_MAX
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AlbumFillInListingTest {
    private val server = MockWebServer()
    private val drains = Files.createTempDirectory("fill-in-drain").toFile()
    private val json = Json { encodeDefaults = false }

    @After
    fun close() {
        server.close()
        drains.deleteRecursively()
    }

    private fun client(): SubsonicClient {
        server.start()
        return SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient())
    }

    @Test
    fun listingUpToPreservesOctoFillInPendingBeforeAndAfterSongs() = runTest {
        val libOnly = json.encodeToString(ListSerializer(Song.serializer()), listOf(listed(1)))
        val full = json.encodeToString(ListSerializer(Song.serializer()), listOf(listed(1), found(2)))
        server.enqueue(
            MockResponse.Builder().body(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","album":{"id":"al1","name":"A","octoFillInPending":true,"song":$libOnly}}}""",
            ).build(),
        )
        server.enqueue(
            MockResponse.Builder().body(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","album":{"id":"al1","name":"A","song":$libOnly,"octoFillInPending":true}}}""",
            ).build(),
        )
        server.enqueue(
            MockResponse.Builder().body(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","album":{"id":"al1","name":"A","song":$full}}}""",
            ).build(),
        )
        val c = client()
        val (a1, s1) = c.listingUpTo("al1", File(drains, "1.json"), WHOLE_ALBUM_MAX)
        val (a2, s2) = c.listingUpTo("al1", File(drains, "2.json"), WHOLE_ALBUM_MAX)
        val (a3, s3) = c.listingUpTo("al1", File(drains, "3.json"), WHOLE_ALBUM_MAX)
        assertTrue(a1.octoFillInPending)
        assertEquals(1, s1!!.size)
        assertTrue(a2.octoFillInPending)
        assertEquals(1, s2!!.size)
        assertFalse(a3.octoFillInPending)
        assertEquals(2, s3!!.size)
    }

    @Test
    fun albumPollingHandlesSubsonicErrorWithoutWipingAndPropagatesCancellation() = runTest {
        var shown = listOf("s1")
        var asks = 0
        pollAlbumFillIn(
            pending = { it.second },
            ask = {
                asks++
                try {
                    when (asks) {
                        1 -> listOf("s1") to true
                        2 -> throw SubsonicException.Server(500, "busy")
                        else -> listOf("s1", "find2") to false
                    }
                } catch (e: SubsonicException) {
                    null
                }
            },
            show = { shown = it.first },
        )
        assertEquals(2, asks)
        assertEquals(1_500L, currentTime)
        assertEquals(listOf("s1"), shown)

        var cancelled: CancellationException? = null
        try {
            pollAlbumFillIn<Pair<List<String>, Boolean>>(
                pending = { it.second },
                ask = {
                    try {
                        throw CancellationException("stopped")
                    } catch (e: SubsonicException) {
                        null
                    }
                },
                show = { shown = it.first },
            )
        } catch (e: CancellationException) {
            cancelled = e
        }
        assertNotNull(cancelled)
    }
}
