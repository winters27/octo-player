// The player the media session shows while another of the person's devices is controlled (Octo
// Connect): its song, queue rows, place, shuffle, repeat and volume, so the notification, the lock
// screen, the system volume and the app's own bar all show the device being steered, and every
// button there acts on that device. A press through it never plays on this phone. With nothing
// controlled it is the phone's own player, untouched, except that a play [beforeLocalPlay] refuses
// (a car's own start held while music plays elsewhere) never reaches it.
package app.winters.octo.playback

import android.os.Bundle
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import app.winters.octo.connect.AndroidConnect
import app.winters.octo.connect.RemotePlayback
import app.winters.octo.discovery.Resolved
import app.winters.octo.discovery.id
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectRepeat
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.Song
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Marks a media item that stands for a song on another device, with that device's name.
internal const val EXTRA_CONNECT_DEVICE = "app.winters.octo.connectDevice"
internal const val EXTRA_CONNECT_ENTRY = "app.winters.octo.connectEntry"

internal fun isConnectPlaceholder(id: String): Boolean = id.startsWith("connect:")

internal data class ConnectSongSource(val account: String, val source: String)

internal class ConnectSongLookup(
    val source: () -> ConnectSongSource?,
    val changes: Flow<Unit>,
    val read: suspend (String, List<Song>) -> List<Resolved?>?,
    val keep: suspend (List<Resolved.Found>) -> Unit,
    val noteOwned: (List<String>) -> Unit = {},
)

// A remote song with no usable id must never fall back to the song on the phone.
internal data class ConnectSongTarget(val controlling: Boolean, val trackId: String? = null) {
    fun orLocal(localId: String?): String? = if (controlling) trackId else localId
}

/** Where a seek sends the controlled device: nowhere while its song's length is unknown, so it never starts over. */
internal fun remoteSeekTarget(positionMs: Long, durationMs: Long): Long? =
    if (durationMs > 0 && positionMs != androidx.media3.common.C.TIME_UNSET) positionMs.coerceIn(0, durationMs) else null

@UnstableApi
internal class ConnectFace(
    inner: Player,
    private val connect: AndroidConnect,
    scope: CoroutineScope,
    private val songs: ConnectSongLookup? = null,
    private val beforeLocalPlay: () -> Boolean = { true },
) : ForwardingSimpleBasePlayer(inner) {
    private var shown: RemotePlayback? = null
    private var shownKey: List<Any?>? = null
    private data class Target(val source: ConnectSongSource, val device: String)
    private data class Read(val target: Target, val version: Long, val rows: List<ConnectQueueRow>)
    private var target: Target? = null
    private var read: Read? = null
    private var lookup: Job? = null
    private var versionRead = -1L
    private val ids = HashMap<String, String>()
    private val _songTarget = MutableStateFlow(ConnectSongTarget(false))
    val songTarget = _songTarget.asStateFlow()

    private val watch: Job = scope.launch {
        val versions = songs?.changes?.runningFold(0L) { version, _ -> version + 1 } ?: flowOf(0L)
        combine(connect.remoteNow, versions) { now, version -> now to version }.collect { (now, version) ->
            val next = targetOf(now)
            val changedTarget = next != target
            if (changedTarget) {
                ids.clear()
                versionRead = -1
                target = next
            }
            shown = now
            val key = now?.let(::keyOf)
            if (changedTarget || key != shownKey) {
                shownKey = key
                publish()
            }
            val bySong = LinkedHashMap<String, ConnectQueueRow>()
            for (row in now?.rowsToShow().orEmpty()) {
                val id = row.serverSongId() ?: continue
                val before = bySong[id]
                if (before == null || (before.title.isBlank() && row.title.isNotBlank())) bySong[id] = row
            }
            val waiting = bySong.values.filter { versionRead != version || it.trackId !in ids }
            val request = next?.takeIf { waiting.isNotEmpty() }?.let { Read(it, version, waiting) }
            if (request == read) return@collect
            lookup?.cancel()
            read = request
            if (request == null || songs == null) return@collect
            lookup = launch {
                try {
                    val answer = songs.read(request.target.source.source, request.rows.map { row ->
                        connectSong(row.trackId!!, row.title, row.album, row.artist, row.coverArtId, row.durationMs)
                    }) ?: return@launch
                    ensureActive()
                    val latest = connect.remoteNow.value
                    if (targetOf(latest) != request.target || target != request.target) return@launch
                    val these = latest?.rowsToShow().orEmpty().toSet()
                    val accepted = request.rows.zip(answer).filter { (row, _) -> row in these }
                    songs.keep(accepted.mapNotNull { (_, resolved) -> resolved as? Resolved.Found })
                    ensureActive()
                    if (targetOf(connect.remoteNow.value) != request.target || target != request.target) return@launch
                    val owned = accepted.mapNotNull { (row, resolved) ->
                        (resolved as? Resolved.Found)?.id?.takeIf { row.kind == ConnectTrackKind.LIBRARY }
                    }
                    songs.noteOwned(owned)
                    ids.keys.retainAll(these.mapNotNull { it.serverSongId() }.toSet())
                    var changed = false
                    for ((row, resolved) in accepted) {
                        val id = row.trackId!!
                        val localId = resolved?.id
                        val before = if (localId == null) ids.remove(id) else ids.put(id, localId)
                        changed = changed || before != localId
                    }
                    versionRead = request.version
                    if (changed) publish()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("Octo", "Connect songs: could not read: ${e.javaClass.simpleName}")
                } finally {
                    if (read === request) read = null
                }
            }
        }
    }

    /** Whether the session shows another device now. */
    val remote: Boolean get() = shown != null

    private fun targetOf(now: RemotePlayback?): Target? {
        val source = songs?.source() ?: return null
        if (source.account != connect.accountKey) return null
        return now?.let { Target(source, it.device.deviceId) }
    }

    private fun publish() {
        _songTarget.value = if (shown == null) ConnectSongTarget(false) else shownSong()
        invalidateState()
    }

    // Also check the live target on a press: a press received as devices change must
    // not affect the old target, or the phone's loaded song while control starts.
    fun shownSong(): ConnectSongTarget {
        val now = shown
        val latest = connect.remoteNow.value
        if (now == null) return ConnectSongTarget(connect.routesControls || latest != null)
        val valid = target != null && targetOf(latest) == target && latest?.device?.current == now.device.current
        val row = now.rowsToShow().getOrNull(if (now.hasQueue()) now.rowIndex else 0)
        return ConnectSongTarget(true, if (valid) row?.serverSongId()?.let(ids::get) else null)
    }

    private fun keyOf(now: RemotePlayback): List<Any?> {
        val d = now.device
        return listOf(d.deviceId, d.name, d.revision, d.playing, d.buffering, d.volume, d.muted, d.shuffle, d.repeat, d.current, now.reconnecting, now.rowIndex, now.rows)
    }

    override fun getState(): State {
        val now = shown ?: return super.getState()
        val d = now.device
        val current = d.current
        val radio = current?.kind == ConnectTrackKind.RADIO
        val at = if (now.hasQueue()) now.rowIndex else 0
        val rows = now.rowsToShow()
        val keys = connectEntryKeys(d.deviceId, rows)
        val items = rows.mapIndexed { i, row ->
            val shownCurrent = current?.takeIf { i == at }
            val uid = keys[i]
            val id = row.serverSongId()?.let(ids::get) ?: uid
            itemData(uid, itemOf(row, d.name, shownCurrent, id, uid), row.durationMs, radio)
        }
        val builder = State.Builder()
            .setAvailableCommands(if (radio) RADIO_COMMANDS else SONG_COMMANDS)
            .setPlayWhenReady(d.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaybackState(
                when {
                    items.isEmpty() -> Player.STATE_IDLE
                    d.buffering -> Player.STATE_BUFFERING
                    else -> Player.STATE_READY
                },
            )
            .setShuffleModeEnabled(d.shuffle)
            .setRepeatMode(
                when (d.repeat) {
                    ConnectRepeat.ALL -> Player.REPEAT_MODE_ALL
                    ConnectRepeat.ONE -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                },
            )
            .setDeviceInfo(DEVICE)
            .setDeviceVolume(((d.volume ?: 0f) * VOLUME_MAX).roundToInt().coerceIn(0, VOLUME_MAX))
            .setIsDeviceMuted(d.muted)
            .setPlaylist(items)
        if (items.isNotEmpty()) {
            builder.setCurrentMediaItemIndex(at.coerceIn(items.indices))
            builder.setContentPositionMs(SimpleBasePlayer.PositionSupplier { if (radio) 0 else connect.remotePositionMs() })
        }
        return builder.build()
    }

    private fun itemData(uid: String, item: MediaItem, durationMs: Long, radio: Boolean): MediaItemData =
        MediaItemData.Builder(uid)
            .setMediaItem(item)
            .setDurationUs(if (durationMs > 0 && !radio) durationMs * 1_000 else androidx.media3.common.C.TIME_UNSET)
            .setIsSeekable(!radio && durationMs > 0)
            .build()

    private fun itemOf(row: ConnectQueueRow, deviceName: String, current: ConnectNowPlaying?, id: String, uid: String): MediaItem {
        val radio = current?.kind == ConnectTrackKind.RADIO
        val title = if (radio) current?.stationName?.takeIf { it.isNotBlank() } ?: current?.title.orEmpty() else row.title
        val art = connect.art(current?.coverArtId ?: row.coverArtId)
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(if (radio) deviceName else row.artist)
                    .setAlbumTitle(row.album.ifEmpty { null })
                    .setDurationMs(row.durationMs.takeIf { it > 0 })
                    .setArtworkUri(artworkUri(art))
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(
                        Bundle().apply {
                            putString(EXTRA_ARTWORK, art)
                            putString(EXTRA_CONNECT_DEVICE, deviceName)
                            putString(EXTRA_CONNECT_ENTRY, uid)
                        },
                    )
                    .build(),
            )
            .build()
    }

    private fun routed(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (shown == null) {
            if (playWhenReady && !beforeLocalPlay()) return Futures.immediateVoidFuture()
            return super.handleSetPlayWhenReady(playWhenReady)
        }
        if (playWhenReady) connect.play() else connect.pause()
        return routed()
    }

    override fun handlePrepare(): ListenableFuture<*> = if (shown == null) super.handlePrepare() else routed()

    override fun handleStop(): ListenableFuture<*> {
        if (shown == null) return super.handleStop()
        connect.pause()
        return routed()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val now = shown ?: return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> connect.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> connect.previous()
            else -> {
                val at = if (now.hasQueue()) now.rowIndex else 0
                if (mediaItemIndex == at || mediaItemIndex < 0) {
                    remoteSeekTarget(positionMs, now.device.current?.durationMs ?: 0)?.let(connect::seekTo)
                } else {
                    connect.jumpTo(mediaItemIndex)
                }
            }
        }
        return routed()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (shown == null) return super.handleSetShuffleModeEnabled(shuffleModeEnabled)
        connect.setShuffle(shuffleModeEnabled)
        return routed()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        if (shown == null) return super.handleSetRepeatMode(repeatMode)
        connect.setRepeat(ServicePhone.wireRepeat(repeatMode))
        return routed()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        if (shown == null) return super.handleSetDeviceVolume(deviceVolume, flags)
        connect.remoteVolume(deviceVolume.coerceIn(0, VOLUME_MAX) / VOLUME_MAX.toFloat())
        return routed()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        if (shown == null) return super.handleIncreaseDeviceVolume(flags)
        connect.volumeKey(up = true)
        return routed()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        if (shown == null) return super.handleDecreaseDeviceVolume(flags)
        connect.volumeKey(up = false)
        return routed()
    }

    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        if (shown == null) return super.handleSetDeviceMuted(muted, flags)
        connect.remoteMute(muted)
        return routed()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        if (shown == null) return super.handleMoveMediaItems(fromIndex, toIndex, newIndex)
        if (toIndex - fromIndex == 1) connect.moveRow(fromIndex, newIndex)
        return routed()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (shown == null) return super.handleRemoveMediaItems(fromIndex, toIndex)
        if (toIndex - fromIndex == 1) connect.removeRow(fromIndex)
        return routed()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> =
        if (shown == null) super.handleSetMediaItems(mediaItems, startIndex, startPositionMs) else routed()

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> =
        if (shown == null) super.handleAddMediaItems(index, mediaItems) else routed()

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> =
        if (shown == null) super.handleReplaceMediaItems(fromIndex, toIndex, mediaItems) else routed()

    override fun handleRelease(): ListenableFuture<*> {
        watch.cancel()
        return super.handleRelease()
    }

    companion object {
        const val VOLUME_MAX = 100

        private val DEVICE = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(VOLUME_MAX).build()

        private val SHARED_COMMANDS = intArrayOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_RELEASE,
        )

        private val RADIO_COMMANDS: Player.Commands = Player.Commands.Builder().addAll(*SHARED_COMMANDS).build()

        private val SONG_COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(*SHARED_COMMANDS)
            .addAll(
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
            )
            .build()
    }
}

// The wire has no entry id. Distinct songs keep their keys across reorders
// and window moves; identical copies can only be counted within the window.
internal fun connectEntryKeys(device: String, rows: List<ConnectQueueRow>): List<String> {
    val counts = HashMap<String, Int>()
    fun part(value: String) = "${value.length}:$value"
    return rows.map { row ->
        val song = row.trackId?.takeIf { it.isNotBlank() }?.let { "id:${part(it)}" }
            ?: if (row.kind == ConnectTrackKind.RADIO) "station" else "words:${part(row.title)}${part(row.artist)}${part(row.album)}"
        val key = "connect:${part(device)}:${part(row.kind)}:$song"
        val n = counts.getOrDefault(key, 0)
        counts[key] = n + 1
        "$key#$n"
    }
}

private fun RemotePlayback.hasQueue(): Boolean =
    rowIndex in rows.indices && device.current?.kind != ConnectTrackKind.RADIO

private fun RemotePlayback.rowsToShow(): List<ConnectQueueRow> {
    val current = device.current
    fun currentRow(index: Int) = current?.let {
        ConnectQueueRow(index, it.trackId, it.title, it.artist, it.album, it.coverArtId, it.durationMs, it.kind)
    }
    return if (hasQueue()) rows.mapIndexed { i, row ->
        if (i != rowIndex || current == null) row
        else if (row.trackId != current.trackId || row.kind != current.kind || row.title.isBlank()) currentRow(row.index)!!
        else row
    } else listOfNotNull(currentRow(0))
}

private fun ConnectQueueRow.serverSongId(): String? =
    trackId?.takeIf { it.isNotBlank() && (kind == ConnectTrackKind.LIBRARY || kind == ConnectTrackKind.OUTSIDE) }
