package app.winters.octo.design

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// The sign-in page's scene, the same on the phone and the desktop: a
// planet's edge with violet, blue and rose light behind it, fine grain in
// the light, and Octo's octopus standing on the rim against it. The planet
// and the sky are the theme's own page color, so words and fields sit on
// the color they were made for; only the light is Octo's own.

// Where the scene's pieces sit, in dp from the window's top.
object Horizon {
    // From this width the scene is drawn wide; under it, for a phone.
    val WideFrom = 700.dp

    // The form's widest column.
    val FormMax = 420.dp

    // The rim's top on a phone, and the least it goes to on a short screen.
    val CompactTop = 236.dp
    val LeastTop = 112.dp

    // The rim's top on a wide window: this share of its height at most, and
    // no higher up than this while the window is tall enough for it.
    const val WideShare = 0.39f
    val WideLeast = 196.dp

    // The planet's radius. On a window wider than the wide radius was drawn
    // for, it grows with the window, so the rim always reaches both sides.
    val CompactRadius = 750.dp
    val WideRadius = 1200.dp
    const val RadiusOfWidth = 5f / 6f

    // The octopus's width, its height as a share of it, and how far its feet
    // stand over the rim. On a short scene it keeps its share of the sky.
    val CompactOctopus = 138.dp
    val WideOctopus = 164.dp
    const val OctopusTall = 494f / 537f
    const val OctopusOfSky = 0.62f
    val OctopusFoot = 24.dp

    // How far under the rim the title starts.
    val CompactTitle = 36.dp
    val WideTitle = 42.dp
    val ShortTitle = 30.dp

    // A wide window under this height packs the form tighter.
    val ShortUnder = 780.dp

    // A computer's window, drawn as the web's sign-in is at its size: how far
    // up the rim may go for a tall form (further in a window under
    // `LowUnder`), the planet's radius as a start and a share of the width or
    // as that share alone, how high the light reaches as a share of the sky,
    // and the form's widest column, wide enough for Advanced's rows to keep
    // to one line in Linux's widest face.
    val WindowLeast = 136.dp
    val LowUnder = 640.dp
    val WindowRadius = 583.dp
    const val WindowRadiusOfWidth = 0.4286f
    const val WindowRadiusLeast = 0.834f
    const val WindowSky = 1.03f
    val WindowTitle = 40.dp
    val WindowForm = 416.dp

    // From this size everything in the sky and the title are a step larger.
    val RoomyWidth = 1800.dp
    val RoomyHeight = 1100.dp
    val RoomyOctopus = 204.dp
    val RoomyFoot = 31.dp
    val RoomyTitle = 48.dp
}

// How the scene is laid out on a screen of `width` by `height`, once the
// rim's top is known. `window` says it is a computer's window rather than a
// phone or a tablet. `over` is how much of its sky a banner covers: the
// octopus stands clear of it.
@Immutable
data class HorizonPlan(val width: Dp, val height: Dp, val window: Boolean = false, val over: Dp = 0.dp) {
    val compact: Boolean get() = width < Horizon.WideFrom
    val short: Boolean get() = !compact && height < Horizon.ShortUnder
    val roomy: Boolean get() = window && width >= Horizon.RoomyWidth && height >= Horizon.RoomyHeight
    val radius: Dp
        get() = when {
            compact -> Horizon.CompactRadius
            window -> maxOf(Horizon.WindowRadius + width * Horizon.WindowRadiusOfWidth, width * Horizon.WindowRadiusLeast)
            else -> maxOf(Horizon.WideRadius, width * Horizon.RadiusOfWidth)
        }
    val title: Dp
        get() = when {
            compact -> Horizon.CompactTitle
            short -> Horizon.ShortTitle
            roomy -> Horizon.RoomyTitle
            window -> Horizon.WindowTitle
            else -> Horizon.WideTitle
        }
    val form: Dp get() = if (window) Horizon.WindowForm else Horizon.FormMax
    val foot: Dp get() = if (roomy) Horizon.RoomyFoot else Horizon.OctopusFoot

    // The least the rim's top may be: full on a screen of 800, and higher up
    // on a shorter one, so a small phone, or one held sideways, still shows
    // the form under it.
    private fun least(most: Dp): Dp = (height * 0.6f - 244.dp).coerceIn(Horizon.LeastTop, most)

    private val wideLeast: Dp get() = if (!window) least(Horizon.WideLeast) else if (height < Horizon.LowUnder) Horizon.LeastTop else Horizon.WindowLeast

    // The rim's top, with a closed form that ends `form` under it. On a
    // phone the form never moves it; a wide screen lifts it until the form
    // ends inside it.
    fun top(form: Dp): Dp =
        if (compact) least(Horizon.CompactTop) else minOf(height * Horizon.WideShare, height - form).coerceAtLeast(wideLeast + over)

    fun octopus(top: Dp): Dp {
        val most = if (compact) Horizon.CompactOctopus else if (roomy) Horizon.RoomyOctopus else Horizon.WideOctopus
        return minOf(most, (top - over) * Horizon.OctopusOfSky)
    }

    // How high over the rim's top the middle light reaches.
    internal fun sky(top: Dp): Dp = if (window) (top * Horizon.WindowSky).coerceAtLeast(1.dp) else height * 0.40f
}

// One light behind the planet: an ellipse about a point under or over the
// rim's top, its colors from its middle out.
@Immutable
private class Light(val x: Float, val y: Float, val wide: Float, val tall: Float, val stops: List<Pair<Float, Color>>)

// The scene's colors for a kind of theme, and how strongly each layer of
// the light shows.
@Immutable
internal class HorizonLook(
    val violet: List<Color>,
    val blue: List<Color>,
    val rose: List<Color>,
    val inner: Color,
    // The specks: the light again in these colors through the grain, laid
    // over it by `speckBlend`.
    val speck: (Color) -> Color,
    val speckBlend: BlendMode,
    val smoothAlpha: Float,
    val speckAlpha: Float,
    val groundAlpha: Float,
    val innerAlpha: Float,
    val rim: Color,
    val cyan: Color,
    val magenta: Color,
    val bloom: Color,
    // A line over the rim that sets it off from a light sky.
    val shade: Color,
    val halo: Color,
    val octopus: ColorMatrix,
    val streak: Color,
)

// What a stylesheet's brightness() and saturate() do to a picture's colors.
private fun toned(brightness: Float, saturation: Float): ColorMatrix =
    ColorMatrix().apply {
        setToSaturation(saturation)
        for (row in 0..2) for (column in 0..2) this[row, column] = this[row, column] * brightness
    }

private fun brighter(by: Float): (Color) -> Color = { c ->
    Color((c.red * by).coerceAtMost(1f), (c.green * by).coerceAtMost(1f), (c.blue * by).coerceAtMost(1f), c.alpha)
}

internal val NightLook = HorizonLook(
    violet = listOf(Color(168, 140, 255).copy(alpha = 0.98f), Color(104, 70, 232).copy(alpha = 0.72f), Color(52, 40, 150).copy(alpha = 0.40f)),
    blue = listOf(Color(54, 150, 196).copy(alpha = 0.60f), Color(24, 78, 110).copy(alpha = 0.28f)),
    rose = listOf(Color(226, 110, 170).copy(alpha = 0.53f), Color(120, 46, 96).copy(alpha = 0.26f)),
    inner = Color(120, 88, 240).copy(alpha = 0.42f),
    speck = brighter(1.32f),
    speckBlend = BlendMode.Screen,
    smoothAlpha = 0.72f,
    speckAlpha = 0.86f,
    groundAlpha = 0.26f,
    innerAlpha = 0.50f,
    rim = Color.White,
    cyan = Color(0xFF7FE7FF).copy(alpha = 0.75f),
    magenta = Color(0xFFFF7AD9).copy(alpha = 0.75f),
    bloom = Color(190, 170, 255).copy(alpha = 0.50f),
    shade = Color.Transparent,
    halo = Color(200, 185, 255).copy(alpha = 0.42f),
    octopus = toned(0.34f, 1.15f),
    streak = Color.White,
)

internal val DawnLook = HorizonLook(
    violet = listOf(Color(138, 104, 250).copy(alpha = 0.92f), Color(156, 130, 250).copy(alpha = 0.66f), Color(186, 170, 250).copy(alpha = 0.34f)),
    blue = listOf(Color(88, 178, 232).copy(alpha = 0.66f), Color(146, 206, 238).copy(alpha = 0.34f)),
    rose = listOf(Color(244, 120, 178).copy(alpha = 0.60f), Color(248, 168, 202).copy(alpha = 0.32f)),
    inner = Color(138, 104, 250).copy(alpha = 0.26f),
    speck = { c -> Color(c.red * 0.52f, c.green * 0.46f, c.blue * 0.80f, c.alpha) },
    speckBlend = BlendMode.SrcOver,
    smoothAlpha = 0.80f,
    speckAlpha = 0.34f,
    groundAlpha = 0.30f,
    innerAlpha = 0.60f,
    rim = Color.White,
    cyan = Color(0xFF58C8EC).copy(alpha = 0.60f),
    magenta = Color(0xFFF27CC4).copy(alpha = 0.60f),
    bloom = Color(255, 255, 255).copy(alpha = 0.55f),
    shade = Color(92, 62, 190).copy(alpha = 0.42f),
    halo = Color(255, 250, 255).copy(alpha = 0.62f),
    octopus = toned(0.60f, 1.10f),
    streak = Color.White,
)

private fun fading(colors: List<Color>, vararg at: Float): List<Pair<Float, Color>> =
    colors.mapIndexed { i, c -> at[i] to c } + (1f to colors.last().copy(alpha = 0f))

// The three lights in pixels, about the rim's top at (`middle`, `rim`).
private fun lightsOf(look: HorizonLook, plan: HorizonPlan, sky: Dp, density: Density, middle: Float, rim: Float): List<Light> = with(density) {
    val width = plan.width.toPx()
    val high = sky.toPx()
    if (plan.compact) {
        val aside = rim + 20.dp.toPx()
        listOf(
            Light(middle + width / 2f, aside, 260.dp.toPx(), 300.dp.toPx(), fading(look.rose.take(1), 0f)),
            Light(middle - width / 2f, aside, 260.dp.toPx(), 300.dp.toPx(), fading(look.blue.take(1), 0f)),
            Light(middle, rim, 330.dp.toPx(), 250.dp.toPx(), fading(look.violet, 0f, 0.34f, 0.64f)),
        )
    } else {
        val aside = rim + high * 0.1f
        listOf(
            Light(middle + width * 0.28f, aside, width * 0.38f, high * 1.1f, fading(look.rose, 0f, 0.55f)),
            Light(middle - width * 0.28f, aside, width * 0.38f, high * 1.1f, fading(look.blue, 0f, 0.55f)),
            Light(middle, rim, width * 0.46f, high, fading(look.violet, 0f, 0.30f, 0.60f)),
        )
    }
}

// How far over the rim's top the light reaches, and how far under it the
// planet's edge and its inner glow do.
private fun above(plan: HorizonPlan, sky: Dp): Dp = if (plan.compact) 280.dp else sky
private fun below(plan: HorizonPlan): Dp = maxOf(plan.radius - Dp(sqrt((plan.radius.value * plan.radius.value - plan.width.value * plan.width.value / 4f).coerceAtLeast(0f))) + 34.dp, 160.dp)

private fun DrawScope.shine(lights: List<Light>, tone: (Color) -> Color = { it }) {
    for (light in lights) {
        withTransform({
            translate(light.x, light.y)
            scale(light.wide, light.tall, Offset.Zero)
        }) {
            val stops = light.stops.map { (at, color) -> at to tone(color) }.toTypedArray()
            drawRect(Brush.radialGradient(*stops, center = Offset.Zero, radius = 1f), Offset(-1f, -1f), Size(2f, 2f))
        }
    }
}

private inline fun DrawScope.layer(alpha: Float, blend: BlendMode = BlendMode.SrcOver, draw: () -> Unit) {
    val paint = Paint().apply {
        this.alpha = alpha
        blendMode = blend
    }
    drawIntoCanvas { it.saveLayer(Rect(Offset.Zero, size), paint) }
    draw()
    drawIntoCanvas { it.restore() }
}

// The light as it is drawn: smooth, then again through the grain, so each
// speck is a brighter bit of the light it lies in, then the ground's own
// color through the grain moved along, for the dark between them. With no
// grain yet the smooth light shows alone.
private fun DrawScope.lit(lights: List<Light>, look: HorizonLook, smooth: Float, ground: Color, grain: Brush?) {
    layer(smooth) { shine(lights) }
    if (grain == null) return
    layer(look.speckAlpha, look.speckBlend) {
        shine(lights, look.speck)
        drawRect(grain, blendMode = BlendMode.DstIn)
    }
    layer(look.groundAlpha) {
        drawRect(ground)
        translate(DarkX, DarkY) {
            drawRect(grain, Offset(-DarkX, -DarkY), size, blendMode = BlendMode.DstIn)
        }
    }
}

private const val DarkX = 131f
private const val DarkY = 77f

// The planet's edge, `lift` pixels down from where it is, as points across
// the width: straight pieces a few pixels long, which no screen can tell
// from the arc, and which keep their place on every graphics chip.
private class Limb(val middle: Float, val top: Float, val radius: Float, val width: Float) {
    fun y(x: Float): Float {
        val dx = x - middle
        return top + radius - sqrt((radius * radius - dx * dx).coerceAtLeast(0f))
    }

    private inline fun along(act: (Float) -> Unit) {
        var x = -Step
        while (x < width + Step) {
            act(x)
            x += Step
        }
        act(width + Step)
    }

    fun under(floor: Float): Path = Path().apply {
        moveTo(-Step, floor)
        along { lineTo(it, y(it)) }
        lineTo(width + Step, floor)
        close()
    }

    // The sliver between the edge raised by `over` and lowered by `under`.
    fun sliver(over: Float, under: Float): Path = Path().apply {
        moveTo(-Step, y(-Step) - over)
        along { lineTo(it, y(it) - over) }
        val back = ArrayList<Float>()
        along { back += it }
        for (x in back.asReversed()) lineTo(x, y(x) + under)
        close()
    }

    private companion object {
        const val Step = 6f
    }
}

// How strongly the rim shows at `x`: full in the middle, gone toward the
// sides, over an ellipse about its top.
private class RimReach(val limb: Limb, val wide: Float, val tall: Float, val full: Float, val half: Float?) {
    fun at(x: Float): Float {
        val t = hypot((x - limb.middle) / wide, (limb.y(x) - limb.top) / tall)
        return when {
            t <= full -> 1f
            half == null -> 1f - (t - full) / (1f - full)
            t <= half -> 1f - 0.5f * (t - full) / (half - full)
            else -> 0.5f - 0.5f * (t - half) / (1f - half)
        }.coerceIn(0f, 1f)
    }

    fun brush(color: Color, scale: Float = 1f): Brush {
        val stops = Array(RimStops + 1) { i ->
            val at = i / RimStops.toFloat()
            at to color.copy(alpha = color.alpha * at(at * limb.width) * scale)
        }
        return Brush.horizontalGradient(*stops, startX = 0f, endX = limb.width)
    }

    private companion object {
        const val RimStops = 40
    }
}

private fun reachOf(limb: Limb, plan: HorizonPlan, sky: Dp, density: Density): RimReach = with(density) {
    if (plan.compact) {
        RimReach(limb, 340.dp.toPx(), 200.dp.toPx(), 0.30f, null)
    } else {
        RimReach(limb, plan.width.toPx() * 0.52f, (if (plan.window) sky + 20.dp else sky).toPx(), 0.10f, 0.45f)
    }
}

// A soft band along the planet's edge, its color read at each depth under
// (or, negative, over) the edge and each place across.
private fun band(limb: Limb, depths: FloatArray, across: Float, color: (depth: Float, lean: Float, x: Float) -> Color): Vertices {
    val end = asin(((limb.width / 2f + across) / limb.radius).coerceAtMost(1f))
    val count = ceil(limb.radius * end * 2f / across).toInt().coerceAtLeast(2)
    val places = ArrayList<Offset>((count + 1) * depths.size)
    val colors = ArrayList<Color>((count + 1) * depths.size)
    for (i in 0..count) {
        val lean = -end + 2f * end * i / count
        for (depth in depths) {
            val reach = limb.radius - depth
            val x = limb.middle + reach * sin(lean)
            places += Offset(x, limb.top + limb.radius - reach * cos(lean))
            colors += color(depth, lean, x)
        }
    }
    val indices = ArrayList<Int>(count * (depths.size - 1) * 6)
    for (i in 0 until count) {
        for (d in 0 until depths.size - 1) {
            val a = i * depths.size + d
            val b = a + depths.size
            indices += a
            indices += b
            indices += a + 1
            indices += a + 1
            indices += b
            indices += b + 1
        }
    }
    return Vertices(VertexMode.Triangles, places, places, colors, indices)
}

// How much of a shadow's edge, blurred by `sigma`, shows `past` it.
private fun blurred(past: Float, sigma: Float): Float = 1f / (1f + exp(1.702f * past / sigma))

// The colored shoulders inside the rim and the bloom over it.
private class RimLight(val rose: Vertices, val blue: Vertices, val bloom: Vertices, val shade: Vertices?)

private fun rimLight(look: HorizonLook, limb: Limb, reach: RimReach, density: Density): RimLight = with(density) {
    val dp = 1.dp.toPx()
    val across = 10.dp.toPx()
    val inward = FloatArray(23) { (if (it < 12) it.toFloat() else 12f + (it - 11) * 2f) * dp }
    val outward = FloatArray(16) { -(it * 2.4f) * dp }
    fun shoulder(color: Color, side: Float) = band(limb, inward, across) { depth, lean, x ->
        val thick = (14f * side * sin(lean) + 5f * cos(lean) - 1f) * dp
        val covers = blurred(depth - thick, 3.5f * dp)
        color.copy(alpha = color.alpha * covers * reach.at(x))
    }
    RimLight(
        rose = shoulder(look.magenta, 1f),
        blue = shoulder(look.cyan, -1f),
        bloom = band(limb, outward, across) { depth, _, x -> look.bloom.copy(alpha = look.bloom.alpha * 2f * blurred(-depth, 9f * dp) * 0.5f * reach.at(x)) },
        shade = if (look.shade.alpha == 0f) null else band(limb, outward, across) { depth, _, x ->
            val near = exp(depth / (3.2f * dp))
            look.shade.copy(alpha = look.shade.alpha * near * reach.at(x).coerceAtLeast(0.35f))
        },
    )
}

private val PlainPaint = Paint().apply { color = Color.White }

private fun DrawScope.vertices(vertices: Vertices) = drawIntoCanvas { it.drawVertices(vertices, BlendMode.Modulate, PlainPaint) }

// The scene's place on the page: the rim's top in pixels from the window's
// top, worked out by the form's layout from the height it takes.
@Stable
class HorizonState {
    var top by mutableIntStateOf(0)
        internal set
}

// Counts what the scene draws, for the tests that hold it still at rest.
// Nothing in the app reads it.
internal object HorizonProbe {
    @Volatile var lightDrawn = 0
}

// The scene, filling its window, under the form's scroll. `octopus` draws
// Octo's octopus in a box of its own shape (see Horizon.OctopusTall), named
// `octopusName`. The glaze over the scene frosts it through `haze`; the
// streak stays out of that, so nothing is frosted again while it runs.
// `scrolled` is how far the form's scroll has gone, in
// pixels, which the whole scene moves up by. `middle` is the column's middle
// across the window, for a window whose sides are not alike (a phone held
// sideways), or null for the window's own. `light` and `mark` are how far
// the light and the octopus have come in, from 0 to 1. While `busy` a
// streak runs along the rim.
@Composable
fun HorizonScene(
    state: HorizonState,
    plan: HorizonPlan,
    octopus: Painter,
    octopusName: String,
    haze: HazeState,
    scrolled: () -> Int,
    mark: () -> Float,
    busy: Boolean,
    modifier: Modifier = Modifier,
    middle: Dp? = null,
) {
    val density = LocalDensity.current
    val surfaces = LocalOctoSurfaces.current
    val look = if (surfaces.light) DawnLook else NightLook
    val ground = surfaces.page
    val grain by rememberGrain()
    val sky = if (plan.window) plan.sky(with(density) { state.top.toDp() }) else plan.sky(0.dp)
    val over = with(density) { ceil(above(plan, sky).toPx()) }
    val tall = with(density) { (above(plan, sky) + below(plan)).roundToPx() }
    val center = with(density) { (middle ?: (plan.width / 2)).toPx() }
    val still = motionScale().still
    val moves = Modifier.graphicsLayer { translationY = (state.top - scrolled()).toFloat() }
    Box(modifier.fillMaxSize().clipToBounds()) {
        Box(Modifier.fillMaxSize().hazeSource(haze).drawBehind { drawRect(ground) }) {
            Box(Modifier.fillMaxSize().then(moves)) {
                val wide = plan.octopus(with(density) { state.top.toDp() })
                val stands = wide * Horizon.OctopusTall
                val rise = with(density) { 14.dp.toPx() }
                HorizonLight(look, ground, plan, sky, wide, center, over, tall, grain, Modifier.graphicsLayer { alpha = mark().coerceIn(0f, 1f) })
                Image(
                    octopus,
                    contentDescription = octopusName,
                    colorFilter = remember(look) { ColorFilter.colorMatrix(look.octopus) },
                    modifier = Modifier
                        .size(wide, stands)
                        .graphicsLayer {
                            val p = mark()
                            alpha = (p / 0.6f).coerceIn(0f, 1f)
                            translationX = (center - wide.toPx() / 2f).roundToInt().toFloat()
                            translationY = -(stands + plan.foot).toPx().roundToInt() + if (still) 0f else (1f - p) * rise
                        },
                )
            }
        }
        Box(Modifier.fillMaxSize().then(moves)) { RimAtWork(look, plan, sky, center, over, tall, busy, still) }
    }
}

// The light, the planet and its rim, drawn once into a layer that is only
// moved after. The layer reaches `over` pixels over the rim's top.
@Composable
private fun BoxScope.HorizonLight(look: HorizonLook, ground: Color, plan: HorizonPlan, sky: Dp, octopus: Dp, middle: Float, over: Float, tall: Int, grain: ImageBitmap?, modifier: Modifier) {
    Spacer(
        Modifier
            .align(Alignment.TopStart)
            .wrapContentHeight(Alignment.Top, unbounded = true)
            .fillMaxWidth()
            .requiredHeight(with(LocalDensity.current) { tall.toDp() })
            .graphicsLayer { translationY = -over }
            .then(modifier)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val limb = Limb(middle, over, plan.radius.toPx(), size.width)
                val reach = reachOf(limb, plan, sky, this)
                val lights = lightsOf(look, plan, sky, this, middle, over)
                val glow = listOf(Light(middle, over, 640.dp.toPx(), 150.dp.toPx(), listOf(0f to look.inner, 1f to look.inner.copy(alpha = 0f))))
                val specks = grain?.let { ShaderBrush(ImageShader(it, TileMode.Repeated, TileMode.Repeated)) }
                val planet = limb.under(size.height)
                val line = limb.sliver(0f, 1.6.dp.toPx())
                val lineBrush = reach.brush(look.rim)
                val rim = rimLight(look, limb, reach, this)
                val half = octopus.toPx() / 2f
                val halo = Light(middle, over - plan.foot.toPx() - half * 1.02f, half * 1.62f, half * 1.52f, haloStops(look.halo))
                onDrawBehind {
                    HorizonProbe.lightDrawn++
                    drawRect(ground)
                    lit(lights, look, look.smoothAlpha, ground, specks)
                    shine(listOf(halo))
                    vertices(rim.bloom)
                    rim.shade?.let { vertices(it) }
                    drawPath(planet, ground)
                    clipPath(planet) { lit(glow, look, look.innerAlpha, ground, specks) }
                    vertices(rim.rose)
                    vertices(rim.blue)
                    drawPath(line, lineBrush)
                }
            },
    )
}

// The octopus's glow, as wide blurs fall off: slowly, then to nothing.
private fun haloStops(color: Color): List<Pair<Float, Color>> = List(9) { i ->
    val t = i / 8f
    val fall = (exp(-3.2f * t * t) - exp(-3.2f)) / (1f - exp(-3.2f))
    t to color.copy(alpha = color.alpha * fall)
}

// The rim while the form is at work: a bright streak that runs along it
// from left to right, over and over, and fades where it is once the work
// ends. With motion reduced the rim holds a steady brighter look instead.
// Nothing here is drawn while nothing runs.
@Composable
private fun BoxScope.RimAtWork(look: HorizonLook, plan: HorizonPlan, sky: Dp, middle: Float, over: Float, tall: Int, busy: Boolean, still: Boolean) {
    val shown by animateFloatAsState(if (busy) 1f else 0f, tween(if (busy) STREAK_IN_MS else STREAK_OUT_MS), label = "rim at work")
    if (!busy && shown == 0f) return
    val run: State<Float> = if (still) {
        remember { mutableFloatStateOf(0.5f) }
    } else {
        rememberInfiniteTransition(label = "streak").animateFloat(0f, 1f, infiniteRepeatable(tween(STREAK_MS, easing = LinearEasing), RepeatMode.Restart), label = "streak run")
    }
    Spacer(
        Modifier
            .align(Alignment.TopStart)
            .wrapContentHeight(Alignment.Top, unbounded = true)
            .fillMaxWidth()
            .requiredHeight(with(LocalDensity.current) { tall.toDp() })
            .graphicsLayer {
                translationY = -over
                alpha = shown
            }
            .drawWithCache {
                val limb = Limb(middle, over, plan.radius.toPx(), size.width)
                val reach = reachOf(limb, plan, sky, this)
                val line = limb.sliver(0.6.dp.toPx(), 2.2.dp.toPx())
                val from = maxOf(0f, middle - reach.wide * 0.92f)
                val to = minOf(size.width, middle + reach.wide * 0.92f)
                val half = (to - from) * 0.17f
                val soft = 18.dp.toPx()
                val steady = reach.brush(look.streak, 0.9f)
                onDrawBehind {
                    if (still) {
                        drawPath(line, steady)
                        return@onDrawBehind
                    }
                    val t = (run.value / STREAK_RUNS).coerceIn(0f, 1f)
                    val eased = t * t * (3f - 2f * t)
                    val x = from - half + (to - from + 2f * half) * eased
                    val strength = reach.at(x).coerceAtLeast(0.25f) * sin(t * Math.PI.toFloat()).coerceAtLeast(0f)
                    if (strength <= 0f) return@onDrawBehind
                    val lean = asin(((x - limb.middle) / limb.radius).coerceIn(-1f, 1f))
                    withTransform({
                        translate(x, limb.y(x))
                        rotate(Math.toDegrees(lean.toDouble()).toFloat(), Offset.Zero)
                        scale(half * 1.15f, soft, Offset.Zero)
                    }) {
                        val glow = look.bloom.copy(alpha = 0.95f * strength)
                        drawRect(Brush.radialGradient(0f to glow, 0.4f to glow.copy(alpha = glow.alpha * 0.42f), 1f to glow.copy(alpha = 0f), center = Offset.Zero, radius = 1f), Offset(-1f, -1f), Size(2f, 2f))
                    }
                    drawPath(
                        line,
                        Brush.horizontalGradient(
                            0f to look.streak.copy(alpha = 0f),
                            0.55f to look.streak.copy(alpha = 0.55f * strength),
                            0.80f to look.streak.copy(alpha = strength),
                            1f to look.streak.copy(alpha = 0f),
                            startX = x - half,
                            endX = x + half * 0.6f,
                        ),
                    )
                }
            },
    )
}

// A streak's whole turn, the share of it the streak is on its way, and how
// long its light takes to come and to go.
private const val STREAK_MS = 1_600
private const val STREAK_RUNS = 0.86f
private const val STREAK_IN_MS = 220
private const val STREAK_OUT_MS = 420

// The grain: a square of specks, each a pixel of its own strength, the same
// square on every app and every screen. It is laid pixel for pixel, never
// stretched, so a speck is one pixel at any density.
internal const val GRAIN_SIDE = 512

private const val GRAIN_SEED = -0x61c88647
private const val GRAIN_STEP = 0x6d2b79f5

// The square's strengths, row by row: noise about a third strong, rounded to
// sixteen steps, from a fixed seed.
internal fun grainStrengths(): ByteArray {
    var seed = GRAIN_SEED
    fun next(): Double {
        seed += GRAIN_STEP
        var t = (seed xor (seed ushr 15)) * (1 or seed)
        t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
        return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
    }
    return ByteArray(GRAIN_SIDE * GRAIN_SIDE) {
        val bell = sqrt(-2.0 * ln(next() + 1e-9)) * cos(6.28318 * next())
        val strength = (0.34 + 0.30 * bell).coerceIn(0.0, 1.0)
        Math.round(Math.round(strength * 15.0) / 15.0 * 255.0).toByte()
    }
}

// The one square, made off the main thread the first time a scene asks,
// shared while any scene shows and let go after.
private object Grain {
    private var kept: WeakReference<ImageBitmap>? = null

    val ready: ImageBitmap? @Synchronized get() = kept?.get()

    @Synchronized
    fun make(): ImageBitmap = kept?.get() ?: grainPicture(grainStrengths(), GRAIN_SIDE).also { kept = WeakReference(it) }
}

@Composable
private fun rememberGrain(): State<ImageBitmap?> = produceState(Grain.ready) {
    if (value == null) value = withContext(Dispatchers.Default) { Grain.make() }
}
