package app.winters.octo.diagnostics.crash

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueDraftTest {
    private fun expand(value: JsonElement): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map { expand(it) })
        is JsonObject -> {
            val repeat = value["repeat"]
            val concat = value["concat"]
            if (repeat is JsonPrimitive && repeat.isString) {
                val count = value["count"]?.jsonPrimitive?.int ?: 0
                val join = value["join"]?.jsonPrimitive?.content ?: "\n"
                JsonPrimitive((1..count).joinToString(join) { repeat.content.replace("{i}", it.toString()) })
            } else if (concat is JsonArray) {
                JsonPrimitive(concat.joinToString("") { part -> (expand(part) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "" })
            } else {
                JsonObject(value.mapValues { expand(it.value) })
            }
        }
        else -> value
    }

    private fun text(o: JsonObject, key: String): String? = o[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun input(raw: JsonElement): DraftInput {
        val o = expand(raw).jsonObject
        fun list(key: String) = o.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        return DraftInput(
            platform = text(o, "platform")!!,
            os = text(o, "os"),
            kind = text(o, "kind")!!,
            title = text(o, "title")!!,
            message = text(o, "message"),
            top = list("top"),
            count = o.getValue("count").jsonPrimitive.long,
            firstSeen = text(o, "firstSeen")!!,
            lastSeen = text(o, "lastSeen")!!,
            versions = list("versions"),
            appVersion = text(o, "appVersion")!!,
            build = text(o, "build")!!,
            system = text(o, "system")!!,
            signature = text(o, "signature")!!,
            log = text(o, "log"),
        )
    }

    private val document: JsonObject by lazy { Json.parseToJsonElement(CrashFixtureFiles.text(CrashFixtureFiles.CASES)).jsonObject }

    private fun cases(): List<JsonObject> = document.getValue("cases").jsonArray.map { it.jsonObject }

    private fun caseInput(name: String): DraftInput = input(cases().first { it.getValue("name").jsonPrimitive.content == name }.getValue("input"))

    private fun loginCost(url: String) = 57 + url.length + 2 * url.count { it == '%' }

    private fun assertCaps(name: String, url: String) {
        assertTrue("$name: ${url.length} characters", url.length <= 2_000)
        assertTrue("$name: login cost ${loginCost(url)}", loginCost(url) <= 3_000)
    }

    @Test
    fun theCaseFileIsThePinnedOne() {
        assertEquals(CrashFixtureFiles.pin(CrashFixtureFiles.CASES), CrashFixtureFiles.sha256(CrashFixtureFiles.text(CrashFixtureFiles.CASES)))
        assertEquals("9cd194f05343bb118e597b20ab13434eafb12e04bf254b4e0f52bcff2131c3f0", CrashFixtureFiles.pin(CrashFixtureFiles.CASES))
    }

    @Test
    fun everySharedCaseGivesTheFixturesDraftByteForByte() {
        assertEquals(1, document.getValue("version").jsonPrimitive.int)
        for (entry in document.getValue("appWords").jsonArray.map { it.jsonObject }) {
            assertEquals(text(entry, "words"), IssueDraft.appWords(text(entry, "platform")!!, text(entry, "os")))
        }
        val all = cases()
        assertTrue("${all.size} cases", all.size >= 28)
        for (case in all) {
            val name = case.getValue("name").jsonPrimitive.content
            val draft = IssueDraft.build(input(case.getValue("input")))
            val produced = draft.fields
            val expected = case.getValue("output").jsonObject
            assertEquals("$name: every output key", 8, expected.size)
            for ((key, want) in expected) {
                val got = produced.getValue(key)
                if (want is JsonPrimitive) {
                    assertEquals("$name: $key", want.content, got)
                } else {
                    val size = want.jsonObject
                    assertEquals("$name: $key length", size.getValue("len").jsonPrimitive.long, got.length.toLong())
                    assertEquals("$name: $key hash", size.getValue("sha256").jsonPrimitive.content, CrashFixtureFiles.sha256(got))
                }
            }
            assertTrue("$name: clipboard", draft.clipboard.length <= 58_000)
            assertEquals("$name: prefix and body make the address", draft.url, draft.urlPrefix + draft.encodedBody)
            assertTrue("$name: starts with a line break", draft.clipboard.startsWith("\n"))
            if (case["maximum"]?.jsonPrimitive?.boolean == true) {
                assertCaps(name, draft.url)
                assertCaps(name, draft.urlNoCopy)
                assertCaps(name, IssueDraft.looksLikeUrl(draft, "9999999999", false))
                assertCaps(name, IssueDraft.looksLikeUrl(draft, "9999999999", true))
            }
        }
    }

    @Test
    fun aPhoneReportWithABigMemoryLogKeepsTheNewestLinesUnderTheCap() {
        val draft = IssueDraft.build(caseInput("phone_big_memory_log"))
        val lines = draft.clipboard.split('\n')
        val heading = lines.indexOf("Memory log (newest last):")
        assertTrue(heading >= 0)
        assertEquals(HeadingTable.embedded.cutOlder, lines[heading + 1])
        val crash = lines.indexOf("Last crash (raw):")
        assertTrue(crash > heading)
        val kept = lines.subList(heading + 2, crash - 1).sumOf { it.length + 1 }
        assertTrue("$kept units of log kept", kept > 30_000)
        assertTrue(draft.clipboard.length <= 58_000)
    }

    @Test
    fun wordsCellsSeenTextAndTheLooksLikeLine() {
        val plain = IssueDraft.build(caseInput("plain"))
        assertEquals("winters27/octo-player", plain.repo)
        assertTrue(plain.body.endsWith("**Crash details:** Octo copied them to your clipboard. Paste them below.\n"))
        assertTrue(!plain.clipboard.contains("<details>"))
        val withLog = IssueDraft.build(caseInput("single_report_with_log"))
        assertTrue(withLog.body.contains("The whole log is also a .txt file on this crash's page in Octo"))
        assertTrue(withLog.clipboard.endsWith("\n\n</details>"))
        val noCopyBody = withLog.urlNoCopy.removePrefix(withLog.urlPrefix)
        assertTrue(
            noCopyBody.contains(
                UrlEncode.component("Copy them from this crash's page in Octo and paste them below. The whole log is also a .txt file there, if you want to attach it."),
            ),
        )
        assertEquals("winters27/octo", IssueDraft.build(caseInput("server_panic")).repo)
        val cells = IssueDraft.build(caseInput("markup_and_pipes_in_cells"))
        assertTrue(cells.clipboard.contains("| App | `Android 1.14.0\\|beta` |"))
        assertTrue(cells.clipboard.contains("| Device | `<b>Pixel & \"Co\"</b> \\| model X second line` |"))
        assertTrue(cells.clipboard.contains("| Versions | `1.14.0\\|beta, 1.13.0` |"))
        val unknown = IssueDraft.build(caseInput("unknown_cells"))
        assertTrue(unknown.clipboard.contains("| App | `Android unknown` |"))
        assertTrue(unknown.clipboard.contains("| Versions | `unknown` |"))
        val group = IssueDraft.build(caseInput("group_over_days"))
        assertTrue(group.clipboard.contains("| Seen | 12 times, 2026-11-20 to 2026-12-03 |"))
        assertTrue(group.clipboard.contains("| Versions | `1.14.0, 1.13.2, 1.13.1` |"))
        assertTrue(IssueDraft.build(caseInput("same_day_group")).clipboard.contains("| Seen | 3 times, 2026-12-03 |"))
        assertEquals("This looks like #31 again.\n\n", IssueDraft.looksLikeLine("31"))
        val looks = IssueDraft.looksLikeUrl(plain, "31", false)
        assertTrue(looks.startsWith(plain.urlPrefix))
        assertTrue(looks.contains(UrlEncode.component("This looks like #31 again.\n\n")))
        assertTrue(looks.endsWith(plain.encodedBody))
    }

    @Test
    fun aLocalReportIsOneCrashOnItsOwnDay() {
        val report = CrashReport(
            id = "id", platform = "android", appVersion = "1.14.1", build = "1141", system = "Android 15, Pixel 8", kind = "crash",
            happenedAt = "2026-12-03T11:00:00Z", signature = "a1b2c3d4e5f60718", title = "Android 1.14.1: X in Y.z", problem = "X",
            place = "Y.z", message = null, top = listOf("X"), details = "d",
        )
        val input = CrashReports.draftInput(report, "log")
        assertEquals("2026-12-03", input.firstSeen)
        assertEquals("2026-12-03", input.lastSeen)
        assertEquals(1L, input.count)
        assertEquals(listOf("1.14.1"), input.versions)
        assertEquals("1141", input.build)
        assertEquals("log", input.log)
    }
}
