package app.winters.octo.desktop.pages

import app.winters.octo.desktop.system.IssueLookup
import app.winters.octo.diagnostics.crash.CrashState
import app.winters.octo.diagnostics.crash.IssueDraft
import app.winters.octo.diagnostics.crash.DraftInput
import org.junit.Assert.assertEquals
import org.junit.Test

class ReportFlowTest {
    private val draft = IssueDraft.build(
        DraftInput("desktop", "windows", "crash", "Desktop (Windows) 1.14.0: X in Y", "m", listOf("a"), 1, "2026-12-03", "2026-12-03", listOf("1.14.0"), "1.14.0", "1140", "Windows 11", "a1b2c3d4e5f60718", "log"),
    )

    @Test
    fun theDetailsAreCopiedBeforeTheSearchAndTheSheetAndNoNewIssueOpensForAnExistingOne() {
        val events = ArrayList<String>()
        reportFlow(draft, { events += "copy"; true }, { events += "lookup"; IssueLookup.Open(5, "https://github.com/o/r/issues/5") }, { events += "open $it" }) { n, _, copied -> events += "sheet $n $copied" }
        assertEquals(listOf("copy", "lookup", "sheet 5 true"), events)
    }

    @Test
    fun aClosedMatchOpensANewIssueThatLooksLikeIt() {
        val opened = ArrayList<String>()
        reportFlow(draft, { true }, { IssueLookup.LooksLike(6) }, { opened += it }) { _, _, _ -> error("no sheet") }
        assertEquals(listOf(IssueDraft.looksLikeUrl(draft, "6", false)), opened)
        val none = ArrayList<String>()
        reportFlow(draft, { false }, { IssueLookup.None }, { none += it }) { _, _, _ -> error("no sheet") }
        assertEquals(listOf(draft.urlNoCopy), none)
    }

    @Test
    fun theExistingIssueSheetUsesThePlansWords() {
        assertEquals(
            "This crash is already on GitHub as #12. The crash details are on your clipboard. Open #12 and paste them as a comment.",
            existingIssueWords(12, true),
        )
    }
}

class CrashWordsTest {
    @Test
    fun crashStateWordsUseThePlansStrings() {
        assertEquals("Waiting a moment", crashStateWords(CrashState.Held, "Home"))
        assertEquals("Waiting to send", crashStateWords(CrashState.Waiting, "Home"))
        assertEquals("Sent to Home", crashStateWords(CrashState.Sent, "Home"))
        assertEquals("Not sent (the server refused it)", crashStateWords(CrashState.Refused, "Home"))
        assertEquals("Home needs an Octo update to take these", crashStateWords(CrashState.ServerTooOld, "Home"))
        assertEquals("Your server needs an Octo update to take these", crashStateWords(CrashState.ServerTooOld, ""))
        assertEquals("Kept on this device", crashStateWords(CrashState.Kept, "Home"))
        assertEquals("Couldn't send, kept on this device", crashStateWords(CrashState.GaveUp, "Home"))
    }
}
