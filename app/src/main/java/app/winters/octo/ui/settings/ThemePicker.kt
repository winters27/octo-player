package app.winters.octo.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoType
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.AppLook
import app.winters.octo.theme.MATERIAL_LOOK
import app.winters.octo.theme.ResolvedPalette
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.isSystemDark
import app.winters.octo.theme.rememberWallpaperKit
import app.winters.octo.ui.settings.rows.NoteRow
import app.winters.octo.theme.ThemeStore
import app.winters.octo.theme.activeTheme
import app.winters.octo.theme.matchHelp
import app.winters.octo.theme.resolvePalette
import app.winters.octo.ui.settings.rows.RowFrame
import app.winters.octo.ui.settings.rows.SwitchRow

// How many theme cards sit in a row.
private const val CARDS_PER_ROW = 3

private val CardShape = RoundedCornerShape(12.dp)
private val MiniPageHeight = 56.dp

// Appearance's theme card: a small page for each theme, three to a row, the
// one showing ringed in the accent with its name on an accent strip and a
// check, and under them the switch that follows the phone's light and dark.
// `onNameLayout` hears how each name was laid out.
@Composable
fun ThemePicker(
    store: ThemeStore,
    deviceDark: Boolean,
    onNameLayout: (ThemeChoice, TextLayoutResult) -> Unit = { _, _ -> },
    onMaterialNameLayout: (TextLayoutResult) -> Unit = {},
) {
    val settings by store.settings.collectAsState()
    val look by store.look.collectAsState()
    val material = look == AppLook.Material
    val active = activeTheme(settings, deviceDark).takeIf { !material }
    Column {
        RowFrame(SettingsIndex.Theme) {
            Column(Modifier.weight(1f)) {
                Text(SettingsIndex.Theme.title, style = OctoType.body, color = OctoColors.TextPrimary)
                Column(
                    Modifier.fillMaxWidth().padding(top = 12.dp).selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemeChoice.entries.chunked(CARDS_PER_ROW).forEach { row ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { theme ->
                                ThemeCard(
                                    theme = theme,
                                    selected = theme == active,
                                    tag = when {
                                        material || !settings.match -> null
                                        theme == settings.light -> OctoStrings.t("theme.day")
                                        theme == settings.dark -> OctoStrings.t("theme.night")
                                        else -> null
                                    },
                                    onPick = { store.pick(theme, deviceDark) },
                                    onNameLayout = onNameLayout,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                            val offered = AppLook.materialOffered && row.last() == ThemeChoice.entries.last()
                            if (offered) {
                                val previewDark = if (material || settings.match) deviceDark else isSystemDark(fallback = deviceDark)
                                MaterialCard(
                                    selected = material,
                                    onPick = { store.pickLook(AppLook.Material) },
                                    deviceDark = previewDark,
                                    onNameLayout = onMaterialNameLayout,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                            repeat(CARDS_PER_ROW - row.size - (if (offered) 1 else 0)) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
        if (material) NoteRow(OctoStrings.t("theme.material_help")) else SwitchRow(
            SettingsIndex.MatchSystem,
            checked = settings.match,
            onChange = { store.setMatch(it, deviceDark) },
            helper = matchHelp(settings),
        )
    }
}

// A check drawn as a stroke, the way the accent swatches draw theirs.
@Composable
private fun CheckMark(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val check = Path().apply {
            moveTo(size.width * 0.18f, size.height * 0.52f)
            lineTo(size.width * 0.42f, size.height * 0.76f)
            lineTo(size.width * 0.84f, size.height * 0.28f)
        }
        drawPath(check, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private const val MATERIAL_HELP =
    "Colors from your wallpaper, with Android's own buttons, switches and navigation bar. It follows the phone's light and dark. Your Octo accent color and ambient glow stay saved if you switch back."

@Composable
private fun MaterialCard(
    selected: Boolean,
    onPick: () -> Unit,
    deviceDark: Boolean,
    onNameLayout: (TextLayoutResult) -> Unit,
    modifier: Modifier,
) {
    val kit = rememberWallpaperKit(deviceDark) ?: return
    PreviewCard(MATERIAL_LOOK, kit.palette, selected, tag = null, onPick, onNameLayout = onNameLayout, modifier)
}

// One theme: its page in its own colors with a card on it and three dots
// (accent, second and third colors), and its name under.
@Composable
private fun ThemeCard(
    theme: ThemeChoice,
    selected: Boolean,
    tag: String?,
    onPick: () -> Unit,
    onNameLayout: (ThemeChoice, TextLayoutResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = remember(theme) { resolvePalette(theme, AccentChoice.Octo, null, false) }
    PreviewCard(theme.label, palette, selected, tag, onPick, { onNameLayout(theme, it) }, modifier)
}

@Composable
private fun PreviewCard(
    name: String,
    palette: ResolvedPalette,
    selected: Boolean,
    tag: String?,
    onPick: () -> Unit,
    onNameLayout: (TextLayoutResult) -> Unit,
    modifier: Modifier,
) {
    val ring = if (selected) OctoColors.Accent else OctoColors.Edge
    Column(
        modifier
            .clip(CardShape)
            .border(if (selected) 2.dp else 1.dp, ring, CardShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onPick)
            .semantics { contentDescription = name },
    ) {
        Box(Modifier.fillMaxWidth().height(MiniPageHeight).background(Color(palette.page))) {
            Box(
                Modifier
                    .padding(start = 8.dp, end = 8.dp, top = 8.dp)
                    .fillMaxWidth()
                    .height(24.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(palette.card))
                    .border(1.dp, Color(palette.edge), RoundedCornerShape(6.dp)),
            ) {
                if (tag != null) {
                    Text(
                        tag,
                        style = OctoType.caption.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = Color(palette.text),
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
                    )
                }
            }
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(palette.accents.accent, palette.complement, palette.third).forEach { dot ->
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(dot)))
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (selected) OctoColors.Accent else OctoColors.SurfaceRaised)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (selected) CheckMark(OctoColors.OnAccent, Modifier.size(14.dp))
            val labelStyle = OctoType.caption.copy(fontWeight = FontWeight.SemiBold)
            Text(
                name,
                style = labelStyle,
                color = if (selected) OctoColors.OnAccent else OctoColors.TextPrimary,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 5.sp, maxFontSize = OctoType.caption.fontSize, stepSize = 0.5.sp),
                onTextLayout = onNameLayout,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
