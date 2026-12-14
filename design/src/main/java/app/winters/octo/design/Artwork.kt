package app.winters.octo.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val ArtworkShape = RoundedCornerShape(6.dp)

val ArtworkRimColor = Color(0xFFC8C8C8).copy(alpha = 0.16f)

// A faint line on the artwork itself. Cards carry no outline; the picture
// is what gets the edge.
fun Modifier.artworkRim(shape: Shape): Modifier = artworkRimWhenWide(shape, 0.dp)

fun Modifier.artworkRimWhenWide(shape: Shape, minWidth: Dp): Modifier = drawWithCache {
    if (minWidth > 0.dp && size.width < minWidth.toPx()) {
        return@drawWithCache onDrawWithContent { drawContent() }
    }
    val stroke = Stroke(width = 2.dp.toPx())
    when (val outline = shape.createOutline(size, layoutDirection, this)) {
        is Outline.Rectangle -> onDrawWithContent {
            drawContent()
            clipRect { drawRect(ArtworkRimColor, style = stroke) }
        }
        is Outline.Rounded -> {
            val path = Path().apply { addRoundRect(outline.roundRect) }
            onDrawWithContent {
                drawContent()
                clipPath(path) { drawPath(path, ArtworkRimColor, style = stroke) }
            }
        }
        is Outline.Generic -> onDrawWithContent {
            drawContent()
            clipPath(outline.path) { drawPath(outline.path, ArtworkRimColor, style = stroke) }
        }
    }
}
