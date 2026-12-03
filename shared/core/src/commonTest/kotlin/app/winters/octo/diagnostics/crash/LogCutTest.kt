package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogCutTest {
    private val table = HeadingTable.parse(
        """{"version":1,"total":58000,"budgets":{"head":60,"crash":100,"history":80},
        "cut":{"rest":"(cut rest)","older":"(older cut)"},
        "headings":{"Server:":"head","Crash:":"crash","Other threads:":"crash","Last launches (newest last):":"history","Log (newest last):":"log"}}""",
    )!!

    private fun cost(line: String): Long = line.length.toLong() + 1

    @Test
    fun aTextThatFitsComesBackWholeWithTrailingBreaksDropped() {
        val text = "h1\nh2\n\nCrash:\nc1\nc2\n\nLog (newest last):\nm1\nm2\nm3"
        assertEquals(text, LogCut.cut(text, 1_000, table))
        assertEquals(text, LogCut.cut("$text\n\n", 1_000, table))
    }

    @Test
    fun onlyALineExactlyEqualToAHeadingStartsASection() {
        val text = "Crash:\nCaused by: x\nBacktrace:\nLog (newest last):\nL:\nm1"
        assertEquals(text, LogCut.cut(text, 1_000, table))
        val spaced = "Crash: \nnot a heading\nCrash:\nreal"
        assertEquals(spaced, LogCut.cut(spaced, 1_000, table))
    }

    @Test
    fun aTextWithNoHeadingGetsTheWholeBudget() {
        val text = (1..40).joinToString("\n") { "plain line $it" }
        val out = LogCut.cut(text, 300, table)
        assertTrue(out.split('\n').sumOf { cost(it) } <= 301)
        assertTrue(out.endsWith("\n(cut rest)"))
        assertTrue(out.startsWith("plain line 1\nplain line 2\n"))
        assertTrue(out.split('\n').size > 10)
    }

    @Test
    fun anOverlongFirstLineIsCutInsideItNeverInsideAPair() {
        val out = LogCut.cut("x".repeat(500), 100, table)
        val lines = out.split('\n')
        assertEquals("(cut rest)", lines.last())
        assertEquals(2, lines.size)
        assertEquals(100 - 11 - 1, lines[0].length)
        val wide = LogCut.cut("🎵".repeat(100), 41, table)
        val first = wide.split('\n').first()
        assertEquals(0, first.length % 2)
        assertTrue(first.codePoints().toArray().all { it == 0x1F3B5 })
    }

    @Test
    fun eachRoleKeepsToItsBudgetInDocumentOrder() {
        val head = (1..10).joinToString("\n") { "head line %02d".format(it) }
        val withHead = LogCut.cut("$head\n\nCrash:\nboom\n\nLog (newest last):\nm1\nm2", 10_000, table)
        val headPart = withHead.split("\nCrash:").first().split('\n')
        assertTrue(headPart.sumOf { cost(it) } <= 60)
        assertEquals("(cut rest)", headPart.last())
        assertTrue(withHead.contains("\nCrash:\nboom\n"))
        assertTrue(withHead.endsWith("Log (newest last):\nm1\nm2"))

        val crash = (1..30).joinToString("\n") { "frame %02d".format(it) }
        val withCrash = LogCut.cut("Crash:\n$crash\nOther threads:\nt1\n\nLog (newest last):\nm1", 10_000, table)
        val crashPart = withCrash.split("\nLog (newest last):").first().split('\n')
        assertTrue(crashPart.sumOf { cost(it) } <= 100)
        assertFalse(withCrash.contains("Other threads:"))
        assertTrue(withCrash.contains("(cut rest)"))

        val launches = (1..12).joinToString("\n") { "launch number %02d".format(it) }
        val withHistory = LogCut.cut("Last launches (newest last):\n$launches\n\nLog (newest last):\nm1", 10_000, table)
        val historyPart = withHistory.split("\nLog (newest last):").first().split('\n')
        assertTrue(historyPart.sumOf { cost(it) } <= 80)
        assertTrue(withHistory.startsWith("Last launches (newest last):\nlaunch number 01\n"))
    }

    @Test
    fun theLogKeepsItsNewestLinesAfterACutLine() {
        val text = "Log (newest last):\n" + (1..6).joinToString("\n") { "line$it" }
        val budget = cost("Log (newest last):") + cost("(older cut)") + 3 * cost("line1")
        assertEquals("Log (newest last):\n(older cut)\nline4\nline5\nline6", LogCut.cut(text, budget, table))
        val single = "Log (newest last):\nabcdefghijklmnopqrst"
        val tail = cost("Log (newest last):") + cost("(older cut)") + 6
        assertEquals("Log (newest last):\n(older cut)\npqrst", LogCut.cut(single, tail, table))
        assertEquals(text, LogCut.cut(text, 10_000, table))
        assertEquals("Log (newest last):", LogCut.cut(text, cost("Log (newest last):") + 3, table))
        assertEquals("", LogCut.cut(text, 5, table))
    }

    @Test
    fun theLogGetsWhatTheOtherRolesLeave() {
        val crash = (1..40).joinToString("\n") { "frame %02d".format(it) }
        val log = (1..40).joinToString("\n") { "memory %02d".format(it) }
        val out = LogCut.cut("Log (newest last):\n$log\n\nCrash:\n$crash", 300, table)
        assertTrue(out.split('\n').sumOf { cost(it) } <= 301)
        assertTrue(out.indexOf("Log (newest last):") < out.indexOf("\nCrash:"))
        assertTrue(out.contains("memory 40"))
        assertFalse(out.contains("memory 01"))
    }
}
