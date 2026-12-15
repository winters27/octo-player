package app.winters.octo.desktop.i18n

import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.pages.SettingsHere
import app.winters.octo.desktop.pages.searchDesktopSettings
import app.winters.octo.desktop.settings.AppSettings
import app.winters.octo.desktop.settings.Appearance
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.i18n.AppLanguage
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopI18nTest {
    @get:Rule val folder = TemporaryFolder()

    @After
    fun restoreEnglish() {
        OctoStrings.setLocale(OctoLocale.En)
    }

    @Test
    fun appearanceLanguagePersistsAndUnknownDegradesToSystem() {
        val file = File(folder.newFolder(), "settings.json")
        val store = SettingsStore(file)
        assertEquals("system", store.current.appearance.language)

        store.update { it.copy(appearance = it.appearance.copy(language = "ru")) }
        val reloaded = SettingsStore(file)
        assertEquals("ru", reloaded.current.appearance.language)
        assertEquals(AppLanguage.Ru, AppLanguage.fromCode(reloaded.current.appearance.language))

        assertEquals(AppLanguage.System, AppLanguage.fromCode(Appearance(language = "invalid").language))
    }

    @Test
    fun russianSettingsSearchFindsRussianAndEnglishQueries() {
        OctoStrings.setLocale(OctoLocale.Ru)
        val here = SettingsHere(DesktopOs.Windows, tray = true, notifications = true, discord = true, engine = true, family = true)

        val byRussian = searchDesktopSettings("язык", here)
        assertTrue("finds language by Russian query: $byRussian", byRussian.any { it.entry.page == SettingsKey.Look && it.entry.row == "language.language" })
        assertEquals("Язык", byRussian.first().entry.title)

        val byEnglish = searchDesktopSettings("language", here)
        assertTrue("finds language by English query", byEnglish.any { it.entry.row == "language.language" })

        val eq = searchDesktopSettings("eq", here)
        assertTrue("finds equalizer by English keyword in Russian locale", eq.any { it.entry.page == SettingsKey.Sound })

        val opus = searchDesktopSettings("opus", here)
        assertTrue("finds codec by English keyword in Russian locale", opus.isNotEmpty())
    }
}
