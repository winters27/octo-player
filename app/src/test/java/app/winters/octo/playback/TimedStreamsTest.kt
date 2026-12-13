package app.winters.octo.playback

import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.nio.ByteBuffer

// Smaller streams read with Media3's own readers over what Octo really sends
// (resources/timed: a 10 s song in each format from its start and from 6 s,
// captured from the released server, with no length and no ranges).
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class TimedStreamsTest {
    private val types = mapOf(DownloadFormat.Opus to "audio/ogg", DownloadFormat.Aac to "audio/aac", DownloadFormat.Mp3 to "audio/mpeg")

    private fun sent(format: DownloadFormat, seconds: Long): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/timed/${format.param}-$seconds.${format.param}")).readBytes()

    private inner class Server(val format: DownloadFormat, val lengthKnown: Boolean = false, var breakAt: Int = Int.MAX_VALUE) : DataSource.Factory {
        val asked = mutableListOf<Pair<Long, Long>>()

        override fun createDataSource(): DataSource = object : DataSource {
            private var bytes = ByteArray(0)
            private var at = 0
            private var uri: Uri? = null

            override fun addTransferListener(transferListener: TransferListener) = Unit

            override fun open(dataSpec: DataSpec): Long {
                uri = dataSpec.uri
                val seconds = parseStreamUri(dataSpec.uri.toString())?.startSeconds ?: 0L
                asked += seconds to dataSpec.position
                bytes = sent(format, seconds)
                at = dataSpec.position.toInt()
                return if (lengthKnown) (bytes.size - at).toLong() else C.LENGTH_UNSET.toLong()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (at >= breakAt) {
                    breakAt = Int.MAX_VALUE
                    throw IOException("the connection broke")
                }
                if (at >= bytes.size) return C.RESULT_END_OF_INPUT
                val count = minOf(length, bytes.size - at, 4_096)
                bytes.copyInto(buffer, offset, at, at + count)
                at += count
                return count
            }

            override fun getUri(): Uri? = uri

            override fun getResponseHeaders() = mapOf("Content-Type" to listOf(types.getValue(format)))

            override fun close() = Unit
        }
    }

    private val usual = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)

    private fun songOf(format: DownloadFormat) = StreamRef("server:a", "s1", "audio/flac", 900_000, size = 1_000)
        .pin(streamRequest("audio/flac", 900_000, StreamQuality.Kbps128, format))

    private fun sources(server: Server, savedWhole: Boolean = false, startsPartway: Boolean = true): DataSource.Factory =
        timedSources(server, server, { it.scheme == STREAM_SCHEME }, { it }, { savedWhole }, { startsPartway })

    private fun reader(sources: DataSource.Factory, format: DownloadFormat, extractors: ExtractorsFactory = TimedExtractorsFactory(usual) { 10_500L }) =
        MediaExtractorCompat(extractors, StableUriDataSource.Factory(sources)).apply {
            setDataSource(streamUri(songOf(format)).toUri(), 0)
            selectTrack((0 until trackCount).first { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true })
        }

    private data class Sample(val us: Long, val bytes: ByteArray)

    private fun MediaExtractorCompat.rest(): List<Sample> = buildList {
        val buffer = ByteBuffer.allocate(64 * 1_024)
        while (true) {
            buffer.clear()
            val size = readSampleData(buffer, 0)
            if (size < 0) return@buildList
            add(Sample(sampleTime, ByteArray(size).also { buffer.get(it) }))
            advance()
        }
    }

    @Test
    fun aSeekAsksTheServerForTheSongFromThatSecond() {
        for (format in DownloadFormat.entries) {
            val server = Server(format)
            val reader = reader(sources(server), format)
            reader.seekTo(6_700_000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
            val samples = reader.rest()
            assertEquals("$format", 6L to 0L, server.asked.last())
            assertTrue("$format starts at ${samples.first().us}", samples.first().us in 5_900_000L..6_100_000L)
            assertTrue("$format ends at ${samples.last().us}", samples.last().us in 9_850_000L..10_100_000L)
            reader.release()
        }
    }

    @Test
    fun aSongSavedWholeIsSoughtWithoutTheServerAndLandsOnTheSameSound() {
        for (format in listOf(DownloadFormat.Opus, DownloadFormat.Aac)) {
            val straight = reader(sources(Server(format, lengthKnown = true), savedWhole = true), format).rest()
            val server = Server(format, lengthKnown = true)
            val reader = reader(sources(server, savedWhole = true), format)
            reader.seekTo(7_000_000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
            val first = reader.rest().first()
            assertTrue("$format", server.asked.all { (seconds, _) -> seconds == 0L })
            assertTrue("$format starts at ${first.us}", first.us in 6_880_000L..7_000_000L)
            assertArrayEquals("$format", straight.first { it.us == first.us }.bytes, first.bytes)
            reader.release()
        }
    }

    @Test
    fun aServerThatCannotStartPartwayIsReadFromTheStartToTheRightPlace() {
        val server = Server(DownloadFormat.Opus)
        val reader = reader(sources(server, startsPartway = false), DownloadFormat.Opus)
        reader.seekTo(7_000_000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
        assertTrue(reader.rest().first().us in 6_880_000L..7_000_000L)
        assertTrue(server.asked.all { (seconds, _) -> seconds == 0L })
        reader.release()
    }

    private fun player(server: Server, extractors: ExtractorsFactory, timed: Boolean = true): ExoPlayer {
        val sources = if (timed) sources(server) else server
        return TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setRenderers(FakeRenderer(C.TRACK_TYPE_AUDIO))
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources, extractors))
            .build()
            .apply {
                setMediaItem(
                    MediaItem.Builder().setUri(streamUri(songOf(server.format)))
                        .setMediaMetadata(MediaMetadata.Builder().setDurationMs(10_500).build()).build(),
                )
            }
    }

    @Test
    fun thePlayerSeeksInASmallerStreamAndLearnsItsRealLength() {
        for (format in DownloadFormat.entries) {
            val server = Server(format)
            val player = player(server, TimedExtractorsFactory(usual) { 10_500L })
            player.seekTo(6_700)
            player.prepare()
            TestPlayerRunHelper.run(player).untilState(Player.STATE_READY)
            assertTrue("$format", player.isCurrentMediaItemSeekable)
            assertFalse("$format", player.isCurrentMediaItemLive)
            assertEquals("$format", 6_700L, player.currentPosition)
            assertEquals("$format", 6L to 0L, server.asked.last())
            player.play()
            TestPlayerRunHelper.run(player).untilState(Player.STATE_ENDED)
            assertEquals("$format", 10_000.0, player.duration.toDouble(), 80.0)
            player.release()
        }
    }

    @Test
    fun withoutReadingByTimeASeekInASmallerStreamGoesBackToTheStart() {
        val player = player(Server(DownloadFormat.Mp3), usual, timed = false)
        player.prepare()
        TestPlayerRunHelper.run(player).untilState(Player.STATE_READY)
        player.seekTo(6_700)
        TestPlayerRunHelper.run(player).untilPendingCommandsAreFullyHandled()
        assertEquals(0L, player.currentPosition)
        player.release()
    }

    @Test
    fun aBrokenStreamGoesOnFromWhereItBroke() {
        for (format in DownloadFormat.entries) {
            val server = Server(format, breakAt = 12_288)
            val player = player(server, TimedExtractorsFactory(usual) { 10_500L })
            player.seekTo(6_000)
            player.prepare()
            player.play()
            TestPlayerRunHelper.run(player).ignoringNonFatalErrors().untilState(Player.STATE_ENDED)
            val (seconds, position) = server.asked.last()
            assertEquals("$format", 6L, seconds)
            assertTrue("$format carries on at $position", position in 8_192L..16_384L)
            assertEquals("$format", 10_000.0, player.duration.toDouble(), 80.0)
            player.release()
        }
    }

    @Test
    fun onlyAStreamMadeSmallerIsReadByTime() {
        fun by(request: StreamRequest?, type: String?, known: Boolean, mode: String? = null) =
            seeksByTime(request, buildMap { type?.let { put("content-type", listOf(it)) }; mode?.let { put("x-octo-stream-mode", listOf(it)) } }, known)
        val opus = StreamRequest(128, DownloadFormat.Opus, estimate = false)
        assertTrue(by(opus, "audio/ogg", known = false))
        assertTrue(by(opus, "audio/ogg", known = true))
        assertTrue(by(opus, null, known = true))
        assertTrue(by(StreamRequest(128), "audio/mpeg", known = false))
        assertFalse(by(StreamRequest(128), "audio/mpeg", known = true))
        assertFalse(by(StreamRequest(null), "audio/flac", known = true))
        assertFalse(by(StreamRequest(null), "audio/mpeg", known = false))
        assertFalse(by(StreamRequest(null), "audio/ogg", known = true))
        assertTrue(by(StreamRequest(null), "audio/mpeg", known = false, mode = "transcode"))
        assertFalse(by(opus, "audio/flac", known = true))
    }

    @Test
    fun theFirstRequestHoldsForEverySeekAfterIt() {
        var pins = 0
        val server = Server(DownloadFormat.Opus)
        val source = timedSources(server, server, { it.scheme == STREAM_SCHEME }, { pins++; it }, { false }, { true }).createDataSource()
        val uri = streamUri(songOf(DownloadFormat.Opus)).toUri()
        source.open(DataSpec(uri))
        source.close()
        source.open(DataSpec.Builder().setUri(uri).setPosition(TimedPositions.at(6)).build())
        source.close()
        assertEquals(1, pins)
        assertEquals(listOf(0L to 0L, 6L to 0L), server.asked)
    }

    @Test
    fun theSignedRequestAsksForThePlaceAndNoLength() {
        val asked = streamParams("s1", StreamRequest(128), null, startSeconds = 61)
        assertEquals(mapOf("id" to "s1", "format" to "mp3", "maxBitRate" to "128", "timeOffset" to "61"), asked)
        val ref = songOf(DownloadFormat.Opus).copy(startSeconds = 61)
        assertEquals(ref, parseStreamUri(streamUri(ref)))
        assertEquals(streamCacheKey("server:a", ref.copy(startSeconds = null), ref.pinned!!), streamCacheKey("server:a", ref, ref.pinned))
    }
}
