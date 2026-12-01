package app.winters.octo.desktop.system

import app.winters.octo.desktop.family.clipboardText
import app.winters.octo.desktop.family.copyText
import app.winters.octo.desktop.playlists.choosePlaylistFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.awt.EventQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File

// The clipboard and the file pickers go through DesktopServices: the AWT ones
// unless a window host of its own installs others, and every caller asks
// through it with the same request it made of AWT.
class DesktopServicesTest {
    private val clipboard = DesktopServices.clipboard
    private val files = DesktopServices.files

    @After
    fun putBack() {
        DesktopServices.clipboard = clipboard
        DesktopServices.files = files
        DesktopServices.nativeFileDrops = null
    }

    private class FakeClipboard(var held: String? = null) : TextClipboard {
        override fun text(): String? = held
        override fun put(text: String) {
            held = text
        }
    }

    @Test
    fun theDesktopKeepsTheAwtServices() {
        assertSame(AwtTextClipboard, DesktopServices.clipboard)
        assertSame(AwtFilePicker, DesktopServices.files)
        assertNull(DesktopServices.nativeFileDrops)
    }

    @Test
    fun copiesAndPastesGoToTheInstalledClipboard() {
        val fake = FakeClipboard("  https://music.example/family/join/abc  ")
        DesktopServices.clipboard = fake
        assertEquals("https://music.example/family/join/abc", clipboardText())
        copyText("a link")
        assertEquals("a link", fake.held)
    }

    @Test
    fun aPlaylistExportAsksTheInstalledPickerToSave() = runBlocking {
        val asked = mutableListOf<FileRequest>()
        DesktopServices.files = FilePicker { request -> asked += request; File("Late night") }
        val file = choosePlaylistFile(save = true, windows = true, suggested = "Late night.m3u")
        assertEquals(listOf(FileRequest("Export playlist", save = true, suggested = "Late night.m3u", extensions = setOf("m3u", "m3u8"))), asked)
        assertEquals("a file saved without an ending gets .m3u", "Late night.m3u", file?.name)
    }

    // Asked from the window's own thread, as Compose asks, the file window
    // opens in a later event of its own, never inside the asking one.
    @Test
    fun theFileWindowOpensInAnEventOfItsOwn() = runBlocking {
        val seen = withContext(Dispatchers.Main) {
            val asking = EventQueue.getCurrentEvent()
            inOwnWindowEvent { EventQueue.isDispatchThread() to (EventQueue.getCurrentEvent() !== asking) }
        }
        assertEquals(true to true, seen)
    }

    @Test
    fun theLastDropTargetGetsFirstRefusalUntilItCloses() {
        val drops = NativeFileDrops()
        val seen = mutableListOf<String>()
        drops.register { seen += "first"; true }
        val second = drops.register { seen += "second"; false }
        assertEquals(true, drops.receive(listOf("file:///music/a.flac")))
        assertEquals(listOf("second", "first"), seen)
        second.close()
        seen.clear()
        drops.receive(listOf("file:///music/a.flac"))
        assertEquals(listOf("first"), seen)
    }
}
