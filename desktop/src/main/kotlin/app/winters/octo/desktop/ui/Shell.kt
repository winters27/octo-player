package app.winters.octo.desktop.ui

import androidx.compose.animation.core.Animatable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.lerp
import app.winters.octo.design.LocalReduceMotion
import app.winters.octo.design.OctoEasing
import app.winters.octo.design.SettingsSize
import app.winters.octo.health.noLoneWord
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.pages.SettingsList
import app.winters.octo.desktop.pages.capsMiddle
import androidx.compose.ui.layout.FirstBaseline
import app.winters.octo.desktop.pages.settingsListNeeds
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.winters.octo.design.LocalFocusVisibility
import app.winters.octo.design.OctoDuration
import app.winters.octo.design.motionScale
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.winters.octo.theme.keyForTheme
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import app.winters.octo.ui.downloads.onTheWayCount
import app.winters.octo.design.AccentAction
import app.winters.octo.design.Ambience
import app.winters.octo.design.ControlHeight
import app.winters.octo.design.Corner
import app.winters.octo.design.FloatingGlaze
import app.winters.octo.design.IslandFilm
import app.winters.octo.design.IslandFrost
import app.winters.octo.design.IslandSaturation
import app.winters.octo.design.FrameSize
import app.winters.octo.design.GlassField
import app.winters.octo.design.HoldLook
import app.winters.octo.design.IconAction
import app.winters.octo.design.IconSize
import app.winters.octo.design.LocalPopups
import app.winters.octo.design.LocalWindowFocused
import app.winters.octo.design.MenuFilm
import app.winters.octo.design.MenuFrost
import app.winters.octo.design.MenuShape
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.OverArt
import app.winters.octo.design.PopupLayer
import app.winters.octo.design.Space
import app.winters.octo.design.TextAction
import app.winters.octo.design.Txt
import app.winters.octo.design.chromeFilm
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.setLibraryOnly
import app.winters.octo.discovery.LIBRARY_ONLY_SETTING
import app.winters.octo.desktop.NoticeAction
import app.winters.octo.desktop.actionFor
import app.winters.octo.desktop.library.CoverArrivals
import app.winters.octo.desktop.library.CoverRevisions
import app.winters.octo.desktop.library.LocalCovers
import app.winters.octo.desktop.library.coverPicture
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.nav.Visit
import app.winters.octo.desktop.pages.LiveRadioPage
import app.winters.octo.desktop.pages.AlbumPage
import app.winters.octo.desktop.pages.AlbumsPage
import app.winters.octo.desktop.pages.ArtistPage
import app.winters.octo.desktop.pages.ChartsPage
import app.winters.octo.desktop.pages.FamilyPage
import app.winters.octo.desktop.pages.ArtistsPage
import app.winters.octo.desktop.pages.FavouritesPage
import app.winters.octo.desktop.pages.FolderPage
import app.winters.octo.desktop.pages.FoldersPage
import app.winters.octo.desktop.pages.GenrePage
import app.winters.octo.desktop.pages.GenresPage
import app.winters.octo.desktop.pages.HistoryPage
import app.winters.octo.desktop.pages.ImportPage
import app.winters.octo.desktop.pages.LibraryHealthPage
import app.winters.octo.desktop.pages.LiveListPage
import app.winters.octo.desktop.pages.NewLiveListPage
import app.winters.octo.desktop.pages.HomePage
import app.winters.octo.desktop.pages.PlaylistPage
import app.winters.octo.desktop.pages.RecentlyAddedPage
import app.winters.octo.desktop.pages.ShelfPage
import app.winters.octo.desktop.pages.SearchPage
import app.winters.octo.desktop.pages.SettingsPage
import app.winters.octo.desktop.pages.SignInPage
import app.winters.octo.desktop.pages.SongsPage
import app.winters.octo.desktop.search.omniPanelPlace
import app.winters.octo.desktop.search.railFieldPlace
import app.winters.octo.desktop.update.FollowUpdatePrompt
import app.winters.octo.desktop.window.Frame
import app.winters.octo.desktop.window.MacLightsLift
import app.winters.octo.desktop.window.macTitleRoom
import app.winters.octo.desktop.window.rememberMacFullScreen
import app.winters.octo.desktop.window.toggleMacFullScreen
import app.winters.octo.desktop.window.EXIT_FULL_SCREEN
import app.winters.octo.desktop.window.LocalAwtWindow
import app.winters.octo.desktop.window.ResizeEdges
import app.winters.octo.desktop.window.TitleBarHeight
import app.winters.octo.desktop.window.TitleStrip
import app.winters.octo.desktop.window.WindowButtons
import app.winters.octo.desktop.window.dragsWindow
import app.winters.octo.player.immersive.WashTuning
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

// The whole window. Behind everything, the window's colours (the playing
// song's, blurred), which the frame frosts. Over them, one frame of dark
// glass: the title bar across the top, the sidebar down the left and the
// side panel down the right when open, meeting at hairlines. The page is
// the one open surface in the middle, with the player floating at its foot;
// the page's lists leave room for it at their end. The full player covers it all when open, with
// the title bar's buttons still over it. `frame` is null when the system
// draws the window's frame.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Shell(app: AppState, frame: Frame?, onClose: () -> Unit) {
    // Frame chrome (title bar, sidebar, side panel) only frosts the ambient
    // glow behind it, so scrolling or fading the page never re-blurs them.
    // Floating surfaces over the page (player bar, pop-ups, menus, notices)
    // frost both the glow and the page through `backdrop`.
    val chromeBackdrop = rememberHazeState()
    val backdrop = rememberHazeState()
    val pointer = remember { PointerSpot() }
    val drag = remember { DragState() }
    val focus = LocalFocusManager.current
    val connection = app.connection
    val key = rememberKeyColour(app)
    val keyboard = LocalFocusVisibility.current
    val parts = remember { FrameFocus() }
    // What had the keyboard before a pop-up opened gets it back after: the
    // part it was in remembers the control, or failing that its first.
    SideEffect {
        app.popups.saveFocus = { parts.last?.let { runCatching { it.saveFocusedChild() } } }
        app.popups.returnFocus = {
            parts.last?.let { last ->
                val target = last.takeIf(parts::isAttached) ?: parts.order(app).lastOrNull(parts::isAttached)
                target?.let { part -> if (!runCatching { part.restoreFocusedChild() }.getOrDefault(false)) runCatching { part.requestFocus() } }
            }
        }
    }
    FollowUpdatePrompt(app)
    CompositionLocalProvider(
        LocalPopups provides app.popups,
        LocalPointer provides pointer,
        LocalCovers provides connection?.client,
        LocalKeyColour provides key,
        LocalDrag provides drag,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(OctoColors.Background)
                // Where the pointer is, for menus, and the mouse's back and
                // forward buttons, before anything else hears them.
                .onPointerEvent(PointerEventType.Move, PointerEventPass.Initial) { pointer.position = it.changes.first().position }
                .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { event ->
                    pointer.position = event.changes.first().position
                    // A click: the mouse is in use, so focus rings rest.
                    keyboard.keyboard = false
                    // A click outside the search box closes its list.
                    if (app.omnibox.open && !app.omnibox.holds(pointer.point.x, pointer.point.y)) {
                        app.omnibox.open = false
                        focus.clearFocus()
                    }
                    if (event.buttons.isBackPressed) app.navigator.back()
                    if (event.buttons.isForwardPressed) app.navigator.forward()
                },
        ) {
            // The full player coming in and going out. Once all the way in it
            // covers the window's colours and the frame whole, so they are
            // neither drawn nor moved under it; they stay composed, and are
            // back the moment it starts to go.
            val player = remember { MutableTransitionState(false) }
            player.targetState = connection != null && app.fullPlayer
            val covered = player.isIdle && player.currentState
            // The title bar and the pop-ups sit over the full player (all the
            // while it fades in or out), which keeps Octo's dark look in
            // every theme.
            val playerShows = player.currentState || player.targetState
            // While the full player shows, the pop-ups frost it, not the
            // window's colours under it.
            val playerBackdrop = rememberHazeState()
            var downloadsBeside by remember { mutableStateOf(true) }
            val shown = LocalWindowShown.current && !covered
            CompositionLocalProvider(LocalWindowShown provides shown) {
                // The colours the glass frosts. Chrome (title bar, sidebar,
                // side panel) reads `chromeBackdrop` alone so page scrolling
                // and swap fades never re-blur the frame. While `covered` is
                // true, detach both hidden Haze sources so no offscreen GPU
                // capture layers or frame observers stay alive under FullPlayer.
                Box(Modifier.fillMaxSize().graphicsLayer().drawnUnless(covered).then(if (covered) Modifier else Modifier.hazeSource(chromeBackdrop))) {
                    Box(Modifier.fillMaxSize().then(if (covered) Modifier else Modifier.hazeSource(backdrop))) {
                        // The sign-in page has a scene of its own.
                        if (connection != null) AmbientGlow(app)
                    }
                }
            }
            // Everything but the pop-ups, as one group the keyboard can come back to.
            Box(Modifier.fillMaxSize().focusRequester(parts.window).focusGroup()) {
                if (connection == null) {
                    // The whole window is the sign-in page, its title bar
                    // over the page's light. A session on the defaults (its
                    // settings file held) opens here, under its banner.
                    SignInPage(app, backdrop, above = { SettingsBanners(app.settings, side = PageSide) })
                } else {
                    CompositionLocalProvider(LocalWindowShown provides shown) {
                        Box(Modifier.fillMaxSize().drawnUnless(covered)) {
                            SignedInFrame(
                                app,
                                chromeBackdrop.takeUnless { covered },
                                backdrop.takeUnless { covered },
                                parts,
                                onDownloadsBeside = { downloadsBeside = it },
                            )
                        }
                    }
                    AnimatedVisibility(player, enter = fadeIn(motionFade()), exit = fadeOut(motionFade())) {
                        OverArt { FullPlayer(app, Modifier.fillMaxSize().hazeSource(playerBackdrop).part(parts, parts.full, app), top = FrameSize.TitleBar) }
                    }
                }
                if (connection != null && app.omnibox.open && !app.fullPlayer) OmniboxOver(app, backdrop)
                OverArt(enabled = playerShows) { Box(Modifier.part(parts, parts.title, app)) { TitleBar(app, frame, onClose) } }
            }
            // A pop-up keeps the look it opened with until it closes.
            val activeBackdrop = if (playerShows && connection != null) playerBackdrop else backdrop
            OverArt(enabled = playerShows) { HoldLook(app.popups.open) { PopupLayer(app.popups, activeBackdrop) } }
            val downloadsDrawer = app.downloads?.takeIf { it.supported == true }
            val downloadRows by (downloadsDrawer?.rows?.collectAsState() ?: remember { mutableStateOf(emptyList()) })
            val downloadsVisible = downloadsDrawer != null && pillShows(app, onTheWayCount(downloadRows))
            val noticeBottom = noticeBottomDp(
                beside = downloadsBeside,
                downloadsVisible = downloadsVisible,
                fullPlayer = playerShows,
                signedIn = connection != null,
                strip = app.stripHeight,
            )
            // Notices live at the top shell layer so they stay visible above
            // the full player, sign-in page, and pop-ups, and clear the
            // downloads pill whenever narrow windows stack it above the bar.
            app.notice?.let {
                val bar = app.playerBarBounds.takeIf { !playerShows && connection != null }
                OverArt(enabled = playerShows) {
                    Notice(
                        it, app.noticeDetail, app.actionFor(it), activeBackdrop,
                        onHover = { over -> app.noticeHovered = over },
                        onClose = { app.notice = null; app.noticeDetail = null; app.noticeHovered = false },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = PageSide, end = PageSide, bottom = noticeBottom)
                            .centeredOn(bar),
                    )
                }
            }
            OverArt(enabled = playerShows) { DragLabel(drag) }
            if (frame != null) ResizeEdges(frame)
        }
    }
}

// The frame's parts, in the order Tab walks them, which is the order they
// are laid out in: the sidebar (search, places, playlists), the page, the
// side panel when open, the player floating at the page's foot, then the
// title bar, and round again. With the full player open only it and the
// title bar take turns; the frame under it is out of reach.
@Stable
internal class FrameFocus {
    val window = FocusRequester()
    val title = FocusRequester()
    val sidebar = FocusRequester()
    val page = FocusRequester()
    val panel = FocusRequester()
    val player = FocusRequester()
    val full = FocusRequester()

    // The part that last had the keyboard.
    var last: FocusRequester? = null
    private val attached = HashSet<FocusRequester>()

    fun attach(requester: FocusRequester) {
        attached.add(requester)
    }

    fun detach(requester: FocusRequester) {
        attached.remove(requester)
    }

    fun isAttached(requester: FocusRequester): Boolean = requester in attached

    fun order(app: AppState): List<FocusRequester> = when {
        app.fullPlayer -> listOf(title, full)
        app.shownPanel != null -> listOf(title, sidebar, page, panel, player)
        else -> listOf(title, sidebar, page, player)
    }
}

// Marks a part of the frame: which part last had the keyboard (so it can
// have it back after a pop-up), and, with the full player open, the frame's
// parts cannot be entered at all. Memoized so recomposing the frame never
// busts skipping on PlayerBar or other children.
@Composable
internal fun Modifier.part(parts: FrameFocus, me: FocusRequester, app: AppState): Modifier {
    DisposableEffect(parts, me) {
        parts.attach(me)
        onDispose { parts.detach(me) }
    }
    val mod = remember(parts, me, app) {
        Modifier
            .onFocusChanged { if (it.hasFocus) parts.last = me }
            .focusRequester(me)
            .focusProperties { onEnter = { if (me !in parts.order(app)) cancelFocusChange() } }
            .focusGroup()
    }
    return this.then(mod)
}

// Draws nothing while `hidden`, keeping what is inside composed and laid out.
private fun Modifier.drawnUnless(hidden: Boolean): Modifier = drawWithContent { if (!hidden) drawContent() }

// Made and measured, but not placed, while `away`: ready to show at once,
// yet not drawn, not in a screen reader's reach, and out of the pointer's
// and the keyboard's. When `collapse` is true, reports zero size while away
// (used for the side panel inside the main Row). Implemented as a stable
// ModifierNodeElement so unchanged frames never re-measure its subtree.
private data class PutAwayElement(val away: Boolean, val collapse: Boolean) : ModifierNodeElement<PutAwayNode>() {
    override fun create() = PutAwayNode(away, collapse)
    override fun update(node: PutAwayNode) {
        val changed = node.away != away || node.collapse != collapse
        node.away = away
        node.collapse = collapse
        if (changed) node.invalidateMeasurement()
    }
}

private class PutAwayNode(var away: Boolean, var collapse: Boolean) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        if (away) {
            if (collapse) return layout(0, 0) {}
            if (constraints.hasFixedWidth && constraints.hasFixedHeight) {
                return layout(constraints.maxWidth, constraints.maxHeight) {}
            }
        }
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) { if (!away) placeable.place(0, 0) }
    }
}

private fun Modifier.putAway(away: Boolean, collapse: Boolean = false): Modifier = this
    .then(if (away) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)
    .then(PutAwayElement(away, collapse))

// How long the sidebar and Settings' list take to trade places; how long
// the face leaving takes to go, and how long the face coming waits before
// it shows, by when the one leaving is all but gone.
private const val SettingsSwapMs = 360
private const val SettingsLeaveMs = 110
private const val SettingsComeAfterMs = 60

// How long the page takes to fade in, and how strongly it shows from its
// first frame, so the page is never empty for a moment.
private const val SettingsPageInMs = 220
private const val SettingsPageFrom = 0.35f

// How the sidebar's place trades the app's sidebar for Settings' list and
// back. Animation values are read only in graphicsLayer and layout phases so
// SignedInFrame never recomposes on animation ticks. Each part moves on from
// where it is, so turning back halfway never jumps. With motion reduced, by
// Calm motion or the system, they trade places at once.
@Stable
private class SettingsSwap(inSettings: Boolean) {
    // How far the slot's width has gone over to the list's: 0 the sidebar's, 1 the list's.
    val width = Animatable(if (inSettings) 1f else 0f)

    // How far each face has gone: 0 shown, 1 gone.
    val sidebarGone = Animatable(if (inSettings) 1f else 0f)
    val listGone = Animatable(if (inSettings) 0f else 1f)

    // How strongly the page shows: 1 all there.
    val page = Animatable(1f)

    // The side the swap last started going to.
    var at by mutableStateOf(inSettings)

    // True while a swap animation is running.
    var animating by mutableStateOf(false)

    // Settled away flags for each face, flipped only once the swap finishes so
    // nothing mutates modifiers or CompositionLocals mid-flight.
    var sidebarSettledAway by mutableStateOf(inSettings)
    var listSettledAway by mutableStateOf(!inSettings)
}

@Composable
private fun rememberSettingsSwap(inSettings: Boolean, widthDiffers: Boolean): SettingsSwap {
    val still = LocalReduceMotion.current
    val swap = remember { SettingsSwap(inSettings) }
    LaunchedEffect(inSettings, still) {
        val leaving = if (inSettings) swap.sidebarGone else swap.listGone
        val coming = if (inSettings) swap.listGone else swap.sidebarGone
        val width = if (inSettings) 1f else 0f
        val changed = swap.at != inSettings
        swap.at = inSettings
        if (still) {
            swap.animating = false
            swap.width.snapTo(width)
            leaving.snapTo(1f)
            coming.snapTo(0f)
            swap.page.snapTo(1f)
            swap.sidebarSettledAway = inSettings
            swap.listSettledAway = !inSettings
            return@LaunchedEffect
        }
        if (!changed) return@LaunchedEffect
        swap.animating = true
        swap.sidebarSettledAway = false
        swap.listSettledAway = false
        swap.page.snapTo(SettingsPageFrom)
        coroutineScope {
            if (widthDiffers) {
                launch { swap.width.animateTo(width, tween(SettingsSwapMs, easing = OctoEasing.Spring)) }
            } else {
                swap.width.snapTo(width)
            }
            launch { leaving.animateTo(1f, tween(SettingsLeaveMs, easing = OctoEasing.Spring)) }
            launch { coming.animateTo(0f, tween(SettingsSwapMs - SettingsComeAfterMs, delayMillis = SettingsComeAfterMs, easing = OctoEasing.Spring)) }
            launch { swap.page.animateTo(1f, tween(SettingsPageInMs, easing = OctoEasing.Spring)) }
        }
        swap.sidebarSettledAway = inSettings
        swap.listSettledAway = !inSettings
        swap.animating = false
    }
    return swap
}

// One face of the sidebar's place, slid `shift` across and drawn at `alpha`
// in the draw/layer phase (zero recomposition per frame). The face on its way
// out is only drawn: a screen reader, the keyboard and the pointer pass it by.
@Composable
private fun Modifier.face(shift: () -> Float, alpha: () -> Float, leaving: Boolean): Modifier {
    val leavingState = rememberUpdatedState(leaving)
    val layer = remember(shift, alpha) {
        Modifier
            .graphicsLayer {
                translationX = shift()
                this.alpha = alpha()
            }
            .drawWithContent {
                if (alpha() > 0f) drawContent()
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (leavingState.value) event.changes.forEach { it.consume() }
                    }
                }
            }
            .focusProperties { onEnter = { if (leavingState.value) cancelFocusChange() } }
            .focusGroup()
    }
    val semanticsMod = if (leaving) remember { Modifier.clearAndSetSemantics { } } else Modifier
    return this.zIndex(if (leaving) 0f else 1f).then(layer).then(semanticsMod)
}

// Where the keyboard goes as Settings takes the sidebar's place or gives it
// back: from the sidebar or the side panel to the page shown in Settings'
// list, and from the list back to the sidebar's Settings row (or its Sound
// row, while Settings shows Sound).
@Stable
internal class SlotFocus {
    val chosen = FocusRequester()
    val settingsRow = FocusRequester()
    val soundRow = FocusRequester()

    // Whether the keyboard is in the sidebar's place, or in the side panel.
    var inSlot = false
    var inPanel = false

    private var was: Boolean? = null
    private var next: FocusRequester? = null

    // Called as the frame is composed, before either face changes, so the
    // keyboard's place is read from before the swap.
    fun swapped(inSettings: Boolean, page: String) {
        val before = was
        was = inSettings
        if (before == null || before == inSettings) return
        next = when {
            inSettings && (inSlot || inPanel) -> chosen
            !inSettings && inSlot -> if (page == SettingsKey.Sound) soundRow else settingsRow
            else -> null
        }
        inPanel = false
    }

    // Moves the keyboard once the face it goes to is there.
    suspend fun handOff() {
        val to = next ?: return
        next = null
        withFrameNanos { }
        runCatching { to.requestFocus() }
    }
}

// The full player's fade: brief, and briefer still with motion reduced.
@Composable
private fun motionFade() = tween<Float>(motionScale().ms(OctoDuration.Neutral))

// Bottom inset of the floating DownloadsPill relative to the page foot.
internal fun downloadsPillBottomDp(beside: Boolean, strip: Dp? = null): Dp =
    if (beside) FrameSize.PlayerGap + (FrameSize.Player - DownloadsPillHeight) / 2
    else FrameSize.PlayerGap + FrameSize.Player + Space.M + bannerRoom(strip)

// The strip above the player, as tall as it was measured while it shows, and the gap over it.
internal fun bannerRoom(strip: Dp?): Dp = if (strip != null) strip + Space.S else Space.None

// Where the strip above the player sits: just over the player.
internal val RemoteBannerBottom: Dp get() = FrameSize.PlayerGap + FrameSize.Player + Space.S

// Bottom inset of top-level Notice toasts so they clear PlayerBar and,
// on narrow windows, a stacked DownloadsPill, and the remote strip when it shows.
internal fun noticeBottomDp(
    beside: Boolean,
    downloadsVisible: Boolean,
    fullPlayer: Boolean,
    signedIn: Boolean,
    strip: Dp? = null,
): Dp = when {
    !signedIn || fullPlayer -> Space.Page
    !beside && downloadsVisible -> downloadsPillBottomDp(beside = false, strip = strip) + DownloadsPillHeight + Space.S
    else -> FrameSize.Player + FrameSize.PlayerGap + Space.M + bannerRoom(strip)
}

// The frame and the page inside it.
@Composable
private fun SignedInFrame(
    app: AppState,
    chromeBackdrop: HazeState?,
    backdrop: HazeState?,
    parts: FrameFocus,
    onDownloadsBeside: (Boolean) -> Unit = {},
) {
    val settings by app.settings.state.collectAsState()
    val saved = settings.frame
    // Widths follow a drag at once, and are saved when it ends.
    var sidebar by remember { mutableStateOf(saved.sidebarWidth.dp) }
    var panelWidth by remember { mutableStateOf(saved.panelWidth.dp) }
    val shade = rememberPageShade(app)
    // Settings draws no side panel; the one open stays composed (put away)
    // and comes back at once on leaving it.
    val panel = app.shownPanel
    val openPanel = app.sidePanel
    LaunchedEffect(panel) {
        if (panel == null && app.panelHasKeyboard) {
            app.panelHasKeyboard = false
            withFrameNanos { }
            parts.page.takeIf(parts::isAttached)?.let { runCatching { it.requestFocus(FocusDirection.Enter) } }
        }
    }
    // The window's width, which decides how the frame shares it (FrameFit.kt).
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val clampedSidebar = sidebar.coerceIn(FrameSize.SidebarMin, FrameSize.SidebarMax)
    val clampedPanel = panelWidth.coerceIn(FrameSize.PanelMin, FrameSize.PanelMax)
    val fit = frameFit(window, clampedSidebar, saved.sidebarRail, if (panel != null) clampedPanel else null)
    val panelFit = if (openPanel != null) frameFit(window, clampedSidebar, saved.sidebarRail, clampedPanel) else null
    // Settings puts its list in the sidebar's place, as wide as the sidebar
    // unless its names need more; the two slide past each other as they
    // trade places, and the slot's width, the page's left edge and the
    // player go with them.
    val inSettings = app.inSettings
    val listFit = settingsFit(window, fit.sidebar, settingsListNeeds(app))
    val shown = if (inSettings) listFit else fit
    val widthDiffers = fit.sidebar != listFit.sidebar
    val swap = rememberSettingsSwap(inSettings, widthDiffers)
    val still = LocalReduceMotion.current
    val swapping = !still && widthDiffers && (swap.at != inSettings || swap.animating)
    val shift = with(LocalDensity.current) { SettingsSize.SwapShift.toPx() }
    val sidebarAway = if (still) inSettings else (inSettings && swap.sidebarSettledAway)
    val listAway = if (still) !inSettings else (!inSettings && swap.listSettledAway)
    // The sidebar keeps its place in its list while Settings is open.
    val sidebarList = rememberLazyListState()
    val handOff = remember { SlotFocus() }
    handOff.swapped(inSettings, app.settingsUi.page)
    LaunchedEffect(inSettings) { handOff.handOff() }
    val windowShown = LocalWindowShown.current
    // Stable phase lambdas for the two faces so animation ticks and swap starts
    // never tear down and recreate face graphicsLayer modifiers.
    val inSettingsState = rememberUpdatedState(inSettings)
    val sidebarShift = remember(swap, still, shift) {
        { -shift * (if (still) (if (inSettingsState.value) 1f else 0f) else swap.sidebarGone.value) }
    }
    val sidebarAlpha = remember(swap, still) {
        { 1f - (if (still) (if (inSettingsState.value) 1f else 0f) else swap.sidebarGone.value) }
    }
    val listShift = remember(swap, still, shift) {
        { shift * (if (still) (if (inSettingsState.value) 0f else 1f) else swap.listGone.value) }
    }
    val listAlpha = remember(swap, still) {
        { 1f - (if (still) (if (inSettingsState.value) 0f else 1f) else swap.listGone.value) }
    }
    val slotWidthMod = if (widthDiffers && !still) {
        remember(swap, fit.sidebar, listFit.sidebar) {
            Modifier.layout { measurable, constraints ->
                val w = lerp(fit.sidebar, listFit.sidebar, swap.width.value).roundToPx().coerceIn(constraints.minWidth, constraints.maxWidth)
                val p = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                layout(w, p.height) { p.place(0, 0) }
            }
        }
    } else {
        Modifier.width(shown.sidebar)
    }
    // Under the full player the frame is out of a screen reader's reach too.
    Column(Modifier.fillMaxSize().then(if (app.fullPlayer) Modifier.clearAndSetSemantics { } else Modifier)) {
        // Room for the title bar, in the frame's glass; its buttons are drawn
        // over it, last, so they stay over the full player too.
        Box(Modifier.fillMaxWidth().height(FrameSize.TitleBar).chromeFilm(chromeBackdrop))
        Seam(vertical = false)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Row(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .then(slotWidthMod)
                        .fillMaxHeight()
                        .clipToBounds()
                        .onFocusChanged { handOff.inSlot = it.hasFocus }
                        .part(parts, parts.sidebar, app),
                ) {
                    Box(Modifier.matchParentSize().chromeFilm(chromeBackdrop))
                    // Each face is laid out at its own width, so nothing in
                    // it wraps anew while the slot changes width.
                    // Both faces stay made the whole time, the one put away
                    // unseen, so a swap never has to make either.
                    Box(Modifier.fillMaxHeight().wrapContentWidth(Alignment.Start, unbounded = true).width(fit.sidebar).putAway(sidebarAway).face(sidebarShift, sidebarAlpha, leaving = inSettings)) {
                        CompositionLocalProvider(LocalWindowShown provides (windowShown && !sidebarAway), LocalPageShown provides !sidebarAway) {
                            Sidebar(app, chromeBackdrop, Modifier.fillMaxSize(), rail = fit.rail, list = sidebarList, film = false, settingsRow = handOff.settingsRow, soundRow = handOff.soundRow)
                        }
                    }
                    if (!fit.rail && !inSettings && !swap.animating) {
                        ResizeHandle(
                            onDrag = { sidebar = (sidebar + it).coerceIn(FrameSize.SidebarMin, FrameSize.SidebarMax) },
                            onDone = { app.updateFrame { f -> f.copy(sidebarWidth = sidebar.value) } },
                            modifier = Modifier.align(Alignment.CenterEnd).zIndex(2f),
                        )
                    }
                    // Settings' list stays made while the sidebar shows, unseen,
                    // so opening Settings never has to make it.
                    Box(Modifier.fillMaxHeight().wrapContentWidth(Alignment.Start, unbounded = true).width(listFit.sidebar).putAway(listAway).face(listShift, listAlpha, leaving = !inSettings)) {
                        CompositionLocalProvider(LocalWindowShown provides (windowShown && !listAway), LocalPageShown provides !listAway) {
                            SettingsList(app, handOff.chosen, live = inSettings, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
                Seam(vertical = true)
                CompositionLocalProvider(LocalBottomRoom provides FrameSize.Player + FrameSize.PlayerGap + bannerRoom(app.stripHeight), LocalFrameBackdrop provides backdrop) {
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        // The page is glass's backdrop too, over the window's colours, so
                        // the floating player (and menus over the page) frost what
                        // scrolls beneath them. Under the page's words lies a soft shade
                        // where a bright cover would wash out the quietest of them
                        // (PageShade.kt); the glass over the page frosts it with the rest.
                        Column(
                            Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .then(if (backdrop != null) Modifier.hazeSource(backdrop) else Modifier)
                                .pageShade(shade, FrameSize.TitleBar + FrameSize.Hairline)
                                .part(parts, parts.page, app),
                        ) {
                            // While the slot changes width, the page keeps the width it
                            // ends at and its left edge beside the sidebar seam, so its
                            // words never wrap anew or clip under the sidebar.
                            val page = if (swapping) Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(shown.page) else Modifier.fillMaxWidth()
                            // The settings file's banners, over every page while they apply.
                            SettingsBanners(app.settings, page, side = PageSide)
                            Box(
                                Modifier
                                    .weight(1f)
                                    .then(page)
                                    .graphicsLayer {
                                        alpha = when {
                                            still -> 1f
                                            swap.at != inSettings -> SettingsPageFrom
                                            else -> swap.page.value
                                        }
                                    },
                            ) { PageHost(app) }
                        }
                    }
                }
                if (openPanel != null && panelFit?.panel != null) {
                    if (!inSettings) Seam(vertical = true)
                    // Escape in the panel closes it; the page then has the keyboard.
                    // Kept composed (put away and collapsed to 0 width) while in
                    // Settings so leaving Settings restores it without rebuilding it.
                    Box(
                        Modifier
                            .putAway(inSettings, collapse = true)
                            .width(panelFit.panel)
                            .fillMaxHeight()
                            .graphicsLayer()
                            .onFocusChanged {
                                app.panelHasKeyboard = it.hasFocus
                                handOff.inPanel = it.hasFocus
                            }
                            .part(parts, parts.panel, app),
                    ) {
                        CompositionLocalProvider(LocalWindowShown provides (windowShown && !inSettings), LocalPageShown provides !inSettings) {
                            ContextPanel(app, openPanel, chromeBackdrop, Modifier.fillMaxSize())
                        }
                        if (!inSettings) {
                            ResizeHandle(
                                onDrag = { panelWidth = (panelWidth - it).coerceIn(FrameSize.PanelMin, FrameSize.PanelMax) },
                                onDone = { app.updateFrame { f -> f.copy(panelWidth = panelWidth.value) } },
                                modifier = Modifier.align(Alignment.CenterStart),
                            )
                        }
                    }
                }
            }
            // The player floats over the foot of the page, a third of the window
            // wide in its middle. It is laid out after the side panel, so Tab
            // comes to it last, after the panel. While Settings and the sidebar
            // trade places it moves with the slot's edge in the layout phase.
            val end = shown.panel?.let { it + FrameSize.Hairline } ?: Space.None
            val ends = playerWidth(shown.page, window)
            val playerFrom = playerWidth(fit.page, window)
            val playerTo = playerWidth(listFit.page, window)
            val overlayMod = if (widthDiffers && !still) {
                remember(swap, fit.sidebar, listFit.sidebar, end) {
                    Modifier.fillMaxSize().layout { measurable, constraints ->
                        val startPx = (lerp(fit.sidebar, listFit.sidebar, swap.width.value) + FrameSize.Hairline).roundToPx()
                        val endPx = end.roundToPx()
                        val innerW = (constraints.maxWidth - startPx - endPx).coerceAtLeast(0)
                        val p = measurable.measure(constraints.copy(minWidth = innerW, maxWidth = innerW))
                        layout(constraints.maxWidth, constraints.maxHeight) { p.place(startPx, 0) }
                    }
                }
            } else {
                Modifier.fillMaxSize().padding(start = shown.sidebar + FrameSize.Hairline, end = end)
            }
            val playerWidthMod = if (widthDiffers && !still && playerFrom != playerTo) {
                remember(swap, playerFrom, playerTo) {
                    Modifier.layout { measurable, constraints ->
                        val w = lerp(playerFrom, playerTo, swap.width.value).roundToPx().coerceIn(constraints.minWidth, constraints.maxWidth)
                        val p = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                        layout(w, p.height) { p.place(0, 0) }
                    }
                }
            } else {
                Modifier.width(ends)
            }
            Box(overlayMod) {
                PlayerBar(app, backdrop, Modifier.align(Alignment.BottomCenter).padding(bottom = FrameSize.PlayerGap).then(playerWidthMod).height(FrameSize.Player).part(parts, parts.player, app), compact = playerIsCompact(ends))
                RemoteBanner(app, backdrop, Modifier.align(Alignment.BottomCenter).padding(bottom = RemoteBannerBottom).then(playerWidthMod))
                val controlling by app.connect.target.collectAsState()
                LaunchedEffect(controlling) { if (controlling != null) app.fullPlayer = false }
                // Songs on their way: a small pill at the page's foot, level
                // with the player where there is room beside it, else just
                // above it, so it never covers the player.
                val beside = (shown.page - ends) / 2 >= DownloadsPillRoom
                SideEffect { onDownloadsBeside(beside) }
                val pillBottom = downloadsPillBottomDp(beside, strip = app.stripHeight)
                DownloadsPill(app, backdrop, Modifier.align(Alignment.BottomEnd).padding(end = Space.Page, bottom = pillBottom))
            }
        }
    }
}

// What the open search box lays over the page: its list, under the field
// and lined up with its start, reaching over the page as far as the window
// allows. With the sidebar folded to a rail, the field floats beside the
// rail's search button too, and beside Settings' title while its list
// holds the sidebar's place.
@Composable
private fun OmniboxOver(app: AppState, backdrop: HazeState) {
    val box = app.omnibox
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize.width
    // The rail's search button, or Settings' title, marks where it is.
    if (box.trigger != IntRect.Zero) {
        val gap = with(density) { Space.M.roundToPx() }
        val inset = with(density) { Space.Xs.roundToPx() }
        FloatingGlaze(
            backdrop,
            Modifier
                .offset { railFieldPlace(box.trigger, gap).let { IntOffset(it.x, it.y - inset) } }
                .width(FrameSize.SearchWidth)
                .graphicsLayer(),
            shape = MenuShape,
            film = MenuFilm,
            frost = MenuFrost,
            halo = true,
        ) {
            OmniField(app, Modifier.fillMaxWidth().padding(Space.Xs))
        }
    }
    val place = with(density) { omniPanelPlace(box.field, FrameSize.OmniWidth.roundToPx(), window, Space.S.roundToPx(), Space.M.roundToPx()) }
    OmniPanel(
        app,
        backdrop,
        Modifier
            .offset { IntOffset(place.left, place.top) }
            .width(with(density) { place.width.toDp() })
            .onGloballyPositioned { box.panel = it.windowRect() },
    )
}

// The strip along the top: back and forward, room to drag the window by,
// and the window's buttons when the app draws its frame. It paints nothing
// itself; the frame's glass is under it.
@Composable
private fun TitleBar(app: AppState, frame: Frame?, onClose: () -> Unit) {
    // Over the full player, its ink, so they read on a light loop too.
    val ink = app.playerInk.takeIf { app.fullPlayer }
    // On a Mac the buttons sit on the traffic lights' line, after their room.
    // In full screen, where macOS hides the lights, they are centred and led
    // by a button out of full screen, so the way out is always on screen.
    val window = LocalAwtWindow.current
    val macFull = if (app.mac) rememberMacFullScreen(window) else false
    TitleStrip(lift = if (app.mac && !macFull) MacLightsLift else Space.None) {
        if (app.mac) Spacer(Modifier.width(macTitleRoom(macFull))) else Spacer(Modifier.width(Space.M))
        if (macFull && window != null) {
            IconAction(OctoIcons.Restore, EXIT_FULL_SCREEN, { toggleMacFullScreen(window) }, size = ControlHeight.S, iconSize = IconSize.Toolbar, tint = ink ?: OctoColors.TextPrimary)
        }
        if (app.connection != null) {
            // In Settings it is always the way out, to Home when Settings
            // was the first page shown.
            val back = { if (app.inSettings) app.leaveSettings() else app.navigator.back() }
            IconAction(OctoIcons.Back, "Back", { back() }, size = ControlHeight.S, iconSize = IconSize.Toolbar, enabled = app.inSettings || app.navigator.canGoBack, tint = ink ?: OctoColors.TextPrimary)
            IconAction(OctoIcons.Forward, "Forward", { app.navigator.forward() }, size = ControlHeight.S, iconSize = IconSize.Toolbar, enabled = app.navigator.canGoForward, tint = ink ?: OctoColors.TextPrimary)
            val settings by app.settings.state.collectAsState()
            if (app.outsideMusic.showsOutside) {
                IconAction(
                    OctoIcons.Library,
                    LIBRARY_ONLY_SETTING,
                    { app.setLibraryOnly(!settings.libraryOnlyChoice) },
                    size = ControlHeight.S,
                    iconSize = IconSize.Toolbar,
                    tint = ink ?: OctoColors.TextPrimary,
                    toggled = settings.libraryOnlyChoice,
                    filledWhenOn = true,
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().then(if (frame != null) Modifier.dragsWindow(frame) else Modifier))
        if (frame != null) WindowButtons(frame, onClose, ink)
    }
}

// A notice placed with its middle on the player bar's, when there is a bar.
@Composable
internal fun Modifier.centeredOn(bar: IntRect?): Modifier {
    if (bar == null || bar.isEmpty) return this
    val window = LocalWindowInfo.current.containerSize.width
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val shift = noticeShift(bar.center.x, window, constraints.maxWidth, placeable.width)
        layout(placeable.width, placeable.height) { placeable.place(shift, 0) }
    }
}

// How far a notice centered in the window moves so its middle meets the bar's, never past the room it has.
internal fun noticeShift(barCenterX: Int, windowWidth: Int, roomWidth: Int, noticeWidth: Int): Int {
    val slack = ((roomWidth - noticeWidth) / 2).coerceAtLeast(0)
    return (barCenterX - windowWidth / 2).coerceIn(-slack, slack)
}

// A message in a glass pill floating over the page, above the player, closed with its cross.
// When there is more to say (the engine's own words for a failure), Details shows it; an
// `action` (Undo after a queue edit) sits beside the words as an accent button. While the
// pointer is on it, a passing notice stays.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Notice(
    text: String,
    detail: String?,
    action: NoticeAction?,
    backdrop: HazeState,
    onHover: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember(text) { mutableStateOf(false) }
    val focused = LocalWindowFocused.current
    LaunchedEffect(focused) { if (!focused) onHover(false) }
    DisposableEffect(Unit) { onDispose { onHover(false) } }
    FloatingGlaze(
        backdrop,
        modifier
            .graphicsLayer()
            .widthIn(max = FrameSize.CardMax)
            .onPointerEvent(PointerEventType.Enter) { onHover(true) }
            .onPointerEvent(PointerEventType.Exit) { onHover(false) },
        shape = RoundedCornerShape(Corner.Panel * 2),
        film = IslandFilm,
        frost = IslandFrost,
        saturation = IslandSaturation,
        halo = true,
    ) {
        // A screen reader that follows live regions reads a new notice out.
        Column(
            Modifier
                .padding(start = Space.L, end = Space.S, top = Space.S, bottom = Space.S)
                // A notice with details has its full width from the start, so nothing moves when
                // they open; one without keeps the width of its own words.
                .then(if (detail != null) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max))
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            // The controls sit on the middle of the first line's capitals, so over words that
            // wrap they stay beside the first line instead of floating down the block. The row
            // is as wide as the notice, with the details open or not, so they stay at its end.
            val caps = capsMiddle(OctoType.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.M)) {
                Txt(text.noLoneWord(), OctoType.bodySmall, OctoColors.TextPrimary, Modifier.weight(1f).alignBy(FirstBaseline), maxLines = Int.MAX_VALUE)
                Row(
                    Modifier.alignBy { it.measuredHeight / 2 + caps },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.M),
                ) {
                    if (action != null) AccentAction(action.label, action.run)
                    if (detail != null) TextAction(if (open) "Hide details" else "Details", { open = !open })
                    IconAction(OctoIcons.Close, "Dismiss this notice", onClose, size = ControlHeight.S, iconSize = IconSize.Inline, tint = OctoColors.TextSecondary)
                }
            }
            if (open && detail != null) Txt(detail, OctoType.caption, OctoColors.TextMuted, Modifier.padding(top = Space.S), maxLines = Int.MAX_VALUE)
        }
    }
}

// The page for where the listener is. Each visit is its own composition, so
// its scroll spot is its own. Under Settings the page it was opened from
// stays made, unseen, still and out of the keyboard's and the pointer's
// reach, so leaving Settings shows it again as it was, at once, instead of
// making it anew.
@Composable
private fun PageHost(app: AppState) {
    val visit = app.navigator.current
    val under = app.navigator.behind?.takeIf { visit.page == Page.Settings && it.page != Page.Settings }
    val focus = LocalFocusManager.current
    listOfNotNull(under, visit).forEach { each ->
        key(each.id) {
            val hidden = each.id != visit.id
            var holdsKeyboard by remember { mutableStateOf(false) }
            // A page that had the keyboard as Settings opened lets go of it,
            // as it did when it was put away.
            LaunchedEffect(hidden) { if (hidden && holdsKeyboard) focus.clearFocus(force = true) }
            Box(
                Modifier
                    .fillMaxSize()
                    .onFocusChanged { holdsKeyboard = it.hasFocus }
                    .putAway(hidden),
            ) {
                CompositionLocalProvider(
                    LocalWindowShown provides (LocalWindowShown.current && !hidden),
                    LocalPageShown provides !hidden,
                ) { PageFor(app, each) }
            }
        }
    }
}

@Composable
private fun PageFor(app: AppState, visit: Visit) {
    when (val page = visit.page) {
        Page.Home -> HomePage(app, visit)
        Page.Search -> SearchPage(app, visit)
        Page.Songs -> SongsPage(app, visit)
        Page.Albums -> AlbumsPage(app, visit)
        Page.Artists -> ArtistsPage(app, visit)
        Page.Genres -> GenresPage(app, visit)
        Page.Folders -> FoldersPage(app, visit)
        Page.Favourites -> FavouritesPage(app, visit)
        Page.History -> HistoryPage(app, visit)
        Page.RecentlyAdded -> RecentlyAddedPage(app, visit)
        Page.LibraryHealth -> LibraryHealthPage(app, visit)
        Page.Imports -> ImportPage(app, visit)
        Page.Charts -> ChartsPage(app, visit)
        Page.Family -> FamilyPage(app, visit)
        Page.LiveRadio -> LiveRadioPage(app, visit)
        Page.Settings -> SettingsPage(app, visit)
        is Page.Album -> AlbumPage(app, visit, page.id)
        is Page.Artist -> ArtistPage(app, visit, page.id, page.name)
        is Page.Genre -> GenrePage(app, visit, page.name)
        is Page.Folder -> FolderPage(app, visit, page.id, page.name)
        is Page.Playlist -> PlaylistPage(app, visit, page.id)
        is Page.Shelf -> ShelfPage(app, visit, page.shelf)
        is Page.LiveList -> LiveListPage(app, visit, page.id, page.editing)
        is Page.NewLiveList -> NewLiveListPage(app, visit, page)
    }
}

// The key colour: the main colour of the playing song's cover, or Octo's
// own while nothing with a cover plays, in the theme's form for it. The
// sign-in, drawn in Octo's dark look, keeps it as it is.
@Composable
private fun rememberKeyColour(app: AppState): Color {
    val state by app.player.state.collectAsState()
    val settings by app.settings.state.collectAsState()
    val palette by app.palette.collectAsState()
    val coverId = state.current?.song?.coverArt
    val connection = app.connection
    val wash = settings.appearance.wash
    val tuning = WashTuning(wash.contrast, wash.saturation / 100f, wash.brightnessCap / 100f)
    val key by produceState(OctoKey, coverId, connection, tuning) {
        if (coverId == null || connection == null) value = OctoKey
        else app.washCovers.follow(connection.client, coverId, tuning).collect { value = it.keyColour() }
    }
    return if (connection == null) key else Color(keyForTheme(palette.theme, key.toArgb()))
}

// The window's colours, behind everything. The glow: a soft wash of the
// playing song's colours across the top of the window, its cover blurred
// far past recognition and kept faint. Garnish, and off when the listener
// turns it off. With no cover to show, Octo's own colours (or the theme's,
// in a theme with its own) stand in, still and very dim, so the glass has
// something behind it. Before signing in Octo's move, behind the sign-in
// card. Immersive instead lays the full player's moving wash behind the
// whole window. On a light theme a veil of the page colour lies over the
// cover's glow, as far as the words need.
@Composable
private fun BoxScope.AmbientGlow(app: AppState) {
    val look by app.settings.collectSlice("appearance") { it.appearance }
    val state by app.player.state.collectAsState()
    val cover = state.current?.song?.coverArt
    val shown = windowGlow(look, app.connection != null, cover)
    val veil = rememberGlowVeil(app, cover.takeIf { shown == WindowGlow.Cover })
    when (shown) {
        WindowGlow.SignIn -> OctoAmbience(app, moving = true, veil = 0.2f)
        WindowGlow.None -> Unit
        WindowGlow.Immersive -> ImmersiveAmbience(app)
        WindowGlow.Quiet -> OctoAmbience(app, moving = false, veil = 1f - quietOpacity(look.glowStrength))
        WindowGlow.Cover -> if (cover != null) {
            val blurred = rememberBlurredCoverGlow(app, cover)
            CoverGlow(look.glowStrength, veil, blurred)
        }
    }
}

private const val COVER_GLOW_WIDTH_PX = 160
// Isotropic 8x downscale of 1280 x Ambience.Height (520 dp).
private const val COVER_GLOW_HEIGHT_PX = 65
private const val COVER_GLOW_FETCH_PX = 160
// 110 dp blur downscaled by 8x (1280/160), converted from blur radius to Skia sigma.
private const val COVER_GLOW_SIGMA = 110f / 8f * 0.57735f

internal fun blurCoverForGlow(source: org.jetbrains.skia.Image): ImageBitmap {
    var surface: Surface? = null
    var filter: ImageFilter? = null
    var paint: Paint? = null
    try {
        surface = Surface.makeRasterN32Premul(COVER_GLOW_WIDTH_PX, COVER_GLOW_HEIGHT_PX)
        filter = ImageFilter.makeBlur(COVER_GLOW_SIGMA, COVER_GLOW_SIGMA, FilterTileMode.DECAL)
        paint = Paint().apply { imageFilter = filter }
        val dstW = COVER_GLOW_WIDTH_PX.toFloat()
        val dstH = COVER_GLOW_HEIGHT_PX.toFloat()
        val srcW = source.width.toFloat()
        val srcH = source.height.toFloat()
        val dstAspect = dstW / dstH
        val srcAspect = srcW / srcH
        val srcRect = if (srcAspect > dstAspect) {
            val cropW = srcH * dstAspect
            val left = (srcW - cropW) / 2f
            Rect.makeXYWH(left, 0f, cropW, srcH)
        } else {
            val cropH = srcW / dstAspect
            val top = (srcH - cropH) / 2f
            Rect.makeXYWH(0f, top, srcW, cropH)
        }
        surface.canvas.drawImageRect(source, srcRect, Rect.makeWH(dstW, dstH), paint)
        return surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
    } finally {
        paint?.imageFilter = null
        paint?.close()
        filter?.close()
        surface?.close()
    }
}

@Composable
private fun rememberBlurredCoverGlow(app: AppState, coverId: String): ImageBitmap? {
    val connection = app.connection
    val context = LocalPlatformContext.current
    val revision = CoverRevisions.versionOf(coverId)
    var blurred by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(coverId, connection, revision) {
        if (connection == null) {
            blurred = null
            return@LaunchedEffect
        }
        val loader = SingletonImageLoader.get(context)
        suspend fun loadOnce(): ImageBitmap? {
            val img = coverPicture(loader, connection.client, coverId, COVER_GLOW_FETCH_PX) ?: return null
            return try {
                if (img.width <= 0 || img.height <= 0) null
                else withContext(Dispatchers.Default) { blurCoverForGlow(img) }
            } finally {
                img.close()
            }
        }
        val first = loadOnce()
        if (first != null) {
            blurred = first
        } else {
            blurred = null
            CoverArrivals.arrived.first { it == coverId }
            loadOnce()?.let { blurred = it }
        }
    }
    return blurred
}

@Composable
internal fun CoverGlow(strength: Float, veil: Float = 0f, blurred: ImageBitmap?) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(Ambience.Height)
            .alpha(glowOpacity(strength)),
    ) {
        if (blurred != null) {
            Image(
                blurred,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                filterQuality = FilterQuality.Medium,
            )
        }
        if (veil > 0f) Box(Modifier.fillMaxSize().alpha(veil).background(OctoColors.Background))
        // Fades into the page below, so there is no edge.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, OctoColors.Background))))
    }
}

// The glow itself: `picture` draws the cover into the blurred modifier it
// is given, faint and fading into the page below, with `veil` of the page
// colour over it.
@Composable
internal fun CoverGlow(strength: Float, veil: Float = 0f, picture: @Composable (Modifier) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(Ambience.Height)
            .alpha(glowOpacity(strength)),
    ) {
        picture(Modifier.fillMaxSize().blur(Ambience.Blur, BlurredEdgeTreatment.Unbounded))
        if (veil > 0f) Box(Modifier.fillMaxSize().alpha(veil).background(OctoColors.Background))
        // Fades into the page below, so there is no edge.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, OctoColors.Background))))
    }
}
