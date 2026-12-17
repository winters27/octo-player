package app.winters.octo.playback

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.sound.ReplayGainInfo
import app.winters.octo.sound.storedReplayGain
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

private const val ART_SCHEME = "octo-art"

// Where the app keeps a song's artwork reference, so screens can draw it.
const val EXTRA_ARTWORK = "app.winters.octo.artwork"
const val EXTRA_ALBUM_ID = "app.winters.octo.albumId"
const val EXTRA_ARTIST_ID = "app.winters.octo.artistId"
internal const val EXTRA_ARTIST_LINE = "app.winters.octo.artistLine"
const val EXTRA_MIME = "app.winters.octo.mime"
const val EXTRA_ALBUM_ORDER = "app.winters.octo.albumOrder"
internal const val EXTRA_DOWNLOAD_SOURCE_ID = "app.winters.octo.downloadSourceId"
internal const val EXTRA_DOWNLOAD_SERVER_ID = "app.winters.octo.downloadServerId"

// The song's beats a minute from its tags or its server, when known.
const val EXTRA_BPM = "app.winters.octo.bpm"

// Android's own key for an explicit song (MediaConstants.METADATA_KEY_IS_EXPLICIT),
// so a car's screen marks it too, and the value that says it is.
const val EXTRA_IS_EXPLICIT = "android.media.IS_EXPLICIT"
private const val ATTRIBUTE_PRESENT = 1L

// A song's stored loudness, for when the sound itself carries no tags.
internal const val EXTRA_TRACK_GAIN = "app.winters.octo.trackGain"
private const val EXTRA_TRACK_PEAK = "app.winters.octo.trackPeak"
internal const val EXTRA_ALBUM_GAIN = "app.winters.octo.albumGain"
private const val EXTRA_ALBUM_PEAK = "app.winters.octo.albumPeak"

// Artwork for the lock screen, notification and car screens: served through
// ArtworkProvider so Android Auto's split view, dock and queue rows can read
// it across processes, while OctoArtLoader still decodes it directly in-process.
internal fun artworkUri(ref: String?): Uri? = ref?.let(ArtworkProvider::uriFor)

// A song from the catalog, ready to play.
fun TrackEntity.toMediaItem(): MediaItem = toMediaItem(uri, mimeType)

// A song from the catalog, playing from one of its copies: where that copy
// is, what the player will receive from it, how loud the song is when its
// source says, and its tempo when any copy knows it. `sniffed` leaves the
// type off the player's item, so the player goes by the bytes that come: a
// find can arrive as another file than the one listed. The listed type
// still names the song until it opens.
fun TrackEntity.toMediaItem(
    uri: String?,
    mimeType: String?,
    loudness: ReplayGainInfo? = null,
    bpm: Int? = null,
    sniffed: Boolean = false,
    downloadSourceId: String? = null,
    downloadServerId: String? = null,
    artistLine: String? = null,
): MediaItem =
    MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri)
        .setMimeType(playerMimeType(mimeType, sniffed))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setTrackNumber(trackNo)
                .setDiscNumber(discNo)
                .setReleaseYear(year)
                .setDurationMs(durationMs)
                .setArtworkUri(artworkUri(artwork))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setExtras(
                    Bundle().apply {
                        putString(EXTRA_ARTWORK, artwork)
                        putString(EXTRA_ALBUM_ID, albumId)
                        putString(EXTRA_ARTIST_ID, artistId)
                        if (artistLine != null) putString(EXTRA_ARTIST_LINE, artistLine)
                        putString(EXTRA_MIME, mimeType)
                        putInt(EXTRA_ALBUM_ORDER, albumOrder)
                        if (downloadSourceId != null) putString(EXTRA_DOWNLOAD_SOURCE_ID, downloadSourceId)
                        if (downloadServerId != null) putString(EXTRA_DOWNLOAD_SERVER_ID, downloadServerId)
                        if (explicit == true) putLong(EXTRA_IS_EXPLICIT, ATTRIBUTE_PRESENT)
                        if (bpm != null && tagBpm(bpm) != null) putInt(EXTRA_BPM, bpm)
                        loudness?.trackGain?.let { putFloat(EXTRA_TRACK_GAIN, it) }
                        loudness?.trackPeak?.let { putFloat(EXTRA_TRACK_PEAK, it) }
                        loudness?.albumGain?.let { putFloat(EXTRA_ALBUM_GAIN, it) }
                        loudness?.albumPeak?.let { putFloat(EXTRA_ALBUM_PEAK, it) }
                    },
                )
                .build(),
        )
        .build()

// Just the id: what the app sends to the service, which fills in the rest.
// `source` is the list it is played from, as QueueSource.encoded words.
fun songRequest(trackId: String, source: String? = null): MediaItem {
    val request = MediaItem.Builder().setMediaId(trackId)
    if (source != null) {
        request.setRequestMetadata(MediaItem.RequestMetadata.Builder().setExtras(Bundle().apply { putString(EXTRA_SOURCE, source) }).build())
    }
    return request.build()
}

// Turns artwork references back into pictures for the lock screen and
// notification; anything else goes to the standard loader. It keeps the
// application's context, so a load still queued never holds a service that
// was destroyed. `load` makes the picture; tests put in their own.
@OptIn(UnstableApi::class)
class OctoArtLoader(
    context: Context,
    private val fallback: BitmapLoader,
    private val load: (Context, String?) -> Bitmap? = { app, ref -> artworkBitmap(app, ref, 512) },
) : BitmapLoader {
    private val context = context.applicationContext

    override fun supportsMimeType(mimeType: String) = fallback.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = fallback.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val ref = ArtworkProvider.refOf(uri) ?: if (uri.scheme == ART_SCHEME) uri.schemeSpecificPart else null
        if (ref == null) return fallback.loadBitmap(uri)
        return worker.submit(
            Callable { load(context, ref) ?: throw IllegalArgumentException("No artwork") },
        )
    }

    private companion object {
        // One thread for every loader, as each playback service makes its
        // own; a daemon, so it never keeps the process alive.
        val worker = MoreExecutors.listeningDecorator(
            Executors.newSingleThreadExecutor { task -> Thread(task, "octo-art").apply { isDaemon = true } },
        )
    }
}

// Caches the most recent successful or in-flight bitmap load, matching Media3's
// CacheBitmapLoader without pinning failed or cancelled futures across retries.
@OptIn(UnstableApi::class)
class RetryableCacheBitmapLoader(
    private val delegate: BitmapLoader,
    private val onLoadOutcome: ((Uri, Boolean) -> Unit)? = null,
) : BitmapLoader {
    private val lock = Any()
    private var lastData: ByteArray? = null
    private var lastUri: Uri? = null
    private var lastFuture: ListenableFuture<Bitmap>? = null

    override fun supportsMimeType(mimeType: String): Boolean = delegate.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val future = synchronized(lock) {
            val cachedData = lastData
            val cachedFuture = lastFuture
            if (cachedData != null && cachedFuture != null && cachedData.contentEquals(data)) {
                return cachedFuture
            }
            delegate.decodeBitmap(data).also {
                lastData = data
                lastUri = null
                lastFuture = it
            }
        }
        evictOnFailure(future, uri = null)
        return future
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = synchronized(lock) {
            val cachedFuture = lastFuture
            if (lastUri == uri && cachedFuture != null) {
                return cachedFuture
            }
            delegate.loadBitmap(uri).also {
                lastData = null
                lastUri = uri
                lastFuture = it
            }
        }
        evictOnFailure(future, uri = uri)
        return future
    }

    fun invalidate(uri: Uri? = null) {
        synchronized(lock) {
            if (uri == null || lastUri == uri) {
                lastData = null
                lastUri = null
                lastFuture = null
            }
        }
    }

    private fun evictOnFailure(future: ListenableFuture<Bitmap>, uri: Uri?) {
        future.addListener(
            {
                val ok = try {
                    !future.isCancelled && future.get() != null
                } catch (_: Exception) {
                    false
                }
                if (!ok) {
                    synchronized(lock) {
                        if (lastFuture === future) {
                            lastData = null
                            lastUri = null
                            lastFuture = null
                        }
                    }
                }
                if (uri != null) {
                    onLoadOutcome?.invoke(uri, ok)
                }
            },
            MoreExecutors.directExecutor(),
        )
    }
}

internal fun retryArtworkUri(uri: Uri, nonce: Int): Uri {
    if (!uri.isHierarchical) return uri
    val builder = uri.buildUpon().clearQuery()
    for (name in uri.queryParameterNames) {
        if (name == "r") continue
        for (value in uri.getQueryParameters(name)) {
            builder.appendQueryParameter(name, value)
        }
    }
    return builder.appendQueryParameter("r", nonce.toString()).build()
}

// Reads the artwork reference a song was sent with.
fun MediaMetadata.artworkRef(): String? = (extras ?: Bundle.EMPTY).getString(EXTRA_ARTWORK)

fun MediaMetadata.extra(key: String): String? = (extras ?: Bundle.EMPTY).getString(key)

// Whether a song was sent marked explicit.
fun MediaMetadata.isExplicit(): Boolean = (extras ?: Bundle.EMPTY).getLong(EXTRA_IS_EXPLICIT, 0L) == ATTRIBUTE_PRESENT

// The tempo a song was sent with, if any copy of it knew one.
fun MediaMetadata.tagBpm(): Double? = tagBpm((extras ?: Bundle.EMPTY).getInt(EXTRA_BPM, 0))

// A stored tempo the automix analysis can use: none for a missing or
// nonsense value.
fun tagBpm(stored: Int?): Double? = stored?.takeIf { it in 1..999 }?.toDouble()

// The loudness a song was sent with, if its source knew it.
fun MediaMetadata.storedLoudness(): ReplayGainInfo? {
    val extras = extras ?: return null
    fun value(key: String) = if (extras.containsKey(key)) extras.getFloat(key) else null
    return storedReplayGain(value(EXTRA_TRACK_GAIN), value(EXTRA_TRACK_PEAK), value(EXTRA_ALBUM_GAIN), value(EXTRA_ALBUM_PEAK))
}

// The album a song belongs to: the catalog's id, or its album and artist
// names when it has none.
fun albumKey(item: MediaItem): String? {
    val meta = item.mediaMetadata
    meta.extras?.getString(EXTRA_ALBUM_ID)?.let { return it }
    val title = meta.albumTitle?.toString()?.trim()?.ifEmpty { null } ?: return null
    return "$title/${meta.albumArtist ?: meta.artist ?: ""}"
}

// How long a song is: what a Media3 player measured of its sound
// (C.TIME_UNSET while it has not), else `listedMs`, stretching to
// `positionMs` if playback runs past an underestimated length.
fun songLengthMs(listedMs: Long, playerMs: Long, positionMs: Long = 0): Long =
    playingLengthMs(listedMs, playerMs.takeIf { it != C.TIME_UNSET }, positionMs)

// Selects the duration to persist in RealLengths / FindLengths:
// - Authoritative server duration header (`serverMs`) always wins when present.
// - Otherwise, an unconfirmed player estimate at start (`!ended`) that is more
//   than 2x off a known non-zero catalog listing is ignored until EOF confirms
//   the real length, preventing VBR/fragmented-container guesses from poisoning
//   the stored duration.
internal fun chooseMeasuredLengthMs(
    listedMs: Long,
    playerMs: Long?,
    serverMs: Long?,
    ended: Boolean = false,
): Long? {
    if (serverMs != null && serverMs > 0) return serverMs
    val measured = playerMs?.takeIf { it > 0 } ?: return null
    if (!ended && listedMs > 0 && (measured < listedMs / 2 || measured > listedMs * 2)) return null
    return measured
}

// The type the player's item names: the listed one, or none for a song
// whose bytes may be another file than listed, so the player goes by them.
fun playerMimeType(listed: String?, sniffed: Boolean): String? = if (sniffed) null else listed
