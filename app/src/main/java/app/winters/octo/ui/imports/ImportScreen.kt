// Bring your music on an Octo server, on the phone: the services to bring music from (each tile
// opens the heads-up sheet first), a shared file, a pasted list or a public link; the Keep copies
// here card; the lists with what is on this server and what plays from the web, each list's Play,
// Open the list and its switches; an opened list's songs; and the copies being kept. The server
// does the work; this shows what it says. The screen's state is the shared ImportModel, kept as
// long as the screen is, and a wait for TuneMyMusic's file comes back after the app was closed in
// the background (kept per server by service id).
package app.winters.octo.ui.imports

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.findId
import app.winters.octo.catalog.searchKey
import app.winters.octo.catalog.sortKey
import app.winters.octo.connection.shown
import app.winters.octo.data.SessionRepository
import app.winters.octo.discovery.OutsideMode
import app.winters.octo.data.SessionState
import app.winters.octo.data.accountId
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassInput
import app.winters.octo.design.GlassPopup
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.family.FamilyHub
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.ListSpec
import app.winters.octo.playback.ListStart
import app.winters.octo.playback.OnlineKind
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.playback.Shown
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.importGetMissingShown
import app.winters.octo.server.importMissingNote
import app.winters.octo.server.importRetryShown
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.ImportListSummary
import app.winters.octo.subsonic.ImportOverview
import app.winters.octo.subsonic.ImportTrack
import app.winters.octo.subsonic.ImportTrackState
import app.winters.octo.subsonic.TrickleState
import app.winters.octo.ui.common.HeaderMore
import app.winters.octo.ui.common.LocalHaze
import app.winters.octo.ui.common.MoreItem
import app.winters.octo.ui.common.PageHeader
import app.winters.octo.ui.common.PopupQuestion
import app.winters.octo.ui.common.SectionTitle
import app.winters.octo.ui.common.rememberOpenedBeside
import app.winters.octo.ui.common.screenPadding
import app.winters.octo.ui.nav.ServerListRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class ImportViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val sessions: SessionRepository,
    val inbox: ImportInbox,
    private val playback: PlaybackConnection,
    private val family: FamilyHub,
    private val outside: OutsideMode,
) : ViewModel() {
    val model = ImportModel(
        { (sessions.state.value as? SessionState.SignedIn)?.session?.client },
        viewModelScope,
        openUrl = { openInBrowser(context, it) },
    )

    val outsideMusic: StateFlow<OutsideMusic> = sessions.outsideMusic

    val me: StateFlow<FamilyMe?> = family.model.meFlow

    private var showing = false

    init {
        viewModelScope.launch {
            sessions.state.filter { it !is SessionState.Loading }.map { it.accountId }.distinctUntilChanged().drop(1).collect {
                model.forget()
                if (showing) model.watch()
            }
        }
    }

    fun account(): String? = sessions.state.value.accountId

    fun show() {
        showing = true
        model.watch()
    }

    fun hide() {
        showing = false
        model.stop()
    }

    fun play(list: ImportListSummary, at: Int? = null, track: ImportTrack? = null) {
        val id = list.playableId ?: return
        playback.playList(
            ListSpec.Online(OnlineKind.List, id),
            at?.let { ListStart.At(it, 0L) },
            source = list.name,
            shown = Shown(track?.title ?: list.name, track?.artist),
        )
    }

    fun keepCopy(track: ImportTrack) {
        val source = (sessions.state.value as? SessionState.SignedIn)?.session?.sourceId ?: return
        val find = track.asFind(source) ?: return
        viewModelScope.launch {
            if (outside.addOutside(find).asked) model.tell { OctoStrings.t("imports.page.keeping", "title" to track.title) }
            model.refresh()
        }
    }

    fun askCopy(track: ImportTrack) {
        val songId = track.songId ?: return
        family.ask(songId, track.title)
    }

    override fun onCleared() = model.forget()
}

fun ImportTrack.asFind(sourceId: String): TrackEntity? {
    val id = songId?.takeIf(String::isNotEmpty) ?: return null
    return TrackEntity(
        id = findId(id),
        sourceId = sourceId,
        nativeId = id,
        title = title,
        searchKey = searchKey(title),
        sortKey = sortKey(title),
        artist = artist,
        artistId = "",
        album = album.orEmpty(),
        albumId = "",
        trackNo = null,
        discNo = null,
        year = null,
        durationMs = (seconds ?: 0) * MS_PER_SECOND,
        addedAt = 0,
        mimeType = null,
        sizeBytes = null,
        artwork = null,
        uri = null,
        onPhone = false,
    )
}

private const val MS_PER_SECOND = 1_000L

@HiltViewModel
class ImportShellViewModel @Inject constructor(val inbox: ImportInbox) : ViewModel()

internal fun openInBrowser(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
fun ImportScreen(onBack: () -> Unit, open: (NavKey) -> Unit = {}, owner: ImportViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val vm = owner.model
    DisposableEffect(Unit) {
        owner.show()
        onDispose { owner.hide() }
    }
    val scope = rememberCoroutineScope()
    var pasting by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var keptAccount by rememberSaveable { mutableStateOf<String?>(null) }
    var keptService by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val id = keptService
        if (id != null && keptAccount == owner.account()) vm.restoreWaiting(id)
    }
    LaunchedEffect(vm.step) {
        keptService = vm.step.waitingServiceId
        keptAccount = owner.account()
    }
    val sendFile: (android.net.Uri, String?) -> Unit = { uri, type -> scope.launch { sendPickedFile(context, vm, uri, type) } }
    val pick = rememberLauncherForActivityResult(OpenInDownloads()) { uri -> uri?.let { sendFile(it, null) } }
    val pickFile = { pick.launch(IMPORT_PICK_TYPES) }
    val shared by owner.inbox.pending.collectAsStateWithLifecycle()
    val mode by owner.outsideMusic.collectAsStateWithLifecycle()
    val me by owner.me.collectAsStateWithLifecycle()
    val ready = vm.overview != null
    LaunchedEffect(shared, ready) {
        if (shared == null || !ready) return@LaunchedEffect
        vm.dismissHeadsUp()
        when (val share = owner.inbox.take()) {
            is SharedImport.File -> sendFile(share.file, share.type)
            is SharedImport.Text -> vm.sendText(share.text, share.name ?: PASTED_LIST_NAME)
            null -> Unit
        }
    }
    val opened = vm.overview?.lists?.firstOrNull { it.id == vm.openId }
    BackHandler(enabled = opened != null) { vm.close() }
    val actions = ListActions(
        play = owner::play,
        openList = { list -> list.playableId?.let { open(ServerListRoute(it, list.name, null)) } },
        keepCopy = owner::keepCopy,
        askCopy = owner::askCopy,
    )
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
            val overview = vm.overview
            if (opened != null) {
                openedList(vm, opened, mode, me, actions)
            } else {
                item(key = "title") { PageHeader(BRING_YOUR_MUSIC, onBack) }
                if (overview == null) {
                    item(key = "waiting") { Line(vm.problem ?: OctoStrings.t("imports.page.asking")) }
                } else {
                    overview.libraryProblem?.let { problem ->
                        item(key = "library") { Line(shown(problem) { OctoStrings.t("imports.page.library_problem") }, OctoColors.SignalOrange) }
                    }
                    vm.keepCard(mode, me)?.let { card ->
                        item(key = "keep") {
                            KeepCardView(card, vm::keepAll, { picking = true }, vm::pause, vm::resume, vm::stopKeeping, vm.working)
                        }
                    }
                    kidNote(me, mode)?.let { note -> item(key = "kid") { Line(note, OctoColors.TextSecondary) } }
                    val services = vm.services
                    if (services != null) {
                        getMyMusic(vm, services, vm.resultCard(mode, me), vm.approvalNotice(mode, me), pickFile = pickFile, paste = { pasting = true }, actions = actions)
                        vm.said?.let { item(key = "said") { Line(it, OctoColors.TextSecondary) } }
                        link(vm)
                    } else {
                        link(vm)
                        vm.said?.let { item(key = "said") { Line(it, OctoColors.TextSecondary) } }
                    }
                    lists(vm, overview, mode, me, actions)
                    trickle(vm, overview, mode)
                }
            }
        }
        PasteSheet(pasting, onDismiss = { pasting = false }) { text, name ->
            pasting = false
            vm.sendText(text, name)
        }
        HeadsUpSheet(vm.step, onOpen = vm::confirmOpen, onNotNow = vm::dismissHeadsUp)
        PickListsSheet(picking, vm.overview?.lists.orEmpty(), vm.working, cleanOnly = me.cleanOnly() || mode == OutsideMusic.Off, onKeep = { list, on -> vm.getMissing(list.id, on) }, onDone = { picking = false })
    }
}

class ListActions(
    val play: (ImportListSummary, Int?, ImportTrack?) -> Unit,
    val openList: (ImportListSummary) -> Unit,
    val keepCopy: (ImportTrack) -> Unit,
    val askCopy: (ImportTrack) -> Unit,
)

@Composable
internal fun Line(text: String, color: Color = OctoColors.TextMuted) {
    Text(text, style = OctoType.bodySmall, color = color, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

private fun LazyListScope.link(vm: ImportModel) {
    item(key = "link:title") { SectionTitle(OctoStrings.t("imports.page.link_title"), Modifier.padding(top = 12.dp)) }
    item(key = "link") {
        var link by rememberSaveable { mutableStateOf("") }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(OctoStrings.t("imports.page.link_line"), style = OctoType.caption, color = OctoColors.TextMuted)
            val add = {
                if (link.isNotBlank()) {
                    vm.addLink(link)
                    link = ""
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassInput(
                    link,
                    { link = it },
                    placeholder = LINK_EXAMPLE,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                )
                GlazeButton(OctoStrings.t("action.add"), add, size = ButtonSize.Medium, enabled = link.isNotBlank() && !vm.working)
            }
        }
    }
}

private const val LINK_EXAMPLE = "https://open.spotify.com/playlist/"

private fun LazyListScope.lists(vm: ImportModel, overview: ImportOverview, mode: OutsideMusic, me: FamilyMe?, actions: ListActions) {
    item(key = "lists:title") { SectionTitle(OctoStrings.t("imports.page.your_lists"), Modifier.padding(top = 8.dp)) }
    if (overview.lists.isEmpty()) {
        item(key = "lists:none") {
            Line(if (vm.services != null) OctoStrings.t("imports.page.no_lists") else OctoStrings.t("imports.page.no_lists_link"))
        }
    }
    items(overview.lists, key = { "list:${it.id}" }) { list -> ListRow(vm, list, mode, me, actions) }
}

@Composable
private fun ListRow(vm: ImportModel, list: ImportListSummary, mode: OutsideMusic, me: FamilyMe?, actions: ListActions) {
    var confirming by remember(list.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = OctoStrings.t("action.open")) { vm.open(list.id) }.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(list.name, style = OctoType.body, color = OctoColors.TextPrimary, maxLines = 2)
            Text(listOf(list.countsLine(me.cleanOnly()), list.originLine()).filter(String::isNotEmpty).joinToString(OctoStrings.t("imports.count.separator")), style = OctoType.caption, color = OctoColors.TextMuted)
            Meter(list.fraction)
            list.partial?.let { Text(shown(it) { OctoStrings.t("imports.page.partial") }, style = OctoType.caption, color = OctoColors.TextMuted) }
            list.playlistNote?.let { Text(shown(it) { OctoStrings.t("imports.page.playlist_note") }, style = OctoType.caption, color = OctoColors.TextMuted) }
        }
        HeaderMore(listMenu(vm, list, mode, me, actions) { confirming = true }, quiet = true, title = OctoStrings.t("imports.page.more_for", "title" to list.name))
    }
    GlassPopup(
        visible = confirming,
        anchor = rememberOpenedBeside(confirming),
        onDismiss = { confirming = false },
        backdrop = LocalHaze.current,
        title = REMOVE_LIST,
    ) {
        PopupQuestion(
            REMOVE_LIST,
            list.removeLine(),
            OctoStrings.t("action.remove"),
            onConfirm = {
                confirming = false
                vm.remove(list.id)
            },
            onCancel = { confirming = false },
        )
    }
}

enum class ListMenu { Open, Play, OpenList, PlayFromWeb, KeepCopies, KeepAsPlaylist, ReadAgain, Remove }

fun listMenu(readsAgain: Boolean, streams: Boolean = false, webSwitch: Boolean = false): List<ListMenu> = ListMenu.entries.filter {
    when (it) {
        ListMenu.ReadAgain -> readsAgain
        ListMenu.Play, ListMenu.OpenList -> streams
        ListMenu.PlayFromWeb -> webSwitch
        else -> true
    }
}

private fun listMenu(vm: ImportModel, list: ImportListSummary, mode: OutsideMusic, me: FamilyMe?, actions: ListActions, onRemove: () -> Unit): List<MoreItem> =
    listMenu(list.readsAgain, list.playableId != null, list.listStreamSwitchShown(me, mode)).map { entry ->
        when (entry) {
            ListMenu.Open -> MoreItem(OctoStrings.t("action.open"), OctoIcons.Playlists, opensPage = true) { vm.open(list.id) }
            ListMenu.Play -> MoreItem(ROW_PLAY, OctoIcons.Play) { actions.play(list, null, null) }
            ListMenu.OpenList -> MoreItem(OPEN_THE_LIST, OctoIcons.Playlists, opensPage = true) { actions.openList(list) }
            ListMenu.PlayFromWeb -> MoreItem(PLAY_FROM_WEB_SWITCH, OctoIcons.Globe, checked = list.playsFromWeb(me, mode), enabled = !vm.working) {
                vm.stream(list.id, !list.streamWithoutDownloading)
            }
            ListMenu.KeepCopies -> if (importGetMissingShown(mode)) {
                MoreItem(KEEP_COPIES_SWITCH, OctoIcons.AddToLibrary, checked = list.getMissing, enabled = !vm.working) { vm.getMissing(list.id, !list.getMissing) }
            } else {
                MoreItem(KEEP_COPIES_SWITCH, OctoIcons.Info, detail = importMissingNote(mode), enabled = false) {}
            }
            ListMenu.KeepAsPlaylist -> MoreItem(KEEP_AS_PLAYLIST, OctoIcons.AddToPlaylist, checked = list.keepPlaylist, enabled = !vm.working) { vm.keepPlaylist(list.id, !list.keepPlaylist) }
            ListMenu.ReadAgain -> MoreItem(OctoStrings.t("imports.page.read_again"), OctoIcons.Sync, enabled = !vm.working) { vm.readList(list.id) }
            ListMenu.Remove -> MoreItem(OctoStrings.t("action.remove"), OctoIcons.Delete, destructive = true, opensPage = true, enabled = !vm.working, onClick = onRemove)
        }
    }

@Composable
private fun Meter(fraction: Float) {
    Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(OctoColors.TextMuted.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(3.dp).background(OctoColors.Accent))
    }
}

private fun LazyListScope.openedList(vm: ImportModel, list: ImportListSummary, mode: OutsideMusic, me: FamilyMe?, actions: ListActions) {
    val detail = vm.detail?.takeIf { it.list.id == list.id }
    val askable = detail?.tracks.orEmpty().filter { it.stage.askable }
    val streaming = list.playsFromWeb(me, mode)
    item(key = "open:title") {
        PageHeader(
            list.name,
            onBack = vm::close,
            actions = if (askable.isEmpty() || list.getMissing || !importGetMissingShown(mode)) null else ({
                GlazeButton(
                    getNowLabel(askable.size),
                    { vm.getSongs(list.id, askable.map { it.key }) },
                    size = ButtonSize.Small,
                    enabled = !vm.working,
                )
            }),
        )
    }
    item(key = "open:origin") { Line(listOf(list.countsLine(me.cleanOnly()), list.originLine()).filter(String::isNotEmpty).joinToString(OctoStrings.t("imports.count.separator"))) }
    if (list.playableId != null) {
        item(key = "open:play") {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AccentButton(ROW_PLAY, { actions.play(list, null, null) }, size = ButtonSize.Small, icon = painterResource(OctoIcons.Play), wrap = true)
                GlazeButton(OPEN_THE_LIST, { actions.openList(list) }, size = ButtonSize.Small, wrap = true)
            }
        }
    }
    importMissingNote(mode)?.let { note -> item(key = "open:outside") { Line(note) } }
    kidNote(me, mode)?.let { note -> item(key = "open:kid") { Line(note) } }
    vm.said?.let { item(key = "open:said") { Line(it, OctoColors.TextSecondary) } }
    if (detail == null) {
        item(key = "open:reading") { Line(OctoStrings.t("imports.page.reading")) }
        return
    }
    val keepLabel = rowKeepLabel(me, mode, vm.overview?.approval?.by)
    val cleanOnly = me.cleanOnly()
    itemsIndexed(detail.tracks, key = { at, track -> "track:$at:${track.key}" }) { at, track ->
        val playable = list.playableId != null && (track.playable(list, me, mode) || track.libraryId != null)
        val offers = buildList {
            if (playable) add(MoreItem(ROW_PLAY, OctoIcons.Play) { actions.play(list, playlistIndex(detail.tracks, at, cleanOnly), track) })
            if (keepLabel != null && track.songId != null && track.libraryId == null && track.stage.askable) {
                add(
                    MoreItem(keepLabel, OctoIcons.AddToLibrary) {
                        if (me?.abilities?.addToLibrary == AddToLibrary.Request) actions.askCopy(track) else actions.keepCopy(track)
                    },
                )
            }
        }
        TrackLine(track, streaming, onTap = if (playable) ({ actions.play(list, playlistIndex(detail.tracks, at, cleanOnly), track) }) else null) {
            HeaderMore(offers, quiet = true, title = OctoStrings.t("imports.page.more_for", "title" to track.title))
        }
    }
}

internal val ImportListSummary.playableId: String? get() = streamingPlaylistId ?: playlistId

fun playlistIndex(tracks: List<ImportTrack>, at: Int, cleanOnly: Boolean): Int =
    tracks.take(at).count { it.songId != null && (!cleanOnly || it.libraryId != null) }

@Composable
private fun TrackLine(track: ImportTrack, streaming: Boolean, onTap: (() -> Unit)? = null, action: (@Composable () -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onTap != null) Modifier.clickable(role = Role.Button, onClickLabel = ROW_PLAY, onClick = onTap) else Modifier)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(track.title, style = OctoType.bodySmall, color = OctoColors.TextPrimary, maxLines = 1)
            Text(track.artist, style = OctoType.caption, color = OctoColors.TextMuted, maxLines = 1)
            track.detail?.let { words -> Text(shown(words) { track.stage.label(streaming) }, style = OctoType.caption, color = OctoColors.TextMuted, maxLines = 2) }
        }
        val pct = track.progress?.let { NumberFormat.getPercentInstance(Locale.forLanguageTag(OctoStrings.currentLocale.code)).format(it) }
        Text(listOfNotNull(track.stage.label(streaming), pct).joinToString(" "), style = OctoType.caption, color = stateColor(track.stage), modifier = Modifier.padding(start = 12.dp))
        action?.invoke()
    }
}

fun getNowLabel(count: Int): String = OctoStrings.pGrouped("imports.page.keep_now", count)

@Composable
private fun stateColor(state: ImportTrackState) = when (state) {
    ImportTrackState.Have, ImportTrackState.Done -> OctoColors.SignalGreen
    ImportTrackState.NotFound, ImportTrackState.Skipped -> OctoColors.SignalOrange
    else -> OctoColors.TextSecondary
}

private fun LazyListScope.trickle(vm: ImportModel, overview: ImportOverview, mode: OutsideMusic) {
    val trickle = overview.trickle
    val fetches = importRetryShown(mode)
    item(key = "trickle:title") { SectionTitle(OctoStrings.t("imports.page.trickle_title"), Modifier.padding(top = 12.dp)) }
    item(key = "trickle:state") {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(trickle.title(), style = OctoType.body, color = OctoColors.TextPrimary)
            Text(trickle.line(), style = OctoType.caption, color = OctoColors.TextMuted)
            if (!fetches) importMissingNote(mode)?.let { Text(it, style = OctoType.caption, color = OctoColors.TextMuted) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (trickle.stage != TrickleState.Idle || trickle.queued > 0) {
                    val paused = trickle.stage == TrickleState.Paused
                    if (!paused || fetches) {
                        GlazeButton(if (paused) KEEP_RESUME else KEEP_PAUSE, { if (paused) vm.resume() else vm.pause() }, size = ButtonSize.Small, enabled = !vm.working, wrap = true)
                    }
                }
                if (trickle.notFound > 0 && fetches) GlazeButton(OctoStrings.t("imports.page.retry_not_found"), { vm.retry() }, size = ButtonSize.Small, enabled = !vm.working, wrap = true)
                if (trickle.done + trickle.notFound + trickle.skipped > 0) GlazeButton(OctoStrings.t("imports.page.clear_finished"), { vm.clearFinished() }, size = ButtonSize.Small, enabled = !vm.working, wrap = true)
            }
        }
    }
    trickle.current?.let { current -> item(key = "trickle:now") { TrackLine(current, streaming = false) } }
    items(trickle.shownNext(), key = { "next:${it.key}" }) { track ->
        TrackLine(track, streaming = false) {
            GlazeButton(OctoStrings.t("imports.page.skip"), { vm.skip(track.key) }, size = ButtonSize.ExtraSmall, enabled = !vm.working, modifier = Modifier.padding(start = 8.dp))
        }
    }
    items(trickle.recent, key = { "recent:${it.key}" }) { track ->
        val again = fetches && (track.stage == ImportTrackState.NotFound || track.stage == ImportTrackState.Skipped)
        TrackLine(track, streaming = false, action = if (again) {
            { GlazeButton(OctoStrings.t("imports.page.try_again"), { vm.retry(listOf(track.key)) }, size = ButtonSize.ExtraSmall, enabled = !vm.working, modifier = Modifier.padding(start = 8.dp)) }
        } else null)
    }
}
