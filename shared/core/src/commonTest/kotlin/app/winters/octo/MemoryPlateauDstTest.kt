package app.winters.octo

import app.winters.octo.animated.AnimatedArtBook
import app.winters.octo.animated.LEFT_ALONE_KEPT
import app.winters.octo.animated.NOT_NOW_PAUSE_MS
import app.winters.octo.covers.CoverAhead
import app.winters.octo.covers.CoverLanes
import app.winters.octo.covers.REMEMBERED
import app.winters.octo.liveradio.LivePlace
import app.winters.octo.liveradio.LiveSort
import app.winters.octo.liveradio.RadioBrowser
import app.winters.octo.playback.PROFILES_KEPT
import app.winters.octo.playback.PROFILE_VERSION
import app.winters.octo.playback.REAL_LENGTHS_KEPT
import app.winters.octo.playback.RealLengths
import app.winters.octo.playback.TransitionProfiles
import app.winters.octo.playback.findInserted
import app.winters.octo.playback.insertIntoShuffle
import app.winters.octo.playback.moveInShuffle
import app.winters.octo.playback.removeFromShuffle
import app.winters.octo.playback.shuffleRankFor
import app.winters.octo.subsonic.AnimatedArt
import app.winters.octo.subsonic.AnimatedArtAnswer
import app.winters.octo.subsonic.AnimatedClip
import app.winters.octo.subsonic.ProfileSection
import app.winters.octo.subsonic.TransitionProfileAnswer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.ref.WeakReference
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

private class CoreSplitMix64(private var state: Long) {
    fun nextLong(): Long {
        state += -7046029254386353131L
        var z = state
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    fun nextInt(bound: Int): Int = ((nextLong() ushr 1) % bound.coerceAtLeast(1)).toInt()
}

private fun settledJvmHeapBytes(): Long {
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

private fun syntheticRadioHttp(): OkHttpClient {
    val jsonType = "application/json".toMediaType()
    val payload = """[{"stationuuid":"st-1","name":"Test FM","url":"http://radio.test/1","url_resolved":"http://radio.test/1","codec":"MP3","bitrate":128,"hls":0,"country":"US","countrycode":"US","state":"California","tags":"jazz","homepage":"https://radio.test","clickcount":42,"lastcheckok":1}]"""
    return OkHttpClient.Builder()
        .addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(payload.toResponseBody(jsonType))
                .build()
        }
        .build()
}

private fun validProfileAnswer(id: String): TransitionProfileAnswer {
    val encoded = Base64.getEncoder().encodeToString(ByteArray(64) { 170.toByte() })
    val head = ProfileSection(startMs = 0, hopMs = 100, levels = encoded, bodyDb = -14.0, gateDb = -38.0)
    val tail = ProfileSection(startMs = 173_600, hopMs = 100, levels = encoded, bodyDb = -14.0, gateDb = -38.0)
    return TransitionProfileAnswer(id = id, ready = true, version = PROFILE_VERSION, durationMs = 180_000, bodyDb = -14.0, head = head, tail = tail)
}

class MemoryPlateauDstTest {
    @Test
    fun animatedArtBookBoundsLeftAloneUnder10kFailureBurst() = runBlocking {
        val clock = AtomicLong(1_700_000_000_000L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val book = AnimatedArtBook(
                scope = scope,
                offered = { true },
                ask = { AnimatedArtAnswer.NotNow },
                now = clock::get,
            )
            val heapLimit = 12L * 1024 * 1024
            for (i in 0 until 2_000) {
                book.art("burst-album-$i")
                assertTrue(book.leftAloneCount() <= LEFT_ALONE_KEPT)
            }
            val warmupHeap = settledJvmHeapBytes()
            for (i in 2_000 until 10_000) {
                book.art("burst-album-$i")
                if (i % 500 == 0) {
                    assertTrue(book.leftAloneCount() <= LEFT_ALONE_KEPT)
                }
            }
            val endHeap = settledJvmHeapBytes()
            assertEquals(LEFT_ALONE_KEPT, book.leftAloneCount())
            assertEquals(0, book.knownCount())
            val delta = endHeap - warmupHeap
            assertTrue("AnimatedArtBook heap delta $delta exceeded $heapLimit", delta <= heapLimit)

            clock.addAndGet(NOT_NOW_PAUSE_MS + 1_000L)
            book.art("burst-album-after-ttl")
            assertTrue(book.leftAloneCount() <= 1)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun radioBrowserBoundsKeptUnder10kCoordinateQueries() = runBlocking {
        val clock = AtomicLong(1_700_000_000_000L)
        val http = syntheticRadioHttp()
        try {
            val radio = RadioBrowser(
                http = http,
                userAgent = "Octo/dst",
                servers = { listOf("http://radio.local/") },
                now = clock::get,
            )
            val heapLimit = 12L * 1024 * 1024
            for (i in 0 until 2_000) {
                val lat = 10.0 + (i / 100) * 0.05
                val lon = -120.0 + (i % 100) * 0.05
                radio.near(LivePlace(lat, lon, "City $i"), 40_000.0, LiveSort.Distance)
                assertTrue(radio.keptCount() <= RadioBrowser.MAX_KEPT)
            }
            val warmupHeap = settledJvmHeapBytes()
            for (i in 2_000 until 10_000) {
                val lat = 10.0 + (i / 100) * 0.05
                val lon = -120.0 + (i % 100) * 0.05
                radio.near(LivePlace(lat, lon, "City $i"), 40_000.0, LiveSort.Distance)
                if (i % 500 == 0) {
                    assertTrue(radio.keptCount() <= RadioBrowser.MAX_KEPT)
                }
            }
            val endHeap = settledJvmHeapBytes()
            assertEquals(RadioBrowser.MAX_KEPT, radio.keptCount())
            val delta = endHeap - warmupHeap
            assertTrue("RadioBrowser heap delta $delta exceeded $heapLimit", delta <= heapLimit)

            clock.addAndGet(RadioBrowser.KEEP_MS + 1_000L)
            radio.near(LivePlace(51.5, -0.12, "After TTL"), 10_000.0, LiveSort.Distance)
            assertEquals(1, radio.keptCount())
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun tenThousandOpSeededPlateauAcrossCoreSubsystems() = runBlocking {
        val rng = CoreSplitMix64(0x5EED_6A10_C0AE_0001L)
        val clock = AtomicLong(1_700_000_000_000L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = syntheticRadioHttp()
        try {
            val profiles = TransitionProfiles(
                fetch = { id -> if (id.endsWith("0")) null else validProfileAnswer(id) },
                now = clock::get,
            )
            val artBook = AnimatedArtBook(
                scope = scope,
                offered = { true },
                ask = { id ->
                    when {
                        id.endsWith("0") -> AnimatedArtAnswer.NotNow
                        id.endsWith("1") -> AnimatedArtAnswer.None
                        else -> AnimatedArtAnswer.Found(AnimatedArt(square = AnimatedClip(video = "https://cdn.test/$id.m3u8")))
                    }
                },
                now = clock::get,
            )
            val radio = RadioBrowser(
                http = http,
                userAgent = "Octo/dst",
                servers = { listOf("http://radio.local/") },
                now = clock::get,
            )
            val lengths = RealLengths()
            val lanes = CoverLanes(lanes = 4)
            val ahead = CoverAhead(scope = scope, lanes = lanes, fetch = { yield() })
            var shuffleOrder = (0 until 64).toList().toIntArray()
            val queueIds = MutableList(64) { "song-$it" }

            var ops = 0
            suspend fun step() {
                ops++
                val bucket = rng.nextInt(7)
                val key = rng.nextInt(8_000)
                when (bucket) {
                    0 -> {
                        profiles.profile("prof-$key")
                        assertTrue(profiles.readyCount() <= PROFILES_KEPT)
                        assertTrue(profiles.missingCount() <= PROFILES_KEPT * 4)
                    }
                    1 -> {
                        artBook.art("alb-$key")
                        assertTrue(artBook.leftAloneCount() <= LEFT_ALONE_KEPT)
                        assertTrue(artBook.knownCount() <= 512)
                    }
                    2 -> {
                        val lat = -40.0 + (key / 100) * 0.05
                        val lon = -100.0 + (key % 100) * 0.05
                        radio.near(LivePlace(lat, lon, "Place $key"), 25_000.0, LiveSort.Distance)
                        assertTrue(radio.keptCount() <= RadioBrowser.MAX_KEPT)
                    }
                    3 -> {
                        lengths.learn("len-$key", listedMs = 180_000L, playerMs = 185_000L + (key % 5000))
                        assertTrue(lengths.corrected.value.size <= REAL_LENGTHS_KEPT)
                    }
                    4 -> {
                        ahead.want(listOf("cov-$key", "cov-${key + 1}", "cov-${key + 2}"))
                        assertTrue(ahead.rememberedCount() <= REMEMBERED)
                    }
                    5 -> {
                        val cover = "lane-$key"
                        val job = scope.launch {
                            try {
                                lanes.pass(cover) { yield() }
                            } catch (_: CancellationException) {
                            }
                        }
                        if (ops % 3 == 0) lanes.setUrgent(listOf(cover))
                        if (ops % 5 == 0) job.cancel() else job.join()
                    }
                    else -> {
                        val at = rng.nextInt(shuffleOrder.size + 1)
                        val rank = shuffleRankFor(shuffleOrder, at, shuffleOrder.size, current = 0, playNext = ops % 2 == 0)
                        shuffleOrder = insertIntoShuffle(shuffleOrder, at, 2, rank)
                        val inserted = listOf("ins-$ops-a", "ins-$ops-b")
                        queueIds.addAll(at, inserted)
                        val foundAt = findInserted(queueIds, inserted, at)
                        assertEquals(at, foundAt)
                        if (shuffleOrder.size > 48) {
                            val from = rng.nextInt(shuffleOrder.size - 2)
                            shuffleOrder = removeFromShuffle(shuffleOrder, from, from + 2)
                            queueIds.removeAt(from)
                            queueIds.removeAt(from)
                        }
                        if (shuffleOrder.size > 8) {
                            shuffleOrder = moveInShuffle(shuffleOrder, 1, 3, 4)
                        }
                        assertEquals(queueIds.size, shuffleOrder.size)
                    }
                }
                clock.addAndGet(5L)
            }

            repeat(2_000) { step() }
            ahead.stop()
            var warmupHeap = settledJvmHeapBytes()
            repeat(8_000) { step() }
            ahead.stop()
            var endHeap = settledJvmHeapBytes()

            val heapLimit = 12L * 1024 * 1024
            var attempt = 0
            while (endHeap - warmupHeap > heapLimit && attempt < 2) {
                attempt++
                warmupHeap = settledJvmHeapBytes()
                repeat(8_000) { step() }
                ahead.stop()
                endHeap = settledJvmHeapBytes()
            }

            assertTrue(profiles.readyCount() <= PROFILES_KEPT)
            assertTrue(profiles.missingCount() <= PROFILES_KEPT * 4)
            assertTrue(artBook.leftAloneCount() <= LEFT_ALONE_KEPT)
            assertTrue(artBook.knownCount() <= 512)
            assertTrue(radio.keptCount() <= RadioBrowser.MAX_KEPT)
            assertTrue(lengths.corrected.value.size <= REAL_LENGTHS_KEPT)
            assertTrue(ahead.rememberedCount() <= REMEMBERED)
            assertEquals(0, ahead.runningCount())
            assertEquals(0, lanes.queued)

            val delta = (endHeap - warmupHeap).coerceAtLeast(0L)
            println("SHARED_CORE_DST_PLATEAU ops=$ops heap_warmup=$warmupHeap heap_end=$endHeap heap_delta=$delta")
            assertTrue("shared:core heap grew by $delta bytes between warmup and end", delta <= heapLimit)
        } finally {
            scope.cancel()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }
}
