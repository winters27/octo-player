package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchLoopTest {
    private fun launch(at: Long, phase: String = PHASE_INIT, kind: String = KIND_FOREGROUND) =
        LaunchEntry(localTime(at), kind, phase, at, at, null, "1.13.0", "113", current = false)

    private fun record(at: Long, reason: Int = 4) = ExitRecord(reason, 0, 100, at, null, 1)

    private fun verdict(
        all: List<LaunchEntry>,
        records: List<ExitRecord> = emptyList(),
        processStart: Long = 100_000,
        after: Long = 0,
        available: Boolean = true,
        covered: (Long, Long) -> Boolean = { _, _ -> false },
    ) = LaunchLoop.evaluate(all, processStart, after, records, emptyList(), available, covered)

    @Test
    fun twoLaunchesThatEndedInLaunchWithACrashRecordInTheirSpansAreALoop() {
        val all = listOf(launch(1_000), launch(2_000), launch(3_000, PHASE_FIRST_FRAME))
        val v = verdict(all, listOf(record(1_500)))
        assertEquals(1, v.reports.size)
        assertEquals(listOf(1_000L, 2_000L), v.reports.single().map { it.startedAt })
        assertEquals(3_000L, v.markPast)
    }

    @Test
    fun aLoneEndedLaunchIsLeftForTheNextStartAndTheMarkStopsBeforeIt() {
        val v = verdict(listOf(launch(1_000, PHASE_FIRST_FRAME), launch(2_000)), listOf(record(2_500)))
        assertTrue(v.reports.isEmpty())
        assertEquals(1_999L, v.markPast)
    }

    @Test
    fun aLaunchThatRanBreaksTheRun() {
        val all = listOf(launch(1_000), launch(2_000, PHASE_ACTIVE), launch(3_000), launch(4_000, PHASE_FIRST_FRAME))
        assertTrue(verdict(all, listOf(record(1_500), record(3_500))).reports.isEmpty())
    }

    @Test
    fun backgroundLaunchesNeitherCountNorBreakARun() {
        val all = listOf(launch(1_000), launch(1_500, kind = "background:alarm"), launch(2_000), launch(3_000, PHASE_FIRST_FRAME))
        assertEquals(2, verdict(all, listOf(record(1_200))).reports.single().size)
    }

    @Test
    fun onAndroid11AndLaterNoRecordInTheSpansIsNoLoop() {
        val all = listOf(launch(1_000), launch(2_000), launch(3_000, PHASE_FIRST_FRAME))
        assertTrue(verdict(all, records = emptyList()).reports.isEmpty())
        assertTrue(verdict(all, listOf(record(9_000_000))).reports.isEmpty())
    }

    @Test
    fun aNormalExitOrAMemoryKillInASpanIsNoLoop() {
        val all = listOf(launch(1_000), launch(2_000), launch(3_000, PHASE_FIRST_FRAME))
        assertTrue(verdict(all, listOf(record(1_500, reason = 10))).reports.isEmpty())
        assertTrue(verdict(all, listOf(record(1_500), record(1_600, reason = 3))).reports.isEmpty())
    }

    @Test
    fun onAndroid10TheLaunchRecordIsTheProof() {
        val all = listOf(launch(1_000), launch(2_000), launch(3_000, PHASE_FIRST_FRAME))
        assertEquals(1, verdict(all, available = false).reports.size)
    }

    @Test
    fun aRunSomethingAlreadyCoversIsNoReportButTheMarkStillMoves() {
        val all = listOf(launch(1_000), launch(2_000), launch(3_000, PHASE_FIRST_FRAME))
        val v = verdict(all, listOf(record(1_500)), covered = { from, to -> from == 1_000L && to == 3_000L })
        assertTrue(v.reports.isEmpty())
        assertEquals(3_000L, v.markPast)
    }

    @Test
    fun theLaunchThisProcessBeganIsNeverConsidered() {
        val all = listOf(launch(1_000), launch(100_000))
        val v = verdict(all, listOf(record(1_500)), processStart = 100_000)
        assertTrue(v.reports.isEmpty())
        assertEquals(999L, v.markPast)
    }

    @Test
    fun launchesAtOrBeforeTheMarkAreNotLookedAtAgain() {
        val all = listOf(launch(1_000), launch(2_000), launch(3_000, PHASE_FIRST_FRAME))
        assertTrue(verdict(all, listOf(record(1_500)), after = 1_000).reports.isEmpty())
        assertNull(verdict(emptyList()).markPast)
    }
}
