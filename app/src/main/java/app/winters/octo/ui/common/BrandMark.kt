// A music service's own mark, drawn from the shared brand data (BRAND_MARKS) in its own colours with
// no chip behind it: brand colours as they are, white parts white, and black-or-white marks in the
// theme's primary text colour. Each mark becomes one vector, made once per mark and ink colour.
package app.winters.octo.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.design.OctoColors
import app.winters.octo.ui.imports.BRAND_MARK_BOX
import app.winters.octo.ui.imports.BrandMark
import app.winters.octo.ui.imports.MarkFill

fun markColor(fill: MarkFill, ink: Color, light: Boolean = false): Color = when (fill) {
    is MarkFill.Brand -> {
        val hex = if (light) LIGHT_BRAND_HEX[fill.hex.uppercase()] ?: fill.hex else fill.hex
        Color(OPAQUE or hex.removePrefix("#").toLong(HEX))
    }
    MarkFill.White -> Color.White
    MarkFill.Ink -> ink
}

fun brandVector(mark: BrandMark, ink: Color, side: Dp = MARK_SIDE, light: Boolean = false): ImageVector =
    ImageVector.Builder(mark.id, side, side, BRAND_MARK_BOX, BRAND_MARK_BOX).apply {
        mark.layers.forEach { layer -> addPath(addPathNodes(layer.d), fill = SolidColor(markColor(layer.fill, ink, light))) }
    }.build()

@Composable
fun BrandMarkImage(mark: BrandMark, modifier: Modifier = Modifier, side: Dp = MARK_SIDE) {
    val ink = OctoColors.TextPrimary
    val light = OctoColors.Background.luminance() > 0.5f
    val vector = remember(mark.id, ink, side, light) { brandVector(mark, ink, side, light) }
    Image(rememberVectorPainter(vector), contentDescription = null, modifier = modifier.size(side))
}

private val LIGHT_BRAND_HEX = mapOf(
    "#25D1DA" to "#0E8A91",
    "#FFBC0D" to "#B87800",
)

val MARK_SIDE = 22.dp
private const val OPAQUE = 0xFF000000
private const val HEX = 16
