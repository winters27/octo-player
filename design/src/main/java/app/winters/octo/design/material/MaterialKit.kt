// Material 3 parts for the Material look. Screens never call this: the
// primitives in this module and in the app's ui/material do.
package app.winters.octo.design.material

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.design.ButtonRole
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.Headings
import app.winters.octo.design.LocalLookKit
import app.winters.octo.design.LookKit
import app.winters.octo.design.MotionScale
import app.winters.octo.design.PlateLevel
import app.winters.octo.design.WRAP_LINES
import app.winters.octo.design.motionScale
import app.winters.octo.design.octoScheme
import kotlinx.coroutines.flow.Flow

private val Type = Typography()
private val ExpressivePressSpring = spring<Dp>(dampingRatio = 0.6f, stiffness = 800f)

private class CancelTrackingInteractionSource(
    private val delegate: MutableInteractionSource,
    private val onStart: () -> Unit,
    private val onStop: () -> Unit,
    private val onCancel: () -> Unit,
) : MutableInteractionSource {
    override val interactions: Flow<Interaction> get() = delegate.interactions

    override suspend fun emit(interaction: Interaction) {
        observe(interaction)
        delegate.emit(interaction)
    }

    override fun tryEmit(interaction: Interaction): Boolean {
        observe(interaction)
        return delegate.tryEmit(interaction)
    }

    private fun observe(interaction: Interaction) {
        when (interaction) {
            is DragInteraction.Start -> onStart()
            is DragInteraction.Stop -> onStop()
            is DragInteraction.Cancel -> onCancel()
        }
    }
}

@Immutable
class MaterialKit(val scheme: ColorScheme, val light: Boolean) : LookKit {
    val palette = materialPalette(scheme, light)

    override val headings = Type.run {
        Headings(
            display = headlineLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
            title = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            headline = titleLarge.copy(fontWeight = FontWeight.SemiBold),
            section = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }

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
        val baseInteraction = interactionSource ?: remember { MutableInteractionSource() }
        var held by remember(resetKey) { mutableStateOf<Float?>(null) }
        var cancelledThisDrag by remember(resetKey) { mutableStateOf(false) }
        var cancelDelivered by remember(resetKey) { mutableStateOf(false) }
        val currentCancel by rememberUpdatedState(onCancel)
        val deliverCancel = remember(resetKey) {
            {
                cancelledThisDrag = true
                if (held != null && !cancelDelivered) {
                    cancelDelivered = true
                    held = null
                    currentCancel()
                }
            }
        }
        val trackedInteraction = remember(baseInteraction, resetKey) {
            CancelTrackingInteractionSource(
                delegate = baseInteraction,
                onStart = {
                    cancelledThisDrag = false
                    cancelDelivered = false
                },
                onStop = { cancelledThisDrag = false },
                onCancel = deliverCancel,
            )
        }
        // Also observe cancellations emitted directly onto a caller-supplied interactionSource.
        LaunchedEffect(baseInteraction, resetKey) {
            baseInteraction.interactions.collect { event ->
                if (event is DragInteraction.Cancel) deliverCancel()
            }
        }
        val dragged by baseInteraction.collectIsDraggedAsState()
        val shown = (held ?: fraction()).coerceIn(0f, 1f)
        val measurer = if (valueLabel != null) rememberTextMeasurer() else null
        val labelText = if (enabled && (held != null || dragged)) valueLabel?.invoke(shown) else null
        val bubbleStyle = MaterialTheme.typography.labelSmall.copy(color = scheme.inverseOnSurface)
        val bubbleBg = scheme.inverseSurface
        val bubbleModifier = if (labelText != null && measurer != null) {
            Modifier.drawWithContent {
                drawContent()
                val textLayout = measurer.measure(labelText, bubbleStyle, maxLines = 1, softWrap = false)
                val padX = 10.dp.toPx()
                val padY = 4.dp.toPx()
                val w = textLayout.size.width + padX * 2f
                val h = textLayout.size.height + padY * 2f
                val inset = 10.dp.toPx()
                val usable = (size.width - inset * 2f).coerceAtLeast(0f)
                val centerX = inset + usable * shown
                val left = (centerX - w / 2f).coerceIn(0f, (size.width - w).coerceAtLeast(0f))
                val top = -h - 4.dp.toPx()
                drawRoundRect(bubbleBg, Offset(left, top), Size(w, h), CornerRadius(h / 2f))
                drawText(textLayout, topLeft = Offset(left + padX, top + padY))
            }
        } else {
            Modifier
        }
        androidx.compose.material3.Slider(
            value = shown,
            onValueChange = {
                if (!enabled) return@Slider
                cancelledThisDrag = false
                cancelDelivered = false
                held = it
                if (live) onSeek(it)
            },
            onValueChangeFinished = {
                if (cancelledThisDrag) {
                    cancelledThisDrag = false
                    held = null
                    if (!cancelDelivered) {
                        cancelDelivered = true
                        currentCancel()
                    }
                } else {
                    held?.let { if (!live) onSeek(it) }
                    held = null
                    onRelease()
                }
            },
            modifier = modifier.fillMaxWidth().then(bubbleModifier),
            enabled = enabled,
            steps = (steps - 1).coerceAtLeast(0),
            interactionSource = trackedInteraction,
        )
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
        wrap: Boolean,
    ) {
        val interaction = interactionSource ?: remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val calm = motionScale() == MotionScale.Reduced
        val corner by animateDpAsState(
            targetValue = if (pressed && enabled && !loading && !calm) 12.dp else 24.dp,
            animationSpec = ExpressivePressSpring,
            label = "material_button_corner",
        )
        val colors = when (role) {
            ButtonRole.Filled -> ButtonDefaults.buttonColors()
            ButtonRole.Tonal -> ButtonDefaults.filledTonalButtonColors()
            ButtonRole.Destructive -> ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
        }
        androidx.compose.material3.Button(
            onClick = { if (!loading) onClick() },
            modifier = modifier
                .heightIn(min = if (size.height < 36.dp) 32.dp else 40.dp)
                .semantics { if (loading) stateDescription = "Loading" },
            enabled = enabled || loading,
            shape = RoundedCornerShape(corner),
            colors = colors,
            contentPadding = if (wrap || size.height < 36.dp) PaddingValues(horizontal = 16.dp, vertical = 8.dp) else ButtonDefaults.ContentPadding,
            interactionSource = interaction,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Row(Modifier.alpha(if (loading) 0f else 1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text,
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = if (wrap) TextAlign.Center else null,
                        maxLines = if (wrap) WRAP_LINES else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            }
        }
    }

    @Composable
    override fun FloatingIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier, size: Dp, enabled: Boolean, interactionSource: MutableInteractionSource?) {
        FilledIconButton(
            onClick = onClick,
            modifier = modifier
                .then(if (size > 40.dp) Modifier.size(size) else Modifier)
                .semantics { this.contentDescription = contentDescription },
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
            PlateLevel.Floating -> scheme.surfaceContainerHigh
        }
        Box(modifier, contentAlignment = if (level == PlateLevel.Floating) Alignment.TopStart else Alignment.Center) {
            val plateModifier = if (level == PlateLevel.Floating) {
                Modifier
                    .matchParentSize()
                    .shadow(6.dp, shape)
                    .clip(shape)
                    .background(fill)
                    .border(1.dp, scheme.outlineVariant.copy(alpha = 0.45f), shape)
            } else {
                Modifier.matchParentSize().clip(shape).background(fill)
            }
            Box(plateModifier)
            content()
        }
    }

    @Composable
    override fun panel(modifier: Modifier, shape: Shape, raised: Boolean): Modifier =
        modifier.clip(shape).background(if (raised) scheme.surfaceContainerHigh else scheme.surfaceContainer)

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
