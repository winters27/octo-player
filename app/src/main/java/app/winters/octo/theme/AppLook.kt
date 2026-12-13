// The set of parts the app is drawn with: Octo's own in one of its themes,
// or Material's in the phone's wallpaper colors.
package app.winters.octo.theme

import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.winters.octo.design.material.MaterialKit

const val MATERIAL_LOOK = "Material You"

enum class AppLook {
    Octo,
    Material;

    companion object {
        val materialOffered: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        fun named(name: String?): AppLook = entries.firstOrNull { it.name == name }?.takeIf { it == Octo || materialOffered } ?: Octo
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
