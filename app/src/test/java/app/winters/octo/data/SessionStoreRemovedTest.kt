package app.winters.octo.data

import app.winters.octo.connection.MemoryPrefs
import app.winters.octo.diagnostics.RemovedNeedles
import app.winters.octo.diagnostics.T0
import app.winters.octo.diagnostics.octoServer
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionStoreRemovedTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file get() = File(folder.root, "removed-needles.json")

    private val home = octoServer(id = "a", url = "https://home.example.com", user = "winters", label = "Home")
    private val other = octoServer(id = "b", url = "https://other.example.org", user = "guest", label = "Other")

    @Test
    fun removingAServerKeepsItsValuesKnownToTheScrub() = runBlocking {
        val removed = RemovedNeedles(file, { T0 })
        val store = SessionStore(MemoryPrefs(), removed)
        store.update { KeptServers(listOf(home, other), "a") }
        store.update { it.copy(servers = it.servers.filter { server -> server.id == "a" }) }
        assertTrue(removed.current().users.contains("guest"))
    }

    @Test
    fun anUpdateThatRemovesNothingWritesNothing() = runBlocking {
        val store = SessionStore(MemoryPrefs(), RemovedNeedles(file, { T0 }))
        store.update { KeptServers(listOf(home), "a") }
        store.update { it }
        assertFalse(file.exists())
    }

    @Test
    fun aWriterThatThrowsNeverFailsTheUpdate() = runBlocking {
        val store = SessionStore(MemoryPrefs(), RemovedNeedles(file, { T0 }) { _, _ -> throw IOException("disk full") })
        store.update { KeptServers(listOf(home, other), "a") }
        val after = store.update { it.copy(servers = listOf(home)) }
        assertEquals(listOf("a"), after.servers.map { it.id })
    }

    @Test
    fun aStoreMadeWithNoNeedlesStillUpdates() = runBlocking {
        val store = SessionStore(MemoryPrefs())
        val after = store.update { KeptServers(listOf(home), "a") }
        assertEquals(listOf("a"), after.servers.map { it.id })
    }
}
