package app.winters.octo.player.immersive

import android.os.Build
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.annotation.RequiresApi
import app.winters.octo.ui.common.GpuPicture
import app.winters.octo.ui.common.GpuPictureMaker
import kotlin.math.ceil
import kotlin.math.max
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.ui.common.rememberSystemReduceMotion
import app.winters.octo.catalog.ArtworkRef
import app.winters.octo.catalog.SourceDao
import app.winters.octo.catalog.songDetails
import app.winters.octo.playback.NowPlaying
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.playback.isWebPicture
import app.winters.octo.playback.stationArtOf
import app.winters.octo.player.ArtworkPalette
import app.winters.octo.player.LiveBackgroundSupported
import app.winters.octo.player.MESH_FULL_FPS
import app.winters.octo.player.MeshBackground
import app.winters.octo.player.PlayerColors
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.ui.common.artworkRequest
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

// What the background needs beyond the player's colours: the song's
// tempo and its prepared cover. Both are only worked out while a
// background that uses them is showing.
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BackgroundViewModel @Inject constructor(
    playback: PlaybackConnection,
    settings: PlayerSettings,
    palette: ArtworkPalette,
    sources: SourceDao,
    artwork: WashArtwork,
    loopPosters: LoopPosters,
) : ViewModel() {
    // The song's beats a minute, from its files' tags or its server, when
    // any copy has one.
    val bpm: StateFlow<Int?> = playback.now
        .map { it.trackId }
        .distinctUntilChanged()
        .mapLatest { id -> id?.let { songDetails(sources.copies(it)).bpm } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // The song's cover made ready, following the artwork (not the song, so
    // an album plays through without a fade) and the adjustments; while a
    // tall loop plays full screen, its first frame instead (washSource).
    val cover: StateFlow<WashCover?> = combine(
        playback.now.map { it.artwork }.distinctUntilChanged(),
        loopPosters.shown,
        settings.prefs.map { it.background.tuning }.distinctUntilChanged(),
    ) { ref, poster, tuning -> washSource(ref, poster) to tuning }
        .distinctUntilChanged()
        .mapLatest { (source, tuning) -> runCatching { artwork.prepare(source, palette.colorsFor(source), tuning) }.getOrNull() }
        .filterNotNull()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

// The background mode actually drawn on this phone: the moving wash needs
// Android 13, so older phones show the still artwork in its place.
fun drawnMode(mode: BackgroundMode, sdk: Int): BackgroundMode =
    if (mode == BackgroundMode.Default && sdk < Build.VERSION_CODES.TIRAMISU) BackgroundMode.Artwork else mode

// The frame limit of the background while it moves: the live wash at the
// rate it draws at (`WashMaxFps`) and the classic mesh at its full rate, both
// while music plays (paused, the wash rests and the mesh slows almost to a
// stop). Null when it is still.
fun movingBackgroundFps(prefs: PlayerPrefs, sdk: Int, playing: Boolean): Int? = when {
    !prefs.liveBackground || !playing -> null
    drawnMode(prefs.background.mode, sdk) == BackgroundMode.Default -> WashMaxFps
    prefs.background.mode == BackgroundMode.Classic && sdk >= Build.VERSION_CODES.TIRAMISU -> MESH_FULL_FPS
    else -> null
}

// The full player's background, by the chosen mode. `dolly` is read only
// while drawing, for the way in and out.
@Composable
fun PlayerBackground(
    prefs: PlayerPrefs,
    colors: PlayerColors,
    now: NowPlaying,
    dolly: () -> Float,
    glass: WashGlass? = null,
    vm: BackgroundViewModel = hiltViewModel(),
) {
    val background = prefs.background
    // Dimmed over the base as far as the words need (`PlayerColors.show`).
    val show by animateFloatAsState(colors.show, tween(CoverFadeMs.toInt(), easing = EaseInOutCubicCurve), label = "background show")
    glass?.show = { show }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = show }) { DrawnBackground(prefs, colors, now, dolly, glass, vm) }
}

// The background itself, by the mode this phone draws.
@Composable
private fun DrawnBackground(prefs: PlayerPrefs, colors: PlayerColors, now: NowPlaying, dolly: () -> Float, glass: WashGlass?, vm: BackgroundViewModel) {
    val background = prefs.background
    when (drawnMode(background.mode, Build.VERSION.SDK_INT)) {
        BackgroundMode.Default -> {
            val cover by vm.cover.collectAsStateWithLifecycle()
            val bpm by vm.bpm.collectAsStateWithLifecycle()
            val still = !prefs.liveBackground || prefs.reduceMotion || rememberSystemReduceMotion()
            ImmersiveWash(cover, paceBpm(bpm, background.useBpm), background.speed / 100f, moving = !still, dolly = dolly, glass = glass, playing = now.isPlaying)
        }
        BackgroundMode.Artwork -> {
            val cover by vm.cover.collectAsStateWithLifecycle()
            StillArtwork(cover, dolly)
        }
        BackgroundMode.Colour -> ColourFill(colors, background)
        BackgroundMode.Classic -> {
            if (prefs.liveBackground && LiveBackgroundSupported) {
                MeshBackground(colors, now.isPlaying)
            } else {
                ClassicArtwork(now.artwork)
            }
        }
    }
}

// The prepared cover, blurred and still. Covers fade into each other the
// way the wash's do. Where the platform blurs, the blur is made once into a
// picture a quarter of the screen's size (`StillPictures`) and the screen
// draws that, rather than blurring the whole cover again on each of the
// window's frames; until it is in, the cover blurs as it is drawn.
@Composable
fun StillArtwork(cover: WashCover?, dolly: () -> Float) {
    val timing = remember { CoverFade() }
    val fadeMs = remember(cover) { if (cover == null) 0L else timing.start(SystemClock.uptimeMillis()) }
    val pictures = remember { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) StillPictures() else null }
    DisposableEffect(pictures) { onDispose { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) pictures?.close() } }
    var area by remember { mutableStateOf(IntSize.Zero) }
    Crossfade(cover, animationSpec = tween(fadeMs.toInt(), easing = EaseInOutCubicCurve), label = "still artwork", modifier = Modifier.onSizeChanged { area = it }) { shown ->
        if (shown != null) {
            val blurred = shown.stillBlurred
            val density = LocalDensity.current
            val picture = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurred == null && pictures != null) pictures.rememberPicture(shown.square, area, with(density) { StillBlur.toPx() }) else null
            // A little oversized, so the way in never shows an edge.
            val oversized = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = StillOverscan * dollyScale(dolly())
                    scaleX = scale
                    scaleY = scale
                }
            if (picture != null) {
                Image(picture.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, modifier = oversized)
            } else {
                Image(
                    (blurred ?: shown.square).asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = oversized.then(if (blurred == null) Modifier.blur(StillBlur, BlurredEdgeTreatment.Rectangle) else Modifier),
                )
            }
        }
    }
}

// Pure Kotlin book-keeping for still pictures: tracks requested keys,
// prevents duplicate in-flight renders across rapid ask/forget/ask cycles,
// releases displaced or late pictures, and handles close cleanly.
internal class StillPictureBook<K, P>(private val release: (P) -> Unit) {
    private val asked = HashSet<K>()
    private val inFlight = HashSet<K>()
    private val made = mutableStateMapOf<K, P>()
    private var closed = false

    operator fun get(key: K): P? = made[key]

    // Marks `key` as wanted and returns true only when a new render should
    // start (inserting into `inFlight` before the caller starts rendering so
    // a synchronous failure callback never leaves `key` stuck).
    fun ask(key: K): Boolean {
        asked.add(key)
        if (closed || key in made) return false
        return inFlight.add(key)
    }

    // Completes an in-flight render for `key`. Displaced, unwanted, or
    // post-close pictures are released immediately.
    fun finish(key: K, picture: P?) {
        inFlight.remove(key)
        if (picture == null) return
        if (!closed && key in asked) {
            made.put(key, picture)?.let(release)
        } else {
            release(picture)
        }
    }

    fun forget(key: K) {
        asked.remove(key)
        made.remove(key)?.let(release)
    }

    fun markClosed() {
        closed = true
    }

    fun clear() {
        closed = true
        val kept = made.values.toList()
        made.clear()
        asked.clear()
        inFlight.clear()
        kept.forEach(release)
    }
}

// The still covers' blurred pictures: each cover, cropped to the screen's
// shape as the screen crops it, drawn through the same blur at a quarter of
// the screen's size (the blur scaled down with it), once.
@RequiresApi(Build.VERSION_CODES.S)
private class StillPictures : AutoCloseable {
    private val maker = GpuPictureMaker()
    private val book = StillPictureBook<Pair<Bitmap, IntSize>, GpuPicture> { it.release() }

    @Composable
    fun rememberPicture(cover: Bitmap, area: IntSize, blurPx: Float): Bitmap? {
        if (area.width <= 0 || area.height <= 0) return null
        val key = cover to area
        DisposableEffect(key) {
            if (book.ask(key)) make(cover, area, blurPx, key)
            onDispose { book.forget(key) }
        }
        return book[key]?.bitmap
    }

    private fun make(cover: Bitmap, area: IntSize, blurPx: Float, key: Pair<Bitmap, IntSize>) {
        val width = ceil(area.width / StillScaleDown.toFloat()).toInt()
        val height = ceil(area.height / StillScaleDown.toFloat()).toInt()
        val node = RenderNode("still cover").apply {
            setPosition(0, 0, width, height)
            setClipToBounds(true)
            val radius = blurPx / StillScaleDown
            setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
            val canvas = beginRecording(width, height)
            // Cropped to fill, as the screen crops it.
            val scale = max(width.toFloat() / cover.width, height.toFloat() / cover.height)
            val shownWidth = width / scale
            val shownHeight = height / scale
            val left = (cover.width - shownWidth) / 2
            val top = (cover.height - shownHeight) / 2
            canvas.drawBitmap(
                cover,
                Rect(left.toInt(), top.toInt(), (left + shownWidth).toInt(), (top + shownHeight).toInt()),
                RectF(0f, 0f, width.toFloat(), height.toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            endRecording()
        }
        maker.make(width, height, record = { it.drawRenderNode(node) }) { picture ->
            node.discardDisplayList()
            book.finish(key, picture)
        }
    }

    override fun close() {
        book.markClosed()
        maker.close()
        book.clear()
    }
}

private const val StillScaleDown = 4

private const val StillOverscan = 1.12f
private val StillBlur = 80.dp

// A flat fill of the artwork's main colour, adjusted like the covers.
@Composable
private fun ColourFill(colors: PlayerColors, background: BackgroundPrefs) {
    val target = colors.dominant?.let { Color(prepareColor(it.toArgb(), background.tuning)) } ?: colors.base
    val fill by animateColorAsState(target, tween(CoverFadeMs.toInt(), easing = EaseInOutCubicCurve), label = "colour fill")
    Box(Modifier.fillMaxSize().background(fill))
}

// The song's own artwork, blurred into a wash of its colours: the classic
// background when it is not moving or the phone cannot draw the mesh. A
// live station washes in its song's artwork, else its logo.
@Composable
private fun ClassicArtwork(ref: String?) {
    val context = LocalPlatformContext.current
    val model = remember(ref) {
        ArtworkRef.decode(ref)?.let { artworkRequest(context, it) }
            ?: stationArtOf(ref)?.let { art ->
                art.pictures.firstOrNull()?.let { picture ->
                    ArtworkRef.decode(picture)?.let { artworkRequest(context, it) } ?: picture.takeIf(::isWebPicture)
                }
            }
    }
    if (model != null) {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().blur(80.dp).alpha(0.6f),
        )
    }
}
