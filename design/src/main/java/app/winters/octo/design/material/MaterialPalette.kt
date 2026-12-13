// The phone's Material colors as the palette every Octo surface reads, so a
// screen written against OctoColors takes the wallpaper's colors unchanged.
package app.winters.octo.design.material

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.winters.octo.theme.AccentFamily
import app.winters.octo.theme.OctoAccentArgb
import app.winters.octo.theme.ResolvedPalette
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.alphaArgb
import app.winters.octo.theme.onDarkForm
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.resolvePalette

fun materialPalette(scheme: ColorScheme, light: Boolean): ResolvedPalette {
    val octo = resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)
    val ink = scheme.onSurface.toArgb()
    val quiet = scheme.onSurfaceVariant.toArgb()
    val primary = scheme.primary.toArgb()
    val overArtAccent = if (light) onDarkForm(primary) else primary
    return ResolvedPalette(
        theme = if (light) ThemeChoice.Daylight else ThemeChoice.Octo,
        light = light,
        page = scheme.surface.toArgb(),
        card = scheme.surfaceContainer.toArgb(),
        raised = scheme.surfaceContainer.toArgb(),
        sheet = scheme.surfaceContainerLow.toArgb(),
        edge = scheme.outlineVariant.toArgb(),
        backgroundSecondary = scheme.surfaceContainerLow.toArgb(),
        text = ink,
        secondary = quiet,
        muted = quiet,
        inkPrimary = ink,
        inkSecondary = quiet,
        inkTertiary = alphaArgb(ink, DISABLED),
        inkQuaternary = alphaArgb(ink, PRESSED),
        inkQuinary = alphaArgb(ink, HOVERED),
        ink = ink,
        offTrack = scheme.outline.toArgb(),
        complement = scheme.tertiary.toArgb(),
        third = scheme.secondary.toArgb(),
        glow = emptyList(),
        shadow = 0,
        accents = AccentFamily(
            accent = primary,
            hover = primary,
            tonal = scheme.secondaryContainer.toArgb(),
            selected = scheme.secondaryContainer.toArgb(),
            selectedWords = scheme.onSecondaryContainer.toArgb(),
            menuPress = alphaArgb(ink, PRESSED),
            fill = primary,
            onFill = scheme.onPrimary.toArgb(),
            onAccent = scheme.onPrimary.toArgb(),
            focusRing = scheme.secondary.toArgb(),
            glassAccent = primary,
        ),
        overArt = octo.overArt.copy(accent = overArtAccent, hover = overArtAccent, glassAccent = OctoAccentArgb),
    )
}

private const val DISABLED = 380
private const val PRESSED = 100
private const val HOVERED = 80

internal val ColorScheme.plateResting: Color get() = surfaceContainerHigh
