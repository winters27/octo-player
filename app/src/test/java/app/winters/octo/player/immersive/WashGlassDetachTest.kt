package app.winters.octo.player.immersive

import android.graphics.Canvas
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.LayoutCoordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class WashGlassDetachTest {
    private class FakeBackdrop : WashBackdrop {
        override fun drawPicture(canvas: Canvas, width: Int, height: Int, zoom: Float, alpha: Float): Boolean = true
    }

    private fun fakeCoordinates(attached: () -> Boolean): LayoutCoordinates =
        Proxy.newProxyInstance(
            LayoutCoordinates::class.java.classLoader,
            arrayOf(LayoutCoordinates::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "isAttached" -> attached()
                else -> throw UnsupportedOperationException(method.name)
            }
        } as LayoutCoordinates

    @Test
    fun detachClearsOwnedRendererAreaClosuresAndReadyState() {
        val glass = WashGlass()
        val r1 = FakeBackdrop()
        val landed = mutableIntStateOf(3)
        val zoom: () -> Float = { 1.25f }
        val fade: () -> Float = { 0.5f }
        val area = fakeCoordinates { true }

        glass.placed(area)
        glass.follow(r1, landed, zoom, fade)
        glass.pictureShown(r1, true)
        assertTrue(glass.ready)
        assertSame(r1, glass.attachedRenderer)
        assertTrue(glass.hasWashArea)
        assertSame(landed, glass.picturesState)
        assertSame(zoom, glass.zoomProvider)
        assertSame(fade, glass.fadeProvider)

        glass.detach(r1)
        assertFalse(glass.ready)
        assertNull(glass.attachedRenderer)
        assertFalse(glass.hasWashArea)
        assertNotSame(landed, glass.picturesState)
        assertNotSame(zoom, glass.zoomProvider)
        assertNotSame(fade, glass.fadeProvider)
        assertEquals(0, glass.picturesState.intValue)
        assertEquals(1f, glass.zoomProvider())
        assertEquals(1f, glass.fadeProvider())

        // Stale pictureShown after detach is ignored.
        glass.pictureShown(r1, true)
        assertFalse(glass.ready)
    }

    @Test
    fun nonOwningRendererCannotDetachOrTogglePictureShown() {
        val glass = WashGlass()
        val r1 = FakeBackdrop()
        val r2 = FakeBackdrop()
        val landed1 = mutableIntStateOf(1)
        val landed2 = mutableIntStateOf(2)
        val area = fakeCoordinates { true }

        glass.placed(area)
        glass.follow(r1, landed1, { 1.1f }, { 0.8f })
        glass.pictureShown(r1, true)
        assertTrue(glass.ready)

        // New renderer takes ownership before old renderer's onDispose runs.
        glass.follow(r2, landed2, { 1.2f }, { 0.9f })
        glass.pictureShown(r2, true)

        // Old renderer's late pictureShown and detach must not touch r2.
        glass.pictureShown(r1, false)
        assertTrue(glass.ready)
        glass.detach(r1)
        assertSame(r2, glass.attachedRenderer)
        assertTrue(glass.hasWashArea)
        assertSame(landed2, glass.picturesState)
        assertTrue(glass.ready)
    }

    @Test
    fun detachClearsDetachedWashAreaWhenNoRendererIsAttachedButKeepsAttachedArea() {
        val glass = WashGlass()
        val r1 = FakeBackdrop()
        var attached = true
        glass.placed(fakeCoordinates { attached })
        assertNull(glass.attachedRenderer)
        assertTrue(glass.hasWashArea)

        // While area is still attached, detaching an unattached renderer keeps it.
        glass.detach(r1)
        assertTrue(glass.hasWashArea)

        // Once area detaches, detaching cleans up the stale LayoutCoordinates reference.
        attached = false
        glass.detach(r1)
        assertFalse(glass.hasWashArea)
    }

    @Test
    fun washRendererAndImmersiveWashUnbindNativeShadersAndClearBeforeClose() {
        val dir = File("src/main/java/app/winters/octo/player/immersive")
        val rendererSource = File(dir, "WashRenderer.kt").readText().replace("\r\n", "\n")
        val washSource = File(dir, "ImmersiveWash.kt").readText().replace("\r\n", "\n")

        assertTrue(rendererSource.contains("private val ClearShader by lazy"))
        assertTrue(rendererSource.contains("final.setInputShader(\"wash\", ClearShader)"))
        assertTrue(rendererSource.contains("composite.setInputShader(\"oldCover\", ClearShader)"))
        assertTrue(rendererSource.contains("composite.setInputShader(\"newCover\", ClearShader)"))
        assertTrue(rendererSource.contains("screen.setRenderEffect(null)"))
        assertTrue(rendererSource.contains("fun release() {\n        clearPictures()"))

        assertTrue(washSource.contains("remember(pictures) { PictureHandoff() }"))
        val clearIdx = washSource.indexOf("renderer.clearPictures()")
        val closeIdx = washSource.indexOf("pictures?.close()")
        assertTrue("clearPictures must run before pictures?.close()", clearIdx in 0 until closeIdx)
        val detachIdx = washSource.indexOf("glass?.detach(renderer)")
        val releaseIdx = washSource.indexOf("renderer.release()")
        assertTrue("glass?.detach(renderer) must run before renderer.release()", detachIdx in 0 until releaseIdx)
    }
}
