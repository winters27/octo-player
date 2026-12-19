// Material 3 tonal ColorScheme generated from any seed color in OKLCH + CIE L*
// space, so Material You works with any user-chosen color (and monochrome) on
// every supported Android version with guaranteed WCAG contrast.
package app.winters.octo.design.material

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import app.winters.octo.covers.lchToArgb
import app.winters.octo.covers.toLch
import app.winters.octo.player.immersive.relativeLuminance
import kotlin.math.abs
import kotlin.math.cbrt

private const val OPAQUE_MASK = 0xFF shl 24
private const val BLACK_ARGB = 0xFF000000.toInt()
private const val WHITE_ARGB = 0xFFFFFFFF.toInt()

// Below this OKLCH chroma a seed is treated as true achromatic monochrome so
// atan2 hue noise on grey/white/black seeds never tints neutral surfaces.
const val MATERIAL_MONO_CHROMA_CUTOFF = 0.012

// Upper OKLCH chroma cap matching Material 3 TonalSpot vibrancy while keeping
// every hue comfortably inside sRGB gamut across light and dark tones.
const val MATERIAL_MAX_PRIMARY_CHROMA = 0.145

private const val ERROR_HUE = 25.0
private const val ERROR_CHROMA = 0.15

private data class TonalChromas(
    val hue: Double,
    val primary: Double,
    val secondary: Double,
    val tertiary: Double,
    val tertiaryHue: Double,
    val neutral: Double,
    val neutralVariant: Double,
)

private fun chromasFor(seedArgb: Int): TonalChromas {
    val lch = toLch(seedArgb or OPAQUE_MASK)
    if (lch.c < MATERIAL_MONO_CHROMA_CUTOFF) {
        return TonalChromas(
            hue = 0.0,
            primary = 0.0,
            secondary = 0.0,
            tertiary = 0.0,
            tertiaryHue = 0.0,
            neutral = 0.0,
            neutralVariant = 0.0,
        )
    }
    val primary = lch.c.coerceAtMost(MATERIAL_MAX_PRIMARY_CHROMA)
    return TonalChromas(
        hue = lch.h,
        primary = primary,
        secondary = (primary * 0.38).coerceAtMost(0.05),
        tertiary = (primary * 0.68).coerceAtMost(0.085),
        tertiaryHue = (lch.h + 60.0) % 360.0,
        neutral = (primary * 0.10).coerceAtMost(0.012),
        neutralVariant = (primary * 0.20).coerceAtMost(0.022),
    )
}

private fun cieLightness(argb: Int): Double {
    val y = relativeLuminance(argb)
    return if (y > 216.0 / 24389.0) 116.0 * cbrt(y) - 16.0 else y * 24389.0 / 27.0
}

private fun toneArgb(target: Int, chroma: Double, hue: Double): Int {
    if (target <= 0) return BLACK_ARGB
    if (target >= 100) return WHITE_ARGB
    var low = 0.0
    var high = 1.0
    repeat(16) {
        val mid = (low + high) / 2.0
        if (cieLightness(lchToArgb(mid, chroma, hue)) < target) low = mid else high = mid
    }
    val lowArgb = lchToArgb(low, chroma, hue)
    val highArgb = lchToArgb(high, chroma, hue)
    return if (abs(cieLightness(lowArgb) - target) <= abs(cieLightness(highArgb) - target)) lowArgb else highArgb
}

private class TonalCache(private val chroma: Double, private val hue: Double) {
    private val cache = HashMap<Int, Color>(12)

    operator fun invoke(tone: Int): Color = cache.getOrPut(tone) { Color(toneArgb(tone, chroma, hue)) }
}

// Constant Material 3 error tones computed once instead of on every drag frame.
private val ErrorTone80 = Color(toneArgb(80, ERROR_CHROMA, ERROR_HUE))
private val ErrorTone20 = Color(toneArgb(20, ERROR_CHROMA, ERROR_HUE))
private val ErrorTone30 = Color(toneArgb(30, ERROR_CHROMA, ERROR_HUE))
private val ErrorTone90 = Color(toneArgb(90, ERROR_CHROMA, ERROR_HUE))
private val ErrorTone40 = Color(toneArgb(40, ERROR_CHROMA, ERROR_HUE))
private val ErrorTone100 = Color(WHITE_ARGB)
private val ErrorTone10 = Color(toneArgb(10, ERROR_CHROMA, ERROR_HUE))

// Fast single-tone lookup for MainActivity's first-frame window background so
// cold start does not compute all 36 ColorScheme roles before setContent.
fun materialSurfaceArgb(seedArgb: Int, dark: Boolean): Int {
    val c = chromasFor(seedArgb)
    return toneArgb(if (dark) 6 else 98, c.neutral, c.hue)
}

// The primary accent color a seed produces in light or dark mode, for swatches
// and color indicators so what the user taps matches what the app draws.
fun materialSwatchPrimary(seedArgb: Int, dark: Boolean): Color {
    val c = chromasFor(seedArgb)
    return Color(toneArgb(if (dark) 80 else 40, c.primary, c.hue))
}

fun materialSchemeForSeed(seedArgb: Int, dark: Boolean): ColorScheme {
    val c = chromasFor(seedArgb)
    val primary = TonalCache(c.primary, c.hue)
    val secondary = TonalCache(c.secondary, c.hue)
    val tertiary = TonalCache(c.tertiary, c.tertiaryHue)
    val neutral = TonalCache(c.neutral, c.hue)
    val variant = TonalCache(c.neutralVariant, c.hue)
    val scrim = Color(BLACK_ARGB)

    return if (dark) {
        val primaryColor = primary(80)
        darkColorScheme(
            primary = primaryColor,
            onPrimary = primary(20),
            primaryContainer = primary(30),
            onPrimaryContainer = primary(90),
            inversePrimary = primary(40),
            secondary = secondary(80),
            onSecondary = secondary(20),
            secondaryContainer = secondary(30),
            onSecondaryContainer = secondary(90),
            tertiary = tertiary(80),
            onTertiary = tertiary(20),
            tertiaryContainer = tertiary(30),
            onTertiaryContainer = tertiary(90),
            background = neutral(6),
            onBackground = neutral(90),
            surface = neutral(6),
            onSurface = neutral(90),
            surfaceVariant = variant(30),
            onSurfaceVariant = variant(80),
            surfaceTint = primaryColor,
            inverseSurface = neutral(90),
            inverseOnSurface = neutral(20),
            error = ErrorTone80,
            onError = ErrorTone20,
            errorContainer = ErrorTone30,
            onErrorContainer = ErrorTone90,
            outline = variant(60),
            outlineVariant = variant(30),
            scrim = scrim,
            surfaceBright = neutral(24),
            surfaceDim = neutral(6),
            surfaceContainerLowest = neutral(4),
            surfaceContainerLow = neutral(10),
            surfaceContainer = neutral(12),
            surfaceContainerHigh = neutral(17),
            surfaceContainerHighest = neutral(22),
        )
    } else {
        val primaryColor = primary(40)
        lightColorScheme(
            primary = primaryColor,
            onPrimary = primary(100),
            primaryContainer = primary(90),
            onPrimaryContainer = primary(10),
            inversePrimary = primary(80),
            secondary = secondary(40),
            onSecondary = secondary(100),
            secondaryContainer = secondary(90),
            onSecondaryContainer = secondary(10),
            tertiary = tertiary(40),
            onTertiary = tertiary(100),
            tertiaryContainer = tertiary(90),
            onTertiaryContainer = tertiary(10),
            background = neutral(98),
            onBackground = neutral(10),
            surface = neutral(98),
            onSurface = neutral(10),
            surfaceVariant = variant(90),
            onSurfaceVariant = variant(30),
            surfaceTint = primaryColor,
            inverseSurface = neutral(20),
            inverseOnSurface = neutral(95),
            error = ErrorTone40,
            onError = ErrorTone100,
            errorContainer = ErrorTone90,
            onErrorContainer = ErrorTone10,
            outline = variant(50),
            outlineVariant = variant(80),
            scrim = scrim,
            surfaceBright = neutral(98),
            surfaceDim = neutral(87),
            surfaceContainerLowest = neutral(100),
            surfaceContainerLow = neutral(96),
            surfaceContainer = neutral(94),
            surfaceContainerHigh = neutral(92),
            surfaceContainerHighest = neutral(90),
        )
    }
}
