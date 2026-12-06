package app.winters.octo.desktop.upgrade

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.ui.upgradeHint
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.Upgrade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

// "Find higher quality" against a pretend Octo server: the live check for the
// action, asking for songs, following them only while any is still on,
// reading the library again and the words said.
class UpgradeModelTest {
    private val server = FakeServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val reloads = AtomicInteger()
    private val notices = CopyOnWriteArrayList<String>()

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun model(recheckMs: Long = 60_000, reloadGapMs: Long = 30_000) =
        UpgradeModel(server.client(), scope, reload = { reloads.incrementAndGet() }, notify = { notices += it }, pollMs = 30, recheckMs = recheckMs, reloadGapMs = reloadGapMs)

    // An Octo server: it lists octoAcquisitions, and library actions at these versions.
    private fun versions(vararg versions: Int) =
        server.answer(
            "getOpenSubsonicExtensions",
            """"openSubsonicExtensions":[{"name":"octoAcquisitions","versions":[1]},{"name":"octoLibraryActions","versions":[${versions.joinToString(",")}]}]""",
            type = "octo",
        )

    private fun gate(actions: String = """["remove","upgrade"]""", dryRun: Boolean = false, source: String = "\"Soulseek\"") =
        server.answer(
            "getLibraryActions",
            """"libraryActions":{"enabled":true,"allowed":true,"dryRun":$dryRun,"actions":$actions,"keepDays":30,"parallel":3,"upgradeSource":$source}""",
            type = "octo",
        )

    private fun upgrades(vararg rows: String) = server.answer("getUpgrades", """"upgrades":[${rows.joinToString(",")}]""", type = "octo")

    private fun row(id: String, state: String, title: String = "Song $id", detail: String? = null) =
        """{"id":"$id","title":"$title","artist":"Bon Iver","album":"Bon Iver","state":"$state","detail":${detail?.let { "\"$it\"" } ?: "null"},"progress":null,"updatedAt":"2026-10-03T12:00:00Z"}"""

    private fun queueEverything() = server.answerBy("libraryAction") { request ->
        val id = request.url.queryParameter("id")
        server.ok(""""libraryAction":{"id":"$id","action":"upgrade","state":"queued","detail":null}""", type = "octo")
    }

    private fun song(id: String, title: String = "Song $id") = Song(id, title, suffix = "mp3")

    private fun calls(endpoint: String) = server.endpoints().count { it == endpoint }

    private suspend fun until(what: String, test: () -> Boolean) {
        try {
            withTimeout(5_000) { while (!test()) delay(10) }
        } catch (e: Exception) {
            throw AssertionError("timed out waiting for: $what")
        }
    }

    private suspend fun ready(): UpgradeModel {
        versions(1, 2)
        gate()
        upgrades()
        return model().also {
            it.start()
            until("the action is known") { it.canUpgrade }
        }
    }

    @Test
    fun theActionIsAskedForLiveNotFromTheExtensionsSavedAtSignIn() = runBlocking {
        val model = ready()
        assertTrue(model.canUpgrade)
        assertEquals(3, model.actions?.parallel)
        assertEquals(1, calls("getLibraryActions"))
    }

    @Test
    fun theSourceIsTheOneTheServerNames() = runBlocking {
        versions(1, 2)
        gate(source = "\"Lidarr\"")
        upgrades()
        val model = model()
        model.start()
        until("the action is known") { model.canUpgrade }
        assertEquals("Lidarr", model.source)
    }

    @Test
    fun noSourceNamedMeansNone() = runBlocking {
        versions(1, 2)
        gate(source = "null")
        upgrades()
        val model = model()
        model.start()
        until("the action is known") { model.canUpgrade }
        assertNull(model.source)
    }

    // Red when a server that is not Octo is asked for its actions.
    @Test
    fun aServerThatIsNotOctoIsNeverAskedForItsActions() = runBlocking {
        server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[{"name":"songLyrics","versions":[1]}]""", type = "octo")
        gate()
        val model = model()
        model.start()
        until("the extensions were read") { calls("getOpenSubsonicExtensions") > 0 }
        delay(100)
        assertFalse(model.canUpgrade)
        assertNull(model.actions)
        assertEquals(0, calls("getLibraryActions"))
    }

    // Red when the read still waits for library actions at version 2: an
    // Octo server of an older version is read, and cannot look for FLACs.
    @Test
    fun anOctoServerOfAnOlderVersionIsReadAndCannotLookForFlacs() = runBlocking {
        versions(1)
        gate(actions = """["remove"]""")
        val model = model()
        model.start()
        until("the actions were read") { model.actions != null }
        assertFalse(model.canUpgrade)
        assertEquals(1, calls("getLibraryActions"))
    }

    @Test
    fun aServerUpdatedWhileOpenGainsTheActionAtTheNextCheck() = runBlocking {
        versions(1, 2)
        gate(actions = """["remove"]""")
        upgrades()
        val model = model(recheckMs = 50)
        model.start()
        until("the first read") { model.actions != null }
        assertFalse(model.canUpgrade)
        gate()
        until("the action is known") { model.canUpgrade }
    }

    @Test
    fun aRehearsingServerCannotUpgrade() = runBlocking {
        versions(1, 2)
        gate(dryRun = true)
        val model = model()
        model.start()
        until("the actions were read") { model.actions != null }
        assertFalse(model.canUpgrade)
        // Asking does nothing then.
        model.request(listOf(song("a")))
        delay(100)
        assertEquals(0, calls("libraryAction"))
    }

    @Test
    fun askingSendsEachSongAndFollowsItOnlyWhileItIsOn() = runBlocking {
        val model = ready()
        queueEverything()
        upgrades(row("a", "working"))
        model.request(listOf(song("a", "Holocene")))
        assertTrue("a" in model.pending)
        until("the song was asked for") { calls("libraryAction") == 1 }
        val asked = server.calls.first { it.url.pathSegments.last() == "libraryAction" }
        assertEquals("a", asked.url.queryParameter("id"))
        assertEquals("upgrade", asked.url.queryParameter("action"))
        until("the server's list was read") { model.pending["a"]?.state == "working" }
        assertEquals("Looking for higher quality for 1 song", notices.first())

        upgrades(row("a", "upgraded", "Holocene"))
        until("it was done") { model.pending.isEmpty() }
        until("the line was said") { "Found higher quality for 1 song" in notices }
        assertEquals(1, reloads.get())
        // Nothing still on, so the list is no longer asked for.
        val looks = calls("getUpgrades")
        delay(200)
        assertEquals(looks, calls("getUpgrades"))
    }

    @Test
    fun noFlacFoundIsSaidWithTheTitleAndReadsNothing() = runBlocking {
        val model = ready()
        queueEverything()
        upgrades(row("a", "notFound", "Towers"))
        model.request(listOf(song("a", "Towers")))
        until("the line was said") { "No higher quality copy found for: Towers" in notices }
        assertEquals(0, reloads.get())
    }

    @Test
    fun waitingForSoulseekIsSaid() = runBlocking {
        val model = ready()
        queueEverything()
        upgrades(row("a", "waiting"))
        model.request(listOf(song("a")))
        until("the line was said") { "Waiting for Soulseek" in notices }
        assertTrue("a" in model.pending)
    }

    @Test
    fun waitingForMornyesCheckSaysTheServersWords() = runBlocking {
        val words = "Waiting for Mornye's check, which it could not pass for example-ext; it allows its next try at 14:05 UTC."
        val model = ready()
        queueEverything()
        upgrades(row("a", "waiting", detail = words))
        model.request(listOf(song("a")))
        until("the line was said") { words.removeSuffix(".") in notices }
        assertFalse("Waiting for Soulseek" in notices)
        assertEquals(words, model.pending.getValue("a").detail)
    }

    @Test
    fun aHeldSongsRingSaysItsWaitWhenHovered() {
        val words = "Waiting for Mornye's check, which it could not pass for example-ext; it allows its next try at 14:05 UTC."
        assertEquals(words.removeSuffix("."), upgradeHint(Upgrade(id = "a", state = "waiting", detail = words)))
        assertEquals("Waiting for Soulseek", upgradeHint(Upgrade(id = "b", state = "waiting")))
        assertEquals("Looking for higher quality", upgradeHint(Upgrade(id = "c", state = "working")))
    }

    @Test
    fun theLibraryIsReadAgainOnceWhileFlacsLandAndOnceAtTheEnd() = runBlocking {
        versions(1, 2)
        gate()
        upgrades()
        val model = model(reloadGapMs = 60_000)
        model.start()
        until("the action is known") { model.canUpgrade }
        queueEverything()
        upgrades(row("a", "working"), row("b", "working"), row("c", "working"))
        model.request(listOf(song("a"), song("b"), song("c")))
        until("all three are followed") { model.pending.values.all { it.state == "working" } && calls("getUpgrades") > 1 }
        upgrades(row("a", "upgraded"), row("b", "working"), row("c", "working"))
        until("the first landed") { reloads.get() == 1 }
        upgrades(row("a", "upgraded"), row("b", "upgraded"), row("c", "working"))
        until("the second landed") { "b" !in model.pending }
        delay(150)
        // Held back: the gap has not passed.
        assertEquals(1, reloads.get())
        upgrades(row("a", "upgraded"), row("b", "upgraded"), row("c", "upgraded"))
        until("the last one ended") { model.pending.isEmpty() }
        until("read once more") { reloads.get() == 2 }
        delay(150)
        assertEquals(2, reloads.get())
    }

    @Test
    fun atMostFiftySongsGoInOneGo() = runBlocking {
        val model = ready()
        queueEverything()
        upgrades()
        model.request((1..60).map { song("s$it") })
        until("the line was said") { notices.isNotEmpty() }
        assertEquals(50, calls("libraryAction"))
        assertEquals("Looking for higher quality for 50 songs. At most 50 songs at a time, so 10 songs were left out", notices.first())
    }

    // With a downloads drawer, how the looking goes is the drawer's: only
    // what the server would not do stays in the notice (the line that used
    // to sit at the top of the page for good).
    @Test
    fun withADrawerOnlyARefusalIsANotice() = runBlocking {
        versions(1, 2)
        gate()
        upgrades()
        val asked = CopyOnWriteArrayList<String>()
        val done = CopyOnWriteArrayList<String>()
        val model = UpgradeModel(
            server.client(), scope, reload = {}, notify = { notices += it },
            asked = { asked += it }, done = { done += it }, pollMs = 30, recheckMs = 60_000,
        )
        model.start()
        until("the action is known") { model.canUpgrade }
        queueEverything()
        upgrades(row("a", "working"))
        model.request((1..51).map { song(if (it == 1) "a" else "s$it") })
        until("the asking was said") { asked.isNotEmpty() && notices.isNotEmpty() }
        assertEquals(listOf("Looking for higher quality for 50 songs"), asked)
        assertEquals(listOf("At most 50 songs at a time, so 1 song was left out"), notices)

        upgrades(row("a", "upgraded"))
        until("the end was said") { done.isNotEmpty() }
        assertEquals("Found higher quality for 1 song", done.first())
        assertEquals(1, notices.size)
    }

    @Test
    fun aSongTheServerWillNotDoIsNotFollowed() = runBlocking {
        val model = ready()
        server.answer("libraryAction", """"libraryAction":{"id":"a","action":"upgrade","state":"skipped","detail":"It is lossless already."}""", type = "octo")
        model.request(listOf(song("a", "Holocene")))
        until("the line was said") { notices.isNotEmpty() }
        assertEquals("Could not look for higher quality for Holocene: It is lossless already", notices.first())
        assertTrue(model.pending.isEmpty())
    }

    @Test
    fun songsStillOnFromBeforeAreFollowedFromTheStart() = runBlocking {
        versions(1, 2)
        gate()
        upgrades(row("a", "working"), row("b", "upgraded"))
        val model = model()
        model.start()
        until("the song from before is followed") { "a" in model.pending }
        assertNull(model.pending["b"])
        upgrades(row("a", "upgraded"), row("b", "upgraded"))
        until("it was done") { model.pending.isEmpty() }
        until("the line was said") { "Found higher quality for 1 song" in notices }
    }

    @Test
    fun closingStopsAskingTheServer() = runBlocking {
        val model = ready()
        queueEverything()
        upgrades(row("a", "working"))
        model.request(listOf(song("a")))
        until("it is followed") { model.pending["a"]?.state == "working" }
        model.close()
        val looks = calls("getUpgrades")
        delay(200)
        assertEquals(looks, calls("getUpgrades"))
        assertFalse(model.canUpgrade)
        assertTrue(model.pending.isEmpty())
    }

    @Test
    fun saveOnlyAccountHidesCanUpgradeAndSkipsRequest() = runBlocking {
        versions(1, 2)
        gate()
        queueEverything()
        val model = UpgradeModel(
            server.client(),
            scope,
            reload = { reloads.incrementAndGet() },
            notify = { notices += it },
            pollMs = 30,
            mayUpgrade = { false },
        )
        model.start()
        until("actions were read") { model.actions != null }
        assertFalse(model.canUpgrade)
        model.request(listOf(song("a", "Holocene")))
        delay(100)
        assertEquals(0, calls("libraryAction"))
        assertTrue(model.pending.isEmpty())
        model.close()
    }
}
