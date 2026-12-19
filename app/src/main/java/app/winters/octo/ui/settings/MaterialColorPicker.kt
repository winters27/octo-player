package app.winters.octo.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.winters.octo.covers.lchToArgb
import app.winters.octo.covers.toLch
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassInput
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.MonoFontFamily
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.material.MATERIAL_MAX_PRIMARY_CHROMA
import app.winters.octo.design.material.MATERIAL_MONO_CHROMA_CUTOFF
import app.winters.octo.design.material.materialSwatchPrimary
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.theme.AppLook
import app.winters.octo.theme.LocalMaterialArtSeed
import app.winters.octo.theme.MaterialColorChoice
import app.winters.octo.theme.MaterialColorSettings
import app.winters.octo.theme.ResolvedPalette
import app.winters.octo.theme.ThemeStore
import app.winters.octo.theme.formatHexColor
import app.winters.octo.theme.materialColorHelp
import app.winters.octo.theme.materialPreviewPalette
import app.winters.octo.theme.parseHexColor
import app.winters.octo.theme.rememberWallpaperSwatchColors
import app.winters.octo.theme.resolveMaterialSeedArgb
import app.winters.octo.ui.settings.rows.RowChevron
import app.winters.octo.ui.settings.rows.RowFrame
import kotlin.math.roundToInt

private const val CUSTOM_SEED_LIGHTNESS = 0.62
private const val TRACK_HUE_LIGHTNESS = 0.68
private const val DEFAULT_HUE = 225f
private const val AUTO_LIFT_VIBRANCE = 0.65f
private const val MAX_HEX_INPUT = 10
private const val LARGE_FONT_SCALE = 1.3f

private sealed interface ChipDot {
    data class Spectrum(val colors: List<Color>) : ChipDot
    data class Split(val first: Color, val second: Color) : ChipDot
}

// Emits Material You's two Appearance rows as direct children of SettingsGroup
// so MaterialGroup draws separate Material 3 Expressive segmented plates.
@Composable
fun MaterialColorRows(
    store: ThemeStore,
    deviceDark: Boolean,
    onOpenCustom: () -> Unit,
) {
    val materialColor by store.materialColor.collectAsState()
    val strings = LocalOctoStrings.current
    val wallpaperColors = rememberWallpaperSwatchColors(deviceDark)
    val chromaticSpectrum = remember(deviceDark) {
        MaterialColorChoice.Fixed
            .filter { it != MaterialColorChoice.Slate }
            .map { materialSwatchPrimary(it.seedArgb!!, deviceDark) }
    }
    val largeFont = LocalDensity.current.fontScale > LARGE_FONT_SCALE

    RowFrame(SettingsIndex.MaterialColor) {
        Column(Modifier.weight(1f)) {
            Text(SettingsIndex.MaterialColor.title, style = OctoType.body, color = OctoColors.TextPrimary)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                val columns = ((maxWidth + 4.dp) / 56.dp).toInt().coerceIn(4, 5)
                Column(
                    Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    MaterialColorChoice.Fixed.chunked(columns).forEach { row ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            row.forEach { choice ->
                                MaterialSwatchCircle(
                                    label = choice.label,
                                    color = materialSwatchPrimary(choice.seedArgb!!, deviceDark),
                                    selected = materialColor.choice == choice,
                                    onClick = { store.pickMaterialColor(choice) },
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.size(48.dp)) }
                        }
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 10.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DynamicSourceChip(
                    label = MaterialColorChoice.FromArt.label,
                    dot = ChipDot.Spectrum(chromaticSpectrum),
                    selected = materialColor.choice == MaterialColorChoice.FromArt,
                    onClick = { store.pickMaterialColor(MaterialColorChoice.FromArt) },
                )
                if (AppLook.wallpaperOffered && wallpaperColors != null) {
                    DynamicSourceChip(
                        label = MaterialColorChoice.Wallpaper.label,
                        dot = ChipDot.Split(wallpaperColors.first, wallpaperColors.second),
                        selected = materialColor.choice == MaterialColorChoice.Wallpaper,
                        onClick = { store.pickMaterialColor(MaterialColorChoice.Wallpaper) },
                    )
                }
            }
            Text(
                materialColorHelp(materialColor),
                style = OctoType.caption,
                color = OctoColors.TextMuted,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }

    val isCustom = materialColor.choice == MaterialColorChoice.Custom
    val customHex = formatHexColor(materialColor.customArgb)
    val customDotColor = remember(materialColor.customArgb, deviceDark) {
        materialSwatchPrimary(materialColor.customArgb, deviceDark)
    }
    RowFrame(
        SettingsIndex.MaterialCustomColor,
        Modifier.clickable(role = Role.Button, onClick = onOpenCustom),
    ) {
        Column(Modifier.weight(1f)) {
            Text(SettingsIndex.MaterialCustomColor.title, style = OctoType.body, color = OctoColors.TextPrimary)
            val helper = when {
                isCustom && largeFont -> "$customHex · ${strings["material.custom_active_helper"]}"
                isCustom -> strings["material.custom_active_helper"]
                else -> strings["material.custom_helper"]
            }
            Text(
                helper,
                style = OctoType.caption,
                color = OctoColors.TextMuted,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isCustom && !largeFont) {
                Text(
                    customHex,
                    style = OctoType.caption.copy(fontFamily = MonoFontFamily),
                    color = OctoColors.TextSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (materialColor.hasCustom) {
                CustomColorDot(color = customDotColor, selected = isCustom)
            } else {
                Icon(
                    painter = painterResource(OctoIcons.Appearance),
                    contentDescription = null,
                    tint = OctoColors.TextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            RowChevron(size = 18.dp)
        }
    }
}

@Composable
private fun MaterialSwatchCircle(
    label: String,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val ink = OctoColors.OnAccent
    val ring = OctoColors.TextPrimary
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pointerHoverIcon(PointerIcon.Hand)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(42.dp)) {
            val radius = size.minDimension / 2f
            if (selected) drawCircle(ring, radius = radius - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
            val inner = radius - 5.dp.toPx()
            drawCircle(color, radius = inner)
            if (selected) drawSwatchCheck(center, inner, ink)
        }
    }
}

@Composable
private fun DynamicSourceChip(
    label: String,
    dot: ChipDot,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container = if (selected) OctoColors.Accent else OctoColors.SurfaceRaised
    val content = if (selected) OctoColors.OnAccent else OctoColors.TextPrimary
    val border = if (selected) OctoColors.Accent else OctoColors.Edge
    val dotRing = if (selected) OctoColors.OnAccent else OctoColors.Edge
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .background(container)
            .border(1.dp, border, CircleShape)
            .pointerHoverIcon(PointerIcon.Hand)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(Modifier.size(18.dp)) {
            val radius = size.minDimension / 2f
            val inner = radius - 1.dp.toPx()
            val topLeft = Offset(center.x - inner, center.y - inner)
            val diameter = Size(inner * 2f, inner * 2f)
            when (dot) {
                is ChipDot.Spectrum -> if (dot.colors.isNotEmpty()) {
                    drawCircle(Brush.sweepGradient(dot.colors + dot.colors.first(), center), radius = inner)
                }
                is ChipDot.Split -> {
                    drawArc(dot.first, startAngle = 135f, sweepAngle = 180f, useCenter = true, topLeft = topLeft, size = diameter)
                    drawArc(dot.second, startAngle = 315f, sweepAngle = 180f, useCenter = true, topLeft = topLeft, size = diameter)
                }
            }
            drawCircle(dotRing, radius = inner, style = Stroke(1.25.dp.toPx()))
        }
        Text(
            label,
            style = OctoType.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CustomColorDot(color: Color, selected: Boolean) {
    val ink = OctoColors.OnAccent
    val ring = OctoColors.TextPrimary
    val edge = OctoColors.Edge
    Canvas(Modifier.size(28.dp)) {
        val radius = size.minDimension / 2f
        if (selected) {
            drawCircle(ring, radius = radius - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
            val inner = radius - 4.dp.toPx()
            drawCircle(color, radius = inner)
            drawSwatchCheck(center, inner, ink)
        } else {
            val inner = radius - 2.dp.toPx()
            drawCircle(color, radius = inner)
            drawCircle(edge, radius = inner, style = Stroke(1.dp.toPx()))
        }
    }
}

private fun DrawScope.drawSwatchCheck(center: Offset, inner: Float, ink: Color) {
    val s = inner * 0.9f
    val stroke = (inner * 0.16f).coerceIn(1.75.dp.toPx(), 2.5.dp.toPx())
    val check = Path().apply {
        moveTo(center.x - s * 0.47f, center.y + s * 0.02f)
        lineTo(center.x - s * 0.14f, center.y + s * 0.34f)
        lineTo(center.x + s * 0.46f, center.y - s * 0.30f)
    }
    drawPath(check, ink, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun MaterialCustomColorSheet(
    visible: Boolean,
    session: Int,
    current: MaterialColorSettings,
    deviceDark: Boolean,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalOctoStrings.current
    val artSeed = LocalMaterialArtSeed.current
    val wallpaperColors = rememberWallpaperSwatchColors(deviceDark)
    val initialArgb = when {
        current.hasCustom -> current.customArgb
        current.choice == MaterialColorChoice.Wallpaper -> wallpaperColors?.first?.toArgb() ?: MaterialColorChoice.Default.seedArgb!!
        else -> resolveMaterialSeedArgb(current, artSeed)
    }
    val initialLch = remember(session, initialArgb) { toLch(initialArgb) }

    var hue by rememberSaveable(session) {
        mutableFloatStateOf(if (initialLch.c < MATERIAL_MONO_CHROMA_CUTOFF) DEFAULT_HUE else initialLch.h.toFloat().coerceIn(0f, 360f))
    }
    var vibrance by rememberSaveable(session) {
        mutableFloatStateOf((initialLch.c / MATERIAL_MAX_PRIMARY_CHROMA).toFloat().coerceIn(0f, 1f))
    }
    var draftArgb by rememberSaveable(session) { mutableIntStateOf(initialArgb) }
    var hexText by rememberSaveable(session) { mutableStateOf(formatHexColor(initialArgb)) }
    var hexValid by rememberSaveable(session) { mutableStateOf(true) }

    fun applySliders(nextHue: Float, nextVibrance: Float) {
        val h = nextHue.coerceIn(0f, 360f)
        val v = nextVibrance.coerceIn(0f, 1f)
        hue = h
        vibrance = v
        val rawChroma = v * MATERIAL_MAX_PRIMARY_CHROMA
        val effectiveChroma = if (rawChroma < MATERIAL_MONO_CHROMA_CUTOFF) 0.0 else rawChroma
        val argb = lchToArgb(CUSTOM_SEED_LIGHTNESS, effectiveChroma, h.toDouble())
        draftArgb = argb
        hexText = formatHexColor(argb)
        hexValid = true
    }

    val preview = remember(draftArgb, deviceDark) { materialPreviewPalette(draftArgb, deviceDark) }
    val seedDotColor = Color(draftArgb)
    val hueStops = remember {
        (0..12).map { step -> Color(lchToArgb(TRACK_HUE_LIGHTNESS, MATERIAL_MAX_PRIMARY_CHROMA, step * 30.0)) }
    }
    val vibranceStops = remember(hue) {
        (0..6).map { step ->
            val chroma = (step / 6.0) * MATERIAL_MAX_PRIMARY_CHROMA
            Color(lchToArgb(CUSTOM_SEED_LIGHTNESS, chroma, hue.toDouble()))
        }
    }
    val hueThumbColor = remember(hue) {
        Color(lchToArgb(TRACK_HUE_LIGHTNESS, MATERIAL_MAX_PRIMARY_CHROMA, hue.toDouble()))
    }
    val vibranceThumbColor = remember(hue, vibrance) {
        val rawChroma = vibrance * MATERIAL_MAX_PRIMARY_CHROMA
        val effectiveChroma = if (rawChroma < MATERIAL_MONO_CHROMA_CUTOFF) 0.0 else rawChroma
        Color(lchToArgb(CUSTOM_SEED_LIGHTNESS, effectiveChroma, hue.toDouble()))
    }
    val focus = LocalFocusManager.current
    val largeFont = LocalDensity.current.fontScale > LARGE_FONT_SCALE

    GlassSheet(visible = visible, onDismiss = onDismiss, tall = true, scrolls = false) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (largeFont) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            strings["material.custom_title"],
                            style = OctoType.headline,
                            color = OctoColors.TextPrimary,
                            maxLines = 2,
                        )
                        HexBadgePill(seedDotColor, formatHexColor(draftArgb))
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            strings["material.custom_title"],
                            style = OctoType.headline,
                            color = OctoColors.TextPrimary,
                            maxLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                        HexBadgePill(seedDotColor, formatHexColor(draftArgb))
                    }
                }

                MaterialLivePreviewCard(preview)

                Column {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            strings["material.hue"],
                            style = OctoType.bodySmall,
                            color = OctoColors.TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${hue.roundToInt()}°",
                            style = OctoType.caption.copy(fontFamily = MonoFontFamily),
                            color = OctoColors.TextSecondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    ColorTrackBar(
                        fraction = hue / 360f,
                        stops = hueStops,
                        thumbColor = hueThumbColor,
                        innerRingColor = Color(preview.page),
                        label = strings["material.hue"],
                        valueText = "${hue.roundToInt()}°",
                        onFractionChange = { f ->
                            val nextVibrance = if (vibrance * MATERIAL_MAX_PRIMARY_CHROMA < MATERIAL_MONO_CHROMA_CUTOFF) {
                                AUTO_LIFT_VIBRANCE
                            } else {
                                vibrance
                            }
                            applySliders(f * 360f, nextVibrance)
                        },
                    )
                }

                Column {
                    val isMono = vibrance * MATERIAL_MAX_PRIMARY_CHROMA < MATERIAL_MONO_CHROMA_CUTOFF
                    val vibranceReadout = if (isMono) strings["material.color_slate"] else "${(vibrance * 100f).roundToInt()}%"
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            strings["material.vibrance"],
                            style = OctoType.bodySmall,
                            color = OctoColors.TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            vibranceReadout,
                            style = OctoType.caption.copy(fontFamily = if (isMono) null else MonoFontFamily),
                            color = OctoColors.TextSecondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    ColorTrackBar(
                        fraction = vibrance,
                        stops = vibranceStops,
                        thumbColor = vibranceThumbColor,
                        innerRingColor = Color(preview.page),
                        label = strings["material.vibrance"],
                        valueText = vibranceReadout,
                        onFractionChange = { f -> applySliders(hue, f) },
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            strings["material.hex_label"],
                            style = OctoType.bodySmall,
                            color = OctoColors.TextPrimary,
                        )
                        if (!hexValid) {
                            Text(
                                strings["material.hex_invalid"],
                                style = OctoType.caption,
                                color = OctoColors.Error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    GlassInput(
                        value = hexText,
                        onValueChange = { raw ->
                            val next = raw.filterNot(Char::isWhitespace).take(MAX_HEX_INPUT)
                            hexText = next
                            val parsed = parseHexColor(next)
                            if (parsed != null) {
                                draftArgb = parsed
                                hexValid = true
                                val lch = toLch(parsed)
                                vibrance = (lch.c / MATERIAL_MAX_PRIMARY_CHROMA).toFloat().coerceIn(0f, 1f)
                                if (lch.c >= MATERIAL_MONO_CHROMA_CUTOFF) {
                                    hue = lch.h.toFloat().coerceIn(0f, 360f)
                                }
                            } else {
                                hexValid = false
                            }
                        },
                        placeholder = formatHexColor(MaterialColorChoice.DefaultCustomArgb),
                        well = true,
                        fontFamily = MonoFontFamily,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { focus.clearFocus() },
                        ),
                        leading = {
                            Box(
                                Modifier
                                    .padding(end = 10.dp)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(seedDotColor)
                                    .border(1.dp, OctoColors.Edge, CircleShape),
                            )
                        },
                        trailing = if (hexText.isNotEmpty()) {
                            {
                                Box(
                                    Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            hexText = ""
                                            hexValid = false
                                        }
                                        .semantics { contentDescription = strings["material.hex_clear"] },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(OctoIcons.Close),
                                        contentDescription = null,
                                        tint = OctoColors.TextMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlazeButton(
                    text = strings["family.common.cancel"],
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    size = ButtonSize.Medium,
                )
                AccentButton(
                    text = strings["material.use_color"],
                    onClick = {
                        if (hexValid) {
                            onPick(draftArgb)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = hexValid,
                    size = ButtonSize.Medium,
                )
            }
        }
    }
}

@Composable
private fun HexBadgePill(dotColor: Color, hex: String) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(OctoColors.SurfaceRaised)
            .border(1.dp, OctoColors.Edge, CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(dotColor)
                .border(0.75.dp, OctoColors.Edge, CircleShape),
        )
        Text(
            hex,
            style = OctoType.caption.copy(fontFamily = MonoFontFamily, fontWeight = FontWeight.Medium),
            color = OctoColors.TextPrimary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun MaterialLivePreviewCard(palette: ResolvedPalette) {
    val strings = LocalOctoStrings.current
    val outerShape = RoundedCornerShape(22.dp)
    val cardShape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(Color(palette.page))
            .border(1.dp, Color(palette.edge), outerShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(Color(palette.card))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(palette.accents.selected)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(OctoIcons.Songs),
                    contentDescription = null,
                    tint = Color(palette.accents.selectedWords),
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    strings["material.preview_track"],
                    style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color(palette.text),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    strings["material.preview_artist"],
                    style = OctoType.caption,
                    color = Color(palette.secondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(palette.accents.fill)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(OctoIcons.Play),
                    contentDescription = null,
                    tint = Color(palette.accents.onFill),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(Color(palette.accents.selected))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    strings["material.preview_selected"],
                    style = OctoType.caption.copy(fontWeight = FontWeight.Medium),
                    color = Color(palette.accents.selectedWords),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                strings["material.preview_accent"],
                style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = Color(palette.accents.accent),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ColorTrackBar(
    fraction: Float,
    stops: List<Color>,
    thumbColor: Color,
    innerRingColor: Color,
    label: String,
    valueText: String,
    onFractionChange: (Float) -> Unit,
) {
    val outerRingColor = OctoColors.TextPrimary
    val edgeColor = OctoColors.Edge
    val focusRingColor = OctoColors.Accent
    val clamped = fraction.coerceIn(0f, 1f)
    val currentOnChange by rememberUpdatedState(onFractionChange)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()

    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .focusable(interactionSource = interaction)
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val next = when (event.key) {
                    Key.DirectionLeft, Key.DirectionDown -> (clamped - 0.05f).coerceIn(0f, 1f)
                    Key.DirectionRight, Key.DirectionUp -> (clamped + 0.05f).coerceIn(0f, 1f)
                    Key.PageDown -> (clamped - 0.2f).coerceIn(0f, 1f)
                    Key.PageUp -> (clamped + 0.2f).coerceIn(0f, 1f)
                    Key.MoveHome -> 0f
                    Key.MoveEnd -> 1f
                    else -> return@onKeyEvent false
                }
                currentOnChange(next)
                true
            }
            .semantics {
                contentDescription = label
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
                setProgress { target ->
                    currentOnChange(target.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pad = 14.dp.toPx()
                    val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                    fun fractionFor(x: Float) = ((x - pad) / usable).coerceIn(0f, 1f)
                    currentOnChange(fractionFor(down.position.x))
                    horizontalDrag(down.id) { change ->
                        change.consume()
                        currentOnChange(fractionFor(change.position.x))
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(32.dp)) {
            val pad = 14.dp.toPx()
            val trackHeight = 20.dp.toPx()
            val trackTop = (size.height - trackHeight) / 2f
            val usable = (size.width - pad * 2f).coerceAtLeast(1f)
            val radius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
            if (stops.size >= 2) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(stops, startX = pad, endX = pad + usable),
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width, trackHeight),
                    cornerRadius = radius,
                )
            }
            drawRoundRect(
                color = if (focused) focusRingColor else edgeColor,
                topLeft = Offset(0f, trackTop),
                size = Size(size.width, trackHeight),
                cornerRadius = radius,
                style = Stroke(if (focused) 2.dp.toPx() else 1.dp.toPx()),
            )
            val thumbCenter = Offset(pad + usable * clamped, size.height / 2f)
            val thumbRadius = 12.dp.toPx()
            drawCircle(outerRingColor, radius = thumbRadius + 2.dp.toPx(), center = thumbCenter)
            drawCircle(innerRingColor, radius = thumbRadius, center = thumbCenter)
            drawCircle(thumbColor, radius = thumbRadius - 2.dp.toPx(), center = thumbCenter)
        }
    }
}
