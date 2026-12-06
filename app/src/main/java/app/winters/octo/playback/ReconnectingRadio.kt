package app.winters.octo.playback

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

// A station's stream that ended on its own. A live stream never ends, so
// its connection dropped; the loader treats this like any dropped
// connection and opens the stream again, from the live edge, instead of
// moving on to the next song.
class StreamEnded : IOException("The station's stream ended")

internal const val MAX_RADIO_STREAMS = 128

// When each station's stream last ended on its own, shared by a deck's
// radio loads. A stream that keeps ending is let end after RADIO_RETRIES
// times in `windowMs`, and the queue moves on.
internal class RadioEnds(private val windowMs: Long = 2 * 60 * 1000L, private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val ends = LinkedHashMap<String, ArrayDeque<Long>>()

    internal val trackedStreams: Int
        @Synchronized get() = ends.size

    // How many times this stream ended lately.
    @Synchronized
    fun recent(stream: String): Int {
        val times = ends[stream] ?: return 0
        prune(times, now())
        if (times.isEmpty()) {
            ends.remove(stream)
            return 0
        }
        return times.size
    }

    // The stream ended: true to open it again, false to let it end.
    @Synchronized
    fun ended(stream: String): Boolean {
        val at = now()
        sweepExpired(at)
        val times = ends.remove(stream) ?: ArrayDeque()
        if (times.size >= RADIO_RETRIES) return false
        times.addLast(at)
        ends[stream] = times
        while (ends.size > MAX_RADIO_STREAMS) {
            val eldest = ends.entries.iterator()
            eldest.next()
            eldest.remove()
        }
        return true
    }

    private fun sweepExpired(at: Long) {
        val it = ends.entries.iterator()
        while (it.hasNext()) {
            val times = it.next().value
            prune(times, at)
            if (times.isEmpty()) it.remove()
        }
    }

    private fun prune(times: ArrayDeque<Long>, at: Long) {
        while (times.isNotEmpty() && at - times.first() > windowMs) times.removeFirst()
    }
}

// A station's stream, read through `upstream`. When a stream with no
// length (a live one) ends, that is reported as StreamEnded, so the loader
// connects again; a stream that ended lately waits a little longer before
// each new connection (radioRetryDelayMs).
@OptIn(UnstableApi::class)
internal class ReconnectingDataSource(
    private val upstream: DataSource,
    private val ends: RadioEnds,
    private val wait: (Long) -> Unit = Thread::sleep,
) : DataSource {
    private var live = false
    private var stream = ""

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        stream = dataSpec.uri.toString()
        val lately = ends.recent(stream)
        if (lately > 0) {
            try {
                wait(radioRetryDelayMs(lately, lasting = false).coerceAtLeast(0))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Stopped while waiting to connect again", e)
            }
        }
        val length = upstream.open(dataSpec)
        live = length == C.LENGTH_UNSET.toLong() && dataSpec.length == C.LENGTH_UNSET.toLong()
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (read == C.RESULT_END_OF_INPUT && live && ends.ended(stream)) throw StreamEnded()
        return read
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    class Factory(private val upstream: DataSource.Factory, private val ends: RadioEnds = RadioEnds()) : DataSource.Factory {
        override fun createDataSource(): DataSource = ReconnectingDataSource(upstream.createDataSource(), ends)
    }
}
