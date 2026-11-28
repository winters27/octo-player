package app.winters.octo.health

import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.subsonic.LibraryActionResult
import app.winters.octo.subsonic.MergeReason
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

// docs/library-health-words.json, the file the Octo server renders too: every
// row the apps compute is rendered here and must equal its text, so a word
// changed on one side shows up here before the two disagree. Each failing
// row is listed, not only the first. The file is pinned by its hash.
class HealthWordsTableTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun resource(name: String) = javaClass.classLoader!!.getResource(name)!!.readBytes()

    private val rows: List<JsonObject> = json.parseToJsonElement(resource("library-health-words.json").decodeToString()).jsonObject
        .getValue("rows").jsonArray.map { it.jsonObject }

    // The functions only the server renders: a join's own detail, and the
    // line an older app is told.
    private val serverOnly = setOf("join", "old")

    private fun JsonObject.text(key: String): String? = get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.flag(key: String): Boolean = get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.boolean ?: false

    // A bool the row must carry; a missing key is an error, not false.
    private fun JsonObject.need(key: String): Boolean = getValue(key).jsonPrimitive.boolean

    private fun JsonObject.count(key: String): Int = get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.int ?: 0

    private fun inputs(row: JsonObject): JsonObject = row.getValue("in").jsonObject

    private fun checkOf(input: JsonObject): HealthCheck = HealthCheck.valueOf(input.text("check")!!)

    // A who row's refusal. A null refusal is the row with none, which says
    // the check's own advice.
    private fun refusal(check: HealthCheck, input: JsonObject): Refusal? = when (val name = input.text("refusal")) {
        null -> null
        "OwnerOnly" -> Refusal.OwnerOnly
        "Unknown" -> Refusal.Unknown
        "NoUsername" -> Refusal.NoUsername
        "OffListener" -> Refusal.OffListener
        "AdminBlockers" -> blockers(check, input.getValue("blockers").jsonObject)
        "CannotCovers" -> Refusal.CannotCovers
        "CannotTags" -> Refusal.CannotTags
        "CannotRemove" -> Refusal.CannotRemove
        "NoSource" -> Refusal.NoSource(input.text("sources").orEmpty())
        "NoSourceListener" -> Refusal.NoSourceListener(input.text("sources").orEmpty())
        "NotListedListener" -> Refusal.NotListedListener
        "RehearsalListener" -> Refusal.RehearsalListener
        "ActionOffListener" -> Refusal.ActionOffListener
        else -> error("a who row names a refusal the apps do not know: $name")
    }

    // An AdminBlockers row's `blockers`: `action` names the check's own action
    // when it is off, and must be the one the apps name for that check.
    private fun blockers(check: HealthCheck, set: JsonObject): Refusal.AdminBlockers {
        val action = set.text("action")
        require(action == null || action == check.blockerAction()) { "the apps name ${check.blockerAction()} for $check, the row names $action" }
        return Refusal.AdminBlockers(
            off = set.need("off"),
            actionOff = action != null,
            notAllowed = set.need("notListed"),
            rehearsal = set.need("rehearsal"),
        )
    }

    private fun rule(input: JsonObject): AlbumRule? = input.text("rule")?.let { AlbumRule.of(it) }

    // A split album whose parts differ only in "something else in the tags".
    private val otherOnly = SplitAlbum(
        "Mezzanine", "Massive Attack", listOf(AlbumPart("a", listOf(1)), AlbumPart("b", listOf(2))),
        listOf(AlbumDifferenceValues(AlbumDifference.Other, emptyList())),
    )

    // What the apps render for a row of a function they compute.
    private fun render(row: JsonObject): String {
        val input = inputs(row)
        return when (val fn = row.text("fn")) {
            "who" -> {
                // The page's words: the check's meaning, then this sentence. An empty text is no
                // sentence: the words are the meaning alone.
                val check = checkOf(input)
                val count = if (input.containsKey("n")) input.count("n") else 2
                val cross = input.flag("crossLibrary")
                val refusal = refusal(check, input)
                val words = checkWords(check, refusal, rule(input), fixable = false, mixed = input.flag("mixed"), banner = input.flag("banner"), count = count, crossLibrary = cross)
                val meaning = check.meaning(count, cross)
                val said = if (words.primary == meaning) {
                    ""
                } else {
                    require(words.primary.startsWith("$meaning ")) { "the page's words do not start with the check's meaning: ${words.primary}" }
                    words.primary.removePrefix("$meaning ")
                }
                // The line a page sets apart is that sentence, and null when there is none, so no page draws an empty one.
                require(words.who?.isEmpty() != true) { "an empty who line, which a page would draw as an empty note" }
                if (refusal != null) require(words.who.orEmpty() == said) { "the who line '${words.who}' is not the end of the page's words '$said'" }
                said
            }
            "meaning" -> checkOf(input).meaning(if (input.containsKey("n")) input.count("n") else 2, crossLibrary = input.flag("crossLibrary"))
            "fix" -> checkOf(input).fixMeaning(if (input.containsKey("n")) input.count("n") else 2)
            "hand" -> checkOf(input).handLine(rule(input), crossLibrary = input.flag("crossLibrary"), count = if (input.containsKey("n")) input.count("n") else 2)
            "after" -> when (val kind = input.text("kind")) {
                "unknown" -> UNSURE_AFTER
                else -> afterLine(MergeReason.of(kind) ?: error("an after row names a kind the apps do not know: $kind"), input.count("n"))
            }
            "split" -> otherOnly.summary(AlbumRule.Folder)
            "sheet" -> joinRuleLine(rule(input)).orEmpty()
            "head" -> when {
                input.flag("unchanged") -> JoinHead.Matched.words()
                input.need("allMerged") -> JoinHead.Moved.words(input.count("n"))
                else -> JoinHead.Gave.words(input.count("n"))
            }
            else -> error("a row names a function the apps do not know: $fn")
        }
    }

    @Test
    fun everyRowTheAppsComputeReadsAsTheFileSaysIt() {
        val wrong = ArrayList<String>()
        val computed = rows.filter { it.text("fn") !in serverOnly && it.text("fn") != "run" }
        for (row in computed) {
            val got = runCatching { render(row) }.getOrElse { "(could not render: ${it.message})" }
            if (got != row.text("text")) wrong += "${row.text("id")}: wanted '${row.text("text")}', got '$got'"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        assertTrue("rows the apps compute: ${computed.size}", computed.size >= 150)
    }

    // The run cases every surface renders the same way.
    private val runCases = setOf(
        "run.all-unchanged-apart-folder", "run.all-unchanged-no-reason", "run.cross-library-skip-only", "run.cross-library-and-failure",
        "run.two-reasons-one-album", "run.folder-and-applied-unknown", "run.unknown-only-from-written", "run.stopped-with-after-lines",
        "run.old-server-no-merges", "run.future-reason", "run.future-reason-unchanged", "run.skipped-other-reason",
        "run.failed-already-beside-unchanged",
    )

    // A run row's whole summary, said twice: the phone's way, folding each
    // step's answer into a tally (a stopped run is marked on the tally), and
    // the desktop's, running the steps (a stopped run gets one more step,
    // which its stop refuses). Both must say the same.
    private suspend fun renderRun(row: JsonObject): String {
        val input = inputs(row)
        val answers = input.getValue("answers").jsonArray.map { json.decodeFromJsonElement(LibraryActionResult.serializer(), it) }
        val titles = input.getValue("answers").jsonArray.map { it.jsonObject }
        val steps = titles.map { FixStep.JoinAlbum(it.text("id")!!, it.text("title")!!, it.text("like")!!) }
        val byId = answers.associateBy { it.id }
        val send: suspend (FixStep) -> LibraryActionResult = { byId.getValue(it.id) }
        val stopped = input.need("stopped")
        var tally = FixTally()
        for (step in steps) tally = tally.plus(step, sendStep(step, send) { it.message.orEmpty() })
        if (stopped) tally = tally.copy(stopped = true)
        var sent = 0
        val run = runFix(
            if (stopped) steps + FixStep.JoinAlbum("after", "After", "l9") else steps,
            { sent++; send(it) },
            stop = { stopped && sent == steps.size },
        )
        assertEquals("${row.text("id")}: the phone's tally and the desktop's run say the same", tally.summary(), run.summary())
        assertEquals(row.text("id"), stopped, run.stopped)
        return run.summary()
    }

    // Red when any surface's rule for a run's head or after-lines drifts from the server's.
    @Test
    fun everyRunCaseReadsAsTheFileSaysIt() = runTest {
        val wrong = ArrayList<String>()
        val runs = rows.filter { it.text("fn") == "run" }
        for (row in runs) {
            val got = runCatching { renderRun(row) }.getOrElse { "(could not render: ${it.message})" }
            if (got != row.text("text")) wrong += "${row.text("id")}: wanted '${row.text("text")}', got '$got'"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        assertEquals(runCases, runs.map { it.text("id") }.toSet())
    }

    // Red when the file drops a group the apps compute, so a sentence cannot go unchecked.
    @Test
    fun theFileHasTheRowsEachSurfaceNeeds() {
        fun of(fn: String) = rows.filter { it.text("fn") == fn }.map { inputs(it) }
        val who = of("who")
        assertEquals(
            setOf(
                null, "OwnerOnly", "Unknown", "NoUsername", "OffListener", "AdminBlockers", "CannotCovers", "CannotTags", "CannotRemove",
                "NoSource", "NoSourceListener", "NotListedListener", "RehearsalListener", "ActionOffListener",
            ),
            who.map { it.text("refusal") }.toSet(),
        )
        val checks = HealthCheck.entries.map { it.name }.toSet()
        // Every check's advice with no refusal, and its hand line.
        assertEquals(checks, who.filter { it.text("refusal") == null }.map { it.text("check") }.toSet())
        assertEquals(checks, of("hand").map { it.text("check") }.toSet())
        val rules = setOf(null, "tags", "folder", "folderOnly", "unknown")
        val splitNone = who.filter { it.text("refusal") == null && it.text("check") == "SplitAlbums" }.map { it.text("rule") }.toSet()
        assertTrue("split albums with no refusal: $splitNone", splitNone.containsAll(rules))
        val splitHand = of("hand").filter { it.text("check") == "SplitAlbums" }.map { it.text("rule") }.toSet()
        assertTrue("split albums by hand: $splitHand", splitHand.containsAll(rules))
        // AdminBlockers with one, two and three things to do, and each check's own action.
        val blockers = who.filter { it.text("refusal") == "AdminBlockers" }.map { it.getValue("blockers").jsonObject }
        val sizes = blockers.map { set -> listOf(set.flag("off") || set.text("action") != null, set.flag("notListed"), set.flag("rehearsal")).count { it } }.toSet()
        assertTrue("AdminBlockers rows by things to do: $sizes", sizes.containsAll(setOf(1, 2, 3)))
        assertEquals(setOf(null, "delete", "betterQuality"), blockers.map { it.text("action") }.toSet())
        assertTrue(who.any { it.flag("mixed") })
        // The singular rows: every check whose verb changes with one finding, owner-only and unknown, and the banner row.
        val singular = who.filter { it.count("n") == 1 }
        assertEquals(
            HealthCheck.entries.filter { it != HealthCheck.Duplicates }.map { it.name }.toSet(),
            singular.filter { it.text("refusal") == "OwnerOnly" }.map { it.text("check") }.toSet(),
        )
        assertTrue(singular.any { it.flag("banner") })
        assertTrue(of("hand").any { it.flag("crossLibrary") })
        assertTrue(of("hand").any { it.flag("crossLibrary") && it.count("n") == 1 })
        assertEquals(2, of("meaning").size)
        assertTrue(of("meaning").any { it.flag("crossLibrary") && it.count("n") == 1 })
        assertTrue(of("hand").any { it.count("n") == 1 && it.text("check") == "NoLength" })
        // Albums all kept apart by libraries, under every refusal a split albums page can show, for one album and several.
        val cross = who.filter { it.flag("crossLibrary") }
        assertEquals(setOf("SplitAlbums"), cross.map { it.text("check") }.toSet())
        val crossRefusals = cross.map { it.text("refusal") }.toSet()
        assertEquals(setOf("OwnerOnly", "Unknown", "NoUsername", "OffListener", "AdminBlockers", "CannotTags"), crossRefusals)
        for (name in crossRefusals) assertEquals("cross-library $name rows by count", setOf(0, 1), cross.filter { it.text("refusal") == name }.map { it.count("n") }.toSet())
        // The fill-in fixes' sentence, for one song and several.
        val fix = of("fix")
        val fills = setOf("NoAlbumArtist", "NoYear", "NoGenre")
        assertEquals(fills, fix.map { it.text("check") }.toSet())
        for (name in fills) assertEquals("fix rows of $name by count", setOf(0, 1), fix.filter { it.text("check") == name }.map { it.count("n") }.toSet())
        assertTrue(who.any { it.count("n") == 1 && it.text("refusal") == null })
        // The banner rows: each check that has an action of its own.
        assertEquals(setOf("Duplicates", "NoLength"), who.filter { it.flag("banner") }.map { it.text("check") }.toSet())
        for (name in listOf("NoSource", "NoSourceListener")) {
            val blank = who.filter { it.text("refusal") == name }.map { it.text("sources").orEmpty().isBlank() }.toSet()
            assertEquals(name, setOf(true, false), blank)
        }
        val after = of("after")
        assertEquals(setOf("folder", "folderOnly", "releaseIds", "libraries", "unknown"), after.map { it.text("kind") }.toSet())
        val folderCounts = after.filter { it.text("kind") == "folder" }.map { it.count("n") }
        assertTrue("folder after-lines: $folderCounts", 1 in folderCounts && folderCounts.any { it > 1 })
        assertEquals(setOf("folder", "folderOnly", "tags", "unknown"), of("sheet").map { it.text("rule") }.toSet())
        val head = of("head")
        assertTrue("a matched head", head.any { it.flag("unchanged") })
        val moved = head.filter { !it.flag("unchanged") && it.need("allMerged") }.map { it.count("n") }
        val gave = head.filter { !it.flag("unchanged") && !it.need("allMerged") }.map { it.count("n") }
        assertTrue("moved heads: $moved", 1 in moved && moved.any { it > 1 })
        assertTrue("gave heads: $gave", gave.isNotEmpty())
        assertTrue(of("split").isNotEmpty())
        assertTrue(of("old").isNotEmpty())
    }

    // The cross-library join line the rows show is the one the apps say before a join.
    @Test
    fun theCrossLibraryLineIsTheTablesOne() {
        val cross = rows.filter { it.text("fn") == "join" && inputs(it).text("reason") == "libraries" }
        assertTrue(cross.isNotEmpty())
        for (row in cross) assertEquals(row.text("id"), CROSS_LIBRARY_LINE, row.text("text"))
    }

    // An older app's join line holds none of the words the 1.13.0 apps read as
    // "nothing to change", so those apps show it as the failure it is.
    @Test
    fun theOldAppLineHoldsNoNothingToChangeMarker() = runTest {
        for (row in rows.filter { it.text("fn") == "old" }) {
            val text = row.text("text")!!
            assertFalse(row.text("id"), text.isNothingToDo())
            val step = FixStep.JoinAlbum("a", "A", "l")
            val answer = sendStep(step, { LibraryActionResult(it.id, it.action, "skipped", text) }, { it.message.orEmpty() })
            assertEquals(StepAnswer.Failed(text), answer)
        }
    }

    // Every join line the server says for an unchanged join is counted as unchanged, with or without the flag.
    @Test
    fun theUnchangedJoinLinesAreCountedUnchanged() = runTest {
        val unchanged = rows.filter { it.text("fn") == "join" && inputs(it).flag("unchanged") }
        assertTrue(unchanged.isNotEmpty())
        for (row in unchanged) {
            val step = FixStep.JoinAlbum("a", "A", "l")
            for (flag in listOf(true, false)) {
                val answer = sendStep(step, { LibraryActionResult(it.id, it.action, "skipped", row.text("text"), unchanged = flag) }, { it.message.orEmpty() })
                assertTrue("${row.text("id")} flag $flag", answer is StepAnswer.Unchanged)
            }
        }
    }

    // The pin: the hash of the file after CRLF-to-LF and BOM strip is the one written beside it.
    @Test
    fun theWordsFileIsThePinnedOne() {
        val text = resource("library-health-words.json").decodeToString().removePrefix("﻿").replace("\r\n", "\n")
        val hash = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
        val pinned = resource("library-health-words.json.sha256").decodeToString().trim().split(Regex("\\s+")).first().lowercase()
        assertEquals(pinned, hash)
    }

    // Red when a new word has a dash or a British spelling.
    @Test
    fun theWordsHaveNoDashesAndAreInUsSpelling() {
        val words = HealthCheck.entries.flatMap { check ->
            listOf(
                check.handLine(null), check.handLine(AlbumRule.Tags), check.handLine(AlbumRule.FolderOnly), check.fixVerb(),
                check.fixMeaning(1), check.fixMeaning(2), check.handLine(null, crossLibrary = true, count = 1),
                Refusal.OwnerOnly.words(check), Refusal.Unknown.words(check), Refusal.OffListener.words(check),
                Refusal.AdminBlockers(off = true, actionOff = true, notAllowed = true, rehearsal = true).words(check),
            )
        } + listOf(
            SPLIT_BY_FOLDER, CROSS_LIBRARY_LINE, UNSURE_AFTER, MIXED_PREFIX, joinRuleLine(AlbumRule.Folder)!!, joinRuleLine(AlbumRule.FolderOnly)!!,
            Refusal.NoUsername.words(HealthCheck.NoYear), Refusal.CannotCovers.words(HealthCheck.NoCover), Refusal.CannotTags.words(HealthCheck.NoYear),
            Refusal.CannotRemove.words(HealthCheck.Duplicates), Refusal.NoSource("Soulseek").words(HealthCheck.NoLength),
            Refusal.NoSourceListener("").words(HealthCheck.NoLength), Refusal.NotListedListener.words(HealthCheck.NoLength),
            Refusal.RehearsalListener.words(HealthCheck.NoLength), Refusal.ActionOffListener.words(HealthCheck.NoLength),
        ) + MergeReason.entries.map { afterLine(it, 2) } + JoinHead.entries.map { it.words(2) }
        for (line in words) {
            assertFalse(line, line.contains('—') || line.contains('–') || line.contains(" - "))
            assertFalse(line, Regex("colour|favour|behaviour|catalogue|organis|recognis|licence", RegexOption.IGNORE_CASE).containsMatchIn(line))
        }
    }

    // A refusal never reaches Library health's words for ActionsRead.NotOcto.
    @Test
    fun aServerThatIsNotOctoGetsTodaysWordsOnEveryCheck() {
        for (check in HealthCheck.entries) {
            val words = checkWords(check, refusalFor(check, ActionsRead.NotOcto), null, fixable = false)
            assertEquals("${check.meaning()} ${check.advice()}", words.primary)
            assertEquals(null, words.hand)
        }
    }
}
