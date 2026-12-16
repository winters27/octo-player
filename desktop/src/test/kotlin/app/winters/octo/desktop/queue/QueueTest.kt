package app.winters.octo.desktop.queue

import app.winters.octo.desktop.listening.logged
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.player.RepeatMode
import app.winters.octo.desktop.player.SavedQueue
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songJson
import app.winters.octo.playback.QueueSource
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
    fun creditsSurviveTheQueueFileAndTheListeningLog() = runBlocking {
        val folder = File(temp.root, "credits")
        val song = songs.first().copy(artists = listOf(ArtistRef("a", "A"), ArtistRef("b", "B")))
        val first = SilentPlayer(clock = { now })
        first.play(listOf(song), 0)
        QueueKeeper(first, scope, Dispatchers.Unconfined).apply { this.folder = folder }.saveNow()
        val second = SilentPlayer(clock = { now })
        QueueKeeper(second, scope, Dispatchers.Unconfined).apply { this.folder = folder }.restore()
        assertEquals(song.artists, second.state.value.current?.song?.artists)
        assertEquals(song.artists, song.logged().toSong().artists)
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

    private fun sync(player: SilentPlayer, extensions: List<String> = emptyList()): ServerQueueSync {
        val connection = server.connection(extensions)
        val settings = SettingsStore(File(temp.root, "settings.json"), 0)
        return ServerQueueSync(player, settings, { connection }, scope, Dispatchers.Unconfined, saveAfterMs = 0, now = { 1_000_000 }).apply {
            folder = File(temp.root, "account")
        }
    }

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
    fun aQueueFromAnotherDeviceIsOfferedAndTakenPaused() {
        server.answer(
            "getPlayQueue",
            """"playQueue":{"entry":[${songJson("p1", "Phone one")},${songJson("p2", "Phone two")}],"current":"p2","position":61000,"changed":"2026-09-28T10:00:00Z","changedBy":"Pixel"}""",
        )
        val player = SilentPlayer(clock = { now })
        val sync = sync(player)
        sync.check(force = true)
        waitFor { sync.offer != null }
        val offer = sync.offer!!
        assertEquals("Pixel", offer.device)
        assertEquals("Phone two", offer.title)
        sync.take(offer)
        assertEquals("p2", player.state.value.current?.song?.id)
        assertFalse(player.state.value.playing)
        assertEquals(61_000, player.positionMs())
        assertNull(sync.offer)

        // Once answered, the same queue is not offered again.
        sync.check(force = true)
        Thread.sleep(200)
        assertNull(sync.offer)
    }

    @Test
    fun anotherOctoIsNotNamedOctoOnTheCard() {
        server.answer(
            "getPlayQueue",
            """"playQueue":{"entry":[${songJson("p1", "One")}],"current":"p1","changed":"2026-09-28T10:00:00Z","changedBy":"Octo"}""",
        )
        val sync = sync(SilentPlayer(clock = { now }))
        sync.check(force = true)
        waitFor { sync.offer != null }
        assertNull(sync.offer!!.device)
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
