package app.winters.octo.ui.family

import app.winters.octo.ui.imports.GET_MY_MUSIC
import app.winters.octo.ui.imports.IMPORT
import app.winters.octo.ui.common.AnswerButtons
import app.winters.octo.ui.common.PageHeader
import app.winters.octo.data.PasswordChanges
import app.winters.octo.server.passwordChangeWords
import app.winters.octo.design.OctoSwitch
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.selection.toggleable
import app.winters.octo.subsonic.FamilyPreset
import app.winters.octo.ui.common.Artwork
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassInput
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.winters.octo.family.FamilyHub
import app.winters.octo.family.FamilyNotifier
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.familyRequestsEmptyLine
import app.winters.octo.server.familySavedEmptyLine
import app.winters.octo.subsonic.FamilyDevice
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.FamilyRequest
import app.winters.octo.subsonic.FamilyRequestState
import app.winters.octo.ui.common.SectionTitle
import app.winters.octo.ui.common.screenPadding
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

// A request's cover id as the picture to draw, on the server in use.
val LocalFamilyCovers = staticCompositionLocalOf<(String) -> String?> { { null } }

// The one FamilyHub, for screens and the shell.
@HiltViewModel
class FamilyShellViewModel @Inject constructor(val hub: FamilyHub, val passwords: PasswordChanges) : ViewModel()

// Family on the server in use: a manager's requests waiting and members
// first, then what the account may do in plain words with the library's size, the
// account's requests, devices and saved songs. The server decides; this
// shows what it says.
@Composable
fun FamilyScreen(onBack: () -> Unit, onImport: () -> Unit = {}, owner: FamilyShellViewModel = hiltViewModel()) {
    val hub = owner.hub
    val model = hub.model
    val mode by hub.mode.collectAsStateWithLifecycle()
    val outside by hub.outside.collectAsStateWithLifecycle()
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
                    item(key = "waiting") { Line(model.problem ?: "Asking the server about your plan.") }
                } else {
                    item(key = "notices") { NoticesRow() }
                    model.said?.let { item(key = "said") { Line(it, OctoColors.TextSecondary) } }
                    model.login?.let { login(model, hub, it, onPassword = { changingPassword = true }) }
                    if (model.approves) inbox(model)
                    info.manager?.let { members(model, it.members, it.liveStreams, onReset = { resetting = it }) }
                    plan(info.me, mode, onImport)
                    requests(model, mode)
                    devices(model, onPassword = { changingPassword = true })
                    saved(hub, mode, outside.offersRequest)
                }
            }
        }
    }
    HandOverSheetHost(model, hub.serverAddress().orEmpty(), model.me?.username.orEmpty())
    InviteSheetHost(model, hub.serverAddress().orEmpty())
    // While a change of password is on its way the sheet stays: Back and a
    // tap outside it do nothing until it answers.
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
    // Before a manager resets a member's password: it stops working at once.
    val member = resetting
    GlassSheet(visible = member != null, onDismiss = { resetting = null }) {
        if (member != null) {
            val name = member.displayName.ifBlank { member.username }
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Reset $name's password?", style = OctoType.headline, color = OctoColors.TextPrimary)
                Text("Their password stops working at once, on every app and device. You get a new sign-in link to give them, to choose another.", style = OctoType.bodySmall, color = OctoColors.TextSecondary)
                AnswerButtons(
                    first = { GlazeButton("Cancel", { resetting = null }, size = ButtonSize.Medium, modifier = it) },
                    second = {
                        AccentButton(RESET_PASSWORD, onClick = {
                            resetting = null
                            model.resetPassword(member)
                        }, size = ButtonSize.Medium, fill = OctoColors.Accent, modifier = it)
                    },
                )
            }
        }
    }
}

private fun LazyListScope.login(model: FamilyModel, hub: FamilyHub, login: app.winters.octo.subsonic.FamilyLogin, onPassword: () -> Unit) {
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
private fun Line(text: String, color: androidx.compose.ui.graphics.Color = OctoColors.TextMuted) {
    Text(text, style = OctoType.bodySmall, color = color, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

private fun LazyListScope.title(key: String, text: String) {
    item(key = "title:$key") { SectionTitle(text, Modifier.padding(top = 16.dp)) }
}

// On Android 13 and later notices need the listener's yes; asked here,
// where it is clear what they are for.
@Composable
private fun NoticesRow() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(FamilyNotifier.canPost(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    if (allowed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    // One banner: what notices bring, and the button that turns them on.
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Hear when a request is decided", style = OctoType.bodySmall, color = OctoColors.TextPrimary)
            Text("Octo can tell you when a request is approved, declined or added, and a manager when requests wait.", style = OctoType.caption, color = OctoColors.TextMuted)
        }
        GlazeButton("Turn on", { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }, size = ButtonSize.Small)
    }
}

private fun LazyListScope.plan(me: FamilyMe, mode: OutsideMusic, onImport: () -> Unit) {
    val can = me.abilities
    title("plan", MY_PLAN)
    item(key = "plan:who") {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(planTitle(me), style = OctoType.body, color = OctoColors.TextPrimary)
            val library = libraryRow(me)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(library.title, style = OctoType.bodySmall, color = OctoColors.TextSecondary, modifier = Modifier.weight(1f))
                library.value?.let { Text(it, style = OctoType.caption, color = OctoColors.TextSecondary) }
            }
            library.share?.let { Meter(it) }
            if (mode.savesOutside && (can.weeklyRequestLimit > 0 || me.requestsThisWeek > 0)) {
                Text(weeklyLine(me.requestsThisWeek, can.weeklyRequestLimit), style = OctoType.caption, color = OctoColors.TextMuted)
            }
        }
    }
    items(familyPlanLines(can, mode), key = { "ability:${it.text}" }) { line ->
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
    // Bringing their music over from another service, when the plan allows it.
    if (can.importPlaylists) {
        item(key = "plan:import") {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(GET_MY_MUSIC, style = OctoType.body, color = OctoColors.TextPrimary)
                Text("Bring your playlists and liked songs over from Spotify, Apple Music, YouTube Music and more.", style = OctoType.caption, color = OctoColors.TextMuted)
                GlazeButton(IMPORT, onImport, size = ButtonSize.Small)
            }
        }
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
        ItemLine(request.title.ifBlank { request.target }, listOf(request.artist, requestKindLine(request)).filter(String::isNotBlank).joinToString(" · "), state = request, cover = request.coverArt ?: request.target) {
            if (request.state == FamilyRequestState.Pending) GlazeButton("Cancel", { model.cancel(request.id) }, size = ButtonSize.ExtraSmall, enabled = !model.working)
        }
    }
}

// The devices the account signed in from, noticed by the server. One can
// come off the list; signing every one out is changing the password.
private fun LazyListScope.devices(model: FamilyModel, onPassword: () -> Unit) {
    title("devices", DEVICES)
    if (model.devices.isEmpty()) item(key = "devices:none") { Line("Apps you sign in to with your login show here by themselves.") }
    items(model.devices, key = { "device:${it.id}" }) { device -> DeviceLine(model, device) }
    item(key = "devices:actions") {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(SIGN_OUT_EVERYWHERE, style = OctoType.body, color = OctoColors.TextPrimary)
            Text(SIGN_OUT_EVERYWHERE_LINE, style = OctoType.caption, color = OctoColors.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlazeButton(CHANGE_PASSWORD, onPassword, size = ButtonSize.Small)
                GlazeButton(HANDOVER_TITLE, model.handOver::open, size = ButtonSize.Small, icon = painterResource(OctoIcons.QrCode))
            }
        }
    }
}

@Composable
private fun DeviceLine(model: FamilyModel, device: FamilyDevice) {
    ItemLine(device.name.ifBlank { "A device" }, deviceLine(device)) {
        if (device.current) Text("This phone", style = OctoType.caption, color = OctoColors.TextMuted)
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
        ItemLine(song.title, listOfNotNull(song.artist, song.album).joinToString(" · ")) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (asks) GlazeButton("Request", { hub.ask(song.id, song.title) }, size = ButtonSize.ExtraSmall)
                GlazeButton("Remove", { hub.model.unsave(song.id, album = false) }, size = ButtonSize.ExtraSmall)
            }
        }
    }
    items(saved.albums, key = { "saved:album:${it.id}" }) { album ->
        ItemLine(album.name, "Album · ${album.artist.orEmpty()}") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (asks) GlazeButton("Request", { hub.ask(album.id, album.name) }, size = ButtonSize.ExtraSmall)
                GlazeButton("Remove", { hub.model.unsave(album.id, album = true) }, size = ButtonSize.ExtraSmall)
            }
        }
    }
}

private fun LazyListScope.members(model: FamilyModel, members: List<FamilyMember>, live: Int, onReset: (FamilyMember) -> Unit) {
    title("members", MEMBERS)
    if (live > 0) item(key = "members:live") { Line("$live playing now") }
    items(members, key = { "member:${it.username}" }) { member ->
        ItemLine(member.displayName.ifBlank { member.username }, "${memberLine(member)} · ${memberStorageLine(member)}") {
            GlazeButton(RESET_PASSWORD, { onReset(member) }, size = ButtonSize.ExtraSmall, enabled = !model.working)
        }
    }
    item(key = "members:add") { AddMember(model) }
}

// A new member: the name the family sees, their username and what they may
// do. They get an invite as a QR code or a link.
@Composable
private fun AddMember(model: FamilyModel) {
    var name by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var preset by rememberSaveable { mutableStateOf(FamilyPreset.Member) }
    var away by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Add a member", style = OctoType.body, color = OctoColors.TextPrimary)
        GlassInput(name, { name = it }, placeholder = "Their name, like Sam", keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
        GlassInput(username, { username = it.filterNot(Char::isWhitespace).lowercase() }, placeholder = "Username, like sam", keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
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
            // The row is the switch a screen reader hears; this only shows it.
            OctoSwitch(away, { away = it }, Modifier.clearAndSetSemantics {})
        }
        AccentButton("Add and show their invite", onClick = {
            model.addMember(username, name, preset, away)
            username = ""
            name = ""
        }, size = ButtonSize.Small, enabled = username.isNotBlank() && !model.working)
    }
}

private fun LazyListScope.inbox(model: FamilyModel) {
    title("inbox", REQUESTS_WAITING)
    if (model.inbox.isEmpty()) {
        item(key = "inbox:none") { Line("Nothing waiting.") }
        return
    }
    items(model.inbox, key = { "inbox:${it.id}" }) { request -> InboxLine(model, request) }
}

// One waiting request: who asks, for what, a note for them, and the choice.
@Composable
private fun InboxLine(model: FamilyModel, request: FamilyRequest) {
    var note by rememberSaveable(request.id) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val id = request.coverArt ?: request.target
            LocalFamilyCovers.current(id)?.let { Artwork(it, 44.dp, Modifier.padding(end = 12.dp), shape = RoundedCornerShape(6.dp), outside = id.startsWith("ext-")) }
            Column(Modifier.weight(1f)) {
                Text(requestTitle(request), style = OctoType.body, color = OctoColors.TextPrimary, maxLines = 2)
                Text("${request.displayName.ifBlank { request.username }} · ${requestKindLine(request)}", style = OctoType.caption, color = OctoColors.TextMuted)
            }
        }
        GlassInput(note, { note = it }, placeholder = "A note for them (optional)")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("Approve", onClick = { model.approve(request.id, note) }, size = ButtonSize.Small, enabled = !model.working)
            GlazeButton("Decline", { model.decline(request.id, note) }, size = ButtonSize.Small, enabled = !model.working)
        }
    }
}

// A row of a list: its title, a line under it, a request's state when it
// is one, and actions at the end.
@Composable
private fun ItemLine(title: String, line: String, state: FamilyRequest? = null, cover: String? = null, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val ref = cover?.let(LocalFamilyCovers.current)
        if (ref != null) Artwork(ref, 44.dp, Modifier.padding(end = 12.dp), shape = RoundedCornerShape(6.dp), outside = cover.startsWith("ext-"))
        Column(Modifier.weight(1f)) {
            Text(title, style = OctoType.bodySmall, color = OctoColors.TextPrimary, maxLines = 1)
            if (line.isNotBlank()) Text(line, style = OctoType.caption, color = OctoColors.TextMuted, maxLines = 2)
            state?.let { Text(requestStateLine(it), style = OctoType.caption, color = stateColor(it.state)) }
        }
        Box(Modifier.padding(start = 12.dp)) { actions() }
    }
}

@Composable
private fun stateColor(state: FamilyRequestState) = when (state) {
    FamilyRequestState.Done -> OctoColors.SignalGreen
    FamilyRequestState.Declined, FamilyRequestState.Failed -> OctoColors.SignalOrange
    else -> OctoColors.TextSecondary
}

// The request sheet, over everything: which quality, the week's requests
// left, and whether the library is full. Opened from a song's menu and
// from Saved.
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
private fun ColumnScope.RequestSheetBody(hub: FamilyHub, ask: app.winters.octo.family.CopyAsk, sheet: RequestSheet) {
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
            if (picked == choice.quality) Icon(painterResource(OctoIcons.Check), contentDescription = "Picked", tint = OctoColors.TextPrimary, modifier = Modifier.size(18.dp))
        }
    }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        sheet.storageLine?.let { Text(it, style = OctoType.caption, color = OctoColors.SignalOrange) }
        sheet.quotaLine?.let { Text(it, style = OctoType.caption, color = OctoColors.TextSecondary) }
        Text(sheet.approvalLine, style = OctoType.caption, color = OctoColors.TextMuted)
    }
    AccentButton("Request", onClick = { hub.request(ask, picked) }, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth())
}
