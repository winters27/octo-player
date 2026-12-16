package app.winters.octo.desktop.queue

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.player.RepeatMode
import app.winters.octo.desktop.player.SavedQueue
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songJson
import app.winters.octo.playback.QueueSource
import app.winters.octo.server.resumeSourceName
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import kotlin.concurrent.thread
import kotlin.random.Random

class QueueTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var now = 0L
    private val songs = (1..5).map { Song("s$it", "Song $it", duration = 100) }

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(20)
    }

    // ---- The queue on this computer ----

    @Test
    fun aShortQueueIsSavedWholeWithItsPlayOrder() {
        val player = SilentPlayer(clock = { now }, random = Random(4))
        player.play(songs, 1, shuffle = true)
        val saved = queueFileOf(player.state.value)!!
        assertEquals(songs.map { it.id }, saved.songs.map { it.id })
        assertEquals(1, saved.index)
        assertEquals(1, saved.order.first())
        assertTrue(saved.shuffle)
    }

    @Test
    fun whereEachSongCameFromIsSavedAndComesBack() = runBlocking {
        val folder = File(temp.root, "sources")
        val album = QueueSource.Played("OK Computer")
        val first = SilentPlayer(clock = { now })
        first.play(songs, 0, source = album)
        first.playNext(listOf(Song("x", "X", duration = 100)))
        QueueKeeper(first, scope, Dispatchers.Unconfined).apply { this.folder = folder }.saveNow()

        val second = SilentPlayer(clock = { now })
        QueueKeeper(second, scope, Dispatchers.Unconfined).apply { this.folder = folder }.restore()
        assertEquals(
            first.state.value.upcoming.map { it.song.id to it.source },
            second.state.value.upcoming.map { it.song.id to it.source },
        )
        assertEquals(QueueSource.You, second.state.value.upcoming.first().source)
        // A file saved before sources were kept reads as lists with no name.
        val old = QueueFile(songs, songs.indices.toList(), 0).saved(null)
        assertNull(old.sources)
    }

    @Test
    fun aVeryLongQueueKeepsAStretchAroundTheSongPlaying() {
        val many = (1..100).map { QueueEntry(it.toLong(), Song("s$it")) }
        val state = PlayerState(queue = many, played = many.take(59), current = many[59], upcoming = many.drop(60))
        val saved = queueFileOf(state, max = 20)!!
        assertEquals(20, saved.songs.size)
        assertEquals("s60", saved.songs[saved.index].id)
        assertEquals(saved.songs.indices.toList(), saved.order)
    }

    @Test
    fun theQueueComesBackAfterARestartPausedWhereItWas() = runBlocking {
        val folder = File(temp.root, "account")
        val first = SilentPlayer(clock = { now })
        first.play(songs, 2)
        first.setRepeat(RepeatMode.All)
        now += 42_000
        QueueKeeper(first, scope, Dispatchers.Unconfined).apply { this.folder = folder }.saveNow()

        val second = SilentPlayer(clock = { now })
        val keeper = QueueKeeper(second, scope, Dispatchers.Unconfined).apply { this.folder = folder }
        assertNotNull(keeper.restore())
        val state = second.state.value
        assertEquals("s3", state.current?.song?.id)
        assertFalse(state.playing)
        assertEquals(RepeatMode.All, state.repeat)
        assertEquals(42_000, second.positionMs())
    }

    @Test
    fun aPlayerThatAlreadyHasMusicIsLeftAlone() = runBlocking {
        val folder = File(temp.root, "account")
        val first = SilentPlayer(clock = { now })
        first.play(songs)
        QueueKeeper(first, scope, Dispatchers.Unconfined).apply { this.folder = folder }.saveNow()
        val second = SilentPlayer(clock = { now })
        second.play(listOf(Song("x", "X", duration = 10)))
        assertNull(QueueKeeper(second, scope, Dispatchers.Unconfined).apply { this.folder = folder }.restore())
        assertEquals("x", second.state.value.current?.song?.id)
    }

    // Something else has the queue open as Octo quits: the new queue is still
    // the one that comes back.
    @Test
    fun aQueueSavedWhileTheFileIsHeldOpenComesBack() = runBlocking {
        val folder = File(temp.root, "held")
        val first = SilentPlayer(clock = { now })
        first.play(songs, 0)
        val keeper = QueueKeeper(first, scope, Dispatchers.Unconfined).apply { this.folder = folder }
        keeper.saveNow()
        first.play(songs.reversed(), 1)
        val open = FileInputStream(File(folder, "queue.json"))
        val closing = thread {
            Thread.sleep(2_500)
            open.close()
        }
        keeper.saveNow()
        closing.join()

        val second = SilentPlayer(clock = { now })
        assertNotNull(QueueKeeper(second, scope, Dispatchers.Unconfined).apply { this.folder = folder }.restore())
        assertEquals("s4", second.state.value.current?.song?.id)
    }

    // ---- The queue on the server ----

    @Test
    fun songsOpenedFromFilesAreLeftOutOfTheServersQueue() {
        val entries = listOf(QueueEntry(1, Song("s1")), QueueEntry(2, Song("file:abc")), QueueEntry(3, Song("s3")))
        val onServer = serverQueueOf(PlayerState(queue = entries, played = entries.take(1), current = entries[1], upcoming = entries.drop(2)), 30_000)!!
        assertEquals(listOf("s1", "s3"), onServer.ids)
        assertEquals("the next server song takes the place, from its start", 1, onServer.index)
        assertEquals(0, onServer.positionMs)
    }

    private fun sync(
        player: SilentPlayer,
        extensions: List<String> = emptyList(),
        wall: () -> Long = { 1_000_000 },
        floorEveryMs: Long = 15_000,
        online: () -> Boolean = { true },
    ): ServerQueueSync {
        val connection = server.connection(extensions)
        val settings = SettingsStore(File(temp.root, "settings.json"), 0)
        return ServerQueueSync(player, settings, { connection }, scope, Dispatchers.Unconfined, saveAfterMs = 0, now = wall, floorEveryMs = floorEveryMs).apply {
            folder = File(temp.root, "account")
            connectOnline = online
        }
    }

    private fun saves() = server.endpoints().count { it == "savePlayQueue" }

    private fun refetches() = server.endpoints().count { it == "getPlayQueue" }

    @Test
    fun aChangedQueueIsSavedOnTheServer() {
        server.answer("savePlayQueueByIndex")
        server.answer("getPlayQueueByIndex")
        val player = SilentPlayer(clock = { now })
        sync(player, listOf("indexBasedQueue:1")).start()
        player.play(songs, 1)
        waitFor { "savePlayQueueByIndex" in server.endpoints() }
        val saved = server.calls.first { it.url.pathSegments.last() == "savePlayQueueByIndex" }.url
        assertEquals(songs.map { it.id }, saved.queryParameterValues("id"))
        assertEquals("1", saved.queryParameter("currentIndex"))
    }

    @Test
    fun aQueueFromAnotherDeviceIsOfferedAndTakenPlaying() {
        server.answer(
            "getPlayQueue",
            """"playQueue":{"entry":[${songJson("p1", "Phone one")},${songJson("p2", "Phone two")}],"current":"p2","position":61000,"changed":"2026-09-28T10:00:00Z","changedBy":"Pixel"}""",
        )
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.check(force = true)
        waitFor { sync.saved.value != null }
        val saved = sync.saved.value!!
        assertEquals("Pixel", saved.offer.changedBy)
        assertEquals("Phone two", saved.offer.title)
        assertEquals("p2", saved.offer.trackId)
        assertFalse(saved.offer.own)
        sync.take(saved)
        assertEquals("p2", player.state.value.current?.song?.id)
        assertTrue("Resume plays it from where it was left", player.state.value.playing)
        assertEquals(61_000, player.positionMs())
        assertNull(sync.saved.value)

        // Once answered, the same queue is not offered again.
        sync.check(force = true)
        Thread.sleep(200)
        assertNull(sync.saved.value)
    }

    @Test
    fun aQueueSavedUnderOctosOwnNameNamesNoDevice() {
        server.answer(
            "getPlayQueue",
            """"playQueue":{"entry":[${songJson("p1", "One")}],"current":"p1","changed":"2026-09-28T10:00:00Z","changedBy":"Octo"}""",
        )
        val sync = sync(SilentPlayer(clock = { now }))
        sync.check(force = true)
        waitFor { sync.saved.value != null }
        val offer = sync.saved.value!!.offer
        assertNull(resumeSourceName(offer.trackId, offer.changedBy, emptyList()))
    }

    @Test
    fun owedSaveOnLeaving() {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 }
        now += 30_000
        runBlocking { sync.leaving() }
        assertEquals("quitting while playing sends the place reached", 2, saves())
        assertEquals("30000", server.calls.last { it.url.pathSegments.last() == "savePlayQueue" }.url.queryParameter("position"))
    }

    @Test
    fun nothingOwedNothingSavedOnLeaving() {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 }
        now += 30_000
        player.pause()
        waitFor { saves() == 2 }
        runBlocking { sync.leaving() }
        assertEquals("the pause already saved it", 2, saves())
    }

    @Test
    fun owedSaveNeverOverwritesANewerQueue() {
        server.fail("savePlayQueue", 0, "down")
        server.answer("getPlayQueue")
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 }
        server.answer("savePlayQueue")
        runBlocking { sync.retryOwed() }
        assertEquals("with nothing newer on the server, the owed save is sent", 2, saves())

        server.fail("savePlayQueue", 0, "down")
        player.next()
        waitFor { saves() == 3 }
        server.answer("savePlayQueue")
        server.answer(
            "getPlayQueue",
            """"playQueue":{"entry":[${songJson("p1", "One")}],"current":"p1","changed":"2026-09-28T10:00:00Z","changedBy":"Pixel"}""",
        )
        runBlocking { sync.retryOwed() }
        assertEquals("a queue saved elsewhere since is never overwritten", 3, saves())
    }

    private fun savedOnServer(index: Int, changed: String = "2026-09-28T10:00:00Z") =
        """"playQueue":{"entry":[${songs.joinToString(",") { songJson(it.id, it.title) }}],"current":"${songs[index].id}","changed":"$changed","changedBy":"Octo"}"""

    @Test
    fun owedSaveIsSentWhenTheServerHoldsThisComputersOwnLastSave() {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 }
        server.fail("savePlayQueue", 0, "down")
        now += 5_000
        player.pause()
        waitFor { saves() == 2 }
        server.answer("savePlayQueue")
        server.answer("getPlayQueue", savedOnServer(1))
        waitFor {
            runBlocking { sync.retryOwed() }
            saves() == 3
        }
        assertEquals("the server's newer-looking queue is this computer's own last save", 3, saves())
    }

    @Test
    fun owedSaveIsJudgedAgainstWhenItWasOwedInServerTime() {
        server.fail("savePlayQueue", 0, "down")
        server.answer("getPlayQueue")
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.serverNow = { 1_900_000_000_000L }
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 }
        server.answer("savePlayQueue")
        server.answer(
            "getPlayQueue",
            """"playQueue":{"entry":[${songJson("p1", "One")}],"current":"p1","changed":"2026-09-28T10:00:00Z","changedBy":"Pixel"}""",
        )
        runBlocking { sync.retryOwed() }
        assertEquals("a queue saved elsewhere before the owed change is older, so the owed save goes", 2, saves())
    }

    @Test
    fun ownSaveIsKnownAfterARestartWhenTheServerGivesNoTime() {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        val first = SilentPlayer(clock = { now })
        val before = sync(first)
        before.start()
        first.play(songs, 2)
        val marks = File(temp.root, "account/queue-sync.json")
        waitFor { marks.isFile && marks.readText().contains("sentIdsHash") }
        before.reset()
        server.answer("getPlayQueue", savedOnServer(2))
        val after = sync(SilentPlayer(clock = { now }))
        after.check(force = true)
        waitFor { after.saved.value != null }
        assertTrue("the queue this account saved before it was closed is its own", after.saved.value!!.offer.own)
    }

    @Test
    fun owedSaveDroppedAfterAnHour() {
        var wall = 1_000_000L
        server.fail("savePlayQueue", 0, "down")
        server.answer("getPlayQueue")
        val player = SilentPlayer(clock = { now })
        val sync = sync(player, wall = { wall })
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 }
        server.answer("savePlayQueue")
        wall += 59 * 60_000L
        runBlocking { sync.retryOwed() }
        assertEquals("under an hour, the owed save is sent", 2, saves())

        server.fail("savePlayQueue", 0, "down")
        player.next()
        waitFor { saves() == 3 }
        server.answer("savePlayQueue")
        wall += 61 * 60_000L
        runBlocking { sync.retryOwed() }
        assertEquals("over an hour old, it is let go", 3, saves())
    }

    @Test
    fun floorSavesOnlyWhileConnectIsNotOnline() {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        var online = true
        val player = SilentPlayer(clock = { now })
        val sync = sync(player, floorEveryMs = 100, online = { online })
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 }
        repeat(6) {
            now += 5_000
            Thread.sleep(100)
        }
        assertEquals("while Connect is online its places carry the music", 1, saves())
        online = false
        now += 5_000
        waitFor { saves() >= 2 }
        assertTrue(saves() >= 2)
    }

    @Test
    fun floorSaveWithoutOctoChangedSkipsTheRefetch() {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        var online = true
        val player = SilentPlayer(clock = { now })
        val sync = sync(player, floorEveryMs = 100, online = { online })
        sync.start()
        player.play(songs, 1)
        waitFor { saves() == 1 && refetches() == 1 }
        assertEquals("a save with no time in its answer asks for the queue back", 1, refetches())
        online = false
        now += 5_000
        waitFor { saves() >= 2 }
        Thread.sleep(150)
        assertEquals("a save while Connect is not online asks for nothing more", 1, refetches())
    }

    // ---- Switching servers ----

    @Test
    fun aStoppedPlayerIsNotSavedOverAQueueNotYetBroughtBack() = runBlocking {
        val folder = File(temp.root, "account")
        val first = SilentPlayer(clock = { now })
        first.play(songs, 2)
        QueueKeeper(first, scope, Dispatchers.Unconfined).apply { this.folder = folder }.saveNow()
        // The player changes after the folder is set and before its queue
        // is looked for, as it does in a switch of server.
        val second = SilentPlayer(clock = { now })
        val keeper = QueueKeeper(second, scope, Dispatchers.Unconfined)
        keeper.start()
        keeper.folder = folder
        second.play(songs.take(1), 0)
        second.clear()
        // Past the keeper's wait before it saves a changed queue.
        Thread.sleep(1_600)
        assertNotNull("still there to come back", keeper.restore())
        assertEquals("s3", second.state.value.current?.song?.id)
    }

    @Test
    fun aQueuePutBackIsNotSentAgainAtAPause() {
        server.answer("savePlayQueue")
        server.answer("getPlayQueue")
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.start()
        val saved = SavedQueue(songs, songs.indices.toList(), 2, 30_000)
        sync.restored(saved)
        player.restore(saved)
        sync.putBack()
        player.togglePlay()
        player.togglePlay()
        Thread.sleep(300)
        assertFalse(server.endpoints().toString(), "savePlayQueue" in server.endpoints())
        // Once it changes, it is sent.
        player.next()
        waitFor { "savePlayQueue" in server.endpoints() }
        assertTrue("savePlayQueue" in server.endpoints())
    }
}
