package app.winters.octo.desktop.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.winters.octo.design.LocalTyping
import app.winters.octo.design.TypingState
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.search.SearchFilter
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.server.SignInOutcome
import app.winters.octo.desktop.server.SignInRequest
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songJson
import app.winters.octo.lyrics.OnlineLyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities

// Pictures of a library artist's page with their releases found online
// beside the library's (Library songs only off and on), and search's All,
// Albums and Artists views with outside cards, at a wide and a narrow
// window, for the polish pass. Only when asked:
// OCTO_SHOTS=1 ./gradlew :desktop:test --tests '*ArtistOutsideShotsTest*'.
class ArtistOutsideShotsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun album(id: String, name: String, year: Int, outside: Boolean, type: String = "Album") =
        """{"id":"$id","name":"$name","artist":"Charli xcx","artistId":"r1","coverArt":"$id","year":$year,"songCount":${if (outside) 12 else 1},"isExternal":$outside,"releaseTypes":["$type"]}"""

    private val library = listOf(album("lib-brat", "Brat", 2024, false), album("lib-crash", "CRASH", 2022, false))
    private val outside = listOf(
        album("x-sucker", "SUCKER", 2014, true), album("x-pop2", "Pop 2", 2017, true, "Mixtape"),
        album("x-boys", "Boys", 2017, true, "Single"), album("x-vroom", "Vroom Vroom", 2016, true, "EP"),
        album("x-charli", "Charli", 2019, true), album("x-hnmc", "how i'm feeling now", 2020, true),
    )

    private fun serve(server: FakeServer) {
        server.answer("ping", type = "octo")
        server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[{"name":"octoAcquisitions","versions":[1]}]""", type = "octo")
        server.answer("getAlbumList2", """"albumList2":{"album":[${library.joinToString(",")}]}""")
        server.answer("getArtists", """"artists":{"index":[{"name":"C","artist":[{"id":"r1","name":"Charli xcx","albumCount":2}]}]}""")
        server.answer("getArtist", """"artist":{"id":"r1","name":"Charli xcx","albumCount":8,"album":[${(library + outside).joinToString(",")}]}""")
        server.answerBy("getAlbum") { request ->
            val id = request.url.queryParameter("id").orEmpty()
            server.ok(""""album":{"id":"$id","name":"$id","artist":"Charli xcx","artistId":"r1","song":[${songJson("s-$id", "Song of $id", artist = "Charli xcx", album = id, albumId = id, duration = 180)}]}""")
        }
        val songs = library.indices.joinToString(",") { songJson("lib$it", "Track $it", artist = "Charli xcx", album = if (it == 0) "Brat" else "CRASH", albumId = if (it == 0) "lib-brat" else "lib-crash", duration = 190) }
        server.answerBy("search3") { request ->
            val query = request.url.queryParameter("query").orEmpty()
            val artists = """{"id":"r1","name":"Charli xcx","albumCount":2,"isExternal":false},{"id":"x-r2","name":"Charli XCX & Troye Sivan","isExternal":true},{"id":"x-r3","name":"Charlie Puth","isExternal":true},{"id":"x-r4","name":"Charli Adams","isExternal":true}"""
            if (query.isEmpty()) server.ok(""""searchResult3":{"song":[$songs]}""", type = "octo")
            else server.ok(""""searchResult3":{"artist":[$artists],"album":[${(library + outside).joinToString(",")}],"song":[$songs]}""", type = "octo")
        }
        server.answer("getTopSongs", """"topSongs":{"song":[]}""")
        server.answer("getArtistInfo2", """"artistInfo2":{}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("getAcquisitions", """"acquisitions":{"acquisition":[]}""", type = "octo")
        server.fileBy("getCoverArt") { cover(it.url.queryParameter("id").orEmpty()) }
    }

    @Test
    fun drawTheArtistPageAndSearchWithOutsideReleases() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        val out = File("build/shots").apply { mkdirs() }
        FakeServer().use { server ->
            serve(server)
            val settings = SettingsStore(File(folder.root, "settings.json"))
            settings.update { it.copy(lyrics = it.lyrics.copy(online = false)) }
            val http = OkHttpClient()
            val accounts = Accounts(settings, SessionOnlySecrets(), http)
            lateinit var app: AppState
            runBlocking { accounts.signIn(SignInRequest(server.address, "winters", "pw")) } as SignInOutcome.Done
            SwingUtilities.invokeAndWait {
                app = AppState(settings, accounts, http, CoroutineScope(SupervisorJob() + Dispatchers.Main), DesktopOs.Windows, SilentPlayer(), OnlineLyrics(http, server.address.toHttpUrl()), restored = accounts.restore(), listeningRoot = File(folder.root, "listening"))
            }
            for ((width, tag) in listOf(1440 to "wide", 1000 to "narrow")) {
                val scene = ImageComposeScene(width, 1000, Density(1f)) {
                    CompositionLocalProvider(LocalTyping provides TypingState()) { Shell(app, null) {} }
                }
                fun shot(name: String, settleMs: Long = 2_500) {
                    val begin = System.currentTimeMillis()
                    var t = 0L
                    while (System.currentTimeMillis() < begin + settleMs) {
                        SwingUtilities.invokeAndWait { scene.render(t) }
                        Thread.sleep(30)
                        t = (System.currentTimeMillis() - begin) * 1_000_000
                    }
                    File(out, "outside-$name-$tag.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                }
                shot("start", 3_000)
                SwingUtilities.invokeAndWait { settings.update { it.copy(libraryOnlyChoice = false) }; app.navigator.go(Page.Artist("r1")) }
                shot("artist")
                SwingUtilities.invokeAndWait { settings.update { it.copy(libraryOnlyChoice = true) } }
                shot("artist-library-only")
                SwingUtilities.invokeAndWait { settings.update { it.copy(libraryOnlyChoice = false) }; app.navigator.go(Page.Search) }
                SwingUtilities.invokeAndWait { app.search?.type("charli") }
                shot("search-all")
                SwingUtilities.invokeAndWait { app.search?.pick(SearchFilter.Albums) }
                shot("search-albums")
                SwingUtilities.invokeAndWait { app.search?.pick(SearchFilter.Artists) }
                shot("search-artists")
                SwingUtilities.invokeAndWait { app.search?.pick(SearchFilter.All); app.search?.type("") }
                scene.close()
            }
        }
    }

    // A cover of soft coloured shapes, in colours of its own for each id.
    private fun cover(id: String): ByteArray {
        val palette = listOf(0xFF1B2A4A, 0xFFE0703A, 0xFF3AA6A0, 0xFFF2D06B, 0xFF6B3A7A, 0xFFB8C4C9, 0xFF2F5D3A, 0xFFC0463F).map { it.toInt() }
        val seed = id.hashCode() and 0x7fffffff
        fun colour(n: Int) = palette[(seed / (n + 1) + n) % palette.size]
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(300, 300)
        val canvas = surface.canvas
        canvas.clear(colour(0))
        val paint = org.jetbrains.skia.Paint()
        paint.color = colour(1)
        canvas.drawCircle(60f + seed % 90, 100f, 90f, paint)
        paint.color = colour(2)
        canvas.drawCircle(220f, 140f + seed % 80, 110f, paint)
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }
}
