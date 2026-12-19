// The app's own composite parts in the Material look: a settings group, a
// page's icon buttons, Play and Shuffle, and the text button.
package app.winters.octo.ui.material

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.design.MotionScale
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.motionScale
import app.winters.octo.ui.common.octoIcon

private val GroupShape = RoundedCornerShape(24.dp)
private val CompactGroupShape = RoundedCornerShape(16.dp)
private val RowShape = RoundedCornerShape(4.dp)
private val RowGap = 2.dp
private val PlayInkNudge = (-2).dp
private val ExpressivePressSpring = spring<Dp>(dampingRatio = 0.6f, stiffness = 800f)

@Composable
fun MaterialGroup(
    modifier: Modifier,
    title: String?,
    footer: String?,
    @DrawableRes icon: Int? = null,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        title?.let {
            Row(
                Modifier
                    .padding(start = 16.dp, bottom = 8.dp)
                    .semantics(mergeDescendants = true) { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                icon?.let {
                    Icon(octoIcon(it), contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
                }
                Text(
                    it,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                )
            }
        }
        SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
            val loose = constraints.copy(minHeight = 0)
            val rows = subcompose("rows", content).map { it.measure(loose) }.filter { it.height > 0 }
            val gap = RowGap.roundToPx()
            val totalHeight = rows.sumOf { it.height } + gap * (rows.size - 1).coerceAtLeast(0)
            val compactSingle = rows.size == 1 && rows[0].height < 48.dp.roundToPx()
            val outerShape = if (compactSingle) CompactGroupShape else GroupShape
            val plates = rows.mapIndexed { at, row ->
                val shape = when {
                    rows.size == 1 -> outerShape
                    at == 0 -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
                    at == rows.lastIndex -> RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 24.dp, bottomEnd = 24.dp)
                    else -> RowShape
                }
                subcompose("plate$at") { Box(Modifier.clip(shape).background(colors.surfaceContainer)) }
                    .first()
                    .measure(androidx.compose.ui.unit.Constraints.fixed(constraints.maxWidth, row.height))
            }
            layout(constraints.maxWidth, totalHeight) {
                var y = 0
                rows.forEachIndexed { at, row ->
                    plates[at].place(0, y)
                    row.place(0, y)
                    y += row.height + gap
                }
            }
        }
        footer?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) }
    }
}

/** A link row's trailing chevron in the Material look, in the scheme's quiet ink, dimmed as Material dims a disabled row. */
@Composable
fun MaterialChevron(modifier: Modifier, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    Icon(
        octoIcon(OctoIcons.Chevron),
        contentDescription = null,
        tint = colors.onSurfaceVariant,
        modifier = modifier.alpha(if (enabled) 1f else DisabledContentAlpha),
    )
}

private const val DisabledContentAlpha = 0.38f

@Composable
fun MaterialIconTile(@DrawableRes icon: Int) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(40.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        Icon(octoIcon(icon), contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun MaterialIconAction(
    @DrawableRes icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    iconSize: Dp,
    tint: Color,
) {
    IconButton(onClick, modifier.size(48.dp).semantics { contentDescription = description }, enabled = enabled) {
        Icon(octoIcon(icon), contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
fun MaterialHeaderButton(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean, loading: Boolean) {
    IconButton(onClick, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = description }, enabled = enabled && !loading) {
        if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

@Composable
fun MaterialTextButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, contentPadding = PaddingValues(start = 12.dp, end = 4.dp)) { Text(text, maxLines = 1) }
}

@Composable
fun MaterialPlayShuffle(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier, enabled: Boolean, loading: Boolean) {
    val active = enabled && !loading
    val playInteraction = remember { MutableInteractionSource() }
    val shuffleInteraction = remember { MutableInteractionSource() }
    val playCorner = rememberExpressiveCorner(playInteraction, active)
    val shuffleCorner = rememberExpressiveCorner(shuffleInteraction, active)
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val tall = Modifier.weight(1f).height(48.dp)
        val sides = PaddingValues(horizontal = 12.dp)
        Button(
            onClick = onPlay,
            modifier = tall,
            enabled = active,
            shape = RoundedCornerShape(playCorner),
            contentPadding = sides,
            interactionSource = playInteraction,
        ) { Face(OctoIcons.Play, app.winters.octo.i18n.OctoStrings.t("action.play"), loading, inkNudge = PlayInkNudge) }
        FilledTonalButton(
            onClick = onShuffle,
            modifier = tall,
            enabled = active,
            shape = RoundedCornerShape(shuffleCorner),
            contentPadding = sides,
            interactionSource = shuffleInteraction,
        ) { Face(OctoIcons.Shuffle, app.winters.octo.i18n.OctoStrings.t("action.shuffle"), loading = false) }
    }
}

@Composable
private fun rememberExpressiveCorner(interaction: MutableInteractionSource, enabled: Boolean): Dp {
    val pressed by interaction.collectIsPressedAsState()
    val calm = motionScale() == MotionScale.Reduced
    val corner by animateDpAsState(
        targetValue = if (pressed && enabled && !calm) 12.dp else 24.dp,
        animationSpec = ExpressivePressSpring,
        label = "material play shuffle corner",
    )
    return corner
}

@Composable
private fun Face(@DrawableRes icon: Int, words: String, loading: Boolean, inkNudge: Dp = 0.dp) {
    Row(Modifier.offset(x = inkNudge), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
        } else {
            Icon(octoIcon(icon), contentDescription = null, modifier = Modifier.size(20.dp))
        }
        val style = MaterialTheme.typography.titleSmall
        Text(words, style = style, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp))
    }
}
