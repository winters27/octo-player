package app.winters.octo.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.connect.ConnectOffer
import app.winters.octo.design.DesktopType
import app.winters.octo.design.FloatingGlaze
import app.winters.octo.design.FrameSize
import app.winters.octo.design.GlassField
import app.winters.octo.design.GlazeGroup
import app.winters.octo.design.GlazeSegments
import app.winters.octo.design.IconSize
import app.winters.octo.design.IslandFilm
import app.winters.octo.design.IslandFrost
import app.winters.octo.design.IslandSaturation
import app.winters.octo.design.MenuShape
import app.winters.octo.design.NowPlayingBars
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.design.Scrubber
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.a11y.name
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.system.SkikoInternals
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
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities

class ShadowLayerIsolationTest {
    @get:Rule val folder = TemporaryFolder()

    private val darkPalette = resolvePalette(ThemeChoice.Octo, AccentChoice.Coral, null, true)

    private fun skiaLiveCount(): Int {
        val live = requireNotNull(SkikoInternals.real.live) { "SkikoInternals.real.live unavailable" }
        val text = live(500_000_000L, 2_000_000)
        return text.removePrefix(">").toInt()
    }

    private fun stabilizeGc() {
        repeat(3) {
            System.gc()
            Thread.sleep(40)
        }
    }

    private fun ImageComposeScene.renderFrame(nanos: Long) {
        Snapshot.sendApplyNotifications()
        render(nanos).close()
    }

    @Test
    fun realPlayerBarPlaybackTicksKeepSkiaManagedFlatOnHome() {
        val clockMs = AtomicLong(10_000L)
        val player = SilentPlayer(clock = clockMs::get)
        A11yScene(
            folder.newFolder(),
            width = 1280,
            height = 720,
            look = { it.copy(appearance = it.appearance.copy(ambientGlow = false, animatedArt = "off")) },
            player = player,
        ).use { scene ->
            scene.onUi {
                val songs = scene.app.library!!.index!!.songs
                scene.app.play(songs, 0)
            }
            scene.settle(600).close()
            stabilizeGc()

            val before = skiaLiveCount()
            // Drive ~25 real rememberPosition (200 ms) playback ticks without calling System.gc().
            // Un-layered FloatingGlaze allocates ~60 Skia Managed objects per tick (~1,500+ total).
            repeat(25) {
                clockMs.addAndGet(210L)
                Thread.sleep(215L)
                scene.frameAt(System.nanoTime()).close()
            }
            val after = skiaLiveCount()
            val delta = after - before
            assertTrue(
                "25 playback ticks on real Home + PlayerBar must not churn Skia shadow objects (before=$before, after=$after, delta=$delta)",
                delta < 400,
            )
        }
    }

    @Test
    fun floatingGlazeAndScrubber200TicksKeepOuterLayerCleanAndSkiaFlat() {
        val fraction = mutableFloatStateOf(0.1f)
        val backdrop = HazeState()
        val innerRowDraws = AtomicInteger(0)
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(640, 200, Density(1f)) {
                ProvideOctoTheme(darkPalette) {
                    ProvideWindowLook(reduceMotion = true) {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().hazeSource(backdrop).background(Color(0xFF141416)))
                            FloatingGlaze(
                                backdrop,
                                Modifier
                                    .align(Alignment.Center)
                                    .width(480.dp)
                                    .height(FrameSize.Player)
                                    .graphicsLayer(),
                                shape = MenuShape,
                                film = IslandFilm,
                                frost = IslandFrost,
                                saturation = IslandSaturation,
                                halo = true,
                                seesAll = true,
                            ) {
                                Row(
                                    Modifier
                                        .fillMaxSize()
                                        .graphicsLayer()
                                        .drawBehind { innerRowDraws.incrementAndGet() }
                                        .padding(horizontal = Space.L),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Scrubber(
                                        fraction = { fraction.floatValue },
                                        onSeek = {},
                                        modifier = Modifier.weight(1f).graphicsLayer(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            try {
                // Warm up initial recording.
                repeat(4) { i -> scene.renderFrame((i + 1) * 16_000_000L) }
                stabilizeGc()
                val drawsBefore = innerRowDraws.get()
                val liveBefore = skiaLiveCount()

                // 200 continuous scrubber ticks without GC.
                for (step in 1..200) {
                    fraction.floatValue = (step % 100) / 100f
                    scene.renderFrame((step + 10L) * 200_000_000L)
                }

                val drawsAfter = innerRowDraws.get()
                val liveAfter = skiaLiveCount()
                val delta = liveAfter - liveBefore
                assertEquals(
                    "Scrubber graphicsLayer ticks must not redraw enclosing PlayerBar Row",
                    drawsBefore,
                    drawsAfter,
                )
                assertTrue(
                    "200 scrubber ticks inside layered FloatingGlaze must not churn Skia Managed objects (before=$liveBefore, after=$liveAfter, delta=$delta)",
                    delta < 200,
                )
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun floatingGlazeGraphicsLayerPreservesUnclippedDropShadowsAndLiveHazeBackdrop() {
        val backdrop = HazeState()
        val bgColor = mutableStateOf(Color.White)
        val film = mutableStateOf(Color(0xFF1E1E22))

        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(400, 240, Density(1f)) {
                ProvideOctoTheme(darkPalette) {
                    ProvideWindowLook(reduceMotion = true) {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().hazeSource(backdrop).background(bgColor.value))
                            FloatingGlaze(
                                backdrop,
                                Modifier
                                    .align(Alignment.Center)
                                    .width(200.dp)
                                    .height(80.dp)
                                    .graphicsLayer(),
                                shape = MenuShape,
                                film = film.value,
                                frost = IslandFrost,
                                saturation = IslandSaturation,
                                halo = true,
                                seesAll = true,
                            ) {}
                        }
                    }
                }
            }
            try {
                // (1) Unclipped outer drop shadow check on white background:
                // FloatingGlaze spans y = 80..160, x = 100..300. Pixel (200, 170) is 10 px BELOW the box.
                scene.render(16_000_000L).use { image ->
                    Bitmap.makeFromImage(image).use { bmp ->
                        val outsideColor = bmp.getColor(200, 170)
                        val r = (outsideColor shr 16) and 0xFF
                        val g = (outsideColor shr 8) and 0xFF
                        val b = outsideColor and 0xFF
                        assertTrue(
                            "Drop shadow 10 px below FloatingGlaze must remain unclipped on white (got rgb=$r,$g,$b)",
                            r < 245 && g < 245 && b < 245,
                        )
                    }
                }

                // (2) Live Haze backdrop check: flip hazeSource red -> blue without changing FloatingGlaze.
                film.value = Color.Transparent
                bgColor.value = Color(0xFFE02020)
                Snapshot.sendApplyNotifications()
                scene.render(32_000_000L).close()
                scene.render(48_000_000L).use { redImage ->
                    Bitmap.makeFromImage(redImage).use { bmp ->
                        val center = bmp.getColor(200, 120)
                        val r = (center shr 16) and 0xFF
                        val b = center and 0xFF
                        assertTrue("Frosted FloatingGlaze center should be red-dominant over red source (r=$r, b=$b)", r > b + 40)
                    }
                }

                bgColor.value = Color(0xFF2020E0)
                Snapshot.sendApplyNotifications()
                scene.render(64_000_000L).close()
                scene.render(80_000_000L).use { blueImage ->
                    Bitmap.makeFromImage(blueImage).use { bmp ->
                        val center = bmp.getColor(200, 120)
                        val r = (center shr 16) and 0xFF
                        val b = center and 0xFF
                        assertTrue("Frosted FloatingGlaze center must update live to blue-dominant when hazeSource mutates (r=$r, b=$b)", b > r + 40)
                    }
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun nowPlayingBarsAndGlazeControlsDoNotChurnPageShadows() {
        val pageDraws = AtomicInteger(0)
        val barsDraws = AtomicInteger(0)
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(600, 240, Density(1f)) {
                ProvideOctoTheme(darkPalette) {
                    ProvideWindowLook(reduceMotion = false) {
                        Column(
                            Modifier.fillMaxSize().graphicsLayer().drawBehind { pageDraws.incrementAndGet() }.padding(Space.L),
                            verticalArrangement = Arrangement.spacedBy(Space.M),
                        ) {
                            GlazeSegments(listOf("Queue", "Lyrics", "Info"), "Queue", { it }, {})
                            GlassField(value = "", onValueChange = {}, placeholder = "Filter")
                            GlazeGroup { Txt("Group", DesktopType.meta) }
                            Box(Modifier.size(IconSize.Inline).graphicsLayer().drawBehind { barsDraws.incrementAndGet() }) {
                                NowPlayingBars(playing = true, modifier = Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
            try {
                repeat(4) {
                    Thread.sleep(36L)
                    scene.renderFrame(System.nanoTime())
                }
                stabilizeGc()
                val pageDrawsBefore = pageDraws.get()
                val barsDrawsBefore = barsDraws.get()
                val before = skiaLiveCount()

                // Drive 40 real wall-clock 30 FPS NowPlayingBars ticks (~1.5 s) without GC.
                repeat(40) {
                    Thread.sleep(38L)
                    scene.renderFrame(System.nanoTime())
                }

                val pageDrawsAfter = pageDraws.get()
                val barsDrawsAfter = barsDraws.get()
                val after = skiaLiveCount()
                val delta = after - before
                assertTrue(
                    "NowPlayingBars must actively tick during the test (draws=${barsDrawsAfter - barsDrawsBefore})",
                    barsDrawsAfter - barsDrawsBefore >= 15,
                )
                assertEquals(
                    "NowPlayingBars ticks inside its graphicsLayer must not redraw the enclosing page layer",
                    pageDrawsBefore,
                    pageDrawsAfter,
                )
                assertTrue(
                    "40 real ticks of NowPlayingBars beside GlazeSegments/GlassField/GlazeGroup must not churn page shadows (before=$before, after=$after, delta=$delta)",
                    delta < 250,
                )
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun contextPanelBodyTicksDoNotRedrawPanelTabsShadows() {
        val tick = mutableFloatStateOf(0f)
        val headerDraws = AtomicInteger(0)
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(360, 480, Density(1f)) {
                ProvideOctoTheme(darkPalette) {
                    ProvideWindowLook(reduceMotion = true) {
                        Column(Modifier.fillMaxSize().graphicsLayer().padding(Space.M)) {
                            Box(Modifier.fillMaxWidth().drawBehind { headerDraws.incrementAndGet() }) {
                                PanelTabs(
                                    options = listOf("Queue", "Lyrics", "Info"),
                                    selected = "Lyrics",
                                    label = { it },
                                    onSelect = {},
                                )
                            }
                            Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer()) {
                                Canvas(Modifier.fillMaxSize()) {
                                    val x = size.width * tick.floatValue
                                    drawLine(Color.White, Offset(0f, 10f), Offset(x, 10f), strokeWidth = 2f)
                                }
                            }
                        }
                    }
                }
            }
            try {
                repeat(4) { i -> scene.renderFrame((i + 1) * 16_000_000L) }
                stabilizeGc()
                val drawsBefore = headerDraws.get()
                val liveBefore = skiaLiveCount()

                for (step in 1..120) {
                    tick.floatValue = (step % 100) / 100f
                    scene.renderFrame((step + 10L) * 16_000_000L)
                }

                val drawsAfter = headerDraws.get()
                val liveAfter = skiaLiveCount()
                val delta = liveAfter - liveBefore
                assertEquals("Ticking ContextPanel body must not redraw PanelTabs header", drawsBefore, drawsAfter)
                assertTrue(
                    "120 ContextPanel body ticks must not churn PanelTabs shadows (before=$liveBefore, after=$liveAfter, delta=$delta)",
                    delta < 200,
                )
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun remoteProgressStopsTickingWhenWindowIsHiddenAndIsolatesShadowLayer() {
        val windowShown = mutableStateOf(true)
        val phone = ConnectDevice(
            deviceId = "phone",
            name = "Pixel",
            platform = "android",
            playing = true,
            isActive = true,
            revision = 2,
            updatedAtServerMs = 1_000,
            positionMs = 42_000,
            current = ConnectNowPlaying(trackId = "s2", title = "Airbag", artist = "Radiohead", durationMs = 280_000),
            baseDeviceId = "phone-base",
        )
        val place = ConnectPlace(
            baseDeviceId = "phone-base",
            deviceId = "phone",
            name = "Pixel",
            platform = "android",
            live = true,
            playing = true,
            session = 3,
            playedAtServerMs = 1_000,
            positionMs = 42_000,
            positionAtServerMs = 1_000,
            current = phone.current,
            queueCount = 3,
        )
        val transport = object : ConnectTransport {
            override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
                val devices = listOf(ConnectDevice("desk", "Desktop", platform = "desktop", baseDeviceId = "desk-base"), phone)
                onEvent(ConnectEvent.Snapshot(ConnectDevices(1_000, "desk", "phone", 1, devices, selfBaseDeviceId = "desk-base", places = listOf(place))))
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

        A11yScene(
            folder.newFolder(),
            width = 1280,
            height = 720,
            look = { it.copy(appearance = it.appearance.copy(ambientGlow = false, animatedArt = "off")) },
            extensions = listOf("octoConnect:1", "octoConnect:2"),
            connectTransport = { transport },
            wrap = { content -> CompositionLocalProvider(LocalWindowShown provides windowShown.value) { content() } },
        ).use { scene ->
            scene.waitFor { scene.app.connect.offer.value is ConnectOffer.Playing }
            scene.onUi { scene.app.connect.control("phone") }
            scene.waitFor { scene.app.connect.remoteNow.value != null }
            scene.settle(500).close()

            // Hidden window: RemoteProgress must stop invalidating the scene.
            scene.onUi { windowShown.value = false }
            scene.settle(350).close()
            Thread.sleep(1_100L)
            var hiddenInvalidated = true
            SwingUtilities.invokeAndWait { hiddenInvalidated = scene.scene.hasInvalidations() }
            assertTrue("Hidden window with active remote playback must not keep invalidating frames", !hiddenInvalidated)

            // Restoring the window must seed from live remote.snapshot(), not snap back to stale 0:42.
            scene.onUi { windowShown.value = true }
            scene.frameAt(System.nanoTime()).close()
            scene.frameAt(System.nanoTime()).close()
            val shownTimes = scene.nodes(merged = true).map { it.name() }
            assertTrue(
                "Restored RemoteProgress must not snap back to stale 0:42 (seen=${shownTimes.filter { it.contains(":") }})",
                "0:42" !in shownTimes,
            )

            // Shown window: remote playback ticks must not churn FloatingGlaze shadows.
            scene.settle(300).close()
            stabilizeGc()
            val before = skiaLiveCount()
            repeat(15) {
                Thread.sleep(260L)
                scene.frameAt(System.nanoTime()).close()
            }
            val after = skiaLiveCount()
            val delta = after - before
            assertTrue(
                "15 RemoteProgress ticks inside PlayerBar must not churn Skia shadow objects (before=$before, after=$after, delta=$delta)",
                delta < 350,
            )
        }
    }

    @Test
    fun layerIsolationContractsHoldAcrossDesktopCallsites() {
        val desktopMain = File("src/main/kotlin/app/winters/octo/desktop")
        val designMain = File("../desktop-design/src/main/kotlin/app/winters/octo/design")

        val nowPlayingBar = File(desktopMain, "ui/NowPlayingBar.kt").readText()
        assertTrue("PlayerBar FloatingGlaze must use graphicsLayer()", nowPlayingBar.contains("FloatingGlaze(backdrop, modifier.graphicsLayer()"))
        assertTrue("PlayerBar inner Row must use graphicsLayer()", nowPlayingBar.contains("Row(Modifier.fillMaxSize().graphicsLayer()"))
        assertTrue("NowPlayingBar Scrubber must use graphicsLayer()", nowPlayingBar.contains("Modifier.weight(1f).graphicsLayer().onSizeChanged"))

        val shell = File(desktopMain, "ui/Shell.kt").readText()
        assertTrue("Shell AmbientGlow/hazeSource root must use graphicsLayer()", shell.contains("Box(Modifier.fillMaxSize().graphicsLayer().drawnUnless(covered)"))

        val sidePanels = File(desktopMain, "ui/SidePanels.kt").readText()
        assertTrue("ContextPanel body must use graphicsLayer()", sidePanels.contains("Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer())"))

        val songTable = File(desktopMain, "ui/SongTable.kt").readText()
        assertTrue("SongTable NowPlayingBars must use graphicsLayer()", songTable.contains("NowPlayingBars(sounding, Modifier.size(IconSize.Inline).graphicsLayer())"))

        val connectUi = File(desktopMain, "ui/ConnectUi.kt").readText()
        assertTrue("RemoteProgress must check LocalWindowShown", connectUi.contains("while (now.device.playing && !now.reconnecting && shown)"))

        val controls = File(designMain, "Controls.kt").readText()
        assertTrue("GlazeSegments must use graphicsLayer()", controls.contains("modifier = modifier.graphicsLayer().pointerHoverIcon"))
        assertTrue("ProgressRing must use graphicsLayer()", controls.contains("Canvas(modifier.size(size).graphicsLayer())"))
    }
}
