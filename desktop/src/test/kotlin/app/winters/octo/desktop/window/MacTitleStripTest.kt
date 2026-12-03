package app.winters.octo.desktop.window

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// On a Mac the title strip's buttons sit on the traffic lights' line (the
// lights are centred in macOS's 28 pt title bar), after the lights' room, and
// in macOS's own full screen, where the lights are hidden, without it.
class MacTitleStripTest {
    @Test
    fun theButtonsSitOnTheLightsLine() {
        val centre = (TitleBarHeight - MacLightsLift) / 2
        assertEquals(14f, centre.value, 0.01f)
    }

    @Test
    fun fullScreenDropsTheLightsRoom() {
        assertEquals(MacLightsRoom, macTitleRoom(fullScreen = false))
        assertTrue(macTitleRoom(fullScreen = true) < MacLightsRoom)
        assertEquals(12.dp, macTitleRoom(fullScreen = true))
    }

    @Test
    fun theShellsStripUsesThem() {
        val shell = File("src/main/kotlin/app/winters/octo/desktop/ui/Shell.kt").readText()
        assertTrue(shell.contains("TitleStrip(lift = if (app.mac && !macFull) MacLightsLift else Space.None) {"))
        assertTrue(shell.contains("Spacer(Modifier.width(macTitleRoom(macFull)))"))
        assertFalse(shell.contains("Spacer(Modifier.width(MacLightsRoom))"))
        // In full screen the way out is a button on the strip.
        assertTrue(shell.contains("if (macFull && window != null) {"))
        assertTrue(shell.contains("IconAction(OctoIcons.Restore, EXIT_FULL_SCREEN, { toggleMacFullScreen(window) }"))
    }

    // Control-Command-F, and nothing else, goes in or out of full screen; the
    // Mac app is given the API that does it.
    @Test
    fun controlCommandFTogglesFullScreen() {
        val f = androidx.compose.ui.input.key.Key.F
        assertTrue(isMacFullScreenKey(f, ctrl = true, meta = true, alt = false, shift = false))
        assertFalse(isMacFullScreenKey(f, ctrl = false, meta = true, alt = false, shift = false))
        assertFalse(isMacFullScreenKey(f, ctrl = true, meta = true, alt = false, shift = true))
        assertFalse(isMacFullScreenKey(androidx.compose.ui.input.key.Key.G, ctrl = true, meta = true, alt = false, shift = false))
        val script = File("build.gradle.kts").readText()
        assertTrue(script.contains("if (System.getProperty(\"os.name\").startsWith(\"Mac\")) jvmArgs(\"--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED\")"))
    }
}
