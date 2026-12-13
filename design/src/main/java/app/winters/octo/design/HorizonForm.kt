package app.winters.octo.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState

// The sign-in form on the scene's planet, the same on the phone and the
// desktop: its title and line, the fields joined in one panel, and its one
// wide button.

// The form's words, in each app's own face.
object HorizonType {
    private val base = OctoType.label.copy(letterSpacing = 0.sp)
    val title: TextStyle = base.copy(fontSize = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.032).em, lineHeight = 1.1.em, textAlign = TextAlign.Center)
    val wideTitle: TextStyle = title.copy(fontSize = 38.sp)
    val roomyTitle: TextStyle = title.copy(fontSize = 46.sp)
    val line: TextStyle = base.copy(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 1.4.em, textAlign = TextAlign.Center)
    val roomyLine: TextStyle = line.copy(fontSize = 17.sp)
    val label: TextStyle = base.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp)
    val value: TextStyle = base.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp)
    val hint: TextStyle = value.copy(fontWeight = FontWeight.Normal)
    val detail: TextStyle = base.copy(fontSize = 13.sp, fontWeight = FontWeight.Normal, lineHeight = 18.sp)
    val button: TextStyle = base.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em)
}

// What the form's layout remembers between measures: how much of the form is
// what an attempt came to, which never moves the scene.
@Stable
class HorizonMeasures {
    internal var said = 0
    internal var closed = -1
}

// Around what an attempt came to, so the scene stays where it is as that
// comes and goes.
fun Modifier.saidAfter(measures: HorizonMeasures): Modifier = layout { measurable, constraints ->
    val placed = measurable.measure(constraints)
    measures.said = placed.height
    layout(placed.width, placed.height) { placed.place(0, 0) }
}

// The form's column: the title's block under the rim, the form, the groups
// Advanced opens, and what stands under it all. It works out where the rim
// goes from how tall the form is closed, once for each `measures`: what the
// person types, opens or is told afterward never moves what is already on
// screen. `from` is how far under the window's top this column's view starts,
// and `spare` the room kept for what filling the form in will add to it (the
// note on how it connects), in pixels.
@Composable
fun HorizonColumn(
    state: HorizonState,
    plan: HorizonPlan,
    measures: HorizonMeasures,
    from: Int,
    end: Int,
    modifier: Modifier = Modifier,
    spare: Int = 0,
    head: @Composable ColumnScope.() -> Unit,
    form: @Composable ColumnScope.() -> Unit,
    groups: @Composable ColumnScope.() -> Unit,
    foot: @Composable ColumnScope.() -> Unit = {},
) {
    Layout(
        content = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, content = head)
            Column(horizontalAlignment = Alignment.CenterHorizontally, content = form)
            Column(content = groups)
            Column(horizontalAlignment = Alignment.CenterHorizontally, content = foot)
        },
        modifier = modifier,
    ) { parts, constraints ->
        val wide = minOf(plan.form.roundToPx(), constraints.maxWidth - SideRoom.roundToPx() * 2).coerceAtLeast(0)
        val fit = Constraints.fixedWidth(wide)
        val (title, fields, opened, under) = parts.map { it.measure(fit) }
        val over = plan.title.roundToPx()
        if (measures.closed < 0) measures.closed = over + title.height + fields.height + under.height + end + spare - measures.said
        val top = plan.top(measures.closed.toDp()).roundToPx()
        if (state.top != top) state.top = top
        val start = (top + over - from).coerceAtLeast(0)
        val x = (constraints.maxWidth - wide) / 2
        layout(constraints.maxWidth, start + title.height + fields.height + opened.height + under.height + end) {
            var y = start
            for (part in listOf(title, fields, opened, under)) {
                part.place(x, y)
                y += part.height
            }
        }
    }
}

private val SideRoom = 24.dp

// The title and the lines under it, centered, each wrapping rather than cut.
@Composable
fun HorizonTitle(title: String, lines: List<String>, plan: HorizonPlan, modifier: Modifier = Modifier) {
    val words = if (plan.compact || plan.short) HorizonType.title else if (plan.roomy) HorizonType.roomyTitle else HorizonType.wideTitle
    val under = if (plan.roomy) HorizonType.roomyLine else HorizonType.line
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(
            title,
            style = words.copy(color = OctoColors.TextPrimary),
            modifier = Modifier.semantics { heading() },
        )
        lines.forEachIndexed { index, line ->
            BasicText(line, style = under.copy(color = OctoColors.TextSecondary), modifier = Modifier.padding(top = if (index == 0) 8.dp else 1.dp))
        }
    }
}

private val PanelShape = RoundedCornerShape(20.dp)

// Where a row's words start: past its icon.
private val RowSide = 18.dp
private val RowIcon = 20.dp
private val RowGap = 14.dp
private val RowLeast = 64.dp

// The one panel the fields are joined in: the app's floating glaze, lifted
// a step so the rows stand off the planet, frosting the scene's light behind
// it (`light`, the scene's haze). The frost is as deep as a sheet's, so the
// grain in that light never shows through. On a light theme the glass holds
// a little more of the sheet's color, so the quiet words read on it.
@Composable
fun JoinedPanel(light: HazeState, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val bright = LocalOctoSurfaces.current.light
    FloatingGlaze(
        light,
        modifier.fillMaxWidth(),
        shape = PanelShape,
        film = if (bright) glassFilm(0.28f) else GlazeTint,
        frost = PANEL_FROST,
        light = if (bright) GlazeLight.Rest else GlazeLight.Lifted,
    ) {
        Column(Modifier.fillMaxWidth().clip(PanelShape), content = content)
    }
}

private const val PANEL_FROST = 20f

// The line between two joined rows, starting under their words.
@Composable
fun JoinedDivider() {
    val onePixel = with(LocalDensity.current) { 1.toDp() }
    Box(Modifier.padding(start = RowSide + RowIcon + RowGap).fillMaxWidth().height(onePixel).background(OctoColors.TextPrimary.copy(alpha = 0.10f)))
}

// One joined row: a quiet icon, a small label with its tag over what the row
// holds, something at its end, and a line under it all that says more. With
// `lit` (the row holds the keyboard) the row is a step lighter and its icon
// at full strength. The label and the line under it are drawn only: what the
// row holds says its own name.
@Composable
fun JoinedRow(
    icon: Painter,
    label: String?,
    lit: Boolean,
    modifier: Modifier = Modifier,
    tag: (@Composable () -> Unit)? = null,
    detail: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val glow by animateFloatAsState(if (lit) 1f else 0f, octoTween(motionScale(), OctoDuration.Hover), label = "row lit")
    val ink = OctoColors.TextPrimary
    val quiet = OctoColors.TextMuted
    val lift = glazeLift(GlazeLight.Lifted)
    Column(modifier.fillMaxWidth().drawBehind { drawRect(lift.copy(alpha = lift.alpha * glow)) }) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = RowLeast).padding(start = RowSide, end = if (trailing == null) RowSide else TrailingSide),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(icon, contentDescription = null, colorFilter = ColorFilter.tint(lerp(quiet, ink, glow)), modifier = Modifier.size(RowIcon))
            Column(Modifier.weight(1f).padding(start = RowGap, top = 11.dp, bottom = 10.dp)) {
                if (label != null) {
                    Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BasicText(label, style = HorizonType.label.copy(color = quiet))
                        tag?.invoke()
                    }
                }
                content()
            }
            trailing?.invoke()
        }
        if (detail != null) {
            BasicText(
                detail,
                style = HorizonType.detail.copy(color = OctoColors.TextSecondary),
                modifier = Modifier.drawnUp(DetailUp).padding(start = RowSide + RowIcon + RowGap, end = RowSide, bottom = 13.dp).clearAndSetSemantics {},
            )
        }
    }
}

// How the address travels, before the address: a small raised button with a
// lock, https or http, and the two carets of something that changes when
// pressed. `press` is how the app takes the press; without `changes` it only
// says which.
@Composable
fun SchemePill(word: String, lock: Painter, carets: Painter, secure: Boolean, changes: Boolean, press: Modifier) {
    val ink = if (changes) OctoColors.TextPrimary else OctoColors.TextSecondary
    Row(
        Modifier
            .padding(end = 8.dp)
            .reaching(PillUp, PillDown)
            .clip(PillShape)
            .then(press)
            .then(if (changes) Modifier.background(OctoColors.TextPrimary.copy(alpha = 0.11f)) else Modifier)
            .reaching(-PillUp, -PillDown)
            .padding(start = if (changes) 6.dp else 0.dp, end = if (changes) 4.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(lock, contentDescription = null, colorFilter = ColorFilter.tint(if (secure) OctoColors.Accent else OctoColors.TextSecondary), modifier = Modifier.size(15.dp))
        BasicText(word, Modifier.padding(start = 5.dp, end = 2.dp), style = HorizonType.value.copy(color = ink), maxLines = 1)
        if (changes) Image(carets, contentDescription = null, colorFilter = ColorFilter.tint(OctoColors.TextSecondary), modifier = Modifier.size(13.dp))
    }
}

private val PillShape = RoundedCornerShape(7.dp)

// The pill stands clear of the row's label over it, and reaches as far under
// its word, whose letters hang lower than they rise.
private val PillUp = (-1).dp
private val PillDown = 3.dp

// Drawn `up` past its top and `down` past its bottom while it keeps its
// place; the same two negated, further in, put what it holds back in line.
private fun Modifier.reaching(up: Dp, down: Dp): Modifier = layout { measurable, constraints ->
    val placed = measurable.measure(constraints)
    layout(placed.width, (placed.height - up.roundToPx() - down.roundToPx()).coerceAtLeast(0)) { placed.place(0, -up.roundToPx()) }
}

// Drawn into the room above it by `by`, taking that much less of its own.
private fun Modifier.drawnUp(by: Dp): Modifier = layout { measurable, constraints ->
    val placed = measurable.measure(constraints)
    val up = by.roundToPx()
    layout(placed.width, (placed.height - up).coerceAtLeast(0)) { placed.place(0, -up) }
}

// How far a row's line sits up under its value, past the row's lower side.
private val DetailUp = 8.dp

// A button at a row's end is 44 across with a 20 glyph in its middle: this
// far in, its glyph ends where the other rows' words would.
private val TrailingSide = 6.dp

// The colors of the form's one wide button: light with dark ink on a dark
// theme, deep ink with white words on a light one. `foot` shades the fill
// toward its lower edge.
internal class WideButtonLook(val fill: Color, val foot: Color, val ink: Color, val glow: Color)

internal val NightButton = WideButtonLook(Color.White, Color(0xFFE9E7F0), Color(0xFF131019), Color(118, 84, 250).copy(alpha = 0.75f))
internal val DawnButton = WideButtonLook(Color(0xFF241C36), Color(0xFF1A1426), Color.White, Color(0xFF1A1426).copy(alpha = 0.30f))

@Composable
@ReadOnlyComposable
internal fun wideButtonLook(): WideButtonLook = if (LocalOctoSurfaces.current.light) DawnButton else NightButton

// The form's one wide button, with a small arrow after its words. `arrow` is
// the arrow that points back, drawn turned round. It answers the pointer,
// the finger and the keyboard as the app's filled button does, and reads off
// the same way while it cannot be used; while `loading` it keeps its light
// under the spinner.
@Composable
fun WideButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    arrow: Painter? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val look = rememberButtonLook(interaction)
    val colors = wideButtonLook()
    val surfaces = LocalOctoSurfaces.current
    val offLook = remember(surfaces) { offButtonLook(surfaces) }
    val off = !enabled && !loading
    val words = if (off) offLook.words else colors.ink
    GlazeInset(
        fill = if (off) offLook.fill else colors.fill,
        shape = CircleShape,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = WideButtonHeight)
            .buttonMotion(look, CircleShape, OctoColors.FocusRing)
            .then(if (off) Modifier else Modifier.dropShadow(CircleShape, Shadow(radius = shadowBlur(36f), spread = (-14).dp, color = colors.glow, offset = DpOffset(0.dp, 16.dp))))
            .hoverable(interaction, enabled = enabled && !loading)
            .pointerHoverIcon(if (enabled && !loading) PointerIcon.Hand else PointerIcon.Default)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled && !loading, role = Role.Button, onClick = onClick),
        flat = off,
    ) {
        if (!off) {
            Box(
                Modifier.matchParentSize().clip(CircleShape).drawBehind {
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, colors.foot)))
                    drawRect(Color.White.copy(alpha = look.hoverShade))
                },
            )
            ButtonShades(look, CircleShape)
        }
        Row(
            Modifier.padding(horizontal = 24.dp, vertical = 8.dp).alpha(if (loading) 0f else 1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            BasicText(text, style = HorizonType.button.copy(color = words))
            if (arrow != null) Image(arrow, contentDescription = null, colorFilter = ColorFilter.tint(words), modifier = Modifier.size(18.dp).scale(-1f, 1f))
        }
        if (loading) Spinner(size = 20.dp, color = words)
    }
}

private val WideButtonHeight = 54.dp
