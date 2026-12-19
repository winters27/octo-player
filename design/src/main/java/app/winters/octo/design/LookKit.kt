// The parts a look draws in its own way. The app's looks (Octo, Moss, Dusk,
// Daylight, Paper) have no kit and draw Octo's own parts. A look with a kit
// (Material on Android) draws these instead, at the primitives that read
// LocalLookKit, so no screen knows which look is on.
package app.winters.octo.design

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp

enum class PlateLevel { Resting, Raised, Floating }

enum class ButtonRole { Filled, Tonal, Destructive }

@Immutable
class Headings(val display: TextStyle, val title: TextStyle, val headline: TextStyle, val section: TextStyle)

interface LookKit {
    val headings: Headings

    @Composable
    fun Switch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier, enabled: Boolean, interactionSource: MutableInteractionSource?)

    @Composable
    fun Slider(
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
    )

    @Composable
    fun Button(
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
    )

    @Composable
    fun FloatingIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier, size: Dp, enabled: Boolean, interactionSource: MutableInteractionSource?)

    @Composable
    fun Plate(modifier: Modifier, shape: Shape, level: PlateLevel, content: @Composable BoxScope.() -> Unit)

    @Composable
    fun panel(modifier: Modifier, shape: Shape, raised: Boolean = false): Modifier

    @Composable
    fun Selected(modifier: Modifier, shape: Shape)

    @Composable
    fun StatusCover(modifier: Modifier)

    @Composable
    fun fieldFill(): Color
}

val LocalLookKit = staticCompositionLocalOf<LookKit?> { null }
