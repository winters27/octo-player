package app.winters.octo.diagnostics.crash

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// How the log cut treats a section.
enum class LogRole { Head, Crash, History, Log }

// headings.json: the heading of every details text any app writes, the role of
// each, the role budgets and the two cut lines. The server and the three apps
// read the same file.
class HeadingTable private constructor(
    val total: Int,
    private val head: Int,
    private val crash: Int,
    private val history: Int,
    val cutRest: String,
    val cutOlder: String,
    private val roles: Map<String, LogRole>,
) {
    // The role of a line that is exactly a heading, else null.
    fun roleOf(line: String): LogRole? = roles[line]

    fun headings(): List<Pair<String, LogRole>> = roles.entries.map { it.key to it.value }

    // The units a role may use over all its sections; the log role has none
    // (it gets the rest).
    fun budget(role: LogRole): Int? = when (role) {
        LogRole.Head -> head
        LogRole.Crash -> crash
        LogRole.History -> history
        LogRole.Log -> null
    }

    companion object {
        // The bytes of fixtures/crash-issue/headings.json (line ends aside).
        const val JSON: String = """{
 "version": 1,
 "total": 58000,
 "budgets": {"head": 2000, "crash": 30000, "history": 6000},
 "cut": {"rest": "(cut, the .txt file has the rest)", "older": "(older lines cut, the .txt file has them)"},
 "headings": {
  "Octo desktop:": "head",
  "Server:": "head",
  "Last crash (raw):": "crash",
  "Crash:": "crash",
  "Panic:": "crash",
  "Other threads:": "crash",
  "Last launches (newest last):": "history",
  "Exits (last report):": "history",
  "Memory log (newest last):": "log",
  "Log (newest last):": "log"
 }
}
"""

        // Reads the table's JSON; null when it is not the version-1 shape or
        // names an unknown role.
        fun parse(text: String): HeadingTable? = runCatching {
            val root = Json.parseToJsonElement(text).jsonObject
            if (root.getValue("version").jsonPrimitive.int != 1) return null
            val budgets = root.getValue("budgets").jsonObject
            val cut = root.getValue("cut").jsonObject
            val roles = LinkedHashMap<String, LogRole>()
            for ((heading, role) in root.getValue("headings").jsonObject) {
                roles[heading] = when (role.jsonPrimitive.content) {
                    "head" -> LogRole.Head
                    "crash" -> LogRole.Crash
                    "history" -> LogRole.History
                    "log" -> LogRole.Log
                    else -> return null
                }
            }
            HeadingTable(
                total = root.getValue("total").jsonPrimitive.int,
                head = budgets.getValue("head").jsonPrimitive.int,
                crash = budgets.getValue("crash").jsonPrimitive.int,
                history = budgets.getValue("history").jsonPrimitive.int,
                cutRest = cut.getValue("rest").jsonPrimitive.content,
                cutOlder = cut.getValue("older").jsonPrimitive.content,
                roles = roles,
            )
        }.getOrNull()

        // The table compiled into the app. A table that does not parse gives
        // no headings, so a log is cut as one section; a test fails first.
        val embedded: HeadingTable by lazy {
            parse(JSON) ?: HeadingTable(
                58_000, 2_000, 30_000, 6_000,
                "(cut, the .txt file has the rest)", "(older lines cut, the .txt file has them)", emptyMap(),
            )
        }
    }
}

object LogCut {
    private class Section(val heading: String?, val role: LogRole, val body: MutableList<String>)

    // A line's cost against a budget: its units and the line break after it.
    private fun cost(line: String): Long = line.length.toLong() + 1

    private fun split(lines: List<String>, table: HeadingTable): List<Section> {
        val sections = ArrayList<Section>()
        var current = Section(null, LogRole.Head, ArrayList())
        for (line in lines) {
            val role = table.roleOf(line)
            if (role != null) {
                if (current.heading != null || current.body.isNotEmpty()) sections.add(current)
                current = Section(line, role, ArrayList())
            } else {
                current.body.add(line)
            }
        }
        sections.add(current)
        return sections
    }

    // The lines of a section kept from the start within `remaining`: all of
    // them, or whole lines then a start of the next line then the cut line. A
    // section that cannot hold its heading and the cut line is dropped.
    private fun takeStart(lines: List<String>, remaining: Long, headingFirst: Boolean, cutLine: String): Pair<List<String>, Long> {
        val total = lines.sumOf { cost(it) }
        if (total <= remaining) return lines.toList() to total
        val cutCost = cost(cutLine)
        val room = remaining - cutCost
        if (room < 0) return emptyList<String>() to 0L
        if (headingFirst && lines.isNotEmpty() && cost(lines[0]) > room) return emptyList<String>() to 0L
        val out = ArrayList<String>()
        var used = 0L
        for (line in lines) {
            val lineCost = cost(line)
            if (used + lineCost <= room) {
                out.add(line)
                used += lineCost
            } else {
                val left = room - used
                if (left >= 2) {
                    val part = Cuts.cutUnits(line, (left - 1).toInt())
                    if (part.isNotEmpty()) {
                        used += cost(part)
                        out.add(part)
                    }
                }
                break
            }
        }
        out.add(cutLine)
        used += cutCost
        return out to used
    }

    // A log section within `remaining`: the heading, then the newest lines
    // (the cut line right after the heading when older lines went; the oldest
    // line kept keeps its tail when it is cut).
    private fun takeNewest(heading: String, body: List<String>, remaining: Long, cutLine: String): Pair<List<String>, Long> {
        val headingCost = cost(heading)
        if (headingCost > remaining) return emptyList<String>() to 0L
        val rest = remaining - headingCost
        val totalBody = body.sumOf { cost(it) }
        if (totalBody <= rest) return (listOf(heading) + body) to (headingCost + totalBody)
        val cutCost = cost(cutLine)
        val room = rest - cutCost
        if (room < 0) return listOf(heading) to headingCost
        val kept = ArrayList<String>()
        var used = 0L
        for (line in body.asReversed()) {
            val lineCost = cost(line)
            if (used + lineCost <= room) {
                kept.add(line)
                used += lineCost
            } else {
                val left = room - used
                if (left >= 2) {
                    val part = Cuts.tailUnits(line, (left - 1).toInt())
                    if (part.isNotEmpty()) {
                        used += cost(part)
                        kept.add(part)
                    }
                }
                break
            }
        }
        kept.reverse()
        return (listOf(heading, cutLine) + kept) to (headingCost + cutCost + used)
    }

    // Cuts a details text to `budget` units by section roles: head, crash and
    // history keep whole lines from their start within their role budgets
    // (shared by the role's sections in document order), log keeps the newest
    // lines within what is left, and the sections come out in document order.
    // Every line counts its units and one line break, so the result is at most
    // `budget` units. A text with no heading at all is one head section given
    // the whole budget. `text` must have its line breaks normalized to LF.
    fun cut(text: String, budget: Long, table: HeadingTable = HeadingTable.embedded): String {
        val trimmed = text.trimEnd('\n')
        val lines = trimmed.split('\n')
        val sections = split(lines, table)
        val anyHeading = sections.any { it.heading != null }
        val emitted = ArrayList<List<String>>()
        repeat(sections.size) { emitted.add(emptyList()) }
        var global = budget
        for (role in listOf(LogRole.Head, LogRole.Crash, LogRole.History)) {
            val roleBudget = (table.budget(role) ?: 0).toLong()
            var remaining = if (anyHeading) minOf(roleBudget, global) else global
            for ((index, section) in sections.withIndex()) {
                if (section.role != role) continue
                val sectionLines = ArrayList<String>()
                section.heading?.let { sectionLines.add(it) }
                sectionLines.addAll(section.body)
                val (out, used) = takeStart(sectionLines, remaining, section.heading != null, table.cutRest)
                emitted[index] = out
                remaining -= used
                global -= used
            }
        }
        var remaining = global
        for ((index, section) in sections.withIndex()) {
            if (section.role != LogRole.Log) continue
            val heading = section.heading ?: continue
            val (out, used) = takeNewest(heading, section.body, remaining, table.cutOlder)
            emitted[index] = out
            remaining -= used
        }
        return emitted.flatten().joinToString("\n")
    }
}
