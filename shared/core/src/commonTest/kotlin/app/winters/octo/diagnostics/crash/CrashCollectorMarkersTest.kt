package app.winters.octo.diagnostics.crash

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CrashCollectorMarkersTest {
    private fun dir(): File = Files.createTempDirectory("collector").toFile().also { it.deleteOnExit() }

    private class Evidence(
        val proof: (Long) -> Boolean = { false },
        val explained: (Long, Long) -> Boolean = { _, _ -> false },
    ) : DeathEvidence {
        val asked = ArrayList<Pair<Long, Long>>()
        override fun proofSince(markedAt: Long) = proof(markedAt)
        override fun explainedBetween(markedAt: Long, until: Long): Boolean {
            asked.add(markedAt to until)
            return explained(markedAt, until)
        }
    }

    private fun map(vararg entries: Pair<String, MarkerEntry>) = MarkerMap(mapOf(*entries))

    @Test
    fun theFileHoldsItemsWithTriesMarkedAtAndCounted() {
        val file = File(dir(), "collecting.json")
        val markers = CollectorMarkers(file)
        assertTrue(markers.mark("k", 5))
        val text = file.readText()
        assertTrue(text, text.contains("\"items\""))
        assertTrue(text, text.contains("\"tries\":0"))
        assertTrue(text, text.contains("\"markedAt\":5"))
        assertTrue(text, text.contains("\"counted\":false"))
        file.writeText("""{"items":{"a":{"tries":2,"markedAt":7,"counted":true}}}""")
        assertEquals(map("a" to MarkerEntry(2, 7, true)), markers.read())
        file.writeText("garbage")
        assertEquals(MarkerMap(), markers.read())
    }

    @Test
    fun markClearsCountedKeepsTriesAndThrewCountsOnce() {
        val markers = CollectorMarkers(File(dir(), "collecting.json"))
        markers.mark("k", 5)
        markers.threw("k")
        assertEquals(MarkerEntry(1, 5, true), markers.read().items["k"])
        markers.mark("k", 9)
        assertEquals(MarkerEntry(1, 9, false), markers.read().items["k"])
        markers.clear("k")
        assertNull(markers.read().items["k"])
    }

    @Test
    fun anUnexplainedDeathIsOneTryAndTheThirdSkipsTheItem() {
        val evidence = Evidence()
        val first = PoisonGuard.atStart(map("k" to MarkerEntry(0, 100, false)), evidence)
        assertEquals(map("k" to MarkerEntry(1, 100, false)), first.map)
        assertTrue(first.skip.isEmpty())
        val third = PoisonGuard.atStart(map("k" to MarkerEntry(2, 100, false)), evidence)
        assertEquals(setOf("k"), third.skip)
        assertNull(third.map.items["k"])
    }

    @Test
    fun proofOfDeathSkipsAtOnceWithNoTryCounted() {
        val start = PoisonGuard.atStart(map("k" to MarkerEntry(0, 100, false)), Evidence(proof = { it == 100L }))
        assertEquals(setOf("k"), start.skip)
        assertTrue(start.map.items.isEmpty())
    }

    @Test
    fun aDeathExplainedWithinTenSecondsCountsNoTryButALaterOneDoes() {
        val within = Evidence(explained = { from, until -> 4_000L in 0..(until - from) })
        val kept = PoisonGuard.atStart(map("k" to MarkerEntry(1, 100, false)), within)
        assertEquals(listOf(100L to 10_100L), within.asked)
        assertEquals(MarkerEntry(1, 100, false), kept.map.items["k"])
        val late = Evidence(explained = { from, until -> 60_000L in 0..(until - from) })
        val counted = PoisonGuard.atStart(map("k" to MarkerEntry(1, 100, false)), late)
        assertEquals(MarkerEntry(2, 100, false), counted.map.items["k"])
    }

    @Test
    fun aCountedThrowIsLeftAloneUntilTheNextMark() {
        val never = Evidence(proof = { fail("proof asked"); false }, explained = { _, _ -> fail("explained asked"); false })
        val start = PoisonGuard.atStart(map("k" to MarkerEntry(1, 100, true)), never)
        assertEquals(map("k" to MarkerEntry(1, 100, true)), start.map)
        assertTrue(start.skip.isEmpty())
        val third = PoisonGuard.atStart(map("k" to MarkerEntry(3, 100, true)), never)
        assertEquals(setOf("k"), third.skip)
    }

    @Test
    fun afterAThrowTwoStartsInARowLeaveOneTry() {
        val folder = dir()
        val markers = CollectorMarkers(File(folder, "collecting.json"))
        val stateFile = CollectorStateFile(File(folder, "crash-collector.json"))
        val pass = CollectorPass(markers, stateFile) { 100L }
        pass.run("s", CollectorState(), listOf(PassItem("k", 10)), emptySet()) { error("boom") }
        assertEquals(MarkerEntry(1, 100, true), markers.read().items["k"])
        repeat(2) {
            val start = PoisonGuard.atStart(markers.read(), Evidence(proof = { true }))
            markers.write(start.map)
            assertTrue(start.skip.isEmpty())
            assertEquals(MarkerEntry(1, 100, true), markers.read().items["k"])
        }
    }

    private class Rig(folder: File) {
        val markers = CollectorMarkers(File(folder, "collecting.json"))
        val stateFile = CollectorStateFile(File(folder, "crash-collector.json"))
        val pass = CollectorPass(markers, stateFile) { 100L }
        val items = listOf(PassItem("a", 100), PassItem("b", 200), PassItem("c", 300))
    }

    @Test
    fun aCleanPassMovesTheWatermarkToTheLastItemOldestFirst() {
        val rig = Rig(dir())
        val seen = ArrayList<String>()
        val (state, end) = rig.pass.run("s", CollectorState(), rig.items.reversed(), emptySet()) { seen.add(it.key) }
        assertEquals(PassEnd.Done, end)
        assertEquals(listOf("a", "b", "c"), seen)
        assertEquals(300L, state.after["s"])
        assertTrue(rig.markers.read().items.isEmpty())
        assertEquals(state, rig.stateFile.read())
    }

    @Test
    fun aThrowHoldsTheWatermarkAndKeepsLaterKeysForTheNextRun() {
        val rig = Rig(dir())
        val seen = ArrayList<String>()
        val (state, _) = rig.pass.run("s", CollectorState(), rig.items, emptySet()) { if (it.key == "b") error("boom") else seen.add(it.key) }
        assertEquals(listOf("a", "c"), seen)
        assertEquals(100L, state.after["s"])
        assertEquals(listOf("c"), state.doneKeys["s"])
        assertEquals(MarkerEntry(1, 100, true), rig.markers.read().items["b"])
        assertNull(rig.markers.read().items["c"])

        val again = ArrayList<String>()
        val (next, end) = rig.pass.run("s", state, rig.items, emptySet()) { again.add(it.key) }
        assertEquals(PassEnd.Done, end)
        assertEquals(listOf("b"), again)
        assertEquals(300L, next.after["s"])
        assertTrue(next.doneKeys["s"].orEmpty().isEmpty())
    }

    @Test
    fun aSkippedKeyMovesTheWatermarkWithoutBeingCollected() {
        val rig = Rig(dir())
        val seen = ArrayList<String>()
        val (state, _) = rig.pass.run("s", CollectorState(), rig.items, setOf("b")) { seen.add(it.key) }
        assertEquals(listOf("a", "c"), seen)
        assertEquals(300L, state.after["s"])
    }

    @Test
    fun aCancellationEndsTheRunAndMovesNothing() {
        val rig = Rig(dir())
        try {
            rig.pass.run("s", CollectorState(), rig.items, emptySet()) { throw CancellationException("stop") }
            fail("not rethrown")
        } catch (e: CancellationException) {
            assertNull(rig.stateFile.read())
            assertEquals(0, rig.markers.read().items["a"]?.tries)
        }
    }

    @Test
    fun aFailedStateWriteEndsTheRunAfterTheItemInHand() {
        val folder = dir()
        val blocker = File(folder, "blocker").apply { writeText("x") }
        val pass = CollectorPass(CollectorMarkers(File(folder, "collecting.json")), CollectorStateFile(File(blocker, "state.json"))) { 100L }
        val seen = ArrayList<String>()
        val (_, end) = pass.run("s", CollectorState(), listOf(PassItem("a", 100), PassItem("b", 200)), emptySet()) { seen.add(it.key) }
        assertEquals(PassEnd.WriteFailed, end)
        assertEquals(listOf("a"), seen)
    }

    @Test
    fun theLaunchesBeforeThisProcessExcludeTheRunningOne() {
        assertEquals(listOf(1_000L), CollectorPass.excludeRunning(listOf(1_000L, 2_000L, 3_000L), 2_000L) { it })
    }

    @Test
    fun aFirstRunStartsEverySourceSevenDaysBack() {
        val now = 10L * 86_400_000
        val state = CollectorState.firstRun(now, listOf("crashes", "launches"))
        assertEquals(now, state.firstRunAt)
        assertEquals(mapOf("crashes" to 3L * 86_400_000, "launches" to 3L * 86_400_000), state.after)
        val file = CollectorStateFile(File(dir(), "crash-collector.json"))
        assertNull(file.read())
        assertTrue(file.write(state))
        assertEquals(state, file.read())
        assertFalse(file.read()!!.doneKeys.isNotEmpty())
    }
}
