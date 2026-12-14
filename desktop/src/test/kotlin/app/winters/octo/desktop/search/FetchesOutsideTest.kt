package app.winters.octo.desktop.search

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.downloadGrantForTests
import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.refusalNote
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The backstop behind every screen: while this account's add does not
// download (Stream only, Off, or a family save), Fetches stars nothing,
// changes no phase, and says why.
class FetchesOutsideTest {
    private val server = FakeServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val ok = downloadGrantForTests()

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun fetches(add: OutsideAdd, mode: OutsideMusic, said: MutableList<String>) =
        Fetches(server.client(), scope, pollMs = 50, outsideAdd = { add }, mode = { mode }, onRefused = { said += it })

    @Test
    fun anAccountWhoseAddDoesNotDownloadAsksForNothing() = runBlocking {
        server.answer("star")
        val cases = listOf(
            OutsideAdd.None to OutsideMusic.StreamOnly,
            OutsideAdd.None to OutsideMusic.Off,
            OutsideAdd.Save to OutsideMusic.StreamOnly,
            OutsideAdd.Save to OutsideMusic.StreamAndSave,
        )
        for ((add, mode) in cases) {
            val said = ArrayList<String>()
            val fetches = fetches(add, mode, said)
            fetches.request("ext1", ok)
            fetches.requestAlbum("al", listOf(Song("ext2", "Two")), setOf("ext2"), ok)
            fetches.requestAlbum("al2", index = null, ok = ok)
            assertEquals(FetchPhase.None, fetches.phase("ext1"))
            assertEquals(FetchPhase.None, fetches.phase("ext2"))
            assertTrue(fetches.albums.value.isEmpty())
            assertTrue(fetches.askingAlbums.value.isEmpty())
            assertEquals(List(3) { refusalNote(mode, add) }, said)
        }
        delay(200)
        assertEquals(0, server.calls.count { it.url.pathSegments.last() in setOf("star", "starAlbums", "getAlbum") })
    }

    @Test
    fun anAccountWhoseAddDownloadsStillAsks() = runBlocking {
        server.answer("star")
        val said = ArrayList<String>()
        val fetches = fetches(OutsideAdd.Download, OutsideMusic.StreamAndSave, said)
        fetches.request("ext1", ok)
        assertEquals(FetchPhase.Waiting, fetches.phase("ext1"))
        withTimeout(5_000) { while (server.calls.none { it.url.pathSegments.last() == "star" }) delay(20) }
        assertTrue(said.isEmpty())
    }
}
