// A song from the web the server is too busy to fetch (it answers 429): the player holds at that
// song, paused, instead of skipping it or marking it failed, and Play tries it again from its
// start; one the web could not find (404) is skipped like any other failure, with its own kind.
// The wait before trying again follows the server's cooldown.
package app.winters.octo.desktop.audio

import app.winters.octo.audio.EngineEvent
import app.winters.octo.audio.ErrorKind
import app.winters.octo.desktop.player.PlayProblemKind
import app.winters.octo.desktop.player.WebWaits
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class WebBusyTest {
    private val client = SubsonicClient("http://music.test/".toHttpUrl(), Credentials("u", "p"), OkHttpClient())
    private val songs = listOf(Song("ext-1", "Found", isExternal = true, duration = 200), Song("s2", "Next", duration = 200))

    private fun setUp(): Pair<EnginePlayer, FakeEngine> {
        val engine = FakeEngine()
        val sources = LocalOrServer(ServerSongs(client = { client }, session = "run"))
        return EnginePlayer(engine, sources, Random(3), clock = { 0L }) to engine
    }

    @Test
    fun aBusyAnswerHoldsAtTheSongAndPlayTriesItAgain() {
        val (player, engine) = setUp()
        player.play(songs, 0, shuffle = false)
        val first = player.state.value.current!!.key
        engine.emit(EngineEvent.Error(ErrorKind.HTTP, "server answered 429", engine.queue[0].id))
        val held = player.state.value
        assertEquals(first, held.current?.key)
        assertFalse(held.playing)
        assertEquals(PlayProblemKind.WebBusy, held.problem?.kind)
        assertEquals("ext-1", held.problem?.song?.id)
        assertEquals("stop", engine.calls.last())
        player.resume()
        assertEquals("load 2 at 0 from 0 playing", engine.calls.last())
        assertNull(player.state.value.problem)
        assertTrue(player.state.value.playing)
    }

    @Test
    fun aSongTheWebCouldNotFindIsSkippedAsGone() {
        val (player, engine) = setUp()
        player.play(songs, 0, shuffle = false)
        engine.emit(EngineEvent.Error(ErrorKind.NOT_FOUND, "server answered 404", engine.queue[0].id))
        assertEquals(PlayProblemKind.WebGone, player.state.value.problem?.kind)
        assertTrue(engine.calls.none { it == "stop" })
    }

    @Test
    fun aBusyAnswerForASongOnTheServerIsAnOrdinaryFailure() {
        val (player, engine) = setUp()
        player.play(songs.reversed(), 0, shuffle = false)
        engine.emit(EngineEvent.Error(ErrorKind.HTTP, "server answered 429", engine.queue[0].id))
        assertEquals(PlayProblemKind.Failed, player.state.value.problem?.kind)
    }

    @Test
    fun theWaitDoublesUpToTheServersLongestAndStartsOverOnceAWebSongPlays() {
        val waits = WebWaits()
        assertEquals(listOf(60, 120, 240, 480, 900, 900), List(6) { waits.next() })
        waits.reset()
        assertEquals(60, waits.next())
    }

    @Test
    fun theStatusIsReadFromTheEnginesWords() {
        assertEquals(429, answeredStatus("server answered 429"))
        assertNull(answeredStatus("the stream kept breaking off"))
        assertTrue(webBusy(ErrorKind.HTTP, "server answered 429", songs[0]))
        assertFalse(webBusy(ErrorKind.HTTP, "server answered 503", songs[0]))
        assertFalse(webBusy(ErrorKind.HTTP, "server answered 429", songs[1]))
    }
}
