package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashDetailsTest {
    private val needles = ScrubNeedles(emptyList(), emptyList(), APP_ID)

    private fun line(at: Long, rest: String) = "${localTime(at)} $rest"

    private val log = listOf(
        line(T0 - 50_000, "start kind=foreground earlier=1"),
        line(T0 - 40_000, "mem footprint=100"),
        line(T0, "start kind=foreground this=1"),
        line(T0 + 10_000, "mem footprint=200"),
        line(T0 + 20_000, "mem footprint=300"),
        line(T0 + 90_000, "mem footprint=900"),
    )

    @Test
    fun theLogRunsFromTheLaunchesStartLineToTheMomentOfTheCrash() {
        val shown = CrashDetails.memoryLogFor(log, T0, T0 + 25_000)
        assertEquals(listOf(log[2], log[3], log[4]), shown)
    }

    @Test
    fun noLaunchOrARolledLogSaysSo() {
        assertEquals(listOf("The memory log has rolled past this crash."), CrashDetails.memoryLogFor(log, null, T0))
        assertEquals(listOf("The memory log has rolled past this crash."), CrashDetails.memoryLogFor(log.take(2), T0, T0 + 5_000))
        assertEquals(listOf("The memory log has rolled past this crash."), CrashDetails.memoryLogFor(emptyList(), T0, T0 + 5_000))
    }

    @Test
    fun theDetailsCarryTheReportsOwnVersionAndSystemAndNoLiveSections() {
        val entry = LaunchEntry(localTime(T0), KIND_FOREGROUND, PHASE_ACTIVE, T0, T0 + 60_000, 200, "1.12.0", "112", current = false)
        val text = CrashDetails.text("1.12.0", "112", "Android 14, Moto G", "Signal: SIGSEGV", listOf(entry), entry, entry, T0 + 30_000, log, needles)
        assertTrue(text, text.startsWith("Octo 1.12.0 (112)\nAndroid 14, Moto G\n"))
        assertTrue(text, "Signal: SIGSEGV" in text)
        listOf("Up for", "Memory now:", "Settings:", "Exits (last report):").forEach { assertFalse(it, it in text) }
    }

    @Test
    fun aLaunchLoopListsTheLaunchesUpToItsLastOne() {
        val a = LaunchEntry(localTime(T0), KIND_FOREGROUND, PHASE_INIT, T0, T0, null, "1.13.0", "113", false)
        val b = a.copy(time = localTime(T0 + 1_000), startedAt = T0 + 1_000, lastAliveAt = T0 + 1_000)
        val c = a.copy(time = localTime(T0 + 2_000), startedAt = T0 + 2_000, lastAliveAt = T0 + 2_000)
        val text = CrashDetails.text("1.13.0", "113", THIS_SYSTEM, "closes", listOf(a, b, c), a, b, T0 + 1_500, log, needles)
        assertTrue(text, localTime(T0 + 1_000) in text)
        assertFalse(text, localTime(T0 + 2_000) in text)
    }
}
