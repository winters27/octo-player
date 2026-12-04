package app.winters.octo.ui.settings

import app.winters.octo.diagnostics.T0
import app.winters.octo.diagnostics.reportOf
import app.winters.octo.diagnostics.crash.CrashRecord
import app.winters.octo.diagnostics.crash.CrashState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val EM_DASH = Char(0x2014)

class CrashReportsWordsTest {
    private fun record(state: CrashState, server: String? = "s1", sentTo: String? = null, key: String = "k") =
        CrashRecord(report = reportOf("crash", key, T0), serverId = server, state = state, sentTo = sentTo)

    private val labels: (String?) -> String = { if (it == "s1") "Home" else "" }

    @Test
    fun everyStateHasItsWords() {
        assertEquals("Sent to Home", CrashReportsWords.state(record(CrashState.Sent, sentTo = "Home"), "Home"))
        assertEquals("Waiting to send", CrashReportsWords.state(record(CrashState.Waiting), "Home"))
        assertEquals("Home needs an Octo update to take these", CrashReportsWords.state(record(CrashState.ServerTooOld), "Home"))
        assertEquals("Kept on this phone", CrashReportsWords.state(record(CrashState.Kept), "Home"))
        assertEquals("Not sent (the server refused it)", CrashReportsWords.state(record(CrashState.Refused), "Home"))
        assertEquals("Waiting a moment", CrashReportsWords.state(record(CrashState.Held), "Home"))
        assertEquals("Couldn't send, kept on this phone", CrashReportsWords.state(record(CrashState.GaveUp), "Home"))
    }

    @Test
    fun aServerWithNoNameIsYourServer() {
        assertEquals("Your server needs an Octo update to take these", CrashReportsWords.state(record(CrashState.ServerTooOld), ""))
        assertEquals("Send to Your server", CrashReportsWords.sendTo(""))
        assertEquals("Send to Home", CrashReportsWords.sendTo("Home"))
    }

    @Test
    fun theRowsLineIsNoneYetTheSentCountOrTheNewestsState() {
        assertEquals("None yet", CrashReportsWords.subtitle(emptyList(), labels))
        val sent = record(CrashState.Sent, sentTo = "Home", key = "a")
        val sentToo = record(CrashState.Sent, sentTo = "Home", key = "b")
        assertEquals("2 sent to Home", CrashReportsWords.subtitle(listOf(sent, sentToo, record(CrashState.Kept, key = "c")), labels))
        assertEquals("Kept on this phone", CrashReportsWords.subtitle(listOf(record(CrashState.Kept), sent), labels))
        assertEquals("Waiting to send", CrashReportsWords.subtitle(listOf(record(CrashState.Waiting), sent), labels))
        assertEquals("Home needs an Octo update to take these", CrashReportsWords.subtitle(listOf(record(CrashState.ServerTooOld)), labels))
    }

    @Test
    fun theSwitchHelperNamesTheServerAndTheScrubsLimit() {
        val text = CrashReportsWords.switchHelper("Home")
        assertEquals(
            "When Octo crashes or freezes, the details go to Home's dashboard, with your user name. " +
                "Its owner can share them on GitHub to get it fixed. Addresses and file paths are taken out; " +
                "a song, artist, album or playlist name inside an error can stay.",
            text,
        )
        assertTrue(CrashReportsWords.switchHelper("").contains("Your server's dashboard"))
    }

    @Test
    fun theAlreadyOnGitHubSentenceNamesTheNumberAndTheClipboard() {
        assertEquals(
            "This crash is already on GitHub as #42. The crash details are on your clipboard. Open #42 and paste them as a comment.",
            CrashReportsWords.already(42),
        )
        assertEquals("Open #42", CrashReportsWords.openIssue(42))
    }

    @Test
    fun noWordHasADashOrAnEllipsis() {
        val words = CrashState.entries.map { CrashReportsWords.state(record(it), "Home") } + listOf(
            CrashReportsWords.ROW_TITLE, CrashReportsWords.ROW_SUMMARY, CrashReportsWords.SWITCH_TITLE, CrashReportsWords.SWITCH_SUMMARY,
            CrashReportsWords.NONE_YET, CrashReportsWords.EMPTY, CrashReportsWords.REMOVE_BODY, CrashReportsWords.COPY_FAILED,
            CrashReportsWords.switchHelper("Home"), CrashReportsWords.already(1),
        ) + CrashReportsWords.ROW_KEYWORDS + CrashReportsWords.SWITCH_KEYWORDS
        words.forEach {
            assertFalse(it, EM_DASH in it)
            assertFalse(it, "…" in it || "..." in it)
        }
    }
}
