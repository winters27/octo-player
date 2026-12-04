package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.crash.NeedleCandidates
import app.winters.octo.diagnostics.crash.Needles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class DetailsScrubTest {
    private class Profile(
        val mode: String,
        val servers: List<String>,
        val users: List<String>,
        val folders: List<String>,
        val headings: Set<String>,
    ) {
        fun config() = ScrubConfig(
            needles = servers.map { "server:$it" } + users.map { "user:$it" },
            folders = folders,
            headings = headings,
        )
    }

    private fun readProfile(block: List<String>): Profile {
        val servers = ArrayList<String>()
        val users = ArrayList<String>()
        val folders = ArrayList<String>()
        val headings = LinkedHashSet<String>()
        var mode = "app"
        for (line in block.drop(1)) {
            when (line.substringBefore(": ")) {
                "server" -> servers.add(BugDetailsFiles.value(line, "server"))
                "user" -> users.add(BugDetailsFiles.value(line, "user"))
                "folder" -> folders.add(BugDetailsFiles.value(line, "folder"))
                "heading" -> headings.add(BugDetailsFiles.value(line, "heading"))
                "mode" -> mode = BugDetailsFiles.value(line, "mode")
                else -> error("unknown profile line: $line")
            }
        }
        return Profile(mode, servers, users, folders, headings)
    }

    private fun filterCase(block: List<String>): String? {
        fun all(label: String) = block.filter { it.startsWith("$label: ") }.map { BugDetailsFiles.value(it, label) }
        val model = all("filter-model").firstOrNull() ?: ""
        val osId = all("filter-os-id").firstOrNull()
        val entries = Needles.from(
            NeedleCandidates(all("filter-server"), all("filter-user"), all("filter-device"), all("filter-computer")),
            model,
            osId,
        )
        val servers = entries.filter { it.startsWith("server:") }.map { it.removePrefix("server:") }
        val users = entries.filter { it.startsWith("user:") }.map { it.removePrefix("user:") }
        val wantServers = all("keep-server")
        val wantUsers = all("keep-user")
        return if (servers == wantServers && users == wantUsers) null else "filter $block\n  got servers $servers users $users"
    }

    @Test
    fun everySharedAppCaseScrubsAsWritten() {
        val failures = ArrayList<String>()
        var profile = Profile("app", emptyList(), emptyList(), emptyList(), emptySet())
        var ran = 0
        for (block in BugDetailsFiles.blocks("scrub-cases.txt")) {
            val head = block.first().substringBefore(": ")
            when {
                head == "profile" -> profile = readProfile(block)
                head.startsWith("filter-") -> filterCase(block)?.let { failures.add(it) }.also { ran++ }
                profile.mode != "app" -> Unit
                head == "in" -> {
                    check(block.size == 2) { "a case is two lines: $block" }
                    val input = BugDetailsFiles.value(block[0], "in")
                    val want = BugDetailsFiles.value(block[1], "out")
                    val got = DetailsScrub.text(input, profile.config())
                    if (got != want) failures.add("in: $input\n  want: $want\n  got:  $got")
                    ran++
                }
                head == "in-lines" -> {
                    check(block.size == 2) { "a case is two lines: $block" }
                    val input = BugDetailsFiles.decode(BugDetailsFiles.value(block[0], "in-lines"))
                    val want = BugDetailsFiles.decode(BugDetailsFiles.value(block[1], "out-lines"))
                    val got = DetailsScrub.text(input, profile.config())
                    if (got != want) failures.add("in-lines: ${block[0]}\n  want: $want\n  got:  $got")
                    ran++
                }
                head.startsWith("keep-") -> Unit
                else -> error("unknown block: $block")
            }
        }
        assertTrue("app cases run: $ran", ran >= 100)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun theSharedCaseFileIsThePinnedOne() {
        val text = BugDetailsFiles.text("scrub-cases.txt")
        val hex = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        assertEquals(BugDetailsFiles.text("scrub-cases.txt.sha256").trim().substringBefore(' '), hex)
        assertEquals("69e1beb945965e6ad467f0167afb83ba0164ef561cfe36d25a725c1d70605a9f", hex)
        assertTrue(!text.contains('\r'))
    }

    @Test
    fun noNeedlesLeaveKnownValuesAlone() {
        assertEquals("signed in as brandon_w", DetailsScrub.text("signed in as brandon_w"))
        assertEquals("<address> as brandon_w", DetailsScrub.text("https://music.example.com/x as brandon_w"))
    }

    @Test
    fun aKnownValueEqualToAMarkWordLeavesTheMarkAlone() {
        val needles = ScrubNeedles(servers = emptyList(), users = listOf("email"), packageName = "app.winters.octo")
        assertEquals("mail <email> and <user>", DetailsScrub.text("mail name@example.com and email", needles))
    }

    @Test
    fun newNeedlesAreUsedAtOnce() {
        val first = ScrubNeedles(listOf("music.example.com"), emptyList(), "app.winters.octo")
        val second = ScrubNeedles(listOf("den.example.net"), emptyList(), "app.winters.octo")
        assertEquals("host <server>", DetailsScrub.text("host music.example.com", first))
        assertEquals("host music.example.com", DetailsScrub.text("host music.example.com", second))
        assertEquals("host <server>", DetailsScrub.text("host den.example.net", second))
        assertEquals("host <server>", DetailsScrub.text("host music.example.com", first))
    }

    @Test
    fun aPackagePartIsNeverAKnownValue() {
        val needles = ScrubNeedles(servers = emptyList(), users = listOf("musicbox", "brandon_w"), packageName = "app.musicbox.octo")
        assertEquals(listOf("user:brandon_w"), needles.entries)
        assertEquals("app.musicbox.octo.Main by <user>", DetailsScrub.text("app.musicbox.octo.Main by brandon_w", needles))
    }

    @Test
    fun aLineTheRegexEngineCannotFinishBecomesTheRemovedLine() {
        assertEquals(DetailsScrub.REMOVED, DetailsScrub.guarded { throw StackOverflowError() })
        assertEquals("kept", DetailsScrub.guarded { "kept" })
    }

    @Test
    fun everyLineBreakKindEndsALineAndTheResultUsesLf() {
        val text = "a\r\nb\rc\u0085d e f\ng"
        assertEquals("a\nb\nc\nd\ne\nf\ng", DetailsScrub.text(text))
        assertEquals("a\u000Cb", DetailsScrub.text("a\u000Cb"))
    }

    @Test
    fun aVeryLongLineOfPathsFinishesInSeconds() {
        val line = "/home/a /home/b ".repeat(4_000)
        val started = System.nanoTime()
        val out = DetailsScrub.text(line)
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue("took $seconds s", seconds < 8.0)
        assertTrue(out.isNotEmpty())
    }

    @Test
    fun eachPathRuleSearchesAgainOnlyAfterTheScanPassesItsMatch() {
        // 4,000 fixed paths, each ending at its comma, then one folder path at
        // the very end: the folder rule's one match is kept, not searched for
        // again at every path.
        val line = "/home/a, ".repeat(4_000) + "/mnt/storage/Music Library/x"
        val searches = DetailsScrub.pathScanSearches(line, ScrubConfig(folders = listOf("/mnt/storage/Music Library")))
        // About one search per path; a scan that searched every rule at every
        // path would run about twice that.
        assertTrue("searched $searches times", searches in 4_001..4_100)
    }
}
