package app.winters.octo.ui.common

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

// How tall a list's soft edges are.
private val ListFade = 28.dp

// What a fade's mask draws where the list shows: only its alpha counts.
private val Shown = Color.Black

// Soft edges on a list: what runs past the bottom (or up past the top)
// fades out over ListFade instead of being cut, only while there is more of
// the list that way.
fun Modifier.softEdges(scroll: ScrollState): Modifier =
    softEdges({ scroll.value.toFloat() }, { (scroll.maxValue - scroll.value).toFloat() })

fun Modifier.softEdges(list: LazyListState): Modifier = softEdges(
    above = { if (list.firstVisibleItemIndex > 0) Float.MAX_VALUE else list.firstVisibleItemScrollOffset.toFloat() },
    below = {
        val info = list.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull()
        when {
            last == null -> 0f
            last.index < info.totalItemsCount - 1 -> Float.MAX_VALUE
            else -> (last.offset + last.size - info.viewportEndOffset).toFloat()
        }
    },
)

// `above` and `below` are how many pixels of the list are out of sight
// each way.
private fun Modifier.softEdges(above: () -> Float, below: () -> Float): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fade = ListFade.toPx()
        val top = (above() / fade).coerceIn(0f, 1f)
        if (top > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Shown.copy(alpha = 1f - top), 1f to Shown, endY = fade),
                size = Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
        val bottom = (below() / fade).coerceIn(0f, 1f)
        if (bottom > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Shown, 1f to Shown.copy(alpha = 1f - bottom), startY = size.height - fade, endY = size.height),
                topLeft = Offset(0f, size.height - fade),
                size = Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
    }
