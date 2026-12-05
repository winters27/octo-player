package app.winters.octo.ui.common

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.discovery.DownloadPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max

// How the ring moves: a slow turn while the song waits its turn, a quicker
// one while a source is looked for (and while a download has not said how
// far it is), the fill easing between the server's answers, a soft pulse
// while the song is checked, a stronger one while it is added, and the
// check drawing itself in as the ring fades.
private const val WAIT_TURN_MS = 2_400
private const val TURN_MS = 1_600
private const val FILL_MS = 1_200
private const val CHECK_PULSE_MS = 1_200
private const val PULSE_MS = 900
private const val CHECK_MS = 300
private const val GLOW_HOLD_MS = 500L
private const val GLOW_FADE_MS = 700
private const val GLYPH_FADE_MS = 200

// How long the check's moment lasts from when it starts drawing: the draw,
// the glow's hold and its fade. What takes the check's place waits this long.
const val CHECK_MOMENT_MS: Long = CHECK_MS + GLOW_HOLD_MS + GLOW_FADE_MS

// How long pages wait after a download lands before they load the library
// song in its place: until the row has had its check and turned into it.
internal const val CHECK_SETTLE_MS = CHECK_HOLD_MS + SWAP_FADE_MS

// How much of the circle the turning arc covers.
private const val WAITING_SWEEP = 90f

// Half the plus inside the ring, as a share of the ring's width, and how
// strongly it shows while the song waits.
private const val PLUS_ARM = 0.18f
private const val PLUS_ALPHA = 0.6f

// The glyph inside the ring, as a share of the ring's width.
private const val GLYPH_SHARE = 0.5f

// How low the pulse dims the full ring while the song is checked, and while
// it is added.
private const val CHECK_PULSE_LOW = 0.7f
private const val ADD_PULSE_LOW = 0.45f

private val Stroke2 = 2.dp

// What stands inside the ring at each step of a download.
enum class RingGlyph { Plus, Search, Arrow, Wave, Library, Check, Alert }

fun ringGlyph(phase: DownloadPhase): RingGlyph = when (phase) {
    DownloadPhase.None, DownloadPhase.Waiting -> RingGlyph.Plus
    DownloadPhase.Searching -> RingGlyph.Search
    is DownloadPhase.Downloading -> RingGlyph.Arrow
    DownloadPhase.Checking -> RingGlyph.Wave
    DownloadPhase.Adding -> RingGlyph.Library
    DownloadPhase.Done -> RingGlyph.Check
    is DownloadPhase.Failed -> RingGlyph.Alert
}

// The icon drawn for a glyph; the plus and the check are drawn, the alert
// is its own view.
private fun RingGlyph.icon(): Int? = when (this) {
    RingGlyph.Search -> OctoIcons.Search
    RingGlyph.Arrow -> OctoIcons.Descending
    RingGlyph.Wave -> OctoIcons.Lossless
    RingGlyph.Library -> OctoIcons.Library
    else -> null
}

// How long one turn of the arc takes, or null when the arc does not turn.
private fun turnMs(phase: DownloadPhase): Int? = when {
    phase == DownloadPhase.None || phase == DownloadPhase.Waiting -> WAIT_TURN_MS
    phase == DownloadPhase.Searching -> TURN_MS
    phase is DownloadPhase.Downloading && phase.progress == null -> TURN_MS
    else -> null
}

// A song on its way into the library, drawn as a thin ring around a glyph
// that says what step it is on (ringGlyph), the glyphs fading into each
// other: a dim plus while it waits, a magnifier while a source is looked
// for, an arrow while it downloads, a waveform while it is checked, the
// library while it is added, then a check once it is in. With reduced
// motion nothing turns, pulses, fades or morphs; only the states change.
// `ink` is the color of its lines and glyphs.
@Composable
internal fun DownloadRing(phase: DownloadPhase, calm: Boolean, modifier: Modifier = Modifier, ink: Color = OctoColors.TextPrimary) {
    val done = phase == DownloadPhase.Done
    // A song already in the library when this is first drawn just shows
    // the check; one that arrives while it is shown gets the moment.
    val morph = remember { Animatable(if (done) 1f else 0f) }
    val glow = remember { Animatable(0f) }
    LaunchedEffect(done, calm) {
        if (!done) {
            morph.snapTo(0f)
            glow.snapTo(0f)
            return@LaunchedEffect
        }
        if (calm || morph.value == 1f) {
            morph.snapTo(1f)
            glow.snapTo(0f)
            return@LaunchedEffect
        }
        launch {
            glow.animateTo(1f, tween(CHECK_MS))
            delay(GLOW_HOLD_MS)
            glow.animateTo(0f, tween(GLOW_FADE_MS))
        }
        morph.animateTo(1f, tween(CHECK_MS, easing = FastOutSlowInEasing))
    }

    val progress = (phase as? DownloadPhase.Downloading)?.progress
    val turnMs = turnMs(phase)
    val turn: State<Float>? = if (turnMs != null && !calm) {
        key(turnMs) {
            rememberInfiniteTransition(label = "download turn")
                .animateFloat(0f, 360f, infiniteRepeatable(tween(turnMs, easing = LinearEasing)), label = "turn")
        }
    } else {
        null
    }
    val pulseLow = when (phase) {
        DownloadPhase.Checking -> CHECK_PULSE_LOW
        DownloadPhase.Adding -> ADD_PULSE_LOW
        else -> null
    }
    val pulse: State<Float>? = if (pulseLow != null && !calm) {
        key(pulseLow) {
            rememberInfiniteTransition(label = "download pulse")
                .animateFloat(
                    1f,
                    pulseLow,
                    infiniteRepeatable(tween(if (phase == DownloadPhase.Checking) CHECK_PULSE_MS else PULSE_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "pulse",
                )
        }
    } else {
        null
    }

    // The fill never goes back, even when an answer does.
    val highest = remember { mutableFloatStateOf(0f) }
    val target = when {
        phase == DownloadPhase.Checking || phase == DownloadPhase.Adding || done -> 1f
        progress != null -> progress.coerceIn(0f, 1f)
        else -> 0f
    }
    val goal = max(target, highest.floatValue)
    SideEffect { highest.floatValue = goal }
    val fill by animateFloatAsState(
        goal,
        if (calm) snap() else tween(FILL_MS, easing = LinearOutSlowInEasing),
        label = "download fill",
    )

    val track = ink.copy(alpha = 0.2f)
    val glyph = ringGlyph(phase)
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            val fade = 1f - morph.value
            if (fade <= 0f) return@Canvas
            val stroke = Stroke2.toPx()
            val topLeft = Offset(stroke / 2, stroke / 2)
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawCircle(track.copy(alpha = track.alpha * fade), radius = (size.minDimension - stroke) / 2, style = Stroke(stroke))
            if (turnMs != null) {
                drawArc(
                    ink.copy(alpha = fade),
                    startAngle = (turn?.value ?: 0f) - 90f,
                    sweepAngle = WAITING_SWEEP,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            } else if (fill > 0f) {
                drawArc(
                    ink.copy(alpha = fade * (pulse?.value ?: 1f)),
                    startAngle = -90f,
                    sweepAngle = 360f * fill,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        // The step's glyph, fading into the next one's. The check is drawn
        // on its own below, so the last glyph fades out as it draws in.
        Crossfade(
            glyph.takeIf { it != RingGlyph.Check && it != RingGlyph.Alert },
            animationSpec = if (calm) snap() else tween(GLYPH_FADE_MS),
            label = "ring glyph",
            modifier = Modifier.matchParentSize(),
        ) { shown ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (shown) {
                    null -> Unit
                    // The plus the button showed, dim inside the ring, so it
                    // is still the same action, waiting.
                    RingGlyph.Plus -> Canvas(Modifier.fillMaxSize()) {
                        val stroke = Stroke2.toPx()
                        val arm = size.minDimension * PLUS_ARM
                        val plus = ink.copy(alpha = PLUS_ALPHA)
                        drawLine(plus, center - Offset(arm, 0f), center + Offset(arm, 0f), strokeWidth = stroke, cap = StrokeCap.Round)
                        drawLine(plus, center - Offset(0f, arm), center + Offset(0f, arm), strokeWidth = stroke, cap = StrokeCap.Round)
                    }
                    else -> shown.icon()?.let {
                        Icon(painterResource(it), contentDescription = null, tint = ink, modifier = Modifier.fillMaxSize(GLYPH_SHARE))
                    }
                }
            }
        }
        if (done) DrawnCheck(drawn = { morph.value }, glow = { glow.value }, ink = ink, modifier = Modifier.matchParentSize())
    }
}

// The check a download becomes, drawn in from its short stroke to its long
// one. It glows the way GlowIcon does, only while it arrives.
@Composable
private fun DrawnCheck(drawn: () -> Float, glow: () -> Float, ink: Color, modifier: Modifier = Modifier) {
    val path = remember { Path() }
    val part = remember { Path() }
    val measure = remember { PathMeasure() }
    val draw: DrawScope.() -> Unit = {
        path.reset()
        path.moveTo(size.width * 0.24f, size.height * 0.52f)
        path.lineTo(size.width * 0.42f, size.height * 0.70f)
        path.lineTo(size.width * 0.78f, size.height * 0.33f)
        measure.setPath(path, false)
        part.reset()
        measure.getSegment(0f, measure.length * drawn().coerceIn(0f, 1f), part, true)
        drawPath(part, ink, style = Stroke(Stroke2.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    Box(modifier) {
        if (glow() > 0f) {
            Canvas(Modifier.matchParentSize().blur(10.dp, BlurredEdgeTreatment.Unbounded).alpha(0.6f * glow()), onDraw = draw)
            Canvas(Modifier.matchParentSize().blur(3.dp, BlurredEdgeTreatment.Unbounded).alpha(0.7f * glow()), onDraw = draw)
        }
        Canvas(Modifier.matchParentSize(), onDraw = draw)
    }
}

// A download that failed: a small circle with an exclamation mark.
@Composable
internal fun DownloadAlert(modifier: Modifier = Modifier, ink: Color = OctoColors.TextPrimary) {
    Canvas(modifier) {
        val stroke = Stroke2.toPx()
        val radius = size.minDimension * 0.42f - stroke / 2
        drawCircle(ink, radius = radius, style = Stroke(stroke))
        drawLine(
            ink,
            start = Offset(center.x, center.y - radius * 0.5f),
            end = Offset(center.x, center.y + radius * 0.1f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawCircle(ink, radius = stroke * 0.7f, center = Offset(center.x, center.y + radius * 0.48f))
    }
}
