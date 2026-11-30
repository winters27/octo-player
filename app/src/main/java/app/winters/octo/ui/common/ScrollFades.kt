package app.winters.octo.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoDuration
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.motionScale
import app.winters.octo.design.octoTween
import app.winters.octo.ui.family.MORE_BELOW
import kotlinx.coroutines.launch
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
fun Modifier.softScrollEdges(scroll: ScrollState, fade: Dp = 16.dp, bottomFade: Dp = fade): Modifier =
    softEdges(fade, bottomFade, { scroll.value.toFloat() }, { (scroll.maxValue - scroll.value).toFloat() })

// The same on a lazy list. More lines than the one at an edge count as a
// whole fade's length past it.
fun Modifier.softScrollEdges(list: LazyListState, fade: Dp = 16.dp): Modifier = softEdges(
    fade,
    fade,
    pastTop = { if (list.firstVisibleItemIndex > 0) Float.MAX_VALUE else list.firstVisibleItemScrollOffset.toFloat() },
    pastBottom = {
        val info = list.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull()
        when {
            last == null -> 0f
            last.index < info.totalItemsCount - 1 -> Float.MAX_VALUE
            else -> (last.offset + last.size - info.viewportEndOffset).toFloat()
        }
    },
)

// `pastTop` and `pastBottom`: how many pixels of the content lie past each edge.
private fun Modifier.softEdges(fade: Dp, bottomFade: Dp, pastTop: () -> Float, pastBottom: () -> Float): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val length = minOf(fade.toPx(), size.height / 2f)
        val above = fadeShare(pastTop(), length)
        if (above > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Shown.copy(alpha = 1f - above), 1f to Shown, startY = 0f, endY = length),
                size = Size(size.width, length),
                blendMode = BlendMode.DstIn,
            )
        }
        val lengthBelow = minOf(bottomFade.toPx(), size.height / 2f)
        val below = fadeShare(pastBottom(), lengthBelow)
        if (below > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Shown, 1f to Shown.copy(alpha = 1f - below), startY = size.height - lengthBelow, endY = size.height),
                topLeft = Offset(0f, size.height - lengthBelow),
                size = Size(size.width, lengthBelow),
                blendMode = BlendMode.DstIn,
            )
        }
    }

// A "More below" pill at a scrolling block's foot while more of it is below; a tap
// scrolls to its end (or runs `onTap`). Gone once the end shows. `veil` and `veilHeight`:
// a fade of the sheet's own color behind the pill, only for a sheet whose fill is `SheetFill` (a
// frosted sheet takes none: its words fade out above the pill instead); `border`: a hairline around it;
// `bottom`: its distance from the foot; `pill`: what else the pill carries (a test tag).
@Composable
fun MoreBelow(
    scroll: ScrollState,
    modifier: Modifier = Modifier,
    veil: Color? = null,
    veilHeight: Dp = 48.dp,
    border: Color? = null,
    bottom: Dp = 4.dp,
    pill: Modifier = Modifier,
    onTap: suspend () -> Unit = { scroll.animateScrollTo(scroll.maxValue) },
) {
    val scope = rememberCoroutineScope()
    val motion = motionScale()
    AnimatedVisibility(scroll.canScrollForward, modifier, enter = fadeIn(octoTween(motion, OctoDuration.Card)), exit = fadeOut(octoTween(motion, OctoDuration.Card))) {
        val shape = RoundedCornerShape(50)
        val button: @Composable () -> Unit = {
            Row(
                Modifier
                    .padding(bottom = bottom)
                    .background(OctoColors.AccentSelected, shape)
                    .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)
                    .clickable(role = Role.Button, onClickLabel = MORE_BELOW) { scope.launch { onTap() } }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .then(pill),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(MORE_BELOW, style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold), color = OctoColors.TextPrimary)
                Icon(octoIcon(OctoIcons.Collapse), contentDescription = null, tint = OctoColors.TextPrimary, modifier = Modifier.size(14.dp))
            }
        }
        if (veil == null) {
            button()
        } else {
            Box(
                Modifier.fillMaxWidth().height(veilHeight).background(Brush.verticalGradient(listOf(Color.Transparent, veil))),
                contentAlignment = Alignment.BottomCenter,
            ) { button() }
        }
    }
}
