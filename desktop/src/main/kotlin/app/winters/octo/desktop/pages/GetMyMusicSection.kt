// Bring your music on the desktop: a tile for each service with its mark, which opens the
// heads-up sheet first (HeadsUpSheet.kt); only the sheet's Open TuneMyMusic leaves the app. Then
// the wait for the file it saves, which comes back by the file window, a drop on the page or a
// pasted list, and what the server made of it: the result, and the Keep copies here card.
package app.winters.octo.desktop.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.CardEdge
import app.winters.octo.design.DesktopType
import app.winters.octo.design.GlassField
import app.winters.octo.design.Glyph
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.IconAction
import app.winters.octo.design.IconSize
import app.winters.octo.design.LocalPopups
import app.winters.octo.design.MenuTitle
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoDuration
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoInk
import app.winters.octo.design.PopupHost
import app.winters.octo.design.PopupPadding
import app.winters.octo.design.ProgressRing
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.design.hoverLift
import app.winters.octo.design.motionScale
import app.winters.octo.design.octoTween
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.imports.chooseImportFile
import app.winters.octo.desktop.imports.sendImportFile
import app.winters.octo.desktop.ui.BrandMarkImage
import app.winters.octo.desktop.ui.TileMarkSize
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ImportServiceLink
import app.winters.octo.subsonic.ImportServices
import app.winters.octo.ui.imports.BRING_MORE
import app.winters.octo.ui.imports.IMPORT
import app.winters.octo.ui.imports.ImportModel
import app.winters.octo.ui.imports.ImportStep
import app.winters.octo.ui.imports.OPEN_THE_LIST
import app.winters.octo.ui.imports.OPEN_TUNEMYMUSIC_AGAIN
import app.winters.octo.ui.imports.PASTED_LIST_NAME
import app.winters.octo.ui.imports.PASTE_A_LIST
import app.winters.octo.ui.imports.PASTE_LINE
import app.winters.octo.ui.imports.ROW_PLAY
import app.winters.octo.ui.imports.SHOW_THE_STEPS
import app.winters.octo.ui.imports.USE_A_FILE
import app.winters.octo.ui.imports.USE_DOWNLOADED_FILE
import app.winters.octo.ui.imports.WAITING_ANY_LINE
import app.winters.octo.ui.imports.WHERE_LINE
import app.winters.octo.ui.imports.WHERE_TITLE
import app.winters.octo.ui.imports.ADD_THE_LIST
import app.winters.octo.ui.imports.brandMark
import app.winters.octo.ui.imports.service
import app.winters.octo.ui.imports.waitingLine
import app.winters.octo.ui.imports.waitingTitle
import kotlinx.coroutines.launch

internal fun getDetail(model: ImportModel): String = stepDetail(model.step)

private fun stepDetail(step: ImportStep): String = when (step) {
    ImportStep.Choose -> OctoStrings.t("imports.desktop.get_detail")
    is ImportStep.Waiting -> waitingTitle(step.service)
    is ImportStep.Sending -> OctoStrings.t("imports.desktop.sending", "file" to step.name)
    is ImportStep.Sent -> OctoStrings.t("imports.sent")
    is ImportStep.HeadsUp -> stepDetail(step.from)
}

@Composable
internal fun GetMyMusicSection(app: AppState, model: ImportModel, services: ImportServices) {
    val scope = rememberCoroutineScope()
    val popups = LocalPopups.current
    val step = model.step
    val pickFile: () -> Unit = { scope.launch { chooseImportFile()?.let { sendImportFile(scope, model, it) } } }
    val paste = { askToPaste(popups, model) }
    val grid = @Composable {
        val choosing = step == ImportStep.Choose || (step as? ImportStep.HeadsUp)?.from == ImportStep.Choose
        Column(Modifier.padding(horizontal = RowInset), verticalArrangement = Arrangement.spacedBy(Space.Xs)) {
            Txt(if (choosing) WHERE_TITLE else OctoStrings.t("imports.desktop.pick_another"), DesktopType.emphasis, OctoColors.TextPrimary, maxLines = 2)
            if (choosing) Txt(WHERE_LINE, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
        }
        ServiceGrid(services.services, chosen = step.service?.id, enabled = step !is ImportStep.Sending, onPick = model::choose)
    }
    StepContent(app, model, step, grid, pickFile, paste)
}

@Composable
private fun StepContent(app: AppState, model: ImportModel, step: ImportStep, grid: @Composable () -> Unit, pickFile: () -> Unit, paste: () -> Unit) {
    when (step) {
        ImportStep.Choose -> {
            grid()
            Said(model)
            Group(OctoStrings.t("imports.desktop.have_file")) {
                ActionRow(USE_A_FILE, OctoStrings.t("imports.desktop.file_kinds"), OctoStrings.t("imports.desktop.choose_file"), pickFile)
                ActionRow(PASTE_A_LIST, PASTE_LINE, OctoStrings.t("imports.desktop.paste"), paste)
            }
        }
        is ImportStep.Waiting -> {
            WaitingCard(model, step.service, pickFile, paste)
            grid()
        }
        is ImportStep.Sending -> {
            Rows {
                SettingRow(OctoStrings.t("imports.desktop.sending", "file" to step.name), OctoStrings.t("imports.desktop.sending_line")) {
                    ProgressRing(null, size = IconSize.Transport)
                }
            }
            grid()
        }
        is ImportStep.Sent -> {
            SentCard(app, model, step)
            grid()
        }
        is ImportStep.HeadsUp -> StepContent(app, model, step.from, grid, pickFile, paste)
    }
}

@Composable
private fun WaitingCard(model: ImportModel, service: ImportServiceLink?, pickFile: () -> Unit, paste: () -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(horizontal = RowInset, vertical = Space.L), verticalArrangement = Arrangement.spacedBy(Space.M)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.M)) {
                service?.let { brandMark(it.id) }?.let { BrandMarkImage(it, TileMarkSize) }
                Txt(waitingTitle(service), DesktopType.emphasis, OctoColors.TextPrimary, Modifier.weight(1f), maxLines = 2)
            }
            Txt(service?.let(::waitingLine) ?: WAITING_ANY_LINE, DesktopType.body, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE)
            Txt(OctoStrings.t("imports.desktop.drop_here"), DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
            ImportButtons {
                AccentButton(USE_DOWNLOADED_FILE, pickFile, size = ButtonSize.Medium, fill = OctoColors.Accent, wrap = true)
                GlazeCapsule(null, PASTE_A_LIST, paste)
            }
            ImportButtons {
                if (service != null) {
                    RowAction(SHOW_THE_STEPS, model::showSteps, icon = OctoIcons.Info)
                    RowAction(OPEN_TUNEMYMUSIC_AGAIN, { model.openExport(service) }, icon = OctoIcons.Globe)
                }
                RowAction(OctoStrings.t("imports.desktop.pick_another"), model::backToServices)
            }
        }
    }
    Said(model)
}

@Composable
private fun SentCard(app: AppState, model: ImportModel, step: ImportStep.Sent) {
    val mode = app.outsideMusic
    val me = app.importsMe
    val result = model.resultCard(mode, me)
    val notice = model.approvalNotice(mode, me)
    val playable = model.overview?.lists.orEmpty().filter { it.id in step.listIds }.playableBiggest()
    Card {
        Column(Modifier.fillMaxWidth().padding(horizontal = RowInset, vertical = Space.L), verticalArrangement = Arrangement.spacedBy(Space.M)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.M)) {
                Glyph(OctoIcons.Check, size = IconSize.Inline, tint = OctoColors.SignalGreen)
                Txt(result?.title ?: step.message, DesktopType.emphasis, OctoColors.TextPrimary, Modifier.weight(1f), maxLines = 3)
            }
            if (result != null) {
                Txt(result.line, DesktopType.body, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE)
                Txt(step.message, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
            }
            notice?.let { Txt(it, DesktopType.body, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE) }
            ImportButtons {
                if (playable != null) {
                    AccentButton(ROW_PLAY, { app.playImportList(playable, null) }, size = ButtonSize.Medium, fill = OctoColors.Accent, wrap = true)
                    GlazeCapsule(null, OPEN_THE_LIST, { app.openImportList(playable) })
                } else {
                    AccentButton(OctoStrings.t("imports.desktop.see_lists"), { showSection(IMPORT, "lists") }, size = ButtonSize.Medium, fill = OctoColors.Accent, wrap = true)
                }
                GlazeCapsule(null, BRING_MORE, model::backToServices)
            }
        }
    }
    model.keepCard(mode, me)?.let { KeepCopiesCard(model, it, pickLists = { showSection(IMPORT, "lists") }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportButtons(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.M), verticalArrangement = Arrangement.spacedBy(Space.M)) { content() }
}

private val TileMin = 188.dp
private val TileShape = RoundedCornerShape(12.dp)
private val TileType = DesktopType.emphasis.copy(fontSize = 15.sp)
private val TileRing = 1.5.dp
private val TileGap = 10.dp

@Composable
private fun ServiceGrid(services: List<ImportServiceLink>, chosen: String?, enabled: Boolean, onPick: (ImportServiceLink) -> Unit) {
    if (services.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = Space.M
        val columns = ((maxWidth + gap) / (TileMin + gap)).toInt().coerceIn(2, 5)
        val width = (maxWidth - gap * (columns - 1)) / columns
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            services.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { service ->
                        ServiceTile(service, service.id == chosen, enabled, Modifier.width(width)) { onPick(service) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServiceTile(service: ImportServiceLink, chosen: Boolean, enabled: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val motion = motionScale()
    val ring by animateColorAsState(if (chosen) OctoColors.Accent else CardEdge, octoTween(motion, OctoDuration.Fill), label = "tile-ring")
    val mark = brandMark(service.id)
    Box(
        modifier
            .heightIn(min = 56.dp)
            .clip(TileShape)
            .border(if (chosen) TileRing else 1.dp, ring, TileShape)
            .hoverLift(TileShape)
            .alpha(if (enabled) 1f else OctoInk.DisabledAlpha)
            .pointerHoverIcon(PointerIcon.Hand)
            .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = onPick)
            .testTag("service-${service.id}"),
    ) {
        Row(
            Modifier.align(Alignment.CenterStart).padding(start = Space.L, end = Space.Xxl, top = Space.M, bottom = Space.M),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (mark != null) {
                BrandMarkImage(mark, TileMarkSize, Modifier.testTag("mark-${service.id}"))
                Spacer(Modifier.width(TileGap))
            }
            BasicText(
                service.name,
                style = TileType.copy(color = OctoColors.TextPrimary),
                maxLines = 2,
                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = TileType.fontSize),
            )
        }
        if (chosen) Glyph(OctoIcons.Check, Modifier.align(Alignment.TopEnd).padding(8.dp), size = 14.dp, tint = OctoColors.Accent, exact = true)
    }
}

internal fun askToPaste(popups: PopupHost, model: ImportModel) {
    popups.showCentred(width = 520.dp, scrim = true) { close ->
        var text by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        Row(
            Modifier.fillMaxWidth().padding(end = Space.L),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { MenuTitle(PASTE_A_LIST) }
            IconAction(OctoIcons.Close, OctoStrings.t("action.close"), close, size = 32.dp, iconSize = IconSize.Toolbar)
        }
        PopupPadding {
            Txt(PASTE_LINE, DesktopType.meta, OctoColors.TextMuted, maxLines = 2)
            GlassField(name, { name = it }, Modifier.fillMaxWidth(), placeholder = OctoStrings.t("imports.desktop.paste_name", "list" to PASTED_LIST_NAME))
            GlassField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = OctoStrings.t("imports.desktop.paste_example"), lines = 9)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End)) {
                GlazeCapsule(null, OctoStrings.t("action.cancel"), close)
                GlazeCapsule(OctoIcons.Add, ADD_THE_LIST, {
                    close()
                    model.sendText(text, name.trim())
                }, lit = true, enabled = text.isNotBlank())
            }
        }
    }
}
