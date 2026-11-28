package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsScrubTest {
    // The first block of scrub-cases.txt: the known values every case uses.
    private fun needles(block: List<String>): ScrubNeedles {
        val servers = ArrayList<String>()
        val users = ArrayList<String>()
        var packageName: String? = null
        for (line in block) {
            when (line.substringBefore(": ")) {
                "server" -> servers.add(BugDetailsFiles.value(line, "server"))
                "user" -> users.add(BugDetailsFiles.value(line, "user"))
                "package" -> packageName = BugDetailsFiles.value(line, "package")
                else -> error("unknown needle line: $line")
            }
        }
        return ScrubNeedles(servers, users, checkNotNull(packageName) { "the needles block names no package" })
    }

    // Every case of the shared file, each failure listed.
    @Test
    fun everySharedCaseScrubsAsWritten() {
        val blocks = BugDetailsFiles.blocks("scrub-cases.txt")
        val needles = needles(blocks.first())
        val cases = blocks.drop(1)
        assertTrue("cases: ${cases.size}", cases.size >= 30)
        val failures = cases.mapNotNull { case ->
            assertEquals("a case is two lines: $case", 2, case.size)
            val input = BugDetailsFiles.value(case[0], "in")
            val expected = BugDetailsFiles.value(case[1], "out")
            val actual = DetailsScrub.line(input, needles)
            if (actual == expected) null else "in: $input\n  want: $expected\n  got:  $actual"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // Without known values a user name stays: the fixed sections run this way.
    @Test
    fun noNeedlesLeaveKnownValuesAlone() {
        assertEquals("signed in as brandon_w", DetailsScrub.line("signed in as brandon_w", null))
        assertEquals("<address> as brandon_w", DetailsScrub.line("https://music.example.com/x as brandon_w", null))
    }

    // A known value equal to a mark's word leaves the mark whole.
    @Test
    fun aKnownValueEqualToAMarkWordLeavesTheMarkAlone() {
        val needles = ScrubNeedles(servers = emptyList(), users = listOf("email"), packageName = "app.winters.octo")
        assertEquals("mail <email> and <user>", DetailsScrub.line("mail name@example.com and email", needles))
    }

    // Changed known values take effect on the next line.
    @Test
    fun newNeedlesAreUsedAtOnce() {
        val first = ScrubNeedles(listOf("music.example.com"), emptyList(), "app.winters.octo")
        val second = ScrubNeedles(listOf("den.example.net"), emptyList(), "app.winters.octo")
        assertEquals("host <server>", DetailsScrub.line("host music.example.com", first))
        assertEquals("host music.example.com", DetailsScrub.line("host music.example.com", second))
        assertEquals("host <server>", DetailsScrub.line("host den.example.net", second))
    }
}
