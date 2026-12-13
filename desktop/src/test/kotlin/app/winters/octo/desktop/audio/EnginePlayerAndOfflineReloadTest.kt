package app.winters.octo.desktop.audio

import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.offline.DesktopOffline
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.replaceEnded
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songfix.evictAndReloadSong
import app.winters.octo.desktop.versions.streamVersionTakenForSong
import app.winters.octo.desktop.versions.streamVersionsDropped
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.playback.QueueSource
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.PLAYS_FROM_STREAM
import app.winters.octo.subsonic.PLAY_TOKEN_PARAM
import app.winters.octo.subsonic.ReloadMode
import app.winters.octo.subsonic.STREAM_VERSION_CHANGES_EXTENSION
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.StreamVersions
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.ui.downloads.ReplaceEnd
import app.winters.octo.ui.downloads.Replacing
import app.winters.octo.ui.family.FamilyModel
import app.winters.octo.versions.FeedPlan
import app.winters.octo.versions.StreamVersionCursor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okio.Buffer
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities
import kotlin.random.Random

class EnginePlayerAndOfflineReloadTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue(what, check())
    }

    private fun FakeEngine.token(at: Int): String? =
        queue[at].source.toHttpUrl().queryParameter(PLAY_TOKEN_PARAM)

    @Test
    fun enginePlayerReloadCurrentPreservesPlayingStateAndPositionAndBumpsOctoPlay() {
        val client = SubsonicClient("http://music.test/".toHttpUrl(), Credentials("u", "p"), OkHttpClient())
        val engine = FakeEngine()
        var now = 0L
        val sources = LocalOrServer(ServerSongs(client = { client }, session = "run"))
        val player = EnginePlayer(engine, sources, Random(1), clock = { now })
        val songs = listOf(Song("tr-1", "Wick Man", duration = 200), Song("tr-2", "Second", duration = 200))

        player.play(songs, 0, shuffle = false)
        val firstKey = player.state.value.current!!.key
        val nextKey = player.state.value.upcoming.first().key
        assertEquals("run-$firstKey.0", engine.token(0))
        assertEquals("run-$nextKey.0", engine.token(1))

        now = 5_000L
        engine.heard = Heard(engine.queue[0].id, 42_000.0, 200_000)
        engine.calls.clear()

        player.reloadCurrent(preservePosition = true)
        assertEquals(listOf("load 2 at 0 from 42000 playing"), engine.calls)
        assertTrue(player.state.value.playing)
        assertEquals("run-$firstKey.1", engine.token(0))
        assertEquals("run-$nextKey.0", engine.token(1))

        engine.calls.clear()
        player.reloadCurrent(preservePosition = false)
        assertEquals(listOf("load 2 at 0 from 0 playing"), engine.calls)
        assertTrue(player.state.value.playing)
        assertEquals("run-$firstKey.2", engine.token(0))

        player.pause()
        now = 12_000L
        engine.heard = Heard(engine.queue[0].id, 61_500.0, 200_000)
        engine.calls.clear()

        player.reloadCurrent(preservePosition = true)
        assertEquals(listOf("load 2 at 0 from 61500 paused"), engine.calls)
        assertFalse("Reload while paused must never auto-play", player.state.value.playing)
        assertEquals("run-$firstKey.3", engine.token(0))

        engine.calls.clear()
        player.reloadCurrent(preservePosition = false)
        assertEquals(listOf("load 2 at 0 from 0 paused"), engine.calls)
        assertFalse("Restart reload while paused must never auto-play", player.state.value.playing)
        assertEquals("run-$firstKey.4", engine.token(0))
    }

    @Test
    fun silentPlayerReloadCurrentPreservesWasPlayingAndPosition() {
        var now = 0L
        val player = SilentPlayer(clock = { now })
        player.play(listOf(Song("tr-1", "Wick Man", duration = 200)), 0, shuffle = false)
        now = 25_000L
        player.reloadCurrent(preservePosition = true)
        assertTrue(player.state.value.playing)
        assertEquals(25_000L, player.positionMs())

        player.reloadCurrent(preservePosition = false)
        assertTrue(player.state.value.playing)
        assertEquals(0L, player.positionMs())

        now = 40_000L
        player.pause()
        assertEquals(15_000L, player.positionMs())
        player.reloadCurrent(preservePosition = true)
        assertFalse(player.state.value.playing)
        assertEquals(15_000L, player.positionMs())

        player.reloadCurrent(preservePosition = false)
        assertFalse(player.state.value.playing)
        assertEquals(0L, player.positionMs())
    }

    @Test
    fun filesChangedBumpsUpcomingQueueEntryWithoutInterruptingCurrentPlayback() {
        val client = SubsonicClient("http://music.test/".toHttpUrl(), Credentials("u", "p"), OkHttpClient())
        val engine = FakeEngine()
        val sources = LocalOrServer(ServerSongs(client = { client }, session = "run"))
        val player = EnginePlayer(engine, sources, Random(1))
        val songs = listOf(Song("tr-1", "First", duration = 200), Song("tr-2", "Second", duration = 200))

        player.play(songs, 0, shuffle = false)
        val firstKey = player.state.value.current!!.key
        val nextKey = player.state.value.upcoming.first().key
        engine.calls.clear()

        player.filesChanged(setOf("tr-2"))
        assertTrue(engine.calls.none { it.startsWith("load ") })
        assertTrue(engine.calls.any { it.startsWith("queue ") })
        assertEquals("run-$firstKey.0", engine.token(0))
        assertEquals("run-$nextKey.1", engine.token(1))
    }

    @Test
    fun filesChangedMatchesUpcomingLandedAliasWithoutInterruptingCurrentPlayback() {
        val client = SubsonicClient("http://music.test/".toHttpUrl(), Credentials("u", "p"), OkHttpClient())
        val engine = FakeEngine()
        var landedId: String? = "tr-9"
        val sources = LocalOrServer(ServerSongs(landed = { if (it == "ext-1") landedId else null }, client = { client }, session = "run"))
        val player = EnginePlayer(engine, sources, Random(1))
        val songs = listOf(
            Song("tr-1", "First", duration = 200),
            Song("ext-1", "Outside Song", duration = 200, isExternal = true),
        )

        player.play(songs, 0, shuffle = false)
        val firstKey = player.state.value.current!!.key
        val nextKey = player.state.value.upcoming.first().key
        engine.calls.clear()

        player.filesChanged(setOf("tr-9"))
        assertTrue(engine.calls.none { it.startsWith("load ") })
        assertTrue(engine.calls.any { it.startsWith("queue ") })
        assertEquals("run-$firstKey.0", engine.token(0))
        assertEquals("run-$nextKey.1", engine.token(1))

        landedId = "tr-10"
        engine.calls.clear()
        player.filesChanged(setOf("tr-10"))
        assertTrue(engine.calls.none { it.startsWith("load ") })
        assertEquals("run-$firstKey.0", engine.token(0))
        assertEquals("run-$nextKey.2", engine.token(1))
    }

    @Test
    fun generationFenceDiscardsInFlightStaleSyncDownloadAndRefetchesFreshBytes() = runBlocking {
        val staleStarted = CountDownLatch(1)
        val releaseStale = CountDownLatch(1)
        val streamCalls = AtomicInteger(0)
        val staleBytes = ByteArray(1024) { 0x11 }
        val freshBytes = ByteArray(2048) { 0x22 }

        server.respond("stream") {
            val n = streamCalls.incrementAndGet()
            if (n == 1) {
                staleStarted.countDown()
                releaseStale.await(5, TimeUnit.SECONDS)
                MockResponse.Builder()
                    .setHeader("Content-Type", "audio/flac")
                    .body(Buffer().write(staleBytes))
                    .build()
            } else {
                MockResponse.Builder()
                    .setHeader("Content-Type", "audio/flac")
                    .body(Buffer().write(freshBytes))
                    .build()
            }
        }
        server.answer(
            "getSong",
            """"song":{"id":"tr-1","title":"Wick Man","artist":"Drake","album":"Album","track":1,"suffix":"flac","size":2048,"duration":200}""",
        )

        val settings = SettingsStore(File(temp.root, "settings-fence.json"))
        val connection = server.connection()
        val http = OkHttpClient()
        val family = FamilyModel({ connection.client }, { false }, scope)
        val offline = DesktopOffline(
            settings,
            http,
            scope,
            File(temp.root, "kept-fence"),
            { connection },
            { emptyList() },
            family,
            {},
        ).also { it.start() }
        offline.deleteRetryDelayMs = 1L

        val initialSong = Song("tr-1", "Wick Man", artist = "Drake", album = "Album", track = 1, suffix = "flac", size = 1024)
        offline.keep(listOf(initialSong), true)

        assertTrue("first stream should begin", staleStarted.await(5, TimeUnit.SECONDS))
        val genBefore = offline.currentGeneration(connection.server.id, "tr-1")

        val job = offline.invalidateAndRefetch("tr-1")
        assertEquals(genBefore + 1, offline.currentGeneration(connection.server.id, "tr-1"))
        assertTrue(offline.isLocalBlocked(connection.server.id, "tr-1"))
        assertNull(offline.localFile("tr-1"))

        releaseStale.countDown()
        job.join()

        until("fresh download completes after stale discard") {
            val kept = offline.localFile("tr-1")
            kept != null && kept.length() == freshBytes.size.toLong()
        }
        val finalFile = offline.localFile("tr-1")!!
        assertEquals(freshBytes.size.toLong(), finalFile.length())
        assertEquals(0x22.toByte(), finalFile.readBytes()[0])
        assertTrue(streamCalls.get() >= 2)
        offline.close()
    }

    @Test
    fun freshSongsAppliedAfterLikedAndThreeStepDetachReloadRetryWorksOnWindowsHandles() = runBlocking {
        val streamCalls = AtomicInteger(0)
        val oldBytes = ByteArray(1000) { 0x33 }
        val newBytes = ByteArray(4096) { 0x44 }

        server.respond("stream") {
            val n = streamCalls.incrementAndGet()
            val bytes = if (n == 1) oldBytes else newBytes
            val mime = if (n == 1) "audio/mpeg" else "audio/flac"
            MockResponse.Builder().setHeader("Content-Type", mime).body(Buffer().write(bytes)).build()
        }
        server.answer(
            "getSong",
            """"song":{"id":"tr-1","title":"Wick Man","artist":"Drake","album":"Album","track":1,"suffix":"flac","size":4096,"duration":200,"starred":"2026-12-10T00:00:00Z"}""",
        )

        val settings = SettingsStore(File(temp.root, "settings-order.json"))
        val connection = server.connection()
        val http = OkHttpClient()
        val family = FamilyModel({ connection.client }, { false }, scope)
        val staleLiked = listOf(
            Song("tr-1", "Wick Man", artist = "Drake", album = "Album", track = 1, suffix = "mp3", size = 1000, starred = "2026-12-01T00:00:00Z"),
        )
        val offline = DesktopOffline(
            settings,
            http,
            scope,
            File(temp.root, "kept-order"),
            { connection },
            { staleLiked },
            family,
            {},
        ).also { it.start() }
        offline.deleteRetryDelayMs = 5L
        offline.keepLiked(true)

        until("initial mp3 kept") {
            val file = offline.localFile("tr-1")
            file != null && file.name.endsWith(".mp3")
        }
        val oldFile = offline.localFile("tr-1")!!

        val engine = FakeEngine()
        val sources = LocalOrServer(ServerSongs(client = { connection.client }, session = "run"), kept = { offline.localFile(it) })
        val player = EnginePlayer(engine, sources, Random(1))
        player.play(staleLiked, 0, shuffle = false)
        assertEquals(oldFile.absolutePath, engine.queue[0].source)
        player.pause()
        engine.calls.clear()

        val events = CopyOnWriteArrayList<String>()
        val deleteAttempts = AtomicInteger(0)
        offline.deleteFile = { target ->
            val attempt = deleteAttempts.incrementAndGet()
            events += "delete-$attempt"
            if (attempt < 3) false else (!target.exists() || target.delete())
        }

        val job = offline.invalidateAndRefetch("tr-1") {
            assertNull("localFile must be blocked inside onDetached before reload", offline.localFile("tr-1"))
            events += "detach"
            player.reloadCurrent(preservePosition = false)
            assertTrue("reloaded engine source must use server stream URL", engine.queue[0].source.startsWith("http"))
            assertFalse("paused playback must stay paused during handle-release reload", player.state.value.playing)
        }
        job.join()

        assertEquals("detach", events.first())
        assertTrue("delete must retry past sharing violations", deleteAttempts.get() >= 3)
        assertFalse("old file removed after retry", oldFile.exists())

        until("fresh flac downloaded using freshSongs over stale liked()") {
            val kept = offline.localFile("tr-1")
            kept != null && kept.name.endsWith(".flac") && kept.length() == newBytes.size.toLong()
        }
        val freshEntry = offline.files.single { it.id == "tr-1" }
        assertEquals(4096L, freshEntry.fileSize)
        assertTrue(freshEntry.path.endsWith(".flac"))
        offline.close()
    }

    @Test
    fun freshSongsClearsAfterSyncConsumesItSoSubsequentSyncUsesNewerMetadata() = runBlocking {
        val v1Bytes = ByteArray(1000) { 0x11 }
        val v2Bytes = ByteArray(2048) { 0x22 }
        val v3Bytes = ByteArray(4096) { 0x33 }
        var streamPayload = v1Bytes
        var streamMime = "audio/mpeg"

        server.respond("stream") {
            MockResponse.Builder()
                .setHeader("Content-Type", streamMime)
                .body(Buffer().write(streamPayload))
                .build()
        }
        server.answer(
            "getSong",
            """"song":{"id":"tr-1","title":"Wick Man","artist":"Drake","album":"Album","track":1,"suffix":"flac","size":2048,"duration":200,"starred":"2026-12-10T00:00:00Z"}""",
        )

        val settings = SettingsStore(File(temp.root, "settings-fresh-clear.json"))
        val connection = server.connection()
        val http = OkHttpClient()
        val family = FamilyModel({ connection.client }, { false }, scope)
        var currentLiked = listOf(
            Song("tr-1", "Wick Man", artist = "Drake", album = "Album", track = 1, suffix = "mp3", size = 1000, starred = "2026-12-01T00:00:00Z"),
        )
        val offline = DesktopOffline(
            settings,
            http,
            scope,
            File(temp.root, "kept-fresh-clear"),
            { connection },
            { currentLiked },
            family,
            {},
        ).also { it.start() }
        offline.deleteRetryDelayMs = 1L
        offline.keepLiked(true)

        until("initial v1 kept") {
            val file = offline.localFile("tr-1")
            file != null && file.length() == v1Bytes.size.toLong()
        }

        streamPayload = v2Bytes
        streamMime = "audio/flac"
        val job = offline.invalidateAndRefetch("tr-1")
        job.join()

        until("v2 downloaded and freshSongs cleared") {
            val file = offline.localFile("tr-1")
            file != null &&
                file.length() == v2Bytes.size.toLong() &&
                !offline.hasFreshSong(connection.server.id, "tr-1") &&
                offline.freshSongsCount() == 0
        }

        streamPayload = v3Bytes
        streamMime = "audio/flac"
        currentLiked = listOf(
            Song("tr-1", "Wick Man", artist = "Drake", album = "Album", track = 1, suffix = "flac", size = 4096, starred = "2026-12-11T00:00:00Z"),
        )
        offline.poke()

        until("subsequent sync uses v3 library metadata instead of stale freshSongs") {
            val file = offline.localFile("tr-1")
            file != null && file.length() == v3Bytes.size.toLong()
        }
        val finalFile = offline.localFile("tr-1")!!
        assertEquals(0x33.toByte(), finalFile.readBytes()[0])
        assertEquals(4096L, offline.files.single { it.id == "tr-1" }.fileSize)
        offline.close()
    }

    @Test
    fun healthReplaceEndedUndoAndStreamVersionFeedWireReloadWithoutInterruptingOtherTrack() {
        server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("search3", """"searchResult3":{"song":[]}""")
        server.answer("getSong", """"song":{"id":"tr-1","title":"Wick Man","artist":"Drake","duration":200}""")
        server.answer("libraryAction", """"libraryAction":{"id":"tr-1","action":"restore","state":"applied"}""", type = "octo")

        val settings = SettingsStore(File(temp.root, "settings-app.json"), 0)
        val http = OkHttpClient()
        val engine = FakeEngine()
        val connection = server.connection(listOf("octoSongFix:1"))
        val sources = LocalOrServer(ServerSongs(client = { connection.client }, session = "run"))
        val player = EnginePlayer(engine, sources, Random(1))
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val app = AppState(
            settings,
            Accounts(settings, SessionOnlySecrets(), http),
            http,
            appScope,
            DesktopOs.Windows,
            player,
            OnlineLyrics(http, server.address.toHttpUrl()),
            restored = connection,
        )
        try {
            val songs = listOf(Song("tr-1", "Wick Man", duration = 200), Song("tr-2", "Other Song", duration = 200))
            player.play(songs, 0, shuffle = false)
            player.pause()
            val firstKey = player.state.value.current!!.key
            engine.calls.clear()

            val replacing = Replacing(
                songId = "tr-1",
                title = "Wick Man",
                search = "srch-1",
                copyKey = "id:c-1",
                plainSong = true,
            )
            app.replaceEnded(ReplaceEnd.Replaced(replacing))
            assertEquals("load 2 at 0 from 0 paused", engine.calls.last())
            assertFalse("replaceEnded reload must preserve paused state", player.state.value.playing)
            assertEquals("run-$firstKey.1", engine.token(0))

            engine.calls.clear()
            app.noticeAction!!.run()
            until("undo restore triggered reload") { engine.calls.any { it.startsWith("load ") } }
            assertEquals("load 2 at 0 from 0 paused", engine.calls.last())
            assertEquals("run-$firstKey.2", engine.token(0))

            engine.calls.clear()
            app.streamVersionsDropped(FeedPlan(dropAll = false, dropIds = setOf("tr-1"), next = StreamVersionCursor("ep", 2)))
            assertTrue("immediate local echo for tr-1 must be suppressed", engine.calls.none { it.startsWith("load ") })
            assertEquals("run-$firstKey.2", engine.token(0))

            engine.calls.clear()
            app.streamVersionsDropped(FeedPlan(dropAll = false, dropIds = setOf("tr-1"), next = StreamVersionCursor("ep", 3)))
            assertEquals("load 2 at 0 from 0 paused", engine.calls.last())
            assertEquals("run-$firstKey.3", engine.token(0))

            player.next()
            assertEquals("tr-2", player.state.value.current?.song?.id)
            engine.calls.clear()

            app.evictAndReloadSong("tr-1", ReloadMode.Restart)
            assertTrue("replacing non-playing track must never interrupt current playback", engine.calls.none { it.startsWith("load ") })

            engine.calls.clear()
            app.streamVersionsDropped(FeedPlan(dropAll = false, dropIds = setOf("tr-1"), next = StreamVersionCursor("ep", 4)))
            assertTrue("feed drop for non-playing track must never interrupt current playback", engine.calls.none { it.startsWith("load ") })

            engine.calls.clear()
            app.streamVersionsDropped(FeedPlan(dropAll = true, dropIds = setOf("tr-2"), next = StreamVersionCursor("ep2", 1)))
            assertTrue("dropAll must not interrupt current playback", engine.calls.none { it.startsWith("load ") })
        } finally {
            app.beforeQuit()
            appScope.cancel()
        }
    }

    @Test
    fun localEchoSuppressionPreventsDoubleReloadAndDoubleOfflineInvalidationWhileAdvancingCursor() = runBlocking {
        server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("search3", """"searchResult3":{"song":[]}""")
        server.answer("getSong", """"song":{"id":"tr-1","title":"Wick Man","artist":"Drake","duration":200}""")
        val newest = AtomicLong(4)
        server.answerBy("getStreamVersionChanges") { request ->
            val since = request.url.queryParameter("since")?.toLong()
            val seq = newest.get()
            val changes = if (since == null) "" else (since + 1..seq).joinToString(",") { """{"seq":$it,"ids":["tr-1"]}""" }
            val body = """"streamVersionChanges":{"epoch":"e1","seq":$seq,"complete":true,"change":[$changes]}"""
            server.ok(body, "octo")
        }

        val settings = SettingsStore(File(temp.root, "settings-echo.json"), 0)
        val http = OkHttpClient()
        val engine = FakeEngine()
        val connection = server.connection(listOf("octoSongFix:1", "$STREAM_VERSION_CHANGES_EXTENSION:1"))
        val sources = LocalOrServer(ServerSongs(client = { connection.client }, session = "run"))
        val player = EnginePlayer(engine, sources, Random(1))
        // On the window's thread, as the app makes it: its first read of the
        // change list then starts once the server is in place.
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var now = 1_000L
        lateinit var app: AppState
        SwingUtilities.invokeAndWait {
            app = AppState(
                settings,
                Accounts(settings, SessionOnlySecrets(), http),
                http,
                appScope,
                DesktopOs.Windows,
                player,
                OnlineLyrics(http, server.address.toHttpUrl()),
                restored = connection,
            )
            app.versions.clock = { now }
        }
        try {
            until("initial stream version cursor stored") {
                settings.current.versionCursors[connection.server.id] == "4 e1"
            }
            val songs = listOf(
                Song("tr-1", "Wick Man", duration = 200),
                Song("ext-1", "Glory Box", duration = 200, isExternal = true),
            )
            player.play(songs, 0, shuffle = false)
            player.pause()
            val firstKey = player.state.value.current!!.key
            val genBefore = app.offline.currentGeneration(connection.server.id, "tr-1")
            engine.calls.clear()

            newest.set(5)
            app.evictAndReloadSong("tr-1", ReloadMode.Restart).join()
            until("cursor advanced past local echo seq 5") {
                settings.current.versionCursors[connection.server.id] == "5 e1"
            }
            app.versions.awaitIdle()

            assertEquals(1, engine.calls.count { it.startsWith("load ") })
            assertEquals("run-$firstKey.1", engine.token(0))
            assertEquals(genBefore + 1, app.offline.currentGeneration(connection.server.id, "tr-1"))

            engine.calls.clear()
            newest.set(6)
            now += 20_000L
            app.versions.refresh()
            assertEquals("6 e1", settings.current.versionCursors[connection.server.id])
            assertEquals(1, engine.calls.count { it.startsWith("load ") })
            assertEquals("run-$firstKey.2", engine.token(0))
            assertEquals(genBefore + 2, app.offline.currentGeneration(connection.server.id, "tr-1"))

            player.next()
            val extKey = player.state.value.current!!.key
            engine.calls.clear()
            app.streamVersionTakenForSong(
                "ext-1",
                extKey,
                StreamVersions(id = "ext-1", playsFrom = PLAYS_FROM_STREAM, ids = listOf("ext-1", "ext-alias")),
            )
            assertEquals(1, engine.calls.count { it.startsWith("load ") })
            assertEquals("run-$extKey.1", engine.token(1))

            engine.calls.clear()
            app.streamVersionsDropped(FeedPlan(dropAll = false, dropIds = setOf("ext-alias"), next = StreamVersionCursor("e1", 7)))
            assertTrue("streamVersionTaken local echo must be suppressed", engine.calls.none { it.startsWith("load ") })
            assertEquals("run-$extKey.1", engine.token(1))

            engine.calls.clear()
            app.streamVersionsDropped(FeedPlan(dropAll = true, dropIds = setOf("ext-1"), next = StreamVersionCursor("e2", 1)))
            assertTrue("dropAll with playing track in dropIds must never reload current", engine.calls.none { it.startsWith("load ") })
        } finally {
            app.beforeQuit()
            appScope.cancel()
        }
    }
}
