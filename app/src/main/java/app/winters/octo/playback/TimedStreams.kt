package app.winters.octo.playback

import android.net.Uri
import android.util.SparseArray
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.nio.ByteBuffer
import kotlin.math.abs

// A smaller stream is made while it plays, so a place in it has no byte the
// player could ask for: its length is unknown, or its bitrate changes. Seeks
// in one go by time instead. The player is given a seek map whose positions
// name seconds (TimedPositions). The data source turns such a position into a
// new stream that starts there (the server's timeOffset), or into the whole
// saved copy read from its start, and writes the second it really starts at
// before its first byte (TimedStart). The extractor reads that afresh with its
// times moved to the song's, leaves out what lies before the place asked for,
// and tells the player the song's real length once its end has been read
// (TimedExtractor). An MP3 of known length keeps its constant bitrate and is
// sought by bytes, as ever. The request a song was first opened with holds for
// every seek in it, so a change of connection or setting never mixes two files.

internal object TimedPositions {
    private const val BYTE_BITS = 40

    fun at(seconds: Long): Long = (seconds + 1) shl BYTE_BITS

    fun secondsOf(position: Long): Long? = (position ushr BYTE_BITS).takeIf { it > 0 }?.minus(1)

    fun bytesOf(position: Long): Long = position and ((1L shl BYTE_BITS) - 1)
}

internal object TimedStart {
    const val SIZE = 8

    fun write(seconds: Long): ByteArray = ByteBuffer.allocate(SIZE).putLong(seconds).array()

    fun read(bytes: ByteArray): Long = ByteBuffer.wrap(bytes).getLong()
}

internal const val TIMED_HEADER = "X-Octo-App-Timed"
internal const val ASKED_KBPS_HEADER = "X-Octo-App-Asked-Kbps"
private const val STREAM_MODE_HEADER = "X-Octo-Stream-Mode"

private val TimedTypes = setOf("audio/mpeg", "audio/mp3", "audio/ogg", "audio/opus", "application/ogg", "audio/aac", "audio/aacp", "audio/x-aac")

private val VariableRateTypes = TimedTypes - setOf("audio/mpeg", "audio/mp3")

internal fun headerOf(headers: Map<String, List<String>>, name: String): String? =
    headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

internal fun seeksByTime(request: StreamRequest?, headers: Map<String, List<String>>, lengthKnown: Boolean): Boolean {
    val type = plainType(headerOf(headers, "Content-Type"))
    if (type != null && type !in TimedTypes) return false
    val made = request?.maxKbps != null || headerOf(headers, STREAM_MODE_HEADER).equals("transcode", ignoreCase = true)
    val variable = type in VariableRateTypes || (type == null && request?.maxKbps != null && request.format != DownloadFormat.Mp3)
    return made && (variable || !lengthKnown)
}

@OptIn(UnstableApi::class)
internal class TimedStreamDataSource(
    private val song: DataSource,
    private val partway: DataSource,
    private val isStream: (Uri) -> Boolean,
    private val pin: (Uri) -> Uri,
    private val savedWhole: (Uri) -> Boolean,
    private val startsPartway: () -> Boolean,
) : DataSource {
    private var current: DataSource? = null
    private var asked: Uri? = null
    private var pinned: Uri? = null
    private var type: String? = null
    private var slot: Long? = null
    private var slotStart = 0L
    private var ahead = ByteArray(0)
    private var aheadRead = 0
    private var marks: Map<String, List<String>> = emptyMap()

    override fun addTransferListener(transferListener: TransferListener) {
        song.addTransferListener(transferListener)
        partway.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        ahead = ByteArray(0)
        aheadRead = 0
        if (!isStream(dataSpec.uri)) {
            marks = emptyMap()
            return openOn(song, dataSpec)
        }
        val uri = pinnedFor(dataSpec.uri)
        val seconds = TimedPositions.secondsOf(dataSpec.position)
        return if (seconds == null) openSong(dataSpec, uri) else openAt(seconds, dataSpec, uri)
    }

    private fun pinnedFor(uri: Uri): Uri {
        if (uri != asked) {
            asked = uri
            pinned = pin(uri)
            type = null
            slot = null
        }
        return checkNotNull(pinned)
    }

    private fun openSong(dataSpec: DataSpec, uri: Uri): Long {
        val length = openOn(song, dataSpec.buildUpon().setUri(uri).build())
        val headers = song.responseHeaders
        type = plainType(headerOf(headers, "Content-Type")) ?: type
        val request = parseStreamUri(uri.toString())?.pinned
        marks = if (seeksByTime(request, headers, length != C.LENGTH_UNSET.toLong())) {
            buildMap {
                put(TIMED_HEADER, listOf("1"))
                request?.maxKbps?.let { put(ASKED_KBPS_HEADER, listOf("$it")) }
            }
        } else {
            emptyMap()
        }
        return length
    }

    private fun openAt(seconds: Long, dataSpec: DataSpec, uri: Uri): Long {
        val read = TimedPositions.bytesOf(dataSpec.position)
        if (slot != seconds || read == 0L) {
            slot = seconds
            slotStart = if (seconds == 0L || savedWhole(uri) || !startsPartway()) 0L else seconds
        }
        val inner = (read - TimedStart.SIZE).coerceAtLeast(0)
        val spec = dataSpec.buildUpon().setUri(uri).setPosition(inner).setLength(C.LENGTH_UNSET.toLong()).build()
        val length = if (slotStart == 0L) {
            openOn(song, spec)
        } else {
            openOn(partway, spec.withUri(startingAt(uri, slotStart)))
        }
        val now = plainType(headerOf(checkNotNull(current).responseHeaders, "Content-Type"))
        if (type != null && now != null && now != type) {
            close()
            throw StreamChanged()
        }
        ahead = if (read < TimedStart.SIZE) TimedStart.write(slotStart) else ByteArray(0)
        aheadRead = read.toInt().coerceAtMost(ahead.size)
        return if (length == C.LENGTH_UNSET.toLong()) length else length + (ahead.size - aheadRead)
    }

    private fun openOn(source: DataSource, spec: DataSpec): Long {
        current = source
        return source.open(spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val left = ahead.size - aheadRead
        if (left == 0) return checkNotNull(current).read(buffer, offset, length)
        val count = minOf(left, length)
        ahead.copyInto(buffer, offset, aheadRead, aheadRead + count)
        aheadRead += count
        return count
    }

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders.orEmpty() + marks

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}

private fun startingAt(uri: Uri, seconds: Long): Uri =
    parseStreamUri(uri.toString())?.let { streamUri(it.copy(startSeconds = seconds)).toUri() } ?: uri

@OptIn(UnstableApi::class)
internal class TimedExtractorsFactory(
    private val plain: ExtractorsFactory,
    private val listedMs: (Uri) -> Long? = { null },
) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = plain.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val usual = plain.createExtractors(uri, responseHeaders)
        if (headerOf(responseHeaders, TIMED_HEADER) == null) return usual
        val lengthMs = headerDurationMs { headerOf(responseHeaders, it) } ?: listedMs(uri)
        val askedBps = headerOf(responseHeaders, ASKED_KBPS_HEADER)?.toIntOrNull()?.times(1_000)
        return Array(usual.size) { index ->
            TimedExtractor(usual[index], { plain.createExtractors(uri, responseHeaders)[index] }, lengthMs?.times(1_000) ?: C.TIME_UNSET, askedBps)
        }
    }
}

@OptIn(UnstableApi::class)
private class TimedSeekMap(private val lengthUs: Long) : SeekMap {
    override fun isSeekable(): Boolean = true

    override fun getDurationUs(): Long = lengthUs

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val seconds = timeUs.coerceAtLeast(0) / C.MICROS_PER_SECOND
        return SeekMap.SeekPoints(SeekPoint(seconds * C.MICROS_PER_SECOND, TimedPositions.at(seconds)))
    }
}

@OptIn(UnstableApi::class)
internal class TimedExtractor(
    first: Extractor,
    private val another: () -> Extractor,
    private val lengthUs: Long,
    private val askedBps: Int?,
) : Extractor {
    private var inner = first
    private var out: TimedOutput? = null
    private var fresh = true
    private var startAhead = false
    private var lengthSource: ExtractorInput? = null
    private var lengthless: ExtractorInput? = null

    override fun sniff(input: ExtractorInput): Boolean = inner.sniff(input)

    override fun getSniffFailureDetails() = inner.sniffFailureDetails

    override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation

    override fun init(output: ExtractorOutput) {
        val timed = TimedOutput(output, lengthUs, askedBps)
        out = timed
        inner.init(timed)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val timed = checkNotNull(out)
        if (startAhead) {
            val start = ByteArray(TimedStart.SIZE)
            input.readFully(start, 0, start.size)
            timed.startUs = TimedStart.read(start) * C.MICROS_PER_SECOND
            startAhead = false
        }
        fresh = false
        val result = inner.read(withoutLength(input), seekPosition)
        if (result == Extractor.RESULT_END_OF_INPUT) timed.ended()
        return result
    }

    private fun withoutLength(input: ExtractorInput): ExtractorInput {
        if (lengthSource !== input) {
            lengthSource = input
            lengthless = object : ForwardingExtractorInput(input) {
                override fun getLength(): Long = C.LENGTH_UNSET.toLong()
            }
        }
        return checkNotNull(lengthless)
    }

    override fun seek(position: Long, timeUs: Long) {
        val timed = checkNotNull(out)
        startAhead = TimedPositions.secondsOf(position) != null
        if (!fresh) {
            inner.release()
            inner = another()
            inner.init(timed)
            fresh = true
        }
        timed.restart(if (startAhead) timeUs else 0L)
    }

    override fun release() = inner.release()
}

@OptIn(UnstableApi::class)
private class TimedOutput(private val out: ExtractorOutput, private var lengthUs: Long, private val askedBps: Int?) : ExtractorOutput {
    private val tracks = SparseArray<TimedTrack>()
    private var ready = false
    private var mapped = false

    var startUs = 0L

    fun restart(targetUs: Long) {
        startUs = 0L
        for (i in 0 until tracks.size()) tracks.valueAt(i).restart(targetUs)
    }

    override fun track(id: Int, type: Int): TrackOutput =
        tracks[id] ?: TimedTrack(out.track(id, type), askedBps) { startUs }.also { tracks.put(id, it) }

    override fun endTracks() {
        if (!ready) out.endTracks()
        ready = true
    }

    override fun seekMap(seekMap: SeekMap) {
        if (!mapped) out.seekMap(TimedSeekMap(lengthUs))
        mapped = true
    }

    fun ended() {
        val endUs = (0 until tracks.size()).maxOfOrNull { tracks.valueAt(it).endUs } ?: return
        if (endUs <= 0 || (lengthUs != C.TIME_UNSET && abs(endUs - lengthUs) < NEAR_US)) return
        lengthUs = endUs
        out.seekMap(TimedSeekMap(endUs))
    }

    private companion object {
        const val NEAR_US = 30_000L
    }
}

@OptIn(UnstableApi::class)
private class TimedTrack(private val out: TrackOutput, private val askedBps: Int?, private val startUs: () -> Long) : TrackOutput {
    private val held = ParsableByteArray(ByteArray(4_096), 0)
    private var fromUs = Long.MIN_VALUE
    private var lastUs = C.TIME_UNSET
    private var stepUs = 0L

    val endUs: Long get() = if (lastUs == C.TIME_UNSET) 0 else lastUs + stepUs

    fun restart(targetUs: Long) {
        fromUs = if (targetUs > LEAD_US) targetUs - LEAD_US else Long.MIN_VALUE
        lastUs = C.TIME_UNSET
        held.reset(held.data, 0)
    }

    override fun durationUs(durationUs: Long) = Unit

    override fun format(format: Format) {
        val rated = askedBps != null && format.averageBitrate == Format.NO_VALUE && format.bitrate == Format.NO_VALUE &&
            MimeTypes.isAudio(format.sampleMimeType)
        out.format(if (rated) format.buildUpon().setAverageBitrate(checkNotNull(askedBps)).build() else format)
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (fromUs == Long.MIN_VALUE) return out.sampleData(input, length, allowEndOfInput, sampleDataPart)
        val at = held.limit()
        held.ensureCapacity(at + length)
        val read = input.read(held.data, at, length)
        if (read == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return read
            throw EOFException()
        }
        held.setLimit(at + read)
        return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (fromUs == Long.MIN_VALUE) return out.sampleData(data, length, sampleDataPart)
        val at = held.limit()
        held.ensureCapacity(at + length)
        data.readBytes(held.data, at, length)
        held.setLimit(at + length)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val songUs = timeUs + startUs()
        if (lastUs != C.TIME_UNSET && songUs > lastUs) stepUs = songUs - lastUs
        lastUs = songUs
        if (fromUs != Long.MIN_VALUE) {
            val begin = held.limit() - offset - size
            if (songUs < fromUs) {
                keepFrom(held.limit() - offset)
                return
            }
            held.position = begin
            out.sampleData(held, held.bytesLeft())
            held.reset(held.data, 0)
            fromUs = Long.MIN_VALUE
        }
        out.sampleMetadata(songUs, flags, size, offset, cryptoData)
    }

    private fun keepFrom(begin: Int) {
        val left = held.limit() - begin
        held.data.copyInto(held.data, 0, begin, begin + left)
        held.setPosition(0)
        held.setLimit(left)
    }

    private companion object {
        const val LEAD_US = 100_000L
    }
}
