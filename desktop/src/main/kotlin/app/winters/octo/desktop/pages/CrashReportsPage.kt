package app.winters.octo.desktop.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.winters.octo.design.ControlHeight
import app.winters.octo.design.DesktopType
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.PopupPadding
import app.winters.octo.design.SettingsSize
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.audio.EnginePanic
import app.winters.octo.desktop.system.GitHubIssues
import app.winters.octo.desktop.system.IssueLookup
import app.winters.octo.desktop.system.openInBrowser
import app.winters.octo.diagnostics.crash.CrashRecord
import app.winters.octo.diagnostics.crash.CrashReports
import app.winters.octo.diagnostics.crash.CrashRules
import app.winters.octo.diagnostics.crash.CrashState
import app.winters.octo.diagnostics.crash.Draft
import app.winters.octo.diagnostics.crash.IssueDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

private val WHEN = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a")

// The state as the person reads it, in the words the phones use (this
// computer says "device"). `server` is the kept server's label, or empty.
internal fun crashStateWords(state: CrashState, server: String): String = when (state) {
    CrashState.Held -> "Waiting a moment"
    CrashState.Waiting -> "Waiting to send"
    CrashState.Sent -> if (server.isEmpty()) "Sent to your server" else "Sent to $server"
    CrashState.Refused -> "Not sent (the server refused it)"
    CrashState.ServerTooOld -> "${server.ifEmpty { "Your server" }} needs an Octo update to take these"
    CrashState.Kept -> "Kept on this device"
    CrashState.GaveUp -> "Couldn't send, kept on this device"
}

internal fun crashWhen(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(WHEN)

internal fun crashCaption(count: Int): String =
    if (count == 0) "Nothing has gone wrong on this computer." else if (count == 1) "1 report on this computer." else "$count reports on this computer."

internal fun openCrashList(app: AppState) {
    val close = FocusRequester()
    app.popups.showCentred(width = SettingsSize.Sheet, over = app.settingsColumn(), first = close) { dismiss ->
        val store = app.crash?.store
        var records by remember { mutableStateOf(store?.list().orEmpty()) }
        PopupPadding {
            SheetQuestion("Crash reports", "What went wrong here, kept for you to read. Nothing goes to GitHub unless you choose Report on GitHub.")
            Column(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(vertical = Space.S),
                verticalArrangement = Arrangement.spacedBy(Space.S),
            ) {
                if (records.isEmpty()) {
                    Txt(crashCaption(0), DesktopType.table, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE)
                }
                records.forEach { record ->
                    CrashRow(record, app.accounts.find(record.serverId)?.label.orEmpty()) {
                        dismiss()
                        openCrashDetail(app, record.report.id)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = Space.Xs, bottom = Space.Xs), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                GlazeCapsule(null, "Close", dismiss, Modifier.focusRequester(close), height = ControlHeight.L)
            }
        }
    }
}

private fun crashHeading(record: CrashRecord): String =
    if (record.report.place.isBlank()) record.report.problem else "${record.report.problem} in ${record.report.place}"

@Composable
private fun CrashRow(record: CrashRecord, serverLabel: String, open: () -> Unit) {
    Card {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = RowInset, vertical = Space.M),
            horizontalArrangement = Arrangement.spacedBy(Space.L),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xs)) {
                Txt(crashHeading(record), DesktopType.body, OctoColors.TextPrimary, maxLines = Int.MAX_VALUE)
                Txt("${crashWhen(record.report.happenedAtMs())} · ${crashStateWords(record.state, serverLabel)}", DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
            }
            RowAction("Open", open)
        }
    }
}

private fun app.winters.octo.diagnostics.crash.CrashReport.happenedAtMs(): Long =
    runCatching { Instant.parse(happenedAt).toEpochMilli() }.getOrDefault(0L)

private val MANUAL_SEND_STATES = setOf(CrashState.Kept, CrashState.Waiting, CrashState.GaveUp, CrashState.Refused)

internal fun openCrashDetail(app: AppState, id: String) {
    val runtime = app.crash ?: return
    val record = runtime.store.get(id) ?: return
    val serverLabel = app.accounts.find(record.serverId)?.label.orEmpty()
    val canSend = record.state in MANUAL_SEND_STATES &&
        !CrashRules.kept(record.serverId?.let(app.accounts::crashFacts), app.settings.current.crash.send)
    val close = FocusRequester()
    app.popups.showCentred(width = SettingsSize.Sheet, over = app.settingsColumn(), first = close) { dismiss ->
        PopupPadding {
            SheetQuestion(crashHeading(record), crashStateWords(record.state, serverLabel))
            Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.S)) {
                InfoRow("When", null, crashWhen(record.report.happenedAtMs()))
                InfoRow("Version", null, "${record.report.appVersion} (${record.report.build})")
                record.report.message?.let { Txt(it, DesktopType.table, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE) }
                val times = EnginePanic.counts().entries.firstOrNull { record.report.place.endsWith(it.key.substringAfterLast('/')) && it.value > 1 }?.value
                if (times != null) Txt("Happened $times times in this run.", DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
                record.words?.let { Txt(it, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE) }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = Space.Xs, bottom = Space.Xs),
                horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DangerAction("Remove", {
                    dismiss()
                    runtime.store.remove(id)
                }, icon = OctoIcons.Delete)
                if (canSend) {
                    val sendLabel = if (serverLabel.isBlank()) "Send now" else "Send to $serverLabel"
                    GlazeCapsule(null, sendLabel, { app.scope.launch(Dispatchers.IO) { runtime.sendNow(id) }; dismiss() }, height = ControlHeight.L)
                }
                GlazeCapsule(null, "Copy report", { copyReport(app, record) }, height = ControlHeight.L)
                GlazeCapsule(null, "Report on GitHub", { dismiss(); reportOnGitHub(app, record) }, height = ControlHeight.L)
                GlazeCapsule(null, "Close", dismiss, Modifier.focusRequester(close), height = ControlHeight.L)
            }
        }
    }
}

private fun copyReport(app: AppState, record: CrashRecord) {
    val ok = runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(record.report.details), null) }.isSuccess
    app.notice = if (ok) "Copied the report." else "Could not copy the report."
}

// The link flow only: the details are copied when the button is pressed, a
// search looks for the same problem on GitHub, and then either a new issue
// opens in the browser, or the app says the problem is already there (with
// the details already on the clipboard) and opens that issue on **Open #n**.
// Nothing is sent to GitHub by the app.
internal fun existingIssueWords(number: Long, copied: Boolean): String =
    if (copied) {
        "This crash is already on GitHub as #$number. The crash details are on your clipboard. Open #$number and paste them as a comment."
    } else {
        "This crash is already on GitHub as #$number. Copy the details from this crash in Octo, then open #$number and paste them as a comment."
    }

internal fun reportFlow(
    draft: Draft,
    copy: (String) -> Boolean,
    lookup: () -> IssueLookup,
    openUrl: (String) -> Unit,
    existing: (number: Long, url: String, copied: Boolean) -> Unit,
) {
    val copied = copy(draft.clipboard)
    when (val found = lookup()) {
        is IssueLookup.Open -> existing(found.number, found.url, copied)
        is IssueLookup.Comment -> existing(found.number, found.url, copied)
        is IssueLookup.LooksLike -> openUrl(IssueDraft.looksLikeUrl(draft, found.number.toString(), !copied))
        IssueLookup.None -> openUrl(if (copied) draft.url else draft.urlNoCopy)
    }
}

private fun copyText(text: String): Boolean =
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }.isSuccess

internal fun reportOnGitHub(app: AppState, record: CrashRecord) {
    val draft = IssueDraft.build(CrashReports.draftInput(record.report, record.report.details))
    val repo = IssueDraft.repoFor("desktop")
    app.scope.launch(Dispatchers.IO) {
        var wasCopied = false
        reportFlow(
            draft = draft,
            copy = { text -> copyText(text).also { wasCopied = it } },
            lookup = { GitHubIssues.lookup(record.report.signature, repo) },
            openUrl = { url ->
                openInBrowser(url)
                val copied = wasCopied
                app.scope.launch {
                    app.notice = if (copied) {
                        "Opened a new issue. The details are on your clipboard to paste."
                    } else {
                        "Opened a new issue. Copy the details from this crash in Octo to paste."
                    }
                }
            },
            existing = { number, url, copied -> app.scope.launch { alreadyOnGitHub(app, number, url, copied) } },
        )
    }
}

private fun alreadyOnGitHub(app: AppState, number: Long, url: String, copied: Boolean) {
    val close = FocusRequester()
    app.popups.showCentred(width = SettingsSize.Sheet, over = app.settingsColumn(), first = close) { dismiss ->
        PopupPadding {
            SheetQuestion("Already on GitHub", existingIssueWords(number, copied))
            Row(
                Modifier.fillMaxWidth().padding(top = Space.Xs, bottom = Space.Xs),
                horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlazeCapsule(null, "Close", dismiss, Modifier.focusRequester(close), height = ControlHeight.L)
                AccentPill("Open #$number", { dismiss(); openInBrowser(url) })
            }
        }
    }
}
