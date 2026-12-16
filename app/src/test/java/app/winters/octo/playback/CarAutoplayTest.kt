// A car's own play as it connects, where play reaches the session's player: with a queue loaded and
// fresh rows showing the PC playing, Android Auto's play leaves the phone paused and claims nothing;
// with no music elsewhere it plays without claiming the music; another app's play is a person's.
package app.winters.octo.playback

import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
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
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class CarAutoplayTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessions = mutableListOf<MediaSession>()

    @After
    fun close() {
        sessions.forEach { it.release() }
        scope.cancel()
    }

    private class Transport : ConnectTransport {
        val frames = Channel<ConnectEvent>(Channel.UNLIMITED)
        val reported = MutableStateFlow<List<ConnectReport>>(emptyList())
        val reports: List<ConnectReport> get() = reported.value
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

    private class Rig(val connect: AndroidConnect, val transport: Transport, val face: ConnectFace, val autoplay: CarAutoplay, val session: MediaSession) {
        var controller: MediaSession.ControllerInfo? = null
    }

    private val me = ConnectDevice(deviceId = "me", name = "Pixel", platform = "android")
    private val pc = ConnectDevice(deviceId = "pc", name = "Living room PC", platform = "desktop", playing = true, baseDeviceId = "pc-base")

    private fun pcPlaying() = ConnectPlace(
        baseDeviceId = "pc-base",
        deviceId = "pc",
        name = "Living room PC",
        platform = "desktop",
        live = true,
        playing = true,
        session = 5,
        playedAtServerMs = 9_000,
        positionMs = 30_000,
        positionAtServerMs = 9_000,
        current = ConnectNowPlaying(trackId = "p1", title = "On the PC", durationMs = 200_000),
    )

    private fun rig(places: List<ConnectPlace>): Rig {
        val transport = Transport()
        val connect = AndroidConnect(ConnectSettings.inMemory(ConnectPrefs()), FixedVolume(), null, scope, Dispatchers.Unconfined, ConnectHooks(), io = Dispatchers.Default)
        val phone = Phone()
        connect.attach(phone)
        connect.foreground(true)
        connect.follow(ConnectAccount("car", supported = true, transport = transport, hasPlaces = true))
        transport.frames.trySend(
            ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 10_000, selfDeviceId = "me", activeDeviceId = "pc".takeIf { places.isNotEmpty() }, devices = listOf(me, pc), selfBaseDeviceId = "me-base", places = places)),
        )
        awaitState(connect.status) { it == ConnectStatus.Online }
        if (places.isNotEmpty()) awaitState(connect.offer) { it is ConnectOffer.Playing }
        lateinit var rig: Rig
        val autoplay = CarAutoplay(
            isCar = { controller -> isCar(rig.session, controller) },
            holds = connect::holdsSystemStart,
            started = connect::systemStarted,
            log = {},
        )
        val queued = Queued()
        val face = ConnectFace(queued, connect, CoroutineScope(Dispatchers.Unconfined)) { autoplay.beforeLocalPlay(rig.controller) }
        queued.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                phone.now.value = phone.now.value.copy(playing = playWhenReady)
            }
        })
        val session = MediaSession.Builder(ApplicationProvider.getApplicationContext(), face).setId("car-${sessions.size}").build().also { sessions += it }
        rig = Rig(connect, transport, face, autoplay, session)
        return rig
    }

    private fun controller(packageName: String) =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(packageName, 0, 10_123, 1_000_000, 0, true, Bundle.EMPTY, true)

    private fun playFrom(rig: Rig, packageName: String) {
        rig.controller = controller(packageName)
        rig.face.play()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun <T> awaitState(flow: Flow<T>, wanted: (T) -> Boolean) = runBlocking {
        withTimeout(HANG_GUARD_MS) {
            while (withTimeoutOrNull(LOOPER_TURN_MS) { flow.first(wanted) } == null) shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun androidAutosPlayWhileThePcPlaysLeavesThePhonePausedAndClaimsNothing() {
        val rig = rig(listOf(pcPlaying()))
        assertTrue(rig.connect.holdsSystemStart())
        rig.autoplay.carConnected()
        playFrom(rig, ANDROID_AUTO_PACKAGE)
        assertFalse("the queue stays paused", rig.face.playWhenReady)
        Thread.sleep(300)
        assertTrue("nothing played here", rig.transport.reports.none { it.playing })
        assertTrue("no report claims the music", rig.transport.reports.none { it.explicitPlay })
        assertFalse("a held start is no person's play either", rig.autoplay.systemStarted())
    }

    @Test
    fun androidAutosPlayWithNoMusicElsewherePlaysWithoutClaimingIt() {
        val rig = rig(emptyList())
        assertFalse(rig.connect.holdsSystemStart())
        rig.autoplay.carConnected()
        playFrom(rig, ANDROID_AUTO_PACKAGE)
        assertTrue("the car's start plays", rig.face.playWhenReady)
        awaitState(rig.transport.reported) { reports -> reports.any { it.playing } }
        assertFalse("the car's start never claims the music", rig.transport.reports.first { it.playing }.explicitPlay)
        assertTrue("and it is no person's play", rig.autoplay.systemStarted())
    }

    @Test
    fun anotherAppsPlayIsAPersonsPlay() {
        val rig = rig(listOf(pcPlaying()))
        rig.autoplay.carConnected()
        playFrom(rig, "com.example.remote")
        assertTrue("a person's play goes ahead", rig.face.playWhenReady)
        awaitState(rig.transport.reported) { reports -> reports.any { it.playing } }
        assertTrue("it claims the music", rig.transport.reports.first { it.playing }.explicitPlay)
        assertFalse(rig.autoplay.systemStarted())
    }

    private companion object {
        const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"
        const val HANG_GUARD_MS = 60_000L
        const val LOOPER_TURN_MS = 20L
    }
}
