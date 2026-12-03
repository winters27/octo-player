package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CrashReportStoreTest {
    private var now = 1_000L

    private fun store(): CrashReportStore {
        val dir = Files.createTempDirectory("crash-store").toFile()
        dir.deleteOnExit()
        return CrashReportStore.at(dir) { now++ }
    }

    private fun report(id: String, at: String = "2026-12-03T10:00:00Z") = CrashReport(
        id = id, platform = "android", appVersion = "1.14.0", build = "1140", system = "Android 15", kind = "crash", happenedAt = at,
        signature = "a1b2c3d4e5f60718", title = "t", problem = "p", place = "q", top = listOf("x"), details = "d",
    )

    @Test
    fun aReportIsStoredOnceAndReadBack() {
        val store = store()
        val stored = store.put(report("aaaa0001"), CrashState.Waiting, "s1") as CrashPut.Stored
        assertEquals(CrashState.Waiting, stored.record.state)
        assertEquals(CrashPut.Duplicate, store.put(report("aaaa0001"), CrashState.Kept, "s1"))
        assertEquals("s1", store.get("aaaa0001")!!.serverId)
        assertNull(store.get("aaaa0002"))
        assertEquals(1, store.count())
    }

    @Test
    fun anIdThatIsNotAFileNameIsRefusedAndNothingIsWritten() {
        val store = store()
        assertTrue(store.put(report("../evil"), CrashState.Kept, null) is CrashPut.Failed)
        assertTrue(store.put(report(""), CrashState.Kept, null) is CrashPut.Failed)
        assertNull(store.get("../evil"))
        assertEquals(0, store.count())
    }

    @Test
    fun theListIsNewestFirst() {
        val store = store()
        store.put(report("aaaa0001", "2026-12-01T10:00:00Z"), CrashState.Kept, null)
        store.put(report("aaaa0003", "2026-12-03T10:00:00Z"), CrashState.Kept, null)
        store.put(report("aaaa0002", "2026-12-02T10:00:00Z"), CrashState.Kept, null)
        assertEquals(listOf("aaaa0003", "aaaa0002", "aaaa0001"), store.list().map { it.report.id })
    }

    @Test
    fun onlyTheNewestTwentyStayAndTheOldestGoFirst() {
        val store = store()
        for (i in 1..22) store.put(report("aaaa%04d".format(i), "2026-11-%02dT10:00:00Z".format(i)), CrashState.Kept, null)
        assertEquals(CrashReportStore.KEPT, store.count())
        assertNull(store.get("aaaa0001"))
        assertNull(store.get("aaaa0002"))
        assertEquals("aaaa0022", store.list().first().report.id)
    }

    @Test
    fun heldAndWaitingReportsAreEvictedLast() {
        val store = store()
        for (i in 1..20) store.put(report("bbbb%04d".format(i), "2026-11-%02dT10:00:00Z".format(i)), CrashState.Waiting, "s1")
        store.put(report("cccc0001", "2026-12-02T10:00:00Z"), CrashState.Sent, "s1")
        assertEquals(20, store.count())
        assertTrue((1..20).all { store.get("bbbb%04d".format(it)) != null })
        assertNull(store.get("cccc0001"))
    }

    @Test
    fun updateChangesOneRecordAndRemoveDeletesIt() {
        val store = store()
        store.put(report("aaaa0001"), CrashState.Waiting, "s1")
        assertTrue(store.update("aaaa0001") { it.copy(tries = 4) })
        assertEquals(4, store.get("aaaa0001")!!.tries)
        assertFalse(store.update("aaaa0009") { it })
        assertTrue(store.remove("aaaa0001"))
        assertFalse(store.remove("aaaa0001"))
    }

    @Test
    fun aHeldReportFoundAtALaterStartIsReleased() {
        val store = store()
        store.put(report("aaaa0001"), CrashState.Held, "s1", releaseAt = 99)
        store.put(report("aaaa0002"), CrashState.Kept, "s1")
        assertEquals(listOf("aaaa0001"), store.releaseHeld())
        assertEquals(CrashState.Waiting, store.get("aaaa0001")!!.state)
        assertEquals(0L, store.get("aaaa0001")!!.releaseAt)
        store.put(report("aaaa0003"), CrashState.Held, "s1")
        store.releaseHeld { CrashState.Kept }
        assertEquals(CrashState.Kept, store.get("aaaa0003")!!.state)
    }

    @Test
    fun aSignInClearsOnlyTheWaitsThatWaitedForOne() {
        val store = store()
        store.put(report("aaaa0001"), CrashState.Waiting, "s1")
        store.put(report("aaaa0002"), CrashState.Waiting, "s1")
        store.update("aaaa0001") { it.copy(retryAfter = Long.MAX_VALUE) }
        store.update("aaaa0002") { it.copy(retryAfter = 5_000) }
        assertEquals(1, store.clearSignInWaits())
        assertEquals(0L, store.get("aaaa0001")!!.retryAfter)
        assertEquals(5_000L, store.get("aaaa0002")!!.retryAfter)
    }

    @Test
    fun aCorruptFileDoesNotBlockTheSameIdForGood() {
        val dir = Files.createTempDirectory("crash-store").toFile()
        val store = CrashReportStore.at(dir) { now++ }
        File(dir, "${CrashReportStore.FOLDER}/aaaa0001.json").apply { parentFile.mkdirs() }.writeText("garbage")
        assertNull(store.get("aaaa0001"))
        assertTrue(store.put(report("aaaa0001"), CrashState.Kept, null) is CrashPut.Stored)
        assertEquals(1, store.count())
    }

    @Test
    fun theSameFolderSharesOneStore() {
        val dir = Files.createTempDirectory("crash-store").toFile()
        assertTrue(CrashReportStore.at(dir) === CrashReportStore.at(File(dir, "../" + dir.name)))
    }
}
