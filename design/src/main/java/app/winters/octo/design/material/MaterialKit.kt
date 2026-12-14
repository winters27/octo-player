// Material 3 parts for the Material look. Screens never call this: the
// primitives in this module and in the app's ui/material do.
package app.winters.octo.design.material

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import app.winters.octo.design.ButtonRole
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.Headings
import app.winters.octo.design.LocalLookKit
import app.winters.octo.design.LookKit
import app.winters.octo.design.MotionScale
import app.winters.octo.design.PlateLevel
import app.winters.octo.design.motionScale
import app.winters.octo.design.octoScheme

private val Type = Typography()
private val ExpressivePressSpring = spring<Dp>(dampingRatio = 0.6f, stiffness = 800f)

@Immutable
class MaterialKit(val scheme: ColorScheme, val light: Boolean) : LookKit {
    val palette = materialPalette(scheme, light)

    override val headings = Type.run { Headings(display = headlineLarge, title = headlineSmall, headline = titleLarge, section = titleLarge) }

    @Composable
    override fun Switch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier, enabled: Boolean, interactionSource: MutableInteractionSource?) {
        androidx.compose.material3.Switch(checked, onCheckedChange, modifier, enabled = enabled, interactionSource = interactionSource)
    }

    @Composable
    override fun Slider(
        fraction: () -> Float,
        onSeek: (Float) -> Unit,
        modifier: Modifier,
        live: Boolean,
        steps: Int,
        valueLabel: ((Float) -> String)?,
        interactionSource: MutableInteractionSource?,
        onRelease: () -> Unit,
        onCancel: () -> Unit,
        resetKey: Any?,
        enabled: Boolean,
    ) {
        val interaction = interactionSource ?: remember { MutableInteractionSource() }
        var held by remember(resetKey) { mutableStateOf<Float?>(null) }
        var finishedNormally by remember(resetKey) { mutableStateOf(false) }
        val currentCancel by rememberUpdatedState(onCancel)
        LaunchedEffect(interaction, resetKey) {
            interaction.interactions.collect { event ->
                when (event) {
                    is DragInteraction.Start -> finishedNormally = false
                    is DragInteraction.Cancel -> {
                        if (held != null && !finishedNormally) {
                            held = null
                            currentCancel()
                        }
                    }
                }
            }
        }
        val dragged by interaction.collectIsDraggedAsState()
        val shown = (held ?: fraction()).coerceIn(0f, 1f)
        var trackWidthPx by remember { mutableIntStateOf(0) }
        var bubbleWidthPx by remember { mutableIntStateOf(0) }
        val density = LocalDensity.current
        Box(modifier.fillMaxWidth().onSizeChanged { trackWidthPx = it.width }) {
            androidx.compose.material3.Slider(
                value = shown,
                onValueChange = {
                    if (!enabled) return@Slider
                    finishedNormally = false
                    held = it
                    if (live) onSeek(it)
                },
                onValueChangeFinished = {
                    finishedNormally = true
                    held?.let { if (!live) onSeek(it) }
                    held = null
                    onRelease()
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                steps = (steps - 1).coerceAtLeast(0),
                interactionSource = interaction,
            )
            val labelText = if (enabled && (held != null || dragged)) valueLabel?.invoke(shown) else null
            if (labelText != null) {
                val insetPx = with(density) { 10.dp.roundToPx() }
                val usable = (trackWidthPx - insetPx * 2).coerceAtLeast(0)
                val centerX = insetPx + (usable * shown).roundToInt()
                val leftX = (centerX - bubbleWidthPx / 2).coerceIn(0, (trackWidthPx - bubbleWidthPx).coerceAtLeast(0))
                val liftPx = with(density) { (-30).dp.roundToPx() }
                Box(
                    Modifier
                        .offset { IntOffset(leftX, liftPx) }
                        .onSizeChanged { bubbleWidthPx = it.width }
                        .clip(CircleShape)
                        .background(scheme.inverseSurface)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        labelText,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.inverseOnSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }

    @Composable
    override fun Button(
        text: String,
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        loading: Boolean,
        size: ButtonSize,
        role: ButtonRole,
        icon: Painter?,
        interactionSource: MutableInteractionSource?,
    ) {
        val interaction = interactionSource ?: remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val calm = motionScale() == MotionScale.Reduced
        val corner by animateDpAsState(
            targetValue = if (pressed && enabled && !loading && !calm) 12.dp else 24.dp,
            animationSpec = ExpressivePressSpring,
            label = "material button corner",
        )
        val colors = when (role) {
            ButtonRole.Filled -> ButtonDefaults.buttonColors()
            ButtonRole.Tonal -> ButtonDefaults.filledTonalButtonColors()
            ButtonRole.Destructive -> ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
        }
        androidx.compose.material3.Button(
            onClick = { if (!loading) onClick() },
            modifier = modifier.heightIn(min = if (size.height < 36.dp) 32.dp else 40.dp),
            enabled = enabled,
            shape = RoundedCornerShape(corner),
            colors = colors,
            contentPadding = if (size.height < 36.dp) PaddingValues(horizontal = 16.dp) else ButtonDefaults.ContentPadding,
            interactionSource = interaction,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Row(Modifier.alpha(if (loading) 0f else 1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            }
        }
    }

    @Composable
    override fun FloatingIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier, size: Dp, enabled: Boolean, interactionSource: MutableInteractionSource?) {
        FilledIconButton(
            onClick = onClick,
            modifier = modifier.size(size).semantics { this.contentDescription = contentDescription },
            enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = scheme.surfaceContainerHigh, contentColor = scheme.onSurface),
            interactionSource = interactionSource,
        ) { Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp)) }
    }

    @Composable
    override fun Plate(modifier: Modifier, shape: Shape, level: PlateLevel, content: @Composable BoxScope.() -> Unit) {
        val fill = when (level) {
            PlateLevel.Resting -> scheme.plateResting
            PlateLevel.Raised -> scheme.secondaryContainer
            PlateLevel.Floating -> scheme.surfaceContainer
        }
        Box(modifier, contentAlignment = if (level == PlateLevel.Floating) Alignment.TopStart else Alignment.Center) {
            Box(Modifier.matchParentSize().then(if (level == PlateLevel.Floating) Modifier.shadow(3.dp, shape) else Modifier).clip(shape).background(fill))
            content()
        }
    }

    @Composable
    override fun panel(modifier: Modifier, shape: Shape): Modifier = modifier.clip(shape).background(scheme.surfaceContainer)

    @Composable
    override fun Selected(modifier: Modifier, shape: Shape) {
        Box(modifier.clip(shape).background(scheme.secondaryContainer))
    }

    @Composable
    override fun StatusCover(modifier: Modifier) {
        Box(modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(scheme.surface))
    }

    @Composable
    override fun fieldFill(): Color = scheme.surfaceContainerHigh
}

@Composable
fun MaterialAwareTheme(content: @Composable () -> Unit) {
    val kit = LocalLookKit.current as? MaterialKit
    val ink = kit?.scheme?.onSurface ?: LocalContentColor.current
    MaterialTheme(colorScheme = kit?.scheme ?: octoScheme()) {
        CompositionLocalProvider(LocalContentColor provides ink, content = content)
    }
}
