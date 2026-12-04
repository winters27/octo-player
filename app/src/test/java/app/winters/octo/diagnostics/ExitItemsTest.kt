package app.winters.octo.diagnostics

import android.app.ActivityManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExitItemsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun record(reason: Int, at: Long = T0, status: Int = 0) = ExitRecord(reason, status, 100, at, null, 7)

    private fun add(reason: Int, at: Long, pid: Int, trace: String?) {
        val builder = ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
            .setReason(reason)
            .setStatus(11)
            .setImportance(100)
            .setTimestamp(at)
            .setPid(pid)
        if (trace != null) builder.setTraceInputStream(ByteArrayInputStream(trace.toByteArray()))
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(builder.build())
    }

    @Test
    fun theReasonsAreToldApart() {
        assertTrue(ExitKinds.isNativeCrash(record(5)))
        assertFalse(ExitKinds.isNativeCrash(record(4)))
        assertTrue(ExitKinds.isCrash(record(4)))
        assertTrue(ExitKinds.isAnr(record(6)))
        assertFalse(ExitKinds.isAnr(record(5)))
    }

    @Test
    fun aDeathIsExplainedByACrashAFreezeALowMemoryKillOrANoteButNotAUserExit() {
        listOf(5, 6, 3).forEach { assertTrue("reason $it", ExitKinds.explainsDeath(record(it), emptyList())) }
        assertFalse(ExitKinds.explainsDeath(record(10), emptyList()))
        assertFalse(ExitKinds.explainsDeath(record(4), emptyList()))
    }

    @Test
    fun aCrashIsCrashLikeAlsoWhenItWasTheMemoryLimitButAMemoryKillIsNot() {
        assertTrue(ExitKinds.crashLike(record(4), emptyList()))
        assertTrue(ExitKinds.crashLike(record(4, at = T0 + 3_000), listOf(T0)))
        assertTrue(ExitKinds.crashLike(record(5), emptyList()))
        assertFalse(ExitKinds.crashLike(record(10), emptyList()))
        assertFalse(ExitKinds.crashLike(record(3), emptyList()))
    }

    @Test
    fun theNearestNoteDecidesTheMemoryLimitAmongSeveral() {
        val r = record(4, at = T0 + 2_000)
        assertEquals("memory limit", ExitKinds.kind(r, listOf(T0 - 600_000, T0)))
        assertEquals("abnormal", ExitKinds.kind(r, listOf(T0 - 600_000)))
        assertEquals("abnormal", ExitKinds.kind(r, emptyList<Long>()))
        assertEquals("memory limit", ExitKinds.kind(r, T0))
        assertEquals("abnormal", ExitKinds.kind(r, null))
    }

    @Test
    fun signalNamesAreTheCommonOnesAndAnythingElseIsNamedByNumber() {
        assertEquals("SIGSEGV", ExitKinds.signalName(11))
        assertEquals("SIGABRT", ExitKinds.signalName(6))
        assertEquals("SIG99", ExitKinds.signalName(99))
    }

    @Test
    fun recordsExistFromAndroid11AndTheItemsCarryPidTimeAndTrace() {
        assertFalse(ExitKinds.recordsAvailable(29))
        assertTrue(ExitKinds.recordsAvailable(30))
        add(6, T0 - 1_000, pid = 4321, trace = "trace text")
        val item = ExitKinds.items(context, 0L).single()
        assertEquals(4321, item.record.pid)
        assertEquals(T0 - 1_000, item.record.timestamp)
        assertEquals("trace text", item.trace(1_000)?.toString(Charsets.UTF_8))
        // Robolectric hands back the same, now read, stream on every call (a
        // phone opens a new one), so the cap is read through a fresh stream.
        val again = ExitItem(item.record) { ByteArrayInputStream("trace text".toByteArray()) }
        assertEquals("trace", again.trace(5)?.toString(Charsets.UTF_8))
    }

    @Test
    fun aTraceThatCannotBeOpenedIsNullNotAThrow() {
        add(5, T0, pid = 1, trace = null)
        assertNull(ExitKinds.items(context, 0L).single().trace(100))
    }

    @Test
    fun onlyRecordsSinceTheGivenTimeAreItems() {
        add(5, T0 - 5_000, pid = 1, trace = null)
        add(5, T0, pid = 2, trace = null)
        assertEquals(listOf(2), ExitKinds.items(context, T0 - 1).map { it.record.pid })
    }

    @Test
    fun readingBytesStopsAtTheCap() {
        assertEquals(4, readBytesUpTo(ByteArrayInputStream(ByteArray(100)), 4).size)
    }
}
