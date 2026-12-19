package app.winters.octo.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.BetweenSongs
import app.winters.octo.playback.FadeCurve
import app.winters.octo.playback.curveRowLook
import app.winters.octo.playback.detail
import app.winters.octo.playback.fadeInGain
import app.winters.octo.playback.fadeOutGain
import app.winters.octo.playback.label
import app.winters.octo.playback.ResumeWindow
import app.winters.octo.playback.effectiveResumeWindow
import app.winters.octo.playback.resumeWindowWords
import app.winters.octo.playback.speedLabel
import app.winters.octo.player.BetweenSongsChange
import app.winters.octo.player.CrossfadeSecondsRange
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.player.SpeedPopup
import app.winters.octo.player.SwipeAction
import app.winters.octo.ui.common.Choice
import app.winters.octo.ui.common.ChoiceRequest
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.settings.rows.ChoiceRow
import app.winters.octo.ui.settings.rows.SettingsGroup
import app.winters.octo.ui.settings.rows.SettingsPageFrame
import app.winters.octo.ui.settings.rows.SliderRow
import app.winters.octo.ui.settings.rows.SwitchRow
import app.winters.octo.ui.settings.rows.RowFrame
import app.winters.octo.connect.ConnectPrefs
import app.winters.octo.connect.ConnectSettings
import app.winters.octo.connection.DeviceIds
import app.winters.octo.design.GlassInput
import app.winters.octo.design.OctoType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class PlaybackViewModel @Inject constructor(private val settings: PlayerSettings) : ViewModel() {
    // Null until the settings are read.
    val prefs: StateFlow<PlayerPrefs?> = settings.prefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun change(block: suspend PlayerSettings.() -> Unit) {
        viewModelScope.launch { settings.block() }
    }

    fun editBetweenSongs(what: BetweenSongsChange) = change { editBetweenSongs(what) }
    fun setSkipSilence(on: Boolean) = change { setSkipSilence(on) }
    fun setAutoplay(on: Boolean) = change { setAutoplay(on) }
    fun setSwipeAction(action: SwipeAction) = change { setSwipeAction(action) }
    fun setResumeWired(on: Boolean) = change { setResumeWired(on) }
    fun setResumeBluetooth(on: Boolean) = change { setResumeBluetooth(on) }
    fun setResumeWindow(window: ResumeWindow) = change { setResumeWindow(window) }
    fun setCastRenderers(on: Boolean) = change { setCastRenderers(on) }
    fun setCastKeepPlaying(on: Boolean) = change { setCastKeepPlaying(on) }
}

// The speed as its row shows it: "1x", or "1.25x, voices keep their pitch".
private fun paceLabel(prefs: PlayerPrefs): String = buildString {
    append(speedLabel(prefs.speed))
    if (prefs.speed != 1f) append(OctoStrings.t(if (prefs.keepPitch) "playback.pitch_kept" else "playback.pitch_follows"))
    if (prefs.pitchSemitones != 0) append(OctoStrings.t("playback.pitch_shifted", "st" to prefs.pitchSemitones))
}

// The rows under Between songs, each shown only for the choice it belongs
// to: Crossfade's length and curve, Automix's Filter sweeps and Match tempo.
enum class UnderBetweenSongs(val entry: SettingEntry, val choice: BetweenSongs) {
    Length(SettingsIndex.CrossfadeLength, BetweenSongs.Crossfade),
    Curve(SettingsIndex.CrossfadeCurve, BetweenSongs.Crossfade),
    FilterSweeps(SettingsIndex.FilterSweeps, BetweenSongs.Automix),
    MatchTempo(SettingsIndex.MatchTempo, BetweenSongs.Automix),
}

// The rows a choice shows under Between songs, in order. Gapless has none.
fun rowsUnder(choice: BetweenSongs): List<UnderBetweenSongs> = UnderBetweenSongs.entries.filter { it.choice == choice }

// The row a search result lights on the Playback page: a row under Between
// songs that the current choice hides lights Between songs itself.
fun playbackHighlight(id: String?, choice: BetweenSongs): String? {
    val under = UnderBetweenSongs.entries.firstOrNull { it.entry.id == id } ?: return id
    return if (under.choice == choice) id else SettingsIndex.BetweenSongs.id
}

// Each choice as the row and its list say it.
private val BetweenSongs.choiceDetail: String
    get() = when (this) {
        BetweenSongs.Gapless -> OctoStrings.t("playback.gapless_detail")
        BetweenSongs.Crossfade -> OctoStrings.t("playback.crossfade_detail")
        BetweenSongs.Automix -> OctoStrings.t("playback.automix_detail")
    }

private val BetweenSongs.localizedLabel: String
    get() = when (this) {
        BetweenSongs.Gapless -> OctoStrings.t("between_songs.gapless")
        BetweenSongs.Crossfade -> OctoStrings.t("between_songs.crossfade")
        BetweenSongs.Automix -> OctoStrings.t("between_songs.automix")
    }

// How songs play: what plays between them, speed and skipping silence; the
// queue, what a swipe on a song adds to it and Autoplay when it ends; music
// coming back when headphones connect, and casting to TVs and speakers.
// Radio has a page of its own.
@Composable
fun PlaybackPage(onBack: () -> Unit, highlight: String?, vm: PlaybackViewModel = hiltViewModel()) {
    val read by vm.prefs.collectAsStateWithLifecycle()
    val prefs = read ?: PlayerPrefs()
    var speedOpen by rememberSaveable { mutableStateOf(false) }

    val strings = LocalOctoStrings.current
    // The row to light waits for the settings, so it is the one this
    // device's choice shows.
    SettingsPageFrame(SettingsPage.Playback.title, onBack, read?.let { playbackHighlight(highlight, it.betweenSongs) }) {
        SettingsGroup {
            BetweenSongsRow(prefs.betweenSongs) { vm.editBetweenSongs(BetweenSongsChange.Choose(it)) }
            rowsUnder(prefs.betweenSongs).forEach { row ->
                when (row) {
                    UnderBetweenSongs.Length -> CrossfadeLength(prefs.crossfadeSeconds) { vm.editBetweenSongs(BetweenSongsChange.Length(it)) }
                    UnderBetweenSongs.Curve -> CurveRow(prefs.crossfadeCurve) { vm.editBetweenSongs(BetweenSongsChange.Curve(it)) }
                    UnderBetweenSongs.FilterSweeps -> SwitchRow(
                        row.entry,
                        checked = prefs.filterSweeps,
                        onChange = { vm.editBetweenSongs(BetweenSongsChange.FilterSweeps(it)) },
                        helper = strings["playback.filter_sweeps_help"],
                    )
                    UnderBetweenSongs.MatchTempo -> SwitchRow(
                        row.entry,
                        checked = prefs.matchTempo,
                        onChange = { vm.editBetweenSongs(BetweenSongsChange.MatchTempo(it)) },
                        helper = strings["playback.match_tempo_help"],
                    )
                }
            }
            ChoiceRow(
                SettingsIndex.Speed,
                value = paceLabel(prefs),
                helper = if (prefs.betweenSongs == BetweenSongs.Automix && kotlin.math.abs(prefs.speed - 1f) > 0.001f) {
                    strings["playback.automix_pause_speed"]
                } else {
                    null
                },
                onClick = { speedOpen = true },
            )
            SwitchRow(
                SettingsIndex.SkipSilence,
                checked = prefs.skipSilence,
                onChange = vm::setSkipSilence,
                helper = if (prefs.betweenSongs == BetweenSongs.Automix && prefs.skipSilence) {
                    strings["playback.automix_pause_silence"]
                } else {
                    null
                },
            )
        }
        SettingsGroup(title = strings["settings.queue"], icon = OctoIcons.Queue) {
            val sheet = LocalChoiceSheet.current
            val actions = SwipeAction.entries
            ChoiceRow(SettingsIndex.SongSwipe, value = prefs.swipeAction.label, helper = prefs.swipeAction.detail, answers = actions.map { it.label }, helpers = actions.map { it.detail }, onClick = {
                sheet.show(
                    ChoiceRequest(SettingsIndex.SongSwipe.title, actions.map { Choice(it.label, it.detail) }, actions.indexOf(prefs.swipeAction)) {
                        vm.setSwipeAction(actions[it])
                    },
                )
            })
            SwitchRow(
                SettingsIndex.Autoplay,
                checked = prefs.autoplay,
                onChange = vm::setAutoplay,
                helper = strings["playback.autoplay_android_help"],
            )
        }
        val resumeWindow = effectiveResumeWindow(prefs)
        val resumeAnyOn = prefs.resumeWired || prefs.resumeBluetooth
        SettingsGroup(
            title = strings["settings.headphones"],
            icon = OctoIcons.Headphones,
            footer = if (resumeAnyOn) {
                strings[if (resumeWindow.exceedsForegroundLimit) "playback.headphones_footer_long_android" else "playback.headphones_footer"]
            } else {
                null
            },
        ) {
            SwitchRow(
                SettingsIndex.ResumeWired,
                checked = prefs.resumeWired,
                onChange = vm::setResumeWired,
                helper = if (resumeWindow == ResumeWindow.Always) {
                    strings["playback.resume_wired_always_help"]
                } else {
                    strings["playback.resume_wired_help", "window" to resumeWindowWords(resumeWindow)]
                },
            )
            SwitchRow(
                SettingsIndex.ResumeBluetooth,
                checked = prefs.resumeBluetooth,
                onChange = vm::setResumeBluetooth,
                helper = if (resumeWindow == ResumeWindow.Always) {
                    strings["playback.resume_bluetooth_always_help"]
                } else {
                    strings["playback.resume_bluetooth_help", "window" to resumeWindowWords(resumeWindow)]
                },
            )
            val sheet = LocalChoiceSheet.current
            val windows = ResumeWindow.entries
            val offHelp = strings["playback.resume_window_off_help"]
            ChoiceRow(
                SettingsIndex.ResumeWindow,
                value = resumeWindow.label,
                helper = if (resumeAnyOn) resumeWindow.detail else offHelp,
                answers = windows.map { it.label },
                helpers = windows.map { it.detail } + offHelp,
                enabled = resumeAnyOn,
                onClick = {
                    sheet.show(
                        ChoiceRequest(
                            SettingsIndex.ResumeWindow.title,
                            windows.map { Choice(it.label, it.detail) },
                            windows.indexOf(resumeWindow),
                        ) {
                            vm.setResumeWindow(windows[it])
                        },
                    )
                },
            )
        }
        SettingsGroup(title = strings["settings.casting"], icon = OctoIcons.Cast) {
            SwitchRow(
                SettingsIndex.CastRenderers,
                checked = prefs.castRenderers,
                onChange = vm::setCastRenderers,
                helper = strings["playback.cast_renderers_help"],
            )
            SwitchRow(
                SettingsIndex.CastKeepPlaying,
                checked = prefs.castKeepPlaying,
                onChange = vm::setCastKeepPlaying,
                helper = strings["playback.cast_keep_help"],
            )
        }
        RemoteControlGroup()
    }
    // The same speed controls as the player's, kept for every song.
    SpeedPopup(visible = speedOpen, onDismiss = { speedOpen = false })
}

@HiltViewModel
class RemoteControlViewModel @Inject constructor(private val settings: ConnectSettings, private val devices: DeviceIds) : ViewModel() {
    val prefs: StateFlow<ConnectPrefs> = settings.prefs

    val phoneName: String by lazy { devices.phoneName() }

    fun setEnabled(on: Boolean) = settings.setEnabled(on)
    fun setPauseWhenElsewhere(on: Boolean) = settings.setPauseWhenElsewhere(on)
    fun setDeviceName(name: String) = settings.setDeviceName(name)
}

// Remote control (Octo Connect): on or off, whether playback here stays
// independent of other devices, and the name the other devices see. The
// two under it show only while it is on.
@Composable
private fun RemoteControlGroup(vm: RemoteControlViewModel = hiltViewModel()) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val strings = LocalOctoStrings.current
    SettingsGroup(title = strings["connect.setting_group"], icon = OctoIcons.SpeakerGroup) {
        SwitchRow(
            SettingsIndex.RemoteControl,
            checked = prefs.enabled,
            onChange = vm::setEnabled,
            helper = strings["connect.setting_note"],
        )
        if (prefs.enabled) {
            SwitchRow(
                SettingsIndex.RemotePauseElsewhere,
                checked = !prefs.pauseWhenElsewhere,
                onChange = { vm.setPauseWhenElsewhere(!it) },
                helper = strings["connect.play_separately_note"],
            )
            DeviceNameRow(prefs.deviceName, vm.phoneName, vm::setDeviceName)
        }
    }
}

@Composable
private fun DeviceNameRow(saved: String, phoneName: String, onChange: (String) -> Unit) {
    var typed by rememberSaveable { mutableStateOf(saved) }
    val title = SettingsIndex.RemoteDeviceName.title
    RowFrame(SettingsIndex.RemoteDeviceName) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = OctoType.body, color = OctoColors.TextPrimary)
                Text(SettingsIndex.RemoteDeviceName.summary, style = OctoType.caption, color = OctoColors.TextSecondary)
            }
            GlassInput(
                value = typed,
                onValueChange = { next ->
                    typed = next.take(ConnectSettings.NAME_MAX)
                    onChange(typed)
                },
                placeholder = phoneName,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = title },
            )
        }
    }
}

// What plays between two songs, picked from a list that says what each
// does. Albums played in order stay gapless whatever is picked.
@Composable
private fun BetweenSongsRow(choice: BetweenSongs, onPick: (BetweenSongs) -> Unit) {
    val sheet = LocalChoiceSheet.current
    val choices = BetweenSongs.entries
    val strings = LocalOctoStrings.current
    ChoiceRow(
        SettingsIndex.BetweenSongs,
        value = choice.localizedLabel,
        helper = strings["playback.albums_gapless"],
        answers = choices.map { it.localizedLabel },
        onClick = {
            sheet.show(
                ChoiceRequest(SettingsIndex.BetweenSongs.title, choices.map { Choice(it.localizedLabel, it.choiceDetail) }, choices.indexOf(choice)) {
                    onPick(choices[it])
                },
            )
        },
    )
}

// Crossfade's length, from 2 to 16 seconds, saved as it changes.
@Composable
private fun CrossfadeLength(seconds: Int, onChange: (Int) -> Unit) {
    val range = CrossfadeSecondsRange
    val span = (range.last - range.first).toFloat()
    SliderRow(
        SettingsIndex.CrossfadeLength,
        value = "$seconds ${LocalOctoStrings.current["time.sec_short"]}",
        fraction = { (seconds - range.first) / span },
        onSeek = { fraction ->
            val picked = range.first + Math.round(fraction * span)
            if (picked != seconds) onChange(picked)
        },
    )
}

// The shape of the crossfade, picked from a list that draws each one.
@Composable
private fun CurveRow(curve: FadeCurve, onPick: (FadeCurve) -> Unit) {
    val sheet = LocalChoiceSheet.current
    val curves = FadeCurve.entries
    val look = curveRowLook(curve, smartTransitions = false)
    ChoiceRow(
        SettingsIndex.CrossfadeCurve,
        value = look.value,
        enabled = look.choosable,
        helper = look.helper,
        answers = curves.map { it.label },
        helpers = if (look.choosable) curves.map { it.detail } else emptyList(),
        onClick = {
            sheet.show(
                ChoiceRequest(
                    SettingsIndex.CrossfadeCurve.title,
                    curves.map { Choice(it.label, it.detail, leading = { CurvePreview(it) }) },
                    curves.indexOf(curve),
                ) { onPick(curves[it]) },
            )
        },
    )
}

// A small drawing of a curve: the outgoing song falling, the incoming one
// rising.
@Composable
private fun CurvePreview(curve: FadeCurve) {
    val outInk = OctoColors.TextMuted
    val inInk = OctoColors.TextPrimary
    Canvas(Modifier.size(width = 32.dp, height = 20.dp)) {
        val steps = 24
        val stroke = 1.5.dp.toPx()
        fun line(gain: (Double) -> Double, color: Color) {
            val path = Path()
            for (i in 0..steps) {
                val t = i.toDouble() / steps
                val x = size.width * t.toFloat()
                val y = size.height * (1f - gain(t).toFloat())
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(stroke))
        }
        // An 8 second blend, so mix only shows its short edges.
        line({ fadeOutGain(curve, it, 8_000.0) }, outInk)
        line({ fadeInGain(curve, it, 8_000.0) }, inInk)
    }
}
