package app.winters.octo.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.LocalOctoSurfaces
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.Spinner
import app.winters.octo.radio.ActiveRadioSession
import app.winters.octo.server.OutsideMusic
import app.winters.octo.radio.clampDiscoveryPercent
import app.winters.octo.radio.effectiveDiscoveryPercent
import app.winters.octo.radio.radioDiscoveryLabel
import app.winters.octo.ui.settings.DiscoverySliderControl

private val NoticeShape = RoundedCornerShape(12.dp)

internal fun radioMixBarLabel(percent: Int): String {
    val clamped = clampDiscoveryPercent(percent)
    val label = radioDiscoveryLabel(clamped)
    val value = if (label.endsWith("%")) label else "$label ($clamped%)"
    return "Radio mix · $value"
}

@Composable
fun RadioMixSheet(
    visible: Boolean,
    session: ActiveRadioSession<TrackEntity>?,
    globalPercent: Int,
    libraryOnly: Boolean,
    mode: OutsideMusic,
    onRetune: (Int) -> Unit,
    onSaveDefault: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(visible, session) {
        if (visible && session == null) onDismiss()
    }
    var lastSession by remember { mutableStateOf(session) }
    if (session != null) lastSession = session

    GlassSheet(visible = visible && session != null, onDismiss = onDismiss) {
        val shown = session ?: lastSession ?: return@GlassSheet
        val effective = effectiveDiscoveryPercent(globalPercent, shown.overridePercent, libraryOnly)
        val overridden = !libraryOnly && shown.overridePercent != null
        val statusText = when {
            libraryOnly -> "Library only"
            overridden -> "This radio: $effective%"
            else -> "Default mix"
        }
        val light = LocalOctoSurfaces.current.light
        val statusFill = if (overridden) {
            OctoColors.AccentTonal
        } else if (light) {
            OctoColors.BackgroundTertiary
        } else {
            OctoColors.TextPrimary.copy(alpha = 0.08f)
        }
        val statusInk = if (overridden) OctoColors.AccentWords else OctoColors.TextSecondary

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Radio mix",
                        style = OctoType.section,
                        color = OctoColors.TextPrimary,
                        maxLines = 1,
                    )
                    if (shown.sourceName.isNotBlank()) {
                        Text(
                            text = shown.sourceName,
                            style = OctoType.caption,
                            color = OctoColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (shown.isRetuning) {
                    Spinner(size = 14.dp, color = OctoColors.TextMuted)
                }
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(statusFill, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = statusText,
                        style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                        color = statusInk,
                        maxLines = 1,
                    )
                }
            }

            DiscoverySliderControl(
                percent = effective,
                libraryOnly = libraryOnly,
                mode = mode,
                onCommit = onRetune,
                title = "Discovery",
                settled = shown.retuneGen to shown.isRetuning,
            )

            shown.shownNotice?.let { notice ->
                val noticeFill = if (light) OctoColors.BackgroundTertiary else OctoColors.TextPrimary.copy(alpha = 0.06f)
                val noticeEdge = if (light) OctoColors.Edge else OctoColors.TextPrimary.copy(alpha = 0.10f)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(NoticeShape)
                        .background(noticeFill, NoticeShape)
                        .border(1.dp, noticeEdge, NoticeShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        painterResource(OctoIcons.Info),
                        contentDescription = null,
                        tint = OctoColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = notice,
                        style = OctoType.caption,
                        color = OctoColors.TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            val canSaveDefault = shown.overridePercent != null && shown.overridePercent != globalPercent && !libraryOnly
            if (canSaveDefault) {
                AccentButton(
                    text = "Save as default",
                    onClick = onSaveDefault,
                    size = ButtonSize.Medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
