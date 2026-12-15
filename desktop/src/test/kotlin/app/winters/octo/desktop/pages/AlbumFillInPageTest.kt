package app.winters.octo.desktop.pages

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalComposeUiApi::class)
class AlbumFillInPageTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("waited too long", what())
    }

    private fun find(node: SemanticsNode, test: (SemanticsNode) -> Boolean): SemanticsNode? {
        if (test(node)) return node
        return node.children.firstNotNullOfOrNull { find(it, test) }
    }

    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }

    private fun librarySong(id: String, title: String) =
        songJson(id, title, artist = "Kavinsky", album = "OutRun", albumId = "al-1")

    private fun outsideSong(id: String, title: String) =
        songJson(id, title, artist = "Kavinsky", album = "OutRun", albumId = "al-1").dropLast(1) + ""","isExternal":true}"""

    private fun openApp(): AppState {
        server.answer("getAlbumList2", """"albumList2":{"album":[{"id":"al-1","name":"OutRun","artist":"Kavinsky","songCount":1}]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("search3", """"searchResult3":{"song":[${librarySong("l1", "Nightcall")}]}""")
        val settings = SettingsStore(File(temp.root, "settings-${System.nanoTime()}.json"), 0)
        val http = OkHttpClient()
        val app = AppState(
            settings,
            Accounts(settings, SessionOnlySecrets(), http),
            http,
            scope,
            DesktopOs.Windows,
            SilentPlayer(),
            OnlineLyrics(http, server.address.toHttpUrl()),
            restored = server.connection(listOf("octoAcquisitions:1")),
        )
        waitFor { app.library?.index != null }
        return app
    }

    @Test
    fun albumPagePollsUntilFilledInAndStopsOnceDone() {
        val asks = AtomicInteger()
        server.answerBy("getAlbum") {
            val n = asks.incrementAndGet()
            if (n < 3) {
                server.ok(""""album":{"id":"al-1","name":"OutRun","artist":"Kavinsky","songCount":1,"duration":200,"octoFillInPending":true,"song":[${librarySong("l1", "Nightcall")}]}""")
            } else {
                server.ok(""""album":{"id":"al-1","name":"OutRun","artist":"Kavinsky","songCount":2,"duration":400,"song":[${librarySong("l1", "Nightcall")},${outsideSong("x2", "Rampage")}]}""")
            }
        }
        val app = openApp()
        val scene = ImageComposeScene(1200, 900, Density(1f)) {
            CompositionLocalProvider(LocalAlbumFillInGapMs provides 25L) {
                AlbumPage(app, Visit(0, Page.Album("al-1"), null), "al-1")
            }
        }
        try {
            waitFor {
                scene.render()
                scene.semanticsOwners.any { owner -> find(owner.unmergedRootSemanticsNode) { text(it) == "Rampage" } != null }
            }
            val settled = asks.get()
            assertEquals(3, settled)
            Thread.sleep(120)
            scene.render()
            assertEquals("must stop asking once octoFillInPending is false", settled, asks.get())
        } finally {
            scene.close()
        }
    }

    @Test
    fun albumPageKeepsSongsWhenRetryFails() {
        val asks = AtomicInteger()
        server.answerBy("getAlbum") {
            val n = asks.incrementAndGet()
            if (n == 1) {
                server.ok(""""album":{"id":"al-1","name":"OutRun","artist":"Kavinsky","songCount":1,"duration":200,"octoFillInPending":true,"song":[${librarySong("l1", "Nightcall")}]}""")
            } else {
                server.failed(0, "busy")
            }
        }
        val app = openApp()
        val scene = ImageComposeScene(1200, 900, Density(1f)) {
            CompositionLocalProvider(LocalAlbumFillInGapMs provides 25L) {
                AlbumPage(app, Visit(0, Page.Album("al-1"), null), "al-1")
            }
        }
        try {
            waitFor {
                scene.render()
                asks.get() >= 2 && scene.semanticsOwners.any { owner -> find(owner.unmergedRootSemanticsNode) { text(it) == "Nightcall" } != null }
            }
            Thread.sleep(120)
            scene.render()
            assertEquals("a failed retry stops further polling", 2, asks.get())
            assertTrue(
                "existing songs stay shown after retry error",
                scene.semanticsOwners.any { owner -> find(owner.unmergedRootSemanticsNode) { text(it) == "Nightcall" } != null },
            )
        } finally {
            scene.close()
        }
    }

    @Test
    fun albumPageDoesNotPollWithoutPendingFlag() {
        val asks = AtomicInteger()
        server.answerBy("getAlbum") {
            asks.incrementAndGet()
            server.ok(""""album":{"id":"al-1","name":"OutRun","artist":"Kavinsky","songCount":1,"duration":200,"song":[${librarySong("l1", "Nightcall")}]}""")
        }
        val app = openApp()
        val scene = ImageComposeScene(1200, 900, Density(1f)) {
            CompositionLocalProvider(LocalAlbumFillInGapMs provides 25L) {
                AlbumPage(app, Visit(0, Page.Album("al-1"), null), "al-1")
            }
        }
        try {
            waitFor {
                scene.render()
                scene.semanticsOwners.any { owner -> find(owner.unmergedRootSemanticsNode) { text(it) == "Nightcall" } != null }
            }
            Thread.sleep(120)
            scene.render()
            assertEquals(1, asks.get())
        } finally {
            scene.close()
        }
    }
}
