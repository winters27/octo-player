// The set of parts the app is drawn with: Octo's own in one of its themes,
// or Material's in the phone's wallpaper colors.
package app.winters.octo.theme

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.winters.octo.design.material.MaterialKit
import app.winters.octo.i18n.OctoStrings

val MATERIAL_LOOK: String get() = OctoStrings.t("theme.material")

enum class AppLook {
    Octo,
    Material;

    companion object {
        val materialOffered: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        fun named(name: String?, offered: Boolean = materialOffered): AppLook =
            entries.firstOrNull { it.name == name }?.takeIf { it == Octo || offered } ?: Octo
    }
}

fun wallpaperPageColor(context: Context, dark: Boolean): Int? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    return scheme.surface.toArgb()
}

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
fun rememberWallpaperKit(dark: Boolean): MaterialKit? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val context = LocalContext.current
    return remember(context, LocalConfiguration.current, dark) {
        MaterialKit(if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context), light = !dark)
    }
}
