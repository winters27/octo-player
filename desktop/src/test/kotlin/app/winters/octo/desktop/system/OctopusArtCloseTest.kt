package app.winters.octo.desktop.system

import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.floor

// The icon closes every surface it draws on once its picture is taken,
// also when a surface cannot be made, and its file is the one it always was.
class OctopusArtCloseTest {
    private fun recording(made: MutableList<Surface>): (Int, Int) -> Surface =
        { width, height -> Surface.makeRasterN32Premul(width, height).also { made += it } }

    // Fails without the change: no surface is closed.
    @Test
    fun everySurfaceAnIconDrawsOnCloses() {
        for (shape in listOf(FlatShape, MacShape, null)) for (size in listOf(16, 64, 512)) {
            val made = mutableListOf<Surface>()
            val icon = OctopusArt.icon(size, shape, recording(made))
            try {
                assertEquals(size, icon.width)
                // The icon's own surface, the art drawn large and one per halving.
                assertTrue("$size $shape made ${made.size}", made.size >= 4)
                made.forEachIndexed { i, surface -> assertTrue("$size $shape surface $i of ${made.size} closed", surface.isClosed) }
            } finally {
                icon.close()
            }
        }
    }

    // Fails without the change: the surfaces made before the failing one stay open.
    @Test
    fun aSurfaceThatCannotBeMadeLeavesTheOthersClosed() {
        val made = mutableListOf<Surface>()
        val failing: (Int, Int) -> Surface = { width, height ->
            if (made.size == 3) throw IllegalStateException("no room")
            Surface.makeRasterN32Premul(width, height).also { made += it }
        }
        try {
            OctopusArt.icon(64, FlatShape, failing).close()
            fail("the failing surface reaches the caller")
        } catch (e: IllegalStateException) {
            assertEquals("no room", e.message)
        }
        assertEquals(3, made.size)
        made.forEachIndexed { i, surface -> assertTrue("surface $i closed", surface.isClosed) }
    }

    // The icon as its steps draw it with every surface left open.
    private fun iconLeavingSurfacesOpen(size: Int, shape: IconShape?): Image {
        val surface = Surface.makeRasterN32Premul(size, size)
        val canvas = surface.canvas
        canvas.clear(Color.TRANSPARENT)
        if (shape == null) {
            artLeavingSurfacesOpen(size).use { canvas.drawImage(it, 0f, 0f) }
        } else {
            val margin = size * shape.margin
            val start = if (size <= 32) floor(margin + 0.5f) else margin
            val side = size - start * 2
            val radius = size * shape.radius
            canvas.save()
            canvas.clipRRect(RRect.makeXYWH(start, start, side, side, radius), true)
            artLeavingSurfacesOpen(ceil(side).toInt()).use { canvas.drawImageRect(it, Rect.makeWH(it.width.toFloat(), it.height.toFloat()), Rect.makeXYWH(start, start, side, side), SamplingMode.LINEAR, null, true) }
            canvas.restore()
        }
        return surface.makeImageSnapshot()
    }

    private fun artLeavingSurfacesOpen(side: Int): Image {
        var steps = 2
        while (side shl steps < 256 && steps < 4) steps++
        val drawn = side shl steps
        var image = Surface.makeRasterN32Premul(drawn, drawn).run {
            canvas.clear(Color.TRANSPARENT)
            OctopusArt.drawSquare(canvas, drawn.toFloat())
            makeImageSnapshot()
        }
        repeat(steps) {
            val half = image.width / 2
            val next = Surface.makeRasterN32Premul(half, half).run {
                canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(half.toFloat(), half.toFloat()), SamplingMode.CATMULL_ROM, null, true)
                makeImageSnapshot()
            }
            image.close()
            image = next
        }
        return image
    }

    // Guard: passes before and after; a change to how the icon is drawn
    // (a sampling, a size, the tile's shaders) turns it red.
    @Test
    fun anIconsFileIsTheOneItAlwaysWas() {
        for (shape in listOf(FlatShape, MacShape, null)) for (size in listOf(16, 64)) {
            val expected = iconLeavingSurfacesOpen(size, shape).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes }
            assertArrayEquals("$size $shape", expected, OctopusArt.iconPng(size, shape))
        }
    }
}
