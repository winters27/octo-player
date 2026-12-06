package app.winters.octo.playback

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarResumptionTest {
    @Test
    fun offlineColdResumeUsesOnlyOfflineTracks() = runTest {
        var libraryQueried = false
        val picked = selectColdResumeIds(
            online = false,
            offlineIds = { listOf("dl-1", "dl-2") },
            libraryIds = {
                libraryQueried = true
                listOf("srv-1")
            },
        )
        assertEquals(listOf("dl-1", "dl-2"), picked)
        assertTrue("offline cold resume must not return unplayable server-only tracks", !libraryQueried)
    }

    @Test
    fun offlineColdResumeReturnsEmptyWhenNothingDownloaded() = runTest {
        val picked = selectColdResumeIds(
            online = false,
            offlineIds = { emptyList() },
            libraryIds = { listOf("srv-1", "srv-2") },
        )
        assertTrue(picked.isEmpty())
    }

    @Test
    fun onlineColdResumeFallsBackToLibraryAndOffline() = runTest {
        val fromLibrary = selectColdResumeIds(
            online = true,
            offlineIds = { listOf("dl-1") },
            libraryIds = { listOf("t1", "t2", "t3") },
        )
        assertEquals(listOf("t1", "t2", "t3"), fromLibrary)

        val empty = selectColdResumeIds(
            online = true,
            offlineIds = { emptyList() },
            libraryIds = { emptyList() },
        )
        assertTrue(empty.isEmpty())
    }
}
