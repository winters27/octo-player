package app.winters.octo.theme

import app.winters.octo.covers.toLch
import app.winters.octo.i18n.OctoStrings
import java.util.Locale

private const val OPAQUE_MASK = 0xFF shl 24
private const val MIN_MATERIAL_ART_CHROMA = 0.04

// The color source Material You builds its tonal palette from. Defaults to
// Octo's own oceanic seed so switching to Material You never forces the
// phone's wallpaper without asking.
enum class MaterialColorChoice(
    private val labelKey: String,
    val seedArgb: Int?,
) {
    Octo("accent.octo", 0xFF3D7F9E.toInt()),
    Indigo("material.color_indigo", 0xFF4E62D8.toInt()),
    Teal("accent.teal", 0xFF1D8A8A.toInt()),
    Emerald("accent.emerald", 0xFF2E8B57.toInt()),
    Amber("accent.amber", 0xFFC8821A.toInt()),
    Coral("accent.coral", 0xFFD45B47.toInt()),
    Rose("accent.rose", 0xFFC84C7E.toInt()),
    Violet("accent.violet", 0xFF8352C9.toInt()),
    Slate("material.color_slate", 0xFF787878.toInt()),
    FromArt("accent.from_art", null),
    Wallpaper("material.color_wallpaper", null),
    Custom("material.color_custom", null);

    val label: String get() = OctoStrings.t(labelKey)

    companion object {
        val Default: MaterialColorChoice = Octo
        const val DefaultCustomArgb: Int = 0xFF5B76C9.toInt()

        val Fixed: List<MaterialColorChoice> = entries.filter { it.seedArgb != null }

        fun named(name: String?, wallpaperOffered: Boolean = AppLook.wallpaperOffered): MaterialColorChoice =
            entries.firstOrNull { it.name == name }
                ?.takeIf { it != Wallpaper || wallpaperOffered }
                ?: Default

        fun validCustomArgb(argb: Int?): Int =
            if (argb != null) (argb or OPAQUE_MASK) else DefaultCustomArgb
    }
}

data class MaterialColorSettings(
    val choice: MaterialColorChoice = MaterialColorChoice.Default,
    val customArgb: Int = MaterialColorChoice.DefaultCustomArgb,
    val hasCustom: Boolean = false,
)

fun resolveMaterialSeedArgb(settings: MaterialColorSettings, artSeed: Int?): Int = when (settings.choice) {
    MaterialColorChoice.FromArt -> artSeed?.takeIf { toLch(it or OPAQUE_MASK).c >= MIN_MATERIAL_ART_CHROMA }
        ?: MaterialColorChoice.Default.seedArgb!!
    MaterialColorChoice.Custom -> MaterialColorChoice.validCustomArgb(settings.customArgb)
    MaterialColorChoice.Wallpaper -> MaterialColorChoice.Default.seedArgb!!
    else -> settings.choice.seedArgb ?: MaterialColorChoice.Default.seedArgb!!
}

fun formatHexColor(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

// Parses 3-digit (#RGB), 6-digit (#RRGGBB), or 8-digit (#AARRGGBB / 0xAARRGGBB)
// hex strings after stripping surrounding whitespace, returning opaque ARGB.
fun parseHexColor(input: String): Int? {
    val clean = input.trim()
        .removePrefix("#")
        .removePrefix("0x")
        .removePrefix("0X")
    if (!clean.all(::isHexDigit)) return null
    val rgbHex = when (clean.length) {
        3 -> buildString(6) {
            for (ch in clean) {
                append(ch)
                append(ch)
            }
        }
        6 -> clean
        8 -> clean.substring(2)
        else -> return null
    }
    val rgb = rgbHex.toIntOrNull(16) ?: return null
    return rgb or OPAQUE_MASK
}

fun materialColorSummaryName(settings: MaterialColorSettings): String = when (settings.choice) {
    MaterialColorChoice.Custom -> formatHexColor(settings.customArgb)
    else -> settings.choice.label
}

fun materialColorHelp(settings: MaterialColorSettings): String = when (settings.choice) {
    MaterialColorChoice.Octo -> OctoStrings.t("material.help_octo")
    MaterialColorChoice.Slate -> OctoStrings.t("material.help_monochrome")
    MaterialColorChoice.FromArt -> OctoStrings.t("material.help_from_art")
    MaterialColorChoice.Wallpaper -> OctoStrings.t("material.help_wallpaper")
    MaterialColorChoice.Custom -> OctoStrings.t("material.help_custom", "hex" to formatHexColor(settings.customArgb))
    else -> OctoStrings.t("material.help_fixed", "color" to settings.choice.label)
}
