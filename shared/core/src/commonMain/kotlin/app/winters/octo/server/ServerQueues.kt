package app.winters.octo.server

import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.PlayQueue
import app.winters.octo.subsonic.PlayQueueByIndex
import app.winters.octo.subsonic.Song
import java.time.Instant
import java.time.OffsetDateTime

// The play queue as the server keeps it. The phone and the desktop share
// this, so both save and pick up queues the same way.

// The most songs saved on the server. A save is one address with every id
// in it, and proxies in front of a server refuse addresses much longer than
// this makes (about 11 KB).
const val SERVER_QUEUE_MAX = 400

// How many songs before the current one a trimmed queue keeps.
private const val KEEP_BEFORE = 50

// A queue as the server keeps it: server song ids in the order they will
// play, the current one's place, and how far into it playback is.
data class ServerQueue(val ids: List<String>, val index: Int, val positionMs: Long)

// A long queue cut down around the current song: a few before it, the rest after.
fun ServerQueue.trimmed(max: Int = SERVER_QUEUE_MAX): ServerQueue {
    if (ids.size <= max) return this
    val start = (index - KEEP_BEFORE).coerceIn(0, ids.size - max)
    return copy(ids = ids.subList(start, start + max).toList(), index = index - start)
}

// A queue another device saved: its songs, the current one's place, the
// position in it, when it was saved and by which app.
data class RemoteQueue(
    val songs: List<Song>,
    val index: Int,
    val positionMs: Long,
    val changedAt: Long?,
    val changedBy: String?,
) {
    val current: Song? get() = songs.getOrNull(index)
}

fun remoteQueueOf(queue: PlayQueueByIndex): RemoteQueue = RemoteQueue(
    songs = queue.entry,
    index = (queue.currentIndex ?: 0).coerceIn(0, (queue.entry.size - 1).coerceAtLeast(0)),
    positionMs = queue.position.coerceAtLeast(0),
    changedAt = serverTime(queue.changed),
    changedBy = queue.changedBy,
)

fun remoteQueueOf(queue: PlayQueue): RemoteQueue {
    val index = queue.entry.indexOfFirst { it.id == queue.current }
    return RemoteQueue(
        songs = queue.entry,
        index = index.coerceAtLeast(0),
        // A position only means something in the song it was saved for.
        positionMs = if (index >= 0) queue.position.coerceAtLeast(0) else 0,
        changedAt = serverTime(queue.changed),
        changedBy = queue.changedBy,
    )
}

// A server's time as milliseconds since 1970, or null when it cannot be read.
fun serverTime(text: String?): Long? {
    if (text.isNullOrBlank()) return null
    return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
}

// The oldest saved queue or place a resume offer still names.
const val RESUME_OFFER_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

// How much later than the newest play of another install a saved queue must
// be to stand for listening no place stands for.
const val SAVED_AFTER_PLACE_MS = 60_000L

// While Connect is not online and this device plays, it saves its queue at
// least this often: computers, and phones (whose radio costs more).
const val FLOOR_SAVE_COMPUTER_MS = 15_000L
const val FLOOR_SAVE_PHONE_MS = 60_000L

// A save that could not be sent is given up after this long.
const val OWED_SAVE_MAX_AGE_MS = 60L * 60 * 1000

// The names Octo's own apps save a queue under, which name no device.
private val CLIENT_NAMES = setOf("octo", "octoweb")

// Whether to offer picking up a queue from the server, judged on the server's
// clock alone: it has songs, it is not the one this device saved last (known
// by the server's own time stamp for that save, so another device running
// Octo still counts as another device), it was saved after this device last
// saved or answered an offer, and it is at most a week old.
fun shouldOfferSavedQueue(remote: RemoteQueue?, ownStamp: Long?, answeredUpTo: Long, serverNowMs: Long): Boolean {
    if (remote == null || remote.current == null) return false
    val changedAt = remote.changedAt ?: return false
    if (changedAt == ownStamp) return false
    if (changedAt <= maxOf(ownStamp ?: Long.MIN_VALUE, answeredUpTo)) return false
    return serverNowMs - changedAt <= RESUME_OFFER_MAX_AGE_MS
}

// Whether a saved queue stands for listening no place of another install
// stands for, judged by its song and its time, never by the name it was
// saved under: its song is no other install's song now, and it was saved
// more than a minute after the newest play of any of them.
fun savedQueueStandsAlone(trackId: String?, changedMs: Long, others: List<ConnectPlace>): Boolean {
    if (others.isEmpty()) return true
    if (trackId != null && others.any { it.trackId == trackId }) return false
    val newest = others.maxOf { it.playedAtServerMs }
    return changedMs > newest + SAVED_AFTER_PLACE_MS
}

// The device a saved queue came from, by the name Octo Connect shows for it
// when one of the person's devices has that song on now, else as the server
// recorded it; null when the record is only an Octo app's own name, which
// names no device.
fun resumeSourceName(songId: String?, recorded: String?, others: List<ConnectDevice>): String? {
    val shown = others.firstOrNull { songId != null && it.current?.trackId == songId }?.name?.takeIf(String::isNotBlank)
    if (shown != null) return shown
    return recorded?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in CLIENT_NAMES }
}

// What to do with a save this device still owes the server.
enum class OwedSaveStep { Send, Skip, Drop }

// A save owed since `owedAtMs` (this device's clock): dropped after an hour,
// sent when the server's saved queue is this device's own last save by its
// content (`ownByContent`), skipped when the server's saved queue is newer
// than the owed time in server time (`owedAtServerMs`, or this device's own
// last save when that is unknown), else sent.
fun owedSaveStep(
    owedAtMs: Long,
    nowMs: Long,
    serverChangedMs: Long?,
    ownStampMs: Long?,
    ownByContent: Boolean = false,
    owedAtServerMs: Long? = null,
): OwedSaveStep {
    if (nowMs - owedAtMs > OWED_SAVE_MAX_AGE_MS) return OwedSaveStep.Drop
    if (ownByContent) return OwedSaveStep.Send
    if (serverChangedMs != null && serverChangedMs > (owedAtServerMs ?: ownStampMs ?: Long.MIN_VALUE)) return OwedSaveStep.Skip
    return OwedSaveStep.Send
}

// Whether the server's saved queue is the one this device sent last, by its
// songs and current place, for servers whose save answer carries no time.
fun isOwnSaveByContent(remote: RemoteQueue?, sentIds: List<String>, sentIndex: Int): Boolean =
    remote != null && remote.index == sentIndex && remote.songs.map { it.id } == sentIds
