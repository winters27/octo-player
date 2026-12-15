package app.winters.octo.i18n

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.backup.Backup
import app.winters.octo.backup.BackupRead
import app.winters.octo.backup.PlayerBackup
import app.winters.octo.backup.decodeBackup
import app.winters.octo.backup.encodeBackup
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.system.LauncherShortcut
import app.winters.octo.system.shortcutLabel
import app.winters.octo.ui.settings.SettingsIndex
import app.winters.octo.ui.settings.SettingsPage
import app.winters.octo.ui.settings.searchSettings
import app.winters.octo.widget.QuickPick
import app.winters.octo.widget.WidgetPlayback
import app.winters.octo.widget.WidgetSize
import app.winters.octo.widget.nowPlayingFace
import app.winters.octo.widget.quickPlayTileLabel
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class LanguageStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context.getSharedPreferences(LanguageStore.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        OctoStrings.setLocale(OctoLocale.En)
    }

    @After
    fun restoreEnglish() {
        OctoStrings.setLocale(OctoLocale.En)
    }

    @Test
    fun persistsChoiceAndDegradesUnknownCodesToSystem() {
        val first = LanguageStore(context)
        assertEquals(AppLanguage.System, first.language.value)

        first.pick(AppLanguage.Ru)
        assertEquals(AppLanguage.Ru, first.language.value)
        assertEquals(OctoLocale.Ru, OctoStrings.currentLocale)

        val second = LanguageStore(context)
        assertEquals(AppLanguage.Ru, second.language.value)

        context.getSharedPreferences(LanguageStore.FILE, Context.MODE_PRIVATE)
            .edit().putString(LanguageStore.LANGUAGE, "corrupted_xx").commit()
        val third = LanguageStore(context)
        assertEquals(AppLanguage.System, third.language.value)
    }

    @Test
    fun russianSettingsSearchFindsBothRussianAndEnglishQueries() {
        OctoStrings.setLocale(OctoLocale.Ru)
        assertEquals("Оформление", SettingsPage.Appearance.title)
        assertEquals("Язык интерфейса", SettingsIndex.Language.title)
        assertEquals(SettingsIndex.Language, searchSettings("язык").first())
        assertTrue(SettingsIndex.Language in searchSettings("русский"))
        assertTrue(SettingsIndex.Language in searchSettings("language"))
        assertTrue(SettingsIndex.Language in searchSettings("russian"))
        assertTrue(SettingsIndex.Equalizer in searchSettings("eq"))
        assertTrue(SettingsIndex.Equalizer in searchSettings("звук"))
        assertTrue(SettingsIndex.Theme in searchSettings("оформление"))
        assertTrue(SettingsIndex.StreamWifi in searchSettings("flac"))
        assertTrue(SettingsIndex.DownloadFormat in searchSettings("opus"))
        assertTrue(SettingsIndex.BetweenSongs in searchSettings("crossfade"))
        assertTrue(SettingsIndex.LyricsOnline in searchSettings("lrclib"))
        assertTrue(SettingsIndex.Theme in searchSettings("material"))
        assertTrue(SettingsIndex.Language in SettingsIndex.searchable(octoServer = false, material = true))
    }

    @Test
    fun pickingRussianUpdatesWidgetsAndShortcutsSynchronously() {
        val store = LanguageStore(context)
        store.pick(AppLanguage.Ru)

        val emptyFace = nowPlayingFace(null, WidgetSize.Medium)
        assertEquals("Ничего не играет", emptyFace.title)
        val unknownFace = nowPlayingFace(WidgetPlayback(null, null, isPlaying = false), WidgetSize.Small)
        assertEquals("Неизвестный трек", unknownFace.title)

        val shortcutLabels = LauncherShortcut.entries.map { shortcutLabel(it) }
        assertEquals(listOf("Перемешать все", "Любимые", "Недавние", "Продолжить"), shortcutLabels)

        val tileLabels = QuickPick.entries.map { quickPlayTileLabel(it) }
        assertEquals(listOf("Любимые", "Недавние", "Микс альбомов", "Продолжить"), tileLabels)
    }

    @Test
    @Config(sdk = [33])
    fun reconcilesAndroid13PlatformLocaleAndConfigurationChanges() {
        val store = LanguageStore(context)
        val manager = context.getSystemService(LocaleManager::class.java)!!

        // OS Settings changes app language to Russian -> LanguageStore reconciles on resume/sync.
        manager.applicationLocales = LocaleList.forLanguageTags("ru-RU")
        store.syncFromPlatformLocale()
        assertEquals(AppLanguage.Ru, store.language.value)
        assertEquals(OctoLocale.Ru, OctoStrings.currentLocale)

        // OS Settings resets app language back to System default -> reconciles back to System.
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        store.syncFromPlatformLocale()
        assertEquals(AppLanguage.System, store.language.value)

        // Configuration change while System is active re-resolves locale live.
        val config = Configuration(context.resources.configuration)
        config.setLocales(LocaleList(Locale.forLanguageTag("ru-RU")))
        store.onConfigurationChanged(config)
        assertEquals(AppLanguage.System, store.language.value)
        assertEquals(OctoLocale.Ru, OctoStrings.currentLocale)
    }

    @Test
    fun backupRoundTripsLanguageAndFallsBackOnUnknownCode() {
        val original = Backup(player = PlayerBackup(PlayerPrefs(), language = AppLanguage.Ru.code))
        val encoded = encodeBackup(original)
        assertTrue(encoded.contains("\"language\": \"ru\""))
        val decoded = decodeBackup(encoded) as BackupRead.Read
        assertEquals("ru", decoded.backup.player?.language)
        assertEquals(AppLanguage.Ru, decoded.backup.player?.appLanguage())

        val unknown = """{"kind":"octo-settings","version":1,"player":{"language":"zz"}}"""
        val fallback = decodeBackup(unknown) as BackupRead.Read
        assertEquals("system", fallback.backup.player?.language)
        assertEquals(AppLanguage.System, fallback.backup.player?.appLanguage())
    }
}
