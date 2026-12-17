// A song from the web the server is too busy to fetch (it answers 429): the player holds at that
// song, paused, instead of skipping it or marking it failed, and Play tries it again from its
// start; one the web could not find (404) is skipped like any other failure, with its own kind.
// The wait before trying again follows the server's cooldown.
package app.winters.octo.desktop.audio

import app.winters.octo.audio.EndReason
import app.winters.octo.audio.EngineEvent
import app.winters.octo.audio.ErrorKind
import app.winters.octo.desktop.player.PlayProblemKind
import app.winters.octo.desktop.player.WebWaits
import app.winters.octo.ui.imports.RETRY_AFTER_MAX_SECONDS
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
        engine.emit(EngineEvent.Error(ErrorKind.HTTP, "server answered 429", engine.queue[0].id, 90uL))
        val held = player.state.value
        assertEquals(first, held.current?.key)
        assertFalse(held.playing)
        assertEquals(PlayProblemKind.WebBusy, held.problem?.kind)
        assertEquals("ext-1", held.problem?.song?.id)
        assertEquals(90, held.problem?.retryAfterSeconds)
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
        engine.emit(EngineEvent.Error(ErrorKind.NOT_FOUND, "server answered 404", engine.queue[0].id, null))
        assertEquals(PlayProblemKind.WebGone, player.state.value.problem?.kind)
        assertTrue(engine.calls.none { it == "stop" })
    }

    @Test
    fun aBusyAnswerForASongOnTheServerIsAnOrdinaryFailure() {
        val (player, engine) = setUp()
        player.play(songs.reversed(), 0, shuffle = false)
        engine.emit(EngineEvent.Error(ErrorKind.HTTP, "server answered 429", engine.queue[0].id, null))
        assertEquals(PlayProblemKind.Failed, player.state.value.problem?.kind)
    }

    @Test
    fun retryAfterSecondsIsClampedSafely() {
        assertNull(clampRetryAfterSeconds(null))
        assertNull(clampRetryAfterSeconds(0uL))
        assertEquals(75, clampRetryAfterSeconds(75uL))
        assertEquals(RETRY_AFTER_MAX_SECONDS, clampRetryAfterSeconds(ULong.MAX_VALUE))
    }

    @Test
    fun upcomingExternal429DoesNotInterruptCurrentSongAndHoldsWhenItEnds() {
        val (player, engine) = setUp()
        val list = listOf(Song("s1", "Playing", duration = 200), Song("ext-2", "Chart", isExternal = true, duration = 200))
        player.play(list, 0, shuffle = false)
        engine.emit(EngineEvent.TrackStarted(engine.queue[0].id, 0u, null))
        assertTrue(player.state.value.soundPlaying)

        // Prefetched song 2 hits 429: song 1 keeps playing undisturbed.
        engine.emit(EngineEvent.Error(ErrorKind.HTTP, "server answered 429", engine.queue[1].id, 120uL))
        assertEquals("s1", player.state.value.current?.song?.id)
        assertTrue(player.state.value.playing)
        assertNull(player.state.value.problem)

        // When song 1 ends, the player holds cleanly at song 2 with the server's Retry-After.
        engine.emit(EngineEvent.TrackEnded(engine.queue[0].id, EndReason.FINISHED))
        val held = player.state.value
        assertEquals("ext-2", held.current?.song?.id)
        assertFalse(held.playing)
        assertEquals(PlayProblemKind.WebBusy, held.problem?.kind)
        assertEquals(120, held.problem?.retryAfterSeconds)
    }

    @Test
    fun upcomingExternal429WhilePausedDoesNotJumpAndPlayNextClearsDeferredHold() {
        val (player, engine) = setUp()
        val list = listOf(Song("s1", "Playing", duration = 200), Song("ext-2", "Chart", isExternal = true, duration = 200))
        player.play(list, 0, shuffle = false)
        engine.emit(EngineEvent.TrackStarted(engine.queue[0].id, 0u, null))
        player.pause()

        // While paused, a late 429 for the upcoming track must not jump off s1 or set WebBusy.
        engine.emit(EngineEvent.Error(ErrorKind.HTTP, "server answered 429", engine.queue[1].id, 60uL))
        assertEquals("s1", player.state.value.current?.song?.id)
        assertFalse(player.state.value.playing)
        assertNull(player.state.value.problem)

        // Resume, trigger deferred 429, then queue a local song via Play Next: s4 must not be skipped.
        player.resume()
        engine.emit(EngineEvent.TrackStarted(engine.queue[0].id, 0u, null))
        engine.emit(EngineEvent.Error(ErrorKind.HTTP, "server answered 429", engine.queue[1].id, 60uL))
        player.playNext(listOf(Song("s4", "Local Next", duration = 180)))
        engine.emit(EngineEvent.TrackEnded(engine.queue[0].id, EndReason.FINISHED))
        assertNull(player.state.value.problem)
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
