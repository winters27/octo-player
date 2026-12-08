package app.winters.octo.desktop

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.unit.Density
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.desktop.animated.lightnesses
import app.winters.octo.desktop.animated.softStill
import app.winters.octo.desktop.library.coverLoader
import app.winters.octo.desktop.player.wash.KeptWash
import app.winters.octo.desktop.player.wash.StillKey
import app.winters.octo.desktop.player.wash.WashRenderer
import app.winters.octo.desktop.sound.EqCurve
import app.winters.octo.desktop.system.taskbarIconColour
import app.winters.octo.desktop.system.taskbarIconPixels
import app.winters.octo.player.immersive.WashMotion
import app.winters.octo.player.immersive.WashSize
import app.winters.octo.sound.GraphicBands
import app.winters.octo.sound.SoundSettings
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities

class DesktopSkiaResourceTest {
    @get:Rule val folder = TemporaryFolder()

    private val mainRoot = File("src/main/kotlin/app/winters/octo/desktop")

    @Test
    fun eqCurveDoesNotAllocateMaskFilterInCurveAndRendersWhileLit() {
        val source = File(mainRoot, "sound/EqCurve.kt").readText()
        val curveStart = source.indexOf("private fun DrawScope.curve(")
        assertTrue("EqCurve.kt should contain DrawScope.curve", curveStart >= 0)
        val curveEnd = source.indexOf("private fun DrawScope.node(", curveStart)
        val curveBody = source.substring(curveStart, curveEnd)
        assertFalse(
            "EqCurve.curve() must not call MaskFilter.makeBlur per frame",
            curveBody.contains("MaskFilter.makeBlur"),
        )
        assertTrue(
            "EqCurve.curve() must clear glowPaint.maskFilter in finally",
            curveBody.contains("glowPaint.maskFilter = null"),
        )

        val palette = resolvePalette(ThemeChoice.Daylight, AccentChoice.Coral, null, false)
        val settings = SoundSettings(eqEnabled = true, graphicGains = List(GraphicBands.size) { 4f })
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(480, 280, Density(1f)) {
                ProvideOctoTheme(palette) {
                    EqCurve(
                        settings = settings,
                        selected = 0,
                        onSelect = {},
                        onPreview = {},
                        onSettle = {},
                    )
                }
            }
            try {
                for (step in 1..4) {
                    Snapshot.sendApplyNotifications()
                    scene.render(step * 16_000_000L).use { image ->
                        assertEquals(480, image.width)
                        assertEquals(280, image.height)
                    }
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun tallBackdropLightnessesAndSoftStillCloseSkiaTemporaries() {
        val source = File(mainRoot, "animated/TallBackdrop.kt").readText()
        val lightnessesStart = source.indexOf("internal fun lightnesses(")
        val lightnessesEnd = source.indexOf("fun TallBackdrop(", lightnessesStart)
        val lightnessesBody = source.substring(lightnessesStart, lightnessesEnd)
        assertTrue("lightnesses must wrap Bitmap in .use", lightnessesBody.contains("Bitmap().use"))

        val still = Surface.makeRasterN32Premul(32, 48).use { surface ->
            surface.canvas.clear(0xFF336699.toInt())
            surface.makeImageSnapshot()
        }
        try {
            val samples = lightnesses(still)
            assertEquals(32 * 48, samples.size)
            val soft = softStill(still, ComposeColor(0xFF101012), 0.75f)
            try {
                assertTrue(soft.small != null && soft.tiny != null)
            } finally {
                soft.small?.close()
                soft.tiny?.close()
            }
        } finally {
            still.close()
        }
    }

    @Test
    fun taskbarIconsDrawnClosesAllSkiaObjects() {
        val source = File(mainRoot, "system/TaskbarIcons.kt").readText()
        assertTrue("TaskbarIcons.drawn must wrap Surface in .use", source.contains("Surface.makeRaster(ImageInfo.makeN32Premul(size, size)).use"))
        assertTrue("TaskbarIcons.glyph must wrap toSkiaPath in .use", source.contains("toSkiaPath(scale).use"))

        for (stop in listOf(false, true)) {
            val pixels = taskbarIconPixels(24, taskbarIconColour(lightTaskbar = false), stop = stop)
            assertEquals(24 * 24 * 4 * 4, pixels.size)
            assertTrue("expected inked pixels for stop=$stop", pixels.any { it != 0.toByte() })
        }
    }

    @Test
    fun washRendererAndKeptWashCloseRuntimeEffectsAndNeverDoubleClosePicture() {
        val rendererSource = File(mainRoot, "player/wash/WashRenderer.kt").readText()
        assertTrue(
            "WashRenderer must close RuntimeEffect after creating RuntimeShaderBuilder",
            rendererSource.contains("RuntimeEffect.makeForShader(CompositeShader).use") &&
                rendererSource.contains("RuntimeEffect.makeForShader(FinalShader).use"),
        )
        val keptSource = File(mainRoot, "player/wash/KeptWash.kt").readText()
        assertTrue(
            "KeptWash.of must close picture on any Throwable",
            keptSource.contains("catch (t: Throwable)"),
        )

        val cover = Surface.makeRasterN32Premul(64, 64).use { surface ->
            surface.canvas.clear(0xFF884422.toInt())
            surface.makeImageSnapshot()
        }
        try {
            val motion = WashMotion().apply { repeat(3) { step(1f, 120f, 0.016f) } }
            WashRenderer(seeds = { 3.5f }).use { renderer ->
                renderer.setCovers(cover, cover)
                Surface.makeRasterN32Premul(64, 64).use { target ->
                    for (software in listOf(false, true)) {
                        assertTrue(renderer.draw(target.canvas, 64f, 64f, motion, 1f, 1f, 1f, still = true, software = software))
                        assertTrue(renderer.draw(target.canvas, 64f, 64f, motion, 1f, 1f, 1f, still = true, software = software))
                    }
                }
            }

            // Software KeptWash.of owns and closes picture; calling close() on KeptWash is idempotent.
            val recorder = PictureRecorder()
            val picture = try {
                recorder.beginRecording(Rect.makeWH(32f, 32f)).clear(0xFF223344.toInt())
                recorder.finishRecordingAsPicture()
            } finally {
                recorder.close()
            }
            val key = StillKey.of(cover, cover, 32f, 32f, motion, 1f, 1f, software = true)
            val kept = KeptWash.of(key, picture, 32f, 32f)
            assertTrue(kept.software)
            kept.close()
            kept.close()
            assertTrue(kept.closed)
        } finally {
            cover.close()
        }
    }

    @Test
    fun smoothCoverDecoderComputesSampledFlagBeforeClosingSourceImage() = runBlocking {
        val png = Surface.makeRasterN32Premul(120, 120).use { surface ->
            surface.canvas.clear(0xFF4488CC.toInt())
            surface.makeImageSnapshot().use { image ->
                image.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes }
            }
        }
        val loader = coverLoader(PlatformContext.INSTANCE, OkHttpClient(), folder.root)
        val shrunk = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(png).size(30, 30).scale(Scale.FILL).build())
        assertTrue(shrunk is SuccessResult)
        assertTrue((shrunk as SuccessResult).isSampled)

        val full = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(png).size(200, 200).scale(Scale.FILL).build())
        assertTrue(full is SuccessResult)
        assertFalse((full as SuccessResult).isSampled)
    }

    @Test
    fun skiaResourceClosuresExistInLoopArtLivePlayerPartsAndLiveRadioActions() {
        val loopArt = File(mainRoot, "animated/LoopArt.kt").readText()
        assertTrue("LoopFrames must close paint via LateClose on dispose", loopArt.contains("DisposableEffect(paint) { onDispose { LateClose.close(paint) } }"))
        val liveParts = File(mainRoot, "ui/LivePlayerParts.kt").readText()
        assertTrue("OnTitleCapitals must close Font via .use", liveParts.contains("Font(typeface, size).use"))
        val liveRadio = File(mainRoot, "LiveRadioActions.kt").readText()
        assertTrue("drawnStationPicture must close encoded Data via .use", liveRadio.contains("encodeToData(EncodedImageFormat.PNG)?.use"))
        val covers = File(mainRoot, "library/Covers.kt").readText()
        assertTrue("webPicture must close encoded Data via .use", covers.contains("encodeToData(EncodedImageFormat.PNG)?.use"))
    }

    @Test
    fun washRendererPlaceMatrixMatchesConcatChainAndAvoidsPerFrameChurn() {
        val rendererSource = File(mainRoot, "player/wash/WashRenderer.kt").readText()
        val drawLiveStart = rendererSource.indexOf("private fun drawLive(")
        val drawLiveEnd = rendererSource.indexOf("override fun close()", drawLiveStart)
        assertTrue("WashRenderer.kt should contain drawLive", drawLiveStart >= 0 && drawLiveEnd > drawLiveStart)
        val drawLiveBody = rendererSource.substring(drawLiveStart, drawLiveEnd)
        assertFalse("drawLive must not format uniform names per frame", drawLiveBody.contains("\"m\$i\"") || drawLiveBody.contains("\"o\$i\""))
        assertFalse("drawLive must not allocate intermediate Matrix33 via makeConcat", drawLiveBody.contains("makeConcat"))
        assertFalse("drawLive must reuse cached bounds Rect instead of calling Rect.makeWH per frame", drawLiveBody.contains("Rect.makeWH"))

        val drawStart = rendererSource.indexOf("fun draw(")
        val drawEnd = rendererSource.indexOf("private fun makeKept(", drawStart)
        val drawBody = rendererSource.substring(drawStart, drawEnd)
        assertTrue(
            "draw must skip StillKey.of on live frames when no still state is held",
            drawBody.contains("if (still || kept != null || lastStill != null || failedKey != null)"),
        )

        val cases = listOf(
            Triple(1920f, 1080f, 0f),
            Triple(1440f, 900f, 0.7853982f),
            Triple(800f, 600f, 1.5707964f),
            Triple(2560f, 1440f, -1.73f),
            Triple(512f, 512f, 4.91f),
        )
        val magnifies = listOf(1.0f, 1.75f, 2.2f)
        WashRenderer().use { renderer ->
            val reused = FloatArray(9)
            for ((width, height, turn) in cases) {
                for (magnify in magnifies) {
                    val expected = Matrix33.makeTranslate(width / 2f, height / 2f)
                        .makeConcat(Matrix33.makeScale(magnify * width / WashSize, magnify * height / WashSize))
                        .makeConcat(renderer.turned(turn))
                        .makeConcat(Matrix33.makeTranslate(-WashSize / 2f, -WashSize / 2f))
                        .mat
                    renderer.fillPlaceMatrix(width, height, magnify, turn, reused)
                    for (i in 0 until 9) {
                        assertEquals(
                            "mat[$i] mismatch for ${width}x$height magnify=$magnify turn=$turn",
                            expected[i],
                            reused[i],
                            1e-5f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun shellReleasesHiddenHazeSourcesAndBackdropsWhenCoveredByFullPlayer() {
        val shell = File(mainRoot, "ui/Shell.kt").readText()
        assertTrue(
            "Shell ambient chromeBackdrop hazeSource must detach while covered",
            shell.contains("if (covered) Modifier else Modifier.hazeSource(chromeBackdrop)"),
        )
        assertTrue(
            "Shell ambient backdrop hazeSource must detach while covered",
            shell.contains("if (covered) Modifier else Modifier.hazeSource(backdrop)"),
        )
        assertTrue(
            "SignedInFrame must receive null backdrops while covered",
            shell.contains("chromeBackdrop.takeUnless { covered }") && shell.contains("backdrop.takeUnless { covered }"),
        )
        assertTrue(
            "Page hazeSource must detach when backdrop is null",
            shell.contains("if (backdrop != null) Modifier.hazeSource(backdrop) else Modifier"),
        )
    }
}
