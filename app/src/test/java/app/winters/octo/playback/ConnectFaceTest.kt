package app.winters.octo.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.connect.AndroidConnect
import app.winters.octo.connect.ConnectAccount
import app.winters.octo.connect.ConnectHooks
import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.ConnectPrefs
import app.winters.octo.connect.ConnectSettings
import app.winters.octo.connect.ConnectStatus
import app.winters.octo.connect.FixedVolume
import app.winters.octo.connect.PhoneNow
import app.winters.octo.connect.PhonePlayer
import app.winters.octo.connect.ServerPlay
import app.winters.octo.connect.SoundRead
import app.winters.octo.discovery.Resolved
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransport
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
internal class ConnectSessionRig(
    places: List<ConnectPlace> = emptyList(),
    devices: List<ConnectDevice> = listOf(testPhone, testPc),
    songs: ConnectSongLookup? = null,
    beforeLocalPlay: () -> Boolean = { true },
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val transport = Transport()
    val reported get() = transport.reported
    val connect = AndroidConnect(ConnectSettings.inMemory(ConnectPrefs()), FixedVolume(), null, scope, Dispatchers.Unconfined, ConnectHooks(), io = Dispatchers.Default)
    val face: ConnectFace
    val session: MediaSession

    init {
        val phone = Phone()
        connect.attach(phone)
        connect.foreground(true)
        connect.follow(ConnectAccount("car", supported = true, transport = transport, hasPlaces = true))
        transport.frames.trySend(
            ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 10_000, selfDeviceId = "me", activeDeviceId = "pc".takeIf { places.isNotEmpty() }, devices = devices, selfBaseDeviceId = "me-base", places = places)),
        )
        awaitConnectState(connect.status) { it == ConnectStatus.Online }
        if (places.isNotEmpty()) awaitConnectState(connect.offer) { it is ConnectOffer.Playing }
        val queued = Queued()
        face = ConnectFace(queued, connect, CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate), songs, beforeLocalPlay)
        queued.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                phone.now.value = phone.now.value.copy(playing = playWhenReady)
            }
        })
        session = MediaSession.Builder(ApplicationProvider.getApplicationContext(), face).build()
    }

    override fun close() {
        session.release()
        scope.cancel()
    }

    fun updateDevice(device: ConnectDevice) {
        transport.frames.trySend(ConnectEvent.Devices(ConnectDevices(
            serverNowMs = 11_000, selfDeviceId = "me", devices = listOf(testPhone, device),
        )))
        awaitConnectState(connect.remoteNow) { it?.device?.revision == device.revision }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private class Transport : ConnectTransport {
        val frames = Channel<ConnectEvent>(Channel.UNLIMITED)
        val reported = MutableStateFlow<List<ConnectReport>>(emptyList())
        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
            for (frame in frames) onEvent(frame)
        }
        override suspend fun devices() = ConnectDevices()
        override suspend fun report(report: ConnectReport): ConnectStateReply {
            reported.update { it + report }
            return ConnectStateReply(ok = true)
        }
        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction) = ConnectCommandReply(accepted = true, commandId = commandId)
        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?) = ConnectAckReply(ok = true)
        override suspend fun progress(commandId: String, fromDeviceId: String?) = ConnectAckReply(ok = true)
        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean) = ConnectTransferResult(ok = true)
        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) = ConnectResumeReply(ok = true, mode = ConnectResumeReply.MOVED)
        override suspend fun leave() = Unit
    }

    private class Queued : SimpleBasePlayer(Looper.getMainLooper()) {
        private var playing = false

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("song").setMediaItem(MediaItem.Builder().setMediaId("song").build()).build()))
            .setCurrentMediaItemIndex(0)
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            playing = playWhenReady
            return Futures.immediateVoidFuture()
        }
    }

    private class Phone : PhonePlayer {
        override val now = MutableStateFlow(PhoneNow(loaded = true, current = ConnectNowPlaying(trackId = "song", title = "Song"), index = 0))
        override fun play() = Unit
        override fun pause() = Unit
        override fun pauseQuietly() = Unit
        override fun sounding() = SoundRead(now.value.playing, false, 0)
        override fun abandonStart() = Unit
        override fun next() = Unit
        override fun previous() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun setShuffle(on: Boolean) = Unit
        override fun setRepeat(mode: String) = Unit
        override fun jumpTo(index: Int, trackId: String?) = false
        override fun moveUpcoming(fromIndex: Int, toIndex: Int) = false
        override fun remove(index: Int, trackId: String?) = false
        override fun clearUpcoming() = Unit
        override suspend fun playServerSongs(request: ServerPlay) = false
        override suspend fun addServerSongs(ids: List<String>, next: Boolean) = false
        override suspend fun playStation(stationId: String?, stationUuid: String?, stillWanted: () -> Boolean) = false
        override fun saveQueueNow() = Unit
    }

}

internal val testPhone = ConnectDevice(deviceId = "me", name = "Phone", platform = "android")
internal val testPc = ConnectDevice(deviceId = "pc", name = "Desktop", platform = "desktop", playing = true, baseDeviceId = "pc-base")

internal fun testPcPlaying() = ConnectPlace(
    baseDeviceId = "pc-base",
    deviceId = "pc",
    name = "Desktop",
    platform = "desktop",
    live = true,
    playing = true,
    session = 5,
    playedAtServerMs = 9_000,
    positionMs = 30_000,
    positionAtServerMs = 9_000,
    current = ConnectNowPlaying(trackId = "p1", title = "On the PC", durationMs = 200_000),
)

internal fun <T> awaitConnectState(flow: Flow<T>, wanted: (T) -> Boolean) = runBlocking {
    withTimeout(60_000) {
        while (withTimeoutOrNull(20) { flow.first(wanted) } == null) shadowOf(Looper.getMainLooper()).idle()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class ConnectFaceTest {
    private lateinit var running: ConnectSessionRig

    @After
    fun close() {
        if (::running.isInitialized) running.close()
    }

    private fun rig(devices: List<ConnectDevice>, songs: ConnectSongLookup? = null): ConnectSessionRig =
        ConnectSessionRig(devices = devices, songs = songs).also { running = it }

    @Test
    fun theSessionShowsThePhonesSongIdWithoutChangingThePlayingEntry() {
        val allowed = CompletableDeferred<Unit>()
        val found = mutableListOf<String>()
        val owned = mutableListOf<String>()
        val lookup = ConnectSongLookup(
            source = { ConnectSongSource("car", "server:test") },
            changes = flowOf(),
            read = { _, songs ->
                allowed.await()
                assertEquals(listOf("p1", "outside", "unsynced"), songs.map { it.id })
                listOf(
                    Resolved.InLibrary("library:remote"),
                    Resolved.Found(findRow("find:outside", null, null)),
                    Resolved.Found(findRow("find:unsynced", null, null)),
                )
            },
            keep = { rows -> found.addAll(rows.map { it.song.id }) },
            noteOwned = { owned.addAll(it) },
        )
        val remote = testPc.copy(
            current = testPcPlaying().current,
            queueIndex = 0,
            queueCount = 5,
            queueTracks = listOf(
                ConnectQueueRow(0, "p1", "On the PC"),
                ConnectQueueRow(1, "p1", "A local file", kind = ConnectTrackKind.LOCAL),
                ConnectQueueRow(2, title = "No id"),
                ConnectQueueRow(3, "outside", "Online song", kind = ConnectTrackKind.OUTSIDE),
                ConnectQueueRow(4, "unsynced", "Not synced yet", kind = ConnectTrackKind.LIBRARY),
            ),
        )
        val rig = rig(listOf(testPhone, remote), lookup)
        fun uid() = rig.face.currentTimeline.getWindow(0, Timeline.Window()).uid
        rig.connect.control("pc")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(isConnectPlaceholder(rig.face.currentMediaItem!!.mediaId))
        assertNull(rig.face.shownSong().orLocal("song"))
        val uidBefore = uid()
        var transitions = 0
        rig.face.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions++ }
        })

        allowed.complete(Unit)
        awaitConnectState(rig.face.songTarget) { it.trackId == "library:remote" }
        assertEquals("library:remote", rig.face.currentMediaItem?.mediaId)
        assertEquals("library:remote", rig.face.shownSong().orLocal("song"))
        assertEquals(uidBefore, uid())
        assertEquals(0, transitions)
        for (index in 1..2) assertTrue(isConnectPlaceholder(rig.face.getMediaItemAt(index).mediaId))
        assertEquals("find:outside", rig.face.getMediaItemAt(3).mediaId)
        assertEquals("find:unsynced", rig.face.getMediaItemAt(4).mediaId)
        assertEquals(listOf("find:outside", "find:unsynced"), found)
        assertEquals(listOf("find:unsynced"), owned)

        rig.connect.stopControlling()
        awaitConnectState(rig.face.songTarget) { !it.controlling }
        assertEquals("song", rig.face.currentMediaItem?.mediaId)
        assertEquals("song", rig.face.shownSong().orLocal("song"))
    }

    @Test
    fun aLookupThatFinishesAfterChangingDevicesCannotReplaceTheirSong() {
        val reading = CompletableDeferred<Unit>()
        val allowed = CompletableDeferred<Unit>()
        val answered = CompletableDeferred<Unit>()
        val lookup = ConnectSongLookup(
            source = { ConnectSongSource("car", "server:test") },
            changes = flowOf(),
            read = { _, _ ->
                withContext(NonCancellable) {
                    reading.complete(Unit)
                    allowed.await()
                    answered.complete(Unit)
                    listOf(Resolved.InLibrary("library:stale"))
                }
            },
            keep = { error("a stale answer must not be kept") },
        )
        val station = testPc.copy(
            deviceId = "radio",
            current = ConnectNowPlaying(trackId = "p1", title = "Live", kind = ConnectTrackKind.RADIO),
        )
        val rig = rig(listOf(testPhone, testPc.copy(current = testPcPlaying().current), station), lookup)
        rig.connect.control("pc")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(reading.isCompleted)
        rig.connect.control("radio")
        shadowOf(Looper.getMainLooper()).idle()
        allowed.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(answered.isCompleted)
        assertEquals("Live", rig.face.currentMediaItem?.mediaMetadata?.title)
        assertTrue(isConnectPlaceholder(rig.face.currentMediaItem!!.mediaId))
        assertNull(rig.face.shownSong().orLocal("song"))
    }

    @Test
    fun anUnreadableSongCanResolveLaterAndUseTheLibraryIdOnceLinked() {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var answer: Resolved? = null
        var reads = 0
        val lookup = ConnectSongLookup(
            source = { ConnectSongSource("car", "server:test") },
            changes = changes,
            read = { _, _ ->
                if (reads++ == 0) error("lookup failed")
                listOf(answer)
            },
            keep = {},
        )
        val remote = testPc.copy(current = testPcPlaying().current, playing = false)
        val rig = rig(listOf(testPhone, remote), lookup)
        rig.connect.control("pc")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(reads > 0)
        assertTrue(isConnectPlaceholder(rig.face.currentMediaItem!!.mediaId))
        val uid = rig.face.currentTimeline.getWindow(0, Timeline.Window()).uid

        answer = Resolved.Found(findRow("find:p1", null, null))
        assertTrue(changes.tryEmit(Unit))
        awaitConnectState(rig.face.songTarget) { it.trackId == "find:p1" }
        assertEquals("find:p1", rig.face.currentMediaItem?.mediaId)

        answer = Resolved.InLibrary("library:linked")
        assertTrue(changes.tryEmit(Unit))
        awaitConnectState(rig.face.songTarget) { it.trackId == "library:linked" }
        assertEquals("library:linked", rig.face.currentMediaItem?.mediaId)
        assertEquals(uid, rig.face.currentTimeline.getWindow(0, Timeline.Window()).uid)
    }

    @Test
    fun losingTheDisplayedDeviceShowsThePhoneHeartButDoesNotSendPressesThere() {
        val remote = testPc.copy(current = testPcPlaying().current)
        val rig = rig(listOf(testPhone, remote))
        rig.connect.control(remote.deviceId)
        awaitConnectState(rig.face.songTarget) { it.controlling }

        rig.connect.control("unavailable")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(rig.connect.routesControls)
        assertNull(rig.connect.remoteNow.value)
        assertFalse(rig.face.songTarget.value.controlling)
        assertEquals("song", rig.face.songTarget.value.orLocal("song"))
        assertEquals("song", rig.face.currentMediaItem?.mediaId)
        assertNull(rig.face.shownSong().orLocal("song"))
    }

    @Test
    fun queueKeysFollowSongsInsteadOfTheirPositions() {
        val earlier = ConnectQueueRow(30, "earlier", "Earlier")
        val current = ConnectQueueRow(31, "current", "Current")
        val noId = ConnectQueueRow(32, title = "A song without an id")
        val duplicate = current.copy(index = 33)
        val anotherNoId = noId.copy(index = 34)
        val original = connectEntryKeys("pc", listOf(earlier, current, noId, duplicate, anotherNoId))
        assertEquals(5, original.toSet().size)

        val shuffled = connectEntryKeys("pc", listOf(noId.copy(index = 30), current, earlier.copy(index = 32), duplicate, anotherNoId))
        assertEquals(listOf(original[2], original[1], original[0], original[3], original[4]), shuffled)
        assertEquals(original.drop(1), connectEntryKeys("pc", listOf(current, noId, duplicate, anotherNoId)))
        val removed = listOf(current, noId, duplicate, anotherNoId).map { it.copy(index = it.index - 1) }
        assertEquals(original.drop(1), connectEntryKeys("pc", removed))

        val remote = testPc.copy(
            current = ConnectNowPlaying(trackId = "current", title = "Current"),
            queueIndex = current.index,
            queueTracks = listOf(earlier, current, noId, duplicate, anotherNoId),
        )
        val rig = rig(listOf(testPhone, remote))
        rig.connect.control(remote.deviceId)
        awaitConnectState(rig.face.songTarget) { it.controlling }
        fun uid() = rig.face.currentTimeline.getWindow(rig.face.currentMediaItemIndex, Timeline.Window()).uid
        val before = uid()
        val beforeKey = rig.face.currentMediaItem!!.mediaMetadata.extra(EXTRA_CONNECT_ENTRY)
        rig.updateDevice(remote.copy(revision = 1, queueTracks = remote.queueTracks!!.drop(1)))
        assertEquals(0, rig.face.currentMediaItemIndex)
        assertEquals(before, uid())
        assertEquals(beforeKey, rig.face.currentMediaItem!!.mediaMetadata.extra(EXTRA_CONNECT_ENTRY))
    }
}
