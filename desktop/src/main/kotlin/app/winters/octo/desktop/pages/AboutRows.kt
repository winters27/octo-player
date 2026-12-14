package app.winters.octo.desktop.pages

import app.winters.octo.diagnostics.crash.CrashRules

import app.winters.octo.desktop.system.OctopusPainter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import app.winters.octo.design.ControlHeight
import app.winters.octo.design.Corner
import app.winters.octo.design.FrameSize
import app.winters.octo.design.DesktopType
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.MonoFontFamily
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.PopupPadding
import app.winters.octo.design.SettingsSize
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.design.scrollFades
import app.winters.octo.design.scrollbar
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.settings.AppSettings
import app.winters.octo.desktop.system.DesktopServices
import app.winters.octo.desktop.system.LocalSystem
import app.winters.octo.desktop.system.copyBugDetails
import app.winters.octo.desktop.system.logFolder
import app.winters.octo.desktop.update.UpdaterAvailability
import app.winters.octo.update.InstallWhen
import app.winters.octo.update.UpdatePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Settings > About Octo: Octo and its version, a ready update with what is
// new in it, how Octo looks for new versions, and help for a bug report.
@Composable
internal fun AboutRows(app: AppState, settings: AppSettings) {
    val updates = app.updates
    val ready = updates?.ready
    val available = updates?.available
    AboutCard()
    if (updates != null) {
        val prefs = settings.updates
        fun change(edit: (UpdatePrefs) -> UpdatePrefs) = app.settings.update { it.copy(updates = edit(it.updates)) }
        SettingsCard("Updates", OctoIcons.Upgrade) {
            if (ready != null) {
                SettingRow("Update ready: ${ready.version}", updates.installHelp(ready), stable = "Update ready: ...", id = "update-ready") {
                    val system = LocalSystem.current
                    AccentPill(updates.installAction, { updates.install(quit = { system?.quit?.invoke() }) })
                }
                if (ready.notes.isNotBlank()) ReleaseNotes(ready.notes)
            } else if (available != null) {
                val pct = updates.downloadProgress?.let { "Downloading... ${(it * 100f).toInt()}%" }
                val caption = updates.downloadFailed ?: pct ?: "Downloading update in the background..."
                SettingRow("Update available: ${available.version}", caption, stable = "Update ready: ...", id = "update-ready") {
                    if (updates.downloadFailed != null) {
                        RowAction("Try again", { app.scope.launch { updates.check() } }, enabled = !updates.checking)
                    }
                }
                if (available.notes.isNotBlank()) ReleaseNotes(available.notes)
            }
            val availability = updates.availability
            if (availability is UpdaterAvailability.Off || !updates.enabled) {
                SettingRow("New versions", (availability as? UpdaterAvailability.Off)?.why)
                return@SettingsCard
            }
            SwitchRow(
                "Check for updates on startup",
                "Checks a couple seconds after Octo opens and pops up when a new version is out.",
                prefs.checkOnStartup,
            ) { on -> change { it.copy(checkOnStartup = on) } }
            SwitchRow(
                "Check for updates automatically",
                "Looks every few hours and downloads in the background.",
                prefs.checkAutomatically,
            ) { on -> change { it.copy(checkAutomatically = on) } }
            if (updates.selfInstalls) {
                ChoiceRow(
                    "Install updates",
                    installHelp(prefs.install),
                    InstallWhen.entries,
                    prefs.install,
                    ::installName,
                ) { choice -> change { it.copy(install = choice) } }
            }
            SwitchRow(
                "Try early versions",
                "Before they're finished. They can have rough edges.",
                prefs.earlyVersions,
            ) { on -> change { it.copy(earlyVersions = on) } }
            ActionRow(
                "New versions",
                updates.lastLine ?: "Signed releases from GitHub.",
                if (updates.checking) "Checking" else "Check now",
                { app.scope.launch { updates.check() } },
                enabled = !updates.checking,
            )
        }
    }
    SettingsCard("Problems", OctoIcons.Error) {
        val octo = app.accounts.servers.any {
            !CrashRules.kept(app.accounts.crashFacts(it.id), switchOn = true)
        }
        if (octo) {
            SwitchRow(
                "Send crash reports to your Octo server",
                "When Octo crashes or hits an error here, a short report goes to your server: the error, where it happened and the app's version. Never anything to GitHub.",
                settings.crash.send,
            ) { on ->
                app.settings.update { it.copy(crash = it.crash.copy(send = on)) }
                if (on) app.crash?.noteArrived()
            }
        }
        val count by produceState<Int?>(null, app.crash) {
            value = withContext(Dispatchers.IO) { app.crash?.store?.list()?.size ?: 0 }
        }
        SettingRow("Crash reports", count?.let(::crashCaption) ?: " ") {
            RowAction("Open", { openCrashList(app) })
        }
    }
    SettingsCard("Help", OctoIcons.Wrench) {
        SettingRow("Details for a bug report", "Version, graphics and memory, to paste into an issue.") {
            RowAction("Copy", { app.scope.launch { copyBugDetails(app, null, logFolder(app.os)) } })
        }
    }
    SettingsCard("Licenses", OctoIcons.Info) {
        SettingRow("Octo license", OCTO_LICENSE_HELPER) {
            RowAction("Read", { openOctoLicense(app) })
        }
    }
}

private const val OCTO_LICENSE_RESOURCE = "OCTO-LICENSE.txt"
private const val OCTO_LICENSE_HELPER =
    "PolyForm Noncommercial 1.0.0. Free to use and share, not for commercial resale. \"Octo\" and the octopus logo are trademarks of Brandon Winters."

private object OctoLicenseResource

private val OctoLicenseText: String by lazy {
    runCatching {
        OctoLicenseResource::class.java.classLoader
            ?.getResourceAsStream(OCTO_LICENSE_RESOURCE)
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?.replace("\r\n", "\n")
            ?.replace("\r", "\n")
    }.getOrNull()
        ?.takeIf(String::isNotBlank)
        ?: "Octo Player is licensed under PolyForm Noncommercial License 1.0.0: https://polyformproject.org/licenses/noncommercial/1.0.0"
}

internal fun readOctoLicenseText(): String = OctoLicenseText

internal fun openOctoLicense(app: AppState) {
    val close = FocusRequester()
    val text = readOctoLicenseText()
    app.popups.showCentred(
        width = SettingsSize.Column,
        maxHeight = SettingsSize.SheetMax,
        scrim = true,
        scrollsItself = true,
        first = close,
        holdTop = true,
    ) { dismiss ->
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        var viewportHeight by remember { mutableIntStateOf(0) }
        Column(
            Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val step = (viewportHeight * 0.85f).toInt().coerceAtLeast(1)
                    val target = when (event.key) {
                        Key.PageDown -> (scroll.value + step).coerceAtMost(scroll.maxValue)
                        Key.PageUp -> (scroll.value - step).coerceAtLeast(0)
                        Key.MoveHome -> 0
                        Key.MoveEnd -> scroll.maxValue
                        else -> return@onPreviewKeyEvent false
                    }
                    scope.launch { scroll.scrollTo(target) }
                    true
                },
        ) {
            PopupPadding {
                SheetQuestion("Octo license", "PolyForm Noncommercial 1.0.0 and trademark notice.")
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .padding(vertical = Space.S)
                        .clip(Corner.PanelShape)
                        .background(OctoColors.SurfaceRaised)
                        .border(FrameSize.Hairline, OctoColors.Edge, Corner.PanelShape)
                        .onSizeChanged { viewportHeight = it.height },
                ) {
                    SelectionContainer {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .scrollbar(scroll, resting = true, top = Space.S, bottom = Space.S)
                                .scrollFades(scroll, Space.Page, eased = true)
                                .verticalScroll(scroll)
                                .padding(horizontal = Space.Xl, vertical = Space.L),
                        ) {
                            Txt(
                                text,
                                DesktopType.meta.copy(fontFamily = MonoFontFamily),
                                OctoColors.TextSecondary,
                                maxLines = Int.MAX_VALUE,
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = Space.Xs, bottom = Space.Xs),
                    horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlazeCapsule(null, "Copy", { copyOctoLicense(app, text) }, height = ControlHeight.L)
                    GlazeCapsule(null, "Close", dismiss, Modifier.focusRequester(close), height = ControlHeight.L)
                }
            }
        }
    }
}

private fun copyOctoLicense(app: AppState, text: String) {
    val ok = runCatching { DesktopServices.clipboard.put(text) }.isSuccess
    app.notice = if (ok) "Copied the license." else "Could not copy the license."
}

// Octo's octopus, and its name with the version beside it.
@Composable
private fun AboutCard() {
    val octopus = remember { octopusPicture() }
    Card {
        Row(
            Modifier.padding(horizontal = RowInset, vertical = Space.Xl),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.Xl),
        ) {
            Image(octopus, contentDescription = null, modifier = Modifier.size(FrameSize.OpeningMark / 2))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.M)) {
                Txt("Octo", DesktopType.section, modifier = Modifier.alignByBaseline())
                val version = appVersion()
                Txt(if (version.first().isDigit()) "Version $version" else version, DesktopType.meta, OctoColors.TextMuted, Modifier.alignByBaseline())
            }
        }
    }
}

// A release's notes under its row, their first lines: a "- " item drawn
// as a bullet, its words hanging clear of it when they run on.
@Composable
private fun ReleaseNotes(notes: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = RowInset, vertical = Space.L), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
        notes.trim().lines().filter { it.isNotBlank() }.take(NOTES_LINES).forEach { line ->
            val item = noteItem(line)
            if (item == null) {
                Txt(line.trim(), DesktopType.meta, OctoColors.TextSecondary, maxLines = 3)
            } else {
                Row {
                    Txt("•", DesktopType.meta, OctoColors.TextSecondary, Modifier.width(NoteIndent))
                    Txt(item, DesktopType.meta, OctoColors.TextSecondary, Modifier.weight(1f), maxLines = 3)
                }
            }
        }
    }
}

// A note's words when it is a "- " (or "* ") item, else null.
internal fun noteItem(line: String): String? {
    val trimmed = line.trimStart()
    return if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) trimmed.drop(2).trim() else null
}

// How far a note item's words hang in from its bullet.
private val NoteIndent = Space.L

// The octopus the window opens on, drawn from the vector at its size.
private fun octopusPicture(): Painter = OctopusPainter()

// How many lines of a release's notes show under its row.
private const val NOTES_LINES = 12

internal fun installName(choice: InstallWhen): String = when (choice) {
    InstallWhen.Ask -> "Ask me"
    InstallWhen.OnQuit -> "When I quit"
}

private fun installHelp(choice: InstallWhen): String = when (choice) {
    InstallWhen.Ask -> "A ready update waits here until you choose Restart to update."
    InstallWhen.OnQuit -> "A ready update goes in when you quit Octo, and it's new the next time you open it."
}
