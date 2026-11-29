package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.BugDetailsFiles.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BugDetailsTest {
    private fun inputs(): BugDetailsInput {
        val root = Json.parseToJsonElement(BugDetailsFiles.text("phone-inputs.json")).jsonObject
        val needles = root.getValue("needles").jsonObject
        return BugDetailsInput(
            version = root.str("version"),
            build = root.str("build"),
            system = root.str("system"),
            upMinutes = root.getValue("upMinutes").jsonPrimitive.long,
            memoryNow = BugDetailsFiles.pairs(root["memoryNow"]),
            settings = BugDetailsFiles.pairs(root["settings"]),
            launches = root.getValue("launches").jsonArray.map { BugDetailsFiles.launch(it)!! },
            exits = BugDetailsFiles.exits(root["exits"]),
            logLines = root.getValue("logLines").jsonArray.map { it.jsonPrimitive.content },
            crash = root.str("crash"),
            needles = ScrubNeedles(
                servers = needles.getValue("servers").jsonArray.map { it.jsonPrimitive.content },
                users = needles.getValue("users").jsonArray.map { it.jsonPrimitive.content },
                packageName = needles.str("package")!!,
            ),
        )
    }

    private fun linesOf(text: String): List<String> = text.split('\n').dropLast(1)

    // The inputs give the hand-written golden line for line: the newest ten
    // launches with their verdicts, the exits added up and ordered front then
    // back with the 0 left out, the last 200 log lines and the crash text
    // scrubbed with the known values.
    @Test
    fun theTextIsTheHandWrittenGolden() {
        val text = BugDetails.text(inputs())
        assertTrue("one final LF", text.endsWith("\n") && !text.endsWith("\n\n"))
        val expected = BugDetailsFiles.lines("phone-golden.txt")
        val actual = linesOf(text)
        for (i in 0 until maxOf(expected.size, actual.size)) {
            assertEquals("line ${i + 1}", expected.getOrNull(i), actual.getOrNull(i))
        }
    }

    @Test
    fun theSettingsNamesAreTheSharedFile() {
        assertEquals(BugDetailsFiles.lines("settings-names.txt"), BugDetails.SETTINGS_NAMES)
        assertEquals(15, BugDetails.SETTINGS_NAMES.size)
    }

    // A megabyte of log lines and a 2 MB crash still give a file under 512 KB:
    // 200 log lines, and the crash cut at 256 KB with the cut line last.
    @Test
    fun theFileStaysUnder512KbWithTheCrashCut() {
        val log = List(10_000) { "2026-11-27T10:09:19 min=$it footprint=310 available=1840 app=front playing=yes tap=412 rss=402 java=38 native=61" }
        val frame = "    at app.winters.octo.playback.QueueWindow.trim(QueueWindow.kt:1365)"
        val crash = List(30_000) { frame }.joinToString("\n")
        val launches = List(12) { LaunchFacts("2026-11-2${it % 8}T10:00:00", "foreground", "active", 60, 300, current = it == 11) }
        val text = BugDetails.text(inputs().copy(logLines = log, crash = crash, launches = launches))
        val bytes = text.encodeToByteArray().size
        assertTrue("file is $bytes bytes", bytes < 512 * 1024)
        assertTrue(text.endsWith("\n(cut at 256 KB)\n"))
        val head = text.substringBefore("\nLast crash (raw):\n")
        assertTrue("lines 1 to 8 are ${head.length} bytes", head.encodeToByteArray().size < 30 * 1024)
        val crashPart = text.substringAfter("\nLast crash (raw):\n").removeSuffix("(cut at 256 KB)\n")
        assertTrue(crashPart.encodeToByteArray().size <= BugDetails.CRASH_CAP_BYTES)
        assertTrue(crashPart.endsWith("$frame\n"))
        assertEquals(BugDetails.LOG_LINES_KEPT, linesOf(text).count { it.contains(" min=") })
        assertEquals(BugDetails.LAUNCHES_KEPT, linesOf(text).count { it.contains(" kind=foreground ended=") })
    }

    // A crash whose first line alone passes the cap is cut inside that line.
    @Test
    fun aCrashLineLongerThanTheCapIsCutInsideIt() {
        val text = BugDetails.text(inputs().copy(crash = "ab ".repeat(100_000)))
        val crashLines = linesOf(text.substringAfter("\nLast crash (raw):\n"))
        assertEquals(2, crashLines.size)
        assertTrue(crashLines[0].encodeToByteArray().size <= BugDetails.CRASH_CAP_BYTES - 1)
        assertEquals("(cut at 256 KB)", crashLines[1])
    }

    // Nothing read: the header values and settings say unknown, Memory now
    // says ?, and each section says none reported.
    @Test
    fun nothingReadSaysUnknownAndNoneReported() {
        val empty = BugDetailsInput(
            version = null, build = null, system = null, upMinutes = null,
            memoryNow = emptyList(), settings = emptyList(), launches = emptyList(), exits = emptyList(),
            logLines = emptyList(), crash = null, needles = ScrubNeedles(emptyList(), emptyList(), "app.winters.octo"),
        )
        val expected = listOf(
            "Octo unknown (unknown)",
            "unknown",
            "Up for unknown",
            "Memory now: ?",
            "Settings: " + BugDetails.SETTINGS_NAMES.joinToString(", ") { "$it=unknown" },
            "",
            "Last launches (newest last):",
            "none reported",
            "",
            "Exits (last report):",
            "none reported",
            "",
            "Memory log (newest last):",
            "none reported",
            "",
            "Last crash (raw):",
            "none reported",
        )
        assertEquals(expected, linesOf(BugDetails.text(empty)))
    }

    // A section left out is not written at all, its heading included, and
    // the rest of the text stays as it was.
    @Test
    fun aSectionLeftOutIsNotWrittenAtAll() {
        val input = inputs()
        val whole = linesOf(BugDetails.text(input))
        val noCrash = linesOf(BugDetails.text(input.copy(leftOut = setOf(BugDetailsSection.Crash))))
        val crashAt = whole.indexOf("Last crash (raw):")
        assertTrue(crashAt > 0)
        assertEquals(whole.subList(0, crashAt - 1), noCrash)
        val noLaunches = linesOf(BugDetails.text(input.copy(leftOut = setOf(BugDetailsSection.Launches))))
        val launchesAt = whole.indexOf("Last launches (newest last):")
        val exitsAt = whole.indexOf("Exits (last report):")
        assertEquals(whole.subList(0, launchesAt - 1) + whole.subList(exitsAt - 1, whole.size), noLaunches)
        val all = setOf(BugDetailsSection.Launches, BugDetailsSection.Exits, BugDetailsSection.MemoryLog, BugDetailsSection.Crash)
        assertEquals(whole.take(5), linesOf(BugDetails.text(input.copy(leftOut = all))))
    }

    // The known values are replaced only in the memory log and the crash text;
    // the settings and the other fixed lines keep their words.
    @Test
    fun knownValuesStayOutOfTheFixedSections() {
        val needles = ScrubNeedles(servers = listOf("large"), users = emptyList(), packageName = "app.winters.octo")
        val text = BugDetails.text(inputs().copy(needles = needles, logLines = listOf("cache large"), crash = "kept large"))
        assertTrue(text.contains("song cache=large"))
        assertTrue(text.contains("\ncache <server>\n"))
        assertTrue(text.contains("\nkept <server>\n"))
    }

    @Test
    fun noExitAboveZeroReadsNoneReported() {
        assertEquals(listOf("none reported"), BugDetails.exitLines(listOf(ExitCount("front", "normal", 0), ExitCount("back", "watchdog", 0))))
    }
}
