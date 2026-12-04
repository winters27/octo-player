package app.winters.octo.desktop.system

import app.winters.octo.desktop.settings.DesktopOs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class BrowserTest {
    private val failing = object : BrowserDesktop {
        override fun browse(uri: URI) = false
    }

    @Test
    fun browserTriesJavaThenTheSystemCommandAndNeverOtherSchemes() {
        val ran = ArrayList<List<String>>()
        assertTrue(openInBrowser("https://github.com/x", DesktopOs.Windows, failing) { ran += it; true })
        assertTrue(openInBrowser("https://github.com/x", DesktopOs.Mac, failing) { ran += it; true })
        assertTrue(openInBrowser("https://github.com/x", DesktopOs.Linux, failing) { ran += it; true })
        assertEquals(listOf("rundll32", "url.dll,FileProtocolHandler", "https://github.com/x"), ran[0])
        assertEquals(listOf("open", "https://github.com/x"), ran[1])
        assertEquals(listOf("xdg-open", "https://github.com/x"), ran[2])
        assertFalse(openInBrowser("file:///c:/x", DesktopOs.Windows, failing) { ran += it; true })
        assertFalse(openInBrowser("javascript:alert(1)", DesktopOs.Linux, failing) { ran += it; true })
        assertEquals(3, ran.size)
        assertTrue(openInBrowser("https://github.com/x", DesktopOs.Linux, object : BrowserDesktop { override fun browse(uri: URI) = true }) { error("not reached") })
    }
}
