package app.winters.octo.desktop.update

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.CardEdge
import app.winters.octo.design.CardFill
import app.winters.octo.design.ControlHeight
import app.winters.octo.design.Corner
import app.winters.octo.design.DesktopType
import app.winters.octo.design.FrameSize
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.IconAction
import app.winters.octo.design.IconSize
import app.winters.octo.design.MenuSeparator
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.SettingsSize
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.design.scrollFades
import app.winters.octo.design.scrollbar
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.pages.capsMiddle
import app.winters.octo.desktop.pages.noteItem
import app.winters.octo.desktop.system.LocalSystem
import app.winters.octo.desktop.system.OctopusPainter
import app.winters.octo.desktop.ui.LocalWindowShown
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Test tag on the update glaze dialog.
internal const val UPDATE_POPUP_TAG = "update-popup"

// Watches for an update found by the startup or background check and opens
// a centered glaze popup once the window is visible and clear of other popups.
// Stays quiet if the listener is already looking at Settings > About.
@Composable
internal fun FollowUpdatePrompt(app: AppState) {
    val updates = app.updates ?: return
    val settings by app.settings.state.collectAsState()
    val shown = LocalWindowShown.current
    val system = LocalSystem.current
    val promptTag = updates.promptTag
    val dismissedTag = settings.updates.dismissedTag
    val onAbout = app.inSettings && app.settingsUi.page == SettingsKey.About
    val busy = app.popups.open || app.popups.busy
    LaunchedEffect(promptTag, dismissedTag, shown, busy, onAbout) {
        if (!shown || busy || onAbout) return@LaunchedEffect
        val tag = promptTag ?: return@LaunchedEffect
        if (!updates.shouldShowPrompt(dismissedTag)) return@LaunchedEffect
        updates.markPromptShown(tag)
        showUpdatePopup(app, updates) { system?.quit?.invoke() }
    }
}

// Opens the centered glaze popup for the current available or ready update.
fun showUpdatePopup(app: AppState, updates: DesktopUpdates, quit: () -> Unit) {
    val primary = FocusRequester()
    app.popups.showCentred(
        width = SettingsSize.Sheet,
        scrim = true,
        scrollsItself = true,
        first = primary,
        holdTop = true,
    ) { close ->
        UpdatePopupContent(app, updates, primary, quit, close)
    }
}

@Composable
private fun ColumnScope.UpdatePopupContent(
    app: AppState,
    updates: DesktopUpdates,
    primaryFocus: FocusRequester,
    quit: () -> Unit,
    close: () -> Unit,
) {
    val ready = updates.ready
    val available = updates.available
    val tag = ready?.tag ?: available?.tag
    val version = ready?.version ?: available?.version
    val notes = ready?.notes ?: available?.notes.orEmpty()
    val running = updates.runningVersion
    val progress = updates.downloadProgress
    val failed = updates.downloadFailed
    var installed by remember { mutableStateOf(false) }

    // Remembering the last tag shown so Escape or clicking outside still
    // records dismissal for this release.
    val shownTag = remember { arrayOfNulls<String>(1) }
    if (tag != null) shownTag[0] = tag
    DisposableEffect(Unit) {
        onDispose {
            val dismissed = shownTag[0]
            if (!installed && dismissed != null) updates.dismissPrompt(dismissed)
        }
    }

    if (version == null) {
        LaunchedEffect(Unit) { close() }
        return
    }

    fun later() {
        shownTag[0]?.let(updates::dismissPrompt)
        close()
    }

    val octopus = remember { OctopusPainter() }
    val headerCaps = capsMiddle(OctoType.section)

    Column(
        Modifier
            .fillMaxWidth()
            .testTag(UPDATE_POPUP_TAG)
            .padding(start = Space.Xl, end = Space.Xl, top = Space.L, bottom = Space.L),
        verticalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        // Header: vector octopus, version heading, current version, and close button.
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Space.L),
        ) {
            Image(
                octopus,
                contentDescription = null,
                modifier = Modifier
                    .size(ControlHeight.L)
                    .align(Alignment.CenterVertically),
            )
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Space.Xxs),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.S)) {
                    Txt(
                        "Octo $version is out",
                        OctoType.section,
                        OctoColors.TextPrimary,
                        Modifier
                            .weight(1f)
                            .alignBy(FirstBaseline)
                            .semantics { heading() },
                        maxLines = 2,
                    )
                    IconAction(
                        OctoIcons.Close,
                        "Dismiss update",
                        ::later,
                        modifier = Modifier.alignBy { it.measuredHeight / 2 + headerCaps },
                        size = ControlHeight.S,
                        iconSize = IconSize.Inline,
                        tint = OctoColors.TextSecondary,
                    )
                }
                val subtitle = if (running != null) "You're on $running" else "A new version of Octo is available."
                Txt(subtitle, DesktopType.meta, OctoColors.TextSecondary, maxLines = 1)
            }
        }

        // Release notes on a stepped-up surface so they separate cleanly from the header and actions.
        val lines = remember(notes) { notes.trim().lines().filter { it.isNotBlank() } }
        if (lines.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.S)) {
                Txt("WHAT'S NEW", DesktopType.label, OctoColors.TextMuted)
                val scroll = rememberScrollState()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = SettingsSize.EqPlot + SettingsSize.EqPlot)
                        .clip(Corner.PanelShape)
                        .background(CardFill)
                        .border(FrameSize.Hairline, CardEdge, Corner.PanelShape)
                        .scrollbar(scroll, resting = true)
                        .scrollFades(scroll, Space.Xl, eased = true)
                        .verticalScroll(scroll)
                        .padding(horizontal = Space.L, vertical = Space.M),
                    verticalArrangement = Arrangement.spacedBy(Space.Xs),
                ) {
                    lines.forEach { line ->
                        val item = noteItem(line)
                        if (item == null) {
                            Txt(line.trim(), DesktopType.meta, OctoColors.TextSecondary, maxLines = 4)
                        } else {
                            Row {
                                Txt("•", DesktopType.meta, OctoColors.TextMuted, Modifier.width(Space.L))
                                Txt(item, DesktopType.meta, OctoColors.TextSecondary, Modifier.weight(1f), maxLines = 4)
                            }
                        }
                    }
                }
            }
        }

        // Download progress, failure message, or ready install summary.
        when {
            ready != null -> {
                Txt(updates.installHelp(ready), DesktopType.meta, OctoColors.TextSecondary, maxLines = 3)
            }
            failed != null -> {
                Txt(failed, DesktopType.meta, OctoColors.SignalOrange, maxLines = 3)
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(Space.S)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Txt("Downloading update...", DesktopType.meta, OctoColors.TextSecondary)
                        val pct = progress?.let { "${(it * 100f).roundToInt()}%" } ?: "Starting..."
                        Txt(pct, DesktopType.meta, OctoColors.TextMuted)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(Space.Xs)
                            .clip(CircleShape)
                            .background(CardEdge),
                    ) {
                        val fill = (progress ?: 0f).coerceIn(0f, 1f)
                        if (fill > 0f) {
                            Box(
                                Modifier
                                    .fillMaxWidth(fill)
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .background(OctoColors.Accent),
                            )
                        }
                    }
                }
            }
        }

        val installError = updates.lastLine.takeIf { ready != null && it != null }
        if (installError != null) {
            Txt(installError, DesktopType.meta, OctoColors.SignalOrange, maxLines = 2)
        }
    }

    MenuSeparator()

    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = Space.Xl, end = Space.Xl, top = Space.L, bottom = Space.M),
        horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlazeCapsule(null, "Later", ::later)
        when {
            ready != null -> AccentButton(
                updates.installAction,
                {
                    installed = true
                    if (updates.install(quit = quit)) {
                        close()
                    } else {
                        installed = false
                    }
                },
                Modifier.focusRequester(primaryFocus),
                size = ButtonSize.Medium,
            )
            failed != null -> AccentButton(
                "Try again",
                { app.scope.launch { updates.check(prompt = false) } },
                Modifier.focusRequester(primaryFocus),
                enabled = !updates.checking,
                size = ButtonSize.Medium,
            )
            else -> AccentButton(
                "Downloading...",
                {},
                Modifier.focusRequester(primaryFocus),
                enabled = false,
                size = ButtonSize.Medium,
            )
        }
    }
}
