package app.winters.octo.theme

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

// The accent inputs the last run drew with, kept so the first frame of the
// next run draws the right accent before the player's settings load: the
// accent chosen, the cover's color it grew from (null with none), and
// whether the glass took it. Never a source; the player's settings win as
// soon as they load.
data class AccentSeen(
    val choice: AccentChoice = AccentChoice.Octo,
    val art: Int? = null,
    val glass: Boolean = false,
)

// The theme, its two Match slots, Match itself, the look, and Material You's
// color choice, kept in a file of their own that is read synchronously, so the
// very first frame is drawn in the right theme.
@Singleton
class ThemeStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private var writing = false
    private val state = MutableStateFlow(readSettings())
    private val lookState = MutableStateFlow(AppLook.named(prefs.getString(LOOK, null)))
    private val materialColorState = MutableStateFlow(readMaterialColor())

    // Held in a field: the preferences keep only a weak reference to it.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (writing) return@OnSharedPreferenceChangeListener
        when (key) {
            null -> {
                state.value = readSettings()
                lookState.value = AppLook.named(prefs.getString(LOOK, null))
                materialColorState.value = readMaterialColor()
            }
            THEME, THEME_LIGHT, THEME_DARK, THEME_MATCH -> state.value = readSettings()
            LOOK -> lookState.value = AppLook.named(prefs.getString(LOOK, null))
            MATERIAL_COLOR, MATERIAL_CUSTOM_ARGB -> materialColorState.value = readMaterialColor()
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    val settings: StateFlow<ThemeSettings> = state.asStateFlow()
    val look: StateFlow<AppLook> = lookState.asStateFlow()
    val materialColor: StateFlow<MaterialColorSettings> = materialColorState.asStateFlow()

    fun pickLook(look: AppLook, offered: Boolean = AppLook.materialOffered) {
        val clean = if (look == AppLook.Material && !offered) AppLook.Octo else look
        edit { putString(LOOK, clean.name) }
        lookState.value = clean
    }

    fun pickMaterialColor(
        choice: MaterialColorChoice,
        wallpaperOffered: Boolean = AppLook.wallpaperOffered,
    ) {
        val cleanChoice = if (choice == MaterialColorChoice.Wallpaper && !wallpaperOffered) {
            MaterialColorChoice.Default
        } else {
            choice
        }
        val next = materialColorState.value.copy(choice = cleanChoice)
        writeMaterialColor(next, wallpaperOffered)
    }

    fun pickMaterialCustom(argb: Int) {
        val next = MaterialColorSettings(
            choice = MaterialColorChoice.Custom,
            customArgb = MaterialColorChoice.validCustomArgb(argb),
            hasCustom = true,
        )
        writeMaterialColor(next)
    }

    fun writeMaterialColor(
        next: MaterialColorSettings,
        wallpaperOffered: Boolean = AppLook.wallpaperOffered,
    ) {
        val cleanChoice = if (next.choice == MaterialColorChoice.Wallpaper && !wallpaperOffered) {
            MaterialColorChoice.Default
        } else {
            next.choice
        }
        val keepCustom = next.hasCustom || cleanChoice == MaterialColorChoice.Custom
        val cleanArgb = MaterialColorChoice.validCustomArgb(next.customArgb)
        val clean = MaterialColorSettings(
            choice = cleanChoice,
            customArgb = cleanArgb,
            hasCustom = keepCustom,
        )
        edit {
            putString(MATERIAL_COLOR, clean.choice.name)
            if (keepCustom) putInt(MATERIAL_CUSTOM_ARGB, clean.customArgb) else remove(MATERIAL_CUSTOM_ARGB)
        }
        materialColorState.value = clean
    }

    // The four values at once, so nothing ever sees them disagree.
    fun write(next: ThemeSettings) {
        edit {
            putString(THEME, next.theme.name)
            putString(THEME_LIGHT, next.light.name)
            putString(THEME_DARK, next.dark.name)
            putBoolean(THEME_MATCH, next.match)
        }
        state.value = next
    }

    fun pick(choice: ThemeChoice, deviceDark: Boolean? = null) {
        val leavingMaterial = lookState.value == AppLook.Material
        pickLook(AppLook.Octo)
        val current = settings.value
        val next = pickTheme(current, choice)
        val oppositePolarity = leavingMaterial && current.match && deviceDark != null && choice.light == deviceDark
        write(if (oppositePolarity) next.copy(match = false) else next)
    }

    fun setMatch(on: Boolean, deviceDark: Boolean) = write(setMatch(settings.value, on, deviceDark))

    val seen: AccentSeen
        get() = AccentSeen(
            choice = AccentChoice.entries.firstOrNull { it.name == prefs.getString(ACCENT_SEEN, null) } ?: AccentChoice.Octo,
            art = if (prefs.contains(ART_SEEN)) prefs.getInt(ART_SEEN, 0) else null,
            glass = prefs.getBoolean(GLASS_SEEN, false),
        )

    fun see(seen: AccentSeen) {
        edit {
            putString(ACCENT_SEEN, seen.choice.name)
            if (seen.art != null) putInt(ART_SEEN, seen.art) else remove(ART_SEEN)
            putBoolean(GLASS_SEEN, seen.glass)
        }
    }

    private inline fun edit(block: SharedPreferences.Editor.() -> Unit) {
        writing = true
        try {
            prefs.edit().apply(block).apply()
        } finally {
            writing = false
        }
    }

    private fun readSettings() = themeSettings(
        prefs.getString(THEME, null),
        prefs.getString(THEME_LIGHT, null),
        prefs.getString(THEME_DARK, null),
        prefs.getBoolean(THEME_MATCH, false),
    )

    private fun readMaterialColor(): MaterialColorSettings {
        val choice = MaterialColorChoice.named(prefs.getString(MATERIAL_COLOR, null))
        val hasCustom = prefs.contains(MATERIAL_CUSTOM_ARGB) || choice == MaterialColorChoice.Custom
        val customArgb = if (prefs.contains(MATERIAL_CUSTOM_ARGB)) {
            MaterialColorChoice.validCustomArgb(prefs.getInt(MATERIAL_CUSTOM_ARGB, MaterialColorChoice.DefaultCustomArgb))
        } else {
            MaterialColorChoice.DefaultCustomArgb
        }
        return MaterialColorSettings(choice, customArgb, hasCustom = hasCustom)
    }

    private companion object {
        const val FILE = "octo_theme"
        const val LOOK = "look"
        const val MATERIAL_COLOR = "material_color"
        const val MATERIAL_CUSTOM_ARGB = "material_custom_argb"
        const val THEME = "theme"
        const val THEME_LIGHT = "theme_light"
        const val THEME_DARK = "theme_dark"
        const val THEME_MATCH = "theme_match"
        const val ACCENT_SEEN = "accent_seen"
        const val ART_SEEN = "art_seen"
        const val GLASS_SEEN = "glass_seen"
    }
}
