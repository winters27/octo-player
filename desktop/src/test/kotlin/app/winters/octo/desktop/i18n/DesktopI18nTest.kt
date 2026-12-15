package app.winters.octo.desktop.i18n

import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.pages.DesktopSettingsIndex
import app.winters.octo.desktop.pages.SettingsHere
import app.winters.octo.desktop.pages.searchDesktopSettings
import app.winters.octo.desktop.settings.AppSettings
import app.winters.octo.desktop.settings.Appearance
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.system.TrayEntry
import app.winters.octo.desktop.system.trayMenu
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
        assertEquals("Язык интерфейса", byRussian.first().entry.title)

        assertTrue("finds language by Russian word", searchDesktopSettings("русский", here).any { it.entry.row == "language.language" })
        assertTrue("finds language by English query", searchDesktopSettings("language", here).any { it.entry.row == "language.language" })
        assertTrue("finds language by russian keyword", searchDesktopSettings("russian", here).any { it.entry.row == "language.language" })
        assertTrue("finds sound by Russian query", searchDesktopSettings("звук", here).any { it.entry.page == SettingsKey.Sound })
        assertTrue("finds appearance by Russian query", searchDesktopSettings("оформление", here).any { it.entry.page == SettingsKey.Look })
        assertTrue("finds equalizer by English keyword", searchDesktopSettings("eq", here).any { it.entry.page == SettingsKey.Sound })
        assertTrue("finds flac by English keyword", searchDesktopSettings("flac", here).any { it.entry.page == SettingsKey.Quality })
        assertTrue("finds crossfade by English keyword", searchDesktopSettings("crossfade", here).any { it.entry.page == SettingsKey.Playback })
        assertTrue("finds lrclib by English keyword", searchDesktopSettings("lrclib", here).any { it.entry.page == SettingsKey.Lyrics })
        assertTrue("finds codec by English keyword", searchDesktopSettings("opus", here).isNotEmpty())
    }

    @Test
    fun russianSettingsAnchorsStayValidAsciiAndTrayIsLocalized() {
        OctoStrings.setLocale(OctoLocale.Ru)
        val asciiSlug = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)*$")
        for (entry in DesktopSettingsIndex) {
            val row = entry.row
            assertTrue("Expected valid ASCII anchor for ${entry.page}/${entry.title}, got '$row'", row != null && asciiSlug.matches(row))
        }
        val menu = trayMenu(now = null, miniPlayerOpen = false)
        assertEquals("Ничего не играет", (menu.first() as TrayEntry.Heading).text)
    }
}
