package app.winters.octo.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DataSpec
import app.winters.octo.subsonic.VIDEO_HEADER
import java.io.IOException
import java.util.Locale

import kotlin.math.roundToLong

// What a server answered a song's stream with: its type and the whole
// file's length, each when it said. A server can send a song as another
// file than it listed (a whole FLAC for a listed preview), so what is held
// or saved of one file is never continued with another's bytes.
// `video` is the YouTube video an Octo server made an outside song's answer
// from (X-Octo-Video), when it says.
// `durationMs` is the authoritative track duration announced in stream
// headers (X-Octo-Duration-Ms, X-Content-Duration, or X-Octo-Seconds).
data class StreamShape(
    val type: String?,
    val total: Long?,
    val video: String? = null,
    val durationMs: Long? = null,
) {
    // Whether two answers are of different files: both name a type and the
    // types differ, both give a whole length and the lengths differ, or both
    // name a video and the videos differ. What one leaves out is no
    // difference.
    fun differsFrom(other: StreamShape): Boolean {
        if (video != null && other.video != null && video != other.video) return true
        val a = plainType(type)
        val b = plainType(other.type)
        if (a != null && b != null && a != b) return true
        val x = total?.takeIf { it > 0 }
        val y = other.total?.takeIf { it > 0 }
        return x != null && y != null && x != y
    }
}

// A type without its parameters, or none for plain bytes, which name no file.
internal fun plainType(type: String?): String? =
    type?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }

// The shape of an answer from its headers: a part names the whole length
// after the slash of its Content-Range; an answer without one is the whole
// file, so its length is the whole.
fun streamShapeOf(headers: Map<String, List<String>>): StreamShape {
    fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    val range = header("Content-Range")
    val total = if (range != null) {
        range.substringAfterLast('/').trim().toLongOrNull()
    } else {
        header("Content-Length")?.trim()?.toLongOrNull()
    }
    return StreamShape(
        plainType(header("Content-Type")),
        total?.takeIf { it > 0 },
        header(VIDEO_HEADER)?.trim()?.takeIf(String::isNotEmpty),
        headerDurationMs(::header),
    )
}

internal fun headerDurationMs(header: (String) -> String?): Long? {
    header("X-Octo-Duration-Ms")?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { return it }
    for (name in arrayOf("X-Content-Duration", "X-Octo-Seconds")) {
        val secs = header(name)?.trim()?.toDoubleOrNull()
        if (secs != null && secs.isFinite() && secs > 0.0) {
            val ms = (secs * 1_000.0).roundToLong()
            if (ms > 0) return ms
        }
    }
    return null
}

// Thread-safe bounded in-memory cache of server-announced track durations
// (X-Octo-Duration-Ms / X-Content-Duration / X-Octo-Seconds). Populated on
// every stream open regardless of whether disk stream caching is enabled, so
// UI/player lookups never touch SimpleCache or disk on the Main thread.
internal class ServerDurationCache(private val maxEntries: Int = 256) {
    private val entries = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > maxEntries
    }

    @Synchronized
    fun put(key: String, durationMs: Long) {
        if (durationMs > 0) entries[key] = durationMs
    }

    @Synchronized
    fun get(key: String): Long? = entries[key]
}

// What the saved copies know of the file each was saved from.
interface StreamShapes {
    fun shape(key: String): StreamShape?

    fun note(key: String, shape: StreamShape)

    // Lets a saved copy go, all of it.
    fun drop(key: String)
}

// The server began sending another file for a song than the one being read.
class StreamChanged : IOException("the server sent another file for this song")

// Checks every answer for a server song against the first one this reader
// had and the one its saved copy was made from. Another file lets the saved
// copy go and fails the load at once, so the song is opened again from its
// start instead of carrying on with the other file's bytes. A later part
// refused with 503 is the same: the server let go of the file the song was
// read from (Octo does, when a kept copy is gone), and from the first byte
// it sends the file it has now.
@OptIn(UnstableApi::class)
class ShapeGuardDataSource(
    private val upstream: DataSource,
    private val isStream: (Uri) -> Boolean,
    private val shapes: StreamShapes?,
    private val onDuration: ((Uri, Long) -> Unit)? = null,
) : DataSource by upstream {
    private var seen: StreamShape? = null

    override fun open(dataSpec: DataSpec): Long {
        val length = try {
            upstream.open(dataSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode != 503 || dataSpec.position <= 0 || !isStream(dataSpec.uri)) throw e
            seen = null
            dataSpec.key?.let { shapes?.drop(it) }
            throw StreamChanged()
        }
        if (!isStream(dataSpec.uri)) return length
        val now = streamShapeOf(upstream.responseHeaders)
        now.durationMs?.let { onDuration?.invoke(dataSpec.uri, it) }
        val key = dataSpec.key
        val before = seen ?: key?.let { shapes?.shape(it) }
        if (before != null && before.differsFrom(now)) {
            upstream.close()
            seen = null
            key?.let { shapes?.drop(it) }
            throw StreamChanged()
        }
        seen = StreamShape(
            before?.type ?: now.type,
            before?.total ?: now.total,
            before?.video ?: now.video,
            before?.durationMs ?: now.durationMs,
        )
        if (key != null) shapes?.note(key, now)
        return length
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val isStream: (Uri) -> Boolean,
        private val shapes: StreamShapes?,
        private val onDuration: ((Uri, Long) -> Unit)? = null,
    ) :
        DataSource.Factory {
        override fun createDataSource(): DataSource = ShapeGuardDataSource(upstream.createDataSource(), isStream, shapes, onDuration)
    }
}

// Whether a failure came from the server sending another file for a song.
fun streamChangedIn(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(16).any { it is StreamChanged }
