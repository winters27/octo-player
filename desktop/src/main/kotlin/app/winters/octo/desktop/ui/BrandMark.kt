// A service's mark as Bring your music draws it on its tiles and its heads-up sheet: the layers of
// the shared BRAND_MARKS (fixtures/brand-marks.json) built into one vector in the mark's 48 by 48
// box, each in the brand's own colour, white where the brand is white, and the theme's primary
// words colour for a mark that is black or white only. Nothing is drawn behind a mark.
package app.winters.octo.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.design.OctoColors
import app.winters.octo.ui.imports.BRAND_MARK_BOX
import app.winters.octo.ui.imports.BrandMark
import app.winters.octo.ui.imports.MarkFill

@Composable
fun BrandMarkImage(mark: BrandMark, size: Dp, modifier: Modifier = Modifier) {
    val ink = OctoColors.TextPrimary
    val vector = remember(mark.id, ink) { brandVector(mark, ink) }
    Image(rememberVectorPainter(vector), contentDescription = null, modifier = modifier.size(size))
}

fun brandVector(mark: BrandMark, ink: Color): ImageVector =
    ImageVector.Builder(
        name = "brand-${mark.id}",
        defaultWidth = BRAND_MARK_BOX.dp,
        defaultHeight = BRAND_MARK_BOX.dp,
        viewportWidth = BRAND_MARK_BOX,
        viewportHeight = BRAND_MARK_BOX,
    ).apply {
        mark.layers.forEach { layer -> addPath(pathData = addPathNodes(layer.d), fill = SolidColor(markColor(layer.fill, ink))) }
    }.build()

fun markColor(fill: MarkFill, ink: Color): Color = when (fill) {
    is MarkFill.Brand -> brandColor(fill.hex)
    MarkFill.White -> Color.White
    MarkFill.Ink -> ink
}

fun brandColor(hex: String): Color = Color(OPAQUE or hex.removePrefix("#").toLong(HEX))

private const val OPAQUE = 0xFF000000L
private const val HEX = 16

val TileMarkSize = 22.dp
val SheetMarkSize = 36.dp
