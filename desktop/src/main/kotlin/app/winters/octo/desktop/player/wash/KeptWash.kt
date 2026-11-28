package app.winters.octo.desktop.player.wash

import app.winters.octo.player.immersive.WashMotion
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Picture
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import kotlin.math.ceil

// The largest area, in whole pixels, a still wash is kept for. Past it
// Skia shrinks the texture it makes of a picture, so larger areas draw
// live.
internal const val KeptAreaCeiling = 4_194_304L

// Whether a width x height area is small enough to keep, counted in whole
// pixels as the texture is.
internal fun keptArea(width: Float, height: Float): Boolean =
    ceil(width.toDouble()).toLong() * ceil(height.toDouble()).toLong() <= KeptAreaCeiling

// Everything a still frame is drawn from: the two covers (by identity,
// since a closed image's memory can be handed to the next one), the area,
// where the motion stands, the fade's mix, the zoom, and whether the
// window draws without its graphics card. The alpha is not in it: it is
// the paint's, applied when the kept frame is drawn.
internal class StillKey(
    private val old: Image?,
    private val new: Image?,
    private val width: Float,
    private val height: Float,
    private val time: Float,
    private val rotation: Float,
    private val breathPhase: Float,
    private val warpPhase: Float,
    private val turn: Float,
    private val fade: Float,
    private val zoom: Float,
    val software: Boolean,
) {
    fun sameAs(other: StillKey): Boolean =
        old === other.old && new === other.new &&
            width == other.width && height == other.height &&
            time == other.time && rotation == other.rotation && breathPhase == other.breathPhase &&
            warpPhase == other.warpPhase && turn == other.turn &&
            fade == other.fade && zoom == other.zoom && software == other.software

    companion object {
        fun of(old: Image?, new: Image?, width: Float, height: Float, motion: WashMotion, fade: Float, zoom: Float, software: Boolean): StillKey =
            StillKey(old, new, width, height, motion.time, motion.rotation, motion.breathPhase, motion.warpPhase, motion.turn, fade, zoom, software)
    }
}

// A still frame drawn once and kept: the recorded picture through one
// shader, which the graphics card renders once into a texture of its own
// cache and samples on every later frame (and makes again after a lost
// device or an emptied cache), or, for a window drawn without the
// graphics card, a copy of it in memory. Nothing here belongs to a
// graphics device.
internal class KeptWash private constructor(
    val key: StillKey,
    private val picture: Picture?,
    private val shader: Shader?,
    private val copy: Image?,
) : AutoCloseable {
    // Whether it is the copy in memory.
    val software: Boolean get() = copy != null

    var closed = false
        private set

    // Draws it over the area, at `alpha`, through the wash's own paint.
    fun draw(canvas: Canvas, width: Float, height: Float, paint: Paint, alpha: Float) {
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        val area = Rect.makeWH(width, height)
        if (copy != null) {
            canvas.drawImageRect(copy, area, area, Nearest, paint, true)
            return
        }
        try {
            paint.shader = shader
            canvas.drawRect(area, paint)
        } finally {
            paint.shader = null
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        shader?.close()
        picture?.close()
        copy?.close()
    }

    companion object {
        private val Nearest: SamplingMode = FilterMipmap(FilterMode.NEAREST, MipmapMode.NONE)

        // Keeps `picture`, a frame recorded from the area's corner: through
        // one shader with no tile and no matrix of its own, or drawn once
        // into a copy, after which the picture closes. The picture is
        // closed here when this fails.
        fun of(key: StillKey, picture: Picture, width: Float, height: Float): KeptWash {
            if (!key.software) {
                try {
                    val shader = picture.makeShader(FilterTileMode.DECAL, FilterTileMode.DECAL, FilterMode.NEAREST, null, null)
                    return KeptWash(key, picture, shader, null)
                } catch (e: Exception) {
                    picture.close()
                    throw e
                }
            }
            try {
                val surface = Surface.makeRasterN32Premul(ceil(width.toDouble()).toInt(), ceil(height.toDouble()).toInt())
                try {
                    surface.canvas.drawPicture(picture)
                    return KeptWash(key, null, null, surface.makeImageSnapshot())
                } finally {
                    surface.close()
                }
            } finally {
                picture.close()
            }
        }
    }
}
