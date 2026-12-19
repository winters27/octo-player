@file:OptIn(UnstableApi::class)

package app.winters.octo.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSessionService
import app.winters.octo.connect.HeadsetCue
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.player.PlayerPrefs
import kotlinx.serialization.Serializable

// Default window after headphones went away: Media3's foreground timeout
// (10 minutes). A paused service leaves the foreground then, and Android
// may stop it soon after, its headphone listener with it.
const val RESUME_WINDOW_MS = MediaSessionService.DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS

// How long after headphones or Bluetooth disconnect the music still resumes
// on reconnect, or Resume anyway to play regardless of when or how it paused.
// Kept by enum name across DataStore, UserDefaults, and cross-platform backups.
@Serializable
enum class ResumeWindow(val minutes: Int?, private val labelKey: String) {
    Min5(5, "playback.resume_window_5m"),
    Min10(10, "playback.resume_window_10m"),
    Min30(30, "playback.resume_window_30m"),
    Hour1(60, "playback.resume_window_1h"),
    Always(null, "playback.resume_window_always"),
    ;

    val windowMs: Long? get() = minutes?.let { it * 60_000L }
    val label: String get() = OctoStrings.t(labelKey)
    val detail: String
        get() = if (this == Always) {
            OctoStrings.t("playback.resume_always_help")
        } else {
            OctoStrings.t("playback.resume_window_timed_detail", "window" to resumeWindowWords(this))
        }
    val exceedsForegroundLimit: Boolean get() = this == Min30 || this == Hour1 || this == Always
}

fun parseResumeWindow(raw: String?): ResumeWindow? = raw?.let { name -> ResumeWindow.entries.firstOrNull { it.name == name } }

fun needsResumeWindowReconcile(rawWindow: String?, rawLegacyAlways: Boolean?): Boolean {
    val parsed = parseResumeWindow(rawWindow) ?: return false
    if (rawLegacyAlways == null) return false
    return (parsed == ResumeWindow.Always) != rawLegacyAlways
}

fun resolveResumeWindow(rawWindow: String?, rawLegacyAlways: Boolean?): ResumeWindow {
    val parsed = parseResumeWindow(rawWindow)
    if (parsed != null && rawLegacyAlways != null && (parsed == ResumeWindow.Always) != rawLegacyAlways) {
        return if (rawLegacyAlways) ResumeWindow.Always else ResumeWindow.Min10
    }
    if (parsed != null) return parsed
    if (rawLegacyAlways == true) return ResumeWindow.Always
    return ResumeWindow.Min10
}

fun effectiveResumeWindow(prefs: PlayerPrefs): ResumeWindow =
    if (prefs.resumeAlways || prefs.resumeWindow == ResumeWindow.Always) ResumeWindow.Always else prefs.resumeWindow

// The settings' words for a resume window, so helpers say what the phone does.
fun resumeWindowWords(window: ResumeWindow = ResumeWindow.Min10): String = when (window) {
    ResumeWindow.Min5 -> OctoStrings.p("playback.resume_window", 5)
    ResumeWindow.Min10 -> OctoStrings.p("playback.resume_window", 10)
    ResumeWindow.Min30 -> OctoStrings.p("playback.resume_window", 30)
    ResumeWindow.Hour1 -> OctoStrings.t("playback.resume_window_hour")
    ResumeWindow.Always -> OctoStrings.t("playback.resume_window_always")
}

// True when Android's audio router is in a phone or VoIP call or ringing,
// including call screening and call redirect modes on newer Android releases.
fun isInCallAudioMode(mode: Int): Boolean =
    mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_INVALID && mode != AudioManager.MODE_CURRENT

// Headphones that can bring the music back: over a cable (a USB-C headset
// counts), or over Bluetooth.
enum class HeadsetKind { Wired, Bluetooth }

fun headsetKind(type: Int): HeadsetKind? = when (type) {
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    -> HeadsetKind.Wired
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    -> HeadsetKind.Bluetooth
    else -> null
}

// Whether headphones that just connected should start the music: their kind
// is switched on, nothing is playing, there is a queue, no call is active,
// no other of the person's devices is playing (Octo Connect: earbuds going
// in never take the music from the living room), and either the music was
// paused by the output going away within the chosen resume window, or
// "Resume anyway" is selected.
fun shouldResumeOnConnect(
    kind: HeadsetKind,
    prefs: PlayerPrefs,
    playing: Boolean,
    hasQueue: Boolean,
    lostOutputAt: Long?,
    now: Long,
    playingElsewhere: Boolean = false,
    inCall: Boolean = false,
): Boolean {
    val wanted = when (kind) {
        HeadsetKind.Wired -> prefs.resumeWired
        HeadsetKind.Bluetooth -> prefs.resumeBluetooth
    }
    if (!wanted || playing || !hasQueue || playingElsewhere || inCall) return false
    val window = effectiveResumeWindow(prefs)
    val limitMs = window.windowMs ?: return true
    return lostOutputAt != null && now - lostOutputAt in 0..limitMs
}

// When the music was paused by the output going away, after a change to
// `playWhenReady` for `reason` (`wasPlaying` what it was before): noted
// only when the music was playing just before it, since the player gives
// that reason even for an output that went away while already paused, and
// reconnecting must not start what the person paused. Any other pause, or
// playing again, forgets it.
fun lostOutputAfter(wasPlaying: Boolean, playWhenReady: Boolean, reason: Int, lostOutputAt: Long?, now: Long): Long? = when {
    playWhenReady -> null
    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> if (wasPlaying) now else lostOutputAt
    else -> null
}

// Android needs a moment to move the sound to newly connected headphones;
// Bluetooth takes longer than a cable. Playing sooner would start on the
// speaker.
private const val WIRED_SETTLE_MS = 500L
private const val BLUETOOTH_SETTLE_MS = 1_500L

internal fun dispatchHeadsetConnect(
    resume: Boolean,
    playingHere: Boolean,
    cue: HeadsetCue?,
    inCall: Boolean = false,
    onResume: () -> Unit,
) {
    if (inCall) return
    if (!resume) {
        cue?.earbudsIn(playingHere = playingHere)
        return
    }
    onResume()
}

// Starts the music again when headphones connect, as the settings say. It
// lives inside the playback service, so it works with the app in the
// background for as long as the service is alive. Nothing starts the service
// for it: once the phone has stopped the service (long paused, or the app
// swiped away and closed), connecting headphones does nothing.
class HeadsetResume(
    context: Context,
    private val player: Player,
    private val prefs: () -> PlayerPrefs,
    private val playingElsewhere: () -> Boolean = { false },
    private val passiveStart: () -> Unit = {},
    private val cue: HeadsetCue? = null,
) : Player.Listener {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    // When the music was paused by the output going away, in elapsed time.
    private var lostOutputAt: Long? = null

    // Outputs connected now, by id. Registering the callback reports every
    // device already there, so only ids not seen before count as new.
    private val known = HashSet<Int>()

    // The check waiting for the sound to move to headphones just connected.
    private var pending: Runnable? = null

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            val fresh = addedDevices.filter { it.isSink && known.add(it.id) }
            val device = fresh.firstOrNull { headsetKind(it.type) != null } ?: return
            val kind = headsetKind(device.type) ?: return
            pending?.let(handler::removeCallbacks)
            val check = Runnable { if (device.id in known) connected(kind) }
            pending = check
            handler.postDelayed(check, if (kind == HeadsetKind.Bluetooth) BLUETOOTH_SETTLE_MS else WIRED_SETTLE_MS)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            removedDevices.forEach { known.remove(it.id) }
        }
    }

    fun start() {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapTo(known) { it.id }
        wasPlaying = player.playWhenReady
        player.addListener(this)
        audio.registerAudioDeviceCallback(callback, handler)
    }

    fun stop() {
        audio.unregisterAudioDeviceCallback(callback)
        player.removeListener(this)
        pending?.let(handler::removeCallbacks)
        pending = null
    }

    // Whether the music was meant to play before the latest change.
    private var wasPlaying = false

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        lostOutputAt = lostOutputAfter(wasPlaying, playWhenReady, reason, lostOutputAt, SystemClock.elapsedRealtime())
        wasPlaying = playWhenReady
    }

    private fun connected(kind: HeadsetKind) {
        val inCall = isInCallAudioMode(audio.mode)
        val resume = shouldResumeOnConnect(
            kind = kind,
            prefs = prefs(),
            playing = player.playWhenReady,
            hasQueue = player.mediaItemCount > 0,
            lostOutputAt = lostOutputAt,
            now = SystemClock.elapsedRealtime(),
            playingElsewhere = playingElsewhere(),
            inCall = inCall,
        )
        dispatchHeadsetConnect(resume, player.playWhenReady, cue, inCall = inCall) {
            Log.i("Octo", "headphones: ${kind.name.lowercase()} connected, playing again")
            lostOutputAt = null
            passiveStart()
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
    }
}
