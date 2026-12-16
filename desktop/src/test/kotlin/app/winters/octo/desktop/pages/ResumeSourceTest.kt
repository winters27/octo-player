// The strip names the device a saved queue came from the way the Devices list does, so the same
// browser is not "OctoWeb" on the strip and "Chrome on Windows" in Devices, and an Octo app's own
// name, which names no device, is never shown.
package app.winters.octo.desktop.pages

import app.winters.octo.server.resumeSourceName
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectNowPlaying
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeSourceTest {
    private val browser = ConnectDevice("web", "Chrome on Windows", platform = "web", current = ConnectNowPlaying(trackId = "s7", title = "Song"))

    @Test
    fun aDeviceWithTheSongOnIsNamedAsConnectNamesIt() {
        assertEquals("Chrome on Windows", resumeSourceName("s7", "OctoWeb", listOf(browser)))
    }

    @Test
    fun otherwiseTheServersRecordStandsUnlessItIsOnlyAnOctoAppsName() {
        assertEquals("Pixel", resumeSourceName("s8", "Pixel", listOf(browser)))
        assertNull(resumeSourceName("s8", "OctoWeb", listOf(browser)))
        assertNull(resumeSourceName(null, "Octo", listOf(browser)))
        assertNull(resumeSourceName("s8", null, emptyList()))
    }
}
