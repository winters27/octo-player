package app.winters.octo.desktop.listening

import app.winters.octo.audio.EngineEvent
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.audio.EnginePlayer
import app.winters.octo.desktop.audio.FakeEngine
import app.winters.octo.desktop.audio.Heard
import app.winters.octo.desktop.audio.LOCAL_PREFIX
import app.winters.octo.desktop.audio.LocalOrServer
import app.winters.octo.desktop.audio.ServerSongs
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.subsonic.OCTO_BEATS_PARAM
import app.winters.octo.subsonic.OCTO_PLAYBACK_REPORT
import app.winters.octo.subsonic.PLAY_TOKEN_PARAM
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class DesktopPlaybackReportTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var now = 0L

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(20)
    }

    private fun reports() =
        server.calls.filter { it.url.pathSegments.last() == "reportPlayback" }

    @Test
    fun serverSongsAddsOctoBeatsOnlyOnEntryStreamsWhenSupported() {
        val client = server.client()
        val off = ServerSongs(client = { client }, session = "run", reportsPlayback = { false })
        val on = ServerSongs(client = { client }, session = "run", reportsPlayback = { true })

        val bare = on.addressOf(Song("ext-1", "Found"))!!
        assertNull(bare.source.toHttpUrl().queryParameter(PLAY_TOKEN_PARAM))
        assertNull(bare.source.toHttpUrl().queryParameter(OCTO_BEATS_PARAM))
        assertNull(bare.playId)
        assertNull(bare.playToken)

        val unsupported = off.addressOf(QueueEntry(3, Song("ext-1", "Found")), 0)!!
        assertEquals("run-3.0", unsupported.source.toHttpUrl().queryParameter(PLAY_TOKEN_PARAM))
        assertNull(unsupported.source.toHttpUrl().queryParameter(OCTO_BEATS_PARAM))

        val supported = on.addressOf(QueueEntry(3, Song("ext-1", "Found")), 0)!!
        assertEquals("run-3.0", supported.source.toHttpUrl().queryParameter(PLAY_TOKEN_PARAM))
        assertEquals("1", supported.source.toHttpUrl().queryParameter(OCTO_BEATS_PARAM))
        assertEquals("ext-1", supported.playId)
        assertEquals("run-3.0", supported.playToken)
    }

    @Test
    fun enginePlayerKeepsSoundPlayingFalseUntilAudibleAndPinsPlayIdentityAcrossMidPlayLanding() {
        val engine = FakeEngine()
        var landedId: String? = null
        val sources = LocalOrServer(
            ServerSongs(
                client = { server.client() },
                landed = { if (it == "ext-1") landedId else null },
                session = "run",
                reportsPlayback = { true },
            ),
        )
        val player = EnginePlayer(engine, sources, Random(1), clock = { now })
        val first = Song("ext-1", "Outside", isExternal = true, duration = 200)
        val second = Song("s2", "Library", duration = 180)

        player.play(listOf(first, second))
        val entryKey = player.state.value.current!!.key
        assertTrue(player.state.value.playing)
        assertFalse(player.state.value.soundPlaying)
        assertEquals("ext-1", player.state.value.playId)
        assertEquals("run-$entryKey.0", player.state.value.playToken)

        // Mid-play landing + syncQueue (addToQueue) must NOT overwrite the opened playId.
        landedId = "lib-99"
        player.addToQueue(listOf(Song("s3", "Third", duration = 120)))
        assertEquals("ext-1", player.state.value.playId)
        assertEquals("run-$entryKey.0", player.state.value.playToken)

        // TrackStarted turns soundPlaying true.
        engine.emit(EngineEvent.TrackStarted("q:$entryKey", 0u, null))
        assertTrue(player.state.value.soundPlaying)

        // restartCurrent resets soundPlaying to false until TrackStarted/Position.
        player.restartCurrent()
        assertFalse(player.state.value.soundPlaying)
        assertEquals("run-$entryKey.1", player.state.value.playToken)

        // Position while playing and not buffering turns soundPlaying true even without TrackStarted.
        engine.heard = Heard("q:$entryKey", 500.0, 200_000L)
        engine.emit(EngineEvent.Position("q:$entryKey", 500.0))
        assertTrue(player.state.value.soundPlaying)

        // QueueEnded sets queueEnded=true and soundPlaying=false; resume clears queueEnded.
        engine.emit(EngineEvent.QueueEnded)
        assertTrue(player.state.value.queueEnded)
        assertFalse(player.state.value.soundPlaying)
        player.resume()
        assertFalse(player.state.value.queueEnded)

        // pause -> resume recovers soundPlaying via EngineEvent.Position (no TrackStarted).
        engine.heard = Heard("q:$entryKey", 1_000.0, 200_000L)
        engine.emit(EngineEvent.Position("q:$entryKey", 1_000.0))
        assertTrue(player.state.value.soundPlaying)
        player.pause()
        assertFalse(player.state.value.soundPlaying)
        player.resume()
        assertFalse(player.state.value.soundPlaying)
        engine.heard = Heard("q:$entryKey", 1_250.0, 200_000L)
        engine.emit(EngineEvent.Position("q:$entryKey", 1_250.0))
        assertTrue(player.state.value.soundPlaying)
        player.close()
    }

    @Test
    fun shortSongQueueEndedAndResumePreserveOutgoingPositionAndReEnterTrack() {
        server.answer("reportPlayback", """"octoListening":true""")
        val engine = FakeEngine()
        val conn = server.connection(extensions = listOf("$OCTO_PLAYBACK_REPORT:1"))
        val sources = LocalOrServer(
            ServerSongs(client = { conn.client }, session = "desk", reportsPlayback = { true }),
        )
        val player = EnginePlayer(engine, sources, Random(1), clock = { now })
        val settings = SettingsStore(File(temp.root, "settings-short.json"), 0)
        val reporter = PlayReporter(
            player = player,
            settings = settings,
            connection = { conn },
            root = temp.root,
            scope = scope,
            io = Dispatchers.Unconfined,
            clock = { now },
            wallClock = { 5_000 + now },
        )
        val job = reporter.start()

        val interlude = Song("ext-short", "Interlude", isExternal = true, duration = 8)
        player.play(listOf(interlude))
        val entryKey = player.state.value.current!!.key
        now = 200L
        engine.heard = Heard("q:$entryKey", 200.0, 8_000L)
        engine.emit(EngineEvent.TrackStarted("q:$entryKey", 0u, null))
        waitFor { reports().size >= 2 }

        // Advance to 7.8s via Position (no state republish), then QueueEnded at 8s.
        now = 8_000L
        engine.heard = Heard("q:$entryKey", 7_800.0, 8_000L)
        engine.emit(EngineEvent.Position("q:$entryKey", 7_800.0))
        engine.emit(EngineEvent.QueueEnded)
        waitFor { reports().size >= 3 }
        assertEquals("stopped", reports()[2].url.queryParameter("state"))
        assertTrue(reports()[2].url.queryParameter("positionMs")!!.toLong() >= 7_800L)

        // Resuming after QueueEnded must re-enter track() and emit starting again.
        now = 9_000L
        engine.heard = Heard("q:$entryKey", 0.0, 8_000L)
        player.resume()
        waitFor { reports().size >= 4 }
        assertEquals("starting", reports()[3].url.queryParameter("state"))

        reporter.flush()
        job.cancel()
        player.close()
    }

    @Test
    fun playReporterSendsMarkedReportsWhenEnabledAndStopsOnLocalItemOrFlush() {
        server.answer("reportPlayback", """"octoListening":true""")
        val engine = FakeEngine()
        val conn = server.connection(extensions = listOf("$OCTO_PLAYBACK_REPORT:1"))
        val sources = LocalOrServer(
            ServerSongs(client = { conn.client }, session = "desk", reportsPlayback = { true }),
        )
        val player = EnginePlayer(engine, sources, Random(1), clock = { now })
        val settings = SettingsStore(File(temp.root, "settings.json"), 0)

        val reporter = PlayReporter(
            player = player,
            settings = settings,
            connection = { conn },
            root = temp.root,
            scope = scope,
            io = Dispatchers.Unconfined,
            clock = { now },
            wallClock = { 5_000 + now },
        )
        val job = reporter.start()

        val outside = Song("ext-7", "Found", isExternal = true, duration = 200)
        val local = Song("${LOCAL_PREFIX}/tmp/local.flac", "Local", duration = 120)
        player.play(listOf(outside, local))
        val entryKey = player.state.value.current!!.key
        val token0 = "desk-$entryKey.0"

        waitFor { reports().size >= 1 }
        assertEquals("starting", reports()[0].url.queryParameter("state"))
        assertEquals("ext-7", reports()[0].url.queryParameter("mediaId"))
        assertEquals(token0, reports()[0].url.queryParameter(PLAY_TOKEN_PARAM))
        assertEquals("1", reports()[0].url.queryParameter(OCTO_BEATS_PARAM))
        assertEquals("true", reports()[0].url.queryParameter("ignoreScrobble"))

        // Audio actually starts -> playing.
        now = 500L
        engine.heard = Heard("q:$entryKey", 100.0, 200_000L)
        engine.emit(EngineEvent.TrackStarted("q:$entryKey", 0u, null))
        waitFor { reports().size >= 2 }
        assertEquals("playing", reports()[1].url.queryParameter("state"))

        // Version pick restart -> starting with .1, NO stopped for .0.
        now = 5_000L
        player.restartCurrent()
        waitFor { reports().size >= 3 }
        assertEquals("starting", reports()[2].url.queryParameter("state"))
        assertEquals("desk-$entryKey.1", reports()[2].url.queryParameter(PLAY_TOKEN_PARAM))
        assertFalse(reports().any { it.url.queryParameter("state") == "stopped" })

        // Switching to a local file emits stopped for the outgoing server stream and nothing for local.
        now = 8_000L
        player.next()
        waitFor { reports().size >= 4 }
        assertEquals("stopped", reports()[3].url.queryParameter("state"))
        assertEquals("ext-7", reports()[3].url.queryParameter("mediaId"))
        assertEquals("desk-$entryKey.1", reports()[3].url.queryParameter(PLAY_TOKEN_PARAM))

        reporter.flush()
        job.cancel()
        player.close()
    }

    @Test
    fun playReporterSuppressesReportsWhenReportPlaysIsOffAndStopsMidSong() {
        server.answer("reportPlayback", """"octoListening":true""")
        val engine = FakeEngine()
        val conn = server.connection(extensions = listOf("$OCTO_PLAYBACK_REPORT:1"))
        val settings = SettingsStore(File(temp.root, "settings-report-off.json"), 0)
        settings.update { it.copy(listening = it.listening.copy(reportPlays = false)) }
        val sources = LocalOrServer(
            ServerSongs(client = { conn.client }, session = "desk", reportsPlayback = { settings.current.listening.reportPlays }),
        )
        val player = EnginePlayer(engine, sources, Random(1), clock = { now })
        val reporter = PlayReporter(
            player = player,
            settings = settings,
            connection = { conn },
            root = temp.root,
            scope = scope,
            io = Dispatchers.Unconfined,
            clock = { now },
            wallClock = { 5_000 + now },
        )
        val job = reporter.start()

        val outside = Song("ext-7", "Found", isExternal = true, duration = 200)
        player.play(listOf(outside))
        val entryKey = player.state.value.current!!.key
        engine.emit(EngineEvent.TrackStarted("q:$entryKey", 0u, null))
        Thread.sleep(100)
        assertTrue("reportPlayback must stay silent while reportPlays is off", reports().isEmpty())

        // Turning reportPlays back on resumes reporting; turning it off mid-song emits stopped and stops further reports.
        settings.update { it.copy(listening = it.listening.copy(reportPlays = true)) }
        waitFor { reports().size >= 1 }
        assertEquals("starting", reports()[0].url.queryParameter("state"))

        settings.update { it.copy(listening = it.listening.copy(reportPlays = false)) }
        waitFor { reports().any { it.url.queryParameter("state") == "stopped" } }
        val stoppedCount = reports().size
        now = 2_000L
        player.pause()
        player.resume()
        Thread.sleep(100)
        assertEquals("no further reports after turning reportPlays off", stoppedCount, reports().size)

        reporter.flush()
        job.cancel()
        player.close()
    }

    @Test
    fun playReporterSendsNothingWithoutOctoPlaybackReportExtension() {
        server.answer("reportPlayback", """"octoListening":true""")
        val engine = FakeEngine()
        val conn = server.connection(extensions = emptyList())
        val sources = LocalOrServer(
            ServerSongs(client = { conn.client }, session = "desk", reportsPlayback = { false }),
        )
        val player = EnginePlayer(engine, sources, Random(1), clock = { now })
        val settings = SettingsStore(File(temp.root, "settings-off.json"), 0)
        val reporter = PlayReporter(
            player = player,
            settings = settings,
            connection = { conn },
            root = temp.root,
            scope = scope,
            io = Dispatchers.Unconfined,
            clock = { now },
            wallClock = { 5_000 + now },
        )
        val job = reporter.start()
        player.play(listOf(Song("ext-1", "Found", isExternal = true, duration = 200)))
        val entryKey = player.state.value.current!!.key
        engine.emit(EngineEvent.TrackStarted("q:$entryKey", 0u, null))
        Thread.sleep(100)
        assertTrue(reports().isEmpty())
        reporter.flush()
        job.cancel()
        player.close()
    }
}
