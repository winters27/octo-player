package app.winters.octo.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.design.Glaze
import app.winters.octo.design.GlazeLight
import app.winters.octo.design.LocalLookKit
import app.winters.octo.design.OctoColors
import app.winters.octo.ui.material.MaterialIconAction
import app.winters.octo.ui.material.MaterialPlayShuffle
import app.winters.octo.design.OctoDuration
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.i18n.OctoStrings

// How tall Play and Shuffle's capsules are drawn, and the touch target
// around each, which is never under 48dp.
private val CapsuleHeight = 46.dp
private val TouchSize = 48.dp

// How far a capsule gives under the finger. Less than the player's round
// buttons, since a capsule this wide would travel too far at their scale.
private const val PressScale = 0.96f

// The part of a page's header that plays what the page holds: a quiet line
// with what it holds on the left (`details`, or `lead` for a lesser action)
// and any quieter controls on the right (`extras`, like the heart), then
// Play and Shuffle across the width under it. Every page that plays a whole
// list uses it, so they all look and behave alike.
@Composable
fun PlayRow(
    details: String?,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
    playable: Boolean = true,
    enabled: Boolean = true,
    loading: Boolean = false,
    lead: @Composable () -> Unit = {},
    extras: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f)) {
                details?.let {
                    Text(it, style = OctoType.caption, color = OctoColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                lead()
            }
            extras()
        }
        if (playable) PlayShuffle(onPlay, onShuffle, Modifier.padding(top = 10.dp), enabled = enabled, loading = loading)
    }
}

// Play and Shuffle as two glass capsules of equal width, side by side
// across the header, the same glaze as the bar. Play catches a little more
// light than Shuffle, so it reads as the one to reach for first, without a
// solid fill taking the colour from the cover and the page's glow.
@Composable
fun PlayShuffle(
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    if (LocalLookKit.current != null) {
        MaterialPlayShuffle(onPlay, onShuffle, modifier, enabled, loading)
        return
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PlayCapsule(OctoIcons.Play, OctoStrings.t("action.play"), onPlay, lit = true, enabled = enabled && !loading, loading = loading, modifier = Modifier.weight(1f), inkNudge = PlayInkNudge)
        PlayCapsule(OctoIcons.Shuffle, OctoStrings.t("action.shuffle"), onShuffle, lit = false, enabled = enabled && !loading, modifier = Modifier.weight(1f))
    }
}

// The play triangle fills less of its box than the shuffle arrows fill
// theirs, so Play's icon and word sit this far left to look centered.
private val PlayInkNudge = (-2).dp

// The room kept at each end of a capsule, the icon's box and the gap
// between the icon and the word, plus compact measurements that keep the
// icon visible alongside longer localized words like "Перемешать".
private val CapsuleEnd = 12.dp
private val CapsuleIcon = 22.dp
private val CapsuleIconGap = 8.dp
private val CompactCapsuleEnd = 10.dp
private val CompactCapsuleIcon = 18.dp
private val CompactCapsuleGap = 6.dp
private val MinCapsuleFontSize = 12.sp

// One glass capsule with a white icon and word. A lit one wears the glaze
// as a control under the finger does; any capsule does while pressed, and
// gives a little, as the player's buttons do. A spinner takes the icon's
// place while the songs are gathered, keeping the word where it is. When
// the word and icon do not fit (a narrow phone, large text), the icon goes
// first, then the word is set just small enough to fit on one line.
@Composable
private fun PlayCapsule(
    @DrawableRes icon: Int,
    text: String,
    onClick: () -> Unit,
    lit: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    inkNudge: Dp = 0.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) PressScale else 1f, spring(0.45f, 600f), label = "press")
    Box(
        modifier
            .height(TouchSize)
            .alpha(if (enabled || loading) 1f else 0.4f)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = text },
        contentAlignment = Alignment.Center,
    ) {
        Glaze(
            Modifier
                .fillMaxWidth()
                .height(CapsuleHeight)
                .graphicsLayer {
                    scaleX = press
                    scaleY = press
                },
            light = if (lit || pressed) GlazeLight.Lifted else GlazeLight.Rest,
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                val word = remember(text, measurer, density) { measurer.measure(text, OctoType.body, maxLines = 1, softWrap = false).size.width }
                val fullRoom = with(density) { maxWidth.roundToPx() - (CapsuleEnd * 2).roundToPx() }
                val fullIconSpace = with(density) { (CapsuleIcon + CapsuleIconGap).roundToPx() }
                val fitsFull = fullIconSpace + word <= fullRoom
                val iconSize = if (fitsFull) CapsuleIcon else CompactCapsuleIcon
                val gapSize = if (fitsFull) CapsuleIconGap else CompactCapsuleGap
                val compactRoom = with(density) { maxWidth.roundToPx() - (CompactCapsuleEnd * 2).roundToPx() }
                val compactIconSpace = with(density) { (CompactCapsuleIcon + CompactCapsuleGap).roundToPx() }
                val wordRoom = (if (fitsFull) fullRoom - fullIconSpace else compactRoom - compactIconSpace).coerceAtLeast(1)
                val baseFontSp = OctoType.body.fontSize.value
                val minScale = (MinCapsuleFontSize.value / baseFontSp).coerceAtMost(1f)
                val scale = if (fitsFull || word <= wordRoom || word == 0) 1f else (wordRoom.toFloat() / word).coerceIn(minScale, 1f)
                val style = if (scale < 1f) OctoType.body.copy(fontSize = (baseFontSp * scale).sp) else OctoType.body
                Row(
                    Modifier.offset(x = inkNudge),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gapSize),
                ) {
                    Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                        if (loading) {
                            CircularProgressIndicator(color = OctoColors.TextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Icon(painterResource(icon), contentDescription = null, tint = OctoColors.TextPrimary, modifier = Modifier.size(iconSize))
                        }
                    }
                    Text(text, style = style, color = OctoColors.TextPrimary, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// A round glass button the sort capsule's height, inside a 48dp touch
// target, like Search beside the sort. `lit` while what it
// opens is open. A new `icon` fades in over the old one, so Search turning
// into Close reads as the same button changing.
@Composable
fun GlassIconButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    lit: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) SmallPressScale else 1f, spring(0.45f, 600f), label = "glass button press")
    Box(
        modifier
            .size(TouchSize)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Glaze(
            Modifier
                .size(GlassButtonHeight)
                .graphicsLayer {
                    scaleX = press
                    scaleY = press
                },
            light = if (lit || pressed) GlazeLight.Lifted else GlazeLight.Rest,
        ) {
            Crossfade(icon, animationSpec = tween(OctoDuration.Swap), label = "glass button icon") { shown ->
                Icon(painterResource(shown), contentDescription = null, tint = OctoColors.TextPrimary, modifier = Modifier.size(17.dp))
            }
        }
    }
}

// The sort capsule's height (Sorting.kt), shared by the small glass buttons.
private val GlassButtonHeight = 34.dp

// Small glass gives as much as the sort capsule does.
private const val SmallPressScale = 0.94f

// A lesser action beside Play and Shuffle, like More: a plain white icon
// with no glass, a step quieter than the capsules, at the heart's tint.
@Composable
fun QuietIconAction(
    @DrawableRes icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconSize: Dp = 22.dp,
    tint: Color = OctoColors.TextPrimary.copy(alpha = QuietIconAlpha),
) {
    if (LocalLookKit.current != null) {
        MaterialIconAction(icon, description, onClick, modifier, enabled, iconSize, tint)
        return
    }
    Box(
        modifier
            .size(TouchSize)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(octoIcon(icon), contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

// How strongly a quiet icon and the album heart at rest are drawn: one
// level for every lesser action beside Play and Shuffle.
const val QuietIconAlpha = 0.7f

// A lesser action under or beside the Play line, like "Download album": a
// small icon and a word in the quiet accent, with no border and no fill.
// With `checked` it is a switch, in white while on.
@Composable
fun QuietAction(
    @DrawableRes icon: Int,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    checked: Boolean? = null,
) {
    val press = if (checked == null) {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    } else {
        Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = { onClick() })
    }
    val tint = if (checked == true) OctoColors.TextPrimary else OctoColors.TextSecondary
    Row(
        modifier
            .clip(CircleShape)
            .then(press)
            .alpha(if (enabled) 1f else 0.6f)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(text, style = OctoType.label, color = tint, maxLines = 1)
    }
}

// Spaces a line of quiet actions so their words line up with the page's
// 20dp edge, since each carries 10dp of its own padding.
@Composable
fun QuietActions(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}
