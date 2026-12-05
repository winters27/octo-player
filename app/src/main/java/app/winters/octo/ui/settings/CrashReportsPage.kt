package app.winters.octo.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import app.winters.octo.design.OctoIcons
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import app.winters.octo.data.KeptServers
import app.winters.octo.data.SessionRepository
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoType
import app.winters.octo.design.raisedPanel
import app.winters.octo.diagnostics.BugDetailsShare
import app.winters.octo.diagnostics.BugDetailsWords
import app.winters.octo.diagnostics.CrashReporting
import app.winters.octo.diagnostics.GitHubIssues
import app.winters.octo.diagnostics.IssueLookup
import app.winters.octo.diagnostics.crash.CrashRecord
import app.winters.octo.diagnostics.crash.CrashReports
import app.winters.octo.diagnostics.crash.CrashState
import app.winters.octo.diagnostics.crash.IssueDraft
import app.winters.octo.diagnostics.crashSwitchShown
import app.winters.octo.diagnostics.serverFactsOf
import app.winters.octo.system.ShareToImportActivity
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.ui.common.softScrollEdges
import app.winters.octo.ui.settings.rows.ActionRow
import app.winters.octo.ui.settings.rows.NoteRow
import app.winters.octo.ui.settings.rows.SettingsGroup
import app.winters.octo.ui.settings.rows.SettingsPageFrame
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val GroupShape = RoundedCornerShape(20.dp)

// Everything the crash reports page and its row say.
object CrashReportsWords {
    const val ROW_ID = "crash_reports"
    const val ROW_TITLE = "Crash reports"
    const val ROW_SUMMARY = "Crashes and freezes Octo found, and where they went"
    val ROW_KEYWORDS: List<String> = listOf("crash", "freeze", "hang", "anr", "bug", "error", "report", "github", "issue", "log", "send")
    const val SWITCH_ID = "send_crash_reports"
    const val SWITCH_TITLE = "Send crash reports to your Octo server"
    const val SWITCH_SUMMARY = "Crashes and freezes go to your server's dashboard"
    val SWITCH_KEYWORDS: List<String> = listOf("crash", "freeze", "report", "send", "dashboard", "bug", "diagnostics", "privacy", "upload")
    const val NONE_YET = "None yet"
    const val EMPTY = "When Octo crashes or freezes, it shows up here."
    const val YOUR_SERVER = "Your server"
    const val REPORT_ON_GITHUB = "Report on GitHub"
    const val COPY_DETAILS = "Copy details"
    const val SHARE_FILE = "Share log file"
    const val REMOVE = "Remove"
    const val CANCEL = "Cancel"
    const val PROBLEM = "What happened"
    const val PLACE = "Where"
    const val MESSAGE = "Message"
    const val TOP = "Top of the stack"
    const val COPY_FAILED = "Octo couldn't copy the details. Copy them from this page and paste them into the issue."
    const val REMOVE_TITLE = "Remove this report?"
    const val REMOVE_BODY = "It goes from this phone. Anything already sent to your server or GitHub stays there."
    const val SENDING = "Sending"
    const val FILE_PREFIX = "octo-crash-"

    fun switchHelper(label: String): String =
        "When Octo crashes or freezes, the details go to ${label.ifEmpty { YOUR_SERVER }}'s dashboard, with your user name. " +
            "Its owner can share them on GitHub to get it fixed. Addresses and file paths are taken out; " +
            "a song, artist, album or playlist name inside an error can stay."

    fun sendTo(label: String): String = "Send to ${label.ifEmpty { YOUR_SERVER }}"

    fun already(number: Long): String =
        "This crash is already on GitHub as #$number. The crash details are on your clipboard. Open #$number and paste them as a comment."

    fun openIssue(number: Long): String = "Open #$number"

    // The state of a report in words; `label` names the server it went to.
    fun state(record: CrashRecord, label: String): String {
        val server = label.ifEmpty { YOUR_SERVER }
        return when (record.state) {
            CrashState.Sent -> "Sent to ${record.sentTo ?: server}"
            CrashState.Waiting -> "Waiting to send"
            CrashState.ServerTooOld -> "$server needs an Octo update to take these"
            CrashState.Kept -> "Kept on this phone"
            CrashState.Refused -> "Not sent (the server refused it)"
            CrashState.Held -> "Waiting a moment"
            CrashState.GaveUp -> "Couldn't send, kept on this phone"
        }
    }

    // The row's line: none yet, or the newest report's state (a count of the
    // sent ones when the newest was sent). `records` are newest first.
    fun subtitle(records: List<CrashRecord>, labelOf: (String?) -> String): String {
        val newest = records.firstOrNull() ?: return NONE_YET
        if (newest.state == CrashState.Sent) {
            val sent = records.count { it.state == CrashState.Sent }
            return "$sent sent to ${newest.sentTo ?: labelOf(newest.serverId).ifEmpty { YOUR_SERVER }}"
        }
        return state(newest, labelOf(newest.serverId))
    }
}

// What the About page's Crash reports row and switch show.
data class CrashEntryState(
    val subtitle: String = CrashReportsWords.NONE_YET,
    val switchShown: Boolean = false,
    val switchOn: Boolean = true,
    val label: String = "",
)

@HiltViewModel
class CrashEntryViewModel @Inject constructor(
    private val reporting: CrashReporting,
    sessions: SessionRepository,
) : ViewModel() {
    private val reload = MutableStateFlow(0)

    val state: StateFlow<CrashEntryState> = combine(sessions.servers, reporting.switchOn, reload) { kept, on, _ -> kept to on }
        .map { (kept, on) ->
            CrashEntryState(
                subtitle = CrashReportsWords.subtitle(reporting.reports()) { id -> kept.find(id)?.let { serverFactsOf(it)?.label }.orEmpty() },
                switchShown = crashSwitchShown(kept),
                switchOn = on,
                label = serverFactsOf(kept.inUse)?.label.orEmpty(),
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CrashEntryState())

    fun refresh() {
        reload.value++
    }

    fun setSwitch(on: Boolean) {
        viewModelScope.launch { reporting.setSwitch(on) }
    }
}

// One report in the list: the stored record, its state in words and its time.
data class CrashRow(val record: CrashRecord, val words: String, val whenText: String)

// The existing issue the person is shown before the browser opens.
data class GithubPrompt(val number: Long, val url: String)

@HiltViewModel
class CrashReportsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val reporting: CrashReporting,
) : ViewModel() {
    var rows by mutableStateOf<List<CrashRow>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set
    var openId by mutableStateOf<String?>(null)
        private set
    var prompt by mutableStateOf<GithubPrompt?>(null)
        private set
    var confirmRemove by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var copyFailed by mutableStateOf(false)
        private set
    var label by mutableStateOf("")
        private set
    private var kept = KeptServers()

    val shown: CrashRow? get() = rows.firstOrNull { it.record.report.id == openId }

    fun load() {
        viewModelScope.launch {
            kept = reporting.servers()
            val records = reporting.reports()
            rows = records.map { rowOf(it) }
            label = serverFactsOf(kept.inUse)?.label.orEmpty()
            loaded = true
        }
    }

    fun labelFor(record: CrashRecord?): String = labelOf(record?.serverId)

    private fun labelOf(id: String?): String = kept.find(id)?.let { serverFactsOf(it)?.label }.orEmpty()

    private fun rowOf(record: CrashRecord): CrashRow {
        val at = runCatching { Instant.parse(record.report.happenedAt).toEpochMilli() }.getOrDefault(record.storedAt)
        return CrashRow(record, CrashReportsWords.state(record, labelOf(record.serverId)), SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(at)))
    }

    fun canSend(record: CrashRecord): Boolean = reporting.canSend(record)

    fun show(id: String) {
        copyFailed = false
        openId = id
    }

    fun closeSheet() {
        openId = null
        confirmRemove = false
    }

    fun askRemove() {
        confirmRemove = true
    }

    fun cancelRemove() {
        confirmRemove = false
    }

    fun dismissPrompt() {
        prompt = null
    }

    fun remove(record: CrashRecord) {
        viewModelScope.launch {
            reporting.remove(record.report.id)
            confirmRemove = false
            openId = null
            load()
        }
    }

    fun sendNow(record: CrashRecord) {
        if (sending) return
        sending = true
        viewModelScope.launch {
            try {
                reporting.sendNow(record.report.id)
            } finally {
                sending = false
                load()
            }
        }
    }

    // Puts text on the clipboard; false when the phone refused it.
    private fun copy(text: String): Boolean = runCatching {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Octo crash", text))
    }.isSuccess

    fun copyDetails(record: CrashRecord) {
        copyFailed = !copy(record.report.details)
    }

    // The details as a file in the share folder (swept after an hour with the
    // other shared files), and the system share sheet for it.
    suspend fun shareIntent(record: CrashRecord): Intent? = withContext(Dispatchers.IO) {
        runCatching {
            val folder = BugDetailsShare.folder(context)
            folder.mkdirs()
            folder.listFiles()?.forEach { it.delete() }
            val file = File(folder, "${CrashReportsWords.FILE_PREFIX}${record.report.id.take(8)}-${System.currentTimeMillis()}.txt")
            file.writeText(record.report.details, Charsets.UTF_8)
            BugDetailsShare.intent(BugDetailsShare.uriFor(context, file), ComponentName(context, ShareToImportActivity::class.java))
        }.getOrNull()
    }

    // The link flow, and only the link: copy the details, look for the
    // crash's issue (3 s, no token), then open the browser, or show the
    // sentence first when the crash is already an issue.
    fun reportOnGitHub(record: CrashRecord, open: (String) -> Unit) {
        viewModelScope.launch {
            val draft = IssueDraft.build(CrashReports.draftInput(record.report, record.report.details))
            val copied = copy(draft.clipboard)
            copyFailed = !copied
            when (val found = GitHubIssues.lookup(record.report.signature, draft.repo)) {
                IssueLookup.None -> open(if (copied) draft.url else draft.urlNoCopy)
                is IssueLookup.LooksLike -> open(IssueDraft.looksLikeUrl(draft, found.number.toString(), copyFailed = !copied))
                is IssueLookup.Open -> prompt = GithubPrompt(found.number, found.url)
                is IssueLookup.Comment -> prompt = GithubPrompt(found.number, found.url)
            }
        }
    }
}

private fun openBrowser(context: Context, url: String) {
    try {
        context.startActivity(BrowserChoice.intentFor(context, url))
    } catch (e: ActivityNotFoundException) {
        Unit
    }
}

// The list of crash reports kept on this phone, newest first.
@Composable
fun CrashReportsScreen(onBack: () -> Unit, vm: CrashReportsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) {
        vm.load()
        onPauseOrDispose { }
    }
    SettingsPageFrame(CrashReportsWords.ROW_TITLE, onBack) {
        if (vm.loaded) {
            SettingsGroup {
                if (vm.rows.isEmpty()) NoteRow(CrashReportsWords.EMPTY)
                vm.rows.forEach { row ->
                    ActionRow(
                        null,
                        onClick = { vm.show(row.record.report.id) },
                        title = row.record.report.title,
                        helper = "${row.whenText} · ${row.words}",
                    )
                }
            }
        }
    }
    val scope = rememberCoroutineScope()
    val shown = vm.shown
    CrashReportSheet(
        row = shown,
        label = vm.labelFor(shown?.record),
        canSend = shown?.let { vm.canSend(it.record) } == true,
        sending = vm.sending,
        copyFailed = vm.copyFailed,
        onReport = { shown?.let { vm.reportOnGitHub(it.record) { url -> openBrowser(context, url) } } },
        onCopy = { shown?.let { vm.copyDetails(it.record) } },
        onShare = { shown?.let { row -> scope.launch { vm.shareIntent(row.record)?.let { context.startActivity(it) } } } },
        onSend = { shown?.let { vm.sendNow(it.record) } },
        onRemove = vm::askRemove,
        onDismiss = vm::closeSheet,
    )
    ConfirmSheet(
        visible = vm.confirmRemove && shown != null,
        title = CrashReportsWords.REMOVE_TITLE,
        body = CrashReportsWords.REMOVE_BODY,
        action = CrashReportsWords.REMOVE,
        destructive = true,
        onAction = { shown?.let { vm.remove(it.record) } },
        onDismiss = vm::cancelRemove,
    )
    val prompt = vm.prompt
    ConfirmSheet(
        visible = prompt != null,
        title = CrashReportsWords.REPORT_ON_GITHUB,
        body = prompt?.let { CrashReportsWords.already(it.number) }.orEmpty(),
        action = prompt?.let { CrashReportsWords.openIssue(it.number) }.orEmpty(),
        destructive = false,
        onAction = {
            prompt?.let { openBrowser(context, it.url) }
            vm.dismissPrompt()
        },
        onDismiss = vm::dismissPrompt,
    )
}

// A short question or notice with Cancel and one action.
@Composable
private fun ConfirmSheet(visible: Boolean, title: String, body: String, action: String, destructive: Boolean, onAction: () -> Unit, onDismiss: () -> Unit) {
    var last by remember { mutableStateOf(Triple(title, body, action)) }
    LaunchedEffect(visible, title, body, action) { if (visible) last = Triple(title, body, action) }
    GlassSheet(visible = visible, onDismiss = onDismiss, scrolls = false) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(last.first, style = OctoType.headline, color = OctoColors.TextPrimary)
            Text(last.second, style = OctoType.bodySmall, color = OctoColors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlazeButton(CrashReportsWords.CANCEL, onDismiss, Modifier.weight(1f), size = ButtonSize.Medium)
                if (destructive) {
                    GlazeButton(last.third, onAction, Modifier.weight(1f), size = ButtonSize.Medium, tint = OctoColors.Error)
                } else {
                    AccentButton(last.third, onAction, Modifier.weight(1f), size = ButtonSize.Medium)
                }
            }
        }
    }
}

// One report: what happened and where, the message and the top of the stack
// on raised groups, the whole text behind Show everything, and the buttons
// as a footer that stays in view.
@Composable
fun CrashReportSheet(
    row: CrashRow?,
    label: String,
    canSend: Boolean,
    sending: Boolean,
    copyFailed: Boolean,
    onReport: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onSend: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    var last by remember { mutableStateOf(row) }
    LaunchedEffect(row) { if (row != null) last = row }
    GlassSheet(visible = row != null, onDismiss = onDismiss, scrolls = false) {
        val shown = row ?: last ?: return@GlassSheet
        val report = shown.record.report
        var open by remember(report.id) { mutableStateOf(false) }
        val scroll = rememberScrollState()
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.weight(1f, fill = false).softScrollEdges(scroll).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(report.title, style = OctoType.headline, color = OctoColors.TextPrimary)
                    Text("${shown.whenText} · ${shown.words}", style = OctoType.caption, color = OctoColors.TextMuted)
                }
                Facts(
                    listOfNotNull(
                        CrashReportsWords.PROBLEM to report.problem,
                        report.place.takeIf { it.isNotEmpty() }?.let { CrashReportsWords.PLACE to it },
                        report.message?.let { CrashReportsWords.MESSAGE to it },
                    ),
                )
                if (report.top.isNotEmpty()) {
                    Text(CrashReportsWords.TOP, style = OctoType.bodySmall, color = OctoColors.TextSecondary)
                    Column(Modifier.fillMaxWidth().raisedPanel(GroupShape).padding(horizontal = 14.dp, vertical = 10.dp)) {
                        report.top.forEach { line -> Text(line, style = OctoType.caption.copy(fontFamily = FontFamily.Monospace), color = OctoColors.TextSecondary) }
                    }
                }
                ShowEverything(open, { open = !open })
                if (open) WholeText(report.details)
                if (copyFailed) Text(CrashReportsWords.COPY_FAILED, style = OctoType.caption, color = OctoColors.Error)
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AccentButton(CrashReportsWords.REPORT_ON_GITHUB, onReport, Modifier.fillMaxWidth(), size = ButtonSize.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlazeButton(CrashReportsWords.COPY_DETAILS, onCopy, Modifier.weight(1f), size = ButtonSize.Medium)
                    GlazeButton(CrashReportsWords.SHARE_FILE, onShare, Modifier.weight(1f), size = ButtonSize.Medium)
                }
                if (canSend) GlazeButton(CrashReportsWords.sendTo(label), onSend, Modifier.fillMaxWidth(), size = ButtonSize.Medium, loading = sending)
                GlazeButton(CrashReportsWords.REMOVE, onRemove, Modifier.fillMaxWidth(), size = ButtonSize.Medium, tint = OctoColors.Error)
            }
        }
    }
}

// Name on the left, value under it, on one raised group.
@Composable
private fun Facts(rows: List<Pair<String, String>>) {
    Column(Modifier.fillMaxWidth().raisedPanel(GroupShape).padding(horizontal = 16.dp, vertical = 6.dp)) {
        rows.forEach { (name, value) ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = OctoType.caption, color = OctoColors.TextMuted)
                Text(value, style = OctoType.bodySmall, color = OctoColors.TextPrimary)
            }
        }
    }
}

// Show everything: tapping the line opens or closes the whole text.
@Composable
private fun ShowEverything(open: Boolean, toggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(octoIcon(OctoIcons.Chevron), contentDescription = null, tint = OctoColors.TextMuted, modifier = Modifier.size(16.dp).rotate(if (open) 90f else 0f))
        Text(BugDetailsWords.SHOW_EVERYTHING, style = OctoType.body, color = OctoColors.TextPrimary)
    }
}

// The whole text, line by line, in a fixed-width face, to read or select.
@Composable
private fun WholeText(text: String) {
    val lines = remember(text) { text.split('\n') }
    val list = rememberLazyListState()
    SelectionContainer {
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 320.dp).raisedPanel(GroupShape).padding(horizontal = 14.dp, vertical = 10.dp).softScrollEdges(list, fade = 28.dp),
            state = list,
        ) {
            items(lines) { line -> Text(line, style = OctoType.caption.copy(fontFamily = FontFamily.Monospace), color = OctoColors.TextSecondary) }
        }
    }
}
