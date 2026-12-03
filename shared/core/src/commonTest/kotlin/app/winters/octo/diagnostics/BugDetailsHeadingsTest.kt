package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.crash.CrashFixtureFiles
import app.winters.octo.diagnostics.crash.HeadingTable
import app.winters.octo.diagnostics.crash.LogRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BugDetailsHeadingsTest {
    private fun input(leftOut: Set<BugDetailsSection> = emptySet()) = BugDetailsInput(
        version = "1.14.0",
        build = "1140",
        system = "Android 15",
        upMinutes = 12,
        memoryNow = listOf("private" to "412"),
        settings = emptyList(),
        launches = listOf(LaunchFacts("2026-12-03T14:50:01", "foreground", "active", 60, 300, current = true)),
        exits = listOf(ExitCount("system", "crash", 1)),
        logLines = listOf("2026-12-03T14:59:40 private=412"),
        crash = "java.lang.IllegalStateException: boom",
        needles = ScrubNeedles(emptyList(), emptyList(), "app.winters.octo"),
        leftOut = leftOut,
    )

    @Test
    fun everyHeadingIsInTheTableWithItsRole() {
        val roles = mapOf(
            DetailsHeading.OctoDesktop to LogRole.Head,
            DetailsHeading.LastCrash to LogRole.Crash,
            DetailsHeading.Crash to LogRole.Crash,
            DetailsHeading.OtherThreads to LogRole.Crash,
            DetailsHeading.Launches to LogRole.History,
            DetailsHeading.Exits to LogRole.History,
            DetailsHeading.MemoryLog to LogRole.Log,
        )
        assertEquals(DetailsHeading.entries.toSet(), roles.keys)
        for ((heading, role) in roles) assertEquals(heading.line, role, HeadingTable.embedded.roleOf(heading.line))
    }

    @Test
    fun everyHeadingShapedLineOfABuiltTextIsInTheTable() {
        val text = BugDetails.text(input())
        val shaped = DetailsHeading.shaped(text)
        assertTrue(shaped.isNotEmpty())
        for (line in shaped) assertTrue(line, HeadingTable.embedded.roleOf(line) != null)
    }

    @Test
    fun shapedLinesAreLineOneAndLinesAfterABlank() {
        assertEquals(listOf("A:", "C:"), DetailsHeading.shaped("A:\nb:\n\nC:\nd"))
        assertEquals(emptyList<String>(), DetailsHeading.shaped("x\ny:"))
    }

    @Test
    fun aSectionLeftOutIsNotWrittenItsHeadingIncluded() {
        val whole = BugDetails.text(input())
        for (heading in listOf("Up for", "Memory now:", "Settings:", "Last launches (newest last):", "Exits (last report):", "Memory log (newest last):", "Last crash (raw):")) {
            assertTrue(heading, whole.contains(heading))
        }
        val sections = mapOf(
            BugDetailsSection.UpTime to "Up for",
            BugDetailsSection.MemoryNow to "Memory now:",
            BugDetailsSection.Settings to "Settings:",
            BugDetailsSection.Launches to DetailsHeading.Launches.line,
            BugDetailsSection.Exits to DetailsHeading.Exits.line,
            BugDetailsSection.MemoryLog to DetailsHeading.MemoryLog.line,
            BugDetailsSection.Crash to DetailsHeading.LastCrash.line,
        )
        for ((section, words) in sections) {
            val out = BugDetails.text(input(setOf(section)))
            assertFalse("$section left out still writes $words", out.contains(words))
            for ((other, otherWords) in sections) if (other != section) assertTrue("$other missing without $section", out.contains(otherWords))
        }
    }

    @Test
    fun aBuilderWritesAHeadingOnlyThroughTheEnum() {
        val flagged = literalHeadings("""val a = "Crash:"; val b = DetailsHeading.Crash.line""")
        assertEquals(listOf("Crash:"), flagged)
        val source = CrashFixtureFiles.root().resolve("shared/core/src/commonMain/kotlin/app/winters/octo/diagnostics/BugDetails.kt").readText()
        assertEquals(emptyList<String>(), literalHeadings(source))
    }

    private fun literalHeadings(source: String): List<String> =
        Regex("\"([^\"\\\\\\n]*)\"").findAll(source).map { it.groupValues[1] }.filter { it in DetailsHeading.lines }.toList()
}
