package app.winters.octo.desktop.library

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

// A cover shrunk to the size it is drawn at: every bitmap a halving draws
// into closes as soon as the next image has its pixels, a step that fails
// leaves nothing open, and the result is the picture the shrink always made.
class CoverShrinkTest {
    // A 1200 square of bands and stripes, so the halvings and the last
    // smooth step all have detail to average.
    private fun cover(): Image = Surface.makeRasterN32Premul(1200, 1200).use { surface ->
        val canvas = surface.canvas
        canvas.clear(Color.makeRGB(20, 30, 60))
        Paint().use { paint ->
            for (i in 0 until 24) {
                paint.color = Color.makeRGB((i * 37) % 256, (i * 91) % 256, (i * 53) % 256)
                canvas.drawRect(Rect.makeXYWH(i * 50f, 0f, 25f, 1200f), paint)
                canvas.drawRect(Rect.makeXYWH(0f, i * 50f + 10f, 1200f, 7f), paint)
            }
        }
        surface.makeImageSnapshot()
    }

    // The drawing step, as the cover code draws each size.
    private fun drawn(image: Image, width: Int, height: Int, sampling: SamplingMode): Bitmap {
        val bitmap = Bitmap()
        bitmap.allocN32Pixels(width, height)
        Canvas(bitmap).use { canvas ->
            canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(width.toFloat(), height.toFloat()), sampling, null, true)
        }
        return bitmap
    }

    // The same shrink with every halved bitmap copied into a new image and
    // left open.
    private fun shrunkLeavingBitmapsOpen(image: Image, width: Int, height: Int): Bitmap {
        var current = image
        while (current.width >= width * 2 && current.height >= height * 2) {
            val half = drawn(current, (current.width + 1) / 2, (current.height + 1) / 2, FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE))
            current.close()
            current = Image.makeFromBitmap(half)
        }
        val done = drawn(current, width, height, CubicResampler(1f / 3, 1f / 3))
        current.close()
        return done
    }

    // Fails without the change: the three halving bitmaps stay open.
    @Test
    fun everyHalvingsBitmapClosesAndOnlyTheResultStaysOpen() {
        val source = cover()
        val made = mutableListOf<Bitmap>()
        val result = shrink(source, 150, 150) { image, width, height, sampling -> drawn(image, width, height, sampling).also { made += it } }
        // 1200 to 600, 300 and 150, then the smooth step at 150.
        assertEquals(4, made.size)
        assertSame(made.last(), result)
        made.dropLast(1).forEachIndexed { i, bitmap -> assertTrue("halving $i of ${made.size - 1} closed", bitmap.isClosed) }
        assertFalse(result.isClosed)
        assertTrue(source.isClosed)
        result.close()
    }

    // Guard: passes before and after; a change to the steps' sampling or
    // sizes turns it red.
    @Test
    fun theResultIsThePictureTheShrinkAlwaysMade() {
        val result = shrink(cover(), 150, 150)
        val expected = shrunkLeavingBitmapsOpen(cover(), 150, 150)
        try {
            assertEquals(expected.width, result.width)
            assertEquals(expected.height, result.height)
            for (y in 0 until expected.height) for (x in 0 until expected.width) {
                assertEquals("at $x, $y", expected.getColor(x, y), result.getColor(x, y))
            }
        } finally {
            result.close()
            expected.close()
        }
    }

    // Fails without the change: the first halving's bitmap stays open when
    // the second step fails.
    @Test
    fun aStepThatFailsLeavesNothingOpen() {
        val source = cover()
        val made = mutableListOf<Bitmap>()
        var calls = 0
        try {
            shrink(source, 150, 150) { image, width, height, sampling ->
                if (++calls == 2) throw IllegalStateException("no room")
                drawn(image, width, height, sampling).also { made += it }
            }
            fail("the failing step reaches the caller")
        } catch (e: IllegalStateException) {
            assertEquals("no room", e.message)
        }
        assertEquals(1, made.size)
        assertTrue("first halving closed", made[0].isClosed)
        assertTrue(source.isClosed)
    }
}
