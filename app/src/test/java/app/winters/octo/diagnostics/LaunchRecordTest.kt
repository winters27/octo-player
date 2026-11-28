package app.winters.octo.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// The launch record across process starts, each start a new record on the
// same file, with a clock the test sets: the newest ten kept, the verdicts
// of a launch that stopped early and one that ran, and the launch now
// running.
class LaunchRecordTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1_764_237_600_000L

    private fun record() = LaunchRecord(File(folder.root, LAUNCHES_FILE)) { now }

    @Test
    fun twelveStartsKeepTheNewestTen() {
        repeat(12) { i ->
            record().begin("2026-11-27T10:%02d:00".format(i), KIND_FOREGROUND)
            now += 60_000
        }
        val kept = record().facts()
        assertEquals(10, kept.size)
        assertEquals("2026-11-27T10:02:00", kept.first().time)
        assertEquals("2026-11-27T10:11:00", kept.last().time)
        assertTrue(kept.none { it.current })
    }

    @Test
    fun aLaunchThatStoppedAtInitEndInFrontStoppedDuringLaunch() {
        record().apply {
            begin("2026-11-27T10:00:00", KIND_FOREGROUND)
            phase(PHASE_INIT_END)
        }
        val previous = record().begin("2026-11-27T10:05:00", KIND_FOREGROUND)!!
        assertEquals(PHASE_INIT_END, previous.phase)
        assertFalse(previous.current)
        assertEquals("during launch at initEnd", BugDetails.verdict(previous))
    }

    @Test
    fun aLaunchThatRanSaysHowLongAndItsLastFootprint() {
        record().apply {
            begin("2026-11-27T10:00:00", KIND_FOREGROUND)
            phase(PHASE_FIRST_FRAME)
            phase(PHASE_ACTIVE)
            now += 52 * 60_000L
            alive(310)
        }
        val previous = record().begin("2026-11-27T11:00:00", KIND_FOREGROUND)!!
        assertEquals(52L, previous.minutes)
        assertEquals(310L, previous.footprintMb)
        assertEquals("ran 52 min, last footprint 310 MB", BugDetails.verdict(previous))
    }

    @Test
    fun theLaunchNowRunningIsActive() {
        val running = record()
        assertNull(running.begin("2026-11-27T10:00:00", KIND_FOREGROUND))
        val last = running.facts().last()
        assertTrue(last.current)
        assertEquals("active", BugDetails.verdict(last))
    }

    @Test
    fun aPhaseNeverGoesBack() {
        val running = record()
        running.begin("2026-11-27T10:00:00", KIND_FOREGROUND)
        running.phase(PHASE_ACTIVE)
        running.phase(PHASE_INIT_END)
        assertEquals(PHASE_ACTIVE, running.facts().last().phase)
    }

    @Test
    fun aBackgroundStartNeverReadsAsStoppedDuringLaunch() {
        record().begin("2026-11-27T10:00:00", "background:service")
        val previous = record().begin("2026-11-27T10:30:00", KIND_FOREGROUND)!!
        assertEquals("ran 0 min, last footprint unknown", BugDetails.verdict(previous))
    }

    @Test
    fun anUnreadableRecordStartsOver() {
        File(folder.root, LAUNCHES_FILE).writeText("not a record")
        assertNull(record().begin("2026-11-27T10:00:00", KIND_FOREGROUND))
        assertEquals(1, record().facts().size)
    }

    @Test
    fun androidsStartReasonsReadAsLaunchKinds() {
        listOf(6, 7, 11).forEach { assertEquals("reason $it", KIND_FOREGROUND, LaunchKinds.kindOf(it)) }
        assertEquals("background:service", LaunchKinds.kindOf(10))
        assertEquals("background:provider", LaunchKinds.kindOf(4))
        assertEquals("background:broadcast", LaunchKinds.kindOf(3))
        assertEquals("background:job", LaunchKinds.kindOf(5))
        assertEquals("background:alarm", LaunchKinds.kindOf(0))
        assertEquals("background:boot", LaunchKinds.kindOf(2))
        assertEquals("background:backup", LaunchKinds.kindOf(1))
        assertEquals("background:push", LaunchKinds.kindOf(9))
        assertEquals("background:unknown", LaunchKinds.kindOf(8))
    }
}
