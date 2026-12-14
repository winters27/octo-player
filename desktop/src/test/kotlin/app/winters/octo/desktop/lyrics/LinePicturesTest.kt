package app.winters.octo.desktop.lyrics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.skiaImageFilter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.winters.octo.lyrics.engine.LineState
import app.winters.octo.lyrics.engine.SyncLine
import app.winters.octo.lyrics.engine.SyncWord
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.RTreeFactory
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.test.assertFailsWith

// A line resting at a blur is shown from a copy blurred off the window's
// thread; one whose drawing or blur moves draws itself again, and copies
// that arrive too late are dropped.
class LinePicturesTest {
    private val tasks = ArrayDeque<Runnable>()
    private val pictures = LinePictures(density = 2f, worker = { tasks.addLast(it) })
    private val states = listOf(LineState(SyncLine(0, "line", listOf(SyncWord("line", 0.0, 1.0, true)), 0.0, 1.0)))
    private val st = states[0]
    private val ms = 1_000_000L

    private fun draw() {
        pictures.record(pictures.line(0), st.drawVersion.intValue, Size(200f, 40f), Density(2f), LayoutDirection.Ltr) {
            drawRect(Color.White, Offset(10f, 8f), Size(120f, 20f))
        }
    }

    private fun frame(at: Long) = pictures.follow(states, 0..0, at)

    private fun work() {
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
    }

    private val shown get() = pictures.line(0).copy.value

    @Test
    fun aLineThatHoldsStillIsShownFromACopyAtItsBlur() {
        st.blur = 1.0
        draw()
        frame(0)
        frame(50 * ms)
        assertTrue("nothing is made while the line may still be moving", tasks.isEmpty())
        frame(120 * ms)
        assertEquals(1, tasks.size)
        frame(130 * ms)
        assertEquals("one copy at a time", 1, tasks.size)
        assertNull(shown)
        work()
        frame(140 * ms)
        assertNotNull(shown)
        val copy = shown!!
        assertEquals(2f, copy.radius)
        assertEquals(st.drawVersion.intValue, copy.version)
        assertNotNull(copy.image)
    }

    @Test
    fun aNewBlurDrawsLiveUntilItsOwnCopyIsMadeAndTheOldOneIsKept() {
        st.blur = 1.0
        draw()
        frame(0)
        frame(120 * ms)
        work()
        frame(130 * ms)
        val first = shown!!
        st.blur = 2.0
        frame(140 * ms)
        assertNull("no copy at the new strength yet", shown)
        frame(300 * ms)
        work()
        frame(310 * ms)
        assertEquals(4f, shown!!.radius)
        st.blur = 1.0
        frame(320 * ms)
        assertSame("the copy at the earlier strength is still there", first, shown)
    }

    @Test
    fun aNewDrawingDropsTheCopiesAndALateCopyIsNotUsed() {
        st.blur = 1.0
        draw()
        frame(0)
        frame(120 * ms)
        work()
        frame(130 * ms)
        assertNotNull(shown)

        // The line changes: its copy goes at once, and it draws itself.
        st.drawVersion.intValue++
        frame(140 * ms)
        assertNull(shown)
        draw()
        frame(300 * ms)
        assertEquals(1, tasks.size)
        // It changes again before the copy is made.
        st.drawVersion.intValue++
        frame(310 * ms)
        draw()
        work()
        frame(320 * ms)
        assertNull("a copy of an older drawing is never shown", shown)
    }

    @Test
    fun aSharpLineIsNeverCopied() {
        st.blur = 0.0
        draw()
        repeat(20) { frame(it * 50 * ms) }
        assertTrue(tasks.isEmpty())
        assertNull(shown)
    }

    @Test
    fun aLineThatGoesOffScreenIsLetGo() {
        st.blur = 1.0
        draw()
        frame(0)
        frame(120 * ms)
        work()
        frame(130 * ms)
        val before = pictures.line(0)
        assertNotNull(before.copy.value)
        pictures.follow(states, IntRange.EMPTY, 140 * ms)
        assertNull(before.copy.value)
        assertNotSame(before, pictures.line(0))
    }

    @Test
    fun aCopyDrawsWhatTheLayerBlurDraws() {
        val radius = 6f
        val picture = shapes()
        val filter = blurOf(radius).skiaImageFilter
        val copy = blurredCopy(picture, radius, 0)
        // Where the line sits makes no difference on whole pixels.
        for ((x, y) in listOf(20f to 30f, 0f to 0f, 57f to 11f)) {
            val live = Surface.makeRasterN32Premul(320, 160)
            live.canvas.translate(x, y)
            live.canvas.saveLayer(null, Paint().apply { imageFilter = filter })
            live.canvas.drawPicture(picture)
            live.canvas.restore()
            val copied = Surface.makeRasterN32Premul(320, 160)
            copied.canvas.translate(x, y)
            copy.draw(copied.canvas)
            assertTrue("at $x, $y", largestDifference(live, copied) <= 1)
        }
    }

    @Test
    fun aLineThatDrawsNothingNeedsNoImage() {
        val recorder = PictureRecorder()
        recorder.beginRecording(Rect.makeWH(100f, 100f), RTreeFactory())
        val copy = blurredCopy(recorder.finishRecordingAsPicture(), 2f, 3)
        assertNull(copy.image)
        assertEquals(3, copy.version)
    }

    // Fails without the change only by sabotage: it pins that a copy is the
    // layer blur's own pixels, byte for byte, whatever filter it is drawn with.
    @Test
    fun aCopyIsExactlyTheLayerBlurOfItsPicture() {
        val picture = shapes()
        for (radius in listOf(4f, 8f, 12f)) {
            val copy = blurredCopy(picture, radius, 0)
            val image = copy.image!!
            val layer = Surface.makeRasterN32Premul(image.width, image.height)
            layer.canvas.translate(-copy.left, -copy.top)
            Paint().apply { imageFilter = blurOf(radius).skiaImageFilter }.use { paint ->
                layer.canvas.saveLayer(null, paint)
                layer.canvas.drawPicture(picture)
                layer.canvas.restore()
            }
            val expected = pixels(layer.makeImageSnapshot())
            assertTrue("the layer drew something at $radius", expected.any { it != 0.toByte() })
            assertArrayEquals("at $radius", expected, pixels(image))
            image.close()
            layer.close()
        }
    }

    // Fails without the change: the copies are drawn through the layer's kept
    // filters, which nothing closes (0 of 20 closed), and the surface comes first.
    @Test
    fun eachCopyMakesItsOwnFilterFirstAndClosesItLast() {
        val picture = shapes()
        val order = mutableListOf<String>()
        val filtersMade = mutableListOf<ImageFilter>()
        val surfacesMade = mutableListOf<Surface>()
        repeat(20) { i ->
            val radius = 2f + (i % 3) * 2f
            blurredCopy(
                picture,
                radius,
                0,
                filters = { r -> copyBlurFilter(r).also { filtersMade += it; order += "filter" } },
                surfaces = { w, h -> Surface.makeRasterN32Premul(w, h).also { surfacesMade += it; order += "surface" } },
            ).image?.close()
        }
        assertEquals(20, filtersMade.size)
        assertEquals("every copy's filter is closed", 20, filtersMade.count { it.isClosed })
        assertTrue("every copy's surface is closed", surfacesMade.all { it.isClosed })
        assertEquals(List(20) { listOf("filter", "surface") }.flatten(), order)
        for (radius in listOf(2f, 4f, 6f)) {
            val kept = blurOf(radius).skiaImageFilter
            assertTrue("no copy took the layer's own filter at $radius", filtersMade.none { it === kept })
        }
    }

    // Fails without the change: the filter handed out is never closed when the
    // drawing fails.
    @Test
    fun aCopyThatFailsMidDrawStillClosesItsFilterAndSurface() {
        var filter: ImageFilter? = null
        var surface: Surface? = null
        val failure = assertFailsWith<IllegalStateException> {
            blurredCopy(
                shapes(),
                6f,
                0,
                filters = { r -> copyBlurFilter(r).also { filter = it } },
                surfaces = { w, h -> Surface.makeRasterN32Premul(w, h).also { surface = it } },
                step = { throw IllegalStateException("drawing failed") },
            )
        }
        assertEquals("drawing failed", failure.message)
        assertTrue("the surface is closed", surface!!.isClosed)
        assertTrue("the filter is closed", filter!!.isClosed)
    }

    // Fails without the change only by sabotage: a copy path that closed the
    // filter it was handed would close the live layer's blur.
    @Test
    fun copiesLeaveTheLayersOwnBlursOpen() {
        val kept = blurOf(6f).skiaImageFilter
        val picture = shapes()
        repeat(20) { blurredCopy(picture, 6f, 0).image?.close() }
        assertSame(kept, blurOf(6f).skiaImageFilter)
        assertFalse("the layer's blur is still open", kept.isClosed)
        val layer = Surface.makeRasterN32Premul(320, 160)
        Paint().apply { imageFilter = kept }.use { paint ->
            layer.canvas.saveLayer(null, paint)
            layer.canvas.drawPicture(picture)
            layer.canvas.restore()
        }
        assertTrue("the layer still blurs", pixels(layer.makeImageSnapshot()).any { it != 0.toByte() })
        layer.close()
    }

    // Fails without the change: the copy lands in the queue after the closing
    // view drained it, and nothing closes it (0 closed, 1 waiting).
    @Test
    fun aViewClosedWhileACopyIsHandedInClosesThatCopy() {
        val queue = ArrayDeque<Runnable>()
        val closedImages = mutableListOf<Image>()
        lateinit var view: LinePictures
        view = LinePictures(
            density = 2f,
            worker = { queue.addLast(it) },
            closeImage = { closedImages += it; it.close() },
            handIn = { view.close() },
        )
        val line = LineState(SyncLine(0, "line", listOf(SyncWord("line", 0.0, 1.0, true)), 0.0, 1.0))
        line.blur = 1.0
        view.record(view.line(0), line.drawVersion.intValue, Size(200f, 40f), Density(2f), LayoutDirection.Ltr) {
            drawRect(Color.White, Offset(10f, 8f), Size(120f, 20f))
        }
        view.follow(listOf(line), 0..0, 0)
        view.follow(listOf(line), 0..0, 120 * ms)
        assertEquals("one copy asked for", 1, queue.size)
        // The worker's turn, on this thread: the hand-in step closes the view
        // after the worker found it open and before the copy is queued.
        queue.removeFirst().run()
        assertEquals("the copy is closed once", 1, closedImages.size)
        assertTrue(closedImages.single().isClosed)
        assertEquals("nothing is left waiting", 0, view.waiting())
    }

    @Test
    fun evictionSkipsActiveCopyInsteadOfBreakingEarly() {
        // Fill the 3-entry cache with blurs 1.0, 2.0, 3.0 (radii 2f, 4f, 6f).
        draw()
        var t = 0L
        for (b in listOf(1.0, 2.0, 3.0)) {
            st.blur = b
            frame(t)
            t += 120 * ms
            frame(t)
            work()
            t += 10 * ms
            frame(t)
        }
        // Start generating blur 4.0 (radius 8f), but before work() completes,
        // pin the active copy to the oldest cached entry (blur 1.0, radius 2f).
        st.blur = 4.0
        t += 10 * ms
        frame(t)
        t += 120 * ms
        frame(t)
        assertEquals(1, tasks.size)
        st.blur = 1.0
        t += 10 * ms
        frame(t)
        val activeOldest = shown!!
        assertEquals(2f, activeOldest.radius)

        // Complete the blur 4.0 worker while activeOldest is pinned: take() must
        // skip activeOldest and evict blur 2.0 (radius 4f) instead of breaking early.
        work()
        t += 10 * ms
        frame(t)
        assertSame("oldest active copy must stay cached", activeOldest, shown)

        st.blur = 2.0
        t += 10 * ms
        frame(t)
        assertNull("second-oldest copy (radius 4f) must have been evicted", shown)

        st.blur = 3.0
        t += 10 * ms
        frame(t)
        assertNotNull("blur 3.0 (radius 6f) must remain cached", shown)

        st.blur = 4.0
        t += 10 * ms
        frame(t)
        assertNotNull("newly added blur 4.0 (radius 8f) must be cached", shown)
        assertEquals(8f, shown!!.radius)
    }

    private fun pixels(image: Image): ByteArray {
        val bitmap = Bitmap.makeFromImage(image)
        val bytes = bitmap.readPixels()!!
        bitmap.close()
        return bytes
    }

    // Soft-edged shapes, as letters are.
    private fun shapes(): Picture {
        val recorder = PictureRecorder()
        val canvas = recorder.beginRecording(Rect.makeLTRB(-40f, -40f, 280f, 120f), RTreeFactory())
        val paint = Paint().apply {
            color = 0xFFFFFFFF.toInt()
            isAntiAlias = true
        }
        canvas.drawCircle(40f, 40f, 23.5f, paint)
        canvas.drawRect(Rect.makeXYWH(90.5f, 20.25f, 60f, 30f), paint)
        paint.color = 0x99FFFFFF.toInt()
        canvas.drawCircle(200f, 50f, 17f, paint)
        return recorder.finishRecordingAsPicture()
    }

    private fun largestDifference(a: Surface, b: Surface): Int {
        val first = Bitmap.makeFromImage(a.makeImageSnapshot())
        val second = Bitmap.makeFromImage(b.makeImageSnapshot())
        var largest = 0
        for (y in 0 until first.height) {
            for (x in 0 until first.width) {
                val p = first.getColor(x, y)
                val q = second.getColor(x, y)
                for (shift in intArrayOf(0, 8, 16, 24)) largest = maxOf(largest, abs((p shr shift and 0xFF) - (q shr shift and 0xFF)))
            }
        }
        return largest
    }
}
