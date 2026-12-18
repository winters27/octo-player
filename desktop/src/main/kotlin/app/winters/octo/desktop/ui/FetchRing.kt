package app.winters.octo.desktop.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.design.Glyph
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.motionScale
import app.winters.octo.desktop.search.FetchPhase
import kotlin.math.max

// What stands inside the ring at each step of a fetch.
enum class RingGlyph { Plus, Search, Arrow, Wave, Library, Check, Alert }

fun ringGlyph(phase: FetchPhase): RingGlyph = when (phase) {
    FetchPhase.None, FetchPhase.Waiting -> RingGlyph.Plus
    FetchPhase.Searching -> RingGlyph.Search
    is FetchPhase.Downloading -> RingGlyph.Arrow
    FetchPhase.Checking -> RingGlyph.Wave
    FetchPhase.Adding -> RingGlyph.Library
    FetchPhase.Done -> RingGlyph.Check
    is FetchPhase.Failed -> RingGlyph.Alert
}

private const val WAIT_TURN_MS = 2_400
private const val TURN_MS = 1_600
private const val FILL_MS = 1_200
private const val CHECK_PULSE_MS = 1_200
private const val PULSE_MS = 900
private const val GLYPH_FADE_MS = 200
private const val CHECK_IN_MS = 300

// A fetch on its way: a thin ring around a glyph for its step (ringGlyph),
// the glyphs fading into each other; the check scales and fades in once the
// song is in. With reduced motion nothing turns, pulses or fades.
@Composable
fun FetchRing(phase: FetchPhase, size: Dp, ink: Color) {
    val still = motionScale().still
    val progress = (phase as? FetchPhase.Downloading)?.progress
    val turnMs = when {
        phase == FetchPhase.None || phase == FetchPhase.Waiting -> WAIT_TURN_MS
        phase == FetchPhase.Searching || (phase is FetchPhase.Downloading && progress == null) -> TURN_MS
        else -> null
    }
    val turn = if (turnMs != null && !still) {
        key(turnMs) { rememberInfiniteTransition(label = "fetch turn").animateFloat(0f, 360f, infiniteRepeatable(tween(turnMs, easing = LinearEasing)), label = "turn") }
    } else {
        null
    }
    val low = when (phase) {
        FetchPhase.Checking -> 0.7f
        FetchPhase.Adding -> 0.45f
        else -> null
    }
    val pulse = if (low != null && !still) {
        key(low) {
            rememberInfiniteTransition(label = "fetch pulse").animateFloat(
                1f, low, infiniteRepeatable(tween(if (phase == FetchPhase.Checking) CHECK_PULSE_MS else PULSE_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse",
            )
        }
    } else {
        null
    }
    // The fill never goes back, even when an answer does.
    val highest = remember { mutableFloatStateOf(0f) }
    val target = when {
        phase == FetchPhase.Checking || phase == FetchPhase.Adding || phase == FetchPhase.Done -> 1f
        progress != null -> progress.coerceIn(0f, 1f)
        else -> 0f
    }
    val goal = max(target, highest.floatValue)
    SideEffect { highest.floatValue = goal }
    val fill by animateFloatAsState(goal, if (still) snap() else tween(FILL_MS), label = "fetch fill")
    val done = phase == FetchPhase.Done
    val checkIn = remember { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(done, still) { if (!done) checkIn.snapTo(0f) else if (still) checkIn.snapTo(1f) else checkIn.animateTo(1f, tween(CHECK_IN_MS)) }
    Box(Modifier.size(size).graphicsLayer(), contentAlignment = Alignment.Center) {
        if (!done) {
            Canvas(Modifier.size(size)) {
                val stroke = this.size.minDimension * 0.12f
                val inset = Offset(stroke / 2, stroke / 2)
                val box = Size(this.size.width - stroke, this.size.height - stroke)
                drawArc(ink.copy(alpha = 0.18f), 0f, 360f, false, inset, box, style = Stroke(stroke))
                if (turnMs != null) {
                    drawArc(ink, (turn?.value ?: 0f) - 90f, 90f, false, inset, box, style = Stroke(stroke, cap = StrokeCap.Round))
                } else if (fill > 0f) {
                    drawArc(ink.copy(alpha = pulse?.value ?: 1f), -90f, 360f * fill, false, inset, box, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
        }
        Crossfade(ringGlyph(phase), animationSpec = if (still) snap() else tween(GLYPH_FADE_MS), label = "fetch glyph") { glyph ->
            when (glyph) {
                RingGlyph.Plus -> CrispPlus(size * 0.5f, ink.copy(alpha = 0.6f))
                RingGlyph.Search -> Glyph(OctoIcons.Search, size = size * 0.5f, tint = ink, exact = true)
                RingGlyph.Arrow -> Glyph(OctoIcons.Descending, size = size * 0.5f, tint = ink, exact = true)
                RingGlyph.Wave -> Glyph(OctoIcons.Lossless, size = size * 0.5f, tint = ink, exact = true)
                RingGlyph.Library -> Glyph(OctoIcons.Library, size = size * 0.5f, tint = ink, exact = true)
                RingGlyph.Check -> Box(Modifier.alpha(checkIn.value).scale(0.8f + 0.2f * checkIn.value)) {
                    Glyph(OctoIcons.Check, size = size, tint = OctoColors.Accent, exact = true)
                }
                RingGlyph.Alert -> Glyph(OctoIcons.Info, size = size, tint = OctoColors.Error, exact = true)
            }
        }
    }
}

// A whole-pixel symmetrical plus for the small add disc and waiting ring, where
// a 256-unit vector icon scaled down to 12 dp would smear below 1 px at 1x.
@Composable
internal fun CrispPlus(size: Dp, tint: Color) {
    Canvas(Modifier.size(size)) {
        val stroke = max(2f, kotlin.math.round(2.dp.toPx()))
        val half = stroke / 2f
        val midX = this.size.width / 2f
        val midY = this.size.height / 2f
        drawLine(tint, Offset(half, midY), Offset(this.size.width - half, midY), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(midX, half), Offset(midX, this.size.height - half), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}
