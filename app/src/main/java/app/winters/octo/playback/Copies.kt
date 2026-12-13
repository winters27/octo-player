package app.winters.octo.playback

import app.winters.octo.catalog.SourceTrackEntity
import app.winters.octo.offline.isLosslessType
import app.winters.octo.offline.smallerKbps
import app.winters.octo.sound.ReplayGainInfo
import app.winters.octo.sound.storedReplayGain

// Which copy plays when a song is both on the phone and on a server.
enum class CopyPreference { PhoneFirst, BestQuality }

// A copy from a server streams; any other copy is a file on the phone.
val SourceTrackEntity.isServerCopy: Boolean get() = sourceId.startsWith("server:")

// The copy of a song to play. The setting decides between copies that can
// play right now: a server's when one can be reached, the phone's while its
// file is still there. When none can, one is still handed over, so it fails
// and is skipped like any song that cannot play. A tie goes to the phone.
fun chooseCopy(
    copies: List<SourceTrackEntity>,
    preference: CopyPreference,
    serverReachable: Boolean,
    phoneFileMissing: (SourceTrackEntity) -> Boolean = { false },
): SourceTrackEntity? {
    val ordered = copies.sortedBy { it.isServerCopy }
    val playable = ordered.filter { if (it.isServerCopy) serverReachable else !phoneFileMissing(it) }
    val pool = playable.ifEmpty { ordered }
    if (pool.isEmpty()) return null
    val best = pool.reduce { best, next -> if (compareQuality(next, best) > 0) next else best }
    return when (preference) {
        CopyPreference.PhoneFirst -> pool.firstOrNull { !it.isServerCopy } ?: best
        CopyPreference.BestQuality -> best
    }
}

// The copy to play when the song may also be downloaded. A download plays
// like a file on the phone, ahead of any stream, unless streaming is
// preferred right now (`streamInstead`) and the server can be reached.
fun chooseCopy(
    copies: List<SourceTrackEntity>,
    download: SourceTrackEntity?,
    streamInstead: Boolean,
    preference: CopyPreference,
    serverReachable: Boolean,
    phoneFileMissing: (SourceTrackEntity) -> Boolean = { false },
): SourceTrackEntity? {
    if (download == null || (streamInstead && serverReachable)) return chooseCopy(copies, preference, serverReachable, phoneFileMissing)
    return chooseCopy(copies.filterNot { it.isServerCopy } + download, preference, serverReachable = false, phoneFileMissing)
}

// Where downloads sit among a song's copies.
const val DOWNLOAD_SOURCE = "download"

// A downloaded file of a server copy, as one more copy of the song: the
// server's copy, but in the file, and as big as the file is. A download made
// smaller than the server's file keeps only what is still true of it.
fun downloadedCopy(server: SourceTrackEntity, uri: String, format: String?, sizeBytes: Long): SourceTrackEntity {
    val same = format == null || format == server.mimeType
    return server.copy(
        id = "$DOWNLOAD_SOURCE:${server.id}",
        sourceId = DOWNLOAD_SOURCE,
        uri = uri,
        mimeType = format ?: server.mimeType,
        sizeBytes = sizeBytes.takeIf { it > 0 } ?: server.sizeBytes,
        bitrate = if (same) server.bitrate else null,
        sampleRate = if (same) server.sampleRate else null,
        bitDepth = if (same) server.bitDepth else null,
    )
}

// Above zero when `a` sounds better than `b`: lossless beats lossy, then the
// higher sample rate, the deeper bits, and last the higher bitrate. A fact
// only one of them has is skipped.
internal fun compareQuality(a: SourceTrackEntity, b: SourceTrackEntity): Int {
    isLossless(a.mimeType).compareTo(isLossless(b.mimeType)).takeIf { it != 0 }?.let { return it }
    compareKnown(a.sampleRate, b.sampleRate).takeIf { it != 0 }?.let { return it }
    compareKnown(a.bitDepth, b.bitDepth).takeIf { it != 0 }?.let { return it }
    return compareKnown(bitrateOf(a), bitrateOf(b))
}

private fun compareKnown(a: Int?, b: Int?): Int =
    if (a == null || b == null || a <= 0 || b <= 0) 0 else a.compareTo(b)

fun isLossless(mimeType: String?): Boolean = isLosslessType(mimeType)

// Bits per second, as the source says, or worked out from the file's size
// and length. Servers speak in kilobits, so a small number is read as that.
fun bitrateOf(copy: SourceTrackEntity): Int? {
    copy.bitrate?.takeIf { it > 0 }?.let { return if (it < 10_000) it * 1000 else it }
    val size = copy.sizeBytes?.takeIf { it > 0 } ?: return null
    val seconds = copy.durationMs.takeIf { it > 0 }?.div(1000.0) ?: return null
    return (size * 8 / seconds).toInt()
}

// What to ask the server for: its file as it is, or a copy capped at
// `maxKbps` in `format`. An MP3 stream asks the server for its length up
// front (`estimate`), since a constant bitrate has one the player can seek
// in. Opus and AAC never do, and neither does a download: a copy of changing
// bitrate would be cut or padded to it. They are sought by time instead (see
// TimedStreams).
data class StreamRequest(
    val maxKbps: Int?,
    val format: DownloadFormat = DownloadFormat.Mp3,
    val estimate: Boolean = true,
) {
    val params: Map<String, String>
        get() = when {
            maxKbps == null -> mapOf("format" to "raw")
            estimate -> mapOf("format" to format.param, "maxBitRate" to "$maxKbps", "estimateContentLength" to "true")
            else -> mapOf("format" to format.param, "maxBitRate" to "$maxKbps")
        }

    // What the player will receive, for the quality badge.
    fun mimeType(original: String?): String? = if (maxKbps == null) original else format.mimeType
}

// A lossy file already within the size plays as it is: making it again would
// only lose quality.
fun streamRequest(mimeType: String?, bitrate: Int?, quality: StreamQuality, format: DownloadFormat = DownloadFormat.Mp3): StreamRequest {
    val cap = smallerKbps(mimeType, bitrate, quality.kbps) ?: return StreamRequest(null)
    return StreamRequest(cap, format, estimate = format == DownloadFormat.Mp3)
}

// What a download asks for: the file as it is, or, when it is lossless or
// bigger than the quality's cap, a copy in the chosen format with no
// estimated length.
fun downloadRequest(mimeType: String?, bitrate: Int?, quality: StreamQuality, format: DownloadFormat): StreamRequest {
    val cap = smallerKbps(mimeType, bitrate, quality.kbps) ?: return StreamRequest(null)
    return StreamRequest(cap, format, estimate = false)
}

// About how many bytes a download made at `maxKbps` comes to, for its
// progress when the server sends no length.
fun expectedBytes(durationMs: Long, maxKbps: Int?): Long = if (maxKbps == null || durationMs <= 0) 0 else durationMs * maxKbps / 8

// The loudness a copy's source keeps for it, if any.
fun SourceTrackEntity.storedLoudness(): ReplayGainInfo? = storedReplayGain(trackGain, trackPeak, albumGain, albumPeak)

// The song's tempo: the playing copy's, or failing that the first other
// copy's that has one, since each copy is the same recording.
fun songBpm(playing: SourceTrackEntity?, copies: List<SourceTrackEntity>): Int? =
    playing?.bpm?.takeIf { it > 0 } ?: copies.firstNotNullOfOrNull { it.bpm?.takeIf { bpm -> bpm > 0 } }

// The stored loudness to play a song at: the playing copy's, or failing that
// another copy's of the same song, since each copy is the same recording.
fun storedLoudness(playing: SourceTrackEntity?, copies: List<SourceTrackEntity>): ReplayGainInfo? =
    playing?.storedLoudness() ?: copies.firstNotNullOfOrNull { it.storedLoudness() }
