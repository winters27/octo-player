package app.winters.octo.output

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import app.winters.octo.catalog.ArtworkRef
import app.winters.octo.connection.ConnectionSecurity
import app.winters.octo.offline.OfflineDownloads
import app.winters.octo.playback.EXTRA_MIME
import app.winters.octo.playback.StreamRef
import app.winters.octo.playback.StreamRequest
import app.winters.octo.playback.Streams
import app.winters.octo.playback.artworkBitmap
import app.winters.octo.playback.artworkRef
import app.winters.octo.playback.entryId
import app.winters.octo.playback.extra
import app.winters.octo.playback.stationArtOf
import app.winters.octo.playback.streamUri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

// How big a cover a device gets, in pixels across.
private const val COVER_PX = 600

// Turns queue songs into what a TV or speaker fetches: server songs by an
// address signed for them, phone files and covers from the phone's own
// small server, and radio as it is. The phone's server runs only while
// casting, and serves only the songs in the cast queue.
@OptIn(UnstableApi::class)
@Singleton
class DeviceMedia @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streams: Streams,
    private val security: ConnectionSecurity,
    // Read when a download's type is one a device does not play.
    private val downloads: dagger.Lazy<OfflineDownloads>,
) : MediaForDevice {
    @Volatile private var server: MediaServer? = null

    // Starts the phone's server on the Wi-Fi. Answers whether it could:
    // without a Wi-Fi address, phone files cannot be cast.
    fun begin(): Boolean {
        if (server?.running == true) return true
        val address = localNetworkAddress(context) ?: return false
        return try {
            server = MediaServer(address).also { it.start() }
            true
        } catch (e: Exception) {
            Log.w("Octo", "cast: the phone's media server could not start: ${e.javaClass.simpleName}")
            false
        }
    }

    // Stops the server; nothing handed out before can be fetched again.
    fun end() {
        server?.stop()
        server = null
    }

    // Serves only these queue entries, and their covers, from now on.
    fun keepOnly(keys: Set<String>) {
        server?.keepOnly(keys + keys.map(::coverKey))
    }

    override fun canPlay(item: MediaItem, output: RemoteOutput): Boolean = when (val source = sourceOf(item)) {
        is CastSource.Skipped -> false
        is CastSource.PhoneFile -> phoneFileCast(output.accepts(phoneType(item, source.uri)), downloads.get().isDownloadFile(source.uri)) != PhoneFileCast.Refuse
        else -> true
    }

    override suspend fun make(item: MediaItem, output: RemoteOutput): RemoteMedia? = withContext(Dispatchers.IO) {
        val key = item.entryId ?: item.mediaId
        val meta = item.mediaMetadata
        suspend fun song(url: String, type: String, seekable: Boolean, live: Boolean = false) = RemoteMedia(
            url = url,
            mimeType = type,
            title = meta.title?.toString() ?: meta.displayTitle?.toString() ?: "Unknown song",
            artist = meta.artist?.toString(),
            album = meta.albumTitle?.toString(),
            coverUrl = coverFor(key, meta.artworkRef()),
            durationMs = meta.durationMs?.takeIf { !live },
            seekable = seekable,
            live = live,
        )
        // A server song as the device gets it: by an address of its own, or
        // relayed by the phone, labeled as what the relay really sends. With
        // `mustAnswer`, none when the server does not answer for its file.
        suspend fun serverSong(ref: StreamRef, mustAnswer: Boolean = false): RemoteMedia? {
            val preferred = requestForDevice(streams.deviceRequest(ref), ref.mimeType, output::accepts)
            // A file as it is may come as another file than listed: the server says which.
            val answered = if (mustAnswer || preferred.maxKbps == null) streams.answeredFile(ref, StreamRequest(null)) else null
            if (mustAnswer && answered == null) return null
            val (request, named) = deviceMediaFor(preferred, ref.mimeType, answered?.type, output::accepts, answered?.opus == true)
            val type = named ?: meta.extra(EXTRA_MIME) ?: "audio/mpeg"
            // A file as it is can be sought in; one made on the way cannot.
            val seekable = request.maxKbps == null
            return if (security.reachableByOtherDevices()) {
                streams.deviceAddress(ref, request)?.let { song(it, type, seekable) }
            } else {
                val pinned = ref.pin(request)
                val sent = relayType(streams.savedType(pinned), type)
                val relay = RelayedContent(streams::downloadSource, streamUri(pinned).toUri(), sent)
                server?.offer(key, relay, extensionFor(sent))?.let { song(it, sent, seekable) }
            }
        }
        try {
            when (val source = sourceOf(item)) {
                is CastSource.Server -> serverSong(source.ref)
                is CastSource.PhoneFile -> {
                    val type = phoneType(item, source.uri)
                    val isDownload = downloads.get().isDownloadFile(source.uri)
                    // Only a download has an MP3 to fall back to, so any other file is sent by its type alone.
                    val opus = isDownload && fileHoldsOpus(source.uri)
                    val typeTaken = output.accepts(type)
                    suspend fun served() =
                        server?.offer(key, PhoneFileContent(context, source.uri.toUri(), type), extensionFor(type))?.let { song(it, type, seekable = true) }
                    when (phoneFileCast(playsFile(type, opus, output::accepts), isDownload)) {
                        PhoneFileCast.Serve -> served()
                        // An Opus file whose type the device takes may still play there, so it goes when the server has none to send.
                        PhoneFileCast.FromServer ->
                            downloads.get().serverCopyOfFile(item.mediaId, source.uri)?.let { serverSong(streams.refFor(it), mustAnswer = typeTaken) }
                                ?: if (typeTaken) served() else null
                        PhoneFileCast.Refuse -> null
                    }
                }
                is CastSource.Web -> {
                    val type = meta.extra(EXTRA_MIME) ?: mimeFromName(source.url.substringBefore('?')) ?: "audio/mpeg"
                    song(source.url, type, seekable = !source.live, live = source.live)
                }
                is CastSource.Skipped -> null
            }
        } catch (e: Exception) {
            Log.w("Octo", "cast: could not get a song ready: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun sourceOf(item: MediaItem): CastSource = castSourceOf(item.mediaId, item.localConfiguration?.uri?.toString())

    private fun phoneType(item: MediaItem, uri: String): String =
        item.mediaMetadata.extra(EXTRA_MIME)
            ?: runCatching { context.contentResolver.getType(uri.toUri()) }.getOrNull()?.takeIf { it.startsWith("audio/") }
            ?: mimeFromName(uri)
            ?: "audio/mpeg"

    private fun fileHoldsOpus(uri: String): Boolean =
        runCatching { context.contentResolver.openInputStream(uri.toUri())?.use(::holdsOpus) }.getOrNull() == true

    // A cover for the device's screen: the server's own address for a
    // server cover it can reach, otherwise a small copy the phone serves.
    private suspend fun coverFor(key: String, ref: String?): String? {
        val art = ArtworkRef.decode(ref)
        if (art == null && stationArtOf(ref) == null) return null
        if (art is ArtworkRef.Server && security.reachableByOtherDevices()) {
            streams.client()?.let { return it.coverArtUrl(art.coverId, COVER_PX).toString() }
        }
        val server = server ?: return null
        val bitmap = artworkBitmap(context, ref, COVER_PX) ?: return null
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
            out.toByteArray()
        }
        return server.offer(coverKey(key), ServedBytes("image/jpeg", bytes), "jpg")
    }

    private fun coverKey(key: String) = "cover:$key"
}
