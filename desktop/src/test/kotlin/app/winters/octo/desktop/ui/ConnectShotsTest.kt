// Octo Connect drawn in the whole window against a pretend server, in English and Russian, in the
// app's own theme: the Devices pop-up with other devices, alone, offline and switched off, the
// player while another device is controlled with its strip above it, and the Remote control rows.
package app.winters.octo.desktop.ui

import androidx.compose.ui.unit.IntRect
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.a11y.name
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.design.BarPopupGap
import app.winters.octo.design.FrameSize
import app.winters.octo.design.clearOfBar
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

class ConnectShotsTest {
    @get:Rule val folder = TemporaryFolder()

    @After
    fun english() = OctoStrings.setLocale(OctoLocale.En)

    private class Pretend(val devices: List<ConnectDevice>?, val offline: Boolean = false) : ConnectTransport {
        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
            if (offline) throw SubsonicException.Unreachable(IOException("offline"))
            onEvent(ConnectEvent.Snapshot(ConnectDevices(1_000, "desk", devices?.firstOrNull { it.playing }?.deviceId, 1, devices.orEmpty())))
            awaitCancellation()
        }

        override suspend fun devices() = ConnectDevices()
        override suspend fun report(report: ConnectReport) = ConnectStateReply(ok = true)
        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction) = ConnectCommandReply(accepted = true, commandId = commandId)
        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?) = ConnectAckReply(ok = true)
        override suspend fun progress(commandId: String, fromDeviceId: String?) = ConnectAckReply(ok = true)
        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean) = ConnectTransferResult(ok = true)
        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) = ConnectResumeReply(errorCode = "no_place")
        override suspend fun leave() = Unit
    }

    private val desk = ConnectDevice("desk", "Studio desktop", platform = "desktop")

    private val phone = ConnectDevice(
        deviceId = "phone",
        name = "Brandon's Pixel 9 Pro in the living room by the big window",
        platform = "android",
        playing = true,
        isActive = true,
        revision = 4,
        updatedAtServerMs = 1_000,
        positionMs = 74_000,
        volume = 0.55f,
        current = ConnectNowPlaying(trackId = "s2", title = "Paranoid Android", artist = "Radiohead", album = "OK Computer", durationMs = 387_000),
        queueIndex = 1,
        queueCount = 3,
        queueTracks = listOf(ConnectQueueRow(0, "s1", "Airbag", "Radiohead"), ConnectQueueRow(1, "s2", "Paranoid Android", "Radiohead"), ConnectQueueRow(2, "s3", "Subterranean Homesick Alien", "Radiohead")),
        capabilities = app.winters.octo.subsonic.ConnectCapabilities(canReceivePlayback = true, canControlVolume = true),
    )

    private val browser = ConnectDevice("web", "Firefox on the work laptop", platform = "web", revision = 2)

    private val iphone = ConnectDevice(
        deviceId = "iphone",
        name = "iPhone",
        platform = "ios",
        online = false,
        revision = 1,
        current = ConnectNowPlaying(trackId = "s1", title = "Airbag", artist = "Radiohead"),
    )

    private fun scene(transport: ConnectTransport, enabled: Boolean = true) = A11yScene(
        folder.newFolder(),
        extensions = listOf("octoConnect:1"),
        look = { s -> s.copy(playback = s.playback.copy(connect = s.playback.connect.copy(enabled = enabled))) },
        connectTransport = { transport },
    )

    private fun A11yScene.openDevices() {
        val button = nodes().firstOrNull { it.name() == OctoStrings.current["connect.devices"] || it.name().startsWith(OctoStrings.current["connect.controlling_device", "device" to ""].trim()) }
        val box = button?.boundsInRoot
        val anchor = if (box != null) IntRect(box.left.roundToInt(), box.top.roundToInt(), box.right.roundToInt(), box.bottom.roundToInt()) else IntRect(width - 200, height - 80, width - 160, height - 40)
        onUi { app.popups.showUnder(anchor.clearOfBar(app.barBlock), width = FrameSize.DevicesMenu, gap = BarPopupGap) { close -> DevicesMenu(app, close) } }
    }

    @Test
    fun drawConnect() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        File("build/shots/connect").mkdirs()
        for (locale in listOf(OctoLocale.En, OctoLocale.Ru)) {
            OctoStrings.setLocale(locale)
            val tag = locale.name.lowercase()
            scene(Pretend(listOf(desk, phone, browser, iphone))).use { s ->
                s.waitFor { s.app.connect.controller.isOnline }
                s.openDevices()
                s.shot("connect/$tag-1-devices", 1_500)
                s.onUi { s.app.popups.close() }
                s.onUi { s.app.connect.control("phone") }
                s.shot("connect/$tag-5-controlling", 1_500)
                s.openDevices()
                s.shot("connect/$tag-6-controlling-devices", 1_500)
                s.onUi { s.app.popups.close() }
                s.onUi { s.app.openSettings(SettingsKey.Playback, "devices") }
                s.shot("connect/$tag-7-settings", 2_000)
            }
            scene(Pretend(listOf(desk))).use { s ->
                s.waitFor { s.app.connect.controller.isOnline }
                s.openDevices()
                s.shot("connect/$tag-2-alone", 1_500)
            }
            scene(Pretend(null, offline = true)).use { s ->
                s.waitFor { s.app.connect.status.value == app.winters.octo.connect.ConnectStatus.Offline }
                s.openDevices()
                s.shot("connect/$tag-3-offline", 300)
            }
            scene(Pretend(listOf(desk)), enabled = false).use { s ->
                s.openDevices()
                s.shot("connect/$tag-4-off", 1_500)
            }
            val playingDesk = desk.copy(playing = true, current = ConnectNowPlaying(trackId = "s1", title = "Airbag", artist = "Radiohead", durationMs = 284_000))
            scene(Pretend(listOf(phone, playingDesk, browser))).use { s ->
                s.waitFor { s.app.connect.controller.isOnline }
                s.onUi {
                    s.player.play(listOf(Song(id = "s1", title = "Airbag", artist = "Radiohead", album = "OK Computer", duration = 284)), 0)
                    s.app.settings.update { it.copy(playback = it.playback.copy(connect = it.playback.connect.copy(pauseWhenElsewhere = false))) }
                }
                s.openDevices()
                s.shot("connect/$tag-8-play-separately", 1_500)
            }
        }
    }
}
