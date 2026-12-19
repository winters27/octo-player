package app.winters.octo.desktop.a11y

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.winters.octo.design.POPUP_TAG
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.pages.octoLegalCopyText
import app.winters.octo.desktop.pages.openOctoLicense
import app.winters.octo.desktop.pages.readOctoLicenseText
import app.winters.octo.desktop.pages.readOctoTrademarkText
import app.winters.octo.desktop.system.DesktopServices
import app.winters.octo.desktop.system.TextClipboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Octo license dialog: renders inside the modal popup, scrolls with PageDown,
// PageUp, End and Home, copies the full license text to the clipboard, and
// closes from both the Close button and Escape.
class OctoLicenseDialogTest {
    @get:Rule val folder = TemporaryFolder()

    private fun popupScrollRange(scene: A11yScene): Pair<Float, Float> {
        val popup = scene.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == POPUP_TAG }
        val found = mutableListOf<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            if (node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null) found += node
            node.children.forEach(::walk)
        }
        walk(popup)
        val range = found.first().config[SemanticsProperties.VerticalScrollAxisRange]
        return range.value() to range.maxValue()
    }

    @Test(timeout = 120_000)
    fun openScrollCopyAndClose() {
        val originalClipboard = DesktopServices.clipboard
        var copiedText: String? = null
        DesktopServices.clipboard = object : TextClipboard {
            override fun text(): String? = copiedText
            override fun put(text: String) {
                copiedText = text
            }
        }
        try {
            A11yScene(folder.newFolder(), reduceMotion = true, width = 1280, height = 800).use { s ->
                s.onUi {
                    s.app.openSettings(SettingsKey.About)
                    openOctoLicense(s.app)
                }
                s.render(6)

                assertNotNull("popup is open", s.app.popups.request)
                assertTrue(
                    "dialog title is rendered",
                    s.nodes(merged = true).any { it.name() == "Octo license" },
                )

                val (initial, maxScroll) = popupScrollRange(s)
                assertEquals(0f, initial, 0.5f)
                assertTrue("license text overflows viewport: maxScroll=$maxScroll", maxScroll > 100f)

                s.press(Key.PageDown)
                s.render(4)
                val (afterPageDown, _) = popupScrollRange(s)
                assertTrue("PageDown scrolls down: $afterPageDown / $maxScroll", afterPageDown > 0f && afterPageDown < maxScroll)

                s.press(Key.PageUp)
                s.render(4)
                val (afterPageUp, _) = popupScrollRange(s)
                assertEquals("PageUp returns to top", 0f, afterPageUp, 0.5f)

                s.press(Key.MoveEnd)
                s.render(4)
                val (afterEnd, _) = popupScrollRange(s)
                assertEquals("End jumps to bottom", maxScroll, afterEnd, 1f)

                s.press(Key.MoveHome)
                s.render(4)
                val (afterHome, _) = popupScrollRange(s)
                assertEquals("Home jumps to top", 0f, afterHome, 0.5f)

                val copyButton = s.nodes(merged = true).last { it.name() == "Copy" && it.clickable }
                s.onUi { copyButton.config[SemanticsActions.OnClick].action?.invoke() }
                s.render(4)
                assertEquals(octoLegalCopyText(), copiedText)
                assertTrue("the copy starts with the license", copiedText!!.startsWith(readOctoLicenseText().trimEnd()))
                assertTrue("the copy ends with the trademark notice", copiedText!!.trimEnd().endsWith(readOctoTrademarkText().trimEnd()))
                assertEquals("Copied the license.", s.app.notice)

                val closeButton = s.nodes(merged = true).last { it.name() == "Close" && it.clickable }
                s.onUi { closeButton.config[SemanticsActions.OnClick].action?.invoke() }
                s.render(4)
                assertNull("Close button dismisses popup", s.app.popups.request)

                s.onUi { openOctoLicense(s.app) }
                s.render(6)
                assertNotNull("reopened popup", s.app.popups.request)
                s.press(Key.Escape)
                s.render(4)
                assertNull("Escape dismisses popup", s.app.popups.request)
            }
        } finally {
            DesktopServices.clipboard = originalClipboard
        }
    }
}
