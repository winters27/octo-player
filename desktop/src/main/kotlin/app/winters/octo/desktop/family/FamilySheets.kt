// Removing someone from the family (a manager) and leaving it (a member) on the desktop, each a
// sheet in the middle of the window over the page dimmed: what goes and what stays, the choices
// the Family web page offers, the username typed to confirm, and the server's answer inside the
// sheet. While its call runs a sheet cannot be closed. Each sheet follows the model's own state
// (removeSheet, leaveSheet) and closes itself once that is gone.
package app.winters.octo.desktop.family

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.CardEdge
import app.winters.octo.design.CardFill
import app.winters.octo.design.DesktopType
import app.winters.octo.design.FocusRing
import app.winters.octo.design.GlassField
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.IconAction
import app.winters.octo.design.IconSize
import app.winters.octo.design.LocalTabStops
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoSwitch
import app.winters.octo.design.OctoType
import app.winters.octo.design.PopupHost
import app.winters.octo.design.ProgressRing
import app.winters.octo.design.Separator
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.design.hoverLift
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.MemberFiles
import app.winters.octo.ui.family.CANCEL
import app.winters.octo.ui.family.FamilyModel
import app.winters.octo.ui.family.LeaveSheet
import app.winters.octo.ui.family.RemoveSheet
import app.winters.octo.ui.family.filesLine
import app.winters.octo.ui.family.filesTitle

fun showRemove(popups: PopupHost, model: FamilyModel) {
    val sheet = model.removeSheet ?: return
    val id = sheet.id
    popups.showCentred(width = SheetWidth, maxHeight = SheetMaxHeight, scrim = true, scrollsItself = true, busy = { model.removeSheet?.working == true }) { close ->
        key(id, sheet.member.username) { RemovePopup(id, model, close) }
    }
}

fun showLeave(popups: PopupHost, model: FamilyModel) {
    val sheet = model.leaveSheet ?: return
    val id = sheet.id
    popups.showCentred(width = SheetWidth, maxHeight = SheetMaxHeight, scrim = true, scrollsItself = true, busy = { model.leaveSheet?.working == true }) { close ->
        key(id) { LeavePopup(id, model, close) }
    }
}

@Composable
private fun ColumnScope.RemovePopup(id: Int, model: FamilyModel, close: () -> Unit) {
    DisposableEffect(id) { onDispose { if (model.removeSheet?.id == id) model.closeRemove() } }
    val sheet = model.removeSheet
    if (sheet == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    RemoveCard(sheet, model::chooseFiles, model::keepAccount, model::typeRemove, cancel = model::closeRemove, confirm = model::confirmRemove)
}

@Composable
private fun ColumnScope.LeavePopup(id: Int, model: FamilyModel, close: () -> Unit) {
    DisposableEffect(id) { onDispose { if (model.leaveSheet?.id == id) model.closeLeave() } }
    val sheet = model.leaveSheet
    if (sheet == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    LeaveCard(sheet, model::typeLeave, cancel = model::closeLeave, confirm = model::confirmLeave)
}

@Composable
fun ColumnScope.RemoveCard(
    sheet: RemoveSheet,
    choose: (MemberFiles) -> Unit,
    keepAccount: (Boolean) -> Unit,
    type: (String) -> Unit,
    cancel: () -> Unit,
    confirm: () -> Unit,
) {
    SheetHeader(sheet.title, sheet.line, cancel, enabled = !sheet.working)
    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.Page, vertical = Space.M),
        verticalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        Label(sheet.filesTitle)
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(Space.S)) {
            MemberFiles.entries.forEach { files ->
                FilesChoice(files, sheet.files == files, enabled = !sheet.working) { choose(files) }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .hoverLift(ChoiceShape, clickable = !sheet.working)
                .toggleable(value = sheet.keepAccount, enabled = !sheet.working, interactionSource = null, indication = FocusRing(ChoiceShape), role = Role.Switch, onValueChange = keepAccount)
                .padding(horizontal = Space.L, vertical = Space.M)
                .testTag(REMOVE_KEEP_ACCOUNT_TAG),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.L),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
                Txt(sheet.keepAccountTitle, DesktopType.body, OctoColors.TextPrimary, maxLines = Int.MAX_VALUE)
                Txt(sheet.keepAccountLine, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
            }
            OctoSwitch(sheet.keepAccount, keepAccount, Modifier.focusProperties { canFocus = false }.semantics { hideFromAccessibility() }, enabled = !sheet.working)
        }
        TypeToConfirm(sheet.typeLabel, sheet.typed, type, enabled = !sheet.working, submit = { if (sheet.canConfirm) confirm() })
        sheet.errorText?.let { Txt(it, DesktopType.meta, OctoColors.SignalOrange, Modifier.testTag(SHEET_ERROR_TAG), maxLines = Int.MAX_VALUE) }
    }
    SheetFooter(cancel, enabled = !sheet.working) {
        AccentButton(sheet.button, confirm, Modifier.testTag(SHEET_CONFIRM_TAG), enabled = sheet.canConfirm, loading = sheet.working, size = ButtonSize.Medium, fill = OctoColors.DestructiveFill, wrap = true)
    }
}

@Composable
fun ColumnScope.LeaveCard(sheet: LeaveSheet, type: (String) -> Unit, cancel: () -> Unit, confirm: () -> Unit) {
    SheetHeader(sheet.title, null, cancel, enabled = !sheet.working)
    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.Page, vertical = Space.M),
        verticalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.S)) {
            sheet.lines.forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(Space.M), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = BulletTop).size(Bullet).background(OctoColors.TextMuted, CircleShape))
                    Txt(line, DesktopType.body, OctoColors.TextPrimary, Modifier.weight(1f), maxLines = Int.MAX_VALUE)
                }
            }
        }
        TypeToConfirm(sheet.typeLabel, sheet.typed, type, enabled = !sheet.working, submit = { if (sheet.canConfirm) confirm() })
        sheet.errorText?.let { Txt(it, DesktopType.meta, OctoColors.SignalOrange, Modifier.testTag(SHEET_ERROR_TAG), maxLines = Int.MAX_VALUE) }
    }
    SheetFooter(cancel, enabled = !sheet.working) {
        AccentButton(sheet.button, confirm, Modifier.testTag(SHEET_CONFIRM_TAG), enabled = sheet.canConfirm, loading = sheet.working, size = ButtonSize.Medium, fill = OctoColors.DestructiveFill, wrap = true)
    }
}

@Composable
private fun SheetHeader(title: String, line: String?, close: () -> Unit, enabled: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = Space.Page, end = Space.Xl, top = Space.Xl, bottom = Space.M),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xs)) {
            Txt(title, OctoType.headline, OctoColors.TextPrimary, maxLines = Int.MAX_VALUE)
            line?.let { Txt(it, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE) }
        }
        CompositionLocalProvider(LocalTabStops provides false) {
            IconAction(OctoIcons.Close, OctoStrings.t("action.close"), close, size = 32.dp, iconSize = IconSize.Toolbar, enabled = enabled)
        }
    }
}

@Composable
private fun FilesChoice(files: MemberFiles, chosen: Boolean, enabled: Boolean, onPick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ChoiceHeight)
            .background(if (chosen) OctoColors.AccentSelected else CardFill, ChoiceShape)
            .border(if (chosen) ChosenRing else 1.dp, if (chosen) OctoColors.Accent else CardEdge, ChoiceShape)
            .hoverLift(ChoiceShape, clickable = enabled)
            .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = onPick)
            .padding(horizontal = Space.L, vertical = Space.M)
            .testTag("files-${files.name}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        Box(Modifier.size(Radio).border(ChosenRing, if (chosen) OctoColors.Accent else OctoColors.TextMuted, CircleShape), contentAlignment = Alignment.Center) {
            if (chosen) Box(Modifier.size(RadioDot).background(OctoColors.Accent, CircleShape))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
            Txt(filesTitle(files), DesktopType.body, OctoColors.TextPrimary, maxLines = Int.MAX_VALUE)
            Txt(filesLine(files), DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
        }
    }
}

@Composable
private fun TypeToConfirm(label: String, typed: String, type: (String) -> Unit, enabled: Boolean, submit: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.S)) {
        Label(label)
        GlassField(typed, type, Modifier.fillMaxWidth().testTag(SHEET_TYPED_TAG), enabled = enabled, onSubmit = submit)
    }
}

@Composable
private fun SheetFooter(cancel: () -> Unit, enabled: Boolean, confirm: @Composable () -> Unit) {
    Separator()
    Row(
        Modifier.fillMaxWidth().padding(start = Space.Page, end = Space.Page, top = Space.L, bottom = Space.Xl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
    ) {
        GlazeCapsule(null, CANCEL, cancel, enabled = enabled)
        confirm()
    }
}

const val SHEET_CONFIRM_TAG = "family-sheet-confirm"
const val SHEET_TYPED_TAG = "family-sheet-typed"
const val SHEET_ERROR_TAG = "family-sheet-error"
const val REMOVE_KEEP_ACCOUNT_TAG = "family-remove-keep-account"

private val SheetWidth = 520.dp
private val SheetMaxHeight = 2000.dp
private val ChoiceShape = RoundedCornerShape(12.dp)
private val ChoiceHeight = 52.dp
private val ChosenRing = 1.5.dp
private val Radio = 18.dp
private val RadioDot = 8.dp
private val Bullet = 5.dp
private val BulletTop = 8.dp
