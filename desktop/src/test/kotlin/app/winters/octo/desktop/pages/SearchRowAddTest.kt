package app.winters.octo.desktop.pages

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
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
import app.winters.octo.desktop.search.SearchState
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

// The "+" at the end of a found song's row in the Search page's song table,
// in a 1600 wide window: a click asks the server for that song, stays on
// Search and plays nothing. Reported from a real build: the click opened the
// song's artist instead.
@OptIn(ExperimentalComposeUiApi::class)
class SearchRowAddTest {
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

    @Test
    fun aFoundSongsPlusAsksForItAndStaysOnSearch() {
        val library = songJson("lib1", "Nightcall", artist = "Kavinsky")
        val finds = songJson("find1", "Gnx", artist = "Kianush", album = "Instinkt") + "," + songJson("find2", "Gnx (Remix)", artist = "Kianush", album = "Instinkt (Remixes)")
        server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answerBy("search3") { request ->
            val songs = if (request.url.queryParameter("query").isNullOrEmpty()) library else "$library,$finds"
            server.ok(""""searchResult3":{"song":[$songs]}""")
        }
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
        app.search!!.type("gnx")
        waitFor("search finds the songs online") { (app.search!!.state as? SearchState.Done)?.found?.outside?.songs?.size == 2 }
        val page = app.navigator.current.page
        val scene = ImageComposeScene(1600, 1000, Density(1f)) { SearchPage(app, Visit(0, Page.Search, null)) }
        try {
            val begin = System.nanoTime()
            fun settle() = repeat(3) { scene.render(System.nanoTime() - begin).close(); Thread.sleep(30) }
            fun adds() = scene.semanticsOwners.flatMap { owner ->
                findAll(owner.unmergedRootSemanticsNode) { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Add to your library") == true }
            }
            waitFor("the found songs show their +") { settle(); adds().size >= 2 }
            val plus = adds().minBy { it.boundsInRoot.top }.boundsInRoot
            scene.sendPointerEvent(PointerEventType.Move, plus.center)
            val rested = System.currentTimeMillis() + 1_500
            while (System.currentTimeMillis() < rested) settle()
            scene.sendPointerEvent(PointerEventType.Press, plus.center, buttons = PointerButtons(isPrimaryPressed = true))
            scene.sendPointerEvent(PointerEventType.Release, plus.center)
            settle()
            fun starred() = server.calls.filter { it.url.pathSegments.last() == "star" }.mapNotNull { it.url.queryParameter("id") }
            waitFor("the + asks the server for its song") { starred().isNotEmpty() }
            assertEquals(listOf("find1"), starred())
            assertEquals("the + stays on Search", page, app.navigator.current.page)
            assertNull("the + must not play the row", silent.state.value.current)
        } finally {
            scene.close()
        }
    }
}
