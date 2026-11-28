package app.winters.octo.desktop.system

import org.jetbrains.skia.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The cleaner probe: a dropped paint reads freed once skiko frees it, a
// cleaner that frees nothing reads waiting, the live count counts and stops
// at its budget, and each part that cannot be read is one "?".
class CleanerProbeTest {
    private fun until(done: () -> Boolean): Boolean {
        val end = System.nanoTime() + 10_000_000_000L
        while (!done()) {
            if (System.nanoTime() > end) return false
            System.gc()
            Thread.sleep(20)
        }
        return true
    }

    @Test
    fun aDroppedPaintReadsFreedOnceSkikosCleanerFreesIt() {
        val probe = CleanerProbe(SkikoInternals.real)
        assertEquals("-", probe.next().probe)
        assertTrue("the dropped paint was never freed", until { probe.lastStatus() == "freed" })
        assertEquals("freed", probe.next().probe)
    }

    @Test
    fun aCleanerThatFreesNothingReadsWaitingAndCountsThem() {
        val internals = SkikoInternals(cleanableOf = { it }, freed = { false }, live = { _, _ -> "5" }, cleanerThread = { null })
        val probe = CleanerProbe(internals, makeProbe = { Any() }, track = { { null } })
        assertEquals(ProbeFields("-", 0, "5", null), probe.next())
        assertEquals(ProbeFields("waiting", 1, "5", null), probe.next())
        assertEquals(ProbeFields("waiting", 2, "5", null), probe.next())
        repeat(8) { probe.next() }
        // At most 8 are followed.
        assertEquals(8, probe.next().waiting)
        val held = CleanerProbe(internals, makeProbe = { Any() }, track = { made -> { made } })
        held.next()
        assertEquals("held", held.next().probe)
    }

    @Test
    fun thisSkikosInsidesAreTheOnesTheProbeReads() {
        val internals = SkikoInternals.real
        assertNotNull(internals.cleanableOf)
        assertNotNull(internals.freed)
        assertNotNull(internals.live)
        val paint = Paint()
        val cleanable = internals.cleanableOf!!(paint)
        assertNotNull(cleanable)
        assertEquals(false, internals.freed!!(cleanable!!))
        assertTrue(internals.live!!(1_000_000_000L, 2_000_000).toInt() > 0)
        paint.close()
        // Closed by hand, its cleanable links to itself.
        assertEquals(true, internals.freed!!(cleanable))
        val thread = internals.cleanerThread!!()
        assertEquals(CLEANER_THREAD, thread?.name)
        assertTrue("the cleaner never read idle", until { cleanerWord(thread!!.state, thread.stackTrace) == "idle" })
    }

    @Test
    fun theLiveCountCountsAndStopsAtItsBudget() {
        val live = SkikoInternals.real.live!!
        // Leftovers of earlier tests freed first, so the two reads compare like with like.
        var last = -1
        until {
            val now = live(1_000_000_000L, 2_000_000).toInt()
            (now == last).also { last = now }
        }
        val before = live(1_000_000_000L, 2_000_000).toInt()
        val held = List(1_000) { Paint() }
        val after = live(1_000_000_000L, 2_000_000).toInt()
        assertTrue("before $before after $after", after - before >= 900)
        assertTrue(live(0L, 2_000_000).startsWith(">"))
        assertEquals(">10", live(1_000_000_000L, 10))
        held.forEach(Paint::close)
    }

    @Test
    fun oneUnreadablePartIsOneQuestionMark() {
        val internals = SkikoInternals(cleanableOf = { it }, freed = { false }, live = { _, _ -> "5" }, cleanerThread = null)
        val fields = CleanerProbe(internals, makeProbe = { Any() }, track = { made -> { made } }).next()
        assertEquals(ProbeFields("-", 0, "5", null), fields)
        val text = extrasText(LineExtras(probe = fields))
        assertTrue(text, text.contains("probe=- probesWaiting=0 skiaLive=5 cleaner=? "))
    }

    @Test
    fun theCleanerThreadsStateIsOneWord() {
        val idle = arrayOf(
            StackTraceElement("java.lang.Object", "wait0", null, -2),
            StackTraceElement("java.lang.Object", "wait", null, 0),
            StackTraceElement("java.lang.ref.ReferenceQueue", "remove0", null, 0),
            StackTraceElement("java.lang.ref.ReferenceQueue", "remove", null, 0),
            StackTraceElement("org.jetbrains.skia.impl.Cleaner", "run", null, 0),
        )
        assertEquals("idle", cleanerWord(Thread.State.TIMED_WAITING, idle))
        val stuck = arrayOf(
            StackTraceElement("jdk.internal.misc.Unsafe", "park", null, 0),
            StackTraceElement("org.jetbrains.skia.impl.Managed", "_nInvokeFinalizer", null, 0),
        )
        assertEquals("busy:Managed._nInvokeFinalizer", cleanerWord(Thread.State.RUNNABLE, stuck))
        assertEquals("blocked:Managed._nInvokeFinalizer", cleanerWord(Thread.State.BLOCKED, stuck))
        assertEquals("waits:Managed._nInvokeFinalizer", cleanerWord(Thread.State.WAITING, stuck))
        assertEquals("gone", cleanerWord(Thread.State.TERMINATED, emptyArray()))
    }
}
