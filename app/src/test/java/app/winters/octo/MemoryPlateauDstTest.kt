package app.winters.octo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.catalog.OnlineSongEntity
import app.winters.octo.connection.MemoryPrefs
import app.winters.octo.data.CredentialVault
import app.winters.octo.data.KeptServers
import app.winters.octo.data.Session
import app.winters.octo.data.SessionState
import app.winters.octo.data.SessionStore
import app.winters.octo.data.StoredServer
import app.winters.octo.data.installTestKeystore
import app.winters.octo.data.testSessions
import app.winters.octo.device.TagReader
import app.winters.octo.discovery.AcquisitionHost
import app.winters.octo.discovery.ChartAnswer
import app.winters.octo.discovery.ChartLists
import app.winters.octo.discovery.MAX_CHART_CHOICES
import app.winters.octo.discovery.MAX_CHART_LISTS
import app.winters.octo.discovery.MAX_FAILED_SEEN
import app.winters.octo.discovery.ProgressWatch
import app.winters.octo.lyrics.LyricsAnswer
import app.winters.octo.lyrics.LyricsChoices
import app.winters.octo.lyrics.LyricsFiles
import app.winters.octo.lyrics.LyricsRepository
import app.winters.octo.lyrics.LyricsSong
import app.winters.octo.lyrics.MAX_KEEPS_CHOICES
import app.winters.octo.lyrics.MAX_REVISIONS
import app.winters.octo.lyrics.MAX_SERVER_PICKS
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.playback.PROFILES_KEPT
import app.winters.octo.playback.PROFILE_VERSION
import app.winters.octo.playback.QueueShuffleOrder
import app.winters.octo.playback.RealLengths
import app.winters.octo.playback.TransitionProfiles
import app.winters.octo.player.PlayerSettings
import app.winters.octo.player.blurCacheSize
import app.winters.octo.player.blurOf
import app.winters.octo.sound.DeckMixer
import app.winters.octo.sound.MixRig
import app.winters.octo.subsonic.Acquisition
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.ProfileSection
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.TransitionProfileAnswer
import app.winters.octo.testing.openTestCatalog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.ref.WeakReference
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

private class DstPrefsDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val next = transform(state.value)
        state.value = next
        return next
    }
}

private class DstAcquisitionHost : AcquisitionHost {
    var waitingList: List<OnlineSongEntity> = emptyList()
    var entries: List<Acquisition> = emptyList()

    override suspend fun waiting(): List<OnlineSongEntity> = waitingList

    override suspend fun acquisitions(): List<Acquisition> = entries

    override suspend fun takeIn(libraryId: String): String? = null

    override suspend fun adopt(findId: String, trackId: String) {}

    override suspend fun syncAndWait() {}
}

private fun androidSettledHeapBytes(): Long {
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

private fun syntheticAndroidHttp(): OkHttpClient {
    val jsonType = "application/json".toMediaType()
    return OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.pathSegments.lastOrNull().orEmpty()
            val country = req.url.queryParameter("country") ?: "us"
            val chart = req.url.queryParameter("chart") ?: "34"
            val body = when (endpoint) {
                "getCharts" -> """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true,"charts":{"country":"$country","chart":[{"id":"34","name":"Top","label":"Top","kind":"overall","on":true}],"countries":["us","jp","gb","de"]}}}"""
                "getTopChart" -> """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true,"topSongs":{"artist":null,"source":"apple","chart":"$chart","country":"$country","entry":[]}}}"""
                "getOpenSubsonicExtensions" -> """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true,"openSubsonicExtensions":[{"name":"songLyrics","versions":[1]},{"name":"octoTopSongs","versions":[1,2,3]}]}}"""
                "getLyricsBySongId" -> """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true,"lyricsList":{"structuredLyrics":[{"displayArtist":"Artist","displayTitle":"Title","lang":"en","synced":true,"line":[{"start":0,"value":"Line one"}]}]}}}"""
                else -> """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true}}"""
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

private fun androidProfileAnswer(id: String): TransitionProfileAnswer {
    val encoded = Base64.getEncoder().encodeToString(ByteArray(64) { 170.toByte() })
    val head = ProfileSection(startMs = 0, hopMs = 100, levels = encoded, bodyDb = -14.0, gateDb = -38.0)
    val tail = ProfileSection(startMs = 173_600, hopMs = 100, levels = encoded, bodyDb = -14.0, gateDb = -38.0)
    return TransitionProfileAnswer(id = id, ready = true, version = PROFILE_VERSION, durationMs = 180_000, bodyDb = -14.0, head = head, tail = tail)
}

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MemoryPlateauDstTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun androidMemoryPlateauAcrossLyricsChartsDownloadsMixerFlowingLyricsAndQueue() = runBlocking {
        installTestKeystore()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val http = syntheticAndroidHttp()
        val db = openTestCatalog(temp.newFolder("catalog"))
        val vault = CredentialVault()
        val sessionStore = SessionStore(MemoryPrefs())
        val stored = StoredServer(
            serverUrl = "http://octo.local/",
            username = "anna",
            passwordSealed = vault.seal("secret"),
            serverType = "octo",
            serverVersion = "1.13.0",
            isOcto = true,
            extensions = setOf("songLyrics:1", "octoTopSongs:1", "octoTopSongs:2", "octoTopSongs:3"),
            id = "srv-dst",
        )
        sessionStore.update { KeptServers(listOf(stored), active = stored.id) }
        val sessions = testSessions(store = sessionStore, vault = vault, http = http)
        assertTrue(sessions.state.value is SessionState.SignedIn)
        val settings = PlayerSettings(MemoryPrefs())
        val repo = LyricsRepository(
            context = context,
            sessions = sessions,
            sources = db.sourceDao(),
            catalog = db.dao(),
            finds = db.onlineDao(),
            tags = TagReader(context),
            files = LyricsFiles(context),
            online = OnlineLyrics(http, "http://lyrics.local/".toHttpUrl()),
            settings = settings,
            choices = LyricsChoices(DstPrefsDataStore()),
            lengths = RealLengths(),
        )
        val clock = AtomicLong(1_700_000_000_000L)
        val session = (sessions.state.value as SessionState.SignedIn).session
        val charts = ChartLists(
            signedIn = { session },
            resolve = { songs -> songs.map { null } },
            clock = clock::get,
        )
        val acqHost = DstAcquisitionHost()
        val progress = ProgressWatch(acqHost, clock = clock::get)
        val profiles = TransitionProfiles(
            fetch = { id -> if (id.endsWith("0")) null else androidProfileAnswer(id) },
            now = clock::get,
        )
        val rig = MixRig(recordSamples = false)
        val deck = rig.deck(0)
        deck.signal = { 0.1f }
        deck.play()
        deck.feed()
        rig.runFor(600.0)
        val track = rig.track(0)

        try {
            val flowingSource = File("src/main/java/app/winters/octo/player/FlowingLyrics.kt").readText()
            assertFalse("Android FlowingLyrics must not allocate Paint() inside saveLayer", flowingSource.contains("canvas.saveLayer(area, Paint())"))
            assertTrue("Android FlowingLyrics must remember layerPaint", flowingSource.contains("val layerPaint = remember { Paint() }"))

            var shuffle: androidx.media3.exoplayer.source.ShuffleOrder = QueueShuffleOrder((0 until 64).toList().toIntArray(), Random(7))

            suspend fun runLyricsStep(i: Int) {
                val songId = "find:song-$i"
                repo.notePin(songId, "kugou:$i")
                repo.retry(songId)
                if (i % 50 == 0) {
                    val ans = repo.answerFor(LyricsSong(songId, "Title $i", "Artist", "Album", 180_000L))
                    assertTrue("Expected Found lyrics with serverPick for $songId, got $ans", ans is LyricsAnswer.Found && ans.lyrics.serverPick == "kugou:$i")
                }
                if (i % 25 == 0) {
                    val hostIndex = (i / 25) % 100
                    val probeSession = Session(
                        client = SubsonicClient("http://srv-$hostIndex.local/".toHttpUrl(), Credentials("anna", "secret"), http),
                        serverType = "octo",
                        serverVersion = "1.13.0",
                        isOcto = true,
                        adminReachable = false,
                        extensions = emptySet(),
                        id = "srv-$hostIndex",
                    )
                    assertFalse(repo.keepsChoices(probeSession))
                    assertTrue(repo.keepsChoicesCount() <= MAX_KEEPS_CHOICES)
                }
                assertTrue(repo.serverPicksCount() <= MAX_SERVER_PICKS)
                assertTrue(repo.revisionsCount() <= MAX_REVISIONS)
            }

            suspend fun runChartsStep(i: Int) {
                val country = "c${i % 201}"
                val chartId = "ch-${i % 401}"
                val answer = charts.answer(chartId, country)
                assertTrue(answer is ChartAnswer.Got)
                if (i % 4 == 0) {
                    charts.choices(country)
                }
                assertTrue(charts.listsCount() <= MAX_CHART_LISTS)
                assertTrue(charts.choicesCount() <= MAX_CHART_CHOICES)
            }

            suspend fun runDownloadStep(i: Int) {
                val findId = "find:f-$i"
                val find = OnlineSongEntity(
                    id = findId,
                    sourceId = "server:octo",
                    nativeId = "f-$i",
                    title = "Song $i",
                    artist = "Artist",
                    album = "Album",
                    albumId = null,
                    artistId = null,
                    durationMs = 180_000L,
                    coverId = null,
                    mimeType = null,
                    bitrate = null,
                    seenAt = clock.get(),
                    requestedAt = clock.get(),
                    adoptedId = "",
                )
                val failed = Acquisition(
                    id = "f-$i",
                    artist = "Artist",
                    title = "Song $i",
                    state = "failed",
                    error = "missing",
                    startedAt = "2026-12-10T00:00:00Z",
                )
                acqHost.waitingList = listOf(find)
                acqHost.entries = listOf(failed)
                progress.run()
                if (i % 3 == 0) {
                    progress.retry(findId)
                }
                acqHost.waitingList = emptyList()
                acqHost.entries = emptyList()
                progress.run()
                assertTrue(progress.lastSeenCount() <= MAX_FAILED_SEEN)
                assertEquals(0, progress.passedOverCount())
            }

            fun runQueueStep(i: Int) {
                shuffle = shuffle.cloneAndInsert(i % (shuffle.length + 1), 2)
                if (shuffle.length > 48) {
                    shuffle = shuffle.cloneAndRemove(0, 2)
                }
                if (shuffle.length > 8) {
                    shuffle = shuffle.cloneAndMove(1, 3, 4)
                }
            }

            suspend fun runRange(range: IntRange, doCharts: Boolean, doDownloads: Boolean, doRoutes: Boolean) {
                for (i in range) {
                    runLyricsStep(i)
                    if (doCharts && i % 2 == 0) runChartsStep(i)
                    if (doDownloads && i % 2 == 0) runDownloadStep(i)
                    runQueueStep(i)
                    profiles.profile("prof-$i")
                    assertTrue(profiles.readyCount() <= PROFILES_KEPT)
                    assertTrue(profiles.missingCount() <= PROFILES_KEPT * 4)
                    if (doRoutes && i % 10 == 0) {
                        track.reroute("route-$i")
                        rig.runFor(2.0)
                        assertTrue(rig.routes.size <= DeckMixer.MAX_ROUTES)
                    }
                    blurOf((i % 500) * 0.25f + 0.25f)
                    assertTrue(blurCacheSize() <= 64)
                    clock.addAndGet(5L)
                }
            }

            runRange(0 until 2_000, doCharts = true, doDownloads = true, doRoutes = true)
            val warmupHeap = androidSettledHeapBytes()

            runRange(2_000 until 6_000, doCharts = true, doDownloads = true, doRoutes = true)
            val pass1Heap = androidSettledHeapBytes()

            runRange(6_000 until 10_000, doCharts = true, doDownloads = true, doRoutes = true)
            val pass2Heap = androidSettledHeapBytes()

            assertEquals(MAX_SERVER_PICKS, repo.serverPicksCount())
            assertEquals(MAX_KEEPS_CHOICES, repo.keepsChoicesCount())
            assertEquals(MAX_REVISIONS, repo.revisionsCount())
            assertEquals(MAX_CHART_LISTS, charts.listsCount())
            assertEquals(MAX_CHART_CHOICES, charts.choicesCount())
            assertTrue(progress.lastSeenCount() <= MAX_FAILED_SEEN)
            assertEquals(0, progress.passedOverCount())
            assertEquals(DeckMixer.MAX_ROUTES, rig.routes.size)
            assertTrue(blurCacheSize() <= 64)

            repo.clearCache()
            assertEquals(0, repo.serverPicksCount())
            assertEquals(0, repo.keepsChoicesCount())
            assertEquals(0, repo.revisionsCount())

            clock.addAndGet(25 * 60 * 60 * 1000L)
            charts.answer("fresh-chart", "zz")
            charts.choices("zz")
            assertEquals(1, charts.listsCount())
            assertEquals(1, charts.choicesCount())

            val heapLimit = 12L * 1024 * 1024
            val pass2Delta = (pass2Heap - pass1Heap).coerceAtLeast(0L)
            val warmupToEndDelta = (pass2Heap - warmupHeap).coerceAtLeast(0L)
            println("ANDROID_DST_PLATEAU lyrics=10000 charts=5000 downloads=5000 routes=${rig.routes.size} heap_warmup=$warmupHeap heap_pass1=$pass1Heap heap_pass2=$pass2Heap pass2_delta=$pass2Delta total_delta=$warmupToEndDelta")
            assertTrue("Android DST pass2 heap delta $pass2Delta exceeded $heapLimit", pass2Delta <= heapLimit)
        } finally {
            repo.close()
            db.close()
            File(context.cacheDir, "lyrics").deleteRecursively()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }
}
