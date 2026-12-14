package app.winters.octo.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.LineSlider
import app.winters.octo.design.LocalOctoSurfaces
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoInk
import app.winters.octo.design.OctoType
import app.winters.octo.design.SliderLook
import app.winters.octo.radio.RadioDiscoveryMode
import app.winters.octo.radio.SettingsDiscoveryConflict
import app.winters.octo.radio.clampDiscoveryPercent
import app.winters.octo.radio.discoveryRatioCopy
import app.winters.octo.radio.discoveryRowLook
import app.winters.octo.server.OutsideMusic
import app.winters.octo.radio.snapDiscoveryPercent
import app.winters.octo.ui.settings.rows.RowFrame
import kotlin.math.roundToInt

private val ConflictCardShape = RoundedCornerShape(12.dp)

@Composable
fun DiscoverySliderControl(
    percent: Int,
    libraryOnly: Boolean,
    mode: OutsideMusic,
    onCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
    entry: SettingEntry? = null,
    title: String = entry?.title ?: "Discovery",
    sessionBadge: String? = null,
    conflict: SettingsDiscoveryConflict? = null,
    onApplyNow: (() -> Unit)? = null,
    settled: Any? = null,
) {
    if (entry != null) {
        RowFrame(entry, modifier = modifier) {
            DiscoverySliderBody(
                title = title,
                percent = percent,
                libraryOnly = libraryOnly,
                mode = mode,
                sessionBadge = sessionBadge,
                conflict = conflict,
                onCommit = onCommit,
                onApplyNow = onApplyNow,
                settled = settled,
                modifier = Modifier.weight(1f),
            )
        }
    } else {
        DiscoverySliderBody(
            title = title,
            percent = percent,
            libraryOnly = libraryOnly,
            mode = mode,
            sessionBadge = sessionBadge,
            conflict = conflict,
            onCommit = onCommit,
            onApplyNow = onApplyNow,
            settled = settled,
            modifier = modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DiscoverySliderBody(
    title: String,
    percent: Int,
    libraryOnly: Boolean,
    mode: OutsideMusic,
    sessionBadge: String?,
    conflict: SettingsDiscoveryConflict?,
    onCommit: (Int) -> Unit,
    onApplyNow: (() -> Unit)?,
    settled: Any?,
    modifier: Modifier = Modifier,
) {
    val committed = clampDiscoveryPercent(percent)
    var draftPercent by remember { mutableIntStateOf(committed) }
    val sliderInteraction = remember { MutableInteractionSource() }
    val dragging by sliderInteraction.collectIsDraggedAsState()

    LaunchedEffect(committed, settled) {
        if (!dragging) draftPercent = committed
    }

    val shownPercent = if (libraryOnly) 0 else draftPercent
    val helperText = if (libraryOnly) {
        discoveryRowLook(0, libraryOnly = true, mode = mode, where = "Library settings").helper
    } else {
        discoveryRatioCopy(shownPercent)
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = OctoType.body,
                color = if (libraryOnly) OctoColors.TextMuted else OctoColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (sessionBadge != null) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(OctoColors.AccentTonal, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = sessionBadge,
                        style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                        color = OctoColors.AccentWords,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = "$shownPercent%",
                style = OctoType.bodySmall.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold),
                color = if (libraryOnly) OctoColors.TextMuted else OctoColors.AccentWords,
                maxLines = 1,
            )
        }

        Box(
            Modifier
                .fillMaxWidth()
                .alpha(if (libraryOnly) OctoInk.DisabledAlpha else 1f),
        ) {
            LineSlider(
                fraction = { shownPercent / 100f },
                onSeek = {
                    if (!libraryOnly) {
                        draftPercent = snapDiscoveryPercent((it * 100f).roundToInt())
                    }
                },
                live = true,
                steps = 20,
                look = SliderLook.Jewel,
                fill = OctoColors.Accent,
                valueLabel = if (!libraryOnly) { f -> "${snapDiscoveryPercent((f * 100f).roundToInt())}%" } else null,
                interactionSource = sliderInteraction,
                onRelease = {
                    if (!libraryOnly) onCommit(draftPercent)
                },
                onCancel = { draftPercent = committed },
                enabled = !libraryOnly,
                modifier = Modifier.semantics {
                    contentDescription = title
                    stateDescription = "$shownPercent%"
                },
            )
            if (libraryOnly) {
                Box(
                    Modifier
                        .matchParentSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                }
                            }
                        },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RadioDiscoveryMode.entries.forEach { mode ->
                DiscoveryModePill(
                    label = mode.label,
                    selected = !libraryOnly && shownPercent == mode.percent,
                    enabled = !libraryOnly,
                    onClick = {
                        draftPercent = mode.percent
                        onCommit(mode.percent)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Text(
            text = helperText,
            style = OctoType.caption,
            color = OctoColors.TextMuted,
            minLines = 2,
            maxLines = 3,
        )

        if (conflict != null && !libraryOnly) {
            val light = LocalOctoSurfaces.current.light
            val bannerFill = if (light) OctoColors.BackgroundTertiary else OctoColors.TextPrimary.copy(alpha = 0.06f)
            val bannerEdge = if (light) OctoColors.Edge else OctoColors.TextPrimary.copy(alpha = 0.10f)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ConflictCardShape)
                    .background(bannerFill, ConflictCardShape)
                    .border(1.dp, bannerEdge, ConflictCardShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = conflict.message,
                    style = OctoType.caption,
                    color = OctoColors.TextSecondary,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                )
                if (onApplyNow != null) {
                    AccentButton(
                        text = "Apply now",
                        onClick = onApplyNow,
                        size = ButtonSize.Small,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoveryModePill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val light = LocalOctoSurfaces.current.light
    val fill = when {
        selected && enabled -> OctoColors.Accent
        light -> OctoColors.BackgroundTertiary
        else -> OctoColors.TextPrimary.copy(alpha = 0.08f)
    }
    val edge = when {
        selected && enabled -> Color.Transparent
        light -> OctoColors.Edge.copy(alpha = 0.7f)
        else -> Color.Transparent
    }
    val ink = when {
        selected && enabled -> OctoColors.OnAccent
        !enabled -> OctoColors.TextMuted
        else -> OctoColors.TextSecondary
    }
    Box(
        modifier = modifier
            .heightIn(min = 34.dp)
            .alpha(if (enabled) 1f else OctoInk.DisabledAlpha)
            .clip(CircleShape)
            .background(fill, CircleShape)
            .border(1.dp, edge, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 4.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = OctoType.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = ink,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
