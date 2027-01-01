package app.winters.octo.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.design.Spinner
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.OctoLook
import app.winters.octo.desktop.player.wash.ImmersiveWash
import app.winters.octo.desktop.player.wash.WashCover
import app.winters.octo.desktop.search.FetchPhase
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.player.immersive.WashRange
import app.winters.octo.server.CopyRunState
import app.winters.octo.server.CopyStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities

// Hidden controls and washes stop requesting frames after settling, and
// resume with the current content when shown. These scenes only draw on
// demand, advancing a simulated 60 Hz clock once for each frame.
class HiddenWindowRestsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test(timeout = ClockTestTimeoutMs) fun theFetchTurnStopsWhileHidden() = checkClock {
        FetchRing(FetchPhase.Searching, 40.dp, Color.White)
    }

    @Test(timeout = ClockTestTimeoutMs) fun theFetchPulseStopsWhileHidden() = checkClock {
        FetchRing(FetchPhase.Adding, 40.dp, Color.White)
    }

    @Test(timeout = ClockTestTimeoutMs) fun theLibraryReadStopsWhileHidden() = checkClock {
        val run = CopyRunState(
            token = 1, pass = 1, account = "", server = "Fixture", arriving = true, whole = true,
            step = CopyStep.Read, done = 0, of = null, fraction = null, artwork = null,
            songs = 0, albums = 0, dismissed = false,
        )
        ReadRing(run, 40.dp)
    }

    @Test(timeout = ClockTestTimeoutMs) fun theIndeterminateSpinnerStopsWhileHidden() = checkClock { Spinner() }

    @Test(timeout = ClockTestTimeoutMs)
    fun hiddenOverridesReducedMotionForTheSpinner() = checkClock(reduceMotion = true) { Spinner() }

    @Test(timeout = ClockTestTimeoutMs) fun theDownloadPulseStopsWhileHidden() = checkClock {
        val alpha = rememberPulse()
        Canvas(Modifier.fillMaxSize()) { drawRect(Color.White, alpha = alpha) }
    }

    @Test(timeout = ClockTestTimeoutMs)
    fun newArtDoesNotFadeWhileHiddenAndIsCurrentOnRestore() {
        val red = washCover("first track", 0xFFB83319.toInt())
        val blue = washCover("next track", 0xFF1933B8.toInt())
        try {
            var cover by mutableStateOf(red)
            RequestedScene(initiallyShown = false) { shown ->
                FollowLateCloses()
                ImmersiveWash(cover, 120f, 60, 0.12f, moving = shown, dolly = { 1f })
            }.use { test ->
                // Establish the first cover. Playing the next track arrives
                // with a new prepared wash while the window stays hidden.
                test.drawUntilQuiet(100)
                test.update { cover = blue }
                assertTrue("only settle/retirement frames for new hidden art", test.drawUntilQuiet(12) < 12)
                assertEquals("hidden drawing stays stopped", 0, test.drawUntilQuiet())
                test.show(true)
                checkNotNull(test.nextFrame(ExpectedFrameWaitMs)).use { frame ->
                    val center = frame.getColor(80, 50)
                    assertTrue("the restored wash shows the new blue art", (center and 0xFF) > ((center shr 16) and 0xFF))
                }
                assertEquals("shown again, the wash moves", 12, test.drawUntilQuiet(12, ExpectedFrameWaitMs))
            }
        } finally {
            red.square.close()
            blue.square.close()
        }
    }

    private fun checkClock(reduceMotion: Boolean = false, content: @Composable () -> Unit) {
        RequestedScene(initiallyShown = true, reduceMotion = reduceMotion) { content() }.use { test ->
            assertEquals("shown, the active control asks for frames", 12, test.drawUntilQuiet(12, ExpectedFrameWaitMs))
            test.show(false)
            assertTrue("hidden, the control settles", test.drawUntilQuiet(12) < 12)
            assertEquals("hidden, the active control asks for no frames", 0, test.drawUntilQuiet())
            test.show(true)
            assertEquals("restored, the active control asks for frames again", 12, test.drawUntilQuiet(12, ExpectedFrameWaitMs))
        }
    }

    private fun washCover(key: String, color: Int): WashCover =
        Surface.makeRasterN32Premul(64, 64).use { surface ->
            surface.canvas.clear(color)
            WashCover(key, surface.makeImageSnapshot(), WashRange(color, color))
        }

    // Like the real window, the scene receives frames only on demand. A
    // short idle gap includes the wash's delay before its next frame.
    private class RequestedScene(
        initiallyShown: Boolean, reduceMotion: Boolean = false, content: @Composable (Boolean) -> Unit,
    ) : AutoCloseable {
        private var shown by mutableStateOf(initiallyShown)
        private val scene = ImageComposeScene(160, 100, Density(1f), coroutineContext = Dispatchers.Main) {
            ProvideWindowLook(reduceMotion = reduceMotion, shown = shown) {
                CompositionLocalProvider(LocalWindowShown provides shown) { content(shown) }
            }
        }
        private var clock = 0L

        fun update(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
        fun show(value: Boolean) = update { shown = value }

        fun nextFrame(waitMs: Long): Bitmap? {
            val until = System.nanoTime() + waitMs * 1_000_000L
            do {
                var drawn: Bitmap? = null
                update {
                    if (scene.hasInvalidations()) {
                        clock += FrameNanos
                        scene.render(clock).use { drawn = Bitmap.makeFromImage(it) }
                    }
                }
                drawn?.let { return it }
                Thread.sleep(1)
            } while (System.nanoTime() < until)
            return null
        }

        fun drawUntilQuiet(limit: Int = 1, waitMs: Long = 1_000L): Int {
            repeat(limit) { n -> nextFrame(waitMs)?.close() ?: return n }
            return limit
        }

        override fun close() = update { scene.close() }
    }

    @Test(timeout = 120_000)
    fun theSignInColoursRestWhileTheWindowIsHidden() {
        val settings = SettingsStore(File(folder.root, "settings.json"))
        val http = OkHttpClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        lateinit var app: AppState
        SwingUtilities.invokeAndWait { app = AppState(settings, Accounts(settings, SessionOnlySecrets(), http), http, scope, DesktopOs.Windows, restored = null) }
        var shown by mutableStateOf(false)
        // Effects on the window's thread, as in the app.
        val scene = ImageComposeScene(160, 100, Density(1f), coroutineContext = Dispatchers.Main) {
            CompositionLocalProvider(LocalWindowShown provides shown) { OctoAmbience(app, moving = true, veil = 0.2f) }
        }
        // The test's clock, one 60 Hz frame on for each frame drawn.
        var clock = 0L
        // One frame, drawn only if the scene asks for one: its pixels, or
        // null when it asks for none.
        fun frame(): Bitmap? {
            var drawn: Bitmap? = null
            SwingUtilities.invokeAndWait {
                if (scene.hasInvalidations()) {
                    clock += FrameNanos
                    scene.render(clock).use { drawn = Bitmap.makeFromImage(it) }
                }
            }
            return drawn
        }
        // The next frame the scene asks for, waiting up to `ms` for it (a
        // moving wash rests between frames, off the window's thread).
        fun nextFrame(ms: Long): Bitmap? {
            val until = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < until) {
                frame()?.let { return it }
                Thread.sleep(1)
            }
            return null
        }
        // The frames asked for in `ms`.
        fun askedIn(ms: Long): Int {
            var asked = 0
            val until = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < until) {
                frame()?.let { asked++; it.close() } ?: Thread.sleep(1)
            }
            return asked
        }
        val plain = OctoLook.page.toArgb()
        fun Bitmap.colored(): Boolean = (0 until 100 step 10).any { y -> (0 until 160 step 10).any { x -> getColor(x, y) != plain } }

        // The colors arrive and fade in first. Hidden, the frames that
        // takes are the last: once it has asked for none in a second, it
        // has stopped (a wash still moving asks again within a tenth).
        var arrived = false
        var rested = false
        val settleBy = System.currentTimeMillis() + 30_000
        while (!rested && System.currentTimeMillis() < settleBy) {
            val drawn = nextFrame(1_000)
            if (drawn == null) rested = arrived else drawn.use { arrived = arrived || it.colored() }
        }
        assertTrue("the colors arrive", arrived)
        assertTrue("hidden, the colors come to rest", rested)
        assertEquals("hidden, nothing is drawn", 0, askedIn(1_000))

        // Shown, they move: two seconds of the test's clock, each frame
        // offered once the wash asks for it, until it stops asking.
        shown = true
        var before = nextFrame(10_000)
        var moved = 0
        for (n in 1..2 * 60) {
            val drawn = nextFrame(10_000) ?: break
            if (before != null && !drawn.readPixels()!!.contentEquals(before.readPixels()!!)) moved++
            before?.close()
            before = drawn
        }
        before?.close()
        assertTrue("shown, the colors move ($moved frames in 2 s)", moved >= 10)
        SwingUtilities.invokeAndWait { scene.close() }
        scope.cancel()
    }
}

// One frame of a 60 Hz screen.
private const val FrameNanos = 1_000_000_000L / 60
private const val ExpectedFrameWaitMs = 10_000L
private const val ClockTestTimeoutMs = 60_000L
