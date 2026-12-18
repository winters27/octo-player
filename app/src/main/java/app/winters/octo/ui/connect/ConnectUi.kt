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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.winters.octo.connect.AndroidConnect
import app.winters.octo.connect.ConnectChoice
import app.winters.octo.connect.ConnectHint
import app.winters.octo.connect.ConnectListState
import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.ConnectStatus
import app.winters.octo.connect.ConnectStopReason
import app.winters.octo.connect.ConnectTap
import app.winters.octo.connect.ConnectWords
import app.winters.octo.connect.OfferWords
import app.winters.octo.connect.PillWords
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.FloatingGlaze
import app.winters.octo.design.GlassPopup
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoSwitch
import app.winters.octo.design.OctoType
import app.winters.octo.design.PopupFilm
import app.winters.octo.design.PopupFrost
import app.winters.octo.design.SelectedFill
import app.winters.octo.design.Spinner
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.ui.common.Artwork
import app.winters.octo.ui.common.LocalHaze
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.ui.common.rememberOpenedBeside
import app.winters.octo.ui.output.OutputList
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import javax.inject.Inject

@HiltViewModel
class ConnectViewModel @Inject constructor(val connect: AndroidConnect) : ViewModel()

/** The Connect model the tabs' Devices buttons use when one is given above them, else Hilt's. */
val LocalConnectModel = staticCompositionLocalOf<ConnectViewModel?> { null }

/** The room the strip above the bar takes, for pages and notices to keep clear of. */
val LocalRemoteStripSpace = staticCompositionLocalOf { 0.dp }

/** Opens the shell-hosted Devices popup so releasing remote control never dismisses it mid-toggle. */
val LocalOpenDevices = staticCompositionLocalOf<(() -> Unit)?> { null }

private val RowShape = RoundedCornerShape(14.dp)
private val StripShape = RoundedCornerShape(22.dp)

@DrawableRes
fun platformIcon(platform: String): Int = when (platform) {
    "android", "ios" -> OctoIcons.Phone
    "web" -> OctoIcons.Globe
    "desktop" -> app.winters.octo.design.R.drawable.sym_system
    else -> OctoIcons.SpeakerGroup
}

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
    val playSeparately = !prefs.pauseWhenElsewhere
    val toggleSeparate: (Boolean) -> Unit = { separate -> connect.settings.setPauseWhenElsewhere(!separate) }
    Column(Modifier.fillMaxWidth()) {
        SectionTitle(strings["connect.octo_devices"])
        when (state) {
            ConnectListState.Disabled -> DevicesNote(strings["connect.off_title"], strings["connect.off_detail"], strings["connect.turn_on"]) { connect.turnOn() }
            is ConnectListState.Offline -> {
                val blocked = state.stopReason == ConnectStopReason.SignedOut || state.stopReason == ConnectStopReason.Revoked
                when {
                    state.stopReason == ConnectStopReason.SignedOut -> DevicesNote(strings["connect.signed_out_title"], strings["connect.signed_out_detail"])
                    state.stopReason == ConnectStopReason.Revoked -> DevicesNote(strings["connect.removed_title"], strings["connect.removed_detail"])
                    state.connecting -> DevicesNote(strings["connect.connecting_title"], strings["connect.connecting_detail"], waiting = true)
                    else -> DevicesNote(strings["connect.offline_title"], strings["connect.offline_detail"], strings["connect.retry"]) { connect.reconnect() }
                }
                if (!blocked) {
                    SubtleDivider()
                    PlaySeparatelyRow(checked = playSeparately, onChange = toggleSeparate)
                }
                EarlierGroup(connect, onDone)
            }
            is ConnectListState.Devices -> {
                val activeOther = state.active?.takeIf { it.deviceId != view.selfDeviceId && it.online }
                val playingOther = activeOther?.takeIf { it.playing } ?: state.others.firstOrNull { it.online && it.playing }
                val line = when {
                    local.playing && playSeparately -> strings["connect.playing_separately"]
                    local.playing -> strings["connect.playing_here"]
                    playingOther != null -> strings["connect.playing_on", "device" to playingOther.name.ifBlank { strings["connect.devices"] }]
                    activeOther?.current != null -> strings["connect.paused_on", "device" to activeOther.name.ifBlank { strings["connect.devices"] }]
                    else -> strings["connect.ready_here"]
                }
                QuietLine(line, Modifier.padding(bottom = 2.dp))
                listOfNotNull(state.self).plus(state.others).forEach { device ->
                    val choice = ConnectChoice.forRow(device, view.selfDeviceId, view.activeDeviceId, local.playing, target)
                    DeviceLine(connect, device, view.selfDeviceId, choice.tap, choice.hint, local.playing, playSeparately, onDone)
                }
                if (state.alone) QuietLine(strings["connect.alone"])
                SubtleDivider()
                PlaySeparatelyRow(checked = playSeparately, onChange = toggleSeparate)
                EarlierGroup(connect, onDone)
                moving?.let { to ->
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Spinner(size = 14.dp, color = OctoColors.TextSecondary)
                        Text(strings["connect.moving_to", "device" to to], style = OctoType.caption, color = OctoColors.TextSecondary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
                if (target != null) {
                    SubtleDivider()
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
private fun SubtleDivider() {
    Box(Modifier.padding(horizontal = 14.dp, vertical = 4.dp).fillMaxWidth().height(1.dp).background(OctoColors.Edge))
}

@Composable
private fun PlaySeparatelyRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    val strings = LocalOctoStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RowShape)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(strings["connect.play_separately"], style = OctoType.bodySmall, color = OctoColors.TextPrimary)
            Text(strings["connect.play_separately_note"], style = OctoType.caption, color = OctoColors.TextMuted)
        }
        OctoSwitch(checked = checked, onCheckedChange = onChange, modifier = Modifier.clearAndSetSemantics { })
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
private fun DeviceLine(
    connect: AndroidConnect,
    device: ConnectDevice,
    selfId: String,
    tap: ConnectTap,
    hint: ConnectHint,
    localPlaying: Boolean,
    playSeparately: Boolean,
    onDone: () -> Unit,
) {
    val self = device.deviceId == selfId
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
    val sounding = if (self) localPlaying else (device.online && device.playing)
    val separatePlaying = self && playSeparately && sounding
    val highlighted = lit || separatePlaying
    val litWords = if (separatePlaying) strings["connect.playing_separately"] else hintWords?.takeIf { lit }
    val subtitle = ConnectWords.subtitle(strings, device)
    val dim = !device.online && !self
    val spoken = listOfNotNull(name, strings["connect.this_device"].takeIf { self }, subtitle, litWords).joinToString(". ")
    val chips: List<Pair<String, () -> Unit>> = when (tap) {
        ConnectTap.Choose -> listOf(
            strings["connect.control"] to { connect.control(device.deviceId); onDone() },
            strings["connect.move_there"] to { connect.moveTo(device.deviceId, fromId = selfId); onDone() },
        )
        ConnectTap.None -> emptyList()
        else -> listOfNotNull(hintWords?.takeUnless { lit }?.let { words -> act?.let { words to it } })
    }
    SelectedFill(highlighted) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RowShape)
                .then(if (highlighted) Modifier.background(OctoColors.AccentSelected, RowShape) else Modifier)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = spoken },
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painterResource(platformIcon(device.platform)),
                    contentDescription = null,
                    tint = when {
                        dim -> OctoColors.TextMuted
                        sounding -> OctoColors.AccentWords
                        else -> OctoColors.TextSecondary
                    },
                    modifier = Modifier.padding(top = 1.dp).size(20.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(name, style = OctoType.bodySmall, color = if (dim) OctoColors.TextMuted else OctoColors.TextPrimary)
                        if (self) ThisDeviceBadge(strings["connect.this_device"])
                    }
                    Text(subtitle, style = OctoType.caption, color = OctoColors.TextMuted)
                    if (litWords != null) {
                        Text(litWords, style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold), color = OctoColors.AccentWords)
                    }
                }
                if (lit || sounding) {
                    Icon(
                        painterResource(OctoIcons.Check),
                        contentDescription = null,
                        tint = OctoColors.AccentWords,
                        modifier = Modifier.padding(top = 3.dp).size(14.dp),
                    )
                }
            }
            if (chips.isNotEmpty()) {
                FlowRow(
                    Modifier.padding(start = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    chips.forEach { (words, onClick) -> GlazeButton(words, onClick, size = ButtonSize.Small) }
                }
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
    val local by connect.local.collectAsStateWithLifecycle()
    val prefs by connect.settings.prefs.collectAsStateWithLifecycle()
    val moving by connect.moving.collectAsStateWithLifecycle()
    val strings = LocalOctoStrings.current
    val controlled = target?.let { id -> view.device(id)?.name?.ifBlank { null } ?: connect.remoteName() }
    val facts = devicesPill(model).takeIf { controlled == null }
    val stopReason = connect.controller.stopReason
    val separateEnabled = prefs.enabled && !prefs.pauseWhenElsewhere &&
        stopReason != ConnectStopReason.SignedOut && stopReason != ConnectStopReason.Revoked
    val separateHere = controlled == null && moving == null && local.playing && separateEnabled
    val playingHere = controlled == null && moving == null && local.playing && !separateEnabled
    val label = when {
        controlled != null -> controlled
        separateHere -> strings["connect.playing_separately"]
        playingHere -> strings["connect.this_device"]
        else -> facts?.words ?: strings["connect.this_device"]
    }
    val remote = when {
        controlled != null -> true
        separateHere -> facts?.lit == true
        playingHere -> false
        else -> facts?.lit == true
    }
    return DevicesPillWords(
        label = label,
        spoken = strings["connect.devices"] + ", " + (controlled?.let { strings["connect.controlling_device", "device" to it] } ?: label),
        remote = remote,
        platform = target?.let { view.device(it)?.platform },
    )
}

data class DevicesPillWords(val label: String, val spoken: String, val remote: Boolean, val platform: String?)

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
        StripLayout(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), gap = 12.dp) {
            Icon(painterResource(platformIcon(now?.device?.platform.orEmpty())), contentDescription = null, tint = OctoColors.AccentWords, modifier = Modifier.size(20.dp))
            Text(
                line,
                style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = OctoColors.TextPrimary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            GlazeButton(strings["connect.move_here"], connect::moveHere, size = ButtonSize.Small)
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

/**
 * The strip's icon, words, action and close in one row while the words fit beside the action (or
 * keep at least half the row), otherwise the action drops under the words so no word is broken.
 */
@Composable
internal fun StripLayout(modifier: Modifier, gap: Dp, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val (iconM, wordsM, actionM, closeM) = measurables
        val gapPx = gap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val icon = iconM.measure(loose)
        val close = closeM.measure(loose)
        val action = actionM.measure(loose)
        val width = constraints.maxWidth
        val besideAction = width - icon.width - action.width - close.width - gapPx * 3
        val stacked = besideAction < wordsM.maxIntrinsicWidth(Constraints.Infinity) && besideAction < (width - icon.width - close.width - gapPx * 2) / 2
        val wordsWidth = (if (stacked) width - icon.width - close.width - gapPx * 2 else besideAction).coerceAtLeast(0)
        val words = wordsM.measure(Constraints(maxWidth = wordsWidth))
        val wordsX = icon.width + gapPx
        if (!stacked) {
            val height = maxOf(icon.height, words.height, action.height, close.height, constraints.minHeight)
            layout(width, height) {
                icon.place(0, (height - icon.height) / 2)
                words.place(wordsX, (height - words.height) / 2)
                action.place(wordsX + wordsWidth + gapPx, (height - action.height) / 2)
                close.place(width - close.width, (height - close.height) / 2)
            }
        } else {
            val top = maxOf(words.height, close.height) + gapPx / 2
            val height = maxOf(top + action.height, constraints.minHeight)
            layout(width, height) {
                val line = top - gapPx / 2
                icon.place(0, (line - icon.height) / 2)
                words.place(wordsX, (line - words.height) / 2)
                close.place(width - close.width, (line - close.height) / 2)
                action.place(wordsX, top)
            }
        }
    }
}

/** Whether the offer strip has something to show now (it shows only while no other device is controlled). */
@Composable
fun offerShows(model: ConnectViewModel = hiltViewModel()): Boolean {
    val offer by model.connect.offer.collectAsStateWithLifecycle()
    val notice by model.connect.notice.collectAsStateWithLifecycle()
    return offer != ConnectOffer.None || notice != null
}

/**
 * The strip above the bar that says where the person's music is or was: playing on another
 * device (Move here, Control), paused or last played there (Resume), a controlled device gone
 * (Play here from its place), a move under way, or the queue the server keeps. Not now hides one
 * listening session. Titles wrap in full; the actions drop under the words when they do not fit.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfferStrip(haze: HazeState?, modifier: Modifier = Modifier, model: ConnectViewModel = hiltViewModel()) {
    val connect = model.connect
    val offer by connect.offer.collectAsStateWithLifecycle()
    val notice by connect.notice.collectAsStateWithLifecycle()
    val strings = LocalOctoStrings.current
    val unnamed = strings["connect.devices"]
    val words = OfferWords.of(strings, offer, unnamed)
    val noticeWords = notice?.let { ConnectWords.notice(strings, it, connect.deviceName()) }
    LaunchedEffect(words?.kind) { words?.kind?.let(connect::stripShownFor) }
    if (words == null && noticeWords == null) return
    val cover = when (val shown = offer) {
        is ConnectOffer.Playing -> shown.place.current?.coverArtId
        is ConnectOffer.Resume -> shown.place.current?.coverArtId
        is ConnectOffer.Saved -> shown.saved.coverArtId
        else -> null
    }
    val platform = when (val shown = offer) {
        is ConnectOffer.Playing -> shown.place.platform
        is ConnectOffer.Resume -> shown.place.platform
        else -> ""
    }
    FloatingGlaze(haze, modifier.fillMaxWidth().semantics { stripNode = true }, shape = StripShape, film = PopupFilm, frost = PopupFrost, halo = true) {
        StripLayout(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), gap = 12.dp) {
            if (cover != null) {
                Artwork(connect.art(cover), 40.dp, shape = RoundedCornerShape(8.dp), rim = false)
            } else {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    when (offer) {
                        is ConnectOffer.Moving -> Spinner(size = 18.dp, color = OctoColors.AccentWords)
                        else -> Icon(octoIcon(platformIcon(platform)), contentDescription = null, tint = OctoColors.AccentWords, modifier = Modifier.size(20.dp))
                    }
                }
            }
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                words?.let {
                    Text(it.title, style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = OctoColors.TextPrimary)
                    it.detail?.let { detail -> Text(detail, style = OctoType.caption, color = OctoColors.TextSecondary) }
                }
                noticeWords?.let { Text(it, style = OctoType.caption, color = OctoColors.TextSecondary) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                words?.action?.let { GlazeButton(it, if (offer is ConnectOffer.Moving) connect::stripCancel else connect::stripTap, size = ButtonSize.Small) }
                val place = (offer as? ConnectOffer.Playing)?.place
                if (place != null && words?.second != null) GlazeButton(words.second, { connect.stripControl(place) }, size = ButtonSize.Small)
            }
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = { if (words == null || offer is ConnectOffer.Moving) connect.stripNoticeSeen() else connect.stripNotNow() })
                    .semantics { contentDescription = words?.close ?: strings["connect.not_now"] },
                contentAlignment = Alignment.Center,
            ) {
                Icon(octoIcon(OctoIcons.Close), contentDescription = null, tint = OctoColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Marks the offer strip's node, so tests find it on every page. */
val StripNodeKey = SemanticsPropertyKey<Boolean>("OfferStrip")
private var SemanticsPropertyReceiver.stripNode by StripNodeKey

/** The Devices button a tab's title row carries, so where music plays is one tap away from every tab. */
@Composable
fun DevicesButton(compact: Boolean = false, model: ConnectViewModel = LocalConnectModel.current ?: hiltViewModel<ConnectViewModel>()) {
    val connect = model.connect
    val supported by connect.supported.collectAsStateWithLifecycle()
    if (!supported) return
    var open by remember { mutableStateOf(false) }
    val strings = LocalOctoStrings.current
    val pill = devicesPill(model)
    DevicesPopup(open, onDismiss = { open = false })
    Row(
        Modifier
            .heightIn(min = if (compact) 48.dp else 44.dp)
            .then(if (compact) Modifier.widthIn(min = 48.dp) else Modifier)
            .clip(CircleShape)
            .clickable(role = Role.Button) { open = true }
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(strings["connect.devices"], pill?.words).joinToString(", ") }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val ink = if (pill?.lit == true) OctoColors.AccentWords else OctoColors.TextSecondary
        Icon(octoIcon(OctoIcons.SpeakerGroup), contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        if (!compact) pill?.let { Text(it.words, style = OctoType.caption.copy(fontWeight = FontWeight.SemiBold), color = ink, modifier = Modifier.widthIn(max = 160.dp)) }
    }
}

/** The lit words the Devices pill and button show, from the facts only. */
@Composable
fun devicesPill(model: ConnectViewModel = hiltViewModel()): PillWords? {
    val connect = model.connect
    val view by connect.view.collectAsStateWithLifecycle()
    val moving by connect.moving.collectAsStateWithLifecycle()
    val strings = LocalOctoStrings.current
    val status by connect.status.collectAsStateWithLifecycle()
    if (status != ConnectStatus.Online) return null
    return OfferWords.pill(strings, moving, view.places, view.selfBaseDeviceId.ifEmpty { null }, view.activeDeviceId, strings["connect.devices"])
}

/** The Earlier group in Devices: every other install's place that is not live, with Resume here. */
@Composable
private fun EarlierGroup(connect: AndroidConnect, onDone: () -> Unit) {
    val earlier by connect.earlier.collectAsStateWithLifecycle()
    if (earlier.isEmpty()) return
    val strings = LocalOctoStrings.current
    val minute by minuteClock()
    val now = remember(minute, earlier) { connect.serverNow() }
    SubtleDivider()
    SectionTitle(strings["connect.earlier"])
    earlier.forEach { place ->
        val song = place.current?.title.orEmpty()
        val line = listOf(song, ConnectWords.place(place.positionMs), ConnectWords.age(strings, now - place.playedAtServerMs)).filter { it.isNotBlank() }.joinToString(" · ")
        Column(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(octoIcon(platformIcon(place.platform)), contentDescription = null, tint = OctoColors.TextMuted, modifier = Modifier.padding(top = 1.dp).size(20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(place.name.ifBlank { strings["connect.devices"] }, style = OctoType.bodySmall, color = OctoColors.TextPrimary)
                    Text(line, style = OctoType.caption, color = OctoColors.TextMuted)
                }
            }
            Box(Modifier.padding(start = 32.dp)) {
                GlazeButton(strings["connect.resume_here"], { connect.takeEarlier(place); onDone() }, size = ButtonSize.Small)
            }
        }
    }
}

/** A count that steps once a minute while shown, so ages read beside it stay current. */
@Composable
private fun minuteClock(): State<Int> {
    val minute = remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(MINUTE_MS)
            minute.intValue += 1
        }
    }
    return minute
}

private const val MINUTE_MS = 60_000L

/** The room the strip takes above the bar, given its measured height. */
fun stripSpace(heightDp: Dp): Dp = if (heightDp > 0.dp) heightDp + StripGap else 0.dp

val StripGap = 8.dp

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
