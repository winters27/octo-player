package app.winters.octo.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LaunchEntriesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun entry(at: Long, phase: String = PHASE_INIT, kind: String = KIND_FOREGROUND) =
        LaunchEntry(localTime(at), kind, phase, at, at, null, "1.13.0", "113", current = false)

    @Test
    fun aLaunchKeepsItsVersionAndBuild() {
        val logs = folder.newFolder("logs")
        writeLaunches(logs, Step(1_000, version = "1.12.0", build = "112"), Step(2_000))
        val entries = LaunchRecord(File(logs, LAUNCHES_FILE)) { 3_000 }.entries()
        assertEquals(listOf("1.12.0", "1.13.0"), entries.map { it.version })
        assertEquals(listOf("112", "113"), entries.map { it.build })
        assertEquals(listOf(1_000L, 2_000L), entries.map { it.startedAt })
    }

    @Test
    fun aStartWithNoVersionReadsNull() {
        val logs = folder.newFolder("logs")
        writeLaunches(logs, Step(1_000, version = null, build = null))
        val only = LaunchRecord(File(logs, LAUNCHES_FILE)) { 2_000 }.entries().single()
        assertNull(only.version)
        assertNull(only.build)
        assertFalse(only.current)
    }

    @Test
    fun theLaunchThisProcessBeganIsTheCurrentOne() {
        val logs = folder.newFolder("logs")
        writeLaunches(logs, Step(1_000))
        val record = LaunchRecord(File(logs, LAUNCHES_FILE)) { 2_000 }
        record.begin(localTime(2_000), KIND_FOREGROUND, "1.13.0", "113")
        assertEquals(listOf(false, true), record.entries().map { it.current })
    }

    @Test
    fun onlyAForegroundLaunchThatNeverDrewAFrameEndedDuringLaunch() {
        assertTrue(entry(1, PHASE_INIT).endedDuringLaunch)
        assertTrue(entry(1, PHASE_INIT_END).endedDuringLaunch)
        assertFalse(entry(1, PHASE_FIRST_FRAME).endedDuringLaunch)
        assertFalse(entry(1, PHASE_ACTIVE).endedDuringLaunch)
        assertFalse(entry(1, PHASE_INIT, kind = "background:alarm").endedDuringLaunch)
    }

    @Test
    fun aLaunchSpanRunsToTheNextLaunchAndTheNewestHasNoEnd() {
        val all = listOf(entry(3_000), entry(1_000), entry(2_000))
        assertEquals(1_000L, LaunchSpans.holding(all, 1_500)?.startedAt)
        assertEquals(2_000L, LaunchSpans.holding(all, 2_000)?.startedAt)
        assertEquals(3_000L, LaunchSpans.holding(all, 9_999)?.startedAt)
        assertNull(LaunchSpans.holding(all, 999))
        assertEquals(2_000L, LaunchSpans.end(all, entry(1_000)))
        assertEquals(Long.MAX_VALUE, LaunchSpans.end(all, entry(3_000)))
        assertEquals(listOf(1_000L, 2_000L), LaunchSpans.upTo(all, entry(2_000)).map { it.startedAt })
    }
}
