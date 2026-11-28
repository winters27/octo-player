package app.winters.octo.desktop.player.wash

import app.winters.octo.desktop.perf.GpuTarget
import app.winters.octo.desktop.perf.offscreenGpu
import app.winters.octo.desktop.system.OctopusArt
import app.winters.octo.player.immersive.WashMotion
import app.winters.octo.player.immersive.WashTuning
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// The kept still wash on the graphics card, as the window draws it
// (Direct3D, so Windows only; a Windows run must not skip the first two):
// the same picture as the live draw once read back, and drawn again after
// its device is lost.
class WashKeptGpuTest {
    private val windows = System.getProperty("os.name").startsWith("Windows")
    private val cover = WashCovers.prepared("kept-gpu", OctopusArt.icon(512, shape = null), WashTuning())
    private val motion = WashMotion().apply { repeat(5) { step(1f, 120f, 0.016f) } }

    private fun renderer(keep: Boolean): WashRenderer =
        WashRenderer(seeds = { 7.5f }, keep = keep).apply { setCovers(cover.square, cover.square) }

    // One window frame as Compose draws one on the graphics card: recorded,
    // then played into the target and waited for.
    private fun frame(target: GpuTarget, width: Int, height: Int, renderer: WashRenderer) {
        val recorder = PictureRecorder()
        val picture = try {
            val canvas = recorder.beginRecording(Rect.makeWH(width.toFloat(), height.toFloat()))
            renderer.draw(canvas, width.toFloat(), height.toFloat(), motion, 1f, 1f, 1f, still = true)
            recorder.finishRecordingAsPicture()
        } finally {
            recorder.close()
        }
        target.surface.canvas.clear(0xFF000000.toInt())
        target.surface.canvas.drawPicture(picture)
        target.finish()
        picture.close()
    }

    // The target's pixels, read back from the graphics card.
    private fun readBack(target: GpuTarget, width: Int, height: Int): ByteArray {
        val bitmap = Bitmap()
        bitmap.allocN32Pixels(width, height)
        assertTrue("read back from the graphics card", target.surface.readPixels(bitmap, 0, 0))
        return bitmap.readPixels()!!
    }

    private fun shot(name: String, pixels: ByteArray, width: Int, height: Int) {
        keptShot(name, Image.makeRaster(ImageInfo.makeN32Premul(width, height), pixels, width * 4))
    }

    @Test
    fun keptMatchesLiveOnTheGraphicsCard() {
        assumeTrue("Direct3D runs on Windows", windows)
        val gpu = offscreenGpu()
        assertNotNull("Direct3D off screen", gpu)
        try {
            for ((width, height) in listOf(1440 to 900, 1366 to 768, 2048 to 900, 2560 to 1440)) {
                val keeping = renderer(keep = true)
                val live = renderer(keep = false)
                val kept = GpuTarget(gpu!!, width, height).use { target ->
                    repeat(3) { frame(target, width, height, keeping) }
                    readBack(target, width, height)
                }
                val drawn = GpuTarget(gpu, width, height).use { target ->
                    frame(target, width, height, live)
                    readBack(target, width, height)
                }
                assertEquals("kept frames made at ${width}x$height", 1, keeping.keptMade)
                val diff = keptDiff(kept, drawn)
                println("kept against live on Direct3D at ${width}x$height: $diff")
                shot("gpu-$width-kept", kept, width, height)
                shot("gpu-$width-live", drawn, width, height)
                // The live layer is clipped to its area, so kept and live are
                // the same pixels at every size, padded targets included.
                assertTrue("largest step at ${width}x$height: $diff", diff.largest == 0)
                assertTrue("pixels equal at ${width}x$height: $diff", diff.equal >= 0.999)
                keeping.close()
                live.close()
            }
        } finally {
            gpu?.close()
        }
    }

    @Test
    fun aLostDeviceMakesTheKeptFrameAgain() {
        assumeTrue("Direct3D runs on Windows", windows)
        val width = 640
        val height = 400
        val keeping = renderer(keep = true)
        val first = offscreenGpu()
        assertNotNull("Direct3D off screen", first)
        val before = try {
            GpuTarget(first!!, width, height).use { target ->
                repeat(3) { frame(target, width, height, keeping) }
                readBack(target, width, height)
            }
        } finally {
            first?.close()
        }
        val second = offscreenGpu()
        assertNotNull("Direct3D off screen again", second)
        val after = try {
            GpuTarget(second!!, width, height).use { target ->
                repeat(2) { frame(target, width, height, keeping) }
                readBack(target, width, height)
            }
        } finally {
            second?.close()
        }
        assertEquals("kept once, not made again", 1, keeping.keptMade)
        val diff = keptDiff(before, after)
        // A remade context draws the same picture, so the frames are exact.
        assertTrue("largest step before and after the device: $diff", diff.largest == 0)
        assertTrue("pixels equal before and after the device: $diff", diff.equal >= 0.999)
        keeping.close()
    }

    // Only when asked (OCTO_PERF=1): a kept frame costs a texture draw, well
    // under a live frame.
    @Test
    fun theGraphicsCardReusesTheKeptTexture() {
        assumeTrue(System.getenv("OCTO_PERF") == "1")
        assumeTrue("Direct3D runs on Windows", windows)
        val gpu = offscreenGpu()
        assertNotNull("Direct3D off screen", gpu)
        try {
            val ratios = List(3) {
                GpuTarget(gpu!!, 1440, 900).use { target ->
                    fun median(renderer: WashRenderer): Double {
                        repeat(5) { frame(target, 1440, 900, renderer) }
                        val times = List(30) {
                            val start = System.nanoTime()
                            frame(target, 1440, 900, renderer)
                            (System.nanoTime() - start) / 1e6
                        }
                        return times.sorted()[15]
                    }
                    val live = renderer(keep = false)
                    val keeping = renderer(keep = true)
                    val ratio = median(keeping) / median(live)
                    live.close()
                    keeping.close()
                    ratio
                }
            }
            println("kept against live frame time on Direct3D at 1440x900: $ratios")
            assertTrue("median kept to live: $ratios", ratios.sorted()[1] <= 0.85)
        } finally {
            gpu?.close()
        }
    }
}
