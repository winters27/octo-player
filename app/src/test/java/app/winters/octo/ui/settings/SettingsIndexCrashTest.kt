package app.winters.octo.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsIndexCrashTest {
    private fun ids(query: String, octo: Boolean) = searchSettings(query, SettingsIndex.searchable(octo)).map { it.id }

    @Test
    fun theRowAndTheSwitchLiveOnTheAboutPageUnderHelp() {
        val row = checkNotNull(SettingsIndex.byId("crash_reports"))
        val switch = checkNotNull(SettingsIndex.byId("send_crash_reports"))
        assertEquals(SettingsPage.About, row.page)
        assertEquals(SettingsPage.About, switch.page)
        assertEquals("Help", row.section)
        assertEquals("Help", switch.section)
        assertEquals("Crash reports", row.title)
        assertEquals("Send crash reports to your Octo server", switch.title)
    }

    @Test
    fun searchFindsTheRowAlwaysAndTheSwitchOnlyForAnOctoServer() {
        assertTrue("crash_reports" in ids("crash", octo = false))
        assertTrue("send_crash_reports" !in ids("crash", octo = false))
        assertTrue("send_crash_reports" in ids("crash", octo = true))
        assertTrue("crash_reports" in ids("freeze", octo = false))
        assertTrue("send_crash_reports" !in ids("send crash reports", octo = false))
    }

    @Test
    fun everyOtherSettingStaysSearchableWhetherOrNotTheServerIsOcto() {
        val without = SettingsIndex.searchable(false).map { it.id }.toSet()
        val with = SettingsIndex.searchable(true).map { it.id }.toSet()
        assertEquals(setOf("send_crash_reports"), with - without)
        assertNotNull(SettingsIndex.byId("crossfade"))
        assertTrue("crossfade" in without)
    }
}
