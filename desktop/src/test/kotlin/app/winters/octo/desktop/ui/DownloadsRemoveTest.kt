package app.winters.octo.desktop.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.ui.downloads.Keeping
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

// The downloads drawer's action lines: Keep anyway for a held download and
// Remove, a step quieter, for one the server flags, each only when offered,
// each its own click, with the server's words under them when it said no. The
// log's control line is the same.
@OptIn(ExperimentalComposeUiApi::class)
class DownloadsRemoveTest {
    private var scene: ImageComposeScene? = null
    private var kept = 0
    private var removed = 0

    private fun draw(content: @androidx.compose.runtime.Composable () -> Unit) {
        SwingUtilities.invokeAndWait {
            scene = ImageComposeScene(420, 160, Density(1f)) { ProvideWindowLook(reduceMotion = true) { content() } }
        }
        render()
    }

    private fun render(frames: Int = 6) = repeat(frames) {
        SwingUtilities.invokeAndWait { scene!!.render(System.nanoTime()).close() }
        Thread.sleep(20)
    }

    @After
    fun close() {
        SwingUtilities.invokeAndWait { scene?.close() }
    }

    private fun nodes(): List<SemanticsNode> {
        val all = mutableListOf<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            all += node
            node.children.forEach(::walk)
        }
        SwingUtilities.invokeAndWait { scene!!.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) } }
        return all
    }

    private fun SemanticsNode.words(): String =
        (config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")

    private fun has(words: String) = nodes().any { it.words().contains(words) }

    private fun click(words: String) {
        fun SemanticsNode.holds(): Boolean = words() == words || children.any { it.holds() }
        val node = nodes().last { it.config.getOrNull(SemanticsActions.OnClick) != null && it.holds() }
        SwingUtilities.invokeAndWait { node.config[SemanticsActions.OnClick].action!!.invoke() }
        render()
    }

    @Test
    fun aHeldRemovableRowOffersBothAndEachClickIsItsOwn() {
        draw { DownloadActionsLine("Keep anyway", null, "Remove", null, { kept++ }, { removed++ }) }
        assertTrue(has("Keep anyway"))
        assertTrue(has("Remove"))
        click("Remove")
        assertEquals(1, removed)
        assertEquals(0, kept)
        click("Keep anyway")
        assertEquals(1, kept)
        assertEquals(1, removed)
    }

    @Test
    fun aRowThatIsNotRemovableOffersNone() {
        draw { DownloadActionsLine("Keep anyway", null, null, null, { kept++ }, { removed++ }) }
        assertTrue(has("Keep anyway"))
        assertFalse(has("Remove"))
    }

    @Test
    fun removeAloneAndItsRefusal() {
        draw { DownloadActionsLine(null, null, "Remove", "Sign in with a username to remove a download", { kept++ }, { removed++ }) }
        assertTrue(has("Remove"))
        assertFalse(has("Keep anyway"))
        // Its last two words kept together, so the last never wraps alone.
        assertTrue(has("Sign in with a username to remove a download"))
    }

    @Test
    fun theLogsControlLineOffersRemoveToo() {
        draw { LogActionsLine("Keep these anyway", Keeping(error = "Only someone who hearted this can keep it"), "Remove", { kept++ }, { removed++ }) }
        assertTrue(has("Keep these anyway"))
        assertTrue(has("Remove"))
        assertTrue(has("Only someone who hearted this can keep it"))
        click("Remove")
        assertEquals(1, removed)
    }

    @Test
    fun theLogsControlLineWithRemoveAlone() {
        draw { LogActionsLine(null, null, "Remove", { kept++ }, { removed++ }) }
        assertFalse(has("Keep anyway"))
        click("Remove")
        assertEquals(1, removed)
        assertEquals(0, kept)
    }
}
