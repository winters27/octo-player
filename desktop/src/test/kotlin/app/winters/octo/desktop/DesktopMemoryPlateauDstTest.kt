package app.winters.octo.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.winters.octo.covers.coverFileName
import app.winters.octo.covers.seededPalette
import app.winters.octo.desktop.library.LibraryState
import app.winters.octo.desktop.library.PlaylistArtStore
import app.winters.octo.desktop.lyrics.FlowingLyrics
import app.winters.octo.desktop.lyrics.LinePictures
import app.winters.octo.desktop.lyrics.blurCacheSize
import app.winters.octo.desktop.lyrics.blurOf
import app.winters.octo.desktop.offline.DesktopOffline
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.player.wash.WashCovers
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.server.Connection
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SavedServer
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.system.readCheapHeap
import app.winters.octo.desktop.ui.LateClose
import app.winters.octo.lyrics.LyricLine
import app.winters.octo.lyrics.LyricWord
import app.winters.octo.lyrics.Lyrics
import app.winters.octo.lyrics.LyricsLook
import app.winters.octo.lyrics.LyricsSource
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.player.immersive.WashTuning
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.PlaylistWithSongs
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Graphics
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val SHARED_POOL_THREAD = "DefaultDispatcher-worker"

private fun threadsOutsideTheSharedPool(): List<String> =
    Thread.getAllStackTraces().keys.map { it.name }.filterNot { it.startsWith(SHARED_POOL_THREAD) }.sorted()

private fun desktopSettledHeapBytes(): Long {
    val runtime = Runtime.getRuntime()
    var lowest = Long.MAX_VALUE
    repeat(3) {
        val probe = WeakReference(ByteArray(256 * 1024))
        val deadline = System.nanoTime() + 3_000_000_000L
        while (probe.get() != null && System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(10)
        }
        System.gc()
        Thread.sleep(20)
        val used = runtime.totalMemory() - runtime.freeMemory()
        if (used < lowest) lowest = used
    }
    return lowest
}

private object DesktopNativeHeap {
    private interface LibC : Library {
        fun malloc_trim(pad: Long): Int
    }

    private val libc: LibC by lazy { Native.load("libc.so.6", LibC::class.java) }

    fun settledBytesOrNull(): Long? {
        if (!Platform.isWindows() && !Platform.isLinux()) return null
        return (1..3).minOf {
            settle()
            bytesNow()
        }
    }

    private fun bytesNow(): Long = if (Platform.isWindows()) windowsAllocated() else linuxResident()

    private fun windowsAllocated(): Long = checkNotNull(readCheapHeap()) { "process heap could not be read" }.allocatedBytes

    private fun linuxResident(): Long {
        libc.malloc_trim(0)
        val rss = File("/proc/self/status").readLines().first { it.startsWith("VmRSS:") }
        return rss.removePrefix("VmRSS:").trim().removeSuffix("kB").trim().toLong() * 1024L
    }

    private fun settle() {
        val dropped = WeakReference(Paint())
        val until = System.nanoTime() + 10_000_000_000L
        while (dropped.get() != null) {
            check(System.nanoTime() < until) { "garbage collector did not run within 10 s" }
            System.gc()
            Thread.sleep(20)
        }
        Thread.sleep(50)
    }
}

private fun okSubsonic(payload: String = ""): String {
    val extra = if (payload.isEmpty()) "" else ",$payload"
    return """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","serverVersion":"1.13.0","openSubsonic":true$extra}}"""
}

private fun fastSubsonicHttp(
    coverPng: ByteArray? = null,
    songPayload: () -> String = { """"song":[]""" },
    blockLibrary: AtomicBoolean = AtomicBoolean(false),
    canceledCalls: AtomicInteger = AtomicInteger(0),
): OkHttpClient {
    val jsonType = "application/json".toMediaType()
    val pngType = "image/png".toMediaType()
    return OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.pathSegments.lastOrNull().orEmpty()
            if (endpoint == "getCoverArt" && coverPng != null) {
                return@addInterceptor Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(coverPng.toResponseBody(pngType))
                    .build()
            }
            if (blockLibrary.get() && (endpoint == "search3" || endpoint == "getAlbumList2" || endpoint == "getHome")) {
                val deadline = System.nanoTime() + 2_000_000_000L
                while (blockLibrary.get() && System.nanoTime() < deadline) {
                    if (chain.call().isCanceled()) {
                        canceledCalls.incrementAndGet()
                        throw IOException("canceled")
                    }
                    try {
                        Thread.sleep(5)
                    } catch (_: InterruptedException) {
                        canceledCalls.incrementAndGet()
                        throw IOException("interrupted")
                    }
                }
            }
            val body = when (endpoint) {
                "ping" -> okSubsonic()
                "getOpenSubsonicExtensions" -> okSubsonic(""""openSubsonicExtensions":[]""")
                "getPlaylists" -> okSubsonic(""""playlists":{"playlist":[]}""")
                "getAlbumList2" -> okSubsonic(""""albumList2":{}""")
                "getArtists" -> okSubsonic(""""artists":{}""")
                "search3" -> okSubsonic(""""searchResult3":{${songPayload()}}""")
                "star", "unstar", "setRating", "scrobble" -> okSubsonic()
                else -> okSubsonic()
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody(jsonType))
                .build()
        }
        .build()
}

private fun syntheticConnection(http: OkHttpClient, id: String, host: String = "http://$id.local/"): Connection {
    val client = SubsonicClient(host.toHttpUrl(), Credentials("winters", "secret"), http)
    return Connection(client, SavedServer(host, "winters", id = id, label = id))
}

private fun wordSyncedLyrics(): Lyrics {
    val lines = (0 until 12).map { idx ->
        val base = idx * 4_000L
        val words = listOf("Every", "single", "word", "flows", "smoothly")
        val text = words.joinToString(" ")
        var offset = 0
        val timed = words.mapIndexed { wIdx, w ->
            val from = offset
            val to = from + w.length
            offset = to + 1
            LyricWord(startMs = base + wIdx * 700L, endMs = base + (wIdx + 1) * 700L, text = w, from = from, to = to)
        }
        LyricLine(startMs = base, endMs = base + 3_800L, text = text, words = timed)
    }
    return Lyrics(synced = true, lines = lines, source = LyricsSource.Server)
}

class DesktopMemoryPlateauDstTest {
    @get:Rule val temp = TemporaryFolder()

    private fun waitUntil(timeoutMs: Long = 5_000L, check: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!check() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue("condition timed out", check())
    }

    @Test
    fun tenThousandTrackSwitchesQueueEditsAndPlayLogsStayFlat() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = fastSubsonicHttp()
        val clock = AtomicLong(10_000L)
        val settings = SettingsStore(File(temp.root, "settings-queue.json"), 0)
        val player = SilentPlayer(clock = clock::get)
        val accounts = Accounts(settings, SessionOnlySecrets(), http)
        val conn = syntheticConnection(http, "srv-queue")
        val app = AppState(
            settings = settings,
            accounts = accounts,
            http = http,
            scope = scope,
            os = DesktopOs.Linux,
            player = player,
            lyricsLibrary = OnlineLyrics(http, "http://lyrics.local/".toHttpUrl()),
            restored = conn,
            listeningRoot = File(temp.root, "listening"),
        )
        try {
            val catalog = List(64) { idx -> Song(id = "trk-$idx", title = "Track $idx", artist = "Artist", album = "Album", duration = 20) }
            val heapLimit = 16L * 1024 * 1024

            fun runOp(step: Int) {
                val song = catalog[step % catalog.size]
                when (step % 5) {
                    0 -> player.play(listOf(song, catalog[(step + 1) % catalog.size], catalog[(step + 2) % catalog.size]))
                    1 -> player.addToQueue(listOf(song))
                    2 -> player.playNext(listOf(song))
                    3 -> {
                        clock.addAndGet(25_000L)
                        player.tick()
                    }
                    else -> {
                        player.next()
                        val upcoming = player.state.value.upcoming
                        if (upcoming.size > 8) {
                            player.remove(upcoming.take(4).map { it.key })
                        }
                    }
                }
                if (step % 100 == 0) {
                    val plId = "pl-${step / 100}"
                    app.putPlaylistView(plId, PlaylistView(conn.client, PlaylistWithSongs(plId, "Playlist $plId")))
                }
            }

            for (i in 0 until 2_000) runOp(i)
            val warmupHeap = desktopSettledHeapBytes()
            val threadsWarmup = threadsOutsideTheSharedPool().size
            for (i in 2_000 until 10_000) runOp(i)
            val endHeap = desktopSettledHeapBytes()
            val threadsAfter = threadsOutsideTheSharedPool().size

            assertTrue(player.state.value.queue.size <= 32)
            assertEquals(MAX_PLAYLIST_VIEWS, app.playlistViews.size)
            val delta = (endHeap - warmupHeap).coerceAtLeast(0L)
            val threadDelta = threadsAfter - threadsWarmup
            println("DESKTOP_QUEUE_DST_PLATEAU ops=10000 heap_warmup=$warmupHeap heap_end=$endHeap heap_delta=$delta threads_warmup=$threadsWarmup threads_after=$threadsAfter threads_delta=$threadDelta")
            assertTrue("Desktop queue DST heap grew by $delta bytes", delta <= heapLimit)
            assertTrue("Desktop queue DST leaked threads: $threadDelta of ${threadsOutsideTheSharedPool()}", threadDelta <= 16)
        } finally {
            app.beforeQuit()
            scope.cancel()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun fiftyServerSwitchesAndSignOutCyclesCancelOrphanedStoresAndCloseWashCovers() = runBlocking {
        val coverPng = Surface.makeRasterN32Premul(32, 32).use { s ->
            s.canvas.clear(0xFF4477AA.toInt())
            s.makeImageSnapshot().use { img -> img.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes } }
        }
        val blockLibrary = AtomicBoolean(true)
        val canceledCalls = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = fastSubsonicHttp(coverPng = coverPng, blockLibrary = blockLibrary, canceledCalls = canceledCalls)
        val settings = SettingsStore(File(temp.root, "settings-switch.json"), 60_000)
        val accounts = Accounts(settings, SessionOnlySecrets(), http)
        val player = SilentPlayer()
        val firstConn = syntheticConnection(http, "srv-0")
        val app = AppState(
            settings = settings,
            accounts = accounts,
            http = http,
            scope = scope,
            os = DesktopOs.Linux,
            player = player,
            lyricsLibrary = OnlineLyrics(http, "http://lyrics.local/".toHttpUrl()),
            restored = firstConn,
        )
        try {
            var threadsWarmup = 0
            for (cycle in 1..55) {
                if (cycle == 6) {
                    threadsWarmup = threadsOutsideTheSharedPool().size
                }
                val prevLibrary = app.library!!
                val prevHome = app.home!!
                val prevSearch = app.search!!
                assertTrue(prevLibrary.active)
                assertTrue(prevHome.active)
                assertTrue(prevSearch.active)

                prevHome.refresh()
                prevSearch.type("query-$cycle")
                app.washCovers.prepare(app.connection?.client, "cov-$cycle", WashTuning())
                assertTrue(app.washCovers.cachedCount() > 0)

                if (cycle % 2 == 1) {
                    app.signOut()
                    assertFalse(prevLibrary.active)
                    assertFalse(prevHome.active)
                    assertFalse(prevSearch.active)
                    assertEquals(0, app.washCovers.cachedCount())
                    val nextConn = syntheticConnection(http, "srv-$cycle")
                    app.signedIn(nextConn)
                } else {
                    val nextConn = syntheticConnection(http, "srv-$cycle")
                    app.signedIn(nextConn)
                    assertFalse(prevLibrary.active)
                    assertFalse(prevHome.active)
                    assertFalse(prevSearch.active)
                    assertEquals(0, app.washCovers.cachedCount())
                }
                LateClose.frameDrawn()
                LateClose.frameDrawn()
            }

            val lastLibrary = app.library!!
            val lastHome = app.home!!
            val lastSearch = app.search!!
            app.washCovers.prepare(app.connection?.client, "cov-final", WashTuning())
            assertTrue(app.washCovers.cachedCount() > 0)

            app.beforeQuit()
            LateClose.frameDrawn()
            LateClose.frameDrawn()

            assertFalse(lastLibrary.active)
            assertFalse(lastHome.active)
            assertFalse(lastSearch.active)
            assertFalse(app.washCovers.active)
            assertEquals(0, app.washCovers.cachedCount())

            Thread.sleep(50)
            val threadsAfter = threadsOutsideTheSharedPool().size
            val threadDelta = threadsAfter - threadsWarmup
            println("DESKTOP_SWITCH_DST cycles=55 canceled_calls=${canceledCalls.get()} threads_warmup=$threadsWarmup threads_after=$threadsAfter threads_delta=$threadDelta")
            assertTrue("Expected cancelled mid-flight calls on switch/sign-out", canceledCalls.get() > 0)
            assertTrue("Server switch cycles leaked threads: $threadDelta of ${threadsOutsideTheSharedPool()}", threadDelta <= 16)
        } finally {
            blockLibrary.set(false)
            scope.cancel()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun fiveThousandOverridesOfflineChurnAndPlaylistPaletteTrimStayBounded() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = fastSubsonicHttp(
            songPayload = {
                """"song":[{"id":"s-match","title":"Match","artist":"A","album":"B","starred":"2026-12-10T00:00:00Z","userRating":4},{"id":"s-diff","title":"Diff","artist":"A","album":"B","userRating":1}]"""
            },
        )
        val settings = SettingsStore(File(temp.root, "settings-overrides.json"), 60_000)
        val accounts = Accounts(settings, SessionOnlySecrets(), http)
        val conn = syntheticConnection(http, "srv-overrides")
        val app = AppState(
            settings = settings,
            accounts = accounts,
            http = http,
            scope = scope,
            os = DesktopOs.Linux,
            player = SilentPlayer(),
            lyricsLibrary = OnlineLyrics(http, "http://lyrics.local/".toHttpUrl()),
            restored = conn,
        )
        try {
            waitUntil { app.library?.state?.value is LibraryState.Ready }

            for (batch in 0 until 500) {
                val songs = (0 until 10).map { j ->
                    val idx = batch * 10 + j
                    Song(id = "ov-$idx", title = "Song $idx")
                }
                app.setStarred(songs, true)
                app.setRating(songs, (batch % 5) + 1)
                if (batch % 50 == 0) {
                    assertTrue(app.starOverridesCount() <= MAX_OVERRIDES)
                    assertTrue(app.ratingOverrides.size <= MAX_OVERRIDES)
                }
            }
            assertEquals(MAX_OVERRIDES, app.starOverridesCount())
            assertEquals(MAX_OVERRIDES, app.ratingOverrides.size)

            val matchSong = Song(id = "s-match", title = "Match")
            val diffSong = Song(id = "s-diff", title = "Diff")
            app.setStarred(listOf(matchSong), true)
            app.setStarred(listOf(diffSong), true)
            app.setRating(listOf(matchSong), 4)
            app.setRating(listOf(diffSong), 5)

            app.library!!.load()
            waitUntil {
                !app.ratingOverrides.containsKey("s-match") &&
                    app.ratingOverrides["s-diff"] == 5
            }
            assertFalse(app.isStarred(matchSong.copy(starred = null)))
            assertTrue(app.isStarred(diffSong.copy(starred = null)))

            var lastBatch: List<Song> = emptyList()
            for (batch in 0 until 500) {
                val songs = (0 until 10).map { j ->
                    val idx = batch * 10 + j
                    Song(id = "off-$idx", title = "Offline $idx")
                }
                lastBatch = songs
                app.offline.keep(songs, true)
                songs.forEach { s -> app.offline.markSniffed("srv/Artist/Album/${s.id}.flac") }
                assertTrue(app.offline.pickedCount() <= DesktopOffline.MAX_PICKED)
                assertTrue(app.offline.sniffedCount() <= DesktopOffline.MAX_SNIFFED)
            }
            assertEquals(DesktopOffline.MAX_PICKED, app.offline.pickedCount())
            assertEquals(DesktopOffline.MAX_SNIFFED, app.offline.sniffedCount())
            app.offline.keep(lastBatch, false)
            assertEquals(DesktopOffline.MAX_PICKED - lastBatch.size, app.offline.pickedCount())
            app.offline.clearServerState()
            assertEquals(0, app.offline.pickedCount())
            assertEquals(0, app.offline.sniffedCount())

            val artDir = File(temp.root, "playlist-art")
            val palettesDir = File(artDir, "palettes").apply { mkdirs() }
            val artStore = PlaylistArtStore(http).apply { folder = artDir }
            for (i in 0 until 600) {
                val f = File(palettesDir, coverFileName("pal-$i", "txt"))
                f.writeText(PlaylistArtStore.writePalette(seededPalette("p-$i")))
                f.setLastModified(1_700_000_000_000L + i * 1_000L)
            }
            artStore.trimPalettes(palettesDir)
            assertEquals(PlaylistArtStore.PaletteFilesMax, palettesDir.listFiles()?.size)

            for (i in 1..500) {
                blurOf(i * 0.25f)
            }
            assertTrue(blurCacheSize() <= 64)
        } finally {
            app.beforeQuit()
            scope.cancel()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun flowingLyricsWordFillReusesLayerPaintAndHoldsFlatNativeHeap() {
        val source = File("src/main/kotlin/app/winters/octo/desktop/lyrics/FlowingLyrics.kt").readText()
        assertFalse("FlowingLyrics must not allocate Paint() inside saveLayer", source.contains("canvas.saveLayer(area, Paint())"))
        assertTrue("FlowingLyrics must dispose layerPaint Skia backing", source.contains("LateClose.close(layerPaint.skiaPaint)"))

        val lyrics = wordSyncedLyrics()
        val frameStep = 16_666_667L
        var nanos = 0L
        val scene = ImageComposeScene(480, 640, Density(1f)) {
            FlowingLyrics(
                lyrics = lyrics,
                playing = true,
                trackKey = "plateau-lyrics",
                positionMs = { (nanos / 1_000_000L) % 44_000L },
                speed = { 1f },
                offsetMs = 0L,
                outputOffsetMs = 0L,
                look = LyricsLook(),
                calm = false,
                onSeek = {},
            )
        }
        try {
            fun renderFrames(count: Int) {
                repeat(count) {
                    scene.render(nanos).close()
                    LateClose.frameDrawn()
                    nanos += frameStep
                }
            }

            fun settleMemory(): Pair<Long, Long?> {
                LinePictures.drainBlurWorker()
                LateClose.frameDrawn()
                LateClose.frameDrawn()
                Graphics.purgeResourceCache()
                val jvm = desktopSettledHeapBytes()
                val native = DesktopNativeHeap.settledBytesOrNull()
                return jvm to native
            }

            renderFrames(540)
            renderFrames(300)
            val (w1Heap, w1Native) = settleMemory()

            renderFrames(300)
            val (w2Heap, w2Native) = settleMemory()

            val heapDelta = (w2Heap - w1Heap).coerceAtLeast(0L)
            val nativeDelta = if (w1Native != null && w2Native != null) (w2Native - w1Native).coerceAtLeast(0L) else -1L
            println("DESKTOP_LYRICS_DST_PLATEAU warmup=540 window1=300 window2=300 heap_w1=$w1Heap heap_w2=$w2Heap heap_delta=$heapDelta native_w1=$w1Native native_w2=$w2Native native_delta=$nativeDelta")
            val heapLimit = 8L * 1024 * 1024
            assertTrue("FlowingLyrics heap delta $heapDelta exceeded $heapLimit", heapDelta <= heapLimit)
            if (Platform.isLinux() || Platform.isWindows()) {
                assertNotNull("native heap baseline unavailable", w1Native)
                assertNotNull("native heap end unavailable", w2Native)
                val nativeLimit = if (Platform.isWindows()) 8L * 1024 * 1024 else 16L * 1024 * 1024
                assertTrue("FlowingLyrics native delta $nativeDelta exceeded $nativeLimit", nativeDelta <= nativeLimit)
            }
        } finally {
            scene.close()
            LinePictures.drainBlurWorker()
            LateClose.frameDrawn()
            LateClose.frameDrawn()
        }
    }
}
