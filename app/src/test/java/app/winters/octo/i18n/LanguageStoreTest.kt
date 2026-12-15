package app.winters.octo.i18n

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.backup.Backup
import app.winters.octo.backup.BackupRead
import app.winters.octo.backup.PlayerBackup
import app.winters.octo.backup.decodeBackup
import app.winters.octo.backup.encodeBackup
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.ui.settings.SettingsIndex
import app.winters.octo.ui.settings.SettingsPage
import app.winters.octo.ui.settings.searchSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
        assertEquals("Язык", SettingsIndex.Language.title)
        assertEquals(SettingsIndex.Language, searchSettings("язык").first())
        assertTrue(SettingsIndex.Language in searchSettings("русский"))
        assertTrue(SettingsIndex.Language in searchSettings("language"))
        assertTrue(SettingsIndex.Equalizer in searchSettings("eq"))
        assertTrue(SettingsIndex.DownloadFormat in searchSettings("opus"))
        assertTrue(SettingsIndex.Theme in searchSettings("material"))
        assertTrue(SettingsIndex.Language in SettingsIndex.searchable(octoServer = false, material = true))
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
