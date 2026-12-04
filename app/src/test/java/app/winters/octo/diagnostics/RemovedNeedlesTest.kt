package app.winters.octo.diagnostics

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemovedNeedlesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = T0
    private val file get() = File(folder.root, "removed-needles.json")
    private fun needles(write: (File, String) -> Unit = ::writeWholeFile) = RemovedNeedles(file, { now }, write)

    private val home = octoServer(id = "a", url = "https://home.example.com", user = "winters", label = "Home")
    private val other = octoServer(id = "b", url = "https://other.example.org", user = "guest", label = "Other")

    @Test
    fun aRemovedServersHostLabelAndUserAreRemembered() {
        needles().record(listOf(home, other), listOf(home))
        val now = needles().current()
        assertTrue(now.servers.toString(), now.servers.any { "other.example.org" in it || it == "Other" })
        assertTrue(now.users.toString(), "guest" in now.users)
        assertTrue(now.servers.none { "home.example.com" in it })
        assertTrue("winters" !in now.users)
    }

    @Test
    fun anEditedAddressRemembersTheOldOne() {
        needles().record(listOf(home), listOf(home.copy(serverUrl = "https://moved.example.net")))
        assertTrue(needles().current().servers.any { "home.example.com" in it })
    }

    @Test
    fun nothingRemovedWritesNothing() {
        needles().record(listOf(home), listOf(home))
        assertTrue(!file.exists())
    }

    @Test
    fun valuesOlderThanThirtyDaysAreDroppedWhenRead() {
        needles().record(listOf(home, other), listOf(home))
        now += 31 * DAY
        val current = needles().current()
        assertEquals(emptyList<String>(), current.servers)
        assertEquals(emptyList<String>(), current.users)
    }

    @Test
    fun valuesWithinThirtyDaysStay() {
        needles().record(listOf(home, other), listOf(home))
        now += 29 * DAY
        assertTrue(needles().current().users.contains("guest"))
    }

    @Test
    fun aFailedWriteNeverThrowsToTheCaller() {
        needles { _, _ -> throw IOException("disk full") }.record(listOf(home, other), listOf(home))
        assertEquals(emptyList<String>(), needles().current().users)
    }

    @Test
    fun anUnreadableFileIsNoValues() {
        file.writeText("not json")
        assertEquals(emptyList<String>(), needles().current().servers)
    }
}
