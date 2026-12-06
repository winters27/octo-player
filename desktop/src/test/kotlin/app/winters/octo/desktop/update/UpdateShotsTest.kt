package app.winters.octo.desktop.update

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import app.winters.octo.design.LocalTyping
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.design.TypingState
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.server.SignInOutcome
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.ui.Shell
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.update.PlayerApp
import app.winters.octo.update.PlayerUpdater
import app.winters.octo.update.PlayerVersion
import app.winters.octo.update.ReleaseFeed
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Settings > About with an update ready, and the dot beside Settings in
// the sidebar, wide and folded to the rail. Only when asked:
// OCTO_SHOTS=1 ./gradlew :desktop:test --tests '*UpdateShotsTest*'.
// Saved as build/shots/update-*.png. The releases come from a pretend
// GitHub on this machine; nothing is installed.
class UpdateShotsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun drawAnUpdateReady() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        val out = File("build/shots").apply { mkdirs() }
        FakeReleases().use { github ->
            FakeServer().use { server ->
                github.publish("1.2.0", "- Octo keeps itself up to date, from its releases on GitHub.\n- Lyrics find their place faster after a seek.\n- The queue remembers where it was after a restart.")
                server.answer("ping", type = "octo")
                server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[]""", type = "octo")
                server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
                server.answer("getArtists", """"artists":{"index":[]}""")
                server.answer("search3", """"searchResult3":{}""")
                server.answer("getStarred2", """"starred2":{}""")
                server.answer("getPlaylists", """"playlists":{"playlist":[]}""")

                val settings = SettingsStore(File(folder.root, "settings.json"))
                settings.update { it.copy(lyrics = it.lyrics.copy(online = false)) }
                val http = OkHttpClient()
                val accounts = Accounts(settings, SessionOnlySecrets(), http)
                val running = PlayerVersion.parse("1.1.0")!!
                val downloads = folder.newFolder("updates")
                val updater = PlayerUpdater(
                    PlayerApp.Desktop, running,
                    ReleaseFeed(http, File(downloads, "releases.json"), "Octo test", apiBase = github.api),
                    http, downloads, listOf(github.publicKey),
                    pick = { installerFor(it, DesktopOs.Windows, "x64", null) },
                )
                val updates = DesktopUpdates(settings, UpdaterAvailability.On(running), DesktopOs.Windows, downloads, updater, start = { error("nothing starts in a picture") })
                runBlocking { updates.check() }
                check(updates.ready != null)

                lateinit var app: AppState
                SwingUtilities.invokeAndWait {
                    app = AppState(settings, accounts, http, CoroutineScope(SupervisorJob() + Dispatchers.Main), DesktopOs.Windows, updates = updates)
                }
                val done = runBlocking { accounts.signIn(server.address, "winters", "pw") } as SignInOutcome.Done
                SwingUtilities.invokeAndWait { app.signedIn(done.connection) }
                val scene = ImageComposeScene(1440, 900, Density(1f)) {
                    CompositionLocalProvider(LocalTyping provides TypingState()) { Shell(app, null) {} }
                }
                fun draw(name: String?, settleMs: Long = 1_500) {
                    val begin = System.currentTimeMillis()
                    var t = 0L
                    while (System.currentTimeMillis() < begin + settleMs) {
                        SwingUtilities.invokeAndWait { scene.render(t).close() }
                        Thread.sleep(30)
                        t = (System.currentTimeMillis() - begin) * 1_000_000
                    }
                    val image = scene.render(t)
                    if (name != null) File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                }
                SwingUtilities.invokeAndWait { app.navigator.go(Page.Settings) }
                draw(null, 800)
                // To the foot of the page, where About is.
                repeat(200) { SwingUtilities.invokeAndWait { scene.sendPointerEvent(PointerEventType.Scroll, Offset(900f, 500f), scrollDelta = Offset(0f, 1f)) } }
                SwingUtilities.invokeAndWait { scene.sendPointerEvent(PointerEventType.Move, Offset(1400f, 880f)) }
                draw("update-ready-about")
                SwingUtilities.invokeAndWait { app.updateFrame { it.copy(sidebarRail = true) } }
                draw("update-ready-rail")
                scene.close()
            }
        }
    }

    @Test
    fun drawTheUpdateGlazePopup() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        val out = File("build/shots").apply { mkdirs() }
        FakeReleases().use { github ->
            FakeServer().use { server ->
                github.publish(
                    "1.16.0",
                    "- Updates now appear in a glaze popup shortly after Octo opens.\n- Added a Check for updates on startup toggle under Settings > About.\n- Switching into Settings and back is smooth without sidebar flicker.",
                )
                server.answer("ping", type = "octo")
                server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[]""", type = "octo")
                server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
                server.answer("getArtists", """"artists":{"index":[]}""")
                server.answer("search3", """"searchResult3":{}""")
                server.answer("getStarred2", """"starred2":{}""")
                server.answer("getPlaylists", """"playlists":{"playlist":[]}""")

                val settings = SettingsStore(File(folder.root, "settings-popup.json"))
                settings.update { it.copy(lyrics = it.lyrics.copy(online = false)) }
                val http = OkHttpClient()
                val accounts = Accounts(settings, SessionOnlySecrets(), http)
                val running = PlayerVersion.parse("1.15.0")!!
                val downloads = folder.newFolder("updates-popup")
                val updater = PlayerUpdater(
                    PlayerApp.Desktop, running,
                    ReleaseFeed(http, File(downloads, "releases.json"), "Octo test", apiBase = github.api),
                    http, downloads, listOf(github.publicKey),
                    pick = { installerFor(it, DesktopOs.Windows, "x64", null) },
                )
                val startedDownload = CountDownLatch(1)
                val finishDownload = CountDownLatch(1)
                github.onDownload = {
                    val msiBytes = github.msi
                    val mid = (msiBytes.size * 58) / 100
                    mockwebserver3.MockResponse.Builder()
                        .body(
                            object : mockwebserver3.MockResponseBody {
                                override val contentLength: Long = msiBytes.size.toLong()
                                override fun writeTo(sink: okio.BufferedSink) {
                                    sink.write(msiBytes, 0, mid)
                                    sink.flush()
                                    startedDownload.countDown()
                                    finishDownload.await(15, TimeUnit.SECONDS)
                                    sink.write(msiBytes, mid, msiBytes.size - mid)
                                    sink.flush()
                                }
                            },
                        )
                        .build()
                }
                val updates = DesktopUpdates(settings, UpdaterAvailability.On(running), DesktopOs.Windows, downloads, updater, start = { error("nothing starts in a picture") }, startupDelayMs = 10L)

                lateinit var app: AppState
                SwingUtilities.invokeAndWait {
                    app = AppState(settings, accounts, http, CoroutineScope(SupervisorJob() + Dispatchers.Main), DesktopOs.Windows, updates = updates)
                }
                val done = runBlocking { accounts.signIn(server.address, "winters", "pw") } as SignInOutcome.Done
                SwingUtilities.invokeAndWait { app.signedIn(done.connection) }

                val scene = ImageComposeScene(1440, 900, Density(1f)) {
                    val palette by app.palette.collectAsState()
                    ProvideOctoTheme(palette) {
                        ProvideWindowLook(reduceMotion = true) {
                            CompositionLocalProvider(LocalTyping provides TypingState()) { Shell(app, null) {} }
                        }
                    }
                }
                var clockNanos = 0L
                fun step(ms: Long = 30L) {
                    clockNanos += ms * 1_000_000L
                    SwingUtilities.invokeAndWait { scene.render(clockNanos).close() }
                }
                fun draw(name: String, settleMs: Long = 450) {
                    val frames = (settleMs / 30L).coerceAtLeast(1)
                    repeat(frames.toInt()) {
                        step(30L)
                        Thread.sleep(10)
                    }
                    clockNanos += 30_000_000L
                    lateinit var image: org.jetbrains.skia.Image
                    SwingUtilities.invokeAndWait { image = scene.render(clockNanos) }
                    File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    image.close()
                }

                // Trigger startup prompt while download is in progress -> downloading glaze popup.
                // Warm the scene first so AmbientGlow and FollowUpdatePrompt are mounted.
                repeat(4) { step(30L) }
                app.scope.launch { updates.check(prompt = true) }
                check(startedDownload.await(10, TimeUnit.SECONDS))
                val openDeadline = System.currentTimeMillis() + 5_000L
                while (!app.popups.open && System.currentTimeMillis() < openDeadline) {
                    step(30L)
                    Thread.sleep(20)
                }
                check(app.popups.open) { "glaze popup should open while update downloads" }
                draw("update-popup-downloading-dark")

                // Let the download finish -> popup transitions to Restart to update.
                finishDownload.countDown()
                val deadline = System.currentTimeMillis() + 10_000L
                while (updates.ready == null && System.currentTimeMillis() < deadline) {
                    step(30L)
                    Thread.sleep(20)
                }
                check(updates.ready != null)
                draw("update-popup-ready-dark")

                // Daylight (light theme) screenshot of the same glaze popup.
                SwingUtilities.invokeAndWait { app.settings.update { it.copy(appearance = it.appearance.copy(theme = ThemeChoice.Daylight)) } }
                draw("update-popup-ready-light")

                // Close popup and inspect Settings > About showing the new startup toggle.
                SwingUtilities.invokeAndWait {
                    app.settings.update { it.copy(appearance = it.appearance.copy(theme = ThemeChoice.Octo)) }
                    app.popups.close()
                    app.openSettings(SettingsKey.About)
                }
                draw("update-about-startup-dark")
                scene.close()
            }
        }
    }
}
