package app.winters.octo.design

import android.graphics.BlurMaskFilter
import android.os.SystemClock
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// A line that glows along the part already filled, for song progress and
// volume. The line thickens and a thumb appears while it is dragged. By
// default the value is only sent when the finger lifts, so scrubbing a song
// does not stutter the audio; `live` sends it all along, for volume.
// `look` Jewel draws it as the settings slider instead, filled with
// `fill`; `steps` snaps it to that many equal steps and marks them, and
// `valueLabel` puts the value in a bubble above the thumb while dragging.
@Composable
fun LineSlider(
    fraction: () -> Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    live: Boolean = false,
    color: Color = OctoColors.TextPrimary,
    trackColor: Color = OctoColors.TextPrimary.copy(alpha = 0.24f),
    look: SliderLook = SliderLook.Glow,
    fill: Color = OctoColors.Accent,
    steps: Int = 0,
    valueLabel: ((Float) -> String)? = null,
    interactionSource: MutableInteractionSource? = null,
    onRelease: () -> Unit = {},
    onCancel: () -> Unit = {},
    resetKey: Any? = null,
    touchHeight: Dp = 48.dp,
    enabled: Boolean = true,
) {
    LocalLookKit.current?.let { kit ->
        kit.Slider(fraction, onSeek, modifier, live, steps, valueLabel, interactionSource, onRelease, onCancel, resetKey, enabled)
        return
    }
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var pendingFraction by remember { mutableFloatStateOf(-1f) }
    var pendingOrigin by remember { mutableFloatStateOf(0f) }
    var pendingUntilMs by remember { mutableLongStateOf(0L) }
    val seek by rememberUpdatedState(onSeek)
    val currentFraction by rememberUpdatedState(fraction)
    val release by rememberUpdatedState(onRelease)
    val cancel by rememberUpdatedState(onCancel)
    LaunchedEffect(resetKey) {
        pendingFraction = -1f
        pendingOrigin = 0f
        dragging = false
        dragFraction = 0f
    }
    fun armHold(target: Float, origin: Float) {
        if (live) return
        if (pendingFraction < 0f) pendingOrigin = origin
        pendingFraction = target
        pendingUntilMs = SystemClock.uptimeMillis() + SEEK_SETTLE_HOLD_MS
    }
    fun pendingActive(liveFraction: Float): Boolean {
        if (live || pendingFraction < 0f) return false
        val delta = kotlin.math.abs(pendingFraction - pendingOrigin)
        val tol = if (delta > 0.001f) minOf(0.005f, maxOf(0.0005f, delta / 3f)) else 0.005f
        val moved = kotlin.math.abs(liveFraction - pendingFraction) <= tol &&
            (liveFraction != pendingOrigin || delta <= 0.001f)
        return !(moved || SystemClock.uptimeMillis() >= pendingUntilMs)
    }
    fun peekDisplayedFraction(liveFraction: Float): Float = when {
        dragging -> dragFraction
        pendingActive(liveFraction) -> pendingFraction
        else -> liveFraction
    }
    fun displayedFraction(liveFraction: Float): Float = when {
        dragging -> dragFraction
        pendingActive(liveFraction) -> pendingFraction
        else -> {
            if (pendingFraction >= 0f) pendingFraction = -1f
            liveFraction
        }
    }
    // A drag started by someone else on the same interactions (a preview)
    // shows as one too.
    val draggedElsewhere by interaction.collectIsDraggedAsState()
    val held = dragging || draggedElsewhere
    var drag by remember { mutableStateOf<DragInteraction.Start?>(null) }

    val thickness by animateDpAsState(if (held) 8.dp else 3.5.dp, spring(0.5f, 200f), label = "track")
    val thumb by animateDpAsState(if (held) 9.dp else 0.dp, spring(0.5f, 200f), label = "thumb")
    val glowBlur by animateDpAsState(if (held) 9.dp else 4.5.dp, spring(1f, 200f), label = "glow blur")
    val glowAlpha by animateFloatAsState(if (held) 0.8f else 0.4f, spring(1f, 200f), label = "glow")

    val jewel = if (look == SliderLook.Jewel) rememberJewelLook(hovered = false, dragging = held) else null
    val followed = if (look == SliderLook.Jewel) rememberFollowedFraction(fraction, dragging) else null
    val measurer = if (valueLabel != null) rememberTextMeasurer() else null
    val jewelTrack = JewelTrackTop
    val jewelTrackBottom = JewelTrackBottom
    val jewelShadow = shadowColor(1f)
    val bubbleFill = glassFilm(0.85f)
    val bubbleWords = OctoColors.TextPrimary
    val jewelTick = OctoColors.TextPrimary.copy(alpha = 0.30f)
    // On a light theme the white thumb keeps an edge on the pale page.
    val thumbEdge = if (LocalOctoSurfaces.current.light) OctoColors.Edge else Color.Transparent

    val glowPaint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val glowFilters = remember { GlowFilters() }

    Box(
        modifier
            .fillMaxWidth()
            .height(touchHeight)
            .focusable(enabled)
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val stepDelta = when (event.key) {
                    Key.DirectionLeft, Key.DirectionDown -> if (steps > 0) -1f / steps else -0.05f
                    Key.DirectionRight, Key.DirectionUp -> if (steps > 0) 1f / steps else 0.05f
                    Key.PageDown -> -0.2f
                    Key.PageUp -> 0.2f
                    else -> return@onKeyEvent false
                }
                val cur = peekDisplayedFraction(currentFraction().coerceIn(0f, 1f))
                val target = snapToSteps((cur + stepDelta).coerceIn(0f, 1f), steps)
                armHold(target, cur)
                seek(target)
                release()
                true
            }
            .semantics {
                val rangeSteps = if (steps > 1) steps - 1 else 0
                progressBarRangeInfo = ProgressBarRangeInfo(peekDisplayedFraction(currentFraction().coerceIn(0f, 1f)), 0f..1f, rangeSteps)
                if (enabled) {
                    setProgress { value ->
                        val cur = peekDisplayedFraction(currentFraction().coerceIn(0f, 1f))
                        val target = snapToSteps(value.coerceIn(0f, 1f), steps)
                        armHold(target, cur)
                        seek(target)
                        release()
                        true
                    }
                }
            }
            .pointerInput(enabled, steps) {
                if (!enabled) return@pointerInput
                detectTapGestures {
                    val target = snapToSteps(it.x / size.width, steps)
                    armHold(target, currentFraction().coerceIn(0f, 1f))
                    seek(target)
                    release()
                }
            }
            .pointerInput(enabled, steps, live) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = {
                        pendingFraction = -1f
                        dragging = true
                        dragFraction = snapToSteps(it.x / size.width, steps)
                        drag = DragInteraction.Start().also(interaction::tryEmit)
                    },
                    onDragEnd = {
                        armHold(dragFraction, currentFraction().coerceIn(0f, 1f))
                        seek(dragFraction)
                        dragging = false
                        drag?.let { interaction.tryEmit(DragInteraction.Stop(it)) }
                        release()
                    },
                    onDragCancel = {
                        pendingFraction = -1f
                        dragging = false
                        drag?.let { interaction.tryEmit(DragInteraction.Cancel(it)) }
                        cancel()
                    },
                ) { change, _ ->
                    change.consume()
                    dragFraction = snapToSteps(change.position.x / size.width, steps)
                    if (live) seek(dragFraction)
                }
            }
            // Its own layer, so a moving value redraws the line and nothing
            // around it.
            .graphicsLayer()
            .drawBehind {
                val y = size.height / 2
                val liveFraction = fraction().coerceIn(0f, 1f)
                val shown = displayedFraction(liveFraction)
                if (jewel != null) {
                    val jewelShown = if (dragging) dragFraction else followed?.value ?: shown
                    drawJewelSlider(y, jewelShown, jewel, fill, jewelTrack, bubbleFill, bubbleWords, steps, valueLabel?.invoke(jewelShown), measurer, jewelTrackBottom, jewelShadow, jewelTick, thumbEdge)
                    return@drawBehind
                }
                val stroke = thickness.toPx()
                val capInset = 3.5.dp.toPx() / 2f
                val trackStart = capInset
                val trackEnd = (size.width - capInset).coerceAtLeast(trackStart)
                // Read here, in drawing, so a moving value only redraws.
                val end = trackStart + (trackEnd - trackStart) * shown
                drawLine(trackColor, Offset(trackStart, y), Offset(trackEnd, y), stroke, StrokeCap.Round)
                if (shown > 0f) {
                    // Three soft passes of the same line make the glow: wide and
                    // faint, then medium, then a tight bright core. Each is the
                    // line's own shape, a rounded bar, which the GPU blurs
                    // itself; a blurred line is blurred on the processor.
                    val blurPx = glowBlur.toPx().coerceAtLeast(1f)
                    drawIntoCanvas { canvas ->
                        val half = stroke / 2
                        glows.forEachIndexed { i, spread ->
                            glowPaint.color = color.copy(alpha = glowAlpha / 3f).toArgb()
                            glowPaint.maskFilter = glowFilters.of(i, blurPx * spread)
                            canvas.nativeCanvas.drawRoundRect(trackStart - half, y - half, end + half, y + half, half, half, glowPaint)
                        }
                    }
                    drawLine(color, Offset(trackStart, y), Offset(end, y), stroke, StrokeCap.Round)
                }
                if (thumb > 0.dp) drawCircle(color, thumb.toPx(), Offset(end, y))
            },
    )
}

// How wide each of the glow's three passes spreads, as a share of its blur.
private val glows = floatArrayOf(2.5f, 1f, 0.3f)

// The glow's three blurs, made again only when their size changes.
private class GlowFilters {
    private val sizes = FloatArray(glows.size) { -1f }
    private val filters = arrayOfNulls<BlurMaskFilter>(glows.size)

    fun of(pass: Int, radius: Float): BlurMaskFilter {
        val kept = filters[pass]
        if (kept != null && sizes[pass] == radius) return kept
        return BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL).also {
            filters[pass] = it
            sizes[pass] = radius
        }
    }
}

private const val SEEK_SETTLE_HOLD_MS = 1_500L
