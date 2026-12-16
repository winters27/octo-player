package app.winters.octo.ui.nav

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import app.winters.octo.ui.common.SongTitle
import app.winters.octo.ui.connect.LocalRemoteStripSpace
import app.winters.octo.ui.connect.StripGap
import app.winters.octo.ui.common.fadingMarquee
import app.winters.octo.ui.common.LocalReduceMotion
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.design.FloatingGlaze
import app.winters.octo.design.GlazeSelected
import app.winters.octo.design.GlazeTint
import app.winters.octo.design.LocalLookKit
import app.winters.octo.design.OctoColors
import app.winters.octo.ui.material.MaterialBar
import app.winters.octo.ui.material.MaterialTab
import app.winters.octo.ui.material.materialDockHeight
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.NowPlaying
import app.winters.octo.player.LiveStopIcon
import app.winters.octo.player.fractionAt
import app.winters.octo.player.rememberPositionMs
import app.winters.octo.ui.common.Artwork
import app.winters.octo.ui.common.AxisDrag
import app.winters.octo.ui.common.SwipeSkip
import app.winters.octo.ui.common.detectAxisDrags
import app.winters.octo.ui.common.isOutsideLibrary
import app.winters.octo.ui.common.swipeSkip
import app.winters.octo.ui.common.swipeUp
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// A tab: its icon, the filled icon it shows while selected, and its localized key.
private class Tab(
    @DrawableRes val icon: Int,
    @DrawableRes val selectedIcon: Int,
    val labelKey: String,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
) {
    val label: String get() = OctoStrings.t(labelKey)
}

private val tabs = listOf(
    Tab(OctoIcons.Home, OctoIcons.HomeSelected, "nav.home"),
    Tab(OctoIcons.Search, OctoIcons.SearchSelected, "nav.search"),
    Tab(OctoIcons.Library, OctoIcons.LibrarySelected, "nav.library", scaleX = 1.02f, scaleY = 1.10f),
    Tab(OctoIcons.Settings, OctoIcons.SettingsSelected, "nav.settings"),
)

val BarHeight = 56.dp

// The space between the bar and the bottom of the screen.
val BarBottomGap = 14.dp
private val TabIconSize = 23.dp
private val Gap = 10.dp

@Composable
fun barTop(): Dp = (if (LocalLookKit.current != null) materialDockHeight() else BarBottomGap + BarHeight) + LocalRemoteStripSpace.current

// How often a progress ring round a small artwork steps while playing.
const val RingStepMs = 1_000L

// What the bar's buttons do.
@Immutable
class BarActions(
    val onSelect: (Int) -> Unit,
    val onRoundButton: () -> Unit,
    val onShowTabs: () -> Unit,
    val onOpenPlayer: () -> Unit,
    val onPrevious: () -> Unit,
    val onPlayPause: () -> Unit,
    val onNext: () -> Unit,
)

private class BarWidth {
    var fullTabsPx = 0
}

// The floating bar. It has two shapes: tabs on the left with a round
// now-playing button, or, once that button is tapped, the tabs folded into
// one circle and the button grown into a small player.
@Composable
fun BottomBar(
    haze: HazeState,
    selected: Int,
    now: NowPlaying,
    positionMs: () -> Long,
    playerShown: Boolean,
    actions: BarActions,
    artModifier: Modifier,
    artShape: Shape,
    modifier: Modifier = Modifier,
    // The glass's film, which can carry a trace of the song's colour.
    film: Color = GlazeTint,
    // The tabs carrying a small dot, by index, each with what it means.
    marks: Map<Int, String> = emptyMap(),
    // Docked above the bar in either look while another device is
    // controlled (Octo Connect), whether or not the bar shows the player.
    strip: (@Composable (Modifier) -> Unit)? = null,
) {
    if (LocalLookKit.current != null) {
        val shown = rememberPositionMs(now, positionMs, everyMs = RingStepMs)
        val swipe = rememberBarSwipe(hasSong = now.trackId != null, actions)
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            strip?.invoke(Modifier.padding(start = 12.dp, end = 12.dp, bottom = StripGap).widthIn(max = 520.dp))
            MaterialBar(
                tabs.mapIndexed { index, tab -> MaterialTab(tab.icon, tab.selectedIcon, tab.label, marks[index]) },
                selected,
                now,
                progress = { now.fractionAt(shown.longValue) },
                actions,
                artModifier,
                gestures = swipe.gestures,
                follow = swipe.follow,
            )
        }
        return
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        strip?.invoke(Modifier.padding(start = 20.dp, end = 20.dp, bottom = StripGap).widthIn(max = 520.dp))
        OctoBar(haze, selected, now, positionMs, playerShown, actions, artModifier, artShape, film, marks)
    }
}

@Composable
private fun OctoBar(
    haze: HazeState,
    selected: Int,
    now: NowPlaying,
    positionMs: () -> Long,
    playerShown: Boolean,
    actions: BarActions,
    artModifier: Modifier,
    artShape: Shape,
    film: Color,
    marks: Map<Int, String>,
) {
    val modifier: Modifier = Modifier
    val calm = LocalReduceMotion.current
    val target = if (playerShown) 1f else 0f
    val currentTarget = rememberUpdatedState(target)
    val grownAnim = remember { Animatable(target) }
    var settling by remember { mutableStateOf(false) }
    LaunchedEffect(playerShown, calm) {
        val goal = if (playerShown) 1f else 0f
        if (grownAnim.value == goal && !grownAnim.isRunning) return@LaunchedEffect
        settling = true
        try {
            if (calm) grownAnim.snapTo(goal) else grownAnim.animateTo(goal, spring(0.75f, 200f))
        } finally {
            settling = false
        }
    }
    val grown = grownAnim.asState()
    val morphing by remember { derivedStateOf { settling || grownAnim.value != currentTarget.value } }
    // The ring round the button is the only thing here that moves with the
    // song, a pixel or two a second, so it steps once a second, with the
    // glow behind the page.
    val position = rememberPositionMs(now, positionMs, everyMs = RingStepMs)
    val progress = { now.fractionAt(position.longValue) }
    val swipe = rememberBarSwipe(hasSong = now.trackId != null, actions)
    val barWidth = remember { BarWidth() }

    Layout(
        content = {
            TabBar(haze, selected, { grown.value }, playerShown, morphing, { barWidth.fullTabsPx }, Modifier, actions, film, marks)
            FloatingGlaze(
                haze,
                swipe.gestures,
                film = film,
            ) {
                if (!playerShown || morphing) {
                    Box(
                        Modifier
                            .size(BarHeight)
                            .then(swipe.follow)
                            .graphicsLayer { alpha = (1f - grown.value).coerceIn(0f, 1f) }
                            .then(
                                if (!playerShown) {
                                    Modifier
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            role = Role.Button,
                                            onClickLabel = if (now.trackId != null) OctoStrings.t("player.show_controls") else null,
                                            onClick = actions.onRoundButton,
                                        )
                                        .semantics {
                                            contentDescription = nowPlayingWords(now)
                                            nowPlayingState(now).takeIf(String::isNotEmpty)?.let { stateDescription = it }
                                        }
                                } else {
                                    Modifier.clearAndSetSemantics { }
                                },
                            ),
                    ) {
                        NowPlayingFace(now, progress)
                    }
                }
                if (playerShown || morphing) {
                    PlayerCapsule(
                        now,
                        progress,
                        fullWidthPx = { barWidth.fullTabsPx },
                        artModifier = artModifier,
                        artShape = artShape,
                        actions = actions,
                        enabled = playerShown,
                        modifier = Modifier.matchParentSize().clip(CircleShape).graphicsLayer { alpha = grown.value.coerceIn(0f, 1f) },
                        follow = swipe.follow,
                    )
                }
            }
        },
        modifier = modifier
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = BarBottomGap)
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .height(BarHeight),
    ) { measurables, constraints ->
        val totalPx = constraints.maxWidth
        val barPx = BarHeight.roundToPx()
        val gapPx = Gap.roundToPx()
        val fullTabsPx = (totalPx - barPx - gapPx).coerceAtLeast(barPx)
        barWidth.fullTabsPx = fullTabsPx
        val tabsWidthPx = lerp(fullTabsPx.toFloat(), barPx.toFloat(), grown.value).roundToInt().coerceIn(barPx, fullTabsPx)
        val rightWidthPx = (totalPx - tabsWidthPx - gapPx).coerceIn(barPx, fullTabsPx)
        val tabPlaceable = measurables[0].measure(Constraints.fixed(tabsWidthPx, barPx))
        val rightPlaceable = measurables[1].measure(Constraints.fixed(rightWidthPx, barPx))
        layout(totalPx, barPx) {
            tabPlaceable.placeRelative(0, 0)
            rightPlaceable.placeRelative(tabsWidthPx + gapPx, 0)
        }
    }
}

// The glaze across the whole bar, with the selected tab marked by a darker
// pill that glides between tabs. Folded, it is one glazed circle showing the
// current tab, which unfolds the tabs again.
@Composable
private fun TabBar(
    haze: HazeState,
    selected: Int,
    folded: () -> Float,
    isFolded: Boolean,
    morphing: Boolean,
    fullWidthPx: () -> Int,
    modifier: Modifier,
    actions: BarActions,
    film: Color,
    marks: Map<Int, String>,
) {
    FloatingGlaze(
        haze,
        modifier
            .fillMaxHeight()
            .then(
                if (isFolded) {
                    Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = actions.onShowTabs,
                        )
                        .semantics { contentDescription = OctoStrings.t("player.show_tabs") }
                } else {
                    Modifier
                },
            ),
        film = film,
    ) {
        val calm = LocalReduceMotion.current
        val selectedPos = remember { Animatable(selected.toFloat()) }
        LaunchedEffect(selected, calm) {
            if (calm) selectedPos.snapTo(selected.toFloat()) else selectedPos.animateTo(selected.toFloat(), spring(dampingRatio = 0.8f, stiffness = 350f))
        }
        val selectedPosState = selectedPos.asState()
        val accentColor = OctoColors.Accent
        val primaryColor = OctoColors.TextPrimary
        val foldedTab = tabs[selected]
        val foldedPainter = octoIcon(foldedTab.selectedIcon)
        Box(Modifier.matchParentSize().clip(CircleShape)) {
            if (!isFolded || morphing) {
                GlazeSelected(
                    Modifier
                        .layout { measurable, _ ->
                            val f = folded().coerceIn(0f, 1f)
                            val full = fullWidthPx().coerceAtLeast(1).toFloat()
                            val pad = 6.dp.toPx()
                            val capW = 62.dp.toPx()
                            val barH = BarHeight.toPx()
                            val column = (full - pad * 2f) / tabs.size
                            val capsuleX = pad + column * selectedPosState.value + (column - capW) / 2f
                            val glazeX = lerp(capsuleX, 0f, f)
                            val pillW = lerp(capW, barH, f).roundToInt().coerceAtLeast(1)
                            val pillH = lerp(44.dp.toPx(), barH, f).roundToInt().coerceAtLeast(1)
                            val placeable = measurable.measure(Constraints.fixed(pillW, pillH))
                            layout(placeable.width, placeable.height) {
                                placeable.placeRelative(glazeX.roundToInt(), (barH.roundToInt() - pillH) / 2)
                            }
                        }
                        .graphicsLayer { alpha = 1f - folded().coerceIn(0f, 1f) },
                )
            }
            if (!isFolded || morphing) {
                // Laid out at full width and clipped, so the tabs slide under
                // the folding edge instead of squeezing together.
                Row(
                    Modifier
                        .layout { measurable, constraints ->
                            val full = fullWidthPx().coerceAtLeast(1)
                            val placeable = measurable.measure(constraints.copy(minWidth = full, maxWidth = full))
                            layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(0, 0) }
                        }
                        .fillMaxHeight()
                        .padding(horizontal = 6.dp)
                        .graphicsLayer { alpha = 1f - folded().coerceIn(0f, 1f) }
                        .then(if (isFolded) Modifier.clearAndSetSemantics { } else Modifier),
                ) {
                    tabs.forEachIndexed { index, tab ->
                        TabButton(
                            tab,
                            selected = index == selected,
                            // While folding, the selected icon rides the glaze instead.
                            // The spring overshoots a little past open (below 0), so
                            // "open" is anything at or under 0; testing for exactly 0
                            // hid both copies of the icon for that moment.
                            folded = folded,
                            enabled = !isFolded,
                            // On the tab in front, its page shows what waits instead.
                            mark = marks[index]?.takeIf { index != selected },
                            modifier = Modifier.weight(1f),
                        ) { actions.onSelect(index) }
                    }
                }
            }
            if (isFolded || morphing) {
                Box(
                    Modifier
                        .layout { measurable, _ ->
                            val f = folded().coerceIn(0f, 1f)
                            val full = fullWidthPx().coerceAtLeast(1).toFloat()
                            val pad = 6.dp.toPx()
                            val capW = 62.dp.toPx()
                            val barH = BarHeight.toPx()
                            val iconPx = TabIconSize.roundToPx()
                            val column = (full - pad * 2f) / tabs.size
                            val capsuleX = pad + column * selectedPosState.value + (column - capW) / 2f
                            val glazeX = lerp(capsuleX, 0f, f)
                            val pillW = lerp(capW, barH, f)
                            val x = (glazeX + (pillW - iconPx) / 2f).roundToInt()
                            val y = (barH.roundToInt() - iconPx) / 2
                            val placeable = measurable.measure(Constraints.fixed(iconPx, iconPx))
                            layout(placeable.width, placeable.height) { placeable.placeRelative(x, y) }
                        }
                        .drawBehind {
                            val f = folded().coerceIn(0f, 1f)
                            if (f > 0f) {
                                val tint = lerp(accentColor, primaryColor, f)
                                scale(scaleX = foldedTab.scaleX, scaleY = foldedTab.scaleY) {
                                    with(foldedPainter) { draw(size, colorFilter = ColorFilter.tint(tint)) }
                                }
                            }
                        },
                )
            }
        }
    }
}

@Composable
private fun TabButton(
    tab: Tab,
    selected: Boolean,
    folded: () -> Float,
    enabled: Boolean,
    mark: String?,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val tint by animateColorAsState(
        // White by default so every tab reads clearly; the selected one takes
        // the accent, set in its darker pill.
        if (selected) OctoColors.Accent else OctoColors.TextPrimary,
        label = "tab tint",
    )
    Box(
        modifier
            .fillMaxHeight()
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val label = tab.label
        Box(
            Modifier
                .size(TabIconSize)
                .graphicsLayer {
                    alpha = if (selected && folded() > 0f) 0f else 1f
                    scaleX = tab.scaleX
                    scaleY = tab.scaleY
                },
        ) {
            Icon(
                octoIcon(if (selected) tab.selectedIcon else tab.icon),
                contentDescription = when {
                    !enabled -> null
                    mark != null -> "$label, $mark"
                    else -> label
                },
                tint = tint,
                modifier = Modifier.matchParentSize(),
            )
            // A small dot on the icon's corner while something waits there.
            if (mark != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-2).dp)
                        .size(7.dp)
                        .background(OctoColors.Accent, CircleShape),
                )
            }
        }
    }
}

// The small player: artwork with its progress ring (breathing while
// paused), the song, and back, play and next. Tapping anywhere else opens the full player; so does a
// swipe up, and a swipe sideways skips.
@Composable
private fun PlayerCapsule(
    now: NowPlaying,
    progress: () -> Float,
    fullWidthPx: () -> Int,
    artModifier: Modifier,
    artShape: Shape,
    actions: BarActions,
    modifier: Modifier,
    follow: Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier.then(
            if (enabled) {
                Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = OctoStrings.t("player.open"),
                    onClick = actions.onOpenPlayer,
                )
            } else {
                Modifier.clearAndSetSemantics { }
            },
        ),
    ) {
        Row(
            Modifier
                .layout { measurable, constraints ->
                    val full = fullWidthPx().coerceAtLeast(1)
                    val placeable = measurable.measure(constraints.copy(minWidth = full, maxWidth = full))
                    layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(0, 0) }
                }
                .fillMaxHeight()
                .then(follow)
                .padding(start = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                Artwork(now.artwork, 36.dp, artModifier, shape = artShape, outside = isOutsideLibrary(now.trackId))
                ProgressRing(progress, paused = isPaused(now), modifier = Modifier.matchParentSize().padding(1.dp), whole = now.live != null)
            }
            // A title too long for the bar scrolls through and fades softly
            // at its edges, as the full player's does, rather than being cut.
            Column(
                Modifier.weight(1f).padding(start = 10.dp, end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SongTitle(
                    now.title.orEmpty(),
                    explicit = now.explicit,
                    style = OctoType.label,
                    color = OctoColors.TextPrimary,
                    titleModifier = Modifier.fadingMarquee(now.trackId, scroll = !LocalReduceMotion.current),
                    overflow = TextOverflow.Clip,
                )
                Text(
                    // While a play starts, the words say so in the artist's place.
                    now.starting ?: now.artist.orEmpty(),
                    style = OctoType.caption.copy(fontSize = 11.sp),
                    color = OctoColors.TextMuted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.fadingMarquee(now.trackId, scroll = false),
                )
            }
            val live = now.live
            if (live == null) {
                CapsuleButton(OctoIcons.Previous, OctoStrings.t("player.previous"), actions.onPrevious, clickable = enabled)
                CapsuleButton(if (now.isPlaying) OctoIcons.Pause else OctoIcons.Play, OctoStrings.t(if (now.isPlaying) "player.pause" else "player.play"), actions.onPlayPause, clickable = enabled)
                CapsuleButton(OctoIcons.Next, OctoStrings.t("player.next"), actions.onNext, clickable = enabled)
            } else {
                // A station stops rather than pauses; Back and Next change
                // station, while there is more than one to change to.
                val lineup = live.lineup
                if (lineup.shows) CapsuleButton(OctoIcons.Previous, OctoStrings.t("player.previous_station"), actions.onPrevious, enabled = lineup.hasPrevious, clickable = enabled)
                CapsuleButton(if (now.playWhenReady) LiveStopIcon else OctoIcons.Play, OctoStrings.t(if (now.playWhenReady) "player.stop" else "player.play"), actions.onPlayPause, clickable = enabled)
                if (lineup.shows) CapsuleButton(OctoIcons.Next, OctoStrings.t("player.next_station"), actions.onNext, enabled = lineup.hasNext, clickable = enabled)
            }
        }
    }
}

@Composable
private fun CapsuleButton(
    @DrawableRes icon: Int,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    clickable: Boolean = true,
) {
    Box(
        Modifier
            .width(36.dp)
            .fillMaxHeight()
            .then(
                if (clickable) {
                    Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                            onClick = onClick,
                        )
                        .semantics { contentDescription = description }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            octoIcon(icon),
            contentDescription = null,
            tint = if (enabled) OctoColors.TextPrimary else OctoColors.TextPrimary.copy(alpha = 0.3f),
            modifier = Modifier.size(28.dp),
        )
    }
}

// Swipes on the round button and the small player: sideways skips (left to
// the next song, right to the one before), and up opens the full player.
// Taps still go to the buttons. `gestures` goes on the glass, which stays
// put; `follow` goes on what is inside it, which leans a little with the
// finger.
private class BarSwipe(val gestures: Modifier, val follow: Modifier)

@Composable
private fun rememberBarSwipe(hasSong: Boolean, actions: BarActions): BarSwipe {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(actions)
    // How far the finger has gone, sideways and up, in pixels.
    var sideways by remember { mutableFloatStateOf(0f) }
    var up by remember { mutableFloatStateOf(0f) }
    val follow = Modifier.graphicsLayer {
        translationX = sideways * 0.3f
        translationY = up * 0.3f
    }
    if (!hasSong) return BarSwipe(Modifier, follow)
    val gestures = Modifier.pointerInput(Unit) {
        val skipAt = 56.dp.toPx()
        val openAt = 28.dp.toPx()
        val fling = 700.dp.toPx()
        var armed = false
        // A tick when the finger passes the point where letting go acts.
        fun mark(past: Boolean) {
            if (past != armed) {
                armed = past
                if (past) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            }
        }
        fun settle(set: (Float) -> Unit, from: Float) {
            armed = false
            scope.launch { animate(from, 0f, animationSpec = spring(0.8f, 400f)) { value, _ -> set(value) } }
        }
        detectAxisDrags(
            horizontal = AxisDrag(
                onMove = { offset ->
                    sideways = offset
                    mark(abs(offset) >= skipAt)
                },
                onEnd = { offset, velocity ->
                    when (swipeSkip(offset, velocity, skipAt, fling)) {
                        SwipeSkip.Next -> current.onNext()
                        SwipeSkip.Previous -> current.onPrevious()
                        SwipeSkip.Stay -> Unit
                    }
                    settle({ sideways = it }, sideways)
                },
            ),
            vertical = AxisDrag(
                onMove = { offset ->
                    up = offset.coerceAtMost(0f)
                    mark(offset <= -openAt)
                },
                onEnd = { offset, velocity ->
                    if (swipeUp(offset, velocity, openAt, fling)) {
                        armed = false
                        up = 0f
                        current.onOpenPlayer()
                    } else {
                        settle({ up = it }, up)
                    }
                },
            ),
        )
    }
    return BarSwipe(gestures, follow)
}
