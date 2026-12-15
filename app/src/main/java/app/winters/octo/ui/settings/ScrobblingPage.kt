package app.winters.octo.ui.settings

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.connection.PlainAsk
import app.winters.octo.connection.plainAsk
import app.winters.octo.design.AccentButton
import app.winters.octo.design.GlassInput
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.listening.LISTENBRAINZ_NAME
import app.winters.octo.listening.LISTENBRAINZ_TOKEN_PAGE
import app.winters.octo.listening.ListenAddress
import app.winters.octo.listening.ListenBrainzPrefs
import app.winters.octo.listening.ListenBrainzSync
import app.winters.octo.listening.ListenServerFound
import app.winters.octo.listening.ListenWords
import app.winters.octo.listening.SendPlays
import app.winters.octo.listening.TokenCheck
import app.winters.octo.listening.listenAddress
import app.winters.octo.listening.listenServerName
import app.winters.octo.listening.shownListenAddress
import app.winters.octo.subsonic.AuthMode
import app.winters.octo.subsonic.ListenOverlap
import app.winters.octo.subsonic.ServerListens
import app.winters.octo.subsonic.overlap
import app.winters.octo.ui.common.Choice
import app.winters.octo.ui.common.ChoiceRequest
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.common.answersStack
import app.winters.octo.ui.settings.rows.ActionRow
import app.winters.octo.ui.settings.rows.ChoiceRow
import app.winters.octo.ui.settings.rows.InfoRow
import app.winters.octo.ui.settings.rows.NoteRow
import app.winters.octo.ui.settings.rows.SettingsGroup
import app.winters.octo.ui.settings.rows.SettingsPageFrame
import app.winters.octo.ui.settings.rows.SwitchRow
import app.winters.octo.ui.signin.PlainSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ScrobblingViewModel @Inject constructor(private val sync: ListenBrainzSync) : ViewModel() {
    val prefs: StateFlow<ListenBrainzPrefs> =
        sync.prefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ListenBrainzPrefs())
    val queued: StateFlow<Int> = sync.queued
    val waiting: StateFlow<String?> = sync.waiting

    var serverListens by mutableStateOf<ServerListens?>(null)
        private set

    // Null while the form shows what is saved.
    private var pickedServer by mutableStateOf<ListenServerPick?>(null)
    private var typedAddress by mutableStateOf<String?>(null)

    // Whether the form is open over a connection that still works.
    var changing by mutableStateOf(false)
        private set
    var plainAsk by mutableStateOf<PlainAsk?>(null)
        private set
    private var plainBase = ""

    // The token as typed. Only held here while connecting, never saved as is.
    var token by mutableStateOf("")
    var checking by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch { serverListens = sync.serverListens() }
    }

    fun pick(prefs: ListenBrainzPrefs): ListenServerPick = pickedServer ?: if (prefs.ownServer) ListenServerPick.Own else ListenServerPick.ListenBrainz

    fun address(prefs: ListenBrainzPrefs): String = typedAddress ?: shownListenAddress(prefs.server)

    fun pickServer(pick: ListenServerPick) {
        pickedServer = pick
        problem = null
    }

    fun typeAddress(address: String) {
        typedAddress = address
        problem = null
    }

    fun change(open: Boolean) {
        if (checking) return
        resetForm()
        changing = open
    }

    fun ready(prefs: ListenBrainzPrefs): Boolean =
        token.isNotBlank() && (pick(prefs) == ListenServerPick.ListenBrainz || address(prefs).isNotBlank())

    fun connect(prefs: ListenBrainzPrefs) {
        if (checking || !ready(prefs)) return
        val address = if (pick(prefs) == ListenServerPick.Own) listenAddress(address(prefs)) else ListenAddress.ListenBrainz
        whileChecking {
            when (address) {
                ListenAddress.ListenBrainz -> checkToken("")
                is ListenAddress.Refused -> problem = address.words
                is ListenAddress.Own -> when (val found = sync.find(address)) {
                    is ListenServerFound.Found -> checkToken(found.base.toString())
                    is ListenServerFound.AsksFirst -> {
                        plainBase = found.base.toString()
                        plainAsk = plainAsk(found.address, address.home, AuthMode.ApiKey)
                    }
                    is ListenServerFound.Missed -> problem = found.words
                }
            }
        }
    }

    fun usePlain() {
        plainAsk ?: return
        plainAsk = null
        whileChecking { checkToken(plainBase) }
    }

    fun refusePlain() {
        problem = plainAsk?.refused ?: return
        plainAsk = null
    }

    private fun whileChecking(check: suspend () -> Unit) {
        checking = true
        problem = null
        viewModelScope.launch {
            try {
                check()
            } finally {
                checking = false
            }
        }
    }

    private suspend fun checkToken(base: String) {
        val name = listenServerName(base)
        when (runCatching { sync.connect(token, base) }.getOrDefault(TokenCheck.Unreachable)) {
            is TokenCheck.Valid -> {
                resetForm()
                changing = false
            }
            TokenCheck.Invalid -> problem =
                if (base.isEmpty()) "ListenBrainz did not accept that token. Copy it again from your settings page." else ListenWords.keyRefused(name)
            TokenCheck.Unreachable -> problem =
                if (base.isEmpty()) "Couldn't reach ListenBrainz. Check the connection and try again." else ListenWords.unreachable(name)
        }
    }

    private fun resetForm() {
        token = ""
        problem = null
        pickedServer = null
        typedAddress = null
    }

    fun disconnect() {
        resetForm()
        changing = false
        sync.disconnect()
    }

    fun setEnabled(on: Boolean) = sync.setEnabled(on)
    fun setSendPlays(mode: SendPlays) = sync.setSendPlays(mode)
    fun setNowPlaying(on: Boolean) = sync.setNowPlaying(on)
}

enum class ListenServerPick(val label: String, val detail: String) {
    ListenBrainz(LISTENBRAINZ_NAME, "Your profile on listenbrainz.org"),
    Own("My own server", "Koito or Maloja"),
}

private val SendPlays.label: String
    get() = when (this) {
        SendPlays.All -> "All songs"
        SendPlays.PhoneOnly -> "Only songs on this phone"
    }

private val SendPlays.detail: String
    get() = when (this) {
        SendPlays.All -> "Every song you play here"
        SendPlays.PhoneOnly -> "Songs your server also has are left out"
    }

// Sending plays to ListenBrainz, or a listen server of the person's own,
// straight from the phone, with or without a music server.
@Composable
fun ScrobblingPage(onBack: () -> Unit, highlight: String?, vm: ScrobblingViewModel = hiltViewModel()) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val queued by vm.queued.collectAsStateWithLifecycle()
    val waiting by vm.waiting.collectAsStateWithLifecycle()
    val overlap = vm.serverListens.overlap(prefs.serverName, prefs.user.orEmpty())
    val sheet = LocalChoiceSheet.current
    val modes = SendPlays.entries

    SettingsPageFrame(SettingsPage.Scrobbling.title, onBack, highlight) {
        SettingsGroup(title = "ListenBrainz", icon = OctoIcons.ListenBrainz, brand = true) {
            SwitchRow(
                SettingsIndex.ListenBrainz,
                checked = prefs.enabled,
                onChange = vm::setEnabled,
                helper = "The songs you play, on your profile.",
            )
            if (prefs.enabled && prefs.connected) {
                if (prefs.needsAttention) {
                    NoteRow(
                        if (prefs.ownServer) ListenWords.keyStopped(prefs.serverName) else "The saved token stopped working. Paste a new one; plays wait here until then.",
                        color = OctoColors.Error,
                    )
                } else {
                    if (!prefs.user.isNullOrBlank()) InfoRow(null, prefs.user.orEmpty(), title = "Connected as")
                    if (prefs.ownServer) {
                        ActionRow(
                            SettingsIndex.ListenServer,
                            helper = prefs.serverName,
                            trailing = if (vm.changing) "Cancel" else "Change",
                            onClick = { vm.change(!vm.changing) },
                        )
                    }
                }
                if (queued > 0) InfoRow(null, "%,d".format(queued), title = "Waiting to send")
                if (queued > 0 && prefs.ownServer && !prefs.needsAttention) waiting?.let { NoteRow(it) }
            }
        }
        if (!prefs.enabled) return@SettingsPageFrame

        if (!prefs.connected || prefs.needsAttention || vm.changing) {
            SettingsGroup(title = "Connect", icon = OctoIcons.Key) {
                ServerChoice(vm, prefs)
                TokenEntry(vm, prefs)
            }
        }

        if (prefs.connected) {
            SettingsGroup(
                footer = when {
                    overlap == ListenOverlap.None -> "If your server already sends its plays, choose Only songs on this phone so none count twice."
                    prefs.sendPlays == SendPlays.PhoneOnly -> ListenWords.serverSendsItsOwn(prefs.serverName)
                    else -> null
                },
            ) {
                ChoiceRow(SettingsIndex.SendPlays, value = prefs.sendPlays.label, answers = modes.map { it.label }, onClick = {
                    sheet.show(
                        ChoiceRequest(SettingsIndex.SendPlays.title, modes.map { Choice(it.label, it.detail) }, modes.indexOf(prefs.sendPlays)) {
                            vm.setSendPlays(modes[it])
                        },
                    )
                })
                if (prefs.sendPlays == SendPlays.All) {
                    when (overlap) {
                        ListenOverlap.Same -> NoteRow(ListenWords.serverSendsHere(prefs.serverName), color = OctoColors.Error)
                        ListenOverlap.Maybe -> NoteRow(ListenWords.serverSendsMaybeHere(prefs.serverName))
                        ListenOverlap.None -> Unit
                    }
                }
                SwitchRow(
                    SettingsIndex.NowPlaying,
                    checked = prefs.nowPlaying,
                    onChange = vm::setNowPlaying,
                    helper = "Shown on your profile while it plays.",
                )
            }
            SettingsGroup {
                ActionRow(SettingsIndex.ScrobblingDisconnect, onClick = vm::disconnect, destructive = true, chevron = false)
            }
        }
    }
    PlainSheet(vm.plainAsk, onUse = vm::usePlain, onCancel = vm::refusePlain)
}

@Composable
private fun ServerChoice(vm: ScrobblingViewModel, prefs: ListenBrainzPrefs) {
    val sheet = LocalChoiceSheet.current
    val picks = ListenServerPick.entries
    val pick = vm.pick(prefs)
    ChoiceRow(SettingsIndex.ListenServer, value = pick.label, answers = picks.map { it.label }, onClick = {
        sheet.show(
            ChoiceRequest(SettingsIndex.ListenServer.title, picks.map { Choice(it.label, it.detail) }, pick.ordinal) { vm.pickServer(picks[it]) },
        )
    })
}

// Pasting the token, with the page it comes from or the server's address.
@Composable
private fun TokenEntry(vm: ScrobblingViewModel, prefs: ListenBrainzPrefs) {
    val context = LocalContext.current
    val own = vm.pick(prefs) == ListenServerPick.Own
    Column(Modifier.fillMaxWidth()) {
        NoteRow(if (own) ListenWords.KEY_NOTE else "Paste the user token from your ListenBrainz settings. It stays encrypted on this phone.")
        if (own) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Server address", style = OctoType.caption, color = OctoColors.TextMuted)
                GlassInput(
                    value = vm.address(prefs),
                    onValueChange = vm::typeAddress,
                    placeholder = "http://192.168.1.5:4110",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    modifier = Modifier.semantics { contentDescription = "Server address" },
                )
            }
        } else {
            ActionRow(
                null,
                title = "Open ListenBrainz settings",
                onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, LISTENBRAINZ_TOKEN_PAGE.toUri())) } },
            )
        }
        val around = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
        if (answersStack(LocalDensity.current.fontScale)) {
            Column(around, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TokenField(vm, prefs, own)
                ConnectButton(vm, prefs, Modifier.fillMaxWidth())
            }
        } else {
            Row(around, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TokenField(vm, prefs, own, Modifier.weight(1f))
                ConnectButton(vm, prefs)
            }
        }
        vm.problem?.let {
            Text(it, style = OctoType.caption, color = OctoColors.Error, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        }
    }
}

@Composable
private fun TokenField(vm: ScrobblingViewModel, prefs: ListenBrainzPrefs, own: Boolean, modifier: Modifier = Modifier) = GlassInput(
    value = vm.token,
    onValueChange = { vm.token = it.trim() },
    placeholder = if (own) "API key" else "User token",
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { vm.connect(prefs) }),
    visualTransformation = PasswordVisualTransformation(),
    modifier = modifier,
)

@Composable
private fun ConnectButton(vm: ScrobblingViewModel, prefs: ListenBrainzPrefs, modifier: Modifier = Modifier) =
    AccentButton("Connect", onClick = { vm.connect(prefs) }, enabled = vm.ready(prefs), loading = vm.checking, modifier = modifier)
