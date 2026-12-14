package app.winters.octo.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

// One field of the sign-in page's joined panel: its icon, its name small
// over what is typed, and, for a secret, the eye that shows it. The whole
// row is the field, so a click anywhere on it puts the caret in. Enter runs
// `onSubmit`; Tab goes from field to field, past the eye; `name` is what a
// screen reader calls it; `leading` sits before the words. With `readOnly`
// it shows the value and takes no keyboard. `detail` is a line under it all,
// so what is being typed never moves as the line comes and goes.
@Composable
fun JoinedField(
    title: String,
    icon: ImageVector,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    name: String = title,
    placeholder: String = "",
    secret: Boolean = false,
    tag: (@Composable () -> Unit)? = null,
    detail: String? = null,
    leading: (@Composable () -> Unit)? = null,
    onSubmit: () -> Unit,
    focusRequester: FocusRequester? = null,
    readOnly: Boolean = false,
) {
    val typing = LocalTyping.current
    var focused by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (focused) typing.focused(false) } }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = !readOnly,
        singleLine = true,
        textStyle = HorizonType.value.copy(color = OctoColors.TextPrimary),
        cursorBrush = SolidColor(OctoColors.Accent),
        visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret && !reveal) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = name }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { state ->
                if (state.isFocused != focused) {
                    focused = state.isFocused
                    typing.focused(state.isFocused)
                }
            }
            .onPreviewKeyEvent { event ->
                val enter = event.type == KeyEventType.KeyDown && event.key == Key.Enter
                if (enter) onSubmit()
                enter
            },
        decorationBox = { field ->
            JoinedRow(
                icon = crispPainter(icon),
                label = title,
                lit = focused,
                tag = tag,
                detail = detail,
                trailing = if (secret) ({ Eye(reveal) { reveal = !reveal } }) else null,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    leading?.invoke()
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Txt(placeholder, HorizonType.hint, OctoColors.TextMuted)
                        field()
                    }
                }
            }
        },
    )
}

// The eye at a secret's end: open to show it, crossed out to hide it again.
@Composable
private fun Eye(reveal: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        IconAction(
            if (reveal) OctoIcons.Conceal else OctoIcons.Reveal,
            if (reveal) "Hide" else "Show",
            onClick,
            Modifier.focusProperties { canFocus = false },
            size = 44.dp,
            iconSize = IconSize.Transport,
            tint = OctoColors.TextMuted,
        )
    }
}
