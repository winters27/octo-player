package app.winters.octo.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.design.OctoType
import app.winters.octo.design.Spinner
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.lyrics.LyricLine
import app.winters.octo.lyrics.LyricWord
import app.winters.octo.lyrics.Lyrics
import app.winters.octo.lyrics.LyricsLook
import app.winters.octo.lyrics.LyricsLookSettings
import app.winters.octo.lyrics.LyricsStyle
import app.winters.octo.lyrics.LyricsTiming
import app.winters.octo.lyrics.endOf
import app.winters.octo.lyrics.heardAt
import app.winters.octo.lyrics.lineAt
import app.winters.octo.lyrics.lyricsClock
import app.winters.octo.lyrics.automaticOutputTiming
import app.winters.octo.lyrics.screenLeadMs
import app.winters.octo.lyrics.shownLines
import app.winters.octo.lyrics.totalOffset
import app.winters.octo.playback.NowPlaying
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.player.immersive.mutedInk
import app.winters.octo.sound.SoundEngine
import app.winters.octo.ui.common.LocalReduceMotion
import app.winters.octo.ui.common.rememberSteppedCycle
import app.winters.octo.ui.common.rememberSystemReduceMotion
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

// Sizes: the line being sung is bigger than the rest.
private const val SUNG_LINE_SP = 28f
private const val OTHER_LINE_SP = 20f

// How bright the words are: sung, still to sing, and lines not being sung.
private const val SUNG_ALPHA = 0.85f
private const val UNSUNG_ALPHA = 0.5f
private const val RESTING_ALPHA = 0.35f

// Backing vocals sit quieter than the lead.
private const val BACKING_SUNG_ALPHA = 0.55f
private const val BACKING_ALPHA = 0.3f
private const val BACKING_RESTING_ALPHA = 0.2f

// How long a scroll by hand keeps the lyrics from following the song.
private const val FOLLOW_PAUSE_MS = 3_000L

// A rounded bold face would be closer to the look; the default family in
// bold stands in until one is bundled.
private val LyricStyle = TextStyle(fontWeight = FontWeight.Bold, lineHeight = 1.2.em, letterSpacing = (-0.2).sp)

// How lines move as the song reaches them.
private fun <T> lineSpring() = spring<T>(dampingRatio = 0.7f, stiffness = 80f)

@Immutable
private data class LyricAlphas(
    val sung: Float,
    val unsung: Float,
    val resting: Float,
    val backingSung: Float,
    val backing: Float,
    val backingResting: Float,
    val translationRest: Float,
    val translationActive: Float,
    val dotRest: Float,
)

private val DarkSurfaceAlphas = LyricAlphas(
    sung = SUNG_ALPHA,
    unsung = UNSUNG_ALPHA,
    resting = RESTING_ALPHA,
    backingSung = BACKING_SUNG_ALPHA,
    backing = BACKING_ALPHA,
    backingResting = BACKING_RESTING_ALPHA,
    translationRest = 0.30f,
    translationActive = 0.60f,
    dotRest = 0.25f,
)

@Composable
private fun lyricAlphas(ink: Color): LyricAlphas {
    if (ink.luminance() >= 0.5f) return DarkSurfaceAlphas
    val minReadable = maxOf(0.74f, LocalTitleIconAlpha.current)
    return LyricAlphas(
        sung = if (minReadable > 0.78f) 1f else 0.94f,
        unsung = minReadable,
        resting = maxOf(0.54f, minReadable * 0.72f),
        backingSung = maxOf(0.78f, minReadable * 0.95f),
        backing = maxOf(0.62f, minReadable * 0.88f),
        backingResting = maxOf(0.48f, minReadable * 0.68f),
        translationRest = maxOf(0.50f, minReadable * 0.70f),
        translationActive = maxOf(0.76f, minReadable),
        dotRest = maxOf(0.48f, minReadable * 0.68f),
    )
}

@Composable
private fun quietColor(): Color {
    val ink = LocalContentColor.current
    return if (ink.luminance() < 0.5f) ink.copy(alpha = maxOf(0.84f, LocalTitleIconAlpha.current)) else mutedInk
}

// Each song's lyrics timing and the output's, whether the screen stays on
// for lyrics, how they look, and the player's clock for the flowing style.
@HiltViewModel
class LyricsTimingViewModel @Inject constructor(
    private val timing: LyricsTiming,
    lookSettings: LyricsLookSettings,
    player: PlayerSettings,
    private val playback: PlaybackConnection,
    sound: SoundEngine,
) : ViewModel() {
    val keepScreenOn: StateFlow<Boolean> = timing.keepScreenOn.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    // The timing kept for the output playing now, or its automatic one; it
    // follows the output as earbuds or a cable come and go.
    val outputOffset: StateFlow<Long> = timing.outputOffsetFor(sound.output)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), automaticOutputTiming(sound.output.value.key))

    // Null until read, so the chosen style shows from the first frame.
    val look: StateFlow<LyricsLook?> = lookSettings.look.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val reduceMotion: StateFlow<Boolean> = player.prefs
        .map { it.reduceMotion }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val timeEvents: Flow<Int> = playback.timeEvents

    fun speed(): Float = playback.speed()

    // Read afresh by every frame, so a change in the lyrics menu moves the
    // words while they play.
    fun offsetFor(trackId: String): Flow<Long> = timing.offsetFor(trackId)
}

// The lyrics, filling the player in lyrics mode. Synced lyrics follow the
// song in the chosen style: flowing, or the classic view with the line
// being sung in the middle; a tap on a line plays from there. Plain lyrics
// are text to scroll. Where they came from, their timing, and other lyrics
// to choose are in the lyrics menu on the small player below. The flowing
// lyrics reach `edgeBleed` past the sides, to the screen's own margins.
@Composable
fun LyricsPane(
    state: LyricsState,
    now: NowPlaying,
    positionMs: () -> Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    edgeBleed: Dp = 0.dp,
    timing: LyricsTimingViewModel = hiltViewModel(),
) {
    // The screen stays on while the words are there to read, unless that
    // is switched off in Settings.
    val keepOn by timing.keepScreenOn.collectAsStateWithLifecycle()
    if (keepOn && state is LyricsState.Found) KeepScreenOn()

    // The output's timing on top of the screen's own lead, which starts
    // every output a couple of frames early so the words are on the glass
    // when the song gets there.
    val kept by timing.outputOffset.collectAsStateWithLifecycle()
    val view = LocalView.current
    val screenLead = remember(view) { screenLeadMs(view.display?.refreshRate ?: 60f) }
    val outputOffset = kept + screenLead

    val calm = LocalReduceMotion.current ||
        timing.reduceMotion.collectAsStateWithLifecycle().value ||
        rememberSystemReduceMotion()
    val seekSync = LocalSeekSync.current
    val strings = LocalOctoStrings.current
    Crossfade(
        targetState = state,
        animationSpec = if (calm) snap() else tween(300),
        modifier = modifier,
        label = "lyrics",
    ) { shown ->
        when (shown) {
            is LyricsState.Found -> {
                val lyrics = shown.lyrics
                val offset by remember(shown.trackId) { timing.offsetFor(shown.trackId) }.collectAsStateWithLifecycle(0L)
                val look by timing.look.collectAsStateWithLifecycle()
                val flowing = lyrics.synced && !lyrics.instrumental && look?.style == LyricsStyle.Flowing
                Box(Modifier.fillMaxSize().bleed(if (flowing) edgeBleed else 0.dp).fadedEdges()) {
                    val chosen = look
                    val flowingKey = remember { Any() }
                    when {
                        lyrics.instrumental -> Quiet(strings["lyrics.instrumental"])
                        // The style is not known yet: nothing, for a moment.
                        lyrics.synced && chosen == null -> Unit
                        lyrics.synced && chosen != null && flowing -> FlowingLyrics(
                            lyrics,
                            now,
                            positionMs,
                            timing::speed,
                            timing.timeEvents,
                            offset,
                            outputOffset,
                            chosen,
                            calm,
                            onSeek = { playerMs ->
                                seekSync?.announce(now.entryId ?: now.trackId, playerMs, source = flowingKey)
                                onSeek(playerMs)
                            },
                            // Dark on a pale background, white otherwise.
                            textColor = LocalContentColor.current,
                            seekSource = flowingKey,
                        )
                        lyrics.synced -> SyncedLyrics(
                            lyrics,
                            now,
                            positionMs,
                            onSeek,
                            totalOffset(offset, outputOffset),
                            timeEvents = timing.timeEvents,
                            calm = calm,
                        )
                        else -> PlainLyrics(lyrics)
                    }
                }
            }
            LyricsState.None -> Quiet(strings["lyrics.none"])
            // Not "no lyrics": the lookup could not finish. It is tried again
            // on its own when the network comes back, or here with a tap.
            is LyricsState.Failed -> {
                val retry: LyricsRetryViewModel = hiltViewModel()
                Quiet(strings["lyrics.failed_retry"], onTap = { retry.retry(shown.trackId) })
            }
            LyricsState.HiddenForSong -> Quiet(strings["lyrics.hidden_for_song"])
            LyricsState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!calm) Spinner(size = 24.dp, color = LocalContentColor.current.copy(alpha = 0.72f))
                    Text(strings["lyrics.loading"], style = OctoType.body, color = quietColor(), textAlign = TextAlign.Center)
                }
            }
            LyricsState.Hidden -> Box(Modifier.fillMaxSize())
        }
    }
}

// Holds the screen on for as long as this is shown.
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun Quiet(text: String, onTap: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tappable = if (onTap == null) {
            Modifier
        } else {
            Modifier.clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onTap).padding(24.dp)
        }
        Text(text, tappable, style = OctoType.body, color = quietColor(), textAlign = TextAlign.Center)
    }
}

// Reaches `horizontal` past each side of the space it is given.
internal fun Modifier.bleed(horizontal: Dp): Modifier = if (horizontal <= 0.dp) {
    this
} else {
    layout { measurable, constraints ->
        val extra = horizontal.roundToPx() * 2
        val wider = if (constraints.hasBoundedWidth) {
            constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra)
        } else {
            constraints
        }
        val placeable = measurable.measure(wider)
        val width = if (constraints.hasBoundedWidth) placeable.width - extra else placeable.width
        layout(width, placeable.height) { placeable.place(-(placeable.width - width) / 2, 0) }
    }
}

// Lines fade out at the top and bottom edges instead of being cut off.
private fun Modifier.fadedEdges() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val edge = (32.dp.toPx() / size.height.coerceAtLeast(1f)).coerceAtMost(0.45f)
        val brush = Brush.verticalGradient(
            0f to Color.Transparent,
            edge to Color.Black,
            (1f - edge) to Color.Black,
            1f to Color.Transparent,
        )
        onDrawWithContent {
            drawContent()
            drawRect(brush, blendMode = BlendMode.DstIn)
        }
    }

@Composable
internal fun PlainLyrics(lyrics: Lyrics, ink: Color = LocalContentColor.current) {
    val alphas = lyricAlphas(ink)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 32.dp),
    ) {
        lyrics.lines.forEach { line ->
            if (line.text.isEmpty()) {
                Spacer(Modifier.height(18.dp))
            } else {
                Text(
                    line.text,
                    style = LyricStyle.copy(fontSize = OTHER_LINE_SP.sp),
                    color = ink.copy(alpha = alphas.sung),
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun SyncedLyrics(
    lyrics: Lyrics,
    now: NowPlaying,
    positionMs: () -> Long,
    onSeek: (Long) -> Unit,
    offsetMs: Long,
    ink: Color = LocalContentColor.current,
    timeEvents: Flow<Int>? = null,
    calm: Boolean = LocalReduceMotion.current,
) {
    val lines = remember(lyrics) { lyrics.shownLines() }
    val reduceMotion = LocalReduceMotion.current || calm
    val alphas = lyricAlphas(ink)
    // Everything here runs on the lyrics' own clock, which the song's and
    // the output's timing move together.
    val offset by rememberUpdatedState(offsetMs)
    val clock = remember(positionMs) { { lyricsClock(positionMs(), offset) } }
    val position = rememberPositionMs(
        now,
        clock,
        timeEvents = timeEvents,
        toPlayerMs = { at -> heardAt(at, offset) },
        fromPlayerMs = { ms -> lyricsClock(ms, offset) },
    )
    val current by remember(lines) { derivedStateOf { lines.lineAt(position.longValue) } }
    val list = rememberLazyListState()
    var following by remember { mutableStateOf(true) }

    // A drag stops the lyrics following the song until a few seconds after
    // the finger lifts.
    LaunchedEffect(list) {
        var resume: Job? = null
        list.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    resume?.cancel()
                    following = false
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    resume?.cancel()
                    resume = launch {
                        delay(FOLLOW_PAUSE_MS)
                        following = true
                    }
                }
            }
        }
    }

    // Keeps the line being sung in the middle, gliding there on a spring.
    // The first time, it is simply put there.
    LaunchedEffect(list, lines, reduceMotion) {
        var first = true
        snapshotFlow { current.takeIf { following } }
            .filterNotNull()
            .collectLatest { index ->
                list.centreOn(index.coerceAtLeast(0), animated = !first && !reduceMotion)
                first = false
            }
    }

    // A tap plays from where the line is heard, not where it is written.
    val seek: (Long) -> Unit = { at ->
        position.longValue = at
        following = true
        onSeek(heardAt(at, offset))
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val half = maxHeight / 2
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = half, bottom = half),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(lines) { index, line ->
                val active by remember(index) { derivedStateOf { current == index } }
                LyricRow(line, lines.endOf(index), active, position, ink, alphas, reduceMotion, seek)
            }
        }
    }
}

// Scrolls so the line's middle sits in the middle of the view.
private suspend fun LazyListState.centreOn(index: Int, animated: Boolean) {
    var item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (item == null) {
        scrollToItem(index)
        item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    }
    val middle = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2f
    val by = item.offset + item.size / 2f - middle
    if (animated) animateScrollBy(by, lineSpring()) else scrollBy(by)
}

@Composable
private fun LyricRow(
    line: LyricLine,
    end: Long?,
    active: Boolean,
    position: LongState,
    ink: Color,
    alphas: LyricAlphas,
    calm: Boolean,
    onSeek: (Long) -> Unit,
) {
    val emphasis by animateFloatAsState(if (active) 1f else 0f, if (calm) snap() else lineSpring(), label = "line")
    if (line.isGap) {
        GapDots(line, end, active, emphasis, position, ink, alphas, calm, onSeek)
        return
    }
    val shown = emphasis.coerceIn(0f, 1f)
    val size = lerp(OTHER_LINE_SP, SUNG_LINE_SP, emphasis)
    val align = if (line.duet) TextAlign.End else TextAlign.Start
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClickLabel = "Play line",
            ) { onSeek(line.startMs) }
            .padding(vertical = 10.dp),
        horizontalAlignment = if (line.duet) Alignment.End else Alignment.Start,
    ) {
        if (line.background) {
            TimedText(
                line.text, line.words, LyricStyle.copy(fontSize = (size * 0.8f).sp, textAlign = align), shown, end, position, ink,
                sung = alphas.backingSung, unsung = alphas.backing, resting = alphas.backingResting,
                onTap = { word -> onSeek(word?.startMs ?: line.startMs) },
            )
        } else {
            TimedText(
                line.text, line.words, LyricStyle.copy(fontSize = size.sp, textAlign = align), shown, end, position, ink,
                sung = alphas.sung, unsung = alphas.unsung, resting = alphas.resting,
                onTap = { word -> onSeek(word?.startMs ?: line.startMs) },
            )
        }
        if (line.backingText.isNotBlank()) {
            TimedText(
                line.backingText, line.backing, LyricStyle.copy(fontSize = (size * 0.7f).sp, textAlign = align), shown, end, position, ink,
                sung = alphas.backingSung, unsung = alphas.backing, resting = alphas.backingResting,
                onTap = { word -> onSeek(word?.startMs ?: line.startMs) },
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        line.translation?.let {
            Text(
                it,
                style = OctoType.body.copy(textAlign = align),
                color = ink.copy(alpha = lerp(alphas.translationRest, alphas.translationActive, shown)),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

// A line of lyrics drawn by hand, so the part already sung can be brighter
// than the rest without composing again on every frame. The word being
// sung brightens from its start to its end as it is sung.
@Composable
private fun TimedText(
    text: String,
    words: List<LyricWord>,
    style: TextStyle,
    emphasis: Float,
    lineEnd: Long?,
    position: LongState,
    ink: Color,
    sung: Float,
    unsung: Float,
    resting: Float,
    onTap: (LyricWord?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tap by rememberUpdatedState(onTap)
    val pathCache = remember(words, lineEnd) { SungPathCache() }
    Text(
        text,
        style = style,
        color = ink,
        onTextLayout = { layout = it },
        modifier = modifier
            .pointerInput(words) {
                detectTapGestures { at ->
                    val char = layout?.getOffsetForPosition(at)
                    tap(char?.let { c -> words.firstOrNull { c >= it.from && c < it.to } })
                }
            }
            .drawWithContent {
                val laid = layout ?: return@drawWithContent
                val base = lerp(resting, if (words.isEmpty()) sung else unsung, emphasis)
                if (words.isEmpty() || emphasis <= 0.01f) {
                    drawText(laid, color = ink, alpha = base)
                    return@drawWithContent
                }
                val at = position.longValue
                if (at < words.first().startMs) {
                    drawText(laid, color = ink, alpha = base)
                    return@drawWithContent
                }
                val area = pathCache.areaFor(laid, words, at, lineEnd)
                if (area == null) {
                    drawText(laid, color = ink, alpha = lerp(resting, sung, emphasis))
                    return@drawWithContent
                }
                clipPath(area, ClipOp.Difference) { drawText(laid, color = ink, alpha = base) }
                clipPath(area) { drawText(laid, color = ink, alpha = lerp(resting, sung, emphasis)) }
            },
    )
}

private class SungPathCache {
    private var lastLayout: TextLayoutResult? = null
    private var lastWords: List<LyricWord>? = null
    private var lastLineEnd: Long? = null
    private var lastAt = Long.MIN_VALUE
    private var lastArea: Path? = null

    fun areaFor(layout: TextLayoutResult, words: List<LyricWord>, at: Long, lineEnd: Long?): Path? {
        if (lastLayout === layout && lastWords === words && lastLineEnd == lineEnd && lastAt == at) return lastArea
        val length = layout.layoutInput.text.length
        var sungTo = 0
        var partial: Pair<LyricWord, Float>? = null
        for ((index, word) in words.withIndex()) {
            if (at < word.startMs) break
            val end = word.endMs ?: words.getOrNull(index + 1)?.startMs ?: lineEnd ?: (word.startMs + 1_000)
            if (at >= end) {
                sungTo = word.to.coerceAtMost(length)
            } else {
                partial = word to ((at - word.startMs).toFloat() / (end - word.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                break
            }
        }
        val area = when {
            sungTo >= length && partial == null -> null
            else -> {
                val built = if (sungTo > 0) layout.getPathForRange(0, sungTo) else Path()
                partial?.let { (word, share) ->
                    val from = word.from.coerceIn(0, length)
                    val to = word.to.coerceIn(from, length)
                    if (to > from) {
                        val box = layout.getPathForRange(from, to).getBounds()
                        val width = box.width * share
                        val rightToLeft = layout.getBidiRunDirection(from) == ResolvedTextDirection.Rtl
                        built.addRect(
                            if (rightToLeft) {
                                Rect(box.right - width, box.top, box.right, box.bottom)
                            } else {
                                Rect(box.left, box.top, box.left + width, box.bottom)
                            },
                        )
                    }
                }
                built
            }
        }
        lastLayout = layout
        lastWords = words
        lastLineEnd = lineEnd
        lastAt = at
        lastArea = area
        return area
    }
}

// A wait where nobody sings: three dots that bounce while it lasts and
// fill in as it runs out.
@Composable
private fun GapDots(
    line: LyricLine,
    end: Long?,
    active: Boolean,
    emphasis: Float,
    position: LongState,
    ink: Color,
    alphas: LyricAlphas,
    calm: Boolean,
    onSeek: (Long) -> Unit,
) {
    val shown = emphasis.coerceIn(0f, 1f)
    val bounce = rememberSteppedCycle(periodMs = 1_400, running = active && !calm)
    Row(
        Modifier
            .padding(vertical = 10.dp)
            .height(if (calm) 24.dp else lerp(12f, 28f, shown).dp)
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClickLabel = "Play from break",
            ) { onSeek(line.startMs) }
            .semantics { contentDescription = "Instrumental break" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { dot ->
            Box(
                Modifier
                    .size(8.dp)
                    .graphicsLayer {
                        val phase = if (active && !calm) (bounce.value - dot * 0.15f) * 2f * PI.toFloat() else 0f
                        translationY = -abs(sin(phase)) * 4.dp.toPx() * shown
                        val scale = lerp(0.75f, 1f, shown)
                        scaleX = scale
                        scaleY = scale
                        val gone = end?.let { stop ->
                            (position.longValue - line.startMs).toFloat() / (stop - line.startMs).coerceAtLeast(1)
                        } ?: 0f
                        val lit = gone >= (dot + 1) / 3f
                        alpha = lerp(alphas.dotRest, if (lit) alphas.sung else alphas.unsung, shown)
                    }
                    .background(ink, CircleShape),
            )
        }
    }
}
