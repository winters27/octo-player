// Octo Connect on the desktop's screen: the Devices button and its pop-up of the person's devices
// in its four states, the strip above the player while another device is controlled, the player
// bar showing that device, and its queue in the side panel.
package app.winters.octo.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import app.winters.octo.connect.ConnectChoice
import app.winters.octo.connect.ConnectHint
import app.winters.octo.connect.ConnectListState
import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.ConnectStopReason
import app.winters.octo.connect.ConnectTap
import app.winters.octo.connect.RemotePlayback
import app.winters.octo.design.AccentAction
import app.winters.octo.design.BarPopupGap
import app.winters.octo.design.PopupGap
import app.winters.octo.design.clearOfBar
import app.winters.octo.design.ControlHeight
import app.winters.octo.design.Corner
import app.winters.octo.design.DesktopType
import app.winters.octo.design.FloatingGlaze
import app.winters.octo.design.FocusRing
import app.winters.octo.design.FrameSize
import app.winters.octo.design.GlazeChip
import app.winters.octo.design.Glyph
import app.winters.octo.design.IconAction
import app.winters.octo.design.IconSize
import app.winters.octo.design.IslandFilm
import app.winters.octo.design.IslandFrost
import app.winters.octo.design.IslandSaturation
import app.winters.octo.design.LineSlider
import app.winters.octo.design.MenuRow
import app.winters.octo.design.MenuSeparator
import app.winters.octo.design.MenuShape
import app.winters.octo.design.MenuTitle
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoInk
import app.winters.octo.design.OctoSwitch
import app.winters.octo.design.Scrubber
import app.winters.octo.design.ScrubberState
import app.winters.octo.design.scrubberBarHeight
import app.winters.octo.design.Space
import app.winters.octo.design.Spinner
import app.winters.octo.design.TextAction
import app.winters.octo.design.Txt
import app.winters.octo.design.hoverLift
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.connect.ConnectWords
import app.winters.octo.desktop.connect.devicesWords
import app.winters.octo.desktop.library.Cover
import app.winters.octo.desktop.library.lengthText
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.server.resumeSourceName
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectRepeat
import app.winters.octo.subsonic.ConnectTrackKind
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun DevicesButton(app: AppState, size: Dp = ControlHeight.M, iconSize: Dp = IconSize.Toolbar, tint: Color = OctoColors.TextPrimary, inBar: Boolean = true) {
    val supported by app.connect.supported.collectAsState()
    if (!supported) return
    val target by app.connect.target.collectAsState()
    val view by app.connect.view.collectAsState()
    val moving by app.connect.moving.collectAsState()
    val strings = LocalOctoStrings.current
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    val controlled = target?.let { view.device(it)?.name }
    val words = devicesWords(view, moving)
    val label = controlled?.let { strings["connect.controlling_device", "device" to it] } ?: words?.let { strings[it.key, "device" to it.device] } ?: strings["connect.devices"]
    val elsewhere = words?.lit == true
    Box(Modifier.onGloballyPositioned { anchor = it.windowRect() }) {
        IconAction(
            OctoIcons.Devices,
            label,
            {
                val from = if (inBar) anchor.clearOfBar(app.barBlock) else anchor
                app.popups.showUnder(from, width = FrameSize.DevicesMenu, gap = if (inBar) BarPopupGap else PopupGap) { close -> DevicesMenu(app, close) }
            },
            size = size,
            iconSize = iconSize,
            active = target != null || elsewhere,
            tint = tint,
        )
    }
}

@Composable
fun ColumnScope.DevicesMenu(app: AppState, close: () -> Unit) {
    val connect = app.connect
    val status by connect.status.collectAsState()
    val view by connect.view.collectAsState()
    val target by connect.target.collectAsState()
    val local by app.player.state.collectAsState()
    val settings by app.settings.state.collectAsState()
    val earlier by connect.earlier.collectAsState()
    val strings = LocalOctoStrings.current
    val focus = LocalFocusManager.current
    val state = ConnectChoice.listState(view, settings.playback.connect.enabled, status, connect.controller.stopReason)
    val playSeparately = !settings.playback.connect.pauseWhenElsewhere
    val toggleSeparate: (Boolean) -> Unit = { separate ->
        app.settings.update {
            it.copy(playback = it.playback.copy(connect = it.playback.connect.copy(pauseWhenElsewhere = !separate)))
        }
    }
    Column(
        Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val direction = when (event.key) {
                Key.MoveHome -> FocusDirection.Previous
                Key.MoveEnd -> FocusDirection.Next
                else -> return@onPreviewKeyEvent false
            }
            var steps = 0
            while (steps < EDGE_STEPS_MAX && focus.moveFocus(direction)) steps++
            true
        },
    ) {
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
                    MenuSeparator()
                    PlaySeparatelyMenuRow(checked = playSeparately, onChange = toggleSeparate)
                }
            }
            is ConnectListState.Devices -> {
                val activeOther = state.active?.takeIf { it.deviceId != view.selfDeviceId && it.online }
                val playingOther = activeOther?.takeIf { it.playing } ?: state.others.firstOrNull { it.online && it.playing }
                val heading = when {
                    local.playing && playSeparately -> strings["connect.playing_separately"]
                    local.playing -> strings["connect.playing_here"]
                    playingOther != null -> strings["connect.playing_on", "device" to playingOther.name]
                    activeOther?.current != null -> strings["connect.paused_on", "device" to activeOther.name]
                    else -> strings["connect.ready_here"]
                }
                DevicesHeading(strings["connect.octo_devices"], heading)
                MenuSeparator()
                listOfNotNull(state.self).plus(state.others).forEach { device ->
                    val choice = ConnectChoice.forRow(device, view.selfDeviceId, view.activeDeviceId, local.playing, target)
                    DeviceRow(app, device, view.selfDeviceId, choice.tap, choice.hint, local.playing, playSeparately, close)
                }
                if (state.alone && earlier.isEmpty()) {
                    Txt(strings["connect.alone"], DesktopType.meta, OctoColors.TextMuted, Modifier.padding(horizontal = Space.Xl, vertical = Space.M), maxLines = Int.MAX_VALUE)
                }
                MenuSeparator()
                PlaySeparatelyMenuRow(checked = playSeparately, onChange = toggleSeparate)
                if (earlier.isNotEmpty()) {
                    MenuSeparator()
                    Txt(strings["connect.earlier"], DesktopType.label, OctoColors.TextMuted, Modifier.padding(horizontal = Space.Xl, vertical = Space.S).semantics { heading() })
                    earlier.forEach { place -> EarlierRow(app, place, close) }
                }
                if (target != null) {
                    MenuSeparator()
                    MenuRow(strings["connect.stop_controlling"], { connect.stopControlling(); close() }, OctoIcons.Close)
                }
            }
        }
    }
}

@Composable
private fun PlaySeparatelyMenuRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    val strings = LocalOctoStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.S)
            .heightIn(min = ControlHeight.L)
            .hoverLift(Corner.RowShape)
            .toggleable(value = checked, interactionSource = null, indication = FocusRing(Corner.RowShape), role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 10.dp, vertical = Space.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
            Txt(strings["connect.play_separately"], DesktopType.tableTitle, OctoColors.TextPrimary, maxLines = Int.MAX_VALUE)
            Txt(strings["connect.play_separately_note"], DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
        }
        OctoSwitch(checked, onChange, Modifier.focusProperties { canFocus = false }.semantics { hideFromAccessibility() })
    }
}

private const val EDGE_STEPS_MAX = 64

@Composable
private fun DevicesHeading(title: String, line: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.Xl, vertical = Space.M), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
        Txt(title, DesktopType.emphasis, OctoColors.TextPrimary, Modifier.semantics { heading() })
        Txt(line, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
    }
}

// A state with no devices to list: what it is, why, and the one thing to do about it.
@Composable
private fun DevicesNote(title: String, detail: String, action: String? = null, waiting: Boolean = false, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.Xl, vertical = Space.L), verticalArrangement = Arrangement.spacedBy(Space.S)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.M)) {
            if (waiting) Spinner(size = IconSize.Table, color = OctoColors.TextSecondary)
            Txt(title, DesktopType.emphasis, OctoColors.TextPrimary, Modifier.weight(1f, fill = false).semantics { heading() }, maxLines = Int.MAX_VALUE)
        }
        Txt(detail, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
        if (action != null) Box(Modifier.padding(top = Space.Xs)) { AccentAction(action, onAction) }
    }
}

private fun platformIcon(platform: String): ImageVector = when (platform) {
    "android", "ios" -> OctoIcons.Device
    "web" -> OctoIcons.Globe
    "desktop" -> OctoIcons.System
    else -> OctoIcons.Devices
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceRow(
    app: AppState,
    device: ConnectDevice,
    selfId: String,
    tap: ConnectTap,
    hint: ConnectHint,
    localPlaying: Boolean,
    playSeparately: Boolean,
    close: () -> Unit,
) {
    val self = device.deviceId == selfId
    val strings = LocalOctoStrings.current
    val connect = app.connect
    val name = device.name.ifBlank { strings["connect.this_device"] }
    val act: (() -> Unit)? = when (tap) {
        ConnectTap.Control -> ({ connect.control(device.deviceId); app.fullPlayer = false; close() })
        ConnectTap.MoveThere -> ({ connect.moveTo(device.deviceId); close() })
        ConnectTap.MoveHere -> ({ connect.moveHere(); close() })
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
    val subtitle = ConnectWords.subtitle(strings, device)
    val dim = !device.online && !self
    val lit = hint == ConnectHint.Controlling || hint == ConnectHint.PlayingHere
    val sounding = if (self) localPlaying else (device.online && device.playing)
    val separatePlaying = self && playSeparately && sounding
    val litWords = if (separatePlaying) strings["connect.playing_separately"] else hintWords?.takeIf { lit }
    val spoken = listOfNotNull(name, strings["connect.this_device"].takeIf { self }, subtitle, litWords).joinToString(". ")
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.S)
            .heightIn(min = ControlHeight.L)
            .padding(horizontal = 10.dp, vertical = Space.M),
        verticalArrangement = Arrangement.spacedBy(Space.S),
    ) {
        Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = spoken },
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(Space.L),
        ) {
            val iconTint = when {
                dim -> OctoColors.TextMuted
                sounding -> OctoColors.AccentWords
                else -> OctoColors.TextPrimary
            }
            Glyph(platformIcon(device.platform), Modifier.padding(top = Space.Xxs), size = IconSize.Toolbar, tint = iconTint)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.S), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
                    Txt(name, DesktopType.tableTitle, if (dim) OctoColors.TextMuted else OctoColors.TextPrimary, maxLines = Int.MAX_VALUE)
                    if (self) ThisDeviceBadge(strings["connect.this_device"])
                }
                Txt(subtitle, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
                if (litWords != null) Txt(litWords, DesktopType.meta, OctoColors.AccentWords, maxLines = Int.MAX_VALUE)
            }
            if (lit || sounding) {
                Glyph(OctoIcons.Check, Modifier.padding(top = Space.Xxs), size = IconSize.Inline, tint = OctoColors.AccentWords)
            }
        }
        val chips: List<Pair<String, () -> Unit>> = when (tap) {
            ConnectTap.Choose -> listOf(
                strings["connect.control"] to { connect.control(device.deviceId); app.fullPlayer = false; close() },
                strings["connect.move_there"] to { connect.moveTo(device.deviceId, fromId = selfId); close() },
            )
            ConnectTap.None -> emptyList()
            else -> listOfNotNull(hintWords?.takeUnless { lit }?.let { words -> act?.let { words to it } })
        }
        if (chips.isNotEmpty()) {
            FlowRow(
                Modifier.padding(start = IconSize.Toolbar + Space.L),
                horizontalArrangement = Arrangement.spacedBy(Space.S),
                verticalArrangement = Arrangement.spacedBy(Space.S),
            ) {
                chips.forEach { (words, onClick) -> GlazeChip(words, selected = false, onClick = onClick) }
            }
        }
    }
}

@Composable
private fun ThisDeviceBadge(words: String) {
    Box(Modifier.padding(top = Space.Xxs)) {
        Txt(words, DesktopType.label, OctoColors.TagWords, Modifier.background(OctoColors.TagFill, CircleShape).padding(horizontal = Space.S, vertical = Space.Xxs))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EarlierRow(app: AppState, place: ConnectPlace, close: () -> Unit) {
    val strings = LocalOctoStrings.current
    val name = place.name.ifBlank { strings["connect.devices"] }
    val song = place.current?.let { it.stationName ?: it.title }.orEmpty()
    val age = ConnectWords.age(strings, app.connect.serverNow() - place.playedAtServerMs)
    val detail = listOf(song, ConnectWords.place(place.positionMs), age).filter { it.isNotBlank() }.joinToString(" · ")
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.S).heightIn(min = ControlHeight.L).padding(horizontal = 10.dp, vertical = Space.M),
        verticalArrangement = Arrangement.spacedBy(Space.S),
    ) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "$name. $detail" }, verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Space.L)) {
            Glyph(platformIcon(place.platform), Modifier.padding(top = Space.Xxs), size = IconSize.Toolbar, tint = OctoColors.TextMuted)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
                Txt(name, DesktopType.tableTitle, OctoColors.TextPrimary, maxLines = Int.MAX_VALUE)
                Txt(detail, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE)
            }
        }
        FlowRow(Modifier.padding(start = IconSize.Toolbar + Space.L), horizontalArrangement = Arrangement.spacedBy(Space.S)) {
            GlazeChip(strings["connect.resume_here"], selected = false, onClick = { app.connect.offers.takeEarlier(place); close() })
        }
    }
}

/** The bar's words with nothing loaded here: "Playing on {device}" while another device plays and the strip does not say so. */
@Composable
fun idleBarWords(app: AppState): String? {
    val view by app.connect.view.collectAsState()
    val offer by app.connect.offer.collectAsState()
    if (offer is ConnectOffer.Playing) return null
    val words = devicesWords(view, null)?.takeIf { it.lit } ?: return null
    return LocalOctoStrings.current[words.key, "device" to words.device]
}

@Composable
fun RemoteBanner(app: AppState, backdrop: HazeState?, modifier: Modifier = Modifier) {
    val target by app.connect.target.collectAsState()
    if (target == null) {
        OfferStrip(app, backdrop, modifier)
        return
    }
    val now by app.connect.remoteNow.collectAsState()
    val strings = LocalOctoStrings.current
    val device = now?.device
    val name = device?.name?.ifBlank { null } ?: strings["connect.devices"]
    val line = if (now?.reconnecting == true) strings["connect.controlling_reconnecting", "device" to name] else strings["connect.controlling_device", "device" to name]
    StripGlaze(app, backdrop, modifier) {
        Row(
            Modifier.fillMaxWidth().align(Alignment.Center).padding(start = Space.L, end = Space.Xs, top = Space.Xs, bottom = Space.Xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.M),
        ) {
            Glyph(OctoIcons.Devices, size = IconSize.Table, tint = OctoColors.AccentWords)
            Txt(line, DesktopType.tableTitle, OctoColors.TextPrimary, Modifier.weight(1f).semantics { contentDescription = line }, maxLines = Int.MAX_VALUE)
            GlazeChip(strings["connect.move_here"], selected = false, onClick = { app.connect.moveHere() })
            IconAction(OctoIcons.Close, strings["connect.stop_controlling"], { app.connect.stopControlling() }, size = ControlHeight.S, iconSize = IconSize.Table)
        }
    }
}

// The strip's glass over the player, measured so the page, notices and pill keep clear of it.
@Composable
private fun StripGlaze(app: AppState, backdrop: HazeState?, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val density = LocalDensity.current
    DisposableEffect(Unit) {
        onDispose {
            app.remoteBannerBounds = null
            app.stripHeight = null
        }
    }
    FloatingGlaze(
        backdrop,
        modifier.graphicsLayer().heightIn(min = FrameSize.RemoteBanner).onGloballyPositioned {
            app.remoteBannerBounds = it.windowRect()
            app.stripHeight = with(density) { it.size.height.toDp() }
        },
        shape = MenuShape,
        film = IslandFilm,
        frost = IslandFrost,
        saturation = IslandSaturation,
        halo = true,
        seesAll = true,
        content = content,
    )
}

/** What the strip shows for an offer: its words, the song line, its picture and its actions. */
private class StripLook(
    val title: String,
    val detail: String?,
    val cover: String?,
    val icon: ImageVector?,
    val waiting: Boolean,
    val actions: List<Pair<String, () -> Unit>>,
    val dismiss: (() -> Unit)?,
)

@Composable
private fun stripLook(app: AppState, offer: ConnectOffer, serverNow: Long): StripLook? {
    val strings = LocalOctoStrings.current
    val view by app.connect.view.collectAsState()
    val connect = app.connect
    val offers = connect.offers
    fun songLine(place: ConnectPlace) = place.current?.let { now ->
        val song = now.stationName ?: now.title
        if (place.live && place.playing) listOf(song, now.artist).filter { it.isNotBlank() }.joinToString(" · ")
        else strings["connect.song_at", "song" to song, "place" to ConnectWords.place(place.positionMs)]
    }
    fun withAge(words: String, ageMs: Long?) = if (ageMs == null) words else "$words · ${ConnectWords.age(strings, ageMs)}"
    val notNow = strings["connect.not_now"]
    return when (offer) {
        ConnectOffer.None -> null
        is ConnectOffer.Moving -> StripLook(
            title = ConnectWords.movingTitle(strings, offer),
            detail = null, cover = null, icon = OctoIcons.Devices, waiting = true,
            actions = if (offer.name == null) listOf(strings["action.cancel"] to { offers.cancelStart() }) else emptyList(),
            dismiss = null,
        )
        is ConnectOffer.Lost -> {
            val lost = offer.lost
            val name = lost.name.ifBlank { strings["connect.devices"] }
            val place = lost.positionMs?.let(ConnectWords::place)
            StripLook(
                title = strings["connect.device_offline", "device" to name],
                detail = lost.title?.let { song -> place?.let { strings["connect.song_at", "song" to song, "place" to it] } ?: song },
                cover = null,
                icon = OctoIcons.Devices,
                waiting = false,
                actions = if (lost.canPlayHere && place != null) listOf(strings["connect.play_here_from", "place" to place] to { offers.tap(); Unit }) else emptyList(),
                dismiss = { offers.notNow() },
            )
        }
        is ConnectOffer.Playing -> StripLook(
            title = strings["connect.playing_on", "device" to offer.place.name],
            detail = songLine(offer.place),
            cover = offer.place.current?.coverArtId,
            icon = null,
            waiting = false,
            actions = listOfNotNull(
                strings["connect.move_here"] to { offers.tap(); Unit },
                offer.place.deviceId?.let { id -> strings["connect.control"] to { connect.control(id) } },
            ),
            dismiss = { offers.notNow() },
        )
        is ConnectOffer.Resume -> StripLook(
            title = withAge(strings[if (offer.live) "connect.paused_on" else "connect.last_played_on", "device" to offer.place.name], offer.ageMs),
            detail = songLine(offer.place),
            cover = offer.place.current?.coverArtId,
            icon = null,
            waiting = false,
            actions = listOf(strings["connect.resume"] to { offers.tap(); Unit }, notNow to { offers.notNow() }),
            dismiss = null,
        )
        is ConnectOffer.Saved -> {
            val saved = offer.saved
            val from = resumeSourceName(saved.trackId, saved.changedBy, view.others)
            StripLook(
                title = withAge(from?.let { strings["connect.last_played_on", "device" to it] } ?: strings["connect.last_played_elsewhere"], serverNow - saved.changedMs),
                detail = listOf(saved.title, saved.artist).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { null },
                cover = saved.coverArtId,
                icon = null,
                waiting = false,
                actions = listOf(strings["connect.resume"] to { offers.tap(); Unit }, notNow to { offers.notNow() }),
                dismiss = null,
            )
        }
    }
}

// The strip over the player while nothing is controlled: where the person's music is or was, with
// the one tap that takes it here, a move on its way, or a controlled device that went away. The
// words wrap fully; the actions sit beside them when they fit and under them when they do not.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfferStrip(app: AppState, backdrop: HazeState?, modifier: Modifier) {
    val offer by app.connect.offer.collectAsState()
    val notice by app.connect.offerNotice.collectAsState()
    val strings = LocalOctoStrings.current
    val shown = LocalWindowShown.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(shown, offer) {
        if (!shown || offer == ConnectOffer.None) return@LaunchedEffect
        nowMs = System.currentTimeMillis()
        while (true) {
            delay(AGE_TICK_MS)
            nowMs = System.currentTimeMillis()
        }
    }
    val serverNow = remember(nowMs, offer) { app.connect.serverNow() }
    val look = stripLook(app, offer, serverNow)
    val said = notice?.let { ConnectWords.offerNotice(strings, it, app.connect.deviceName()) }
    if (look == null && said == null) return
    val spoken = listOfNotNull(look?.title, look?.detail, said).joinToString(". ")
    StripGlaze(app, backdrop, modifier) {
        Row(
            Modifier.fillMaxWidth().align(Alignment.Center).padding(start = Space.M, end = Space.Xs, top = Space.S, bottom = Space.S),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.M),
        ) {
            val icon = look?.icon
            when {
                look != null && icon == null ->
                    Cover(look.cover, Modifier.size(FrameSize.RemoteBanner), shape = Corner.ArtSShape, placeholder = OctoIcons.Songs, side = FrameSize.RemoteBanner)
                look?.waiting == true -> Spinner(size = IconSize.Table, color = OctoColors.AccentWords)
                else -> Glyph(icon ?: OctoIcons.Devices, size = IconSize.Table, tint = OctoColors.AccentWords)
            }
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(Space.S),
            ) {
                Column(Modifier.semantics(mergeDescendants = true) { contentDescription = spoken }, verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
                    look?.let { Txt(it.title, DesktopType.tableTitle, OctoColors.TextPrimary, maxLines = Int.MAX_VALUE) }
                    look?.detail?.let { Txt(it, DesktopType.meta, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE) }
                    said?.let { Txt(it, DesktopType.meta, OctoColors.TextMuted, maxLines = Int.MAX_VALUE) }
                }
                val actions = look?.actions.orEmpty()
                if (actions.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.S), verticalAlignment = Alignment.CenterVertically) {
                        actions.forEach { (words, onClick) -> GlazeChip(words, selected = false, onClick = onClick) }
                    }
                }
            }
            val dismiss = look?.dismiss ?: if (look == null) app.connect.offers::clearNotice else null
            if (dismiss != null) IconAction(OctoIcons.Close, strings["connect.not_now"], dismiss, size = ControlHeight.S, iconSize = IconSize.Table)
        }
    }
}

private const val AGE_TICK_MS = 60_000L

@Composable
internal fun RemoteBarContent(app: AppState, now: RemotePlayback, compact: Boolean) {
    val device = now.device
    val current = device.current
    val radio = current?.kind == ConnectTrackKind.RADIO
    val strings = LocalOctoStrings.current
    Row(Modifier.fillMaxSize().graphicsLayer().padding(horizontal = Space.L), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.L)) {
        Cover(current?.coverArtId, Modifier.size(FrameSize.PlayerThumb), shape = Corner.ArtMShape, placeholder = if (radio) OctoIcons.Radio else OctoIcons.Songs, retry = true, side = FrameSize.PlayerThumb)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.Xs)) {
                        if (current == null) {
                            Txt(strings["connect.idle"], DesktopType.emphasis, OctoColors.TextMuted)
                        } else {
                            Txt(if (radio) current.stationName ?: current.title else current.title, DesktopType.emphasis, OctoColors.TextPrimary)
                            Txt(if (radio) strings["connect.playing_on", "device" to device.name] else current.artist, DesktopType.meta, OctoColors.TextSecondary)
                        }
                    }
                }
                RemoteTransport(app, now, radio)
                if (compact) {
                    RemoteUtility(app, now)
                } else {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { RemoteUtility(app, now) }
                }
            }
            if (!radio) RemoteProgress(app, now)
        }
    }
}

@Composable
private fun RemoteTransport(app: AppState, now: RemotePlayback, radio: Boolean) {
    val connect = app.connect
    val device = now.device
    val loaded = device.current != null && !now.reconnecting
    val strings = LocalOctoStrings.current
    Row(Modifier.padding(horizontal = Space.M), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.Xs)) {
        if (!radio) IconAction(OctoIcons.Shuffle, strings["player.shuffle"], { connect.setShuffle(!device.shuffle) }, size = ControlHeight.M, iconSize = IconSize.Toolbar, toggled = device.shuffle, filledWhenOn = true, enabled = loaded)
        IconAction(OctoIcons.Previous, strings["player.previous"], connect::previous, size = ControlHeight.L, iconSize = IconSize.Transport, enabled = loaded)
        PlayButton(device.playing, enabled = loaded, size = PlayTarget, glyph = IconSize.Lead, waiting = device.buffering, stop = radio) { connect.togglePlay() }
        IconAction(OctoIcons.Next, strings["player.next"], connect::next, size = ControlHeight.L, iconSize = IconSize.Transport, enabled = loaded)
        if (!radio) {
            val repeat = device.repeat
            IconAction(
                if (repeat == ConnectRepeat.ONE) OctoIcons.RepeatOne else OctoIcons.Repeat,
                when (repeat) {
                    ConnectRepeat.ALL -> strings["player.repeat_all"]
                    ConnectRepeat.ONE -> strings["player.repeat_one"]
                    else -> strings["player.repeat"]
                },
                connect::cycleRepeat,
                size = ControlHeight.M,
                iconSize = IconSize.Toolbar,
                toggled = repeat != ConnectRepeat.OFF,
                filledWhenOn = true,
                enabled = loaded,
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun RemoteUtility(app: AppState, now: RemotePlayback) {
    val device = now.device
    val silent = device.muted || (device.volume ?: 0f) <= 0f
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    val volumeWords = remoteVolumeWords(LocalOctoStrings.current, device)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.Xxs), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .onGloballyPositioned { anchor = it.windowRect() }
                .onPointerEvent(PointerEventType.Scroll) { event ->
                    val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    if (dy != 0f) app.stepVolume(-dy * 0.05f)
                },
        ) {
            IconAction(
                if (silent) OctoIcons.VolumeDown else OctoIcons.VolumeUp,
                volumeWords,
                { app.popups.showUnder(anchor.clearOfBar(app.barBlock), width = FrameSize.Menu, gap = BarPopupGap) { _ -> RemoteVolumeMenu(app) } },
                size = ControlHeight.M,
                iconSize = IconSize.Toolbar,
                enabled = device.capabilities.canControlVolume && !now.reconnecting,
            )
        }
        DevicesButton(app)
    }
}

@Composable
private fun ColumnScope.RemoteVolumeMenu(app: AppState) {
    val now by app.connect.remoteNow.collectAsState()
    val device = now?.device ?: return
    val strings = LocalOctoStrings.current
    val silent = device.muted || (device.volume ?: 0f) <= 0f
    MenuTitle(remoteVolumeWords(strings, device))
    LineSlider(
        fraction = { app.connect.remoteNow.value?.device?.let { if (it.muted) 0f else it.volume ?: 0f } ?: 0f },
        onSeek = app::setVolume,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.M),
        live = true,
        label = strings["connect.device_volume", "device" to device.name],
    )
    MenuRow(strings[if (silent) "connect.unmute" else "connect.mute"], { app.setMuted(!silent) }, if (silent) OctoIcons.VolumeUp else OctoIcons.VolumeDown)
}

private fun remoteVolumeWords(strings: app.winters.octo.i18n.OctoCatalog, device: ConnectDevice): String {
    val silent = device.muted || (device.volume ?: 0f) <= 0f
    return if (silent) strings["connect.device_muted", "device" to device.name] else "${device.name} · ${((device.volume ?: 0f) * 100).roundToInt()}%"
}

@Composable
private fun RemoteProgress(app: AppState, now: RemotePlayback) {
    val duration = now.device.current?.durationMs ?: 0L
    val shown = LocalWindowShown.current
    val position = remember { mutableLongStateOf(now.positionMs) }
    LaunchedEffect(now, shown) {
        if (!shown) return@LaunchedEffect
        position.longValue = app.connect.remote.snapshot()?.positionMs ?: now.positionMs
        while (now.device.playing && !now.reconnecting && shown) {
            delay(REMOTE_TICK_MS)
            position.longValue = app.connect.remote.snapshot()?.positionMs ?: position.longValue
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.M)) {
        RemoteElapsedText(position)
        if (duration > 0) {
            Scrubber(
                fraction = { position.value.toFloat() / duration },
                onSeek = { fraction ->
                    remoteSeekTarget(fraction, duration)?.let { target ->
                        position.longValue = target
                        app.connect.seekTo(target)
                    }
                },
                modifier = Modifier.weight(1f).graphicsLayer(),
            )
        } else {
            Box(Modifier.weight(1f).height(scrubberBarHeight(ScrubberState.Rest)).background(OctoInk.Quaternary, CircleShape))
        }
        Txt(remoteTotalText(duration), RemoteTimeStyle, OctoColors.TextMuted, Modifier.width(RemoteTimeWidth), align = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun RemoteElapsedText(position: State<Long>) {
    val second by remember(position) { derivedStateOf { (position.value / 1000).toInt() } }
    Txt(lengthText(second).ifEmpty { "0:00" }, RemoteTimeStyle, OctoColors.TextMuted, Modifier.width(RemoteTimeWidth).graphicsLayer())
}

/** Where a click on the remote scrubber sends the other device; nothing while its length is unknown. */
internal fun remoteSeekTarget(fraction: Float, durationMs: Long): Long? =
    if (durationMs > 0) (fraction.coerceIn(0f, 1f) * durationMs).toLong() else null

/** The remote song's length under the scrubber; blank while unknown, never "0:00". */
internal fun remoteTotalText(durationMs: Long): String =
    if (durationMs > 0) lengthText((durationMs / 1000).toInt()) else ""

private const val REMOTE_TICK_MS = 250L
private val RemoteTimeStyle = DesktopType.meta.copy(fontFeatureSettings = "tnum")
private val RemoteTimeWidth = Space.Wide + Space.S

@Composable
fun RemoteQueueList(app: AppState, now: RemotePlayback, modifier: Modifier = Modifier) {
    val strings = LocalOctoStrings.current
    val rows = now.rows
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.M), verticalAlignment = Alignment.CenterVertically) {
            Txt(strings["connect.playing_on", "device" to now.device.name], DesktopType.tableTitle, OctoColors.TextSecondary, Modifier.weight(1f), maxLines = Int.MAX_VALUE)
            if (now.rowIndex >= 0 && now.rowIndex < rows.lastIndex) TextAction(strings["action.clear"], { app.connect.clearUpcoming() }, insetY = Space.Xs)
        }
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(rows, key = { _, row -> row.index }) { i, row ->
                val playing = i == now.rowIndex
                val upcoming = now.rowIndex in 0 until i
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.S)
                        .hoverLift(Corner.RowShape)
                        .clickable(interactionSource = null, indication = FocusRing(Corner.RowShape), role = Role.Button) { app.connect.jumpTo(i) }
                        .padding(horizontal = Space.M, vertical = Space.S),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.M),
                ) {
                    Cover(row.coverArtId, Modifier.size(FrameSize.PlaylistCover), shape = Corner.ArtSShape, placeholder = OctoIcons.Songs, side = FrameSize.PlaylistCover)
                    Column(Modifier.weight(1f)) {
                        Txt(row.title.ifEmpty { row.trackId.orEmpty() }, DesktopType.tableTitle, if (playing) OctoColors.AccentWords else OctoColors.TextPrimary, maxLines = 2)
                        if (row.artist.isNotEmpty()) Txt(row.artist, DesktopType.meta, OctoColors.TextMuted)
                    }
                    if (upcoming) IconAction(OctoIcons.Close, strings["action.remove"], { app.connect.removeRow(i) }, size = ControlHeight.S, iconSize = IconSize.Table, tint = OctoColors.TextSecondary)
                }
            }
        }
    }
}
