package app.winters.octo.player.immersive

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import app.winters.octo.design.GlassBackdrop
import app.winters.octo.design.Glaze
import app.winters.octo.design.LocalGlassBackdrop
import app.winters.octo.player.ScrubTime
import app.winters.octo.ui.common.LocalHaze
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

// The player's glasses draw the moving background from where they lie over
// it, which only a glass in the player's own window has. A pop-up is a
// window of its own.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class WashGlassWindowTest {
    // A pop-up names its window with one of Compose's strings, and the unit
    // tests run without the app's merged resources, so a missing one is empty.
    private class MissingStringsEmpty(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val strings = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try {
                super.getText(id)
            } catch (_: NotFoundException) {
                ""
            }
        }

        override fun getResources(): Resources = strings
    }

    private class CountingBackdrop : WashBackdrop {
        var drawn = 0
        override fun drawPicture(canvas: Canvas, width: Int, height: Int, zoom: Float, alpha: Float): Boolean {
            drawn++
            return true
        }
    }

    // A picture that is always ready, counting the glasses that ask for it.
    private class AskedBackdrop : GlassBackdrop {
        var asked = 0
        override val ready = true
        override fun DrawScope.drawBehind(glass: LayoutCoordinates, saturation: Float) {
            asked++
        }
    }

    // Draws `content` over the player's background, in every open window.
    private fun draw(windows: Int, picture: GlassBackdrop, placed: (LayoutCoordinates) -> Unit = {}, content: @Composable () -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.setup().get()
            // An open pop-up asks for a frame on every frame, and frames that
            // come at once would keep the looper busy until memory ran out.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Frame)
            val page = ComposeView(MissingStringsEmpty(activity))
            page.setContent {
                val haze = remember { HazeState() }
                Box(Modifier.fillMaxSize().hazeSource(haze).onGloballyPositioned(placed))
                CompositionLocalProvider(LocalHaze provides haze, LocalGlassBackdrop provides picture, content = content)
            }
            activity.setContentView(page)
            settle()
            val open = WindowInspector.getGlobalWindowViews()
            assertEquals("open windows", windows, open.size)
            for (view in open) {
                assertTrue("a window is laid out", view.width > 0 && view.height > 0)
                view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
            }
        }
        settle()
    }

    // How often a background that already has its picture draws it.
    private fun picturesDrawn(windows: Int, content: @Composable () -> Unit): Int {
        val renderer = CountingBackdrop()
        val glass = WashGlass()
        glass.follow(renderer, mutableIntStateOf(1), { 1f }, { 1f })
        glass.pictureShown(renderer, true)
        draw(windows, glass, glass::placed, content)
        return renderer.drawn
    }

    private fun settle() = repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(Frame) }

    @Test
    fun aGlassInThePlayersWindowDrawsThePicture() {
        assertTrue(picturesDrawn(windows = 1) { Glaze(Modifier.size(40.dp), picture = LocalGlassBackdrop.current) } > 0)
    }

    @Test
    fun aGlassInAnotherWindowDrawsWithoutThePicture() {
        assertEquals(0, picturesDrawn(windows = 2) { Popup { Glaze(Modifier.size(40.dp), picture = LocalGlassBackdrop.current) } })
    }

    // With a picture the bubble would get no frost, since it cannot draw one.
    @Test
    fun theLyricsBarsTimeBubbleLeavesThePictureAlone() {
        val picture = AskedBackdrop()
        draw(windows = 2, picture) { ScrubTime(fraction = 0.5f, durationMs = 200_000) }
        assertEquals(0, picture.asked)
    }

    private companion object {
        val Frame: Duration = Duration.ofMillis(16)
    }
}
