package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.crash.MarkerEntry
import app.winters.octo.diagnostics.crash.MarkerMap
import app.winters.octo.diagnostics.crash.PoisonGuard
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidDeathEvidenceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val ownFrame = errorWith("x", "read", cls = "app.winters.octo.diagnostics.TombstoneReader")

    private fun evidence(logs: File, exits: List<ExitRecord> = emptyList()) =
        AndroidDeathEvidence(CrashNotes.list(logs), exits, CrashNotes.oomAts(logs))

    private fun marked(at: Long = T0) = MarkerMap(mapOf("item" to MarkerEntry(tries = 0, markedAt = at, counted = false)))

    @Test
    fun aNoteWithAFrameInTheCollectorsClassesAfterTheMarkIsProof() {
        val logs = folder.newFolder("logs")
        writeNote(logs, T0 + 2_000, ownFrame)
        val e = evidence(logs)
        assertTrue(e.proofSince(T0))
        assertFalse(e.proofSince(T0 + 2_000))
        assertFalse(e.proofSince(T0 + 5_000))
    }

    @Test
    fun anUnrelatedNoteExplainsADeathInsideTheWindowOnly() {
        val logs = folder.newFolder("logs")
        writeNote(logs, T0 + 2_000, errorWith("x"))
        val e = evidence(logs)
        assertFalse(e.proofSince(T0))
        assertTrue(e.explainedBetween(T0, T0 + 10_000))
        assertFalse(e.explainedBetween(T0 + 3_000, T0 + 10_000))
    }

    @Test
    fun aNativeCrashAnAnrAndAMemoryKillExplainADeathButANormalExitDoesNot() {
        val logs = folder.newFolder("logs")
        listOf(5, 6, 3).forEach { reason ->
            assertTrue("reason $reason", evidence(logs, listOf(ExitRecord(reason, 0, 100, T0 + 1_000, null, 1))).explainedBetween(T0, T0 + 10_000))
        }
        assertFalse(evidence(logs, listOf(ExitRecord(10, 0, 100, T0 + 1_000, null, 1))).explainedBetween(T0, T0 + 10_000))
    }

    @Test
    fun anItemTheProcessDiedInsideIsSkippedAtOnceWhenAnOwnNoteProvesIt() {
        val logs = folder.newFolder("logs")
        writeNote(logs, T0 + 2_000, ownFrame)
        val start = PoisonGuard.atStart(marked(), evidence(logs))
        assertEquals(setOf("item"), start.skip)
        assertTrue(start.map.items.isEmpty())
    }

    @Test
    fun aDeathSomethingElseExplainsCountsNoTry() {
        val logs = folder.newFolder("logs")
        writeNote(logs, T0 + 2_000, errorWith("x"))
        val start = PoisonGuard.atStart(marked(), evidence(logs))
        assertTrue(start.skip.isEmpty())
        assertEquals(0, start.map.items.getValue("item").tries)
    }

    @Test
    fun anUnexplainedDeathCountsATryAndThreeSkipTheItem() {
        val logs = folder.newFolder("logs")
        var map = marked()
        repeat(2) {
            val start = PoisonGuard.atStart(map, evidence(logs))
            assertTrue(start.skip.isEmpty())
            map = start.map
        }
        assertEquals(2, map.items.getValue("item").tries)
        val third = PoisonGuard.atStart(map, evidence(logs))
        assertEquals(setOf("item"), third.skip)
    }
}
