package app.winters.octo.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.winters.octo.connection.SignInWords
import app.winters.octo.design.HorizonType
import app.winters.octo.design.JoinedRow
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.Spinner

// One field of the sign-in page's joined panel: its icon, its name small
// over what is typed, and, for a secret, the eye that shows it. The whole
// row is the field, so a tap anywhere on it puts the caret in. It keeps a
// form field's rules (FormFieldRow): a screen reader hears it by its name,
// the Optional tag included; `onSubmit` is what the keyboard's Done does;
// `leading` sits before the words; `focus` lets the page move focus into it;
// `readOnly` shows the value with no caret; and each time it takes focus the
// callout host hears of it. `detail` is a line under it all, so what is being
// typed never moves as the line comes and goes.
@Composable
fun JoinedField(
    title: String,
    @DrawableRes icon: Int,
    optional: Boolean = false,
    detail: String? = null,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    secret: Boolean = false,
    contentType: ContentType? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    autocorrect: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    onSubmit: (() -> Unit)? = null,
    focus: FocusRequester? = null,
    readOnly: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val host = LocalCalloutHost.current
    val name = if (optional) SignInWords.optionalName(title) else title
    var focused by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    BasicTextField(
        value = value,
        onValueChange = onChange,
        readOnly = readOnly,
        singleLine = true,
        textStyle = HorizonType.value.copy(color = OctoColors.TextPrimary),
        cursorBrush = SolidColor(if (readOnly) Color.Transparent else OctoColors.Accent),
        keyboardOptions = KeyboardOptions(capitalization = capitalization, autoCorrectEnabled = autocorrect, keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = if (onSubmit != null) KeyboardActions(onDone = { onSubmit() }) else KeyboardActions.Default,
        visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = modifier
            .fillMaxWidth()
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onGloballyPositioned { place = it }
            .onFocusChanged {
                if (it.isFocused && !focused) host?.focus?.taken = true
                if (it.isFocused) host?.focus?.row = place else if (focused && host?.focus?.row === place) host?.focus?.row = null
                focused = it.isFocused
            }
            .semantics {
                contentDescription = name
                if (contentType != null) this.contentType = contentType
            },
        decorationBox = { field ->
            JoinedRow(
                icon = octoIcon(icon),
                label = title,
                lit = focused,
                tag = if (optional) ({ OptionalTag() }) else null,
                detail = detail,
                trailing = if (secret) ({ RevealEye(revealed) { revealed = !revealed } }) else null,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    leading?.invoke()
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) Text(placeholder, style = HorizonType.hint, color = OctoColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                }
            }
        },
    )
}

// The eye at a secret's end: open to show it, crossed out to hide it again.
@Composable
private fun RevealEye(revealed: Boolean, onClick: () -> Unit) {
    val says = if (revealed) "Hide" else "Show"
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = says },
        contentAlignment = Alignment.Center,
    ) {
        Icon(octoIcon(if (revealed) OctoIcons.Conceal else OctoIcons.Reveal), contentDescription = null, tint = OctoColors.TextMuted, modifier = Modifier.size(20.dp))
    }
}

// A row of the joined panel that says how something is going, with a spinner
// at its end while it goes on.
@Composable
fun JoinedStatus(text: String, @DrawableRes icon: Int, busy: Boolean) {
    JoinedRow(octoIcon(icon), label = null, lit = false) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = HorizonType.value, color = OctoColors.TextPrimary, modifier = Modifier.weight(1f).padding(end = 12.dp))
            if (busy) Spinner(size = 20.dp)
        }
    }
}

// Where a note under the joined panel sits: its glyph on the rows' icons and
// its words on their words.
val JoinedNote: Modifier = Modifier.padding(start = 4.dp)
val JoinedNoteGap = 16.dp
