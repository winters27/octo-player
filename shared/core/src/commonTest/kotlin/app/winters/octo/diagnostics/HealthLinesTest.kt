package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.BugDetailsFiles.bool
import app.winters.octo.diagnostics.BugDetailsFiles.long
import app.winters.octo.diagnostics.BugDetailsFiles.need
import app.winters.octo.diagnostics.BugDetailsFiles.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthLinesTest {
    private val kinds = listOf("start", "memory", "launch", "phase", "memory_warning", "exits", "crash")

    private fun line(kind: String, input: JsonObject): String? {
        val time = input.need("time")
        val extra = BugDetailsFiles.pairs(input["extra"])
        return when (kind) {
            "start" -> HealthLines.start(time, input.str("version"), input.need("os"), input.str("osVersion"), input.str("model"), extra)
            "memory" -> HealthLines.memory(
                time, input.long("min"), input.long("footprintMb"), input.long("availableMb"), input.str("app"), input.bool("playing"),
                input.long("tapHops"), extra,
            )
            "launch" -> HealthLines.launch(time, input.need("kind"), BugDetailsFiles.launch(input["previous"]), extra)
            "phase" -> HealthLines.phase(time, input.need("name"), input.long("ms"))
            "memory_warning" -> HealthLines.memoryWarning(time, input.long("beforeMb"), input.long("afterMb"), extra)
            "exits" -> HealthLines.exits(time, BugDetailsFiles.exits(input["exits"]))
            "crash" -> HealthLines.crash(time, extra)
            else -> error("unknown line kind $kind")
        }
    }

    // Every case of the shared file gives its line, or no line for (none);
    // every kind has a case. Each failure is listed.
    @Test
    fun everySharedCaseGivesItsLine() {
        val blocks = BugDetailsFiles.blocks("log-lines.txt")
        val seen = HashSet<String>()
        val failures = blocks.mapNotNull { block ->
            assertEquals("a case is four lines: $block", 4, block.size)
            val name = BugDetailsFiles.value(block[0], "case")
            val kind = BugDetailsFiles.value(block[1], "line")
            seen.add(kind)
            val input = Json.parseToJsonElement(BugDetailsFiles.value(block[2], "in")).jsonObject
            val expected = BugDetailsFiles.value(block[3], "out").takeUnless { it == "(none)" }
            val actual = line(kind, input)
            if (actual == expected) null else "$name\n  want: $expected\n  got:  $actual"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        assertEquals(kinds.toSet(), seen)
    }

    // The report's Memory now fields are the memory line's from footprint on.
    @Test
    fun memoryFieldsAreTheLineFromFootprintOn() {
        val extra = listOf("rss" to "402", "fds" to null)
        val line = HealthLines.memory("2026-11-27T10:09:19", 5, 310, null, "front", true, 412, extra)
        val fields = HealthLines.memoryFields(310, null, "front", true, 412, extra).joinToString(" ") { (name, value) -> "$name=$value" }
        assertEquals("2026-11-27T10:09:19 min=5 $fields", line)
        assertEquals("footprint=310 available=? app=front playing=yes tap=412 rss=402 fds=?", fields)
    }
}
