package app.winters.octo.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import app.winters.octo.diagnostics.T0
import app.winters.octo.diagnostics.crash.CrashRecord
import app.winters.octo.diagnostics.crash.CrashState
import app.winters.octo.diagnostics.reportOf
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class CrashReportSheetTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val shown = mutableStateOf<CrashRow?>(null)
    private val taps = mutableListOf<String>()

    private fun row(state: CrashState = CrashState.Kept, top: List<String> = listOf("at app.winters.octo.player.Engine.start")): CrashRow {
        val record = CrashRecord(report = reportOf("crash", "k1", T0, top = top), serverId = "s1", state = state)
        return CrashRow(record, CrashReportsWords.state(record, "Home"), "Dec 3, 10:00 AM")
    }

    private fun show(row: CrashRow, canSend: Boolean = false, copyFailed: Boolean = false, fontScale: Float = 1f) {
        shown.value = row
        ui.compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                PageLocals {
                    Box(Modifier.fillMaxSize()) {
                        CrashReportSheet(
                            row = shown.value,
                            label = "Home",
                            canSend = canSend,
                            sending = false,
                            copyFailed = copyFailed,
                            onReport = { taps += "report" },
                            onCopy = { taps += "copy" },
                            onShare = { taps += "share" },
                            onSend = { taps += "send" },
                            onRemove = { taps += "remove" },
                            onDismiss = { shown.value = null },
                        )
                    }
                }
            }
        }
        ui.compose.waitForIdle()
    }

    private fun has(text: String) = ui.compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun tap(text: String) {
        ui.compose.onNodeWithText(text, useUnmergedTree = true).performClick()
        ui.compose.waitForIdle()
    }

    @Test
    fun theSheetShowsTheTitleTheStateAndTheActions() {
        val row = row()
        show(row, canSend = true)
        assertTrue(has(row.record.report.title))
        assertTrue(has("Dec 3, 10:00 AM · Kept on this phone"))
        listOf("Report on GitHub", "Copy details", "Share log file", "Send to Home", "Remove").forEach { assertTrue(it, has(it)) }
    }

    @Test
    fun sendToTheServerIsHiddenWhenItIsNotAllowed() {
        show(row(), canSend = false)
        assertFalse(has("Send to Home"))
    }

    @Test
    fun eachButtonSaysItsOwnActionOnce() {
        show(row(), canSend = true)
        tap("Report on GitHub")
        tap("Copy details")
        tap("Share log file")
        tap("Send to Home")
        assertEquals(listOf("report", "copy", "share", "send"), taps)
    }

    @Test
    fun removeAsksTheCallerAndDoesNotCloseTheSheetByItself() {
        show(row())
        tap("Remove")
        assertEquals(listOf("remove"), taps)
        assertTrue(has("Report on GitHub"))
    }

    @Test
    fun theWholeTextStaysBehindShowEverythingUntilAsked() {
        show(row())
        assertFalse(has("Octo 1.13.0 (113)"))
        // The line sits below the sheet's first view on a small screen.
        ui.compose.onNodeWithText("Show everything", useUnmergedTree = true).performScrollTo().performClick()
        ui.compose.waitForIdle()
        assertTrue(has("Octo 1.13.0 (113)"))
    }

    @Test
    fun aCopyThatFailedSaysSo() {
        show(row(), copyFailed = true)
        assertTrue(has(CrashReportsWords.COPY_FAILED))
    }

    @Test
    fun theButtonsStayInViewWithLargeTextAndAManyLineStack() {
        val top = (1..24).map { "at app.winters.octo.player.Engine.method$it(Engine.kt:$it)" }
        show(row(top = top), canSend = true, fontScale = 2f)
        ui.compose.onNodeWithText("Report on GitHub", useUnmergedTree = true).assertIsDisplayed()
        ui.compose.onNodeWithText("Remove", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(ui.compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty())
        val report = ui.compose.onNodeWithText("Report on GitHub", useUnmergedTree = true).getBoundsInRoot()
        val remove = ui.compose.onNodeWithText("Remove", useUnmergedTree = true).getBoundsInRoot()
        assertTrue("Report on GitHub is above Remove", report.top < remove.top)
    }

    @Test
    fun noTitleIsEverCutByAnEllipsisOrALineLimit() {
        val text = File(File(System.getProperty("octo.mainSources")!!), "app/winters/octo/ui/settings/CrashReportsPage.kt").readLines()
            .joinToString("\n") { it.substringBefore("//") }.lowercase()
        listOf("maxlines", "textoverflow", "ellipsis", "softwrap = false").forEach { assertFalse("CrashReportsPage.kt holds $it", it in text) }
    }
}
