package app.winters.octo.i18n

import android.app.LocaleManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.staticCompositionLocalOf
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
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        val next = readLanguage()
        state.value = next
        OctoStrings.setLanguage(next, systemLanguageTag())
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        OctoStrings.setLanguage(state.value, systemLanguageTag())
    }

    val language: StateFlow<AppLanguage> = state.asStateFlow()

    val resolvedSystemLocale: OctoLocale
        get() = OctoLocale.resolve(systemLanguageTag())

    val activeLocale: OctoLocale
        get() = state.value.resolve(systemLanguageTag())

    fun pick(next: AppLanguage) {
        prefs.edit().putString(LANGUAGE, next.code).apply()
        state.value = next
        OctoStrings.setLanguage(next, systemLanguageTag())
        syncPlatformLocale(next)
        refreshSystemSurfaces()
    }

    fun restoreFromBackup(rawCode: String?) {
        pick(AppLanguage.fromCode(rawCode))
    }

    fun systemLanguageTag(): String? {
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

    private fun syncPlatformLocale(next: AppLanguage) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val manager = context.getSystemService(LocaleManager::class.java)
                val list = if (next == AppLanguage.System) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(next.code)
                }
                manager?.applicationLocales = list
            }
        }
    }

    private fun refreshSystemSurfaces() {
        runCatching { publishShortcuts(context) }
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
    }
}
