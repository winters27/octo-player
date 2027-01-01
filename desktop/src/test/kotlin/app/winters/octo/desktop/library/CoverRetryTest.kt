package app.winters.octo.desktop.library

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.desktop.FakeServer
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities

// The playing song's cover is asked for again when it did not come (Octo
// may still be looking it up), and says when it comes in; covers in lists
// are asked for once.
class CoverRetryTest {
    @get:Rule val folder = TemporaryFolder()

    private val red = Surface.makeRasterN32Premul(32, 32).run {
        canvas.clear(0xFFD02020.toInt())
        makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    @After
    fun reset() = SingletonImageLoader.reset()

    // Draws the cover for a while against a server whose first answer is no
    // picture: how often it was asked for, and whether its coming in was told.
    private fun draw(retry: Boolean, id: String, ms: Long): Pair<Int, Boolean> {
        val asked = AtomicInteger()
        FakeServer().use { server ->
            server.fileBy("getCoverArt") { if (asked.incrementAndGet() == 1) ByteArray(0) else red }
            SingletonImageLoader.setUnsafe(coverLoader(PlatformContext.INSTANCE, OkHttpClient(), folder.newFolder()))
            var arrived = false
            val watch = CoroutineScope(Dispatchers.Default).launch {
                withTimeoutOrNull(ms + 2_000) { CoverArrivals.arrived.first { it == id } }?.let { arrived = true }
            }
            val client = server.client()
            val scene = ImageComposeScene(100, 100, Density(1f)) {
                CompositionLocalProvider(LocalCovers provides client) { Cover(id, Modifier.size(80.dp), retry = retry) }
            }
            try {
                val until = System.currentTimeMillis() + ms
                while (System.currentTimeMillis() < until) {
                    scene.render()
                    Thread.sleep(30)
                }
            } finally {
                scene.close()
            }
            if (retry) runBlocking { watch.join() } else watch.cancel()
            return asked.get() to arrived
        }
    }

    @Test
    fun thePlayingSongsCoverIsAskedForAgain() {
        val (asked, arrived) = draw(retry = true, id = "al-retry", ms = COVER_RETRY_MS.first() + 1_500)
        assertEquals(2, asked)
        assertTrue("the cover coming in is told", arrived)
    }

    @Test
    fun aCoverInAListIsAskedForOnce() {
        val (asked, _) = draw(retry = false, id = "al-once", ms = COVER_RETRY_MS.first() + 1_500)
        assertEquals(1, asked)
    }

    @Test(timeout = 30_000)
    fun hidingAndRestoringDoesNotRetryAFailedCover() {
        FakeServer().use { server ->
            // Refuse the response after the server sees it, before the loader
            // could cache the failure and mask another request.
            server.file("getCoverArt", ByteArray(0))
            SingletonImageLoader.setUnsafe(coverLoader(PlatformContext.INSTANCE, OkHttpClient(), folder.newFolder()) { chain ->
                chain.proceed(chain.request()).close()
                throw IOException("fixture cover unavailable")
            })
            val client = server.client()
            val shown = mutableStateOf(true)
            val scene = ImageComposeScene(100, 100, Density(1f)) {
                ProvideWindowLook(reduceMotion = false, shown = shown.value) {
                    CompositionLocalProvider(LocalCovers provides client) { Cover("al-broken", Modifier.size(80.dp)) }
                }
            }
            try {
                val until = System.nanoTime() + 10_000_000_000L
                while ("getCoverArt" !in server.endpoints() && System.nanoTime() < until) {
                    scene.render().close()
                    Thread.sleep(10)
                }
                assertEquals("the first request reached the server", 1, server.endpoints().count { it == "getCoverArt" })
                fun settle() {
                    val deadline = System.nanoTime() + 1_000_000_000L
                    do {
                        scene.render().close()
                        Thread.sleep(10)
                    } while (System.nanoTime() < deadline)
                }
                settle()
                shown.value = false
                Snapshot.sendApplyNotifications()
                settle()
                shown.value = true
                Snapshot.sendApplyNotifications()
                settle()
                assertEquals("hide and restore do not restart the failed request", 1, server.endpoints().count { it == "getCoverArt" })
            } finally {
                scene.close()
            }
        }
    }

    @Test(timeout = 30_000)
    fun aCoverRequestedWhileShownArrivesAndSettlesWhileHidden() {
        FakeServer().use { server ->
            val release = CountDownLatch(1)
            server.fileBy("getCoverArt") {
                check(release.await(10, TimeUnit.SECONDS))
                red
            }
            SingletonImageLoader.setUnsafe(coverLoader(PlatformContext.INSTANCE, OkHttpClient(), folder.newFolder()))
            val client = server.client()
            val shown = mutableStateOf(true)
            lateinit var scene: ImageComposeScene
            SwingUtilities.invokeAndWait {
                scene = ImageComposeScene(100, 100, Density(1f), coroutineContext = Dispatchers.Main) {
                    ProvideWindowLook(reduceMotion = false, shown = shown.value) {
                        CompositionLocalProvider(LocalCovers provides client) { Cover("al-late", Modifier.size(80.dp)) }
                    }
                }
            }
            try {
                fun await(ready: () -> Boolean): Boolean {
                    val deadline = System.nanoTime() + 10_000_000_000L
                    while (System.nanoTime() < deadline) {
                        if (ready()) return true
                        Thread.sleep(5)
                    }
                    return false
                }
                fun drawIfRequested(painted: (Int) -> Unit = {}): Boolean {
                    var drew = false
                    SwingUtilities.invokeAndWait {
                        if (scene.hasInvalidations()) {
                            scene.render().use { img -> Bitmap.makeFromImage(img).use { painted(it.getColor(40, 40)) } }
                            drew = true
                        }
                    }
                    return drew
                }
                val started = await {
                    drawIfRequested()
                    "getCoverArt" in server.endpoints()
                }
                assertTrue("the original cover request reached the server", started)
                SwingUtilities.invokeAndWait {
                    shown.value = false
                    Snapshot.sendApplyNotifications()
                    scene.render().close()
                }
                release.countDown()
                var color = 0
                val painted = await {
                    drawIfRequested { color = it }
                    (color ushr 16 and 0xFF) > 175 && (color ushr 8 and 0xFF) < 55 && (color and 0xFF) < 55
                }
                assertTrue("the red cover paints while hidden (last color ${color.toUInt().toString(16)})", painted)
                var lastDraw = System.nanoTime()
                val quiet = await {
                    if (drawIfRequested()) lastDraw = System.nanoTime()
                    System.nanoTime() - lastDraw >= 1_000_000_000L
                }
                assertTrue("the hidden cover stops requesting frames", quiet)
                assertEquals("the original request delivered the art", 1, server.endpoints().count { it == "getCoverArt" })
            } finally {
                release.countDown()
                SwingUtilities.invokeAndWait { scene.close() }
            }
        }
    }
}
