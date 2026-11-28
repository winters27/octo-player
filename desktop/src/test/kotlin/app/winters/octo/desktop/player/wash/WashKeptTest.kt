package app.winters.octo.desktop.player.wash

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.winters.octo.desktop.system.OctopusArt
import app.winters.octo.desktop.ui.LocalSoftwareDrawing
import app.winters.octo.desktop.ui.OctoArt
import app.winters.octo.player.immersive.WashMotion
import app.winters.octo.player.immersive.WashTuning
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

// How far apart two pictures of one size are, pixel by pixel: the largest
// step of any channel, and the shares of pixels that are equal, within one
// level, and more than two levels apart.
internal class KeptDiff(val largest: Int, val equal: Double, val withinOne: Double, val overTwo: Double) {
    override fun toString(): String = "largest $largest, equal %.5f, within one %.5f, over two %.6f".format(equal, withinOne, overTwo)
}

internal fun keptDiff(a: ByteArray, b: ByteArray): KeptDiff {
    require(a.size == b.size) { "sizes ${a.size} and ${b.size}" }
    val pixels = a.size / 4
    var largest = 0
    var equal = 0
    var withinOne = 0
    var overTwo = 0
    for (p in 0 until pixels) {
        var most = 0
        for (c in 0 until 4) {
            val step = abs((a[p * 4 + c].toInt() and 0xFF) - (b[p * 4 + c].toInt() and 0xFF))
            if (step > most) most = step
        }
        if (most == 0) equal++
        if (most <= 1) withinOne++
        if (most > 2) overTwo++
        if (most > largest) largest = most
    }
    return KeptDiff(largest, equal.toDouble() / pixels, withinOne.toDouble() / pixels, overTwo.toDouble() / pixels)
}

internal fun keptBytes(image: Image): ByteArray = Bitmap.makeFromImage(image).readPixels()!!

// With OCTO_SHOTS=1, a picture kept to look at, in build/shots/wash-kept.
internal fun keptShot(name: String, image: Image) {
    if (System.getenv("OCTO_SHOTS") != "1") return
    val out = File("build/shots/wash-kept").apply { mkdirs() }
    File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
}

// The still wash drawn once and kept: the same picture as the live draw,
// kept only while nothing it depends on changes and only up to the largest
// area Skia keeps whole, made again after a failure only once its inputs
// change.
class WashKeptTest {
    private val octopus = WashCovers.prepared("kept-octopus", OctopusArt.icon(512, shape = null), WashTuning())
    private val red = WashCovers.prepared("kept-red", solid(0xFFD02020.toInt()), WashTuning())
    private val motion = WashMotion().apply { repeat(5) { step(1f, 120f, 0.016f) } }

    private fun solid(argb: Int): Image {
        val surface = Surface.makeRasterN32Premul(64, 48)
        surface.canvas.clear(argb)
        return surface.makeImageSnapshot().also { surface.close() }
    }

    // The wash drawn through ImmersiveWash at 16 ms frames from time 0 (a
    // second and more covers its fade in), and the last frame. `twice`
    // draws each frame time twice, as a window does when something else on
    // it redraws between the wash's own frames.
    private fun scene(
        renderer: WashRenderer,
        cover: WashCover = octopus,
        width: Int = 640,
        height: Int = 400,
        opacity: Float = 1f,
        moving: Boolean = false,
        software: Boolean = false,
        frames: Int = 70,
        twice: Boolean = false,
    ): Image {
        val scene = ImageComposeScene(width, height, Density(1f)) {
            CompositionLocalProvider(LocalSoftwareDrawing provides software) {
                ImmersiveWash(cover, 120f, 60, 1f, moving = moving, dolly = { 1f }, newRenderer = { renderer }, opacity = { opacity })
            }
        }
        try {
            var t = 0L
            var last: Image? = null
            repeat(frames) {
                last?.close()
                last = scene.render(t)
                if (twice) {
                    last?.close()
                    last = scene.render(t)
                }
                t += 16_000_000L
            }
            return last!!
        } finally {
            scene.close()
        }
    }

    // `draws` still draws on a raster surface of the area's own size, and
    // the last.
    private fun drawn(renderer: WashRenderer, width: Int, height: Int, draws: Int, software: Boolean = false): Image {
        renderer.setCovers(octopus.square, octopus.square)
        val surface = Surface.makeRasterN32Premul(width, height)
        try {
            repeat(draws) {
                surface.canvas.clear(0xFF000000.toInt())
                renderer.draw(surface.canvas, width.toFloat(), height.toFloat(), motion, 1f, 1f, 1f, still = true, software = software)
            }
            return surface.makeImageSnapshot()
        } finally {
            surface.close()
        }
    }

    @Test
    fun aKeptStillFrameMatchesTheLiveOne() {
        val keeping = WashRenderer(seeds = { 7.5f })
        val live = WashRenderer(seeds = { 7.5f }, keep = false)
        val kept = scene(keeping)
        val drawn = scene(live)
        assertEquals("kept frames made", 1, keeping.keptMade)
        assertEquals("the live wash keeps nothing", 0, live.keptMade)
        val diff = keptDiff(keptBytes(kept), keptBytes(drawn))
        assertTrue("kept against live: $diff", diff.largest <= 1)
        assertTrue("kept against live: $diff", diff.equal >= 0.999)
    }

    @Test
    fun keptAndLiveAgreeAtAPartOpacity() {
        val keeping = WashRenderer(seeds = { 7.5f })
        val live = WashRenderer(seeds = { 7.5f }, keep = false)
        val kept = scene(keeping, opacity = 0.8f)
        val drawn = scene(live, opacity = 0.8f)
        assertEquals("kept frames made", 1, keeping.keptMade)
        val diff = keptDiff(keptBytes(kept), keptBytes(drawn))
        assertTrue("kept against live at 0.8: $diff", diff.largest <= 1)
    }

    @Test
    fun aStillWashBuildsItsChainOnce() {
        val renderer = WashRenderer(seeds = { 7.5f })
        scene(renderer, frames = 20).close()
        assertEquals("filter chains built", 2, renderer.chainsBuilt)
        assertEquals("kept frames made", 1, renderer.keptMade)
    }

    @Test
    fun aMovingWashNeverKeepsAFrame() {
        val renderer = WashRenderer(seeds = { 7.5f })
        scene(renderer, moving = true, frames = 20, twice = true).close()
        assertEquals("kept frames made", 0, renderer.keptMade)
        assertTrue("it drew: ${renderer.chainsBuilt} chains", renderer.chainsBuilt >= 10)
    }

    @Test
    fun eachChangeDropsTheKeptFrame() {
        val handed = mutableListOf<AutoCloseable>()
        val renderer = WashRenderer(seeds = { 7.5f }, closer = { handed += it })
        renderer.setCovers(octopus.square, octopus.square)
        val surface = Surface.makeRasterN32Premul(64, 64)
        var width = 64f
        var zoom = 1f
        var software = false
        fun stillDraw() {
            renderer.draw(surface.canvas, width, 64f, motion, 1f, zoom, 1f, still = true, software = software)
        }
        stillDraw()
        stillDraw()
        assertEquals("kept frames made", 1, renderer.keptMade)
        val changes = listOf<() -> Unit>(
            { width = 60f },
            { zoom = 1.1f },
            { renderer.setCovers(red.square, red.square) },
            { software = true },
        )
        changes.forEachIndexed { i, change ->
            val before = renderer.keptFrame!!
            val chains = renderer.chainsBuilt
            change()
            stillDraw()
            assertEquals("change $i: drawn live once", chains + 1, renderer.chainsBuilt)
            assertEquals("change $i: frames handed in", i + 1, handed.size)
            assertSame("change $i: the old frame handed to the closer", before, handed.last())
            assertFalse("change $i: not closed before the closer closes it", before.closed)
            assertNull("change $i: nothing kept for the new inputs yet", renderer.keptFrame)
            stillDraw()
            assertEquals("change $i: kept again", i + 2, renderer.keptMade)
        }
        assertTrue("the last one is the copy in memory", renderer.keptFrame!!.software)
        handed.forEach { it.close() }
        assertTrue("every frame handed in closes", handed.all { (it as KeptWash).closed })
        renderer.close()
        surface.close()
    }

    @Test
    fun theLargestKeptAreaStillMatches() {
        val side = 2048
        val keeping = WashRenderer(seeds = { 7.5f })
        val live = WashRenderer(seeds = { 7.5f }, keep = false)
        val kept = drawn(keeping, side, side, draws = 3)
        val plain = drawn(live, side, side, draws = 1)
        assertEquals("kept frames made at 2048x2048", 1, keeping.keptMade)
        val diff = keptDiff(keptBytes(kept), keptBytes(plain))
        assertTrue("kept against live at 2048x2048: $diff", diff.largest <= 1)
        keeping.close()
        live.close()
    }

    @Test
    fun aSoftwareWindowKeepsACopyThatMatches() {
        val keeping = WashRenderer(seeds = { 7.5f })
        val live = WashRenderer(seeds = { 7.5f }, keep = false)
        val kept = drawn(keeping, 640, 400, draws = 3, software = true)
        val plain = drawn(live, 640, 400, draws = 1, software = true)
        assertEquals("kept frames made", 1, keeping.keptMade)
        assertTrue("a copy in memory", keeping.keptFrame!!.software)
        val diff = keptDiff(keptBytes(kept), keptBytes(plain))
        assertTrue("copy against live: $diff", diff.largest <= 1)
        keeping.close()
        live.close()
    }

    @Test
    fun areasOverTheCeilingDrawLive() {
        val surface = Surface.makeRasterN32Premul(64, 64)
        fun still(renderer: WashRenderer, width: Float, height: Float, times: Int) {
            renderer.setCovers(octopus.square, octopus.square)
            repeat(times) { renderer.draw(surface.canvas, width, height, motion, 1f, 1f, 1f, still = true) }
        }
        val over = WashRenderer(seeds = { 7.5f })
        still(over, 2049f, 2048f, 5)
        assertEquals("2049x2048 keeps nothing", 0, over.keptMade)
        assertEquals("2049x2048 draws live each time", 5, over.chainsBuilt)
        val at = WashRenderer(seeds = { 7.5f })
        still(at, 2048f, 2048f, 2)
        assertEquals("2048x2048 keeps", 1, at.keptMade)
        val fractional = WashRenderer(seeds = { 7.5f })
        still(fractional, 2047.5f, 2048f, 2)
        assertEquals("2047.5x2048 counts as 2048x2048 and keeps", 1, fractional.keptMade)
        listOf(over, at, fractional).forEach { it.close() }
        surface.close()
    }

    @Test
    fun aFailedKeepIsNotRetriedEachFrame() {
        var calls = 0
        val renderer = WashRenderer(seeds = {
            calls++
            if (calls == 3) throw IllegalStateException("no seed")
            7.5f
        })
        renderer.setCovers(octopus.square, octopus.square)
        val surface = Surface.makeRasterN32Premul(64, 64)
        var escaped: Throwable? = null
        fun draw(still: Boolean, zoom: Float = 1f) {
            runCatching { renderer.draw(surface.canvas, 64f, 64f, motion, 1f, zoom, 1f, still = still) }.onFailure { escaped = it }
        }
        draw(still = false)
        draw(still = true)
        // The keep's seed fails here; the frame is drawn live instead.
        draw(still = true)
        assertNull("draw let the failure out: $escaped", escaped)
        assertEquals("nothing kept", 0, renderer.keptMade)
        assertEquals("seeds asked for", 4, calls)
        repeat(3) { draw(still = true) }
        assertEquals("no keep tried again for the same inputs", 7, calls)
        assertEquals("nothing kept", 0, renderer.keptMade)
        draw(still = true, zoom = 1.1f)
        draw(still = true, zoom = 1.1f)
        assertEquals("a change tries again", 1, renderer.keptMade)
        assertEquals("seeds asked for", 9, calls)
        assertNull("draw let a failure out: $escaped", escaped)
        renderer.close()
        surface.close()
    }

    // The pictures for the look check: live beside kept for each place a
    // still wash shows, at its usual size and strength.
    @Test
    fun keptAndLiveShots() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        val octo = OctoArt.cover(WashTuning())
        class Place(val name: String, val cover: WashCover, val width: Int, val height: Int, val opacity: Float, val software: Boolean = false)
        val places = listOf(
            Place("full-player", octopus, 1440, 900, 1f),
            Place("mini-player", octopus, 420, 260, 0.5f),
            Place("immersive-page", red, 1280, 800, 0.6f),
            Place("octo-colors", octo, 1280, 800, 0.35f),
            Place("full-player-software", octopus, 1440, 900, 1f, software = true),
        )
        for (place in places) {
            val kept = scene(WashRenderer(seeds = { 7.5f }), place.cover, place.width, place.height, place.opacity, software = place.software)
            val live = scene(WashRenderer(seeds = { 7.5f }, keep = false), place.cover, place.width, place.height, place.opacity, software = place.software)
            keptShot("${place.name}-kept", kept)
            keptShot("${place.name}-live", live)
            println("${place.name}: ${keptDiff(keptBytes(kept), keptBytes(live))}")
        }
    }
}
