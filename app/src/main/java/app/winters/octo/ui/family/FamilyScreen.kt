// Family on the server in use, on the phone. The sections come from the shared model in its order:
// a manager's requests waiting and members first, then Getting started (a member's checklist), My
// plan (the space, what the account may do, the rest behind See all), the account's requests, saved
// songs, devices, Use Octo in another app, and Leave the family. Members are added from the first
// row of Members and removed from a member's menu; the remove and leave sheets confirm by the
// username. The server decides; this shows what it says.
package app.winters.octo.ui.family

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.winters.octo.data.PasswordChanges
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassInput
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoSwitch
import app.winters.octo.design.OctoType
import app.winters.octo.family.CopyAsk
import app.winters.octo.family.FamilyHub
import app.winters.octo.family.FamilyNotifier
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.ServerSwitch
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.familyRequestsEmptyLine
import app.winters.octo.server.familySavedEmptyLine
import app.winters.octo.server.passwordChangeWords
import app.winters.octo.subsonic.FamilyDevice
import app.winters.octo.subsonic.FamilyLogin
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.FamilyPreset
import app.winters.octo.subsonic.FamilyRequest
import app.winters.octo.subsonic.FamilyRequestState
import app.winters.octo.ui.common.AnswerButtons
import app.winters.octo.ui.common.Artwork
import app.winters.octo.ui.common.HeaderMore
import app.winters.octo.ui.common.MoreItem
import app.winters.octo.ui.common.PageHeader
import app.winters.octo.ui.common.SectionTitle
import app.winters.octo.ui.common.screenPadding
import app.winters.octo.ui.imports.BRING_MY_MUSIC
import app.winters.octo.ui.imports.BRING_YOUR_MUSIC
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

val LocalFamilyCovers = staticCompositionLocalOf<(String) -> String?> { { null } }

@HiltViewModel
class FamilyShellViewModel @Inject constructor(
    val hub: FamilyHub,
    val passwords: PasswordChanges,
    private val switcher: ServerSwitch,
) : ViewModel() {
    fun forgetLeft(left: Left) {
        left.accountId?.let { switcher.remove(it, forgetHere = true) }
    }
}

const val FAMILY_ADD_SOMEONE_TAG = "family-add-someone"
const val FAMILY_LEAVE_TAG = "family-leave"

@Composable
fun FamilyScreen(onBack: () -> Unit, onImport: () -> Unit = {}, owner: FamilyShellViewModel = hiltViewModel()) {
    val hub = owner.hub
    val model = hub.model
    val mode by hub.mode.collectAsStateWithLifecycle()
    val outside by hub.outside.collectAsStateWithLifecycle()
    val hidden by hub.startHidden.collectAsStateWithLifecycle()
    var changingPassword by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf<FamilyMember?>(null) }
    DisposableEffect(Unit) {
        model.watch()
        onDispose { model.stop() }
    }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalFamilyCovers provides { id: String -> hub.coverRef(id) }) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
                item(key = "title") { PageHeader(FAMILY, onBack) }
                val info = model.info
                if (info == null) {
                    item(key = "waiting") { Line(model.problem ?: OctoStrings.t("family.page.asking")) }
                } else {
                    item(key = "notices") { NoticesRow() }
                    model.said?.let { item(key = "said") { Line(it, OctoColors.TextSecondary) } }
                    val start = model.gettingStarted(hidden)
                    model.sections(start).forEach { section ->
                        when (section) {
                            FamilySection.Inbox -> inbox(model)
                            FamilySection.Members -> info.manager?.let { manager -> members(model, manager.members, manager.liveStreams, onReset = { resetting = it }) }
                            FamilySection.Start -> start?.let { checklist ->
                                title("start", section.title)
                                item(key = "start:card") {
                                    GettingStartedCard(checklist, onMusic = onImport, onDevices = model.handOver::open, onHide = hub::hideStart)
                                }
                            }
                            FamilySection.Plan -> plan(info.me, mode, onImport)
                            FamilySection.Requests -> requests(model, mode)
                            FamilySection.Saved -> saved(hub, mode, outside.offersRequest)
                            FamilySection.Devices -> devices(model, onPassword = { changingPassword = true })
                            FamilySection.Login -> model.login?.let { login(model, hub, it, onPassword = { changingPassword = true }) }
                            FamilySection.Leave -> leave(onLeave = { model.openLeave(hub.leaveRemovesDownloads()) })
                        }
                    }
                }
            }
        }
    }
    HandOverSheetHost(model, hub.serverAddress().orEmpty(), model.me?.username.orEmpty())
    InviteSheetHost(model, hub.serverAddress().orEmpty())
    RemoveSheetHost(model)
    LeaveSheetHost(model)
    val passwords = owner.passwords
    GlassSheet(visible = changingPassword, onDismiss = { if (!passwords.changing.value) changingPassword = false }, tall = true, scrolls = false) {
        if (changingPassword) {
            PasswordSheetContent(
                passwords.changing,
                change = { current, new, answered ->
                    passwords.change(current, new, family = model.me?.managed == true, words = { passwordChangeWords(it, family = true) }, answered = answered)
                },
                close = { changingPassword = false },
            )
        }
    }
    val member = resetting
    GlassSheet(visible = member != null, onDismiss = { resetting = null }) {
        if (member != null) {
            val name = member.displayName.ifBlank { member.username }
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(OctoStrings.t("family.page.reset_title", "name" to name), style = OctoType.headline, color = OctoColors.TextPrimary)
                Text(OctoStrings.t("family.page.reset_line"), style = OctoType.bodySmall, color = OctoColors.TextSecondary)
                AnswerButtons(
                    first = { GlazeButton(CANCEL, { resetting = null }, size = ButtonSize.Medium, modifier = it, wrap = true) },
                    second = {
                        AccentButton(RESET_PASSWORD, onClick = {
                            resetting = null
                            model.resetPassword(member)
                        }, size = ButtonSize.Medium, fill = OctoColors.Accent, modifier = it, wrap = true)
                    },
                )
            }
        }
    }
}

private fun LazyListScope.login(model: FamilyModel, hub: FamilyHub, login: FamilyLogin, onPassword: () -> Unit) {
    title("login", YOUR_LOGIN)
    item(key = "login:card") {
        val context = LocalContext.current
        LoginCard(
            login,
            fallback = hub.serverAddress().orEmpty(),
            changePassword = onPassword,
            showQr = model.handOver::open,
            actions = PhoneSheetActions(open = { openLink(context, it) }, copy = { copyText(context, it) }),
        )
    }
}

@Composable
private fun Line(text: String, color: Color = OctoColors.TextMuted) {
    Text(text, style = OctoType.bodySmall, color = color, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

private fun LazyListScope.title(key: String, text: String) {
    item(key = "title:$key") { SectionTitle(text, Modifier.padding(top = 16.dp)) }
}

@Composable
private fun NoticesRow() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(FamilyNotifier.canPost(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    if (allowed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(OctoStrings.t("family.page.notices_title"), style = OctoType.bodySmall, color = OctoColors.TextPrimary)
            Text(OctoStrings.t("family.page.notices_line"), style = OctoType.caption, color = OctoColors.TextMuted)
        }
        GlazeButton(OctoStrings.t("family.page.notices_on"), { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }, size = ButtonSize.Small, wrap = true)
    }
}

private fun LazyListScope.plan(me: FamilyMe, mode: OutsideMusic, onImport: () -> Unit) {
    val can = me.abilities
    title("plan", MY_PLAN)
    item(key = "plan:who") {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(planTitle(me), style = OctoType.body, color = OctoColors.TextPrimary)
            val library = libraryRow(me)
            Text(if (can.musicGoesToShared) library.title else spaceLine(me), style = OctoType.bodySmall, color = OctoColors.TextSecondary)
            library.share?.let { Meter(it) }
            if (mode.savesOutside && (can.weeklyRequestLimit > 0 || me.requestsThisWeek > 0)) {
                Text(weeklyLine(me.requestsThisWeek, can.weeklyRequestLimit), style = OctoType.caption, color = OctoColors.TextMuted)
            }
        }
    }
    item(key = "plan:can") { PlanAbilities(familyPlanLines(can, mode), allowedPlanLines(can, mode)) }
    if (can.importPlaylists) {
        item(key = "plan:import") {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(BRING_YOUR_MUSIC, style = OctoType.body, color = OctoColors.TextPrimary)
                Text(OctoStrings.t("family.start.bring_desc"), style = OctoType.caption, color = OctoColors.TextMuted)
                GlazeButton(BRING_MY_MUSIC, onImport, size = ButtonSize.Small, wrap = true)
            }
        }
    }
}

@Composable
private fun PlanAbilities(all: List<AbilityLine>, allowed: List<AbilityLine>) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            WHAT_YOU_CAN_DO,
            style = OctoType.caption,
            color = OctoColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).semantics { heading() },
        )
        (if (open) all else allowed).forEach { line -> AbilityRow(line) }
        if (all.size > allowed.size) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { open = !open }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(if (open) OctoStrings.t("action.show_less") else SEE_ALL, style = OctoType.bodySmall, color = OctoColors.AccentHover)
                Icon(painterResource(if (open) OctoIcons.Collapse else OctoIcons.Chevron), contentDescription = null, tint = OctoColors.AccentHover, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun AbilityRow(line: AbilityLine) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(if (line.on) OctoIcons.Check else OctoIcons.Close),
            contentDescription = null,
            tint = if (line.on) OctoColors.TextSecondary else OctoColors.TextMuted,
            modifier = Modifier.size(16.dp),
        )
        Text(line.text, style = OctoType.bodySmall, color = if (line.on) OctoColors.TextPrimary else OctoColors.TextMuted, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun Meter(fraction: Float) {
    Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(OctoColors.TextMuted.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(3.dp).background(OctoColors.Accent))
    }
}

private fun LazyListScope.requests(model: FamilyModel, mode: OutsideMusic) {
    title("requests", REQUESTS)
    if (model.requests.isEmpty()) {
        item(key = "requests:none") { Line(familyRequestsEmptyLine(mode)) }
        return
    }
    items(model.requests, key = { "request:${it.id}" }) { request ->
        ItemLine(request.title.ifBlank { request.target }, listOf(request.artist, requestKindLine(request)).filter(String::isNotBlank).joinToString(SEPARATOR), state = request, cover = request.coverArt ?: request.target) {
            if (request.state == FamilyRequestState.Pending) GlazeButton(CANCEL, { model.cancel(request.id) }, size = ButtonSize.ExtraSmall, enabled = !model.working)
        }
    }
}

private fun LazyListScope.devices(model: FamilyModel, onPassword: () -> Unit) {
    title("devices", DEVICES)
    if (model.devices.isEmpty()) item(key = "devices:none") { Line(OctoStrings.t("family.page.devices_none")) }
    items(model.devices, key = { "device:${it.id}" }) { device -> DeviceLine(model, device) }
    item(key = "devices:actions") {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(SIGN_OUT_EVERYWHERE, style = OctoType.body, color = OctoColors.TextPrimary)
            Text(SIGN_OUT_EVERYWHERE_LINE, style = OctoType.caption, color = OctoColors.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlazeButton(CHANGE_PASSWORD, onPassword, Modifier.weight(1f, fill = false), size = ButtonSize.Small, wrap = true)
                GlazeButton(HANDOVER_TITLE, model.handOver::open, Modifier.weight(1f, fill = false), size = ButtonSize.Small, icon = painterResource(OctoIcons.QrCode), wrap = true)
            }
        }
    }
}

@Composable
private fun DeviceLine(model: FamilyModel, device: FamilyDevice) {
    ItemLine(device.name.ifBlank { OctoStrings.t("family.page.a_device") }, deviceLine(device)) {
        if (device.current) Text(OctoStrings.t("family.page.this_phone"), style = OctoType.caption, color = OctoColors.TextMuted)
        else GlazeButton(REMOVE_FROM_LIST, { model.forget(device) }, size = ButtonSize.ExtraSmall, enabled = !model.working)
    }
}

private fun LazyListScope.saved(hub: FamilyHub, mode: OutsideMusic, asks: Boolean) {
    val saved = hub.model.saved
    title("saved", SAVED)
    if (saved.isEmpty) {
        item(key = "saved:none") { Line(familySavedEmptyLine(mode)) }
        return
    }
    items(saved.songs, key = { "saved:song:${it.id}" }) { song ->
        ItemLine(song.title, listOfNotNull(song.artist, song.album).joinToString(SEPARATOR)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (asks) GlazeButton(OctoStrings.t("family.page.request"), { hub.ask(song.id, song.title) }, size = ButtonSize.ExtraSmall)
                GlazeButton(OctoStrings.t("action.remove"), { hub.model.unsave(song.id, album = false) }, size = ButtonSize.ExtraSmall)
            }
        }
    }
    items(saved.albums, key = { "saved:album:${it.id}" }) { album ->
        ItemLine(album.name, OctoStrings.t("family.page.album_by", "artist" to album.artist.orEmpty())) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (asks) GlazeButton(OctoStrings.t("family.page.request"), { hub.ask(album.id, album.name) }, size = ButtonSize.ExtraSmall)
                GlazeButton(OctoStrings.t("action.remove"), { hub.model.unsave(album.id, album = true) }, size = ButtonSize.ExtraSmall)
            }
        }
    }
}

private fun LazyListScope.members(model: FamilyModel, members: List<FamilyMember>, live: Int, onReset: (FamilyMember) -> Unit) {
    title("members", MEMBERS)
    item(key = "members:add") { AddSomeone(model) }
    if (live > 0) item(key = "members:live") { Line(OctoStrings.pGrouped("family.members.playing_now", live)) }
    val others = members.filterNot { it.username.equals(model.me?.username, ignoreCase = true) }
    if (others.isEmpty()) item(key = "members:none") { Line(NO_MEMBERS_YET) }
    items(members, key = { "member:${it.username}" }) { member -> MemberLine(model, member, onReset) }
}

@Composable
private fun MemberLine(model: FamilyModel, member: FamilyMember, onReset: (FamilyMember) -> Unit) {
    val name = member.displayName.ifBlank { member.username }
    val stopped = member.removeProblem != null && !member.removing
    val offers = buildList {
        if (!member.removing && !stopped) add(MoreItem(RESET_PASSWORD, OctoIcons.Lock, enabled = !model.working) { onReset(member) })
        if (mayRemove(model.me, member)) add(MoreItem(REMOVE_FROM_FAMILY, OctoIcons.Delete, destructive = true, opensPage = true) { model.openRemove(member) })
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(name, style = OctoType.bodySmall, color = OctoColors.TextPrimary, maxLines = 1)
            Text(listOf(memberLine(member), memberStorageLine(member)).joinToString(SEPARATOR), style = OctoType.caption, color = OctoColors.TextMuted, maxLines = 2)
            memberRemovalLine(member)?.let { Text(it, style = OctoType.caption, color = if (member.removing) OctoColors.TextSecondary else OctoColors.SignalOrange) }
        }
        if (stopped && mayRemove(model.me, member)) {
            GlazeButton(TRY_AGAIN, { model.openRemove(member) }, size = ButtonSize.ExtraSmall, wrap = true)
        } else {
            HeaderMore(offers, quiet = true, title = OctoStrings.t("family.page.more_for", "name" to name))
        }
    }
}

@Composable
private fun AddSomeone(model: FamilyModel) {
    var adding by rememberSaveable { mutableStateOf(false) }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { adding = !adding }
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(FAMILY_ADD_SOMEONE_TAG),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(32.dp).background(OctoColors.AccentTonal, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
                Icon(painterResource(OctoIcons.AddToLibrary), contentDescription = null, tint = OctoColors.TextPrimary, modifier = Modifier.size(18.dp))
            }
            Text(ADD_SOMEONE, style = OctoType.body, color = OctoColors.TextPrimary, modifier = Modifier.weight(1f))
            Icon(painterResource(if (adding) OctoIcons.Collapse else OctoIcons.Chevron), contentDescription = null, tint = OctoColors.TextMuted, modifier = Modifier.size(16.dp))
        }
        if (adding) AddMember(model, onAdded = { adding = false })
    }
}

@Composable
private fun AddMember(model: FamilyModel, onAdded: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var preset by rememberSaveable { mutableStateOf(FamilyPreset.Member) }
    var away by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassInput(name, { name = it }, placeholder = OctoStrings.t("family.page.name_hint"), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
        GlassInput(username, { username = it.filterNot(Char::isWhitespace).lowercase() }, placeholder = OctoStrings.t("family.page.username_hint"), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FamilyPreset.entries.forEach { choice ->
                if (choice == preset) AccentButton(presetName(choice), onClick = { preset = choice }, size = ButtonSize.ExtraSmall)
                else GlazeButton(presetName(choice), { preset = choice }, size = ButtonSize.ExtraSmall)
            }
        }
        Text(presetLine(preset), style = OctoType.caption, color = OctoColors.TextMuted)
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = away, role = Role.Switch, onValueChange = { away = it })
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(ALLOW_AWAY, style = OctoType.bodySmall, color = OctoColors.TextPrimary)
                Text(ALLOW_AWAY_LINE, style = OctoType.caption, color = OctoColors.TextMuted)
            }
            OctoSwitch(away, { away = it }, Modifier.clearAndSetSemantics {})
        }
        AccentButton(OctoStrings.t("family.page.add_button"), onClick = {
            model.addMember(username, name, preset, away) {
                username = ""
                name = ""
                onAdded()
            }
        }, size = ButtonSize.Small, enabled = username.isNotBlank() && !model.working, wrap = true)
    }
}

private fun LazyListScope.leave(onLeave: () -> Unit) {
    title("leave", LEAVE_THE_FAMILY)
    item(key = "leave:row") {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(OctoStrings.t("family.leave.desc"), style = OctoType.caption, color = OctoColors.TextMuted)
            AccentButton(
                OctoStrings.t("family.leave.title"),
                onClick = onLeave,
                size = ButtonSize.Small,
                fill = OctoColors.DestructiveFill,
                modifier = Modifier.testTag(FAMILY_LEAVE_TAG),
                wrap = true,
            )
        }
    }
}

private fun LazyListScope.inbox(model: FamilyModel) {
    title("inbox", REQUESTS_WAITING)
    if (model.inbox.isEmpty()) {
        item(key = "inbox:none") { Line(OctoStrings.t("family.inbox.none")) }
        return
    }
    items(model.inbox, key = { "inbox:${it.id}" }) { request -> InboxLine(model, request) }
}

@Composable
private fun InboxLine(model: FamilyModel, request: FamilyRequest) {
    var note by rememberSaveable(request.id) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val id = request.coverArt ?: request.target
            LocalFamilyCovers.current(id)?.let { Artwork(it, 44.dp, Modifier.padding(end = 12.dp), shape = RoundedCornerShape(6.dp), outside = id.startsWith(OUTSIDE_COVER)) }
            Column(Modifier.weight(1f)) {
                Text(requestTitle(request), style = OctoType.body, color = OctoColors.TextPrimary, maxLines = 2)
                Text(listOf(request.displayName.ifBlank { request.username }, requestKindLine(request)).joinToString(SEPARATOR), style = OctoType.caption, color = OctoColors.TextMuted)
            }
        }
        GlassInput(note, { note = it }, placeholder = OctoStrings.t("family.page.note_hint"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton(OctoStrings.t("family.page.approve"), onClick = { model.approve(request.id, note) }, size = ButtonSize.Small, enabled = !model.working, wrap = true)
            GlazeButton(OctoStrings.t("family.page.decline"), { model.decline(request.id, note) }, size = ButtonSize.Small, enabled = !model.working, wrap = true)
        }
    }
}

@Composable
private fun ItemLine(title: String, line: String, state: FamilyRequest? = null, cover: String? = null, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val ref = cover?.let(LocalFamilyCovers.current)
        if (ref != null) Artwork(ref, 44.dp, Modifier.padding(end = 12.dp), shape = RoundedCornerShape(6.dp), outside = cover.startsWith(OUTSIDE_COVER))
        Column(Modifier.weight(1f)) {
            Text(title, style = OctoType.bodySmall, color = OctoColors.TextPrimary, maxLines = 1)
            if (line.isNotBlank()) Text(line, style = OctoType.caption, color = OctoColors.TextMuted, maxLines = 2)
            state?.let { Text(requestStateLine(it), style = OctoType.caption, color = stateColor(it.state)) }
        }
        Box(Modifier.padding(start = 12.dp)) { actions() }
    }
}

private val SEPARATOR: String get() = OctoStrings.t("imports.count.separator")
private const val OUTSIDE_COVER = "ext-"

@Composable
private fun stateColor(state: FamilyRequestState) = when (state) {
    FamilyRequestState.Done -> OctoColors.SignalGreen
    FamilyRequestState.Declined, FamilyRequestState.Failed -> OctoColors.SignalOrange
    else -> OctoColors.TextSecondary
}

@Composable
fun FamilyRequestSheetHost(owner: FamilyShellViewModel = hiltViewModel()) {
    val hub = owner.hub
    val ask = hub.asking
    val me = hub.me
    GlassSheet(visible = ask != null && me != null, onDismiss = hub::closeSheet) {
        if (ask != null && me != null) RequestSheetBody(hub, ask, requestSheet(me))
    }
}

@Composable
private fun ColumnScope.RequestSheetBody(hub: FamilyHub, ask: CopyAsk, sheet: RequestSheet) {
    var picked by remember(ask) { mutableStateOf(sheet.initial) }
    Text(REQUEST_A_COPY, style = OctoType.section, color = OctoColors.TextPrimary, modifier = Modifier.padding(horizontal = 20.dp).semantics { heading() })
    Text(ask.title, style = OctoType.bodySmall, color = OctoColors.TextSecondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    sheet.choices.forEach { choice ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = choice.enabled, role = Role.RadioButton) { picked = choice.quality }
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(choice.label, style = OctoType.body, color = if (choice.enabled) OctoColors.TextPrimary else OctoColors.TextMuted)
                Text(choice.detail, style = OctoType.caption, color = OctoColors.TextMuted)
            }
            if (picked == choice.quality) Icon(painterResource(OctoIcons.Check), contentDescription = OctoStrings.t("family.page.picked"), tint = OctoColors.TextPrimary, modifier = Modifier.size(18.dp))
        }
    }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        sheet.storageLine?.let { Text(it, style = OctoType.caption, color = OctoColors.SignalOrange) }
        sheet.quotaLine?.let { Text(it, style = OctoType.caption, color = OctoColors.TextSecondary) }
        Text(sheet.approvalLine, style = OctoType.caption, color = OctoColors.TextMuted)
    }
    AccentButton(OctoStrings.t("family.page.request"), onClick = { hub.request(ask, picked) }, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth(), wrap = true)
}
