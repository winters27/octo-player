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
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectRepeat
import app.winters.octo.subsonic.ConnectTrackKind
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Marks a media item that stands for a song on another device, with that device's name.
internal const val EXTRA_CONNECT_DEVICE = "app.winters.octo.connectDevice"

/** Where a seek sends the controlled device: nowhere while its song's length is unknown, so it never starts over. */
internal fun remoteSeekTarget(positionMs: Long, durationMs: Long): Long? =
    if (durationMs > 0 && positionMs != androidx.media3.common.C.TIME_UNSET) positionMs.coerceIn(0, durationMs) else null

@UnstableApi
internal class ConnectFace(
    inner: Player,
    private val connect: AndroidConnect,
    scope: CoroutineScope,
    private val beforeLocalPlay: () -> Boolean = { true },
) : ForwardingSimpleBasePlayer(inner) {
    private var shown: RemotePlayback? = null
    private var shownKey: List<Any?>? = null
    private val watch: Job = scope.launch {
        connect.remoteNow.collect { now ->
            val key = now?.let(::keyOf)
            if (key == shownKey) return@collect
            shown = now
            shownKey = key
            invalidateState()
        }
    }

    /** Whether the session shows another device now. */
    val remote: Boolean get() = shown != null

    private fun keyOf(now: RemotePlayback): List<Any?> {
        val d = now.device
        return listOf(d.deviceId, d.name, d.revision, d.playing, d.buffering, d.volume, d.muted, d.shuffle, d.repeat, d.current, now.reconnecting, now.rowIndex, now.rows)
    }

    override fun getState(): State {
        val now = shown ?: return super.getState()
        val d = now.device
        val current = d.current
        val radio = current?.kind == ConnectTrackKind.RADIO
        val rows = now.rows.takeIf { it.isNotEmpty() && now.rowIndex >= 0 && !radio }
        val items = when {
            rows != null -> rows.mapIndexed { i, row -> itemData(i, itemOf(row, d.name, if (i == now.rowIndex) current else null), row.durationMs, radio = false) }
            current != null -> listOf(itemData(0, itemOf(ConnectQueueRow(0, current.trackId, current.title, current.artist, current.album, current.coverArtId, current.durationMs, current.kind), d.name, current), current.durationMs, radio))
            else -> emptyList()
        }
        val at = if (rows != null) now.rowIndex else 0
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

    private fun itemData(index: Int, item: MediaItem, durationMs: Long, radio: Boolean): MediaItemData =
        MediaItemData.Builder("connect:$index:${item.mediaId}")
            .setMediaItem(item)
            .setDurationUs(if (durationMs > 0 && !radio) durationMs * 1_000 else androidx.media3.common.C.TIME_UNSET)
            .setIsSeekable(!radio && durationMs > 0)
            .build()

    private fun itemOf(row: ConnectQueueRow, deviceName: String, current: app.winters.octo.subsonic.ConnectNowPlaying?): MediaItem {
        val radio = current?.kind == ConnectTrackKind.RADIO
        val title = if (radio) current?.stationName?.takeIf { it.isNotBlank() } ?: current?.title.orEmpty() else row.title
        val art = connect.art(current?.coverArtId ?: row.coverArtId)
        return MediaItem.Builder()
            .setMediaId("connect:${row.trackId ?: row.index}")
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
                val at = if (now.rows.isNotEmpty()) now.rowIndex else 0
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
