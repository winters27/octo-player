// The set of parts the app is drawn with: Octo's own in one of its themes,
// or Material You in a chosen color, from album art, or from the phone's wallpaper.
package app.winters.octo.theme

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.winters.octo.design.material.MaterialKit
import app.winters.octo.design.material.materialPalette
import app.winters.octo.design.material.materialSchemeForSeed
import app.winters.octo.design.material.materialSurfaceArgb
import app.winters.octo.i18n.OctoStrings

val MATERIAL_LOOK: String get() = OctoStrings.t("theme.material")

enum class AppLook {
    Octo,
    Material;

    companion object {
        // Material You works on every supported Android version via pure-Kotlin
        // OKLCH tonal palettes; only the opt-in Wallpaper source requires Android 12+.
        const val materialOffered: Boolean = true

        @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
        val wallpaperOffered: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        fun named(name: String?, offered: Boolean = materialOffered): AppLook =
            entries.firstOrNull { it.name == name }?.takeIf { it == Octo || offered } ?: Octo
    }
}

fun materialScheme(
    context: Context,
    color: MaterialColorSettings,
    artSeed: Int?,
    dark: Boolean,
): ColorScheme {
    if (color.choice == MaterialColorChoice.Wallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        return if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    return materialSchemeForSeed(resolveMaterialSeedArgb(color, artSeed), dark)
}

fun materialPageColor(
    context: Context,
    color: MaterialColorSettings,
    artSeed: Int?,
    dark: Boolean,
): Int {
    if (color.choice == MaterialColorChoice.Wallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        return (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).surface.toArgb()
    }
    return materialSurfaceArgb(resolveMaterialSeedArgb(color, artSeed), dark)
}

fun materialPreviewPalette(seedArgb: Int, dark: Boolean): ResolvedPalette =
    materialPalette(materialSchemeForSeed(seedArgb, dark), light = !dark)

// Whether the phone itself is currently in dark mode, unaffected by the app's
// own night-mode override when an Octo theme is active.
fun isSystemDark(fallback: Boolean): Boolean {
    val mask = runCatching { Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }.getOrNull() ?: return fallback
    return when (mask) {
        Configuration.UI_MODE_NIGHT_YES -> true
        Configuration.UI_MODE_NIGHT_NO -> false
        else -> fallback
    }
}

@Composable
fun rememberMaterialKit(
    color: MaterialColorSettings,
    artSeed: Int?,
    dark: Boolean,
): MaterialKit {
    if (color.choice == MaterialColorChoice.Wallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        return remember(context, LocalConfiguration.current, dark) {
            MaterialKit(if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context), light = !dark)
        }
    }
    val seed = resolveMaterialSeedArgb(color, artSeed)
    return remember(seed, dark) {
        MaterialKit(materialSchemeForSeed(seed, dark), light = !dark)
    }
}

@Composable
fun rememberWallpaperSwatchColors(dark: Boolean): Pair<Color, Color>? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val context = LocalContext.current
    return remember(context, LocalConfiguration.current, dark) {
        val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        scheme.primary to scheme.tertiary
    }
}
