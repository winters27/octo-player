// The words Octo Connect says on the desktop, from the shared catalog: why a move or a command
// did not go through, what a finished move left behind, how each device's line reads, and the
// ages and places the strip shows.
package app.winters.octo.desktop.connect

import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.ConnectView
import app.winters.octo.connect.OfferNotice
import app.winters.octo.connect.offerNoticeKey
import app.winters.octo.desktop.library.lengthText
import app.winters.octo.i18n.OctoCatalog
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransferResult

/** What the Devices button says (catalog [key] with [device]), and whether it is lit. */
data class DevicesWords(val key: String, val device: String, val lit: Boolean)

/**
 * The Devices button's words, from facts only: moving to a device, another live device playing
 * (lit), or the active device paused there; null for the plain "Devices".
 */
fun devicesWords(view: ConnectView, moving: String?): DevicesWords? {
    if (moving != null) return DevicesWords("connect.moving_to", moving, lit = false)
    val others = view.others.filter { it.online }
    val playing = others.firstOrNull { it.deviceId == view.activeDeviceId && it.playing } ?: others.firstOrNull { it.playing }
    if (playing != null) return DevicesWords("connect.playing_on", playing.name, lit = true)
    val paused = others.firstOrNull { it.deviceId == view.activeDeviceId && !it.playing && it.current != null } ?: return null
    return DevicesWords("connect.paused_on", paused.name, lit = false)
}

object ConnectWords {
    /** Whether a move or command that ended with [code] says nothing: the person changed the music by choice. */
    fun quiet(code: String?): Boolean = code == ConnectErrorCode.SUPERSEDED || code == ConnectErrorCode.CHANGED

    /** A move still starting after 3 s: here when [device] is null, else on [device]. */
    fun stillStarting(strings: OctoCatalog, device: String?): String =
        device?.let { strings["connect.starting_on", "device" to it] } ?: strings["connect.starting_here"]

    /** The strip's first line for a move in flight: moving, then still starting once it is slow. */
    fun movingTitle(strings: OctoCatalog, offer: ConnectOffer.Moving): String {
        if (offer.slow) return stillStarting(strings, offer.name)
        return offer.name?.let { strings["connect.moving_to", "device" to it] } ?: strings["connect.moving_here"]
    }

    /**
     * A move that failed: a move here too slow to start says so of this device, never by name,
     * and a song that cannot play there says the player's own [message] when it has one.
     */
    fun moveFailed(strings: OctoCatalog, code: String?, to: String, from: String, here: Boolean = false, message: String? = null): String = when (code) {
        ConnectErrorCode.TARGET_SLOW -> if (here) strings["connect.err_target_slow_here"] else strings["connect.err_target_slow", "device" to to]
        ConnectErrorCode.NOT_PLAYABLE -> message?.takeIf { it.isNotBlank() } ?: strings["connect.err_move_generic", "device" to to]
        "target_unresponsive", "target_offline", "target_busy", "target_failed", "target_cannot_play", "timeout" -> strings["connect.err_unresponsive", "device" to to]
        "autoplay_blocked" -> strings["connect.err_autoplay", "device" to to]
        "all_tracks_local" -> strings["connect.err_local_only", "from" to from, "device" to to]
        "outside_music_disabled" -> strings["connect.err_outside", "device" to to]
        "radio_not_transferable", "station_not_found" -> strings["connect.err_radio", "device" to to]
        "nothing_playing", "nothing_to_play" -> strings["connect.err_nothing_playing"]
        "already_there" -> strings["connect.err_already_there", "device" to to]
        "source_offline" -> strings["connect.err_source_offline", "from" to from]
        "transfer_expired" -> strings["connect.err_too_late", "device" to to]
        "not_connected", "signed_out" -> strings["connect.err_reconnecting"]
        "rate_limited" -> strings["connect.err_rate_limited"]
        "unreachable" -> strings["connect.err_unreachable"]
        "remote_off" -> strings["connect.err_remote_off", "device" to to]
        else -> strings["connect.err_move_generic", "device" to to]
    }

    fun commandFailed(strings: OctoCatalog, code: String?, device: String): String = when (code) {
        "timeout", "target_offline", "unreachable", "target_unresponsive" -> strings["connect.err_unresponsive", "device" to device]
        "stale_revision" -> strings["connect.err_stale", "device" to device]
        "autoplay_blocked" -> strings["connect.err_autoplay", "device" to device]
        "remote_off" -> strings["connect.err_remote_off", "device" to device]
        "station_not_found", "radio_not_transferable" -> strings["connect.err_radio", "device" to device]
        "not_found" -> strings["connect.err_not_found", "device" to device]
        "rate_limited" -> strings["connect.err_rate_limited"]
        "not_connected", "signed_out" -> strings["connect.err_reconnecting"]
        else -> strings["connect.err_generic", "device" to device]
    }

    /** Whether trying the same move again could help. */
    fun moveRetries(code: String?): Boolean = code in setOf("target_unresponsive", "unreachable", "timeout", "not_connected", "transfer_expired")

    /** The line a finished move shows: where it plays ("this computer" when it came here), and what stayed behind. */
    fun moved(strings: OctoCatalog, result: ConnectTransferResult, to: String, from: String, here: Boolean = false): String {
        val playing = if (here) strings["connect.playing_on_this_computer"] else strings["connect.playing_on", "device" to to]
        val notes = buildList {
            add("$playing.")
            if (result.skippedLocalCount > 0) add(strings.plural("connect.songs_stayed", result.skippedLocalCount, "device" to from))
            if (result.sleepTimerDropped) add(strings["connect.sleep_not_moved", "device" to to])
        }
        return if (notes.size == 1) playing else notes.joinToString(" ")
    }

    /** What this computer says when another device paused it: the music moved there, or that device started its own. */
    fun pausedBy(strings: OctoCatalog, by: String, because: PausedBecause): String = when (because) {
        PausedBecause.MovedThere -> strings["connect.moved_to", "device" to by]
        PausedBecause.PlayingThere -> strings["connect.paused_elsewhere", "device" to by]
    }

    /** How long ago a place was played, in words: "Just now", "5 min ago", "Yesterday". */
    fun age(strings: OctoCatalog, ms: Long): String {
        val gone = ms.coerceAtLeast(0)
        return when {
            gone < MINUTE_MS -> strings["time.just_now"]
            gone < HOUR_MS -> strings["time.min_ago", "count" to gone / MINUTE_MS]
            gone < DAY_MS -> strings["time.hr_ago", "count" to gone / HOUR_MS]
            gone < 2 * DAY_MS -> strings["time.yesterday"]
            else -> strings["time.days_ago", "count" to gone / DAY_MS]
        }
    }

    /** A place in a song as the clock shows it: "1:07", "0:00" at the start. */
    fun place(positionMs: Long): String = lengthText((positionMs / 1_000).toInt()).ifEmpty { "0:00" }

    /** The words a take-here notice shows on the strip: the player's own, its catalog words, else a move's. */
    fun offerNotice(strings: OctoCatalog, notice: OfferNotice, here: String): String {
        notice.message?.takeIf { it.isNotBlank() }?.let { return it }
        val device = notice.device?.ifBlank { null } ?: strings["connect.devices"]
        return offerNoticeKey(notice.code)?.let { strings[it, "device" to device] } ?: moveFailed(strings, notice.code, here, device, here = true)
    }

    /** What a device is doing, under its name: the song, paused, idle or reconnecting. */
    fun subtitle(strings: OctoCatalog, device: ConnectDevice): String {
        if (!device.online) return strings["connect.reconnecting"]
        val current = device.current ?: return strings["connect.idle"]
        val label = if (current.kind == ConnectTrackKind.RADIO) {
            current.stationName?.takeIf { it.isNotBlank() } ?: current.title
        } else {
            listOf(current.title, current.artist).filter { it.isNotBlank() }.joinToString(" · ")
        }
        return if (device.playing) label else strings["connect.paused_song", "song" to label]
    }

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS
}
