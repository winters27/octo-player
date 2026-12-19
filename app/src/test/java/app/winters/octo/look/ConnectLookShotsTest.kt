// Octo Connect on real screens, in the Octo look, Material You and Russian: the Devices pop-up
// in each of its four states, the full player and its Devices pill while another device is
// controlled, the strip docked above the bar (on a 360dp phone too), and the Remote control
// settings. A pretend server stands behind the app's own Connect.
package app.winters.octo.look

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.winters.octo.connect.AndroidConnect
import app.winters.octo.connect.ConnectAccount
import app.winters.octo.i18n.AppLanguage
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.NowPlaying
import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectCommandReply
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.theme.AppLook
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.ui.settings.SettingsPage
import kotlinx.coroutines.channels.Channel
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.experimental.LazyApplication
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LazyApplication(LazyApplication.LazyLoad.ON)
@Config(sdk = [35], qualifiers = LOOK_PHONE, shadows = [WallpaperColors::class, SongUnderWay::class], instrumentedPackages = ["androidx.compose.material3", "app.winters.octo.playback"])
class ConnectLookShotsTest {
    init {
        preparePhone()
    }

    @get:Rule
    val rule = createEmptyComposeRule()

    private val stage = LookStage(rule, softwareOverlays = true)

    @Before
    fun asked() = assumeTrue(shotsAsked())

    @After
    fun close() {
        stage.close()
        OctoStrings.setLocale(OctoLocale.En)
    }

    private class ShotTransport(private val reachable: Boolean = true) : ConnectTransport {
        val frames = Channel<ConnectEvent>(Channel.UNLIMITED)

        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
            if (!reachable) throw SubsonicException.Unreachable(IOException("offline"))
            for (frame in frames) onEvent(frame)
        }

        override suspend fun devices() = ConnectDevices()
        override suspend fun report(report: ConnectReport) = ConnectStateReply(ok = true)
        override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction) = ConnectCommandReply(accepted = true, commandId = commandId)
        override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?) = ConnectAckReply(ok = true)
        override suspend fun progress(commandId: String, fromDeviceId: String?) = ConnectAckReply(ok = true)
        override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean) = ConnectTransferResult(ok = true)
        override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) = ConnectResumeReply(ok = true, mode = ConnectResumeReply.MOVED)
        override suspend fun leave() = Unit
    }

    private val me = ConnectDevice(deviceId = "me", name = "Pixel 9 Pro", platform = "android")

    private val pc = ConnectDevice(
        deviceId = "pc",
        name = "Living room desktop computer upstairs by the big window",
        platform = "desktop",
        playing = true,
        revision = 4,
        updatedAtServerMs = 10_000,
        positionMs = 64_000,
        volume = 0.45f,
        current = ConnectNowPlaying(trackId = "p1", title = "Night Bus Home", artist = "Juno Okafor", durationMs = 214_000),
        capabilities = ConnectCapabilities(canReceivePlayback = true, canControlVolume = true),
    )

    private val tablet = ConnectDevice(deviceId = "web", name = "Kitchen browser", platform = "web", capabilities = ConnectCapabilities(canReceivePlayback = true))

    private lateinit var connect: AndroidConnect

    private fun online(vararg devices: ConnectDevice, active: String? = "pc") {
        val transport = ShotTransport()
        connect.follow(ConnectAccount("shots-${System.nanoTime()}", supported = true, transport = transport))
        transport.frames.trySend(ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 10_000, selfDeviceId = "me", activeDeviceId = active, devices = devices.toList())))
        stage.settle()
    }

    private fun walk(folder: String, narrow: String? = null) {
        stage.activity { connect = it.connect }
        connect.settings.setEnabled(true)
        online(me, pc, tablet)

        stage.openPlayer()
        stage.press(OctoStrings.t("connect.devices") + ",")
        stage.shoot(folder, "1-devices")

        online(me, active = null)
        stage.shoot(folder, "2-alone")

        connect.follow(ConnectAccount("shots-offline", supported = true, transport = ShotTransport(reachable = false)))
        stage.settle()
        stage.shoot(folder, "3-offline")

        connect.settings.setEnabled(false)
        stage.settle()
        stage.shoot(folder, "4-off")
        stage.back()

        connect.settings.setEnabled(true)
        online(me, pc, tablet)
        connect.control("pc")
        stage.setNowPlaying(
            NowPlaying(
                trackId = "connect:p1", title = "Night Bus Home", artist = "Juno Okafor", artwork = "device:cover2|file:///cover2",
                isPlaying = true, playWhenReady = true, durationMs = 214_000, controlling = pc.name,
            ),
        )
        stage.showTabs()
        if (!stage.shows(OctoStrings.t("nav.home"))) stage.back()
        stage.showTabs()
        stage.tab(OctoStrings.t("nav.home"))
        stage.shoot(folder, "5-bar-controlling")
        stage.openPlayer()
        stage.shoot(folder, "6-player-controlling")
        stage.press(OctoStrings.t("connect.devices") + ",")
        stage.shoot(folder, "7-devices-controlling")
        stage.back()
        stage.showTabs()
        if (!stage.shows(OctoStrings.t("nav.settings"))) stage.back()
        stage.showTabs()

        stage.tab(OctoStrings.t("nav.settings"))
        stage.tab(OctoStrings.t("nav.settings"))
        stage.tap(SettingsPage.Playback.title)
        stage.scrollBy(4000f)
        stage.shoot(folder, "8-settings")
        stage.tab(OctoStrings.t("nav.home"))
        stage.tab(OctoStrings.t("nav.home"))

        if (narrow != null) {
            stage.resize(narrow)
            stage.activity { connect = it.connect }
            stage.setNowPlaying(
                NowPlaying(
                    trackId = "connect:p1", title = "Night Bus Home", artist = "Juno Okafor", artwork = "device:cover2|file:///cover2",
                    isPlaying = true, playWhenReady = true, durationMs = 214_000, controlling = pc.name,
                ),
            )
            stage.shoot(folder, "9-bar-controlling-360dp")
        }
    }

    @Test
    fun octoLook() {
        stage.open { it.themes.pick(ThemeChoice.Octo) }
        walk("connect/octo", narrow = "w360dp-h780dp-420dpi")
    }

    @Test
    fun materialYou() {
        stage.open { it.themes.pick(ThemeChoice.Octo) }
        stage.turn(night = true) {
            Wallpaper.hue = 235.0
            it.themes.pickLook(AppLook.Material)
        }
        stage.setPlayingDefault()
        walk("connect/material", narrow = "w360dp-h780dp-420dpi")
    }

    @Test
    fun russian() {
        stage.open { app ->
            app.languages.pick(AppLanguage.Ru)
            app.themes.pick(ThemeChoice.Octo)
        }
        walk("connect/ru", narrow = "w360dp-h780dp-420dpi")
    }
}
