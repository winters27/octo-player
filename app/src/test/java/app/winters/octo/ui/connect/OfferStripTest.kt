// The offer strip as drawn: it shows when another device plays, Not now hides it, it gives way
// while another device is controlled, and in Russian on a 360 dp phone at font scale 1.3 its
// buttons stay inside it (they drop under the words rather than run off the edge). Every tab's
// header carries Devices, and Devices' Earlier group shows offline too, its ages moving on each minute.
package app.winters.octo.ui.connect

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import app.winters.octo.connect.AndroidConnect
import app.winters.octo.connect.ConnectAccount
import app.winters.octo.connect.ConnectHooks
import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.ConnectPrefs
import app.winters.octo.connect.ConnectSettings
import app.winters.octo.connect.ConnectStatus
import app.winters.octo.connect.FixedVolume
import app.winters.octo.i18n.LocalOctoStrings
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
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectResumeReply
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.ui.common.LocalPressSpot
import app.winters.octo.ui.common.PressSpot
import app.winters.octo.ui.home.HomeTitle
import app.winters.octo.ui.library.LibraryTitle
import app.winters.octo.ui.search.SearchTools
import app.winters.octo.ui.settings.SettingsTitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp")
class OfferStripTest {
    @get:Rule
    val composeRule = RobolectricComposeRule()
    private val rule get() = composeRule.compose

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun close() {
        scope.cancel()
        OctoStrings.setLocale(OctoLocale.En)
    }

    private class Transport : ConnectTransport {
        val frames = Channel<ConnectEvent>(Channel.UNLIMITED)
        override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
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

    private val pc = ConnectDevice(deviceId = "pc", name = "Living room desktop computer upstairs", platform = "desktop", playing = true, baseDeviceId = "pc-base")
    private val me = ConnectDevice(deviceId = "me", name = "Pixel", platform = "android", baseDeviceId = "me-base")

    private fun connect(): AndroidConnect {
        val connect = AndroidConnect(ConnectSettings.inMemory(ConnectPrefs()), FixedVolume(), null, scope, Dispatchers.Unconfined, ConnectHooks(), io = Dispatchers.Default)
        val transport = Transport()
        connect.foreground(true)
        connect.follow(ConnectAccount("strip", supported = true, transport = transport, hasPlaces = true))
        val place = ConnectPlace(
            baseDeviceId = "pc-base",
            deviceId = "pc",
            name = pc.name,
            platform = "desktop",
            live = true,
            playing = true,
            session = 7,
            playedAtServerMs = 10_000,
            current = ConnectNowPlaying(trackId = "t1", title = "Night Bus Home in the long rain", artist = "Juno Okafor and the Late Trains"),
        )
        transport.frames.trySend(
            ConnectEvent.Snapshot(ConnectDevices(serverNowMs = 10_000, selfDeviceId = "me", activeDeviceId = "pc", devices = listOf(me, pc), selfBaseDeviceId = "me-base", places = listOf(place))),
        )
        repeat(400) {
            if (connect.status.value == ConnectStatus.Online && connect.offer.value is ConnectOffer.Playing) return connect
            Thread.sleep(5)
        }
        error("the offer never came")
    }

    private val strip = SemanticsMatcher.keyIsDefined(StripNodeKey)

    private fun show(connect: AndroidConnect, fontScale: Float = 1f) {
        val model = ConnectViewModel(connect)
        rule.setContent {
            val density = LocalDensity.current
            PageLocals {
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, fontScale),
                    LocalOctoStrings provides OctoStrings.current,
                ) {
                    OfferStrip(null, model = model)
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun theStripShowsAndNotNowHidesIt() {
        val connect = connect()
        show(connect)
        rule.onNode(strip).assertExists()
        rule.onNodeWithContentDescription("Not now").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(strip).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun theStripGivesWayWhileControlling() {
        val connect = connect()
        show(connect)
        rule.onNode(strip).assertExists()
        connect.control("pc")
        rule.waitUntil(5_000) { rule.onAllNodes(strip).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun russianAt360dpAndFontScale13KeepsChipsInside() {
        OctoStrings.setLocale(OctoLocale.Ru)
        val connect = connect()
        show(connect, fontScale = 1.3f)
        val box = rule.onNode(strip).fetchSemanticsNode().boundsInRoot
        val buttons = rule.onAllNodes(SemanticsMatcher("button") { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }).fetchSemanticsNodes()
        assertTrue("the strip has its buttons", buttons.size >= 2)
        buttons.forEach { node -> assertTrue("${node.boundsInRoot} inside $box", box.contains(node.boundsInRoot)) }
    }

    @Test
    fun devicesOneTapFromEveryTabWithEmptyQueue() {
        val connect = connect()
        val model = ConnectViewModel(connect)
        val tabs = listOf<Pair<String, @Composable () -> Unit>>(
            "Home" to { HomeTitle(onEdit = null) },
            "Library" to { LibraryTitle() },
            "Settings" to { SettingsTitle() },
            "Search" to { SearchTools {} },
        )
        var shown by mutableIntStateOf(0)
        rule.setContent {
            PageLocals {
                CompositionLocalProvider(LocalPressSpot provides PressSpot(), LocalConnectModel provides model, LocalOctoStrings provides OctoStrings.current) {
                    tabs[shown].second()
                }
            }
        }
        tabs.indices.forEach { i ->
            shown = i
            rule.waitForIdle()
            val button = rule.onNode(SemanticsMatcher("devices button") { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.startsWith("Devices") == true
            })
            button.assertExists("${tabs[i].first} has no Devices button in its header")
            button.assertHasClickAction()
        }
        assertTrue("nothing plays here", !connect.local.value.loaded)
    }

    @Volatile private var clock = 1_000L

    private val serverNowMs = 10_000_000L

    private fun earlierConnect(): Pair<AndroidConnect, Transport> {
        val connect = AndroidConnect(ConnectSettings.inMemory(ConnectPrefs()), FixedVolume(), null, scope, Dispatchers.Unconfined, ConnectHooks(), monoNow = { clock }, io = Dispatchers.Default)
        val transport = Transport()
        connect.foreground(true)
        connect.follow(ConnectAccount("earlier", supported = true, transport = transport, hasPlaces = true))
        val place = ConnectPlace(
            baseDeviceId = "pc-base",
            deviceId = null,
            name = "Desk PC",
            platform = "desktop",
            live = false,
            playing = false,
            session = 3,
            playedAtServerMs = serverNowMs - 120_000,
            positionMs = 95_000,
            current = ConnectNowPlaying(trackId = "t1", title = "Night Bus Home"),
        )
        transport.frames.trySend(
            ConnectEvent.Snapshot(ConnectDevices(serverNowMs = serverNowMs, selfDeviceId = "me", devices = emptyList(), selfBaseDeviceId = "me-base", places = listOf(place))),
        )
        repeat(400) {
            if (connect.status.value == ConnectStatus.Online && connect.earlier.value.isNotEmpty()) return connect to transport
            Thread.sleep(5)
        }
        error("the earlier place never came")
    }

    private fun showDevices(connect: AndroidConnect) {
        val model = ConnectViewModel(connect)
        rule.setContent {
            PageLocals {
                CompositionLocalProvider(LocalPressSpot provides PressSpot(), LocalOctoStrings provides OctoStrings.current) {
                    OctoDevicesSection(onDone = {}, model = model)
                }
            }
        }
    }

    private fun framesUntil(text: String) {
        repeat(400) {
            rule.mainClock.advanceTimeByFrame()
            if (rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(5)
        }
        throw AssertionError("never showed \"$text\"")
    }

    private fun offlineEarlier(): AndroidConnect {
        val (connect, transport) = earlierConnect()
        transport.frames.close()
        repeat(400) {
            if (connect.status.value != ConnectStatus.Online) return@repeat
            Thread.sleep(5)
        }
        assertTrue("Connect is not online", connect.status.value != ConnectStatus.Online)
        assertTrue(connect.earlier.value.isNotEmpty())
        return connect
    }

    @Test
    fun earlierAgesMoveOnEachMinute() {
        val (connect, _) = earlierConnect()
        rule.mainClock.autoAdvance = false
        showDevices(connect)
        framesUntil("2 min ago")
        clock += 180_000
        rule.mainClock.advanceTimeBy(61_000)
        framesUntil("5 min ago")
    }

    @Test
    fun earlierShowsUnderTheOfflineNote() {
        val connect = offlineEarlier()
        showDevices(connect)
        rule.waitForIdle()
        rule.onNodeWithText("Earlier").assertExists("the Earlier group shows under the offline note")
        rule.onNodeWithText("Resume here").assertExists()
    }

    private fun Rect.contains(other: Rect): Boolean =
        other.left >= left - 0.5f && other.right <= right + 0.5f && other.top >= top - 0.5f && other.bottom <= bottom + 0.5f
}
