// The heads-up sheet a Bring your music tile opens before anything leaves the app: the service's
// mark and title, where TuneMyMusic takes the person, its four steps for that service, what to
// bring back to the desktop, and two buttons. Only Open TuneMyMusic opens the export page, as the
// server sent its address; Not now, the close button, Escape and a click on the dimmed page go back
// to the step under the sheet. The sheet follows the step (ImportStep.HeadsUp) and closes itself
// once the step moves on, so the two never disagree.
package app.winters.octo.desktop.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.DesktopType
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.IconAction
import app.winters.octo.design.IconSize
import app.winters.octo.design.LocalTabStops
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.PopupHost
import app.winters.octo.design.Separator
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.desktop.ui.BrandMarkImage
import app.winters.octo.desktop.ui.SheetMarkSize
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.ui.imports.BrandMark
import app.winters.octo.ui.imports.GuidePlatform
import app.winters.octo.ui.imports.ImportGuide
import app.winters.octo.ui.imports.ImportModel
import app.winters.octo.ui.imports.ImportStep
import app.winters.octo.ui.imports.brandMark
import app.winters.octo.ui.imports.importGuide

fun showHeadsUp(popups: PopupHost, model: ImportModel) {
    val step = model.step as? ImportStep.HeadsUp ?: return
    popups.showCentred(width = HeadsUpWidth, maxHeight = HeadsUpMaxHeight, scrim = true, scrollsItself = true) { close ->
        key(step.service.id) { HeadsUpPopup(step, model, close) }
    }
}

@Composable
private fun ColumnScope.HeadsUpPopup(opened: ImportStep.HeadsUp, model: ImportModel, close: () -> Unit) {
    DisposableEffect(opened) { onDispose { if (model.step === opened) model.dismissHeadsUp() } }
    val step = model.step as? ImportStep.HeadsUp
    if (step == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    HeadsUpCard(importGuide(step.service, GuidePlatform.Desktop), brandMark(step.service.id), open = model::confirmOpen, notNow = model::dismissHeadsUp)
}

@Composable
fun ColumnScope.HeadsUpCard(guide: ImportGuide, mark: BrandMark?, open: () -> Unit, notNow: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
    Row(
        Modifier.fillMaxWidth().padding(start = Space.Page, end = Space.Xl, top = Space.Xl, bottom = Space.M),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        if (mark != null) BrandMarkImage(mark, SheetMarkSize, Modifier.testTag(HEADS_UP_MARK_TAG))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
            Txt(guide.title, OctoType.headline, OctoColors.TextPrimary, maxLines = 2)
            Txt(guide.line, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
        }
        CompositionLocalProvider(LocalTabStops provides false) {
            IconAction(OctoIcons.Close, OctoStrings.t("action.close"), notNow, size = 32.dp, iconSize = IconSize.Toolbar)
        }
    }
    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.Page, vertical = Space.M),
        verticalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        guide.steps.forEachIndexed { index, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.L), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(StepBadge).background(OctoColors.AccentTonal, CircleShape), contentAlignment = Alignment.Center) {
                    Txt("${index + 1}", DesktopType.label, OctoColors.TextPrimary)
                }
                Txt(step, DesktopType.body, OctoColors.TextPrimary, Modifier.weight(1f).testTag("$HEADS_UP_STEP_TAG-$index"), maxLines = Int.MAX_VALUE)
            }
        }
        Txt(guide.back, DesktopType.body, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE)
    }
    Separator()
    Row(
        Modifier.fillMaxWidth().padding(start = Space.Page, end = Space.Page, top = Space.L, bottom = Space.Xl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
    ) {
        GlazeCapsule(null, guide.notNow, notNow, Modifier.testTag(HEADS_UP_NOT_NOW_TAG))
        AccentButton(guide.open, open, Modifier.widthIn(min = 180.dp).focusRequester(focus).testTag(HEADS_UP_OPEN_TAG), size = ButtonSize.Medium, fill = OctoColors.Accent)
    }
}

const val HEADS_UP_OPEN_TAG = "heads-up-open"
const val HEADS_UP_NOT_NOW_TAG = "heads-up-not-now"
const val HEADS_UP_MARK_TAG = "heads-up-mark"
const val HEADS_UP_STEP_TAG = "heads-up-step"

private val HeadsUpWidth = 520.dp
private val HeadsUpMaxHeight = 2000.dp
private val StepBadge = 22.dp
