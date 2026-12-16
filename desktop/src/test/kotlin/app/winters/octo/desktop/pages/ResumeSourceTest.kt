// The resume card names the device a saved queue came from the way the Devices list does, so the
// same browser is not "OctoWeb" on Home and "Chrome on Windows" in Devices.
package app.winters.octo.desktop.pages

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
    fun otherwiseTheServersRecordStands() {
        assertEquals("OctoWeb", resumeSourceName("s8", "OctoWeb", listOf(browser)))
        assertEquals("OctoWeb", resumeSourceName(null, "OctoWeb", listOf(browser)))
        assertNull(resumeSourceName("s8", null, emptyList()))
    }
}
