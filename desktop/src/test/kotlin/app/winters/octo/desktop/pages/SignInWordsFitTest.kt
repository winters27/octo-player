package app.winters.octo.desktop.pages

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import app.winters.octo.connection.GatewayWords
import app.winters.octo.connection.SignInWords
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.subsonic.gateway.Gateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// The shared sign-in words as the desktop page lays them out: Advanced's
// line keeps to one line, and the pointer under Sign in, which wraps, never
// ends a line on one word.
class SignInWordsFitTest {
    @get:Rule val folder = TemporaryFolder()

    // How the node showing exactly `words` lays them out.
    private fun A11yScene.laidOut(words: String): TextLayoutResult {
        val node = nodes().first { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == words } == true }
        val laid = mutableListOf<TextLayoutResult>()
        onUi { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid) }
        return laid.single()
    }

    // The words on a layout's last line.
    private fun TextLayoutResult.lastLineWords(): List<String> {
        val last = lineCount - 1
        return layoutInput.text.text.substring(getLineStart(last), getLineEnd(last)).split(' ', ' ').filter { it.isNotBlank() }
    }

    // The page draws in the system's own face, and the line keeps to one
    // line on the card's 358 in every one of them: Segoe UI, and Linux's
    // wider DejaVu Sans and Noto Sans. Red with the five names the line used
    // to list ("Sign-in page, home address, method, headers, certificate"):
    // about 368 wide in DejaVu Sans, "headers, certificate" on a second line.
    @Test(timeout = 120_000)
    fun advancedsLineKeepsToOneLineOnThePage() {
        A11yScene(folder.newFolder(), reduceMotion = true, signedOut = true).use { s ->
            s.settle(600).close()
            val line = s.laidOut(SignInWords.ADVANCED_LINE)
            assertEquals("${line.lineCount} lines, the last ${line.lastLineWords()}", 1, line.lineCount)
        }
    }

    // The page's own lines that wrap in Linux's wider faces (the intro at
    // 130%, Remember password's line at 100% in DejaVu Sans) keep their last
    // two words together with one no-break space, there and nowhere else.
    // Red when one is lost ("works." or "itself." alone on a line).
    @Test
    fun thePagesWrappingLinesKeepTheirLastTwoWordsTogether() {
        val glue = Char(0xA0)
        for (line in listOf(SIGN_IN_KINDS,rememberCaption(true), rememberCaption(false))) {
            assertEquals(line, 1, line.count { it == glue })
            assertTrue(line, line.lastIndexOf(' ') < line.indexOf(glue))
        }
    }

    // In the face in use, the intro and Remember password's line never end a
    // line on one word, at 100% and at 130%.
    @Test(timeout = 120_000)
    fun theIntroAndRemembersLineNeverEndALineOnOneWord() {
        for (scale in listOf(1f, 1.3f)) {
            A11yScene(folder.newFolder(), reduceMotion = true, signedOut = true, textScale = scale).use { s ->
                s.settle(600).close()
                for (words in listOf(SIGN_IN_INTRO, SIGN_IN_KINDS,rememberCaption(true))) {
                    val laid = s.laidOut(words)
                    assertTrue("$scale: ${laid.lineCount} lines, the last ${laid.lastLineWords()}", laid.lineCount == 1 || laid.lastLineWords().size >= 2)
                }
            }
        }
    }

    // The pointer under Sign in, calling the sign-in page group out, wraps on
    // the page's card, its last line two words or more. Red when its last two
    // words are not kept together ("Advanced." alone).
    @Test(timeout = 120_000)
    fun thePointerNeverEndsALineOnOneWord() {
        A11yScene(folder.newFolder(), height = 1_200, reduceMotion = true, signedOut = true).use { s ->
            s.onUi {
                val form = s.app.signInForm
                form.typeAddress("https://music.example.com")
                form.result = false to GatewayWords.failure(Gateway.Authentik, false)
                form.failed(form.attemptAddress, Gateway.Authentik)
            }
            s.settle(800).close()
            val pointer = s.laidOut(GatewayWords.POINTER)
            assertTrue("${pointer.lineCount} lines, the last ${pointer.lastLineWords()}", pointer.lineCount == 1 || pointer.lastLineWords().size >= 2)
        }
    }
}
