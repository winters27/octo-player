package app.winters.octo.design

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The sizes a standard button comes in: its height, its height in a dense
// list, the room either side of its words, and the size of its words.
// Large is the phone's, the size a thumb wants.
enum class ButtonSize(val height: Dp, val dense: Dp, val padding: Dp, val iconSize: Dp, val fontSize: TextUnit) {
    ExtraSmall(24.dp, 20.dp, 8.dp, 14.dp, 12.5.sp),
    Small(30.dp, 24.dp, 12.dp, 16.dp, 13.5.sp),
    Medium(36.dp, 28.dp, 12.dp, 18.dp, 13.5.sp),
    Large(50.dp, 40.dp, 24.dp, 20.dp, 13.5.sp),
}

// Where a button is in its states, each animated: how far it is pressed
// in, how far it has risen under the pointer, how strong its hover and
// press shades are, and how visible its focus ring is.
@Stable
class ButtonLook internal constructor(
    private val scaleState: State<Float>,
    private val liftState: State<Dp>,
    private val hoverState: State<Float>,
    private val pressState: State<Float>,
    private val ringState: State<Float>,
    val pressed: Boolean,
    val hovered: Boolean,
) {
    val scale: Float get() = scaleState.value
    val lift: Dp get() = liftState.value
    val hoverShade: Float get() = hoverState.value
    val pressShade: Float get() = pressState.value
    val ring: Float get() = ringState.value
}

// Whether a focused button shows its accent ring. The desktop shows it only
// while the keyboard is in use, since a click focuses a button there too;
// the phone always does.
val LocalRingsShown = compositionLocalOf { true }

// How a button answers the pointer, the finger and the keyboard, from its
// interactions: pressed, it shrinks to `pressScale` and darkens; under the
// pointer, it rises by `lift` and lightens; focused by the keyboard, it
// shows the accent ring. All of it follows the motion scale.
@Composable
fun rememberButtonLook(
    interaction: InteractionSource,
    pressScale: Float = OctoPress.Scale,
    lift: Dp = OctoPress.LiftSmall,
): ButtonLook {
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val motion = motionScale()
    val scale = animateFloatAsState(
        if (pressed) motion.scale(pressScale) else 1f,
        octoTween(motion, OctoDuration.Press),
        label = "button_press",
    )
    val rise = animateDpAsState(
        if (hovered && !pressed) motion.travel(lift) else 0.dp,
        octoTween(motion, OctoDuration.Hover),
        label = "button_lift",
    )
    val hover = animateFloatAsState(if (hovered) 0.10f else 0f, octoTween(motion, OctoDuration.Fill), label = "button_hover")
    val press = animateFloatAsState(if (pressed) 0.10f else 0f, octoTween(motion, OctoDuration.Press), label = "button_shade")
    val ring = animateFloatAsState(if (focused && LocalRingsShown.current) 1f else 0f, octoTween(motion, OctoDuration.Neutral), label = "button_ring")
    return ButtonLook(scale, rise, hover, press, ring, pressed, hovered)
}

// A large surface held down, like a row or a card: it gives a little, to
// 0.985, and springs back, over the squeeze's time there and back.
@Composable
fun rememberPressSqueeze(interaction: InteractionSource): State<Float> {
    val pressed by interaction.collectIsPressedAsState()
    val motion = motionScale()
    return animateFloatAsState(
        if (pressed) motion.scale(OctoPress.LargeScale) else 1f,
        octoTween(motion, OctoDuration.Squeeze / 2),
        label = "squeeze",
    )
}

// Moves a button by its look: pressed in, risen, and ringed in `ring` when
// focused.
fun Modifier.buttonMotion(look: ButtonLook, shape: Shape, ring: Color): Modifier = this
    .graphicsLayer {
        scaleX = look.scale
        scaleY = look.scale
        translationY = -look.lift.toPx()
    }
    .focusRing(shape, { look.ring }, ring)

// The hover and press shades over a button's fill: the theme's ink under
// the pointer, its shadow under the finger.
@Composable
fun BoxScope.ButtonShades(look: ButtonLook, shape: Shape) {
    val hoverTint = OctoColors.TextPrimary
    val pressTint = shadowColor(1f)
    Box(
        Modifier
            .matchParentSize()
            .clip(shape)
            // Read while drawing, so the shades fade without recomposing.
            .drawBehind {
                drawRect(hoverTint.copy(alpha = look.hoverShade))
                drawRect(pressTint.copy(alpha = pressTint.alpha * look.pressShade))
            },
    )
}

// A button's words, with an optional icon 8 dp before them, in `color`.
// While `loading` the words keep their room, so the width never jumps, and
// a spinner turns in their place.
@Composable
fun ButtonLabel(
    text: String,
    color: Color,
    size: ButtonSize,
    modifier: Modifier = Modifier,
    icon: Painter? = null,
    loading: Boolean = false,
    style: TextStyle = OctoType.label,
    wrap: Boolean = false,
) {
    Box(modifier.padding(horizontal = size.padding, vertical = if (wrap) WrapPadding else 0.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.alpha(if (loading) 0f else 1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) Image(icon, contentDescription = null, colorFilter = ColorFilter.tint(color), modifier = Modifier.size(size.iconSize))
            BasicText(
                text,
                style = style.copy(color = color, fontSize = size.fontSize, textAlign = if (wrap) TextAlign.Center else style.textAlign),
                maxLines = if (wrap) WRAP_LINES else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loading) Spinner(size = size.iconSize, color = color)
    }
}

const val WRAP_LINES = 2
private val WrapPadding = 6.dp
