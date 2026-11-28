package app.winters.octo.desktop.ui

import app.winters.octo.desktop.player.wash.WashCover
import app.winters.octo.desktop.system.OctopusArt
import app.winters.octo.player.immersive.WashTuning
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Octo's icon made ready for the wash: one cover however many ask at once,
// the icon it was drawn from closed, and the cover before let go when the
// tuning changes.
class OctoArtTest {
    // Tunings no other test uses, since the art is kept for the whole run.
    private fun tuning(n: Int) = WashTuning(contrast = 1.07f + n * 0.01f, saturation = 1.61f, brightnessCap = 0.43f)

    private fun smallIcon(): Image = OctopusArt.icon(64, shape = null)

    // Fails without the change: all 8 callers draw an icon and get covers of their own.
    @Test
    fun callersAtOnceShareOneCover() {
        val callers = 8
        val drawing = AtomicInteger()
        val icon = {
            drawing.incrementAndGet()
            // Room for every other caller to come in too, when nothing keeps
            // them out; with one kept out, half a second at most.
            val until = System.nanoTime() + 500_000_000L
            while (drawing.get() < callers && System.nanoTime() < until) Thread.sleep(5)
            smallIcon()
        }
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(callers)
        try {
            val asked = (1..callers).map { pool.submit<WashCover> { go.await(); OctoArt.cover(tuning(1), icon) } }
            go.countDown()
            val covers = asked.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals("icons drawn", 1, drawing.get())
            covers.forEach { assertSame(covers[0], it) }
        } finally {
            pool.shutdownNow()
        }
    }

    // Fails without the change: the icons stay open and the cover before never closes.
    @Test
    fun aNewTuningLetsTheCoverBeforeGoAndClosesItsIcon() {
        val icons = mutableListOf<Image>()
        val icon = { smallIcon().also { icons += it } }
        val first = OctoArt.cover(tuning(2), icon)
        val second = OctoArt.cover(tuning(3), icon)
        assertNotSame(first, second)
        assertEquals(2, icons.size)
        icons.forEachIndexed { i, image -> assertTrue("icon $i closed", image.isClosed) }
        // Closed after the next whole frame: frames are counted here, so the
        // wait never rests on the timer for a window with no frames.
        val until = System.nanoTime() + 10_000_000_000L
        while (!first.closed && System.nanoTime() < until) {
            LateClose.frameDrawn()
            Thread.sleep(20)
        }
        assertTrue("the cover before closed", first.closed)
        assertFalse("the cover now open", second.closed)
        // The same tuning again is the cover kept.
        assertSame(second, OctoArt.cover(tuning(3), icon))
        assertEquals(2, icons.size)
    }
}
