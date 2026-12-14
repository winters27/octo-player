package app.winters.octo.player.immersive

import kotlin.math.pow
import kotlin.math.roundToInt

// How a cover is prepared before the background draws it: contrast, then
// saturation, then a cap on brightness so white covers never glare behind
// the words. Contrast and saturation are factors (1 leaves the colour as
// it is); the cap is a fraction of full brightness.
data class WashTuning(
    val contrast: Float = 1.3f,
    val saturation: Float = 1.8f,
    val brightnessCap: Float = 0.5f,
)

// How much red, green and blue count toward grey.
private const val LumaR = 0.299f
private const val LumaG = 0.587f
private const val LumaB = 0.114f

// Contrast and saturation together, as the 4 x 5 colour matrix Android's
// ColorMatrix takes: channels in 0 to 255, each row one output channel.
// Contrast is (c - 0.5) x contrast + 0.5; saturation then moves each
// colour away from its grey by the saturation factor.
fun washColorMatrix(tuning: WashTuning): FloatArray {
    val c = tuning.contrast
    val s = tuning.saturation
    // The contrast's shift, carried through saturation unchanged, since
    // each saturation row adds up to 1.
    val shift = 127.5f * (1f - c)
    fun row(own: Int): FloatArray {
        val luma = floatArrayOf(LumaR, LumaG, LumaB)
        return FloatArray(5) { j ->
            when (j) {
                in 0..2 -> c * ((1f - s) * luma[j] + if (j == own) s else 0f)
                4 -> shift
                else -> 0f
            }
        }
    }
    return row(0) + row(1) + row(2) + floatArrayOf(0f, 0f, 0f, 1f, 0f)
}

// One colour through a colour matrix, the way the drawing does it: worked
// in floats, then rounded and held to 0 to 255.
fun applyColorMatrix(argb: Int, matrix: FloatArray): Int {
    val a = argb ushr 24 and 0xFF
    val r = argb shr 16 and 0xFF
    val g = argb shr 8 and 0xFF
    val b = argb and 0xFF
    fun channel(row: Int): Int {
        val o = row * 5
        val v = matrix[o] * r + matrix[o + 1] * g + matrix[o + 2] * b + matrix[o + 3] * a + matrix[o + 4]
        return v.roundToInt().coerceIn(0, 255)
    }
    return argb(channel(3), channel(0), channel(1), channel(2))
}

// The brightness cap on one colour: when the mean of its channels is over
// the cap, it is darkened by (mean - cap) / cap of itself.
fun capBrightness(argb: Int, cap: Float): Int {
    val r = (argb shr 16 and 0xFF) / 255f
    val g = (argb shr 8 and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val mean = (r + g + b) / 3f
    if (cap <= 0f || mean <= cap) return argb
    val keep = (1f - (mean - cap) / cap).coerceIn(0f, 1f)
    return argb(argb ushr 24 and 0xFF, (r * keep * 255f).roundToInt(), (g * keep * 255f).roundToInt(), (b * keep * 255f).roundToInt())
}

// The same cap over a whole picture's pixels, in place.
fun capBrightness(pixels: IntArray, cap: Float) {
    for (i in pixels.indices) pixels[i] = capBrightness(pixels[i], cap)
}

fun prepareWashPixels(pixels: IntArray, tuning: WashTuning) {
    val matrix = washColorMatrix(tuning)
    val m00 = matrix[0]
    val m01 = matrix[1]
    val m02 = matrix[2]
    val shift = matrix[4]
    val m10 = matrix[5]
    val m11 = matrix[6]
    val m12 = matrix[7]
    val m20 = matrix[10]
    val m21 = matrix[11]
    val m22 = matrix[12]
    val cap = tuning.brightnessCap
    val inv255 = 1f / 255f
    for (i in pixels.indices) {
        val p = pixels[i]
        val rIn = (p ushr 16 and 0xFF).toFloat()
        val gIn = (p ushr 8 and 0xFF).toFloat()
        val bIn = (p and 0xFF).toFloat()
        var r = (m00 * rIn + m01 * gIn + m02 * bIn + shift).roundToInt().coerceIn(0, 255)
        var g = (m10 * rIn + m11 * gIn + m12 * bIn + shift).roundToInt().coerceIn(0, 255)
        var b = (m20 * rIn + m21 * gIn + m22 * bIn + shift).roundToInt().coerceIn(0, 255)
        if (cap > 0f) {
            val rf = r * inv255
            val gf = g * inv255
            val bf = b * inv255
            val mean = (rf + gf + bf) / 3f
            if (mean > cap) {
                val keep = (1f - (mean - cap) / cap).coerceIn(0f, 1f)
                r = (rf * keep * 255f).roundToInt()
                g = (gf * keep * 255f).roundToInt()
                b = (bf * keep * 255f).roundToInt()
            }
        }
        pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

// One colour through every step of the preparation.
fun prepareColor(argb: Int, tuning: WashTuning): Int =
    capBrightness(applyColorMatrix(argb, washColorMatrix(tuning)), tuning.brightnessCap)

private val LinearLuminanceLut = DoubleArray(256) { channel ->
    val c = channel / 255.0
    if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

// How bright a colour looks, 0 for black to 1 for white, by the sRGB curve.
fun relativeLuminance(argb: Int): Double =
    0.2126 * LinearLuminanceLut[argb ushr 16 and 0xFF] +
        0.7152 * LinearLuminanceLut[argb ushr 8 and 0xFF] +
        0.0722 * LinearLuminanceLut[argb and 0xFF]

// How far apart two colours are for reading, from 1 (the same) to 21.
fun contrastRatio(a: Int, b: Int): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

private const val White = 0xFFFFFFFF.toInt()

// Whether white words would struggle on this colour: under 3:1 against
// white and brighter than 0.3.
fun washIsLight(argb: Int): Boolean = contrastRatio(argb, White) < 3.0 && relativeLuminance(argb) > 0.3

private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
    (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
