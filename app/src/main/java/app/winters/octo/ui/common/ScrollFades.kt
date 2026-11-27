package app.winters.octo.ui.common

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// What a fade's mask draws where the block shows: only its alpha counts.
private val Shown = Color.Black

// How much of an edge's fade shows when `distance` of the content lies past
// that edge: none at the edge itself, all of it once a whole fade's length is
// hidden, easing in over the first stretch so it never pops.
internal fun fadeShare(distance: Float, fade: Float): Float = if (fade <= 0f) 0f else (distance / fade).coerceIn(0f, 1f)

// Soft edges on a block that scrolls: what runs on past the top or the
// bottom melts away over `fade` instead of ending in a hard line. Each end
// fades only while there is more of the block that way. Goes before the
// scroll modifier, so the fade stays on the viewport.
fun Modifier.softScrollEdges(scroll: ScrollState, fade: Dp = 16.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val length = minOf(fade.toPx(), size.height / 2f)
        val above = fadeShare(scroll.value.toFloat(), length)
        if (above > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Shown.copy(alpha = 1f - above), 1f to Shown, startY = 0f, endY = length),
                size = Size(size.width, length),
                blendMode = BlendMode.DstIn,
            )
        }
        val below = fadeShare((scroll.maxValue - scroll.value).toFloat(), length)
        if (below > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Shown, 1f to Shown.copy(alpha = 1f - below), startY = size.height - length, endY = size.height),
                topLeft = Offset(0f, size.height - length),
                size = Size(size.width, length),
                blendMode = BlendMode.DstIn,
            )
        }
    }
