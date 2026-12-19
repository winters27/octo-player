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
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalComposeUiApi::class)
class AlbumFillInPageTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val quick = List(5) { 25L }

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

    private fun spoken(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()

    private fun ImageComposeScene.shows(words: String): Boolean =
        semanticsOwners.any { owner -> find(owner.unmergedRootSemanticsNode) { text(it) == words || spoken(it) == words } != null }

    private fun librarySong(id: String, title: String, track: Int? = null) =
        songJson(id, title, artist = "Kavinsky", album = "OutRun", albumId = "al-1").let { json ->
            if (track == null) json else json.dropLast(1) + ""","track":$track}"""
        }

    private fun outsideSong(id: String, title: String, track: Int? = null) =
        librarySong(id, title, track).dropLast(1) + ""","isExternal":true}"""

    private fun albumJson(songCount: Int, pending: Boolean, vararg songs: String) =
        """"album":{"id":"al-1","name":"OutRun","artist":"Kavinsky","songCount":$songCount,"duration":${200 * songCount}""" +
            (if (pending) ""","octoFillInPending":true""" else "") +
            ""","song":[${songs.joinToString(",")}]}"""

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

    private fun scene(app: AppState, waits: List<Long> = quick) = ImageComposeScene(1200, 900, Density(1f)) {
        CompositionLocalProvider(LocalAlbumFillInWaitsMs provides waits) {
            AlbumPage(app, Visit(0, Page.Album("al-1"), null), "al-1")
        }
    }

    @Test
    fun albumPagePollsUntilFilledInAndStopsOnceDone() {
        val asks = AtomicInteger()
        server.answerBy("getAlbum") {
            val n = asks.incrementAndGet()
            if (n < 3) {
                server.ok(albumJson(1, pending = true, librarySong("l1", "Nightcall")))
            } else {
                server.ok(albumJson(2, pending = false, librarySong("l1", "Nightcall"), outsideSong("x2", "Rampage")))
            }
        }
        val app = openApp()
        val scene = scene(app)
        try {
            waitFor {
                scene.render()
                scene.shows("Rampage")
            }
            val settled = asks.get()
            assertEquals(3, settled)
            Thread.sleep(120)
            scene.render()
            assertEquals("must stop asking once octoFillInPending is false", settled, asks.get())
            assertFalse("the finding line goes once the songs came", scene.shows("Finding the rest of this album"))
            assertFalse(scene.shows("Couldn't find the rest right now"))
        } finally {
            scene.close()
        }
    }

    @Test
    fun albumPageSaysItIsFindingAndHoldsTheMissingTracksPlaces() {
        val released = AtomicBoolean(false)
        server.answerBy("getAlbum") {
            if (!released.get()) {
                server.ok(albumJson(2, pending = true, librarySong("l1", "Nightcall", 1), librarySong("l3", "Odd Look", 3)))
            } else {
                server.ok(
                    albumJson(3, pending = false, librarySong("l1", "Nightcall", 1), outsideSong("x2", "Rampage", 2), librarySong("l3", "Odd Look", 3)),
                )
            }
        }
        val app = openApp()
        val scene = scene(app, List(5) { 400L })
        try {
            waitFor {
                scene.render()
                scene.shows("Finding the rest of this album") && scene.shows("Track 2, still being found")
            }
            released.set(true)
            waitFor {
                scene.render()
                scene.shows("Rampage")
            }
            assertFalse("the place goes once its song is there", scene.shows("Track 2, still being found"))
            assertFalse(scene.shows("Finding the rest of this album"))
        } finally {
            scene.close()
        }
    }

    @Test
    fun albumPageSaysQuietlyWhenTheRestDidNotComeInTime() {
        val asks = AtomicInteger()
        server.answerBy("getAlbum") {
            asks.incrementAndGet()
            server.ok(albumJson(2, pending = true, librarySong("l1", "Nightcall", 1), librarySong("l3", "Odd Look", 3)))
        }
        val app = openApp()
        val scene = scene(app)
        try {
            waitFor {
                scene.render()
                scene.shows("Couldn't find the rest right now")
            }
            assertEquals("one ask, then one after each of the five waits", 6, asks.get())
            assertFalse("the places go when it gives up", scene.shows("Track 2, still being found"))
            assertFalse(scene.shows("Finding the rest of this album"))
            assertTrue(scene.shows("Nightcall"))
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
                server.ok(albumJson(1, pending = true, librarySong("l1", "Nightcall")))
            } else {
                server.failed(0, "busy")
            }
        }
        val app = openApp()
        val scene = scene(app)
        try {
            waitFor {
                scene.render()
                asks.get() >= 2 && scene.shows("Nightcall")
            }
            Thread.sleep(120)
            scene.render()
            assertEquals("a failed retry stops further polling", 2, asks.get())
            assertTrue("existing songs stay shown after retry error", scene.shows("Nightcall"))
            assertTrue("a failed retry says the rest did not come", scene.shows("Couldn't find the rest right now"))
        } finally {
            scene.close()
        }
    }

    @Test
    fun albumPageDoesNotPollWithoutPendingFlag() {
        val asks = AtomicInteger()
        server.answerBy("getAlbum") {
            asks.incrementAndGet()
            server.ok(albumJson(1, pending = false, librarySong("l1", "Nightcall")))
        }
        val app = openApp()
        val scene = scene(app)
        try {
            waitFor {
                scene.render()
                scene.shows("Nightcall")
            }
            Thread.sleep(120)
            scene.render()
            assertEquals(1, asks.get())
            assertFalse(scene.shows("Finding the rest of this album"))
        } finally {
            scene.close()
        }
    }

    @Test
    fun songsThatArriveWhileTheAlbumPlaysJoinTheQueueInAlbumOrder() {
        val released = AtomicBoolean(false)
        server.answerBy("getAlbum") {
            if (!released.get()) {
                server.ok(albumJson(2, pending = true, librarySong("l1", "Nightcall", 1), librarySong("l3", "Odd Look", 3)))
            } else {
                server.ok(
                    albumJson(3, pending = false, librarySong("l1", "Nightcall", 1), outsideSong("x2", "Rampage", 2), librarySong("l3", "Odd Look", 3)),
                )
            }
        }
        val app = openApp()
        val scene = scene(app, List(5) { 400L })
        try {
            waitFor {
                scene.render()
                scene.shows("Finding the rest of this album")
            }
            app.play(listOf(Song(id = "l1", title = "Nightcall", track = 1), Song(id = "l3", title = "Odd Look", track = 3)))
            waitFor { app.player.state.value.current?.song?.id == "l1" }
            released.set(true)
            waitFor {
                scene.render()
                app.player.state.value.queue.map { it.song.id } == listOf("l1", "x2", "l3")
            }
            assertEquals(app.player.state.value.current?.source, app.player.state.value.queue[1].source)
        } finally {
            scene.close()
        }
    }
}
