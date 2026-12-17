// The words Octo Connect says on the phone, from the shared catalog, chosen the way the desktop
// chooses them: why a move or a command did not go through, what a finished move left behind,
// and how each device's line reads.
package app.winters.octo.connect

import app.winters.octo.i18n.OctoCatalog
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransferResult

object ConnectWords {
    /** Whether a move or command that ended with [code] says nothing: the person changed the music by choice. */
    fun quiet(code: String?): Boolean = code == ConnectErrorCode.SUPERSEDED || code == ConnectErrorCode.CHANGED

    /** A move still starting after 3 s: here when [device] is null, else on [device]. */
    fun stillStarting(strings: OctoCatalog, device: String?): String =
        device?.let { strings["connect.starting_on", "device" to it] } ?: strings["connect.starting_here"]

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

    /** The line a finished move shows: where it plays ("this phone" when it came here), and what stayed behind. */
    fun moved(strings: OctoCatalog, result: ConnectTransferResult, to: String, from: String, here: Boolean = false): String {
        val playing = if (here) strings["connect.playing_on_this_phone"] else strings["connect.playing_on", "device" to to]
        val notes = buildList {
            add("$playing.")
            if (result.skippedLocalCount > 0) add(strings.plural("connect.songs_stayed", result.skippedLocalCount, "device" to from))
            if (result.sleepTimerDropped) add(strings["connect.sleep_not_moved", "device" to to])
        }
        return if (notes.size == 1) playing else notes.joinToString(" ")
    }

    /** What this phone says when another device paused it: the music moved there, or that device started its own. */
    fun pausedBy(strings: OctoCatalog, by: String, because: PausedBecause): String = when (because) {
        PausedBecause.MovedThere -> strings["connect.moved_to", "device" to by]
        PausedBecause.PlayingThere -> strings["connect.paused_elsewhere", "device" to by]
    }

    /** A place in a song as the strip writes it: m:ss, or h:mm:ss past an hour. */
    fun place(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1_000)
        val hours = total / 3_600
        val minutes = (total % 3_600) / 60
        val seconds = total % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
    }

    /** How long ago, in the words the rest of the app uses. */
    fun age(strings: OctoCatalog, ageMs: Long): String {
        val minutes = ageMs.coerceAtLeast(0) / 60_000
        val hours = minutes / 60
        val days = hours / 24
        return when {
            minutes < 1 -> strings["time.just_now"]
            hours < 1 -> strings["time.min_ago", "count" to minutes]
            days < 1 -> strings["time.hr_ago", "count" to hours]
            days < 2 -> strings["time.yesterday"]
            else -> strings["time.days_ago", "count" to days]
        }
    }

    /** A first line with its age after it, when there is one. */
    fun withAge(strings: OctoCatalog, line: String, ageMs: Long?): String = if (ageMs == null) line else "$line · ${age(strings, ageMs)}"

    /** A song and its artist, or the song alone. */
    fun songLine(title: String, artist: String?): String = listOf(title, artist.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")

    /**
     * The words for a notice the strip shows after a tap: the player's own, its own when it has
     * them, else a move's to this phone ([here], its name).
     */
    fun notice(strings: OctoCatalog, notice: OfferNotice, here: String): String {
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
}
