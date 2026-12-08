package app.winters.octo.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.swing.SwingUtilities

class DesignResourceLeakTest {
    private val mainRoot = File("src/main/kotlin/app/winters/octo/design")

    @Test
    fun lineSliderDoesNotAllocateMaskFilterInDrawBehindAndRendersAcrossFrames() {
        val source = File(mainRoot, "LineSlider.kt").readText()
        val drawBehindStart = source.indexOf(".drawBehind {")
        assertTrue("LineSlider.kt should contain drawBehind", drawBehindStart >= 0)
        val drawBehindBody = source.substring(drawBehindStart)
        assertFalse(
            "LineSlider.kt must not use Skia MaskFilter blur masks",
            source.contains("MaskFilter"),
        )
        assertFalse(
            "LineSlider.kt must not drop into skiaCanvas in drawBehind",
            drawBehindBody.contains("skiaCanvas"),
        )
        assertFalse(
            "LineSlider.kt must not remember a per-slider Skia Paint",
            source.contains("val glowPaint = remember"),
        )

        var fraction by mutableFloatStateOf(0.25f)
        val palette = resolvePalette(ThemeChoice.Daylight, AccentChoice.Coral, null, false)
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(240, 32, Density(1f)) {
                ProvideOctoTheme(palette) {
                    LineSlider(
                        fraction = { fraction },
                        onSeek = {},
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            try {
                for (step in 1..5) {
                    fraction = step * 0.15f
                    Snapshot.sendApplyNotifications()
                    scene.render(step * 16_000_000L).use { image ->
                        assertTrue(image.width == 240 && image.height == 32)
                    }
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun crispPainterReusesLayerPaintAndRendersMultiPathIconWithAlpha() {
        val source = File(mainRoot, "CrispIcons.kt").readText()
        val onDrawStart = source.indexOf("override fun DrawScope.onDraw()")
        assertTrue("CrispIcons.kt should contain CrispPainter.onDraw", onDrawStart >= 0)
        val onDrawEnd = source.indexOf("@Composable", onDrawStart)
        val onDrawBody = source.substring(onDrawStart, onDrawEnd)
        assertFalse(
            "CrispPainter.onDraw must not allocate Paint() per frame",
            onDrawBody.contains("Paint()"),
        )

        val vector = OctoIcons.Settings
        val recipe = IconRecipes.of(vector)!!
        val first = Path().apply {
            moveTo(2f, 2f)
            lineTo(14f, 2f)
            lineTo(14f, 14f)
            lineTo(2f, 14f)
            close()
        }
        val second = Path().apply {
            moveTo(5f, 5f)
            lineTo(16f, 5f)
            lineTo(16f, 16f)
            lineTo(5f, 16f)
            close()
        }
        val fits = IconFits { _, _ -> FittedIcon(listOf(first, second)) }
        runBlocking { fits.ask(vector, recipe, 18)?.join() }

        val palette = resolvePalette(ThemeChoice.Daylight, AccentChoice.Coral, null, false)
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(24, 24, Density(1f)) {
                ProvideOctoTheme(palette) {
                    val painter = CrispPainter(vector, ColorPainter(OctoColors.TextPrimary), fits)
                    Image(
                        painter = painter,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        alpha = 0.5f,
                    )
                }
            }
            try {
                for (step in 1..4) {
                    Snapshot.sendApplyNotifications()
                    scene.render(step * 16_000_000L).use { image ->
                        assertTrue(image.width == 24 && image.height == 24)
                    }
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun iconFitGuardRasterizeClosesSkiaObjectsAndProducesCoverage() {
        val source = File(mainRoot, "IconFitGuard.kt").readText()
        val rasterizeStart = source.indexOf("fun rasterize(")
        val rasterizeEnd = source.indexOf("class InkStats", rasterizeStart)
        val rasterizeBody = source.substring(rasterizeStart, rasterizeEnd)
        assertTrue(
            "IconFitGuard.rasterize must close each temporary Skia Path via .use",
            rasterizeBody.contains("toSkiaPath(1f).use"),
        )

        val icon = loadIcon("sym_settings")
        val outlines = outlinesOf(icon)
        repeat(8) {
            val pixels = rasterize(outlines, icon.viewportWidth, 24)
            assertTrue("expected non-empty coverage bytes", pixels.size == 24 * 24 && pixels.any { it != 0.toByte() })
        }
    }
}
