package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeedlesOfRemovedTest {
    private val kept = listOf(octoServer(id = "a", url = "https://home.example.com", user = "winters", label = "Home"))

    @Test
    fun removedValuesJoinTheKeptOnesWithTheDeviceAndModel() {
        val needles = needlesOf(kept, APP_ID, RemovedValues(listOf("old.example.org"), listOf("guest")), "Brandon's Pixel", "Pixel 9")
        assertTrue(needles.servers.toString(), needles.servers.contains("old.example.org"))
        assertTrue(needles.users.toString(), needles.users.containsAll(listOf("winters", "guest")))
        assertEquals(listOf("Brandon's Pixel"), needles.devices)
        assertEquals("Pixel 9", needles.model)
        assertEquals(APP_ID, needles.packageName)
    }

    @Test
    fun aValueInBothListsIsKeptOnce() {
        val twice = needlesOf(kept, APP_ID, RemovedValues(listOf("old.example.org", "old.example.org"), listOf("winters")), "d", "m")
        assertEquals(1, twice.users.count { it == "winters" })
        assertEquals(1, twice.servers.count { it == "old.example.org" })
    }

    @Test
    fun theManualDetailsStillUseTheTwoArgumentFormWithNoDevice() {
        val manual = needlesOf(kept, APP_ID)
        assertTrue(manual.devices.isEmpty())
        assertTrue(manual.users.contains("winters"))
    }
}
