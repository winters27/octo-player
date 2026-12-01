package app.winters.octo.desktop.lyrics

import app.winters.octo.desktop.animated.TinyCopier
import app.winters.octo.desktop.animated.edgePaint
import app.winters.octo.desktop.system.readCheapHeap
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Graphics
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.RTreeFactory
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.ref.WeakReference

// Blurs worked out on the CPU must leave nothing behind in Skia's own cache
// once their copy is made: the process's native heap is read before and
// after many copies, on Windows and on Linux.
class BlurCacheTest {
    private val mb = 1024L * 1024L

    // Fails without the change: every copy leaves its blurred output in Skia's
    // cache, about 120 MB over 300 copies (the cache stops at 128 MB).
    @Test
    fun copiesLeaveNothingInSkiasFilterCache() {
        assumeTrue("the native heap is read on Windows and Linux", Platform.isWindows() || Platform.isLinux())
        val picture = line()
        repeat(20) { blurredCopy(picture, RADII[it % RADII.size], 0).image?.close() }
        Graphics.purgeResourceCache()
        val before = NativeHeap.settledBytes()
        repeat(300) { blurredCopy(picture, RADII[it % RADII.size], 0).image?.close() }
        val grown = NativeHeap.settledBytes() - before
        val allowed = if (Platform.isWindows()) 8 * mb else 32 * mb
        assertTrue("300 copies grew the native heap by ${grown / mb} MB, more than ${allowed / mb}", grown <= allowed)
        picture.close()
    }

    // Fails without the change: one blur kept for the whole loop leaves a
    // little of every tiny frame in Skia's cache, about 33 MB over 20,000.
    @Test
    fun tinyLoopCopiesLeaveNothingInSkiasFilterCache() {
        assumeTrue("the native heap is read on Windows and Linux", Platform.isWindows() || Platform.isLinux())
        val frame = loopFrame()
        val small = Surface.makeRasterN32Premul(20, 36)
        val tiny = Surface.makeRasterN32Premul(10, 18)
        val paint = Paint()
        TinyCopier().use { copier ->
            // One frame as the loop's reader takes it: shrunk into the small
            // surface, that copy into the tiny one, each picture let go at once.
            fun next() {
                small.canvas.drawImageRect(frame, Rect.makeWH(360f, 640f), Rect.makeWH(20f, 36f), SHRINK, paint, true)
                val copy = small.makeImageSnapshot()
                copier.draw(copy, tiny)
                tiny.makeImageSnapshot().close()
                copy.close()
            }
            repeat(200) { next() }
            Graphics.purgeResourceCache()
            // The native heap read is the whole process's, so another thread's
            // allocation inside a pass counts as growth. A leak grows the heap on
            // every pass and noise does not repeat: the test fails only when the
            // smallest of three passes is over the limit.
            val growths = (1..3).map {
                val before = NativeHeap.settledBytes()
                repeat(20_000) { next() }
                NativeHeap.settledBytes() - before
            }
            val allowed = if (Platform.isWindows()) 4 * mb else 12 * mb
            val text = growths.joinToString(", ") { "%.1f".format(java.util.Locale.ROOT, it.toDouble() / mb) }
            println("tiny loop: three passes of 20,000 frames grew the native heap by $text MB (limit ${allowed / mb} MB, judged on the smallest)")
            assertTrue(
                "20,000 tiny frames three times grew the native heap by $text MB, every pass more than ${allowed / mb}",
                growths.min() <= allowed,
            )
        }
        paint.close()
        tiny.close()
        small.close()
        frame.close()
    }

    // Fails without the change only by sabotage: a tiny frame drawn through a
    // blur of its own is the same picture one kept blur gives.
    @Test
    fun aTinyLoopCopyLooksAsItDidThroughOneKeptPaint() {
        val frame = loopFrame()
        val small = Surface.makeRasterN32Premul(20, 36)
        Paint().use { small.canvas.drawImageRect(frame, Rect.makeWH(360f, 640f), Rect.makeWH(20f, 36f), SHRINK, it, true) }
        val copy = small.makeImageSnapshot()
        val tiny = Surface.makeRasterN32Premul(10, 18)
        TinyCopier().use { it.draw(copy, tiny) }
        val expected = Surface.makeRasterN32Premul(10, 18)
        edgePaint().use { kept ->
            expected.canvas.clear(0)
            expected.canvas.drawImageRect(copy, Rect.makeWH(20f, 36f), Rect.makeWH(10f, 18f), SHRINK, kept, true)
        }
        val want = pixels(expected.makeImageSnapshot())
        assertTrue("the frame drew something", want.any { it != 0.toByte() })
        assertArrayEquals(want, pixels(tiny.makeImageSnapshot()))
        listOf(expected, tiny, small).forEach { it.close() }
        copy.close()
        frame.close()
    }

    // A lyric line's worth of soft white shapes, about 600 by 160, recorded as
    // a line's picture is (room on every side, its bounds from what it draws).
    private fun line(): Picture {
        val recorder = PictureRecorder()
        val canvas = recorder.beginRecording(Rect.makeLTRB(-160f, -160f, 760f, 320f), RTreeFactory())
        Paint().use { paint ->
            paint.color = 0xFFFFFFFF.toInt()
            paint.isAntiAlias = true
            var x = 20f
            while (x < 580f) {
                canvas.drawCircle(x, 60f, 22.5f, paint)
                canvas.drawRect(Rect.makeXYWH(x + 26.5f, 30.25f, 18f, 100f), paint)
                x += 56f
            }
        }
        val picture = recorder.finishRecordingAsPicture()
        recorder.close()
        return picture
    }

    // A video frame's size of soft color.
    private fun loopFrame(): Image {
        val surface = Surface.makeRasterN32Premul(360, 640)
        Paint().use { paint ->
            for (row in 0 until 16) {
                paint.color = (0xFF000000.toInt() or (row * 16 shl 16) or ((255 - row * 16) shl 8) or 0x80)
                surface.canvas.drawRect(Rect.makeXYWH(0f, row * 40f, 360f, 40f), paint)
            }
        }
        val image = surface.makeImageSnapshot()
        surface.close()
        return image
    }

    private fun pixels(image: Image): ByteArray {
        val bitmap = Bitmap.makeFromImage(image)
        val bytes = bitmap.readPixels()!!
        bitmap.close()
        image.close()
        return bytes
    }

    private companion object {
        val RADII = floatArrayOf(4f, 8f, 12f)
        val SHRINK = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)
    }
}

// The C heap's bytes in use, read the way each system keeps them: on Windows
// the process heap's allocated bytes, on Linux the resident set once glibc has
// handed its free pages back.
private object NativeHeap {
    private interface LibC : Library {
        fun malloc_trim(pad: Long): Int
    }

    private val libc: LibC by lazy { Native.load("libc.so.6", LibC::class.java) }

    // The lowest of three reads, each after a collection and skiko's cleaner
    // have had their turn.
    fun settledBytes(): Long = (1..3).minOf {
        settle()
        bytesNow()
    }

    private fun bytesNow(): Long = if (Platform.isWindows()) windowsAllocated() else linuxResident()

    private fun windowsAllocated(): Long = checkNotNull(readCheapHeap()) { "the process heap could not be read" }.allocatedBytes

    private fun linuxResident(): Long {
        libc.malloc_trim(0)
        val rss = File("/proc/self/status").readLines().first { it.startsWith("VmRSS:") }
        return rss.removePrefix("VmRSS:").trim().removeSuffix("kB").trim().toLong() * 1024
    }

    // Collects until a dropped wrapper is gone (at most 10 s), then gives
    // skiko's cleaner a moment to free what the collection queued.
    private fun settle() {
        val dropped = WeakReference(Paint())
        val until = System.nanoTime() + 10_000_000_000L
        while (dropped.get() != null) {
            check(System.nanoTime() < until) { "the garbage collector did not run within 10 s" }
            System.gc()
            Thread.sleep(20)
        }
        Thread.sleep(50)
    }
}
