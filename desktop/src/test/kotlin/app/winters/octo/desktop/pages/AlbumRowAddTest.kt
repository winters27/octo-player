package app.winters.octo.desktop.pages

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.nav.Visit
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songJson
import app.winters.octo.lyrics.OnlineLyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

// The "+" at the end of a song row on the real Album page, for an album
// found online: a click on it asks the server for that song, and the row
// does not play. Found on a real desktop build: the "+" took no click at all.
@OptIn(ExperimentalComposeUiApi::class)
class AlbumRowAddTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val silent = SilentPlayer()

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun waitFor(why: String, what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue(why, what())
    }

    private fun findAll(node: SemanticsNode, test: (SemanticsNode) -> Boolean): List<SemanticsNode> =
        (if (test(node)) listOf(node) else emptyList()) + node.children.flatMap { findAll(it, test) }

    private fun outside(id: String, title: String) =
        songJson(id, title, artist = "Kavinsky", album = "OutRun", albumId = "ext-album").dropLast(1) + ""","isExternal":true}"""

    @Test
    fun aRowsPlusAsksForItsSongAndDoesNotPlayIt() = clickTheSecondRowsPlus(1200)

    @Test
    fun aRowsPlusWorksInANarrowWindowToo() = clickTheSecondRowsPlus(820)

    @Test
    fun aRowsPlusWorksInATightTable() = clickTheSecondRowsPlus(700)

    @Test
    fun aRowsPlusWorksInTheTightestTable() = clickTheSecondRowsPlus(560)

    // Resting on the + first, long enough for tooltips to open.
    @Test
    fun aRowsPlusWorksAfterThePointerRestsOnIt() = clickTheSecondRowsPlus(1200, restMs = 1_500)

    private fun clickTheSecondRowsPlus(width: Int, restMs: Long = 0) {
        server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("search3", """"searchResult3":{"song":[]}""")
        server.answer("getAlbum", """"album":{"id":"ext-album","name":"OutRun","artist":"Kavinsky","songCount":2,"duration":400,"song":[${outside("x1", "Nightcall")},${outside("x2", "Rampage")}]}""")
        server.answer("star")
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[]}""")
        val settings = SettingsStore(File(temp.root, "settings.json"), 0)
        val http = OkHttpClient()
        val app = AppState(
            settings,
            Accounts(settings, SessionOnlySecrets(), http),
            http,
            scope,
            DesktopOs.Windows,
            silent,
            OnlineLyrics(http, server.address.toHttpUrl()),
            restored = server.connection(listOf("octoAcquisitions:1")),
        )
        waitFor("the library loads") { app.library?.index != null }
        val scene = ImageComposeScene(width, 900, Density(1f)) { AlbumPage(app, Visit(0, Page.Album("ext-album"), null), "ext-album") }
        try {
            val begin = System.nanoTime()
            fun settle() = repeat(3) { scene.render(System.nanoTime() - begin).close(); Thread.sleep(30) }
            fun adds() = scene.semanticsOwners.flatMap { owner ->
                findAll(owner.unmergedRootSemanticsNode) { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Add to your library") == true }
            }
            waitFor("the rows show their +") { settle(); adds().size >= 2 }
            val plus = adds().maxBy { it.boundsInRoot.top }.boundsInRoot
            assertTrue("the + is inside the window", plus.right <= width)
            scene.sendPointerEvent(PointerEventType.Move, plus.center)
            settle()
            val rested = System.currentTimeMillis() + restMs
            while (System.currentTimeMillis() < rested) settle()
            scene.sendPointerEvent(PointerEventType.Press, plus.center, buttons = PointerButtons(isPrimaryPressed = true))
            scene.sendPointerEvent(PointerEventType.Release, plus.center)
            settle()
            fun starred() = server.calls.filter { it.url.pathSegments.last() == "star" }.mapNotNull { it.url.queryParameter("id") }
            waitFor("the + asks the server for its song") { starred().isNotEmpty() }
            assertEquals(listOf("x2"), starred())
            assertNull("the + must not play the row", silent.state.value.current)
        } finally {
            scene.close()
        }
    }
}
