package app.winters.octo.player

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateInt
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import app.winters.octo.ui.connect.DevicesPillWords
import app.winters.octo.ui.connect.DevicesPopup
import app.winters.octo.ui.connect.devicesPillWords
import app.winters.octo.ui.connect.platformIcon
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import app.winters.octo.theme.BarWish
import app.winters.octo.theme.LocalBarRequest
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.media3.common.Player
import app.winters.octo.ui.common.SongTitle
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import app.winters.octo.animated.LOOP_FADE_MS
import app.winters.octo.animated.LoopBackdrop
import app.winters.octo.animated.LoopTops
import app.winters.octo.animated.meltMask
import app.winters.octo.animated.shape
import app.winters.octo.animated.LoopPlay
import app.winters.octo.animated.LoopVideo
import app.winters.octo.animated.PlayerLoop
import app.winters.octo.animated.playerLoop
import app.winters.octo.animated.rememberLoopPlay
import app.winters.octo.subsonic.AnimatedClip
import app.winters.octo.player.immersive.DarkInk
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import coil3.compose.AsyncImage
import app.winters.octo.catalog.isFind
import app.winters.octo.ui.nav.AlbumRoute
import app.winters.octo.ui.nav.ArtistRoute
import app.winters.octo.ui.nav.OnlineSongLinks
import app.winters.octo.design.AccentFill
import app.winters.octo.design.artworkRim
import app.winters.octo.design.GlassPopup
import app.winters.octo.design.PopupPager
import app.winters.octo.design.rememberPopupPages
import app.winters.octo.design.GlazeInset
import app.winters.octo.design.GlazeClearFilm
import app.winters.octo.design.GlowIcon
import app.winters.octo.design.Glaze
import app.winters.octo.design.IconAccent
import app.winters.octo.design.LineSlider
import app.winters.octo.design.rememberIconAccent
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.Spinner
import app.winters.octo.design.elevation3
import app.winters.octo.playback.AudioQuality
import app.winters.octo.playback.NowPlaying
import app.winters.octo.playback.SleepState
import app.winters.octo.playback.isConnectPlaceholder
import app.winters.octo.playback.sleepSummary
import app.winters.octo.playback.speedLabel
import app.winters.octo.radio.effectiveDiscoveryPercent
import app.winters.octo.radio.radioDiscoveryLabel
import app.winters.octo.player.immersive.CoverFadeMs
import app.winters.octo.player.immersive.PlayerBackground
import app.winters.octo.player.immersive.movingBackgroundFps
import app.winters.octo.player.immersive.accentInk
import app.winters.octo.player.immersive.backgroundDolly
import app.winters.octo.player.immersive.WashGlass
import app.winters.octo.design.LocalGlassBackdrop
import app.winters.octo.player.immersive.isDarkInk
import app.winters.octo.player.immersive.mutedInk
import app.winters.octo.ui.common.Artwork
import app.winters.octo.ui.common.ArtworkCoverBox
import app.winters.octo.ui.common.AxisDrag
import app.winters.octo.ui.common.SwipeSkip
import app.winters.octo.ui.common.detectAxisDrags
import app.winters.octo.ui.common.swipeSkip
import app.winters.octo.ui.common.AddToLibraryButton
import app.winters.octo.ui.common.FindSlotFace
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.common.LocalHaze
import app.winters.octo.ui.common.LocalOwnedFinds
import app.winters.octo.ui.common.LocalPressSpot
import app.winters.octo.ui.common.LocalReduceMotion
import app.winters.octo.ui.common.pressSpot
import app.winters.octo.ui.common.rememberOpenedBeside
import app.winters.octo.ui.common.RatingStars
import app.winters.octo.ui.menu.LocalSongMenu
import app.winters.octo.ui.menu.SongMenuContext
import app.winters.octo.ui.common.asClock
import app.winters.octo.ui.common.rememberSystemReduceMotion
import app.winters.octo.ui.common.fadingMarquee
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// The full player. It opens over everything, with the artwork flying in
// from the bar, and closes on back or by pulling it down. A screen reader
// finds Close player as an action on the song's name, wherever it shows,
// and on the album's. Turned sideways, the artwork sits beside the controls.
// `backdrop` is what its glass frosts, given from outside so the menus that
// open over it can frost it too. `onCovers` hears whether the player hides
// everything under it (fully open and not pulled down), so what is under
// it can stop drawing.
@Composable
fun AnimatedVisibilityScope.PlayerOverlay(
    artModifier: Modifier,
    onClose: () -> Unit,
    onOpen: (NavKey) -> Unit,
    backdrop: HazeState = rememberHazeState(),
    onCovers: (Boolean) -> Unit = {},
    model: PlayerViewModel = hiltViewModel(),
) {
    val now by model.now.collectAsStateWithLifecycle()
    val plainColors by model.colors.collectAsStateWithLifecycle()
    val brightColors by model.brightColors.collectAsStateWithLifecycle()
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val animated by model.animatedArt.collectAsStateWithLifecycle()
    val lyricsWanted by model.lyricsOpen.collectAsStateWithLifecycle()
    val activeRadio by model.activeRadio.collectAsStateWithLifecycle()
    val globalDiscoveryPercent by model.globalDiscoveryPercent.collectAsStateWithLifecycle()
    val libraryOnly by model.libraryOnly.collectAsStateWithLifecycle()
    val outsideMusic by model.outsideMusic.collectAsStateWithLifecycle()
    val configuration = LocalConfiguration.current
    val upright = configuration.screenHeightDp >= configuration.screenWidthDp
    // The tall loop's poster, which the background and the words follow,
    // depends on which way the screen stands.
    SideEffect { model.setUpright(upright) }
    val loop = playerLoop(prefs.animatedArt, animated, upright, live = now.live != null)
    val tall = (loop as? PlayerLoop.Backdrop)?.clip
    // Under a tall loop the background is drawn brighter, and the words'
    // color and its dimming follow that.
    val colors = if (tall != null) brightColors else plainColors
    // The tall loop melts into the player's own background, so the words
    // keep the ink it asks for; over the loop's top, the status icons and
    // the album's name follow the loop's brightness there.
    val context = LocalContext.current
    val lightTop by produceState(false, tall) { value = tall?.let { LoopTops.lightTop(context, it) } ?: false }
    val inkWanted = colors.content
    val topInk = tall?.let { if (lightTop) DarkInk else Color.White }
    val base by animateColorAsState(colors.base, tween(600), label = "player base")
    val ink by animateColorAsState(inkWanted, tween(CoverFadeMs.toInt()), label = "player ink")
    val dolly = backgroundDolly()
    // The moving background's frames, which the progress line steps on.
    val ticker = remember { FrameTicker() }
    // What the glasses over the background draw from while the wash is a
    // picture.
    val glass = remember { WashGlass() }.also { it.base = OctoColors.Background.toArgb() }
    val close by rememberUpdatedState(onClose)
    val scope = rememberCoroutineScope()
    // How far the player has been pulled down, in pixels.
    val pullState = remember { mutableFloatStateOf(0f) }
    // Loops play only while the player is fully open and not pulled.
    val resting by remember { derivedStateOf { pullState.floatValue == 0f } }
    val open = resting && transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible
    val lyricsOpen = lyricsWanted && now.live == null
    // With the tall loop showing, the cover's place stays empty once the
    // player is open; the cover comes back to fly to the bar as it closes.
    val coverAway by animateFloatAsState(
        if (tall != null && transition.targetState == EnterExitState.Visible) 1f else 0f,
        tween(LOOP_FADE_MS),
        label = "cover away",
    )
    val veil by animateFloatAsState(if (lyricsOpen) 1f else 0f, tween(LYRICS_FOLD_MS), label = "lyrics veil")
    val loopState = PlayerLoopState(
        square = (loop as? PlayerLoop.Cover)?.clip,
        play = rememberLoopPlay(open && (!lyricsOpen || !upright)),
        coverAway = { coverAway },
        topInk = topInk,
    )
    // Lyrics cover the tall loop with the background, so it holds meanwhile.
    val tallPlay = rememberLoopPlay(open && !lyricsOpen)
    var showQueue by remember { mutableStateOf(false) }
    var showRadioMix by remember { mutableStateOf(false) }
    // The sleep timer and the speed share one glass card: speed opens from
    // the timer as its next page, or on its own from the speed mark.
    var showTime by remember { mutableStateOf(false) }
    val timePages = rememberPopupPages(TimePage.Sleep)
    var showLyricsChooser by remember { mutableStateOf(false) }

    BackHandler(onBack = onClose)
    LightOnDarkBars(darkIcons = inkWanted.isDarkInk, darkStatus = (topInk ?: inkWanted).isDarkInk)
    // The display rate what moves needs, handed back on close.
    val phoneCalm = rememberSystemReduceMotion()
    val calm = prefs.reduceMotion || phoneCalm
    val powerSave = rememberPowerSave()
    val refreshNeed = playerRefreshNeed(
        playing = now.isPlaying,
        lyricsShown = lyricsWanted && now.live == null,
        calm = calm,
        powerSave = powerSave,
        movingBackgroundFps = movingBackgroundFps(prefs, Build.VERSION.SDK_INT, now.isPlaying),
    )
    RequestDisplayRate(refreshNeed)

    var containerHeightPx by remember { mutableFloatStateOf(0f) }
    val windowHeightPx = LocalWindowInfo.current.containerSize.height.toFloat().coerceAtLeast(1f)
    val seekSync = remember { SeekSync() }
    ReportCovers(
        covers = {
            pullState.floatValue == 0f &&
                transition.currentState == EnterExitState.Visible &&
                transition.targetState == EnterExitState.Visible
        },
        onCovers = onCovers,
    )

    Box(
        Modifier
            .fillMaxSize()
            .displayRateModifier(refreshNeed)
            .onSizeChanged { containerHeightPx = it.height.toFloat() },
    ) {
        var settleJob: Job? = null
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(calm) {
                    val fling = 1_200.dp.toPx()
                    // Any upward movement at release faster than this is a change
                    // of mind: the player settles back.
                    val backUp = 150.dp.toPx()
                    awaitEachGesture {
                        val heightPx = if (containerHeightPx > 0f) containerHeightPx else windowHeightPx
                        val cap = (heightPx * 0.45f).coerceAtLeast(1f)
                        val farEnough = cap * 0.5f
                        // A pull down from anywhere closes the player. The sliders
                        // keep their sideways drags: whichever way the finger
                        // clearly moves first wins, and only downward counts here.
                        val down = awaitFirstDown(requireUnconsumed = false)
                        settleJob?.cancel()
                        settleJob = null
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, over ->
                            if (over > 0f) {
                                change.consume()
                                pullState.floatValue = (over * 0.82f).coerceIn(0f, cap)
                            }
                        } ?: return@awaitEachGesture
                        val finished = verticalDrag(start.id) { change ->
                            tracker.addPosition(change.uptimeMillis, change.position)
                            // A little resistance, so the sheet feels weighted.
                            pullState.floatValue = (pullState.floatValue + change.positionChange().y * 0.82f).coerceIn(0f, cap)
                            change.consume()
                        }
                        // Nothing is decided until the finger lifts: a flick down
                        // closes, moving back up keeps it open, and otherwise it
                        // closes only if pulled well down. Cancelled gestures
                        // always settle back open.
                        val speed = tracker.calculateVelocity().y
                        val closing = finished && (speed > fling || (speed > -backUp && pullState.floatValue > farEnough))
                        if (closing) {
                            close()
                        } else if (calm) {
                            pullState.floatValue = 0f
                        } else {
                            settleJob = scope.launch {
                                animate(pullState.floatValue, 0f, animationSpec = spring(0.8f, 400f)) { value, _ ->
                                    pullState.floatValue = value
                                }
                            }
                        }
                    }
                }
                // After the gesture in this chain, so the finger is tracked on the
                // screen rather than on the moving player.
                .graphicsLayer {
                    val p = pullState.floatValue
                    val heightPx = if (containerHeightPx > 0f) containerHeightPx else windowHeightPx
                    val cap = (heightPx * 0.45f).coerceAtLeast(1f)
                    val pulled = (p / cap).coerceIn(0f, 1f)
                    translationY = p
                    scaleX = 1f - 0.06f * pulled
                    scaleY = 1f - 0.06f * pulled
                    shape = PlayerPullShapes[(28f * (pulled * 5f).coerceAtMost(1f)).roundToInt().coerceIn(0, 28)]
                    clip = p > 0f
                }
                .background(base),
        ) {
            // The background is what the player's glass frosts, the way the
            // bar frosts the page.
            CompositionLocalProvider(LocalFrameTicker provides ticker) {
                if (tall != null) {
                    // The tall loop at the top, melting into the background
                    // drawn over its lower part.
                    LoopBackdrop(tall, tallPlay, base = base, cover = { CoverFill(now.artwork) })
                    Box(Modifier.fillMaxSize().meltMask(tall.shape(), base = base, veil = { veil }).hazeSource(backdrop)) {
                        PlayerBackground(prefs, colors, now, dolly = { dolly.value }, glass = glass)
                    }
                } else {
                    Box(Modifier.fillMaxSize().hazeSource(backdrop)) {
                        PlayerBackground(prefs, colors, now, dolly = { dolly.value }, glass = glass)
                    }
                }
            }
            // The words and icons take the colour the background asks for.
            CompositionLocalProvider(
                LocalHaze provides backdrop,
                LocalContentColor provides ink,
                LocalFrameTicker provides ticker,
                LocalSeekSync provides seekSync,
                LocalTitleIconAlpha provides colors.quiet,
                LocalGlassBackdrop provides glass,
                LocalPlayerLoop provides loopState,
            ) {
                PlayerContent(
                    now,
                    model,
                    artModifier,
                    onClose,
                    onOpen,
                    onOpenQueue = { showQueue = true },
                    onOpenRadioMix = { showRadioMix = true },
                    onOpenSleep = {
                        timePages.reset(TimePage.Sleep)
                        showTime = true
                    },
                    onOpenSpeed = {
                        timePages.reset(TimePage.Speed)
                        showTime = true
                    },
                    onChooseLyrics = { showLyricsChooser = true },
                )
            }
        }
        QueueSheets(
            model,
            now.shuffle,
            visible = showQueue,
            onDismiss = { showQueue = false },
            backdrop = backdrop,
            onOpen = onOpen,
            onOpenRadioMix = { showRadioMix = true },
        )
        LyricsChooserPanel(
            visible = showLyricsChooser,
            now = now,
            model = model,
            backdrop = backdrop,
            onDismiss = { showLyricsChooser = false },
        )
        RadioMixSheet(
            visible = showRadioMix,
            session = activeRadio,
            globalPercent = globalDiscoveryPercent,
            libraryOnly = libraryOnly,
            mode = outsideMusic,
            onRetune = model::retuneRadio,
            onSaveDefault = model::saveRadioDefault,
            onDismiss = { showRadioMix = false },
        )
        GlassPopup(
            visible = showTime,
            anchor = rememberOpenedBeside(showTime),
            onDismiss = { showTime = false },
            backdrop = backdrop,
            title = "Sleep timer and speed",
            onBack = timePages::back,
        ) {
            PopupPager(timePages) { page, canGoBack ->
                when (page) {
                    TimePage.Sleep -> SleepPage(model, onDone = { showTime = false }, onOpenSpeed = { timePages.open(TimePage.Speed) })
                    TimePage.Speed -> SpeedPage(onBack = if (canGoBack) ({ timePages.back() }) else null)
                }
            }
        }
    }
}

// The pages of the card for time: the sleep timer, and the speed.
private enum class TimePage { Sleep, Speed }

@Composable
private fun AnimatedVisibilityScope.PlayerContent(
    now: NowPlaying,
    model: PlayerViewModel,
    artModifier: Modifier,
    onClose: () -> Unit,
    onOpen: (NavKey) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenRadioMix: () -> Unit,
    onOpenSleep: () -> Unit,
    onOpenSpeed: () -> Unit,
    onChooseLyrics: () -> Unit,
) {
    val lyricsWanted by model.lyricsOpen.collectAsStateWithLifecycle()
    // A live station has no lyrics to show.
    val lyricsOpen = lyricsWanted && now.live == null
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val calm = prefs.reduceMotion || rememberSystemReduceMotion()
    // The player's own scope, so the controls still rise in as the player
    // opens wherever they are placed.
    val player = this
    val topInk = LocalPlayerLoop.current.topInk
    val header: @Composable () -> Unit = {
        CompositionLocalProvider(LocalContentColor provides (topInk ?: LocalContentColor.current)) { TopLine(now, model, onClose, onOpen) }
    }
    val controls: @Composable (Boolean) -> Unit = { roomy ->
        with(player) { Controls(now, model, calm, lyricsOpen, onClose, onOpen, onOpenQueue, onOpenRadioMix, onOpenSleep, onOpenSpeed, roomy) }
    }
    val lyricsBar: @Composable () -> Unit = { LyricsBar(now, model, onChooseLyrics, onClose, Modifier.bleed(LyricsBarBleed)) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding(),
    ) {
        val roomy = maxHeight >= 360.dp
        if (maxWidth > maxHeight) {
            // Turned sideways: the artwork on the left, everything else on
            // the right. A short screen drops the volume line; the phone's
            // own buttons still set it. In lyrics mode the lyrics take the
            // right side, over the small player, and the artwork stays.
            Row(
                Modifier.fillMaxSize().padding(horizontal = PlayerSideMargin),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtStage(
                    now,
                    model,
                    folded = false,
                    calm = calm,
                    maxSide = 420.dp,
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(vertical = 12.dp),
                    artModifier = artModifier,
                )
                AnimatedContent(
                    targetState = lyricsOpen,
                    transitionSpec = { lyricsFold(calm, resize = false) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    label = "player side",
                ) { open ->
                    if (open) {
                        Column(Modifier.fillMaxSize()) {
                            header()
                            val lyrics by model.lyrics.collectAsStateWithLifecycle()
                            LyricsPane(lyrics, now, model::positionMs, model::seekTo, Modifier.weight(1f).fillMaxWidth().padding(vertical = 4.dp))
                            Box(Modifier.padding(bottom = 8.dp)) { lyricsBar() }
                        }
                    } else {
                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                            header()
                            controls(roomy)
                        }
                    }
                }
            }
        } else {
            // Upright: in lyrics mode the artwork, the song, the controls,
            // the volume and the switches fold away, and the lyrics fill
            // everything from under the top line to just above the small
            // player that takes the controls' place.
            // The artwork and the blocks keep their places either way, so
            // closing lyrics mode brings them back where they were.
            Box(Modifier.fillMaxSize().padding(horizontal = PlayerSideMargin)) {
                val shown by animateFloatAsState(
                    if (lyricsOpen) 0f else 1f,
                    if (calm) snap() else tween(if (lyricsOpen) 160 else 240, delayMillis = if (lyricsOpen) 0 else 120),
                    label = "controls shown",
                )
                with(player) {
                    UprightPlayer(
                        now, model, calm, folded = lyricsOpen, shown = { shown },
                        header = header, artModifier = artModifier,
                        onClose = onClose, onOpen = onOpen, onOpenQueue = onOpenQueue, onOpenRadioMix = onOpenRadioMix, onOpenSleep = onOpenSleep, onOpenSpeed = onOpenSpeed,
                    )
                }
                AnimatedVisibility(
                    visible = lyricsOpen,
                    enter = if (calm) EnterTransition.None else fadeIn(tween(240, delayMillis = 120)),
                    exit = if (calm) ExitTransition.None else fadeOut(tween(160)),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = LyricsBarGap),
                ) { lyricsBar() }
                // Laid out at their full size from the start, so the lines
                // settle where they belong while the rest folds away.
                LyricsLayer(
                    now,
                    model,
                    lyricsOpen,
                    calm,
                    Modifier.fillMaxSize().padding(top = TopLineHeight, bottom = LyricsBarHeight + LyricsBarGap),
                )
            }
        }
    }
}

// The small player reaches past the player's side margins, nearer the
// screen's edges, to give the song's name more room.
private val LyricsBarBleed = 12.dp

// The line across the top holds only the album's name, so it stays low
// and leaves the room to the artwork.
private val TopLineHeight = 40.dp

// The album's name's shadow over a tall loop, the other way from its ink.
private fun loopCaptionShadow(ink: Color) =
    androidx.compose.ui.graphics.Shadow((if (ink.isDarkInk) Color.White else Color.Black).copy(alpha = 0.45f), blurRadius = 10f)

// How long the controls take to fold away as lyrics mode opens.
private const val LYRICS_FOLD_MS = 360

// Lyrics mode coming or going: the old controls fade out quickly, the new
// ones fade in once they have mostly gone, and, upright, the space they
// take eases to its new height. With reduced motion it all changes at once.
private fun AnimatedContentTransitionScope<Boolean>.lyricsFold(calm: Boolean, resize: Boolean): ContentTransform {
    if (calm) return (EnterTransition.None togetherWith ExitTransition.None).using(SizeTransform(clip = false) { _, _ -> snap() })
    val change = fadeIn(tween(240, delayMillis = 120)) togetherWith fadeOut(tween(160))
    return change.using(
        SizeTransform(clip = false) { _, _ -> if (resize) tween(LYRICS_FOLD_MS, easing = FastOutSlowInEasing) else snap() },
    )
}

// The lyrics over the upright player, fading in as the rest folds away.
@Composable
private fun LyricsLayer(now: NowPlaying, model: PlayerViewModel, open: Boolean, calm: Boolean, modifier: Modifier = Modifier) {
    val lyrics by model.lyrics.collectAsStateWithLifecycle()
    val shown by animateFloatAsState(
        if (open) 1f else 0f,
        if (calm) snap() else tween(LYRICS_FOLD_MS, delayMillis = if (open) 120 else 0),
        label = "lyrics shown",
    )
    if (shown > 0f) {
        LyricsPane(
            lyrics,
            now,
            model::positionMs,
            model::seekTo,
            modifier.padding(vertical = 8.dp).graphicsLayer { alpha = shown },
            // Out to the screen's margins, past the player's side padding.
            edgeBleed = 24.dp,
        )
    }
}

// The line across the top: the album's name, which opens the album like
// the artist does, closing the player on the way. Cast and Sound are in the
// song's menu.
@Composable
private fun TopLine(
    now: NowPlaying,
    model: PlayerViewModel,
    onClose: () -> Unit,
    onOpen: (NavKey) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().height(TopLineHeight),
        contentAlignment = Alignment.Center,
    ) {
        val libraryAlbum by model.albumLabel.collectAsStateWithLifecycle()
        val links by model.nowOnlineLinks.collectAsStateWithLifecycle()
        val online = links?.takeIf { it.trackId == now.trackId }
        val find = now.trackId?.let(::isFind) == true
        val route: NavKey? = if (find) online?.album else now.albumId?.takeIf(String::isNotEmpty)?.let(::AlbumRoute)
        val album = if (find) online?.takeIf { it.album != null }?.albumName?.ifBlank { "Open album" } else libraryAlbum
        album?.let {
            // Over a tall loop's top, in full ink with a soft shadow, as
            // nothing shades the loop there.
            val overLoop = LocalPlayerLoop.current.topInk != null
            Text(
                it,
                style = if (overLoop) OctoType.caption.copy(shadow = loopCaptionShadow(LocalContentColor.current)) else OctoType.caption,
                color = if (overLoop) LocalContentColor.current else mutedInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .clickable(
                        enabled = route != null,
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Open album",
                    ) { route?.let(onOpen) }
                    .closesPlayer(onClose)
                    .padding(vertical = 8.dp),
            )
        }
    }
}

// The artwork. Upright, it folds away under the lyrics in lyrics mode, but
// stays laid out there, so it can still fly back to the bar when the player
// closes. Swiping the artwork sideways skips: it follows the finger a
// little way, and a tick marks the point past which letting go skips.
@Composable
private fun AnimatedVisibilityScope.ArtStage(
    now: NowPlaying,
    model: PlayerViewModel,
    folded: Boolean,
    calm: Boolean,
    maxSide: Dp,
    modifier: Modifier,
    artModifier: Modifier,
) {
    val fold by animateFloatAsState(if (folded) 1f else 0f, if (calm) snap() else tween(300), label = "art folded")
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    // How far the artwork has been swiped, in pixels.
    var swipe by remember { mutableFloatStateOf(0f) }
    val liveLineupNow by rememberUpdatedState(now.live?.lineup)
    val loop = LocalPlayerLoop.current
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val side = min(maxSide, min(maxWidth, maxHeight))
        val width = constraints.maxWidth.toFloat()
        Box(
            Modifier
                .pointerInput(folded, width) {
                    if (folded) return@pointerInput
                    val distance = 88.dp.toPx()
                    val fling = 900.dp.toPx()
                    var armed = false
                    // A new swipe takes over from one still settling.
                    var settling: Job? = null
                    detectAxisDrags(
                        horizontal = AxisDrag(
                            onMove = { offset ->
                                settling?.cancel()
                                // Held back, so it reads as a nudge rather than a page turn.
                                swipe = offset * 0.55f
                                val past = abs(offset) >= distance
                                if (past != armed) {
                                    armed = past
                                    if (past) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                }
                            },
                            onEnd = { offset, velocity ->
                                // A station at an end of its lineup has no
                                // station that way to swipe to.
                                val lineup = liveLineupNow
                                val skip = swipeSkip(offset, velocity, distance, fling).let {
                                    when {
                                        lineup == null -> it
                                        it == SwipeSkip.Next && !lineup.hasNext -> SwipeSkip.Stay
                                        it == SwipeSkip.Previous && !lineup.hasPrevious -> SwipeSkip.Stay
                                        else -> it
                                    }
                                }
                                if (skip != SwipeSkip.Stay && !armed) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                armed = false
                                settling = scope.launch { settleSwipe(skip, width, { swipe }, { swipe = it }, model::next, model::previous) }
                            },
                        ),
                    )
                }
                // After the gesture in this chain, so the finger is tracked on
                // the screen rather than on the moving artwork.
                .graphicsLayer {
                    translationX = swipe
                    val swipeFade = if (width > 0f) 1f - 0.5f * (abs(swipe) / (width * 0.5f)).coerceAtMost(1f) else 1f
                    alpha = (1f - fold) * swipeFade * (1f - loop.coverAway())
                    scaleX = 1f - 0.08f * fold
                    scaleY = 1f - 0.08f * fold
                },
        ) {
            PlayerArt(now.artwork, side, now.isPlaying, calm, artModifier, loop.square, loop.play)
        }
    }
}

// Finishes a swipe of the artwork. A skip carries it on out the way it was
// going, changes the song, and brings the new one in from the other side;
// otherwise it springs back.
private suspend fun settleSwipe(
    skip: SwipeSkip,
    width: Float,
    current: () -> Float,
    set: (Float) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    if (skip == SwipeSkip.Stay) {
        animate(current(), 0f, animationSpec = spring(0.8f, 400f)) { value, _ -> set(value) }
        return
    }
    val way = if (skip == SwipeSkip.Next) -1f else 1f
    animate(current(), way * width * 0.5f, animationSpec = tween(120)) { value, _ -> set(value) }
    if (skip == SwipeSkip.Next) onNext() else onPrevious()
    animate(-way * width * 0.2f, 0f, animationSpec = spring(0.8f, 300f)) { value, _ -> set(value) }
}

// Everything under the artwork: the song, the progress line, the controls,
// the volume and the row of switches, as the sideways player stacks them.
// They rise into place a moment after the player opens. `roomy` is off
// only on a short sideways screen.
@Composable
private fun AnimatedVisibilityScope.Controls(
    now: NowPlaying,
    model: PlayerViewModel,
    calm: Boolean,
    lyricsOpen: Boolean,
    onClose: () -> Unit,
    onOpen: (NavKey) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenRadioMix: () -> Unit,
    onOpenSleep: () -> Unit,
    onOpenSpeed: () -> Unit,
    roomy: Boolean,
) {
    val gap = if (roomy) 12.dp else 4.dp
    Column(Modifier.then(risesIn(calm))) {
        TitleRow(now, model, onClose, onOpen)
        Spacer(Modifier.height(BarGap))
        BarBlock(now, model, onOpenSpeed)
        Spacer(Modifier.height(gap))
        Transport(now, model, calm)
        if (roomy) {
            Spacer(Modifier.height(8.dp))
            Volume(model)
        }
        Spacer(Modifier.height(gap))
        SwitchRow(now, model, lyricsOpen, onOpenQueue, onOpenRadioMix, onOpenSleep)
        Spacer(Modifier.height(gap))
    }
}

// The upright player: the album line, the artwork a little under it, and
// the song's blocks under that, the height shared between them by
// playerRhythm. Each block rises into place as the player opens. In lyrics
// mode (`folded`) the artwork folds away and the blocks fade to `shown`
// and take no touches, staying laid out where they were.
@Composable
private fun AnimatedVisibilityScope.UprightPlayer(
    now: NowPlaying,
    model: PlayerViewModel,
    calm: Boolean,
    folded: Boolean,
    shown: () -> Float,
    header: @Composable () -> Unit,
    artModifier: Modifier,
    onClose: () -> Unit,
    onOpen: (NavKey) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenRadioMix: () -> Unit,
    onOpenSleep: () -> Unit,
    onOpenSpeed: () -> Unit,
) {
    val look = risesIn(calm)
        .graphicsLayer { alpha = shown() }
        .then(if (folded) Modifier.clearAndSetSemantics { }.pointerInput(Unit) { swallowTouches() } else Modifier)
    RhythmColumn(Modifier.fillMaxSize()) {
        header()
        ArtStage(now, model, folded = folded, calm = calm, maxSide = Dp.Infinity, modifier = Modifier, artModifier = artModifier)
        // Folded away under the lyrics, a long name rests rather than
        // scrolling unseen.
        Box(look) { TitleRow(now, model, onClose, onOpen, scrolls = !folded) }
        Box(look) { BarBlock(now, model, onOpenSpeed) }
        Box(look) { Transport(now, model, calm) }
        Box(look) { Volume(model) }
        Box(look) { SwitchRow(now, model, false, onOpenQueue, onOpenRadioMix, onOpenSleep) }
    }
}

// Takes every touch before what is under it can, for controls put away.
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.swallowTouches() {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

// Lays out the upright player's seven parts (the album line, the artwork,
// then the five blocks under it) by playerRhythm: each block at its own
// height, the artwork square, and the gaps as the rhythm shares them. A
// volume line the rhythm leaves out is not placed.
@Composable
private fun RhythmColumn(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = Constraints(minWidth = 0, maxWidth = width, minHeight = 0, maxHeight = Constraints.Infinity)
        val header = measurables[0].measure(loose)
        val blocks = measurables.drop(2).map { it.measure(loose) }
        val rhythm = playerRhythm(
            height = height.toDp().value,
            width = width.toDp().value,
            header = header.height.toDp().value,
            blocks = blocks.map { it.height.toDp().value },
            volumeAt = RHYTHM_VOLUME_AT,
        )
        val side = rhythm.art.dp.roundToPx()
        val art = measurables[1].measure(Constraints.fixed(side, side))
        val shown = blocks.filterIndexed { i, _ -> rhythm.volume || i != RHYTHM_VOLUME_AT }
        layout(width, height) {
            var y = 0
            header.placeRelative((width - header.width) / 2, y)
            y += header.height + rhythm.gaps[0].dp.roundToPx()
            art.placeRelative((width - side) / 2, y)
            y += side
            shown.forEachIndexed { i, block ->
                y += rhythm.gaps[i + 1].dp.roundToPx()
                block.placeRelative((width - block.width) / 2, y)
                y += block.height
            }
        }
    }
}

// Where the volume line is among the blocks under the artwork.
private const val RHYTHM_VOLUME_AT = 3

// The room between the song's name and its bar, sideways.
private val BarGap = 10.dp

@Composable
internal fun ReportCovers(covers: () -> Boolean, onCovers: (Boolean) -> Unit) {
    val report by rememberUpdatedState(onCovers)
    var last by remember { mutableStateOf<Boolean?>(null) }
    val nowCovers by remember { derivedStateOf(covers) }
    val covered = nowCovers
    SideEffect {
        if (last != covered) {
            last = covered
            report(covered)
        }
    }
    DisposableEffect(Unit) { onDispose { report(false) } }
}

// The rise and fade the controls come in with as the player opens.
@Composable
private fun AnimatedVisibilityScope.risesIn(calm: Boolean): Modifier {
    val density = LocalDensity.current
    if (calm) return Modifier
    return Modifier.animateEnterExit(
        enter = slideInVertically(spring(0.68f, 400f, IntOffset.VisibilityThreshold)) {
            with(density) { 28.dp.roundToPx() }
        } + fadeIn(tween(380, delayMillis = 80)),
        exit = ExitTransition.None,
    )
}

// The song's name and artist with its buttons, and a line for its rating
// kept the same height whether it has one or not (and for a station), so
// the player's blocks keep their places from song to song.
@Composable
private fun TitleRow(now: NowPlaying, model: PlayerViewModel, onClose: () -> Unit, onOpen: (NavKey) -> Unit, scrolls: Boolean = true) {
    Column(Modifier.fillMaxWidth()) {
        val live = now.live
        val liveModel: LivePlayerViewModel? = if (live != null) hiltViewModel() else null
        val calm = model.prefs.collectAsStateWithLifecycle().value.reduceMotion || rememberSystemReduceMotion()
        val links by model.nowOnlineLinks.collectAsStateWithLifecycle()
        // The buttons sit on the middle of the name's capitals, the same for a
        // song and a station, their icons sized from those capitals.
        val capHeight = rememberCapHeightPx(TitleStyle)
        val titleBaseline = rememberBaselinePx(TitleStyle)
        val density = LocalDensity.current
        val icons = remember(capHeight, density) { TitleIcons(with(density) { capHeight.toDp() }) }
        CompositionLocalProvider(LocalTitleIcons provides icons) {
            TitleWithButtons(
                capHeight = capHeight,
                titleBaseline = titleBaseline,
                icons = icons,
                sideMargin = PlayerSideMargin,
                title = { TitleBlock(now, calm || !scrolls, links, onOpen, onClose) },
            ) {
                if (live != null && liveModel != null) {
                    LiveSongButtons(live, liveModel, calm = calm)
                } else {
                    SongButtons(now, model)
                }
            }
        }
        Box(Modifier.padding(top = 2.dp).height(RatingLine)) {
            if (live == null) {
                // The song's rating, only once it has one.
                val rating by model.rating.collectAsStateWithLifecycle()
                RatingStars(rating, size = 12.dp)
            }
        }
    }
}

private val RatingLine = 12.dp

// The progress line with its times, or for a station the live bar, in the
// same room.
@Composable
private fun BarBlock(now: NowPlaying, model: PlayerViewModel, onOpenSpeed: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        val live = now.live
        if (live == null) {
            Progress(now, model, onOpenSpeed)
        } else {
            val prefs by model.prefs.collectAsStateWithLifecycle()
            LiveBar(live, calm = prefs.reduceMotion || rememberSystemReduceMotion())
        }
    }
}

// The row of switches under the controls. A station has no lyrics,
// shuffle or repeat: its queue button lists the stations being surfed, and
// the sleep timer stays. Above them, where the music plays (Octo Connect)
// and a radio's mix.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SwitchRow(
    now: NowPlaying,
    model: PlayerViewModel,
    lyricsOpen: Boolean,
    onOpenQueue: () -> Unit,
    onOpenRadioMix: () -> Unit,
    onOpenSleep: () -> Unit,
) {
    val live = now.live
    val activeRadio by model.activeRadio.collectAsStateWithLifecycle()
    val globalDiscoveryPercent by model.globalDiscoveryPercent.collectAsStateWithLifecycle()
    val libraryOnly by model.libraryOnly.collectAsStateWithLifecycle()
    val session = activeRadio
    val devices = devicesPillWords()
    val shellOpenDevices = app.winters.octo.ui.connect.LocalOpenDevices.current
    var devicesOpen by remember { mutableStateOf(false) }
    if (shellOpenDevices == null) DevicesPopup(devicesOpen, onDismiss = { devicesOpen = false })
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val radioMix = live == null && session != null
        if (devices != null || radioMix) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (devices != null) DevicesPill(devices) { shellOpenDevices?.invoke() ?: run { devicesOpen = true } }
                if (radioMix && session != null) {
                    val effective = effectiveDiscoveryPercent(globalDiscoveryPercent, session.overridePercent, libraryOnly)
                    RadioMixPill(
                        effectivePercent = effective,
                        isRetuning = session.isRetuning,
                        hasNotice = session.shownNotice != null,
                        onClick = onOpenRadioMix,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
        ) {
            if (live != null) {
                if (live.lineup.shows) {
                    val sheet = LocalChoiceSheet.current
                    ActionButton(
                        icon = OctoIcons.Queue,
                        description = "Stations",
                        on = false,
                        onClick = { sheet.show(stationList(live.lineup, model::playAt)) },
                    )
                }
                SleepCircle(model, onClick = onOpenSleep)
            } else {
                ActionButton(
                    icon = OctoIcons.Lyrics,
                    description = "Lyrics",
                    on = lyricsOpen,
                    state = if (lyricsOpen) "Showing" else "Hidden",
                    onClick = model::toggleLyrics,
                )
                ActionButton(
                    icon = OctoIcons.Queue,
                    description = "Up next",
                    on = false,
                    onClick = onOpenQueue,
                )
                SleepCircle(model, onClick = onOpenSleep)
                ActionButton(
                    icon = OctoIcons.Shuffle,
                    description = "Shuffle",
                    on = now.shuffle,
                    onClick = model::toggleShuffle,
                )
                ActionButton(
                    icon = if (now.repeatMode == Player.REPEAT_MODE_ONE) OctoIcons.RepeatOne else OctoIcons.Repeat,
                    description = "Repeat",
                    on = now.repeatMode != Player.REPEAT_MODE_OFF,
                    state = when (now.repeatMode) {
                        Player.REPEAT_MODE_ALL -> "All songs"
                        Player.REPEAT_MODE_ONE -> "This song"
                        else -> "Off"
                    },
                    onClick = model::cycleRepeat,
                )
            }
        }
    }
}

// Where the music plays and is steered (Octo Connect), in the radio mix
// pill's grammar: this device, or the one being controlled, lit.
@Composable
private fun DevicesPill(words: DevicesPillWords, onClick: () -> Unit) {
    Glaze(
        Modifier
            .heightIn(min = 28.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { contentDescription = words.spoken },
        backdrop = LocalHaze.current,
        film = GlazeClearFilm,
        picture = LocalGlassBackdrop.current,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val ink = if (words.remote) accentInk else LocalContentColor.current
            Icon(
                painterResource(if (words.remote) platformIcon(words.platform.orEmpty()) else OctoIcons.Phone),
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = words.label,
                style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = ink,
            )
        }
    }
}

@Composable
private fun RadioMixPill(
    effectivePercent: Int,
    isRetuning: Boolean,
    hasNotice: Boolean,
    onClick: () -> Unit,
) {
    Glaze(
        Modifier
            .height(28.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = "Radio mix, ${radioDiscoveryLabel(effectivePercent)}, $effectivePercent percent"
            },
        backdrop = LocalHaze.current,
        film = GlazeClearFilm,
        picture = LocalGlassBackdrop.current,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                painterResource(OctoIcons.Radio),
                contentDescription = null,
                tint = LocalContentColor.current,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = "Radio mix · $effectivePercent%",
                style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                color = LocalContentColor.current,
                maxLines = 1,
            )
            if (hasNotice) {
                Box(
                    Modifier
                        .size(5.dp)
                        .background(accentInk, CircleShape),
                )
            }
            if (isRetuning) {
                Spinner(size = 11.dp, color = LocalContentColor.current)
            }
        }
    }
}

// How round the card's corners are, as a percentage of its side.
const val PlayerArtCorner = 3

// The artwork card. Its corners round from a circle, as it leaves the bar,
// to a soft square as it lands. It sits full size while music plays and
// settles back smaller when paused.
@Composable
private fun AnimatedVisibilityScope.PlayerArt(
    ref: String?,
    side: Dp,
    playing: Boolean,
    calm: Boolean,
    artModifier: Modifier,
    loop: AnimatedClip? = null,
    loopPlay: LoopPlay = LoopPlay.StillOnly,
) {
    val corner by transition.animateInt(
        transitionSpec = { if (calm) snap() else spring() },
        label = "art corners",
    ) {
        if (it == EnterExitState.Visible) PlayerArtCorner else 50
    }
    val scale by animateFloatAsState(
        if (playing) 1f else 0.84f,
        if (calm) snap() else spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "art size",
    )
    val shape = RoundedCornerShape(percent = corner)
    Box(artModifier.size(side), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .elevation3(shape),
        ) {
            // The square loop plays in place of the cover, its still first.
            LoopVideo(loop, loopPlay, Modifier.size(side).clip(shape)) {
                Artwork(ref, side, shape = shape, keptFirst = true, rim = loop == null)
                loop?.poster?.let { poster ->
                    AsyncImage(model = poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(side))
                }
            }
            // One rim over the still and the loop alike.
            if (loop != null) Box(Modifier.size(side).artworkRim(shape))
        }
    }
}

// What the player's loops need further down: the square loop for the
// cover's place and what it does now, and how far the cover has gone for
// the tall loop (read while drawing).
private class PlayerLoopState(
    val square: AnimatedClip?,
    val play: LoopPlay,
    val coverAway: () -> Float,
    // The album's name's ink over the tall loop's top, when it shows.
    val topInk: Color? = null,
)

private val LocalPlayerLoop = compositionLocalOf { PlayerLoopState(null, LoopPlay.StillOnly, { 0f }) }

// The song's cover filling the player, for a tall loop with no still.
@Composable
private fun CoverFill(ref: String?) {
    ArtworkCoverBox(ref, Modifier.fillMaxSize(), shape = RectangleShape, rim = false)
}

private val PlayerPullShapes = Array(29) { RoundedCornerShape(it.dp) }

// How strong the artist line under the full player's title is.
private const val ArtistLineAlpha = 0.72f

// The song's name and artist, close together so they read as one. A name
// too long for its room scrolls through (unless motion is `calm`), and
// either line too long fades out at its end. The name also carries Close
// player for a screen reader.
@Composable
private fun TitleBlock(now: NowPlaying, calm: Boolean, links: OnlineSongLinks?, onOpen: (NavKey) -> Unit, onClose: () -> Unit) {
    AnimatedContent(
        targetState = now,
        contentKey = { it.connectEntry ?: it.trackId },
        transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
        label = "song title",
    ) { song ->
        val artist: NavKey? = if (song.trackId?.let(::isFind) == true) {
            links?.takeIf { it.trackId == song.trackId }?.artist
        } else {
            song.artistId?.takeIf(String::isNotEmpty)?.let(::ArtistRoute)
        }
        Column(Modifier.fillMaxWidth()) {
            // A long title scrolls; the "E" stays put after it.
            SongTitle(
                song.title.orEmpty(),
                explicit = song.explicit,
                style = TitleStyle,
                color = LocalContentColor.current,
                markColor = accentInk,
                titleModifier = Modifier.fadingMarquee(song.connectEntry ?: song.trackId, scroll = !calm).closesPlayer(onClose),
                overflow = TextOverflow.Clip,
            )
            Text(
                // While a play starts, the words say so in the artist's place.
                song.starting ?: song.artist.orEmpty(),
                style = OctoType.body,
                // The title's white a step back, which reads at 4.5:1 or
                // better on the player's colors, where the accent ink did not.
                color = LocalContentColor.current.copy(alpha = ArtistLineAlpha),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                modifier = Modifier.raised(ArtistRaise).fadingMarquee(song.connectEntry ?: song.trackId, scroll = false).clickable(
                    enabled = artist != null,
                    interactionSource = null,
                    indication = null,
                    role = Role.Button,
                ) { artist?.let(onOpen) },
            )
        }
    }
}

// Beside the song: a heart for Liked songs, glowing while it is in them,
// or the add button for a song not in the library, and the song's menu. A
// song the server owns that the phone's copy has not brought in yet has the
// heart, as any library song does. A find that lands while shown keeps its
// check for the check's moment, then turns in place into its library song's
// heart; one already in the library shows the heart at once.
@Composable
private fun SongButtons(now: NowPlaying, model: PlayerViewModel) {
    if (now.trackId?.let(::isConnectPlaceholder) == true) {
        repeat(2) { Spacer(Modifier.size(TitleButtonSize)) }
        return
    }
    val menu = LocalSongMenu.current
    if (now.trackId != null && isFind(now.trackId) && now.trackId !in LocalOwnedFinds.current) {
        FindSlotButton(now.trackId, model)
    } else {
        val liked by model.liked.collectAsStateWithLifecycle()
        LikeButton(liked, model::toggleLike)
    }
    Box(
        Modifier
            .size(TitleButtonSize)
            // The song's menu floats beside this button.
            .pressSpot(LocalPressSpot.current)
            .clickable(interactionSource = null, indication = null, role = Role.Button) {
                now.trackId?.let { menu.open(it, SongMenuContext(fromPlayer = true)) }
            }
            .semantics { contentDescription = "More" },
        contentAlignment = Alignment.Center,
    ) {
        TitleMoreIcon()
    }
}

// A find's slot: its add button, then the heart of the library song it
// became, faded and scaled in place in the same size (FindSlotFace).
@Composable
private fun FindSlotButton(findId: String, model: PlayerViewModel) {
    val find by model.find.collectAsStateWithLifecycle()
    FindSlotFace(
        findId = findId,
        calm = LocalReduceMotion.current,
        size = TitleButtonSize,
        add = {
            // Held back until the find for this song has loaded, not the last one.
            find?.takeIf { it.id == findId }?.let { AddToLibraryButton(it, size = TitleButtonSize, iconSize = titleIcons().size) }
                ?: Spacer(Modifier.size(TitleButtonSize))
        },
        heart = { libraryId ->
            val liked by remember(libraryId) { model.likedFlow(libraryId) }.collectAsStateWithLifecycle(false)
            LikeButton(liked) { model.toggleLike(libraryId) }
        },
    )
}

@Composable
private fun LikeButton(liked: Boolean, onToggle: () -> Unit) {
    // The heart beats once as a song is liked.
    val pulse = rememberIconAccent(IconAccent.Pulse)
    Box(
        Modifier
            .size(TitleButtonSize)
            .clickable(interactionSource = null, indication = null, role = Role.Button) {
                if (!liked) pulse.play()
                onToggle()
            }
            .semantics {
                contentDescription = "Like"
                stateDescription = if (liked) "In Liked songs" else "Not in Liked songs"
            },
        contentAlignment = Alignment.Center,
    ) {
        TitleHeart(liked, pulse)
    }
}

@Composable
private fun Progress(now: NowPlaying, model: PlayerViewModel, onOpenSpeed: () -> Unit) {
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val songKey = now.playbackKey
    // The line is never wider than the window.
    val position = rememberPositionMs(
        now,
        model::positionMs,
        lengthPx = LocalWindowInfo.current.containerSize.width.toFloat(),
        timeEvents = model.timeEvents,
    )
    val duration = now.durationMs.coerceAtLeast(0)
    // The line moves on each half pixel, but the times only change once a
    // second, so only they recompose, and only then.
    val playedSeconds by remember(duration) {
        derivedStateOf { (position.longValue.coerceIn(0, duration) / 1000).toInt() }
    }
    val times = OctoType.caption.copy(fontFeatureSettings = "tnum")
    LineSlider(
        fraction = { now.fractionAt(position.longValue) },
        onSeek = { fraction ->
            val target = (fraction * now.durationMs).toLong()
            position.longValue = target
            model.seekTo(target)
        },
        color = LocalContentColor.current,
        trackColor = LocalContentColor.current.copy(alpha = 0.24f),
        resetKey = songKey,
        touchHeight = 40.dp,
    )
    Layout(
        content = {
            Text(playedSeconds.asClock(), style = times, color = mutedInk)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The speed, only while it is not normal. A tap opens its sheet,
                // anchored away from QualityBadge expansion so it never shifts.
                if (prefs.speed != 1f) SpeedMark(prefs.speed, onOpenSpeed)
                Text(
                    "-" + ((duration / 1000).toInt() - playedSeconds).coerceAtLeast(0).asClock(),
                    style = times,
                    color = mutedInk,
                )
            }
            now.quality?.let { QualityBadge(it, Modifier) }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = measurables[0].measure(loose)
        val end = measurables[1].measure(loose)
        val gapPad = 8.dp.roundToPx()
        val maxCenterW = (constraints.maxWidth - start.width - end.width - gapPad * 2).coerceAtLeast(1)
        val badge = measurables.getOrNull(2)?.measure(loose.copy(maxWidth = maxCenterW))
        val minH = 32.dp.roundToPx()
        val h = maxOf(minH, start.height, end.height, badge?.height ?: 0)
        val w = constraints.maxWidth
        layout(w, h) {
            start.placeRelative(0, (h - start.height) / 2)
            end.placeRelative(w - end.width, (h - end.height) / 2)
            badge?.let {
                val minX = start.width + gapPad
                val maxX = (w - end.width - gapPad - it.width).coerceAtLeast(minX)
                val x = ((w - it.width) / 2).coerceIn(minX, maxX)
                it.placeRelative(x, (h - it.height) / 2)
            }
        }
    }
}

// What kind of file is playing, as a small glazed label: a waveform mark
// and "LOSSLESS" or "HI-RES" for lossless files, or just the format, like
// "OPUS". A tap shows everything, like "FLAC · 24-bit · 48 kHz", for a few
// seconds.
@Composable
private fun QualityBadge(quality: AudioQuality, modifier: Modifier) {
    var open by remember(quality) { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open) {
            delay(4_000)
            open = false
        }
    }
    Box(
        modifier
            .heightIn(min = 32.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button) { open = !open }
            .clearAndSetSemantics { contentDescription = "${quality.label}, ${quality.full}" },
        contentAlignment = Alignment.Center,
    ) {
        Glaze(
            Modifier.height(24.dp),
            backdrop = LocalHaze.current,
            film = GlazeClearFilm,
            picture = LocalGlassBackdrop.current,
        ) {
            Row(
                Modifier.animateContentSize(spring(0.8f, 400f)).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (quality.lossless) {
                    Icon(
                        painterResource(OctoIcons.Lossless),
                        contentDescription = null,
                        tint = LocalContentColor.current,
                        modifier = Modifier.padding(end = 5.dp).size(13.dp),
                    )
                }
                Text(
                    if (open) quality.full else quality.label.uppercase(),
                    style = if (open) BadgeDetail else BadgeLabel,
                    color = LocalContentColor.current,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// A small "1.25x" beside the quality label while music plays at another speed.
@Composable
private fun SpeedMark(speed: Float, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 32.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp)
            .semantics { contentDescription = "Playback speed ${speedLabel(speed)}" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            speedLabel(speed),
            style = BadgeLabel.copy(fontFeatureSettings = "tnum", letterSpacing = 0.sp),
            color = LocalContentColor.current,
            maxLines = 1,
        )
    }
}

private val BadgeLabel = OctoType.caption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
private val BadgeDetail = OctoType.caption.copy(fontSize = 11.sp)

@Composable
private fun Transport(now: NowPlaying, model: PlayerViewModel, calm: Boolean) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val live = now.live
        if (live != null) {
            // A station stops and plays again live; Back and Next change
            // station, while there are others in its list, up to its ends.
            val lineup = live.lineup
            if (lineup.shows) {
                TransportButton(OctoIcons.Previous, "Previous station", 44.dp, model::previous, nudge = (-8).dp, enabled = lineup.hasPrevious, calm = calm)
            }
            TransportButton(
                if (now.playWhenReady) LiveStopIcon else OctoIcons.Play,
                if (now.playWhenReady) "Stop" else "Play",
                56.dp,
                model::togglePlayPause,
                calm = calm,
            )
            if (lineup.shows) {
                TransportButton(OctoIcons.Next, "Next station", 44.dp, model::next, nudge = 8.dp, enabled = lineup.hasNext, calm = calm)
            }
        } else {
            TransportButton(OctoIcons.Previous, "Previous", 44.dp, model::previous, nudge = (-8).dp, calm = calm)
            TransportButton(
                if (now.isPlaying) OctoIcons.Pause else OctoIcons.Play,
                if (now.isPlaying) "Pause" else "Play",
                56.dp,
                model::togglePlayPause,
                calm = calm,
            )
            TransportButton(OctoIcons.Next, "Next", 44.dp, model::next, nudge = 8.dp, calm = calm)
        }
    }
}

// The phone's media volume, quiet on the left and loud on the right. It
// follows the volume buttons too.
@Composable
private fun Volume(model: PlayerViewModel) {
    val volume by model.volume.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(OctoIcons.VolumeDown), contentDescription = null, tint = mutedInk, modifier = Modifier.size(20.dp))
        LineSlider(
            fraction = { volume },
            onSeek = model::setVolume,
            live = true,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp)
                .semantics { contentDescription = "Volume" },
            color = LocalContentColor.current.copy(alpha = 0.85f),
            trackColor = LocalContentColor.current.copy(alpha = 0.24f),
        )
        Icon(painterResource(OctoIcons.VolumeUp), contentDescription = null, tint = mutedInk, modifier = Modifier.size(20.dp))
    }
}

// A play control that answers the finger: it gives a little under a press
// and springs back, back and next nudge the way they go, and play and pause
// pop from one to the other.
@Composable
private fun TransportButton(
    @DrawableRes icon: Int,
    description: String,
    iconSize: Dp,
    onClick: () -> Unit,
    nudge: Dp = 0.dp,
    enabled: Boolean = true,
    calm: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(
        if (pressed && !calm) 0.82f else 1f,
        if (calm) snap() else spring(0.45f, 600f),
        label = "press",
    )
    val shift = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .size(72.dp)
            .alpha(if (enabled) 1f else 0.3f)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) {
                onClick()
                if (nudge != 0.dp && !calm) {
                    scope.launch {
                        shift.animateTo(1f, tween(90))
                        shift.animateTo(0f, spring(0.5f, 400f))
                    }
                }
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = icon,
            transitionSpec = {
                if (calm) {
                    fadeIn(snap()) togetherWith fadeOut(snap())
                } else {
                    (fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.6f)) togetherWith
                        (fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.6f))
                }
            },
            label = "transport icon",
        ) { shown ->
            Icon(
                painterResource(shown),
                contentDescription = null,
                tint = LocalContentColor.current,
                modifier = Modifier
                    .size(iconSize)
                    .graphicsLayer {
                        scaleX = press
                        scaleY = press
                        translationX = shift.value * nudge.toPx()
                    },
            )
        }
    }
}

// What a screen reader offers to close the player with. There is no close
// button: the player closes on back and by pulling it down, and this action
// sits on the song's name, the album's and the small player's song.
internal const val CLOSE_PLAYER = "Close player"

internal fun closePlayerActions(onClose: () -> Unit): List<CustomAccessibilityAction> =
    listOf(
        CustomAccessibilityAction(CLOSE_PLAYER) {
            onClose()
            true
        },
    )

internal fun Modifier.closesPlayer(onClose: () -> Unit): Modifier = semantics { customActions = closePlayerActions(onClose) }

// One of the buttons under the controls: a plain icon, bright white and
// glowing while its setting is on and dimmed while off, the way the
// progress line glows where it has played.
@Composable
private fun ActionButton(
    @DrawableRes icon: Int,
    description: String,
    on: Boolean,
    onClick: () -> Unit,
    state: String? = null,
) {
    Box(
        Modifier
            .size(44.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                stateDescription = state ?: if (on) "On" else "Off"
            },
        contentAlignment = Alignment.Center,
    ) {
        GlowIcon(
            painterResource(icon),
            tint = if (on) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.45f),
            lit = on,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun SleepCircle(model: PlayerViewModel, onClick: () -> Unit) {
    val sleep by model.sleep.collectAsStateWithLifecycle()
    val minutes = (sleep as? SleepState.Counting)?.let { ((it.remainingMs + 59_999) / 60_000).toInt() }
    Box {
        ActionButton(
            icon = OctoIcons.SleepTimer,
            description = "Sleep timer",
            on = sleep != SleepState.Off,
            state = when {
                minutes != null -> "$minutes min left"
                else -> sleepSummary(sleep)
            },
            onClick = onClick,
        )
        if (minutes != null) {
            GlazeInset(
                fill = AccentFill,
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-4).dp)
                    .height(18.dp)
                    .clearAndSetSemantics { },
            ) {
                Text(
                    "$minutes",
                    style = OctoType.caption.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        }
    }
}

// Light status and navigation icons while the player is open (dark ones
// over a light background), whatever the rest of the app uses, given up
// when it closes. The root draws the bars; this only asks. The status icons
// can follow something else at the top (`darkStatus`, a tall loop's top).
@Composable
private fun LightOnDarkBars(darkIcons: Boolean, darkStatus: Boolean = darkIcons) {
    val request = LocalBarRequest.current
    DisposableEffect(darkIcons, darkStatus) {
        request.value = BarWish(statusLight = darkStatus, navigationLight = darkIcons)
        onDispose { request.value = null }
    }
}

// The song's name in the player.
private val TitleStyle = OctoType.headings.title.copy(fontWeight = FontWeight.Bold)

// The room between the player's content and the screen's sides.
private val PlayerSideMargin = 24.dp

// How far the artist line sits up into the room under the name, so the two
// read as one: inside the name's line spacing, clear of its descenders.
private val ArtistRaise = 3.dp

// Draws the line `by` higher and takes that much less room below.
private fun Modifier.raised(by: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val up = by.roundToPx()
    layout(placeable.width, (placeable.height - up).coerceAtLeast(0)) { placeable.place(0, -up) }
}
