package app.winters.octo.desktop.pages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.winters.octo.connection.SignInWords
import app.winters.octo.design.Corner
import app.winters.octo.design.FocusRing
import app.winters.octo.design.Glyph
import app.winters.octo.design.HorizonType
import app.winters.octo.design.IconSize
import app.winters.octo.design.JoinedField
import app.winters.octo.design.JoinedRow
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoSwitch
import app.winters.octo.design.OctoTooltip
import app.winters.octo.design.ProgressRing
import app.winters.octo.design.Space
import app.winters.octo.design.SwitchSize
import app.winters.octo.design.Txt
import app.winters.octo.design.crispPainter
import app.winters.octo.design.hoverLift

// The joined rows every sign-in form is made of, in the page's panel and in
// a sheet's card: a field, what a hand-over is doing, and the remember
// switch; and where a note under them sits.

// The rows joined in a sheet's own card (the sheet's glass already frosts
// what is behind it), with `notes` under them on the rows' icons and words.
@Composable
internal fun JoinedGroup(notes: @Composable ColumnScope.() -> Unit, rows: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Card(content = rows)
        CompositionLocalProvider(LocalNoteRoom provides JoinedNoteRoom) { Notes(content = notes) }
    }
}

// Notes one under another, with room over them only when one shows.
@Composable
internal fun Notes(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().roomAboveWhenShown(10.dp), verticalArrangement = Arrangement.spacedBy(Space.S), content = content)
}

// A field with the form's rules: its Optional tag, heard in its name, and
// word to a waiting callout that the person has gone to it.
@Composable
internal fun JoinedFieldRow(
    title: String,
    icon: ImageVector,
    optional: Boolean = false,
    detail: String? = null,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    secret: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    onSubmit: () -> Unit,
    focus: FocusRequester? = null,
    readOnly: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val host = LocalCalloutHost.current
    var held by remember { mutableStateOf(false) }
    JoinedField(
        title,
        icon,
        value,
        onChange,
        modifier.onFocusChanged { state ->
            if (state.hasFocus && !held) host?.focus?.taken = true
            held = state.hasFocus
        },
        name = if (optional) SignInWords.optionalName(title) else title,
        placeholder = placeholder,
        secret = secret,
        tag = if (optional) ({ OptionalTag() }) else null,
        detail = detail,
        leading = leading,
        onSubmit = onSubmit,
        focusRequester = focus,
        readOnly = readOnly,
    )
}

// What a hand-over is doing, with a spinner at its end while it goes on.
@Composable
internal fun JoinedStatusRow(text: String, busy: Boolean) {
    JoinedRow(crispPainter(OctoIcons.Device), label = null, lit = false) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt(text, HorizonType.value, OctoColors.TextPrimary, Modifier.weight(1f), maxLines = 3)
            if (busy) ProgressRing(null)
        }
    }
}

// The quiet last row: a switch's name and the line saying what it does as it
// is set, on the fields' words. The whole row flips it, and is the one stop
// a screen reader hears; the switch sits on the name's line.
@Composable
internal fun JoinedSwitchRow(title: String, description: String, on: Boolean, change: (Boolean) -> Unit) {
    val caps = capsMiddle(FormType.name)
    Column(
        Modifier
            .fillMaxWidth()
            .hoverLift(Corner.RowShape)
            .toggleable(value = on, interactionSource = null, indication = FocusRing(Corner.RowShape), role = Role.Switch, onValueChange = change)
            .padding(start = JoinedWords, end = 18.dp, top = 10.dp, bottom = 11.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Txt(title, FormType.name, OctoColors.TextSecondary, Modifier.weight(1f).alignBy(FirstBaseline), maxLines = 2)
            OctoSwitch(on, change, Modifier.alignBy { it.measuredHeight / 2 + caps }.focusProperties { canFocus = false }.semantics { hideFromAccessibility() }, size = SwitchSize.Small)
        }
        Txt(description, HorizonType.label, OctoColors.TextMuted, Modifier.padding(top = 3.dp), maxLines = twoLines())
    }
}

// The scheme before the address: a lock and "https://", or an open lock and
// "http://", in quieter words, so the address reads whole. A click switches
// between them. Not `enabled`, it only shows the scheme.
@Composable
internal fun JoinedScheme(prefix: String, onClick: () -> Unit, enabled: Boolean = true) {
    val shape = RoundedCornerShape(6.dp)
    val secure = prefix == "https://"
    val other = if (secure) "http://" else "https://"
    OctoTooltip("Switch to $other") {
        Row(
            Modifier
                .focusProperties { canFocus = false }
                .hoverLift(shape, clickable = enabled)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "Switch to $other" }
                .padding(end = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Glyph(if (secure) OctoIcons.Lock else OctoIcons.LockOpen, size = IconSize.Table, tint = if (secure) OctoColors.Accent else OctoColors.TextMuted)
            Txt(prefix, HorizonType.value, OctoColors.TextMuted, control = true)
        }
    }
}

// Where the rows' words start, past their icons; and where a note under the
// panel sits, its glyph on the icons and its words on the words.
private val JoinedWords = 52.dp
internal val JoinedNoteRoom = NoteRoom(inset = 20.dp, gap = 16.dp)
