package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CrashIdsTest {
    @Test
    fun aVersionFiveUuidMatchesTheKnownValues() {
        assertEquals("886313e1-3b8a-5372-9b90-0c9aee199e5d", CrashIds.uuidV5("6ba7b810-9dad-11d1-80b4-00c04fd430c8", "python.org"))
        assertEquals("3483eaca-6623-5983-84a4-bafc8c8306d2", CrashIds.reportId("install-1", "crash-1700000000000.txt"))
        assertEquals("264c516e-b4f4-5438-9dc0-ce7e4d871cf1", CrashIds.reportId("install-2", "crash-1700000000000.txt"))
    }

    @Test
    fun theSameItemOfTheSameInstallGivesTheSameId() {
        assertEquals(CrashIds.reportId("install-1", "a"), CrashIds.reportId("install-1", "a"))
        assertNotEquals(CrashIds.reportId("install-1", "a"), CrashIds.reportId("install-1", "b"))
    }
}
