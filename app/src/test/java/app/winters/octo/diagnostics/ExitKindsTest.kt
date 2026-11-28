package app.winters.octo.diagnostics

import android.app.ActivityManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

// Android's exit records in the iPhone's kinds and sides: every reason of the
// map, the side rule, the description never written, and the records of the
// last day read from the system (none before Android 11).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExitKindsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = 1_764_237_600_000L

    private fun exit(reason: Int, status: Int = 0, importance: Int = 400, at: Long = now, description: String? = null) =
        ExitRecord(reason, status, importance, at, description)

    private fun add(reason: Int, at: Long, importance: Int = 400, status: Int = 0, trace: String? = null) {
        val builder = ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
            .setReason(reason)
            .setStatus(status)
            .setImportance(importance)
            .setTimestamp(at)
            .setDescription("killed for /storage/emulated/0/Music/Song Title.flac")
        if (trace != null) builder.setTraceInputStream(ByteArrayInputStream(trace.toByteArray()))
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(builder.build())
    }

    @Test
    fun everyReasonMapsToItsKind() {
        listOf(1, 8, 10, 11, 15, 16).forEach { assertEquals("reason $it", "normal", ExitKinds.kind(exit(it), null)) }
        assertEquals("memory pressure", ExitKinds.kind(exit(3), null))
        assertEquals("memory pressure", ExitKinds.kind(exit(2, status = 9, description = "killed by lmk (adj 900)"), null))
        assertEquals("memory pressure", ExitKinds.kind(exit(2, status = 9, description = "Low memory killer"), null))
        assertEquals("abnormal", ExitKinds.kind(exit(2, status = 9, description = "stop requested"), null))
        assertEquals("abnormal", ExitKinds.kind(exit(2, status = 15, description = "lmk"), null))
        assertEquals("memory limit", ExitKinds.kind(exit(4, at = now + 3_000), now))
        assertEquals("memory limit", ExitKinds.kind(exit(4, at = now - 10_000), now))
        assertEquals("abnormal", ExitKinds.kind(exit(4, at = now + 10_001), now))
        assertEquals("abnormal", ExitKinds.kind(exit(4), null))
        assertEquals("watchdog", ExitKinds.kind(exit(6), null))
        assertEquals("bad access", ExitKinds.kind(exit(5, status = 11), null))
        assertEquals("bad access", ExitKinds.kind(exit(5, status = 7), null))
        assertEquals("illegal instruction", ExitKinds.kind(exit(5, status = 4), null))
        assertEquals("abnormal", ExitKinds.kind(exit(5, status = 6), null))
        assertEquals("CPU limit", ExitKinds.kind(exit(9), null))
        listOf(0, 7, 12, 13, 14).forEach { assertEquals("reason $it", "abnormal", ExitKinds.kind(exit(it), null)) }
    }

    @Test
    fun theSideIsFrontOnlyWhileOnScreen() {
        assertEquals("front", ExitKinds.side(100))
        assertEquals("front", ExitKinds.side(200))
        listOf(125, 230, 300, 325, 400, 1000).forEach { assertEquals("importance $it", "back", ExitKinds.side(it)) }
    }

    @Test
    fun everyKindIsOneTheReportKnows() {
        val kinds = (0..20).flatMap { reason ->
            listOf(0, 4, 6, 7, 9, 11).map { status -> ExitKinds.kind(exit(reason, status = status, description = "lmk"), now) }
        }.toSet()
        assertTrue(kinds.toString(), BugDetails.EXIT_KINDS.containsAll(kinds))
    }

    @Test
    fun countsAddUpAndNeverHoldTheDescription() {
        val records = listOf(
            exit(3, importance = 100, description = "Song Title.flac"),
            exit(3, importance = 100),
            exit(6, importance = 400),
        )
        val counts = ExitKinds.counts(records, null)
        assertEquals(setOf(ExitCount("front", "memory pressure", 2), ExitCount("back", "watchdog", 1)), counts.toSet())
        assertTrue(counts.none { "Song" in it.side || "Song" in it.kind })
    }

    @Test
    fun theRecordsOfTheLastDayAreRead() {
        add(reason = 3, at = now - 60 * 60_000L, importance = 100)
        add(reason = 6, at = now - 25 * 60 * 60_000L)
        val read = ExitKinds.read(context, now - EXITS_COUNTED_MS)
        assertEquals(1, read.size)
        assertEquals(3, read.single().reason)
        assertEquals("front", ExitKinds.side(read.single().importance))
    }

    @Test
    fun theNewestAnrTraceIsReadUpToItsCap() {
        add(reason = 6, at = now - 5_000, trace = "older")
        add(reason = 6, at = now - 1_000, trace = "\"main\" prio=5 tid=1 Native\n" + "x".repeat(300 * 1024))
        val (at, text) = ExitKinds.newestAnrTrace(context, 0L, 256 * 1024)!!
        assertEquals(now - 1_000, at)
        assertTrue(text.startsWith("\"main\" prio=5"))
        assertEquals(256 * 1024, text.length)
    }

    @Test
    fun theNewestNativeCrashIsFound() {
        val newest = ExitKinds.newestNative(listOf(exit(5, status = 11, at = now - 9), exit(4, at = now), exit(5, status = 4, at = now - 1)))
        assertEquals(now - 1, newest!!.timestamp)
        assertNull(ExitKinds.newestNative(listOf(exit(4))))
    }

    @Test
    @Config(sdk = [29])
    fun beforeAndroid11ThereAreNoRecords() {
        assertEquals(emptyList<ExitRecord>(), ExitKinds.read(context, 0L))
        assertNull(ExitKinds.newestAnrTrace(context, 0L, 1024))
        assertEquals(listOf("none reported"), BugDetails.exitLines(ExitKinds.counts(emptyList(), null)))
    }
}
