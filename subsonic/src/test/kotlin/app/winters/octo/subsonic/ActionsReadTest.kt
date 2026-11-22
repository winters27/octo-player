package app.winters.octo.subsonic

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The one read of what the signed-in user may do: four states, and what each
// answer of the server comes to.
class ActionsReadTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun client() = SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient())

    private fun body(text: String) = server.enqueue(MockResponse.Builder().body(text).build())

    private fun ok(inner: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true,$inner}}"""

    private val actions = """"libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"""

    private val octo = """"openSubsonicExtensions":[{"name":"octoAcquisitions","versions":[1]}]"""

    // Red when a missing answer reads as library actions switched off.
    @Test
    fun anAnswerWithActionsIsRead() = runTest {
        body(ok(actions))
        val read = client().readActions()
        assertTrue(read is ActionsRead.Read)
        assertEquals(true, read.actionsOrNull?.enabled)
        assertEquals("/rest/getLibraryActions", server.takeRequest().url.encodedPath)
    }

    @Test
    fun anAnswerWithNoActionsAtAllIsAFailedReadNotNoActions() = runTest {
        body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
        assertEquals(ActionsRead.Failed, client().readActions())
    }

    @Test
    fun aRefusedAnswerIsAFailedRead() = runTest {
        body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Unknown method"}}}""")
        assertEquals(ActionsRead.Failed, client().readActions())
    }

    // Positive twin: an earlier read that succeeded is kept through a failure
    // that follows, where there was none it is Failed.
    @Test
    fun aFailureAfterARightReadKeepsTheRead() = runTest {
        val before = ActionsRead.Read(LibraryActions(enabled = true, allowed = true, dryRun = false, actions = listOf("remove")))
        server.enqueue(MockResponse.Builder().code(500).body("down").build())
        assertEquals(before, client().readActions(before))
        server.enqueue(MockResponse.Builder().code(500).body("down").build())
        assertEquals(ActionsRead.Failed, client().readActions(ActionsRead.NotRead))
    }

    @Test
    fun aServerThatIsNotOctoIsNotOctoAtOnceAndIsNeverAskedForActions() = runTest {
        body(ok(""""openSubsonicExtensions":[{"name":"songLyrics","versions":[1]}]"""))
        assertEquals(ActionsRead.NotOcto, client().readActionsOnOcto())
        assertEquals(1, server.requestCount)
    }

    // Red when the read still waits for octoLibraryActions to be listed: an
    // Octo server with library actions off lists only octoAcquisitions.
    @Test
    fun anOctoServerIsReadEvenWhenItListsNoLibraryActionsExtension() = runTest {
        body(ok(octo))
        body(ok(actions))
        val read = client().readActionsOnOcto()
        assertTrue(read is ActionsRead.Read)
        assertEquals(2, server.requestCount)
    }
}
