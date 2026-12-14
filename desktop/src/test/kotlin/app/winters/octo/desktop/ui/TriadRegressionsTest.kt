package app.winters.octo.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.winters.octo.connection.SignInWords
import app.winters.octo.design.FocusVisibility
import app.winters.octo.design.LocalPopups
import app.winters.octo.design.LocalReduceMotion
import app.winters.octo.design.LocalTyping
import app.winters.octo.design.PopupHost
import app.winters.octo.design.PopupLayer
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.design.Scrubber
import app.winters.octo.design.TypingState
import app.winters.octo.desktop.SidePanel
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.a11y.name
import app.winters.octo.desktop.dispatchWindowKey
import app.winters.octo.desktop.settings.SavedServer
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class)
class TriadRegressionsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun A11yScene.named(label: String): List<SemanticsNode> =
        nodes(merged = true).filter { it.name() == label }

    private fun A11yScene.click(node: SemanticsNode) {
        val at = node.boundsInRoot.center
        onUi {
            scene.sendPointerEvent(PointerEventType.Move, at)
            scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, at, button = PointerButton.Primary)
        }
        render(4)
    }

    private fun A11yScene.typeInto(node: SemanticsNode, text: String) {
        onUi { node.config[SemanticsActions.SetText].action?.invoke(AnnotatedString(text)) }
        render(4)
    }

    private fun A11yScene.until(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!what()) {
            check(System.currentTimeMillis() < end) { "waited too long" }
            render(2)
        }
    }

    @Test(timeout = 120_000)
    fun fullPlayerTopBarButtonsStayFixedAcrossLyricsAndQueuePanels() {
        A11yScene(folder.newFolder(), reduceMotion = true).use { s ->
            s.onUi {
                s.app.play(s.app.library!!.index!!.songs, 0, source = "OK Computer")
                s.app.fullPlayer = true
                if (s.app.playerPanel != SidePanel.Lyrics) s.app.togglePlayerPanel(SidePanel.Lyrics)
            }
            s.until { s.named("Lyrics options").isNotEmpty() }
            s.render(4)

            val topLabels = listOf("Lyrics", "Queue", "Song details", "More", "Close the player")
            fun topBarBounds(): Map<String, androidx.compose.ui.geometry.Rect> =
                topLabels.associateWith { label -> s.named(label).minBy { it.boundsInRoot.top }.boundsInRoot }

            val onLyrics = topBarBounds()
            val lyricsOptions = s.named("Lyrics options").single().boundsInRoot
            val moreBounds = onLyrics.getValue("More")
            assertTrue(
                "Lyrics options ($lyricsOptions) must sit inside the Lyrics pane below More ($moreBounds)",
                lyricsOptions.top >= moreBounds.bottom,
            )
            assertTrue(
                "Lyrics pane header must show its source summary alongside the options button",
                s.nodes(merged = true).any { it.name().startsWith("Lyrics") && it.boundsInRoot.top >= moreBounds.bottom },
            )

            s.onUi { s.app.togglePlayerPanel(SidePanel.Queue) }
            s.render(5)
            assertTrue(s.named("Lyrics options").isEmpty())

            val queueMenuBounds = s.named("Queue options").single().boundsInRoot
            assertEquals("Lyrics and Queue pane menu X must align", queueMenuBounds.center.x, lyricsOptions.center.x, 0.5f)
            assertEquals("Lyrics and Queue pane menu Y must align", queueMenuBounds.center.y, lyricsOptions.center.y, 0.5f)

            val onQueue = topBarBounds()
            for (label in topLabels) {
                assertEquals("$label left shifted", onLyrics.getValue(label).left, onQueue.getValue(label).left, 0.5f)
                assertEquals("$label right shifted", onLyrics.getValue(label).right, onQueue.getValue(label).right, 0.5f)
            }
        }
    }

    @Test(timeout = 120_000)
    fun signInPageKeepsFocusWhenTypingOrClearingUsernameAndMovesFocusOnServerSwitch() {
        A11yScene(folder.newFolder(), reduceMotion = true, signedOut = true).use { s ->
            s.onUi { s.app.fillSignIn(SavedServer("https://a.example.com/", "alice", id = "a")) }
            s.settle(400).close()

            assertTrue(
                "Saved server should initially focus Password",
                s.named(SignInWords.PASSWORD).single().config.getOrNull(SemanticsProperties.Focused) == true,
            )

            val username = s.named(SignInWords.USERNAME).single()
            s.click(username)
            assertTrue(s.named(SignInWords.USERNAME).single().config.getOrNull(SemanticsProperties.Focused) == true)

            s.typeInto(s.named(SignInWords.USERNAME).single(), "")
            assertFalse(s.app.signInForm.startsAtPassword)
            assertTrue(
                "Clearing username must not yank focus back to Password",
                s.named(SignInWords.USERNAME).single().config.getOrNull(SemanticsProperties.Focused) == true,
            )

            s.typeInto(s.named(SignInWords.USERNAME).single(), "alice2")
            assertTrue(s.app.signInForm.startsAtPassword)
            assertTrue(
                "Typing username must keep focus in Username",
                s.named(SignInWords.USERNAME).single().config.getOrNull(SemanticsProperties.Focused) == true,
            )

            s.onUi { s.app.fillSignIn(SavedServer("https://b.example.com/", "bob", id = "b")) }
            s.settle(400).close()
            assertTrue(
                "Switching saved server should move focus to the new server's Password field",
                s.named(SignInWords.PASSWORD).single().config.getOrNull(SemanticsProperties.Focused) == true,
            )
        }
    }

    @Test(timeout = 120_000)
    fun omniboxRefcountSurvivesSettingsOverlayAndBuffersFastPreFrameTyping() {
        A11yScene(folder.newFolder(), reduceMotion = true).use { s ->
            assertEquals(1, s.app.searchFocusAttachments)
            assertTrue(s.app.searchFocusAttached)

            s.onUi { s.app.openSettings("appearance") }
            s.render(4)
            assertEquals(0, s.app.searchFocusAttachments)

            s.onUi { s.app.openSearch() }
            s.render(4)
            assertEquals(1, s.app.searchFocusAttachments)

            s.onUi {
                s.app.omnibox.open = false
                s.app.leaveSettings()
            }
            s.render(4)
            assertEquals(1, s.app.searchFocusAttachments)
            assertTrue(s.app.searchFocusAttached)

            s.onUi { s.app.popups.showCentred { } }
            s.render(2)
            assertTrue(s.app.popups.open)
            s.onUi { s.app.openSearch() }
            assertFalse(s.app.popups.open)
            assertTrue(s.app.omnibox.open)

            var committing by mutableStateOf(true)
            s.onUi {
                s.app.omnibox.open = false
                s.app.popups.showCentred(busy = { committing }) { }
            }
            s.render(2)
            s.onUi { s.app.openSearch() }
            assertTrue(s.app.popups.open)
            assertFalse(s.app.omnibox.open)
            s.onUi {
                committing = false
                s.app.popups.dismiss()
            }
            s.render(2)

            s.onUi {
                s.app.play(s.app.library!!.index!!.songs, 0)
                s.app.openSettings("appearance")
            }
            s.render(3)
            assertTrue(s.player.state.value.playing)

            s.onUi {
                s.app.openSearch()
                val keys = listOf(
                    Key.T to 't'.code,
                    Key.H to 'h'.code,
                    Key.E to 'e'.code,
                    Key.Spacebar to ' '.code,
                    Key.W to 'w'.code,
                    Key.H to 'h'.code,
                    Key.O to 'o'.code,
                    Key.Backspace to '\b'.code,
                    Key.A to 'a'.code,
                )
                for ((key, cp) in keys) {
                    assertTrue(
                        dispatchWindowKey(
                            app = s.app,
                            typing = false,
                            list = false,
                            arrows = false,
                            menuSettings = false,
                            key = key,
                            ctrl = false,
                            alt = false,
                            shift = false,
                            meta = false,
                            utf16CodePoint = cp,
                        ),
                    )
                }
            }
            assertTrue("Space before Omnibox attaches must not toggle play/pause", s.player.state.value.playing)
            assertEquals("the wha", s.app.pendingSearchText)

            s.render(6)
            assertEquals("", s.app.pendingSearchText)
            assertEquals("the wha", s.app.search?.text)
            assertTrue(
                "Omnibox field must receive focus after flush",
                s.nodes(merged = true).any {
                    it.config.contains(SemanticsProperties.EditableText) &&
                        it.name() == "Search" &&
                        it.config.getOrNull(SemanticsProperties.Focused) == true
                },
            )
        }
    }

    @Test(timeout = 120_000)
    fun omniboxOpenSearchDuringSettingsTransitionWithMotionFocusesOverlayField() {
        A11yScene(folder.newFolder(), reduceMotion = false).use { s ->
            s.onUi {
                s.app.openSettings("appearance")
                s.app.openSearch()
            }
            s.until { !s.app.pendingSearchFocus && s.app.searchFocusAttachments == 1 }
            s.render(4)
            assertEquals(1, s.app.searchFocusAttachments)
            assertTrue(
                "Omnibox overlay field must hold focus when opened during animated Settings entry",
                s.nodes(merged = true).any {
                    it.config.contains(SemanticsProperties.EditableText) &&
                        it.name() == "Search" &&
                        it.config.getOrNull(SemanticsProperties.Focused) == true
                },
            )
        }
    }

    @Test
    fun glassMenuRightClickPopupRestoresListFocusOnEscape() {
        val host = PopupHost()
        val listGroup = FocusRequester()
        val listRow = FocusRequester()
        var listFocused = false
        host.saveFocus = { runCatching { listGroup.saveFocusedChild() } }
        host.returnFocus = {
            if (!runCatching { listGroup.restoreFocusedChild() }.getOrDefault(false)) {
                runCatching { listGroup.requestFocus() }
            }
        }
        val scene = ImageComposeScene(600, 400, Density(1f)) {
            val haze = rememberHazeState()
            ProvideWindowLook(reduceMotion = true, focus = FocusVisibility(keyboard = false)) {
                CompositionLocalProvider(LocalTyping provides TypingState(), LocalPopups provides host) {
                    Box(Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .size(200.dp)
                                .focusRequester(listGroup)
                                .focusGroup()
                                .focusRequester(listRow)
                                .onFocusChanged { listFocused = it.hasFocus }
                                .focusable(),
                        )
                        PopupLayer(host, haze)
                    }
                }
            }
        }
        try {
            var now = 16_000_000L
            fun pump(frames: Int = 5) {
                repeat(frames) {
                    scene.render(now).close()
                    now += 16_000_000L
                }
            }
            pump()
            runCatching { listRow.requestFocus() }
            pump()
            assertTrue(listFocused)

            host.showAt(IntOffset(80, 80)) { }
            pump(6)
            assertFalse("Popup takes keyboard focus to handle menu keys", listFocused)

            host.dismiss()
            pump(6)
            assertTrue("Escape after right-click popup must restore list focus", listFocused)
        } finally {
            scene.close()
        }
    }

    @Test
    fun scrubberHoldingTargetPreventsSnapbackAndSuppressesFalseBackwardWrap() {
        var delayedPos by mutableFloatStateOf(0.15f)
        val snapScene = ImageComposeScene(800, 80, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    Scrubber(
                        fraction = { delayedPos },
                        onSeek = { },
                        color = Color.White,
                        trackColor = Color.Black,
                    )
                }
            }
        }
        try {
            var now = 16_000_000L
            repeat(4) {
                snapScene.render(now).close()
                now += 16_000_000L
            }
            snapScene.sendPointerEvent(PointerEventType.Move, Offset(120f, 12f))
            snapScene.sendPointerEvent(PointerEventType.Press, Offset(120f, 12f), buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            snapScene.sendPointerEvent(PointerEventType.Move, Offset(145f, 12f), buttons = PointerButtons(isPrimaryPressed = true))
            snapScene.sendPointerEvent(PointerEventType.Move, Offset(560f, 12f), buttons = PointerButtons(isPrimaryPressed = true))
            snapScene.sendPointerEvent(PointerEventType.Release, Offset(560f, 12f), button = PointerButton.Primary)

            snapScene.render(now).close()
            now += 16_000_000L
            val afterRelease = Bitmap.makeFromImage(snapScene.render(now))
            val midpointRed = Color(afterRelease.getColor(400, 12)).red
            assertTrue("Scrubber must hold seek target instead of snapping back (red=$midpointRed)", midpointRed > 0.8f)
        } finally {
            snapScene.close()
        }

        var immediatePos by mutableFloatStateOf(0.95f)
        val wrapScene = ImageComposeScene(800, 80, Density(1f)) {
            ProvideWindowLook(reduceMotion = false) {
                CompositionLocalProvider(LocalReduceMotion provides false) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        Scrubber(
                            fraction = { immediatePos },
                            onSeek = { immediatePos = it },
                            color = Color.White,
                            trackColor = Color.Black,
                        )
                    }
                }
            }
        }
        try {
            var now = 16_000_000L
            repeat(4) {
                wrapScene.render(now).close()
                now += 16_000_000L
            }
            wrapScene.sendPointerEvent(PointerEventType.Move, Offset(40f, 12f))
            wrapScene.sendPointerEvent(PointerEventType.Press, Offset(40f, 12f), buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            wrapScene.sendPointerEvent(PointerEventType.Release, Offset(40f, 12f), button = PointerButton.Primary)

            val settled = Bitmap.makeFromImage(wrapScene.render(now))
            now += 16_000_000L
            assertTrue("Seek target at x=20 must stay filled white", Color(settled.getColor(20, 12)).red > 0.8f)

            repeat(12) { frame ->
                val bmp = Bitmap.makeFromImage(wrapScene.render(now))
                now += 16_000_000L
                for (x in listOf(300, 450, 600, 720)) {
                    val red = Color(bmp.getColor(x, 12)).red
                    assertTrue("Backward seek must not trigger wrap sweep at frame=$frame x=$x (red=$red)", red < 0.2f)
                }
            }
        } finally {
            wrapScene.close()
        }
    }
}
