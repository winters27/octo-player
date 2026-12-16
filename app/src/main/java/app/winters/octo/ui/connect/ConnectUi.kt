// Octo Connect on the phone's screens: the "Octo devices" part of the places-to-play list with
// its four states, the Devices pill in the full player, the strip docked above the bar while
// another device is controlled, the volume pill the volume keys show then, and the Devices
// pop-up. Long device names wrap; nothing here is cut off.
package app.winters.octo.ui.connect

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.winters.octo.connect.AndroidConnect
import app.winters.octo.connect.ConnectChoice
import app.winters.octo.connect.ConnectHint
import app.winters.octo.connect.ConnectListState
import app.winters.octo.connect.ConnectStopReason
import app.winters.octo.connect.ConnectTap
import app.winters.octo.connect.ConnectWords
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.FloatingGlaze
import app.winters.octo.design.GlassPopup
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.PopupFilm
import app.winters.octo.design.PopupFrost
import app.winters.octo.design.Spinner
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.ui.common.LocalHaze
import app.winters.octo.ui.common.rememberOpenedBeside
import app.winters.octo.ui.output.OutputList
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import javax.inject.Inject

@HiltViewModel
class ConnectViewModel @Inject constructor(val connect: AndroidConnect) : ViewModel()

/** The room the strip above the bar takes, for pages and notices to keep clear of. */
val LocalRemoteStripSpace = staticCompositionLocalOf { 0.dp }

private val RowShape = RoundedCornerShape(14.dp)
private val StripShape = RoundedCornerShape(22.dp)

@DrawableRes
fun platformIcon(platform: String): Int = when (platform) {
    "android", "ios" -> OctoIcons.Phone
    "web" -> OctoIcons.Globe
    "desktop" -> app.winters.octo.design.R.drawable.sym_system
    else -> OctoIcons.SpeakerGroup
}

// ---- The "Octo devices" part of the places-to-play list ----

@Composable
fun OctoDevicesSection(onDone: () -> Unit, model: ConnectViewModel = hiltViewModel()) {
    val connect = model.connect
    val supported by connect.supported.collectAsStateWithLifecycle()
    if (!supported) return
    val prefs by connect.settings.prefs.collectAsStateWithLifecycle()
    val status by connect.status.collectAsStateWithLifecycle()
    val view by connect.view.collectAsStateWithLifecycle()
    val target by connect.target.collectAsStateWithLifecycle()
    val local by connect.local.collectAsStateWithLifecycle()
    val moving by connect.moving.collectAsStateWithLifecycle()
    val strings = LocalOctoStrings.current
    val state = ConnectChoice.listState(view, prefs.enabled, status, connect.controller.stopReason)
    Column(Modifier.fillMaxWidth()) {
        SectionTitle(strings["connect.octo_devices"])
        when (state) {
            ConnectListState.Disabled -> DevicesNote(strings["connect.off_title"], strings["connect.off_detail"], strings["connect.turn_on"]) { connect.turnOn() }
            is ConnectListState.Offline -> when {
                state.stopReason == ConnectStopReason.SignedOut -> DevicesNote(strings["connect.signed_out_title"], strings["connect.signed_out_detail"])
                state.stopReason == ConnectStopReason.Revoked -> DevicesNote(strings["connect.removed_title"], strings["connect.removed_detail"])
                state.connecting -> DevicesNote(strings["connect.connecting_title"], strings["connect.connecting_detail"], waiting = true)
                else -> DevicesNote(strings["connect.offline_title"], strings["connect.offline_detail"], strings["connect.retry"]) { connect.reconnect() }
            }
            is ConnectListState.Devices -> {
                val active = state.active
                val line = if (active != null && active.deviceId != view.selfDeviceId) {
                    strings["connect.playing_on", "device" to active.name.ifBlank { strings["connect.devices"] }]
                } else {
                    strings["connect.ready_here"]
                }
                QuietLine(line, Modifier.padding(bottom = 2.dp))
                listOfNotNull(state.self).plus(state.others).forEach { device ->
                    val choice = ConnectChoice.forRow(device, view.selfDeviceId, view.activeDeviceId, local.playing, local.loaded, target)
                    DeviceLine(connect, device, device.deviceId == view.selfDeviceId, choice.tap, choice.hint, onDone)
                }
                if (state.alone) QuietLine(strings["connect.alone"])
                moving?.let { to ->
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Spinner(size = 14.dp, color = OctoColors.TextSecondary)
                        Text(strings["connect.moving_to", "device" to to], style = OctoType.caption, color = OctoColors.TextSecondary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
                if (target != null) {
                    PlainRow(OctoIcons.Close, strings["connect.stop_controlling"]) {
                        connect.stopControlling()
                        onDone()
                    }
                }
            }
        }
        Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().height(1.dp).background(OctoColors.Edge))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = OctoType.label,
        color = OctoColors.TextSecondary,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp).semantics { heading() },
    )
}

@Composable
private fun QuietLine(text: String, modifier: Modifier = Modifier) {
    Text(text, style = OctoType.caption, color = OctoColors.TextMuted, modifier = modifier.padding(horizontal = 14.dp, vertical = 6.dp))
}

// A state with no devices to list: what it is, why, and the one thing to do about it.
@Composable
private fun DevicesNote(title: String, detail: String, action: String? = null, waiting: Boolean = false, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (waiting) Spinner(size = 14.dp, color = OctoColors.TextSecondary)
            Text(title, style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = OctoColors.TextPrimary, modifier = Modifier.semantics { heading() })
        }
        Text(detail, style = OctoType.caption, color = OctoColors.TextSecondary)
        if (action != null) Box(Modifier.padding(top = 6.dp)) { AccentButton(action, onAction, size = ButtonSize.Small) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceLine(connect: AndroidConnect, device: ConnectDevice, self: Boolean, tap: ConnectTap, hint: ConnectHint, onDone: () -> Unit) {
    val strings = LocalOctoStrings.current
    val name = device.name.ifBlank { strings["connect.this_device"] }
    val act: (() -> Unit)? = when (tap) {
        ConnectTap.Control -> ({ connect.control(device.deviceId); onDone() })
        ConnectTap.MoveThere -> ({ connect.moveTo(device.deviceId); onDone() })
        ConnectTap.MoveHere -> ({ connect.moveHere(); onDone() })
        ConnectTap.Choose, ConnectTap.None -> null
    }
    val hintWords = when (hint) {
        ConnectHint.Control -> strings["connect.control"]
        ConnectHint.Controlling -> strings["connect.controlling"]
        ConnectHint.MoveHere -> strings["connect.move_here"]
        ConnectHint.MoveTo -> strings["connect.move_there"]
        ConnectHint.PlayingHere -> strings["connect.playing_here"]
        ConnectHint.None -> null
    }
    val lit = hint == ConnectHint.Controlling || hint == ConnectHint.PlayingHere
    val subtitle = ConnectWords.subtitle(strings, device)
    val dim = !device.online && !self
    val spoken = listOfNotNull(name, strings["connect.this_device"].takeIf { self }, subtitle, hintWords).joinToString(". ")
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RowShape)
                .then(if (act != null) Modifier.clickable(role = Role.Button, onClick = act) else Modifier)
                .semantics(mergeDescendants = true) { contentDescription = spoken },
            contentAlignment = Alignment.CenterStart,
        ) {
            if (lit) Box(Modifier.matchParentSize().background(OctoColors.AccentSelected, RowShape))
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painterResource(platformIcon(device.platform)),
                    contentDescription = null,
                    tint = if (dim) OctoColors.TextMuted else OctoColors.TextSecondary,
                    modifier = Modifier.padding(top = 1.dp).size(20.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(name, style = OctoType.bodySmall, color = if (dim) OctoColors.TextMuted else OctoColors.TextPrimary)
                        if (self) ThisDeviceBadge(strings["connect.this_device"])
                    }
                    Text(subtitle, style = OctoType.caption, color = OctoColors.TextMuted)
                }
                if (hintWords != null) {
                    Row(Modifier.padding(top = 1.dp).widthIn(max = 132.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (lit) Icon(painterResource(OctoIcons.Check), contentDescription = null, tint = OctoColors.AccentWords, modifier = Modifier.size(14.dp))
                        Text(hintWords, style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold), color = if (lit) OctoColors.AccentWords else OctoColors.TextSecondary)
                    }
                }
            }
        }
        if (tap == ConnectTap.Choose) {
            Row(
                Modifier.padding(start = 46.dp, end = 14.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlazeButton(strings["connect.control"], { connect.control(device.deviceId); onDone() }, size = ButtonSize.Small)
                GlazeButton(strings["connect.move_there"], { connect.moveTo(device.deviceId); onDone() }, size = ButtonSize.Small)
            }
        }
    }
}

@Composable
private fun ThisDeviceBadge(words: String) {
    Text(
        words,
        style = OctoType.formTag,
        color = OctoColors.TagWords,
        modifier = Modifier.padding(top = 1.dp).background(OctoColors.TagFill, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun PlainRow(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RowShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = OctoColors.TextSecondary, modifier = Modifier.size(20.dp))
        Text(label, style = OctoType.bodySmall, color = OctoColors.TextPrimary, modifier = Modifier.weight(1f))
    }
}

// ---- The Devices pop-up, from the player's pill ----

@Composable
fun DevicesPopup(visible: Boolean, onDismiss: () -> Unit, backdrop: HazeState = LocalHaze.current) {
    val strings = LocalOctoStrings.current
    GlassPopup(
        visible = visible,
        anchor = rememberOpenedBeside(visible),
        onDismiss = onDismiss,
        backdrop = backdrop,
        title = strings["connect.devices"],
    ) {
        Column(Modifier.width(320.dp).verticalScroll(rememberScrollState()).padding(6.dp)) {
            if (visible) OutputList(onDone = onDismiss)
        }
    }
}

/** What the player's Devices pill says: the device controlled, else this one. */
@Composable
fun devicesPillWords(model: ConnectViewModel = hiltViewModel()): DevicesPillWords? {
    val connect = model.connect
    val supported by connect.supported.collectAsStateWithLifecycle()
    if (!supported) return null
    val target by connect.target.collectAsStateWithLifecycle()
    val view by connect.view.collectAsStateWithLifecycle()
    val strings = LocalOctoStrings.current
    val controlled = target?.let { id -> view.device(id)?.name?.ifBlank { null } ?: connect.remoteName() }
    return DevicesPillWords(
        label = controlled ?: strings["connect.this_device"],
        spoken = strings["connect.devices"] + ", " + (controlled?.let { strings["connect.controlling_device", "device" to it] } ?: strings["connect.this_device"]),
        remote = controlled != null,
        platform = target?.let { view.device(it)?.platform },
    )
}

data class DevicesPillWords(val label: String, val spoken: String, val remote: Boolean, val platform: String?)

// ---- The strip docked above the bar while another device is controlled ----

@Composable
fun RemoteStrip(haze: HazeState?, modifier: Modifier = Modifier, model: ConnectViewModel = hiltViewModel()) {
    val connect = model.connect
    val target by connect.target.collectAsStateWithLifecycle()
    val now by connect.remoteNow.collectAsStateWithLifecycle()
    if (target == null) return
    val strings = LocalOctoStrings.current
    val name = now?.device?.name?.ifBlank { null } ?: strings["connect.devices"]
    val line = if (now?.reconnecting == true) strings["connect.controlling_reconnecting", "device" to name] else strings["connect.controlling_device", "device" to name]
    FloatingGlaze(haze, modifier.fillMaxWidth(), shape = StripShape, film = PopupFilm, frost = PopupFrost, halo = true) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(platformIcon(now?.device?.platform.orEmpty())), contentDescription = null, tint = OctoColors.AccentWords, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(line, style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = OctoColors.TextPrimary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Text(
                    strings["connect.move_here"],
                    style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = OctoColors.AccentWords,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = connect::moveHere)
                        .padding(vertical = 4.dp),
                )
            }
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = connect::stopControlling)
                    .semantics { contentDescription = strings["connect.stop_controlling"] },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(OctoIcons.Close), contentDescription = null, tint = OctoColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** The room the strip takes above the bar, given its measured height. */
fun stripSpace(heightDp: Dp): Dp = if (heightDp > 0.dp) heightDp + StripGap else 0.dp

val StripGap = 8.dp

// ---- The volume pill the volume keys show while another device is controlled ----

@Composable
fun RemoteVolumeHud(haze: HazeState?, model: ConnectViewModel = hiltViewModel()) {
    val hud by model.connect.hud.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(hud?.serial) {
        if (hud == null) return@LaunchedEffect
        shown = true
        delay(HUD_MS)
        shown = false
    }
    val now = hud
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(visible = shown && now != null, enter = fadeIn(tween(120)), exit = fadeOut(tween(300))) {
            if (now == null) return@AnimatedVisibility
            val words = if (now.muted) "${now.name} · 0%" else "${now.name} · ${now.percent}%"
            FloatingGlaze(haze, Modifier.widthIn(min = 200.dp, max = 320.dp), shape = StripShape) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) { contentDescription = words; liveRegion = LiveRegionMode.Polite }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(painterResource(if (now.muted || now.percent == 0) OctoIcons.VolumeDown else OctoIcons.VolumeUp), contentDescription = null, tint = OctoColors.TextPrimary, modifier = Modifier.size(18.dp))
                        Text(words, style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = OctoColors.TextPrimary)
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(OctoColors.OffTrack)) {
                        Box(Modifier.fillMaxWidth(if (now.muted) 0f else now.percent / 100f).height(4.dp).background(OctoColors.AccentWords, CircleShape))
                    }
                }
            }
        }
    }
}

private const val HUD_MS = 1_500L
