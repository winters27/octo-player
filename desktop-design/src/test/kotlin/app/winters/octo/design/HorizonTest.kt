package app.winters.octo.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.player.immersive.contrastRatio
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.CRC32
import kotlin.math.ceil
import kotlin.math.sqrt

// The sign-in page's scene and its form's parts: where the rim goes, the
// grain's own pattern and its size on screen, how well the words read on the
// light in every theme, and that a page at rest draws nothing.
class HorizonTest {
    // A phone's rim is 236 down, and comes up with a shorter screen so the
    // form still shows. Red when a small phone keeps the tall sky.
    @Test
    fun aPhonesRimStaysPutUntilTheScreenIsShort() {
        fun top(height: Int, form: Int = 500) = HorizonPlan(400.dp, height.dp).top(form.dp)
        assertEquals(236f, top(914).value, 0.01f)
        assertEquals(236f, top(800).value, 0.01f)
        assertEquals(236f, top(914, form = 2000).value, 0.01f)
        assertEquals(140f, top(640).value, 0.01f)
        assertEquals(112f, top(360).value, 0.01f)
    }

    // A computer's window has the web sign-in's measures: the rim 39% down
    // and up to 136 for a tall form (112 in a low window), the planet's curve,
    // the light a hair taller than the sky, and from 1800 by 1100 a larger
    // octopus. A banner over the sky pushes the least rim down and leaves the
    // octopus room.
    @Test
    fun aComputersWindowHasTheWebsMeasures() {
        fun plan(width: Int, height: Int, over: Int = 0) = HorizonPlan(width.dp, height.dp, window = true, over = over.dp)
        assertEquals(351f, plan(1440, 900).top(446.dp).value, 0.01f)
        assertEquals(250f, plan(1440, 900).top(650.dp).value, 0.01f)
        assertEquals(136f, plan(1280, 720).top(700.dp).value, 0.01f)
        assertEquals(112f, plan(960, 600).top(700.dp).value, 0.01f)
        assertEquals(188f, plan(1280, 720, over = 52).top(700.dp).value, 0.01f)
        assertEquals(1201f, plan(1440, 900).radius.value, 0.1f)
        assertEquals(994.5f, plan(960, 600).radius.value, 0.1f)
        assertEquals(2135f, plan(2560, 1440).radius.value, 0.1f)
        assertEquals(257.5f, plan(1440, 900).sky(250.dp).value, 0.01f)
        assertEquals(164f, plan(1440, 900).octopus(351.dp).value, 0.01f)
        assertEquals(204f, plan(2560, 1440).octopus(561.dp).value, 0.01f)
        assertTrue(plan(1280, 720, over = 52).octopus(188.dp) < plan(1280, 720).octopus(188.dp))
        assertEquals(416.dp, plan(1440, 900).form)
    }

    // A wide tablet's rim is 39% down, and rises until the closed form ends
    // inside the screen, never above 196 on one tall enough for that.
    @Test
    fun aWideTabletsRimRisesUntilTheFormFits() {
        fun top(height: Int, form: Int) = HorizonPlan(1280.dp, height.dp).top(form.dp).value
        assertEquals(351f, top(900, 500), 0.01f)
        assertEquals(300f, top(900, 600), 0.01f)
        assertEquals(196f, top(900, 800), 0.01f)
        assertEquals(200f, top(720, 520), 0.01f)
        assertEquals(112f, top(400, 520), 0.01f)
    }

    // Red when the pattern drifts from the one the design was drawn with.
    @Test
    fun theGrainIsTheDesignsOwn() {
        val grain = grainStrengths()
        assertArrayEquals(intArrayOf(170, 153, 34, 0, 0, 51, 68, 85, 153, 17, 85, 119, 51, 34, 85, 85), IntArray(16) { grain[it].toInt() and 0xFF })
        assertEquals(3523705076L, CRC32().apply { update(grain) }.value)
    }

    private object Plain : Painter() {
        override val intrinsicSize = Size.Unspecified
        override fun DrawScope.onDraw() = Unit
    }

    private class Page(val scene: ImageComposeScene) {
        fun draw(): PixelMap = scene.render().toComposeImageBitmap().toPixelMap()

        // Draws until the grain, which is made aside, is in the picture.
        fun settled(): PixelMap {
            val end = System.nanoTime() + 10_000_000_000
            var map = draw()
            var seen = HorizonProbe.lightDrawn
            var calm = 0
            while (calm < 8 && System.nanoTime() < end) {
                Thread.sleep(25)
                Snapshot.sendApplyNotifications()
                map = draw()
                if (HorizonProbe.lightDrawn == seen) calm++ else calm = 0
                seen = HorizonProbe.lightDrawn
            }
            return map
        }
    }

    // The page as the phone and the desktop lay it out, its words left out
    // unless `words`.
    private fun page(
        theme: ThemeChoice,
        wide: Dp,
        high: Dp,
        density: Float,
        words: Boolean = false,
        busy: () -> Boolean = { false },
        still: Boolean = false,
        typed: () -> Float = { 0f },
        window: Boolean = false,
        act: (Page, HorizonState) -> Unit,
    ) {
        val state = HorizonState()
        val scene = ImageComposeScene((wide.value * density).toInt(), (high.value * density).toInt(), Density(density)) {
            ProvideOctoTheme(resolvePalette(theme, AccentChoice.Octo, null, false)) {
                val plan = HorizonPlan(wide, high, window)
                val light = remember { HazeState() }
                val measures = remember { HorizonMeasures() }
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalReduceMotion provides still) { HorizonScene(state, plan, Plain, "Octo", light, { 0 }, { 1f }, busy()) }
                    HorizonColumn(state, plan, measures, 0, 24, head = {
                        if (words) HorizonTitle("Welcome back", listOf("Sign in to your music server"), plan) else Box(Modifier.fillMaxWidth().height(70.dp))
                    }, form = {
                        JoinedPanel(light, Modifier.padding(top = 28.dp)) {
                            repeat(3) {
                                if (it > 0) JoinedDivider()
                                if (words) JoinedRow(Plain, "Username", lit = false) { BasicText("${typed()}") } else Box(Modifier.fillMaxWidth().height(64.dp))
                            }
                        }
                    }, groups = {})
                }
            }
        }
        try {
            act(Page(scene), state)
        } finally {
            scene.close()
        }
    }

    // How alike the picture's specks and the grain are, laid pixel on pixel
    // from the light's own corner: each less the mean of its neighbors.
    private fun likeness(map: PixelMap, originY: Int, left: Int, top: Int, side: Int): Double {
        val grain = grainStrengths()
        fun speck(x: Int, y: Int) = (grain[Math.floorMod(y - originY, GRAIN_SIDE) * GRAIN_SIDE + Math.floorMod(x, GRAIN_SIDE)].toInt() and 0xFF).toDouble()
        fun lit(x: Int, y: Int) = map[x, y].let { (it.red + it.green + it.blue).toDouble() }
        fun sharp(at: (Int, Int) -> Double, x: Int, y: Int) = at(x, y) - (at(x - 1, y) + at(x + 1, y) + at(x, y - 1) + at(x, y + 1)) / 4
        var ab = 0.0
        var aa = 0.0
        var bb = 0.0
        for (y in top until top + side) for (x in left until left + side) {
            val a = sharp(::lit, x, y)
            val b = sharp(::speck, x, y)
            ab += a * b
            aa += a * a
            bb += b * b
        }
        return ab / sqrt(aa * bb)
    }

    // At every density the light's specks are the grain's, one screen pixel
    // each. Red when the square is stretched or smoothed.
    @Test
    fun aSpeckIsOneScreenPixelAtEveryDensity() {
        for (density in listOf(1f, 1.25f, 1.5f, 2f, 2.75f, 3f)) {
            page(ThemeChoice.Octo, 400.dp, 800.dp, density) { page, state ->
                val map = page.settled()
                val over = ceil(280 * density).toInt()
                val middle = (200 * density).toInt()
                val alike = likeness(map, state.top - over, middle - 40, state.top - (70 * density).toInt(), 60)
                assertTrue("at $density the specks match $alike", alike > 0.6)
            }
        }
    }

    // The page's words on the light as drawn, in every theme, on a phone, a
    // tablet and a computer's window: the worst pixel behind the title, its line, and the
    // fields, against the ink each is drawn in. The panel is smooth: no grain
    // shows through it.
    @Test
    fun theWordsReadOnTheLightInEveryTheme() {
        for (theme in ThemeChoice.entries) {
            for ((wide, high, window) in listOf(Triple(400.dp, 800.dp, false), Triple(1280.dp, 800.dp, false), Triple(1280.dp, 800.dp, true))) {
                page(theme, wide, high, 1f, window = window) { page, state ->
                    val map = page.settled()
                    val palette = resolvePalette(theme, AccentChoice.Octo, null, false)
                    val plan = HorizonPlan(wide, high, window)
                    val middle = wide.value.toInt() / 2
                    val titleTop = state.top + plan.title.value.toInt()
                    fun worst(ink: Int, rows: IntRange, reach: Int): Double =
                        rows.minOf { y -> (middle - reach..middle + reach step 3).minOf { x -> contrastRatio(ink, map[x, y].toArgb()) } }
                    val where = "$theme at ${wide.value.toInt()}${if (window) " window" else ""}"
                    val panel = titleTop + 70 + 28
                    val least = listOf(
                        "title" to worst(palette.text, titleTop..titleTop + 42, 130),
                        "line" to worst(palette.secondary, titleTop + 46..titleTop + 69, 150),
                        "label" to worst(palette.muted, panel + 8..panel + 184, 150),
                        "value" to worst(palette.text, panel + 8..panel + 184, 150),
                    )
                    println("$where: " + least.joinToString { "${it.first} %.2f".format(it.second) })
                    for ((name, ratio) in least) assertTrue("$where: the $name reads at $ratio", ratio >= 4.5)
                    val rough = (panel + 10..panel + 50).maxOf { y -> (middle - 100..middle + 100).maxOf { x -> kotlin.math.abs(map[x, y].green - map[x + 1, y].green) } }
                    assertTrue("$where: the panel is smooth, $rough", rough <= 3f / 255f)
                }
            }
        }
    }

    @Test
    fun theWideButtonsWordsReadOnIt() {
        for (look in listOf(NightButton, DawnButton)) {
            for (fill in listOf(look.fill, look.foot)) assertTrue(contrastRatio(look.ink.toArgb(), fill.toArgb()) >= 4.5)
        }
    }

    // A page at rest, and one being typed in, never draws its light again;
    // while a sign-in runs only the streak is drawn, and with motion reduced
    // it holds still.
    @Test
    fun nothingDrawsTheLightAgainAtRestWhileTypingOrWhileBusy() {
        var busy by mutableStateOf(false)
        var typed by mutableFloatStateOf(0f)
        page(ThemeChoice.Octo, 400.dp, 800.dp, 1f, words = true, busy = { busy }, typed = { typed }) { page, _ ->
            page.settled()
            val drawn = HorizonProbe.lightDrawn
            var time = 0L
            fun frames(count: Int) = repeat(count) {
                time += 16_000_000
                Snapshot.sendApplyNotifications()
                page.scene.render(time)
            }
            frames(5)
            typed = 1f
            frames(5)
            assertTrue("nothing is asked for at rest", !page.scene.hasInvalidations())
            busy = true
            frames(40)
            assertEquals(drawn, HorizonProbe.lightDrawn)
            busy = false
            frames(60)
            assertTrue("the streak ends", !page.scene.hasInvalidations())
            assertEquals(drawn, HorizonProbe.lightDrawn)
        }
    }

    @Test
    fun withMotionReducedTheRimHoldsStill() {
        page(ThemeChoice.Octo, 400.dp, 800.dp, 1f, busy = { true }, still = true) { page, _ ->
            page.settled()
            repeat(60) { page.scene.render(it * 16_000_000L) }
            assertTrue("a steady rim asks for no frames", !page.scene.hasInvalidations())
        }
    }
}
