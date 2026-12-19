package app.winters.octo.i18n

import android.app.LocaleManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.staticCompositionLocalOf
import app.winters.octo.family.FamilyNotifier
import app.winters.octo.system.publishShortcuts
import app.winters.octo.widget.NowPlayingWidget
import app.winters.octo.widget.QuickPlayWidget
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

// The app's language store, provided to Settings pages that pick a language.
val LocalLanguageStore = staticCompositionLocalOf<LanguageStore?> { null }

// Synchronous language store backed by SharedPreferences so the very first frame
// renders in the chosen language with zero English flash.
@Singleton
class LanguageStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val state = MutableStateFlow(readLanguage())

    // Held in a field: SharedPreferences keeps only a weak reference to listeners.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != LANGUAGE) return@OnSharedPreferenceChangeListener
        val next = readLanguage()
        state.value = next
        OctoStrings.setLanguage(next, systemLanguageTag())
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        dropUnofferedPlatformLocale()
        syncFromPlatformLocale()
        OctoStrings.setLanguage(state.value, systemLanguageTag())
    }

    val language: StateFlow<AppLanguage> = state.asStateFlow()

    val resolvedSystemLocale: OctoLocale
        get() = OctoLocale.resolve(systemLanguageTag())

    val activeLocale: OctoLocale
        get() = state.value.resolve(systemLanguageTag())

    fun pick(next: AppLanguage) {
        val syncedToPlatform = syncPlatformLocale(next)
        prefs.edit()
            .putString(LANGUAGE, next.code)
            .putBoolean(PLATFORM_SYNCED, syncedToPlatform)
            .apply()
        state.value = next
        OctoStrings.setLanguage(next, systemLanguageTag())
        refreshSystemSurfaces()
    }

    fun restoreFromBackup(rawCode: String?) {
        pick(AppLanguage.fromCode(rawCode))
    }

    // Reconciles Android 13+ per-app language changes made in OS Settings without
    // writing back to LocaleManager in a loop.
    fun syncFromPlatformLocale(config: Configuration? = null) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val appLocales = runCatching {
            context.getSystemService(LocaleManager::class.java)?.applicationLocales
        }.getOrNull() ?: return

        val beforeLocale = OctoStrings.currentNonReactive().locale
        val next: AppLanguage? = if (!appLocales.isEmpty) {
            val tag = appLocales[0]?.toLanguageTag()
            if (OctoLocale.resolve(tag) == OctoLocale.Ru) AppLanguage.Ru else AppLanguage.En
        } else if (state.value != AppLanguage.System && prefs.getBoolean(PLATFORM_SYNCED, false)) {
            AppLanguage.System
        } else {
            null
        }

        if (next != null && next != state.value) {
            prefs.edit()
                .putString(LANGUAGE, next.code)
                .putBoolean(PLATFORM_SYNCED, next != AppLanguage.System)
                .apply()
            state.value = next
        }
        val afterLocale = OctoStrings.setLanguage(state.value, systemLanguageTag(config))
        if (afterLocale != beforeLocale) {
            refreshSystemSurfaces()
        }
    }

    // Re-evaluates System language when Android delivers a locale Configuration change.
    fun onConfigurationChanged(newConfig: Configuration) {
        val beforeLocale = OctoStrings.currentNonReactive().locale
        syncFromPlatformLocale(newConfig)
        val afterLocale = OctoStrings.setLanguage(state.value, systemLanguageTag(newConfig))
        if (afterLocale != beforeLocale) {
            refreshSystemSurfaces()
        }
    }

    fun systemLanguageTag(config: Configuration? = null): String? {
        val passedTag = runCatching {
            val locales = config?.locales
            if (locales != null && !locales.isEmpty) locales[0]?.toLanguageTag() else null
        }.getOrNull()
        if (!passedTag.isNullOrBlank()) return passedTag

        val systemTag = runCatching {
            val locales = android.content.res.Resources.getSystem()?.configuration?.locales
            if (locales != null && !locales.isEmpty) locales[0]?.toLanguageTag() else null
        }.getOrNull()
        if (!systemTag.isNullOrBlank()) return systemTag

        val contextTag = runCatching {
            val locales = context.resources?.configuration?.locales
            if (locales != null && !locales.isEmpty) locales[0]?.toLanguageTag() else null
        }.getOrNull()
        if (!contextTag.isNullOrBlank()) return contextTag

        return AppLanguage.defaultSystemLanguageTag()
    }

    private fun readLanguage(): AppLanguage = AppLanguage.fromCode(prefs.getString(LANGUAGE, null))

    // A per-app language an earlier build set, or one picked in Android's own
    // settings, that the app no longer offers goes back to the phone's own,
    // so dates and system text match the English the app shows.
    private fun dropUnofferedPlatformLocale() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            val manager = context.getSystemService(LocaleManager::class.java) ?: return
            val locales = manager.applicationLocales
            if (locales.isEmpty) return
            if (OctoLocale.resolve(locales[0]?.toLanguageTag()) !in OFFERED_LOCALES) {
                manager.applicationLocales = LocaleList.getEmptyLocaleList()
            }
        }
    }

    private fun syncPlatformLocale(next: AppLanguage): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return runCatching {
            val manager = context.getSystemService(LocaleManager::class.java) ?: return false
            val list = if (next == AppLanguage.System) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(next.code)
            }
            manager.applicationLocales = list
            next != AppLanguage.System
        }.getOrDefault(false)
    }

    private fun refreshSystemSurfaces() {
        runCatching { publishShortcuts(context) }
        runCatching { FamilyNotifier.refreshChannel(context) }
        runCatching {
            val manager = AppWidgetManager.getInstance(context)
            for (provider in listOf(NowPlayingWidget::class.java, QuickPlayWidget::class.java)) {
                val ids = manager.getAppWidgetIds(ComponentName(context, provider))
                if (ids.isNotEmpty()) {
                    val intent = Intent(context, provider).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                    context.sendBroadcast(intent)
                }
            }
        }
    }

    companion object {
        const val FILE = "octo_language"
        const val LANGUAGE = "language"
        private const val PLATFORM_SYNCED = "platform_synced"
    }
}
