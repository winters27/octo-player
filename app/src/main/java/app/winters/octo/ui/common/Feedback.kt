package app.winters.octo.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.winters.octo.design.FloatingGlaze
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.health.noLoneWord
import app.winters.octo.ui.nav.BarBottomGap
import app.winters.octo.ui.nav.barTop
import app.winters.octo.ui.nav.BarHeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

// How long a line stays up: a little longer when it offers an action.
private const val SHOW_MS = 3_500L
private const val SHOW_WITH_ACTION_MS = 6_000L

// How long a message's place keeps taking taps after it has gone.
internal const val LATE_TAP_GUARD_MS = 600L

// A run's outcome can run to many words, so it stays up a little longer for
// each character past what one line of the usual notice holds.
internal fun readingExtra(message: FeedbackMessage): Long = if (message.wraps) (message.text.length - 90).coerceAtLeast(0) * 35L else 0L

// One short line about what just happened, and what can be done about it,
// such as "Removed from the queue" with Undo, with an optional small icon
// before the words. Each one is its own object, so the same text shown
// twice still counts as a new message.
class FeedbackMessage(
    val text: String,
    val action: String? = null,
    val onAction: (() -> Unit)? = null,
    @DrawableRes val icon: Int? = null,
    // A run's outcome: longer than two lines, shown whole instead of cut.
    val wraps: Boolean = false,
)

// The app's one place for short messages. Only for what the listener did
// and can undo, or something they asked for that did or did not happen;
// everything else stays quiet. A new message replaces the one showing.
@Singleton
class Feedback @Inject constructor() {
    private val _message = MutableStateFlow<FeedbackMessage?>(null)
    val message: StateFlow<FeedbackMessage?> = _message

    fun show(text: String, action: String? = null, onAction: (() -> Unit)? = null, @DrawableRes icon: Int? = null, wraps: Boolean = false) {
        _message.value = FeedbackMessage(text, action, onAction, icon, wraps)
    }

    // An undo for something already done.
    fun undoable(text: String, undo: () -> Unit) = show(text, "Undo", undo)

    // Something the listener asked for has now happened, with a check.
    fun done(text: String) = show(text, icon = OctoIcons.Check)

    fun dismiss(shown: FeedbackMessage) {
        _message.compareAndSet(shown, null)
    }
}

val LocalFeedback = staticCompositionLocalOf<Feedback> { error("No feedback host") }

// Hosts feedback toasts in a non-focusable OS PopupWindow on real devices so
// they render above GlassPopup windows. Resource-less Robolectric tests set
// this to false via PageLocals because AndroidPopup reads Compose string resources.
val LocalFeedbackPopup = staticCompositionLocalOf { true }

// The gap between the message and the top of the bottom bar.
private val AboveBar = 10.dp

// Height of the floating server-downloads pill and extra clearance above it.
internal val DownloadsPillClearance = 36.dp + 8.dp

// Bottom clearance above the expanded full-screen player's bottom controls.
internal val PlayerOverlayFeedbackBottom = 88.dp

// Bottom offset for FeedbackHost so toasts never collide with DownloadsPill
// or with PlayerOverlay's bottom action row.
internal fun feedbackBottomPaddingDp(
    navBarBottom: Dp,
    downloadsVisible: Boolean,
    playerOpen: Boolean,
    bar: Dp = BarBottomGap + BarHeight,
): Dp = when {
    playerOpen -> navBarBottom + PlayerOverlayFeedbackBottom
    downloadsVisible -> navBarBottom + bar + AboveBar + DownloadsPillClearance
    else -> navBarBottom + bar + AboveBar
}

// How far the action's capsule sits in from the pill's top, bottom and end.
private val ActionInset = 7.dp

// The glass of a notice: a pill, or for a run's long outcome (which wraps)
// a rounded rectangle, since a pill that tall would draw as an oval with
// its first and last lines outside the curve.
internal fun noticeShape(wraps: Boolean): Shape = if (wraps) RoundedCornerShape(24.dp) else CircleShape

// Whether a run's long notice puts its action under its words: at large text, where beside
// them it would leave the words a word or two to a line.
internal fun noticeStacksAction(wraps: Boolean, fontScale: Float): Boolean = wraps && fontScale >= 1.5f

// How tall the soft edge of a scrolling notice is: a line and a half of its words, so the cut
// reads as a cut at any text size, and never less than 16 dp.
internal fun noticeFade(line: Dp): Dp = maxOf(16.dp, line * 1.5f)

// The tallest a notice's glass may be: half of the space it sits in, so a
// long outcome scrolls instead of running past the screen.
internal fun noticeMaxHeight(host: Dp): Dp = host / 2

// Shows the current message as a small glass pill just above the bottom
// bar, in the same glass as the bar. It grows in from a little smaller and
// fades, all on the drawing layer, so nothing behind it is laid out again
// while it moves. Tapping a message with no action puts it away.
@Composable
fun FeedbackHost(
    feedback: Feedback,
    modifier: Modifier = Modifier,
    downloadsVisible: Boolean = false,
    playerOpen: Boolean = false,
) {
    val message by feedback.message.collectAsStateWithLifecycle()
    val calm = rememberSystemReduceMotion()
    val shown = remember { Animatable(0f) }
    // The message on screen, kept while it leaves and for a moment after, its place still taking
    // the taps aimed at it, so a late one never reaches what is under it.
    var last by remember { mutableStateOf<FeedbackMessage?>(null) }
    var guarding by remember { mutableStateOf(false) }
    LaunchedEffect(message) {
        val next = message
        if (next != null) {
            guarding = false
            last = next
            shown.animateTo(1f, if (calm) tween(120) else spring(dampingRatio = 0.85f, stiffness = 500f))
            delay((if (next.action != null) SHOW_WITH_ACTION_MS else SHOW_MS) + readingExtra(next))
            feedback.dismiss(next)
        } else if (last != null) {
            shown.animateTo(0f, tween(if (calm) 120 else 160, easing = FastOutLinearInEasing))
            guarding = true
            delay(LATE_TAP_GUARD_MS)
            guarding = false
            last = null
        }
    }
    val current = last ?: return
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom = feedbackBottomPaddingDp(navBottom, downloadsVisible = downloadsVisible, playerOpen = playerOpen, bar = barTop())
    val density = LocalDensity.current
    val bottomPx = with(density) { bottom.roundToPx() }
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    if (LocalFeedbackPopup.current) {
        // Non-focusable, pass-through Popup sized strictly to the pill so toasts
        // render above GlassPopup OS windows without blocking taps elsewhere.
        Popup(
            alignment = Alignment.BottomCenter,
            offset = IntOffset(0, -bottomPx),
            properties = PopupProperties(focusable = false, clippingEnabled = false),
        ) {
            Box(modifier.padding(horizontal = 20.dp), contentAlignment = Alignment.BottomCenter) {
                FeedbackPill(current, feedback, shown.value, calm, guarding, maxHostHeight = screenHeight)
            }
        }
    } else {
        BoxWithConstraints(modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, bottom = bottom), contentAlignment = Alignment.BottomCenter) {
            FeedbackPill(current, feedback, shown.value, calm, guarding, maxHostHeight = maxHeight)
        }
    }
}

@Composable
private fun FeedbackPill(
    current: FeedbackMessage,
    feedback: Feedback,
    progress: Float,
    calm: Boolean,
    guarding: Boolean,
    maxHostHeight: Dp,
) {
    val reading = rememberScrollState()
    val density = LocalDensity.current
    FloatingGlaze(
        LocalHaze.current,
        shape = noticeShape(current.wraps),
        modifier = Modifier
            .graphicsLayer {
                alpha = progress.coerceIn(0f, 1f)
                if (!calm) {
                    val scale = 0.92f + 0.08f * progress
                    scaleX = scale
                    scaleY = scale
                    translationY = (1f - progress) * 10.dp.toPx()
                    transformOrigin = TransformOrigin(0.5f, 1f)
                }
            }
            .widthIn(max = 520.dp)
            .heightIn(min = 48.dp, max = noticeMaxHeight(maxHostHeight))
            .semantics { liveRegion = LiveRegionMode.Polite }
            // Gone from sight but still in place: every tap on it is taken and does nothing, and
            // a screen reader no longer finds it.
            .then(if (guarding) Modifier.swallowTaps().clearAndSetSemantics { } else Modifier)
            .then(
                if (current.action == null) {
                    Modifier.clickable(interactionSource = null, indication = null) { feedback.dismiss(current) }
                } else {
                    Modifier
                },
            ),
    ) {
        val words = OctoType.bodySmall.copy(fontWeight = FontWeight.Medium)
            val stacked = noticeStacksAction(current.wraps, density.fontScale)
            val fade = noticeFade(with(density) { (if (words.lineHeight.isSpecified) words.lineHeight else words.fontSize * 1.4f).toDp() })
            // A run's long outcome scrolls inside the glass, its edges fading, when it is
            // taller than the glass may be.
            val text: @Composable (Modifier) -> Unit = { place ->
                Text(
                    current.text.noLoneWord(),
                    style = words,
                    color = OctoColors.TextPrimary,
                    maxLines = if (current.wraps) Int.MAX_VALUE else 2,
                    overflow = if (current.wraps) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = place
                        .then(if (current.wraps) Modifier.softScrollEdges(reading, fade).verticalScroll(reading) else Modifier)
                        .padding(vertical = 12.dp),
                )
            }
            val action = current.action
            // The action as a button: a capsule of the accent with the
            // page's dark ink, which every accent keeps at AA, sitting
            // in from the pill's end as far as from its top and bottom.
            // The capsule and the space around it, up to the pill's
            // round end, take the tap.
            val button: @Composable (Modifier) -> Unit = { place ->
                if (action != null) {
                    val press = remember { MutableInteractionSource() }
                    val pressed by press.collectIsPressedAsState()
                    Box(
                        place
                            .clip(CircleShape)
                            .clickable(interactionSource = press, indication = null, role = Role.Button) {
                                current.onAction?.invoke()
                                feedback.dismiss(current)
                            }
                            .padding(ActionInset),
                    ) {
                        Box(
                            Modifier
                                .heightIn(min = 34.dp)
                                .background(OctoColors.Accent.copy(alpha = if (pressed) 0.82f else 1f), CircleShape)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                action,
                                style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = OctoColors.Background,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            if (stacked) {
                // At large text the action goes under the words, at their end, so the words keep the
                // glass's width.
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .padding(start = if (current.icon != null) 16.dp else 20.dp, end = if (action != null) 13.dp else 20.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    text(Modifier.fillMaxWidth().weight(1f, fill = false))
                    button(Modifier)
                }
            } else {
                Row(
                    Modifier
                        .align(Alignment.Center)
                        .padding(
                            start = if (current.icon != null) 16.dp else 20.dp,
                            end = if (action != null) 0.dp else 20.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    current.icon?.let { icon ->
                        Icon(painterResource(icon), contentDescription = null, tint = OctoColors.TextPrimary, modifier = Modifier.size(18.dp))
                    }
                    text(Modifier.weight(1f, fill = false))
                    // Beside the words, a long outcome's action sits at their foot.
                    button(if (current.wraps) Modifier.align(Alignment.Bottom) else Modifier)
                }
            }
        }
    }

// Takes every touch on this element before anything inside it sees one.
private fun Modifier.swallowTaps(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}
