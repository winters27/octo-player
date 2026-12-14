package app.winters.octo.desktop.perf

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.winters.octo.design.LocalTyping
import app.winters.octo.design.TypingState
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.library.LibraryState
import app.winters.octo.desktop.library.coverLoader
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.server.SignInOutcome
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.ui.LocalWindowShown
import app.winters.octo.desktop.ui.Shell
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.Artist
import app.winters.octo.subsonic.Library
import app.winters.octo.subsonic.Song
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class SettingsSwapPerfTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun measureSettingsMenuSwap() {
        assumeTrue(System.getenv("OCTO_PERF") == "1")
        measureScenario("same-width", sidebarRail = false, sidebarWidth = 260f)
        measureScenario("rail-to-settings", sidebarRail = true, sidebarWidth = 220f)
    }

    private fun measureScenario(label: String, sidebarRail: Boolean, sidebarWidth: Float) {
        val library = madeUpLibrary(2_500)
        FakeServer().use { server ->
            serve(server, library)
            val root = folder.newFolder()
            val settings = SettingsStore(File(root, "settings.json"))
            settings.update {
                it.copy(
                    lyrics = it.lyrics.copy(online = false),
                    frame = it.frame.copy(sidebarRail = sidebarRail, sidebarWidth = sidebarWidth),
                )
            }
            val http = OkHttpClient()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            lateinit var app: AppState
            SwingUtilities.invokeAndWait {
                app = AppState(settings, Accounts(settings, SessionOnlySecrets(), http), http, scope, DesktopOs.Windows, SilentPlayer(), restored = null)
            }
            SingletonImageLoader.setUnsafe(coverLoader(PlatformContext.INSTANCE, http, File(root, "cache")))
            val scene = ImageComposeScene(1280, 800, Density(1f), coroutineContext = Dispatchers.Main) {
                CompositionLocalProvider(LocalTyping provides TypingState(), LocalWindowShown provides true) {
                    Shell(app, null) {}
                }
            }
            val gpu = offscreenGpu()
            val target = gpu?.let { GpuTarget(it, 1280, 800) }
            target?.let { swapSurface(scene, it.surface) }
            try {
                val done = runBlocking { app.accounts.signIn(server.address, "winters", "pw") } as SignInOutcome.Done
                SwingUtilities.invokeAndWait { app.signedIn(done.connection) }
                var nanos = 0L
                fun stepFrame(): Double {
                    nanos += 16_666_667L
                    var elapsedMs = 0.0
                    SwingUtilities.invokeAndWait {
                        val t0 = System.nanoTime()
                        scene.render(nanos)
                        target?.finish()
                        elapsedMs = (System.nanoTime() - t0) / 1e6
                    }
                    return elapsedMs
                }
                val startWait = System.nanoTime()
                while (app.library?.state?.value !is LibraryState.Ready) {
                    check(System.nanoTime() - startWait < 60_000_000_000L)
                    stepFrame()
                    Thread.sleep(2)
                }
                SwingUtilities.invokeAndWait {
                    app.play(app.library!!.index!!.songs.take(20), 0)
                    app.player.pause()
                    app.navigator.go(Page.Songs)
                }
                repeat(12) { stepFrame() }

                fun measureTransition(action: () -> Unit): Triple<Double, Double, List<Double>> {
                    SwingUtilities.invokeAndWait(action)
                    val times = List(26) { stepFrame() }
                    return Triple(times.first(), times.max(), times)
                }

                val (coldF0, coldMax, coldAll) = measureTransition { app.openSettings() }
                val (closeF0, closeMax, closeAll) = measureTransition { app.navigator.back() }
                val (warmF0, warmMax, warmAll) = measureTransition { app.openSettings() }
                val (close2F0, close2Max, close2All) = measureTransition { app.navigator.back() }

                fun fmt(name: String, f0: Double, max: Double, all: List<Double>) {
                    val sorted = all.sorted()
                    val med = sorted[sorted.size / 2]
                    val mid = all.subList(1, 15).sorted()[7]
                    val tail = all.subList(15, all.size).sorted()[(all.size - 15) / 2]
                    val over16 = all.count { it > 16.7 }
                    val total = all.sum()
                    println("SETTINGS_SWAP[$label][$name]: frame0=${"%.2f".format(f0)}ms max=${"%.2f".format(max)}ms median=${"%.2f".format(med)}ms f1_14=${"%.2f".format(mid)}ms f15_25=${"%.2f".format(tail)}ms total26=${"%.1f".format(total)}ms over16ms=$over16/26")
                }
                fmt("cold-open", coldF0, coldMax, coldAll)
                fmt("close-1", closeF0, closeMax, closeAll)
                fmt("warm-open", warmF0, warmMax, warmAll)
                fmt("close-2", close2F0, close2Max, close2All)
            } finally {
                SwingUtilities.invokeAndWait { scene.close() }
                target?.close()
                gpu?.close()
                scope.cancel()
                SingletonImageLoader.reset()
            }
        }
    }

    private fun serve(server: FakeServer, library: Library) {
        val json = Json { encodeDefaults = false; explicitNulls = false }
        fun songs(list: List<Song>) = json.encodeToString(ListSerializer(Song.serializer()), list)
        fun albums(list: List<Album>) = json.encodeToString(ListSerializer(Album.serializer()), list)
        fun artists(list: List<Artist>) = json.encodeToString(ListSerializer(Artist.serializer()), list)
        server.answer("ping", type = "octo")
        server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[]""", type = "octo")
        server.answerBy("getAlbumList2") { request ->
            val size = request.url.queryParameter("size")?.toIntOrNull() ?: 10
            val offset = request.url.queryParameter("offset")?.toIntOrNull() ?: 0
            server.ok(""""albumList2":{"album":${albums(library.albums.drop(offset).take(size))}}""")
        }
        server.answer("getArtists", """"artists":{"index":[{"name":"A","artist":${artists(library.artists)}}]}""")
        server.answerBy("search3") { request ->
            val count = request.url.queryParameter("songCount")?.toIntOrNull() ?: 20
            val offset = request.url.queryParameter("songOffset")?.toIntOrNull() ?: 0
            server.ok(""""searchResult3":{"song":${songs(library.songs.drop(offset).take(count))},"album":[],"artist":[]}""")
        }
        server.answer("getStarred2", """"starred2":{}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        val blankCover = org.jetbrains.skia.Surface.makeRasterN32Premul(8, 8).use {
            it.canvas.clear(0xFF283238.toInt())
            it.makeImageSnapshot().use { img -> img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes }
        }
        server.fileBy("getCoverArt") { blankCover }
    }
}
