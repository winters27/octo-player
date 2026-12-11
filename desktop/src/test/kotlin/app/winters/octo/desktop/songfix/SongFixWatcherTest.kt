package app.winters.octo.desktop.songfix

import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.audio.EnginePlayer
import app.winters.octo.desktop.audio.FakeEngine
import app.winters.octo.desktop.audio.LocalOrServer
import app.winters.octo.desktop.audio.ServerSongs
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.songfix.SONG_FIX_MAX_POLL_TICKS
import app.winters.octo.songfix.SongFixEvent
import app.winters.octo.songfix.SongFixSheetState
import app.winters.octo.songfix.SongFixSubmitKind
import app.winters.octo.songfix.SongFixTarget
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.subsonic.FixIssue
import app.winters.octo.subsonic.PLAY_TOKEN_PARAM
import app.winters.octo.subsonic.SONG_FIX_EXTENSION
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class SongFixWatcherTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val target = SongFixTarget(
        songId = "tr-1",
        title = "Wick Man",
        artist = "Drake",
    )

    private val optionsJson =
        """"songFixOptions":{"id":"tr-1","origin":"library","canReplace":true,"canRequestFix":false,"canEditMetadata":true,"canPickManually":true,"canPickStreamVersion":false,"canOpenManage":false,"serverMode":"octo","metadataPaths":{"canLookupTags":true,"canSwapCover":true,"canChooseLyrics":true,"canOpenManage":false}}"""

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun waitFor(label: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(15)
        assertTrue("Timed out waiting for $label", check())
    }

    @Test
    fun dismissingDialogWhileSubmitInFlightContinuesPollAndRunsDoneSideEffectsOnce() {
        val submitEntered = CountDownLatch(1)
        val releaseSubmit = CountDownLatch(1)
        val pollCalls = AtomicInteger(0)

        server.answer("getSongFixOptions", optionsJson, type = "octo")
        server.answerBy("fixSong") {
            submitEntered.countDown()
            releaseSubmit.await(5, TimeUnit.SECONDS)
            server.ok(""""songFix":{"fixId":"fx-1","id":"tr-1","issue":"instrumental","state":"searching"}""", "octo")
        }
        server.answerBy("getSongFixStatus") {
            val n = pollCalls.incrementAndGet()
            if (n == 1) {
                server.ok(""""songFix":{"fixId":"fx-1","id":"tr-1","issue":"instrumental","state":"checking","candidateIndex":1,"candidateTotal":2}""", "octo")
            } else {
                server.ok(""""songFix":{"fixId":"fx-1","id":"tr-1","issue":"instrumental","state":"done","reloadMode":"restart","revision":"5","putBackAvailable":true}""", "octo")
            }
        }

        val doneEvents = CopyOnWriteArrayList<Pair<SongFixTarget, SongFixSheetState.Done>>()
        val client = server.client()
        val watcher = SongFixWatcher(
            scope = scope,
            client = { client },
            onDone = { t, d -> doneEvents += t to d },
            onManualPick = { _, _ -> },
            pollIntervalMs = 10L,
        )

        val session = watcher.attach(target, SongFixEvent.Open(target, online = true))
        waitFor("options loaded") { session.state.value is SongFixSheetState.Chooser }

        session.dispatch(SongFixEvent.SelectIssue(FixIssue.Instrumental))
        session.submit(SongFixSubmitKind.Replace)
        assertTrue(submitEntered.await(5, TimeUnit.SECONDS))

        session.detach()
        assertEquals(1, watcher.activeSessionCount())

        releaseSubmit.countDown()
        waitFor("done callback ran after detach") { doneEvents.size == 1 }
        waitFor("finished detached session pruned") { watcher.activeSessionCount() == 0 }

        assertEquals(1, doneEvents.size)
        assertEquals("tr-1", doneEvents.single().first.songId)
        assertEquals("5", doneEvents.single().second.snapshot.revision)
        assertTrue(doneEvents.single().second.snapshot.putBackAvailable)
        assertEquals(2, pollCalls.get())
    }

    @Test
    fun reopeningDialogForSameSongReattachesWithoutDuplicatePollAndManualPickRunsWhileDetached() {
        val firstPollEntered = CountDownLatch(1)
        val releaseFirstPoll = CountDownLatch(1)
        val pollCalls = AtomicInteger(0)

        server.answer(
            "getSongFixOptions",
            """"songFixOptions":{"id":"tr-1","origin":"library","canReplace":true,"canPickManually":true,"activeFix":{"fixId":"fx-active","id":"tr-1","issue":"instrumental","state":"searching"}}""",
            type = "octo",
        )
        server.answerBy("getSongFixStatus") {
            val n = pollCalls.incrementAndGet()
            if (n == 1) {
                firstPollEntered.countDown()
                releaseFirstPoll.await(5, TimeUnit.SECONDS)
                server.ok(""""songFix":{"fixId":"fx-active","id":"tr-1","issue":"instrumental","state":"checking","candidateIndex":2,"candidateTotal":3}""", "octo")
            } else {
                server.ok(""""songFix":{"fixId":"fx-active","id":"tr-1","issue":"instrumental","state":"manualPick","searchId":"srch-88"}""", "octo")
            }
        }

        val manualEvents = CopyOnWriteArrayList<Pair<SongFixTarget, SongFixSheetState.ManualPick>>()
        val client = server.client()
        val watcher = SongFixWatcher(
            scope = scope,
            client = { client },
            onDone = { _, _ -> },
            onManualPick = { t, m -> manualEvents += t to m },
            pollIntervalMs = 15L,
        )

        val first = watcher.attach(target, SongFixEvent.Open(target, online = true))
        waitFor("active fix enters working") { first.state.value is SongFixSheetState.Working }
        assertTrue(firstPollEntered.await(5, TimeUnit.SECONDS))

        first.detach()
        assertTrue(watcher.isPolling("tr-1"))

        val reopened = watcher.attach(target, SongFixEvent.Open(target, online = true))
        assertSame(first, reopened)
        assertEquals(1, server.endpoints().count { it == "getSongFixOptions" })
        assertEquals(1, pollCalls.get())

        reopened.detach()
        releaseFirstPoll.countDown()

        waitFor("manual pick callback ran after detach") { manualEvents.size == 1 }
        waitFor("detached manual pick session pruned") { watcher.activeSessionCount() == 0 }
        assertEquals("srch-88", manualEvents.single().second.searchId)
        assertEquals(2, pollCalls.get())
    }

    @Test
    fun cancelAllStopsActivePollAndSuppressesLateSideEffects() {
        val pollEntered = CountDownLatch(1)
        val releasePoll = CountDownLatch(1)

        server.answer(
            "getSongFixOptions",
            """"songFixOptions":{"id":"tr-1","origin":"library","canReplace":true,"activeFix":{"fixId":"fx-cancel","id":"tr-1","state":"searching"}}""",
            type = "octo",
        )
        server.answerBy("getSongFixStatus") {
            pollEntered.countDown()
            releasePoll.await(5, TimeUnit.SECONDS)
            server.ok(""""songFix":{"fixId":"fx-cancel","id":"tr-1","state":"done","reloadMode":"restart"}""", "octo")
        }

        val doneCount = AtomicInteger(0)
        val client = server.client()
        val watcher = SongFixWatcher(
            scope = scope,
            client = { client },
            onDone = { _, _ -> doneCount.incrementAndGet() },
            onManualPick = { _, _ -> },
            pollIntervalMs = 10L,
        )

        val session = watcher.attach(target, SongFixEvent.Open(target, online = true))
        assertTrue("poll started", pollEntered.await(5, TimeUnit.SECONDS))

        watcher.cancelAll()
        assertSame(SongFixSheetState.Closed, session.state.value)
        assertEquals(0, watcher.activeSessionCount())

        releasePoll.countDown()
        Thread.sleep(60)
        assertEquals(0, doneCount.get())
    }

    @Test
    fun pollStopsAtMaxTicksAndCleansUpDetachedSession() {
        val statusCalls = AtomicInteger(0)
        server.answer(
            "getSongFixOptions",
            """"songFixOptions":{"id":"tr-1","origin":"library","canReplace":true,"activeFix":{"fixId":"fx-bound","id":"tr-1","state":"searching"}}""",
            type = "octo",
        )
        server.answerBy("getSongFixStatus") {
            statusCalls.incrementAndGet()
            server.ok(""""songFix":{"fixId":"fx-bound","id":"tr-1","state":"searching"}""", "octo")
        }

        val client = server.client()
        val watcher = SongFixWatcher(
            scope = scope,
            client = { client },
            onDone = { _, _ -> },
            onManualPick = { _, _ -> },
            pollIntervalMs = 0L,
            maxPollTicks = 8,
        )

        val session = watcher.attach(target, SongFixEvent.Open(target, online = true))
        waitFor("working started") { session.state.value is SongFixSheetState.Working }
        session.detach()

        waitFor("poll stopped at max ticks and pruned") {
            !watcher.isPolling("tr-1") && watcher.activeSessionCount() == 0
        }
        assertEquals(8, statusCalls.get())
        val finalState = session.state.value as SongFixSheetState.Working
        assertEquals(8, finalState.pollCount)
    }

    @Test
    fun appStateSongFixDoneReloadsAndShowsUndoNoticeAfterDialogDetached() {
        val submitEntered = CountDownLatch(1)
        val releaseSubmit = CountDownLatch(1)

        server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("search3", """"searchResult3":{"song":[]}""")
        server.answer("getSong", """"song":{"id":"tr-1","title":"Wick Man","artist":"Drake","duration":200}""")
        server.answer("getSongFixOptions", optionsJson, type = "octo")
        server.answerBy("fixSong") {
            submitEntered.countDown()
            releaseSubmit.await(5, TimeUnit.SECONDS)
            server.ok(""""songFix":{"fixId":"fx-app","id":"tr-1","issue":"instrumental","state":"done","reloadMode":"restart","revision":"9","putBackAvailable":true}""", "octo")
        }

        val settings = SettingsStore(File(temp.root, "settings-watcher.json"), 0)
        val http = OkHttpClient()
        val engine = FakeEngine()
        val connection = server.connection(listOf("$SONG_FIX_EXTENSION:1"))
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
            player.play(listOf(Song("tr-1", "Wick Man", artist = "Drake", duration = 200)), 0, shuffle = false)
            player.pause()
            val key = player.state.value.current!!.key
            engine.calls.clear()

            val session = app.songFix.attach(target, SongFixEvent.Open(target, online = true))
            waitFor("chooser ready") { session.state.value is SongFixSheetState.Chooser }
            session.dispatch(SongFixEvent.SelectIssue(FixIssue.Instrumental))
            session.submit(SongFixSubmitKind.Replace)
            assertTrue(submitEntered.await(5, TimeUnit.SECONDS))

            session.detach()
            releaseSubmit.countDown()

            waitFor("app reloaded track and showed Undo notice") {
                engine.calls.any { it.startsWith("load ") } &&
                    app.notice == SongFixWords.replacedToast("Wick Man") &&
                    app.noticeAction?.label == SongFixWords.UNDO
            }
            assertEquals("run-$key.1", engine.queue[0].source.toHttpUrl().queryParameter(PLAY_TOKEN_PARAM))
        } finally {
            app.beforeQuit()
            appScope.cancel()
        }
    }

    @Test
    fun trashAndRestoreTrackRestoredSongsAndSurfacePartialFailures() {
        server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("search3", """"searchResult3":{"song":[]}""")
        server.answerBy("libraryAction") { request ->
            val id = request.url.queryParameter("id")
            val action = request.url.queryParameter("action")
            when {
                action == "remove" && id == "tr-a" ->
                    server.ok(""""libraryAction":{"id":"tr-a","action":"remove","state":"failed","detail":"Locked file"}""", "octo")
                action == "remove" && id == "tr-b" ->
                    server.ok(""""libraryAction":{"id":"tr-b","action":"remove","state":"applied"}""", "octo")
                action == "restore" && id == "tr-a" ->
                    server.ok(""""libraryAction":{"id":"tr-a","action":"restore","state":"failed","detail":"Missing backup"}""", "octo")
                else ->
                    server.ok(""""libraryAction":{"id":"$id","action":"$action","state":"applied"}""", "octo")
            }
        }

        val settings = SettingsStore(File(temp.root, "settings-trash.json"), 0)
        val http = OkHttpClient()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val app = AppState(
            settings,
            Accounts(settings, SessionOnlySecrets(), http),
            http,
            appScope,
            DesktopOs.Windows,
            restored = server.connection(listOf("$SONG_FIX_EXTENSION:1")),
        )
        try {
            val songs = listOf(Song("tr-a", "Song A"), Song("tr-b", "Song B"))
            app.moveSongsToTrash(songs)
            waitFor("partial move notice shown") {
                app.notice == "Moved Song B to Trash. 1 could not be moved." &&
                    app.noticeDetail == "Locked file"
            }
            assertEquals(SongFixWords.UNDO, app.noticeAction?.label)

            app.restoreSongsFromTrash(songs)
            waitFor("partial restore notice names restored song") {
                app.notice == "Restored Song B from Trash. 1 could not be restored." &&
                    app.noticeDetail == "Missing backup"
            }
        } finally {
            app.beforeQuit()
            appScope.cancel()
        }
    }
}
