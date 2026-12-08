package app.winters.octo.desktop.player.wash

import app.winters.octo.desktop.ui.LateClose
import app.winters.octo.player.immersive.BlurStepAcross
import app.winters.octo.player.immersive.BlurStepDown
import app.winters.octo.player.immersive.CompositeShader
import app.winters.octo.player.immersive.FinalGain
import app.winters.octo.player.immersive.FinalShader
import app.winters.octo.player.immersive.WashBlurBoost
import app.winters.octo.player.immersive.WashCopies
import app.winters.octo.player.immersive.WashMotion
import app.winters.octo.player.immersive.WashSize
import app.winters.octo.player.immersive.blurRadiusFor
import app.winters.octo.player.immersive.blurSigmaTexels
import app.winters.octo.player.immersive.copyPlacement
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.IRect
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

// The phone's moving background (player/immersive/WashRenderer.kt there),
// drawn with Skia on the desktop from the same shader text (WashShaders.kt
// in the shared core, which Skia's runtime effects read as they are), as
// one chain of image filters, the way the phone chains render nodes:
//  1. the eight-copy composite with its warp, over the 512 square,
//  2. that square blurred, its edges mirrored,
//  3. the square turned and magnified over the window (a matrix transform,
//     so steps 1 and 2 are worked out at the square's own 512 pixels
//     whatever the window's size), then brightened with a speck of noise
//     by the final shader.
// It all runs where the window draws, on the GPU; per frame the work here
// is setting a few numbers. A frame's shader and filters hold the numbers
// it was drawn with, so they are made for it and closed once it is drawn
// (what was drawn keeps its own hold on them); the paint and the covers'
// shaders are made once. A still frame drawn twice the same is kept (see
// KeptWash) and drawn from what was kept until anything it depends on
// changes, up to KeptAreaCeiling pixels; larger areas draw live.
class WashRenderer(
    // Where each frame's speck of noise comes from.
    private val seeds: () -> Float = { Random.nextFloat() * 64f },
    // Takes a kept frame no longer wanted, to close once no frame draws it.
    private val closer: (AutoCloseable) -> Unit = { LateClose.close(it) },
    // Whether a still frame is kept at all.
    private val keep: Boolean = true,
) : AutoCloseable {
    private val composite = RuntimeEffect.makeForShader(CompositeShader).use { RuntimeShaderBuilder(it) }
    private val final = RuntimeEffect.makeForShader(FinalShader).use { RuntimeShaderBuilder(it) }
    private val squareBounds = IRect.makeWH(WashSize, WashSize)
    private val placement = FloatArray(6 * WashCopies.size)
    private val mNames = Array(WashCopies.size) { "m$it" }
    private val oNames = Array(WashCopies.size) { "o$it" }
    private val placeMatrix = Matrix33(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    private var boundsWidth = Float.NaN
    private var boundsHeight = Float.NaN
    private var boundsRect: Rect = Rect.makeWH(0f, 0f)
    private val smooth: SamplingMode = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
    private val paint = Paint()
    private var oldCover: Image? = null
    private var newCover: Image? = null
    private var oldShader: Shader? = null
    private var newShader: Shader? = null

    // The still frame kept, while what it was drawn from holds.
    private var kept: KeptWash? = null

    // Filter chains built and still frames kept by this wash.
    internal var chainsBuilt = 0
        private set
    internal var keptMade = 0
        private set

    // The still frame kept now, if any.
    internal val keptFrame: KeptWash? get() = kept

    // The last still draw's inputs: a second still draw with the same keeps
    // the frame.
    private var lastStill: StillKey? = null

    // Inputs whose kept frame could not be made: drawn live, without trying
    // again, until they change.
    private var failedKey: StillKey? = null

    // The phone's platform blur radius turned into the spread Skia takes
    // (Android's blur treats a radius r as a spread of 0.57735 r + 0.5).
    private val spreadAcross = spread(BlurStepAcross)
    private val spreadDown = spread(BlurStepDown)

    init {
        composite.uniform("coverSize", WashSize.toFloat())
        composite.uniform("size", WashSize.toFloat())
        final.uniform("gain", FinalGain)
    }

    // The two covers the copies fade between: 512 squares that repeat at
    // their edges.
    // The builder keeps its own hold on the shaders it is given, so the
    // ones replaced close at once.
    fun setCovers(old: Image, new: Image) {
        if (old !== oldCover) {
            val shader = coverShader(old)
            composite.child("oldCover", shader)
            oldShader?.close()
            oldShader = shader
        }
        if (new !== newCover) {
            val shader = coverShader(new)
            composite.child("newCover", shader)
            newShader?.close()
            newShader = shader
        }
        oldCover = old
        newCover = new
    }

    // Draws one frame over a width x height area. `zoom` scales the final
    // magnification, for the way in; `alpha` fades it in. `still` says
    // nothing moves and no cover is fading; `software` that the window
    // draws without its graphics card. A still frame drawn a second time
    // with the same inputs is kept and drawn from then on from what was
    // kept; any change of input lets the kept frame go and draws live.
    fun draw(canvas: Canvas, width: Float, height: Float, motion: WashMotion, fade: Float, zoom: Float, alpha: Float, still: Boolean = false, software: Boolean = false): Boolean {
        if (newCover == null || width <= 0f || height <= 0f) return false
        if (still || kept != null || lastStill != null || failedKey != null) {
            val key = StillKey.of(oldCover, newCover, width, height, motion, fade, zoom, software)
            kept?.let { frame ->
                if (!frame.key.sameAs(key)) {
                    kept = null
                    closer(frame)
                }
            }
            failedKey?.let { if (!it.sameAs(key)) failedKey = null }
            val again = lastStill?.sameAs(key) == true
            lastStill = if (still) key else null
            if (keep && still && again && failedKey == null && keptArea(width, height)) {
                val frame = kept ?: makeKept(key, width, height, motion, fade, zoom)
                if (frame != null) {
                    frame.draw(canvas, width, height, paint, alpha)
                    WashCounters.drewKept()
                    return true
                }
            }
        }
        drawLive(canvas, width, height, motion, fade, zoom, alpha, seeds())
        if (still) WashCounters.drewLive()
        return true
    }

    // Records the live frame once, at full strength with one speck of noise,
    // and keeps it. Null when it could not be made: those inputs then draw
    // live until they change.
    private fun makeKept(key: StillKey, width: Float, height: Float, motion: WashMotion, fade: Float, zoom: Float): KeptWash? {
        val made = try {
            val recorder = PictureRecorder()
            val picture = try {
                drawLive(recorder.beginRecording(boundsFor(width, height)), width, height, motion, fade, zoom, 1f, seeds())
                recorder.finishRecordingAsPicture()
            } finally {
                recorder.close()
            }
            KeptWash.of(key, picture, width, height)
        } catch (e: Exception) {
            null
        }
        if (made == null) {
            failedKey = key
            return null
        }
        kept = made
        keptMade++
        WashCounters.madeKept()
        return made
    }

    // One frame worked out as it is drawn, `seed` placing its speck of noise.
    private fun drawLive(canvas: Canvas, width: Float, height: Float, motion: WashMotion, fade: Float, zoom: Float, alpha: Float, seed: Float) {
        val b = motion.breathing
        WashCopies.forEachIndexed { i, copy -> copyPlacement(copy, motion.time, motion.rotation, b, placement, i * 6) }
        for (i in WashCopies.indices) {
            val at = i * 6
            composite.uniform(mNames[i], placement[at], placement[at + 1], placement[at + 2], placement[at + 3])
            composite.uniform(oNames[i], placement[at + 4], placement[at + 5])
        }
        composite.uniform("rotation", motion.rotation)
        composite.uniform("warp", motion.warpPhase)
        composite.uniform("fade", fade)
        final.uniform("seed", seed)

        var shader: Shader? = null
        var square: ImageFilter? = null
        var blurred: ImageFilter? = null
        var placed: ImageFilter? = null
        var washed: ImageFilter? = null
        try {
            // Steps 1 and 2, in the square's own pixels.
            shader = composite.makeShader()
            square = ImageFilter.makeShader(shader, false, squareBounds)
            blurred = ImageFilter.makeBlur(spreadAcross, spreadDown, FilterTileMode.MIRROR, square, squareBounds)
            // Step 3: magnified 2b about its centre and turned in its own space,
            // stretched over the area, written directly into the reused matrix.
            fillPlaceMatrix(width, height, 2f * b * zoom, motion.turn, placeMatrix.mat)
            placed = ImageFilter.makeMatrixTransform(placeMatrix, smooth, blurred)
            washed = ImageFilter.makeRuntimeShader(final, "wash", placed)
            chainsBuilt++
            paint.imageFilter = washed
            paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
            // The chain is worked out over the clip it is drawn in, so it is
            // clipped to the area: the same pixels in any window or target,
            // and the same as the kept frame, which is recorded over the area.
            val bounds = boundsFor(width, height)
            canvas.save()
            canvas.clipRect(bounds)
            canvas.saveLayer(bounds, paint)
            canvas.restore()
            canvas.restore()
        } finally {
            paint.imageFilter = null
            washed?.close()
            placed?.close()
            blurred?.close()
            square?.close()
            shader?.close()
        }
    }

    override fun close() {
        kept?.close()
        kept = null
        oldShader?.close()
        newShader?.close()
        oldShader = null
        newShader = null
        paint.close()
        composite.close()
        final.close()
    }

    // Writes T(w/2, h/2) * S(magnify * w / WashSize, magnify * h / WashSize) *
    // R(turn) * T(-WashSize/2, -WashSize/2) into `out` without allocating
    // intermediate Matrix33 or FloatArray objects.
    internal fun fillPlaceMatrix(width: Float, height: Float, magnify: Float, turn: Float, out: FloatArray) {
        val tx = width / 2f
        val ty = height / 2f
        val sx = magnify * width / WashSize
        val sy = magnify * height / WashSize
        val c = cos(turn)
        val s = sin(turn)
        val half = -WashSize / 2f
        val m0 = sx * c
        val m1 = -sx * s
        val m3 = sy * s
        val m4 = sy * c
        out[0] = m0
        out[1] = m1
        out[2] = m0 * half + m1 * half + tx
        out[3] = m3
        out[4] = m4
        out[5] = m3 * half + m4 * half + ty
        out[6] = 0f
        out[7] = 0f
        out[8] = 1f
    }

    private fun boundsFor(width: Float, height: Float): Rect {
        if (width != boundsWidth || height != boundsHeight) {
            boundsWidth = width
            boundsHeight = height
            boundsRect = Rect.makeWH(width, height)
        }
        return boundsRect
    }

    // A turn by `radians`, built by hand: this Skia's Matrix33.makeRotate
    // does not take degrees as its name says (90 turns by about 5157
    // radians), and passing it the turn in degrees spun the picture some
    // 3,300 times too fast, a strobe rather than a drift.
    internal fun turned(radians: Float): Matrix33 {
        val c = cos(radians)
        val s = sin(radians)
        return Matrix33(c, -s, 0f, s, c, 0f, 0f, 0f, 1f)
    }

    private fun coverShader(image: Image): Shader = image.makeShader(FilterTileMode.REPEAT, FilterTileMode.REPEAT, SamplingMode.LINEAR)

    private fun spread(step: Float): Float = 0.57735f * blurRadiusFor(blurSigmaTexels(step)) * WashBlurBoost + 0.5f
}

// What the washes drew since they were last asked: still draws worked out
// live, draws from a kept frame, and kept frames made.
data class WashCounts(val live: Long, val kept: Long, val made: Long)

// Every wash's draws in this process, counted for the memory log. Only the
// log's line takes them, starting again from nothing; anything else peeks.
object WashCounters {
    private val live = AtomicLong()
    private val kept = AtomicLong()
    private val made = AtomicLong()

    internal fun drewLive() {
        live.incrementAndGet()
    }

    internal fun drewKept() {
        kept.incrementAndGet()
    }

    internal fun madeKept() {
        made.incrementAndGet()
    }

    // The counts since the last take, and from now on counting from nothing.
    fun takeAndReset(): WashCounts = WashCounts(live.getAndSet(0), kept.getAndSet(0), made.getAndSet(0))

    // The counts since the last take, left as they are.
    fun peek(): WashCounts = WashCounts(live.get(), kept.get(), made.get())
}
