// The phone's sheets for removing someone from the family (managers) and leaving it (members),
// drawn from the shared model's RemoveSheet and LeaveSheet: what happens, the choices, the field
// where the username is typed to confirm, the server's words when it says no, and the red button
// that is only live once the username matches. While the call runs neither sheet can be closed.
package app.winters.octo.ui.family

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassInput
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoSwitch
import app.winters.octo.design.OctoType
import app.winters.octo.subsonic.MemberFiles
import app.winters.octo.ui.common.AnswerButtons

const val REMOVE_CONFIRM_TAG = "family-remove-confirm"
const val LEAVE_CONFIRM_TAG = "family-leave-confirm"
const val CONFIRM_FIELD_TAG = "family-confirm-field"

@Composable
fun RemoveSheetHost(model: FamilyModel) {
    val sheet = model.removeSheet
    var shown by remember { mutableStateOf(sheet) }
    if (sheet != null) shown = sheet
    GlassSheet(visible = sheet != null, onDismiss = model::closeRemove, tall = true, scrolls = false) {
        shown?.let {
            RemoveSheetContent(it, choose = model::chooseFiles, keepAccount = model::keepAccount, type = model::typeRemove, confirm = model::confirmRemove, close = model::closeRemove)
        }
    }
}

@Composable
fun LeaveSheetHost(model: FamilyModel) {
    val sheet = model.leaveSheet
    var shown by remember { mutableStateOf(sheet) }
    if (sheet != null) shown = sheet
    GlassSheet(visible = sheet != null, onDismiss = model::closeLeave, tall = true, scrolls = false) {
        shown?.let { LeaveSheetContent(it, type = model::typeLeave, confirm = model::confirmLeave, close = model::closeLeave) }
    }
}

@Composable
fun ColumnScope.RemoveSheetContent(
    sheet: RemoveSheet,
    choose: (MemberFiles) -> Unit,
    keepAccount: (Boolean) -> Unit,
    type: (String) -> Unit,
    confirm: () -> Unit,
    close: () -> Unit,
) {
    SheetBody {
        SheetTitle(sheet.title)
        Text(sheet.line, style = OctoType.bodySmall, color = OctoColors.TextSecondary)
        Label(sheet.filesTitle)
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MemberFiles.entries.forEach { files ->
                FilesChoice(files, chosen = sheet.files == files, enabled = !sheet.working) { choose(files) }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = sheet.keepAccount, enabled = !sheet.working, role = Role.Switch, onValueChange = keepAccount)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(sheet.keepAccountTitle, style = OctoType.bodySmall, color = OctoColors.TextPrimary)
                Text(sheet.keepAccountLine, style = OctoType.caption, color = OctoColors.TextMuted)
            }
            OctoSwitch(sheet.keepAccount, keepAccount, Modifier.clearAndSetSemantics {}, enabled = !sheet.working)
        }
        ConfirmField(sheet.typeLabel, sheet.typed, !sheet.working, type, onDone = { if (sheet.canConfirm) confirm() })
        sheet.errorText?.let { Text(it, style = OctoType.caption, color = OctoColors.Error) }
    }
    SheetButtons(sheet.button, sheet.canConfirm, sheet.working, REMOVE_CONFIRM_TAG, confirm, close)
}

@Composable
fun ColumnScope.LeaveSheetContent(sheet: LeaveSheet, type: (String) -> Unit, confirm: () -> Unit, close: () -> Unit) {
    SheetBody {
        SheetTitle(sheet.title)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            sheet.lines.forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.padding(top = 7.dp).size(5.dp).background(OctoColors.TextMuted, CircleShape))
                    Text(line, style = OctoType.bodySmall, color = OctoColors.TextPrimary, modifier = Modifier.weight(1f))
                }
            }
        }
        ConfirmField(sheet.typeLabel, sheet.typed, !sheet.working, type, onDone = { if (sheet.canConfirm) confirm() })
        sheet.errorText?.let { Text(it, style = OctoType.caption, color = OctoColors.Error) }
    }
    SheetButtons(sheet.button, sheet.canConfirm, sheet.working, LEAVE_CONFIRM_TAG, confirm, close)
}

@Composable
private fun ColumnScope.SheetBody(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, style = OctoType.headline, color = OctoColors.TextPrimary, modifier = Modifier.semantics { heading() })
}

@Composable
private fun FilesChoice(files: MemberFiles, chosen: Boolean, enabled: Boolean, onPick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .border(if (chosen) 1.5.dp else 1.dp, if (chosen) OctoColors.Accent else OctoColors.TextPrimary.copy(alpha = 0.08f), shape)
            .background(OctoColors.TextPrimary.copy(alpha = 0.04f), shape)
            .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = onPick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(18.dp).border(if (chosen) 5.dp else 1.5.dp, if (chosen) OctoColors.Accent else OctoColors.TextMuted, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(filesTitle(files), style = OctoType.bodySmall, color = OctoColors.TextPrimary)
            Text(filesLine(files), style = OctoType.caption, color = OctoColors.TextMuted)
        }
    }
}

@Composable
private fun ConfirmField(label: String, typed: String, enabled: Boolean, type: (String) -> Unit, onDone: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = OctoType.formName, color = OctoColors.TextPrimary)
        GlassInput(
            typed,
            { if (enabled) type(it) },
            placeholder = "",
            modifier = Modifier.testTag(CONFIRM_FIELD_TAG),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
        )
    }
}

@Composable
private fun ColumnScope.SheetButtons(label: String, canConfirm: Boolean, working: Boolean, tag: String, confirm: () -> Unit, close: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(OctoColors.TextPrimary.copy(alpha = 0.08f)))
    AnswerButtons(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        first = { AccentButton(label, onClick = confirm, size = ButtonSize.Medium, fill = OctoColors.DestructiveFill, enabled = canConfirm, loading = working, modifier = it.testTag(tag), wrap = true) },
        second = { GlazeButton(CANCEL, close, size = ButtonSize.Medium, enabled = !working, modifier = it, wrap = true) },
    )
}
