package app.winters.octo.desktop.system

import androidx.compose.ui.semantics.getOrNull
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.pages.RowTitle
import app.winters.octo.desktop.pages.SettingsHere
import app.winters.octo.desktop.pages.searchDesktopSettings
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.ui.GpuCacheTrim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// A window host of the system's own (the opt-in Wayland build) has no tray,
// and leaves the mini player's place, keeping it above, and the title bar to
// the compositor: those rows are gone from Settings and from its search. The
// desktop's own window keeps today's answers.
class NativeHostGatesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val windowRows = listOf("Keep it above other windows", "Pin it in place", "Use the system title bar")

    // The System page's row titles, as Settings draws them on Linux.
    private fun systemRows(nativeHost: Boolean): Pair<List<String>, SystemIntegration> {
        lateinit var system: SystemIntegration
        val titles = A11yScene(folder.newFolder(), reduceMotion = true, os = DesktopOs.Linux, withSystem = true, nativeHost = nativeHost).use { s ->
            system = s.system!!
            s.onUi { s.app.openSettings(SettingsKey.System) }
            s.render(4)
            s.nodes().mapNotNull { it.config.getOrNull(RowTitle)?.title }
        }
        return titles to system
    }

    @Test
    fun aNativeHostLeavesTheWindowRowsToTheCompositor() {
        val (native, system) = systemRows(nativeHost = true)
        assertFalse(system.trayAvailable)
        windowRows.forEach { assertFalse("$it is gone: $native", it in native) }
        assertTrue(native.toString(), "Mini player" in native)
    }

    @Test
    fun theDesktopWindowKeepsItsRows() {
        val (desktop, system) = systemRows(nativeHost = false)
        assertFalse(system.nativeHost)
        windowRows.forEach { assertTrue("$it shows: $desktop", it in desktop) }
    }

    @Test
    fun settingsSearchListsOnlyTheRowsThatShow() {
        fun titles(words: String, nativeHost: Boolean) =
            searchDesktopSettings(words, SettingsHere(DesktopOs.Linux, nativeHost = nativeHost)).map { it.entry.title }
        for ((words, row) in listOf("always on top" to windowRows[0], "pin" to windowRows[1], "title bar" to windowRows[2])) {
            assertTrue("$words finds $row on the desktop", row in titles(words, nativeHost = false))
            assertFalse("$words does not find $row on a native host", row in titles(words, nativeHost = true))
        }
    }

    // With no tray, putting the window away minimizes it: a native host
    // through its own window's hook, the desktop through AWT.
    @Test
    fun aNativeHostMinimizesThroughItsOwnWindow() {
        for (native in listOf(true, false)) {
            A11yScene(folder.newFolder(), reduceMotion = true, os = DesktopOs.Linux, withSystem = true, nativeHost = native).use { s ->
                val system = s.system!!
                var minimized = 0
                s.onUi {
                    system.minimizeWindow = { minimized++ }
                    if (!system.trayAvailable) system.putWindowAway()
                }
                assertEquals("native host $native", if (native) 1 else 0, minimized)
            }
        }
    }

    @Test
    fun onlyTheDesktopWindowTrimsTheGraphicsCacheOnHide() {
        A11yScene(folder.newFolder(), reduceMotion = true, os = DesktopOs.Linux, withSystem = true).use { s ->
            val before = GpuCacheTrim.requests.get()
            s.onUi { s.system!!.hideWindow() }
            assertEquals(before + 1, GpuCacheTrim.requests.get())
        }
        A11yScene(folder.newFolder(), reduceMotion = true, os = DesktopOs.Linux, withSystem = true, nativeHost = true).use { s ->
            val before = GpuCacheTrim.requests.get()
            s.onUi { s.system!!.hideWindow() }
            assertEquals(before, GpuCacheTrim.requests.get())
        }
    }
}
