package app.winters.octo.desktop.audio

import app.winters.octo.audio.EngineEvent
import app.winters.octo.audio.ErrorKind
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.PLAY_TOKEN_PARAM
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

// A song's restart count and its reopen mark live as long as its queue
// entry can still play: they go with the entry, stay with the one playing,
// and come back with an entry an undo puts back.
class EnginePlayerRestartsTest {
    private val client = SubsonicClient("http://music.test/".toHttpUrl(), Credentials("u", "p"), OkHttpClient())
    private val songs = listOf(Song("s1", "One", duration = 200), Song("s2", "Two", duration = 200), Song("s3", "Three", duration = 200))
    private val others = listOf(Song("s4", "Four", duration = 200), Song("s5", "Five", duration = 200))
    private var now = 0L

    private fun setUp(): Pair<EnginePlayer, FakeEngine> {
        val engine = FakeEngine()
        val sources = LocalOrServer(ServerSongs(client = { client }, session = "run"))
        return EnginePlayer(engine, sources, Random(3), clock = { now }) to engine
    }

    private fun FakeEngine.playingToken() = queue[index].source.toHttpUrl().queryParameter(PLAY_TOKEN_PARAM)

    // Fails without the change: the old entries' counts stay after a new queue.
    @Test
    fun aNewQueueLeavesNoRestartCountsBehind() {
        val (p, _) = setUp()
        p.play(songs, 0, shuffle = false)
        val first = p.state.value.current!!.key
        p.restartCurrent()
        p.next()
        val second = p.state.value.current!!.key
        p.restartCurrent()
        p.restartCurrent()
        assertEquals(mapOf(first to 1, second to 2), p.heldRestarts())
        p.play(others, 0, shuffle = false)
        assertEquals(emptyMap<Long, Int>(), p.heldRestarts())
    }

    // Fails without the change: the removed entry's count stays once no undo can bring it back.
    @Test
    fun theEntryPlayingKeepsItsCountWhileTheQueueChangesAroundIt() {
        val (p, engine) = setUp()
        p.play(songs, 0, shuffle = false)
        val first = p.state.value.current!!.key
        p.restartCurrent()
        p.next()
        val playing = p.state.value.current!!.key
        p.restartCurrent()
        // Taken out, but an undo could bring it back: its count stays.
        p.remove(listOf(first))
        assertEquals(mapOf(first to 1, playing to 1), p.heldRestarts())
        // A shuffle cannot be taken back, and nothing can bring the entry back now.
        p.setShuffle(true)
        assertEquals(mapOf(playing to 1), p.heldRestarts())
        assertEquals("run-$playing.1", engine.playingToken())
    }

    // Fails without the change: clearing the queue leaves the count behind.
    @Test
    fun anEntryAnUndoPutsBackPlaysUnderItsRestartedAddress() {
        val (p, engine) = setUp()
        p.play(songs, 0, shuffle = false)
        val first = p.state.value.current!!.key
        p.restartCurrent()
        p.next()
        p.remove(listOf(first))
        p.undo()
        assertEquals(mapOf(first to 1), p.heldRestarts())
        p.skipTo(first)
        assertEquals("run-$first.1", engine.playingToken())
        p.clear()
        assertEquals(emptyMap<Long, Int>(), p.heldRestarts())
    }

    // Fails without the change: the reopen mark stays after a new queue.
    @Test
    fun aReopenMarkGoesWithItsEntry() {
        val (p, engine) = setUp()
        p.play(songs, 0, shuffle = false)
        val first = p.state.value.current!!.key
        // Long enough after the load that the engine's own place counts.
        now = 5_000
        engine.heard = Heard(engine.queue[0].id, 30_000.0, 200_000)
        engine.emit(EngineEvent.Error(ErrorKind.FILE_CHANGED, "another file", engine.queue[0].id, null))
        assertEquals(setOf(first), p.heldReopened())
        p.play(others, 0, shuffle = false)
        assertEquals(emptySet<Long>(), p.heldReopened())
    }
}
