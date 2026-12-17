// What the strip above the bar says for each offer: its two lines, its main action and the
// second one (Control while another device plays), the words the close button speaks, and the
// short kind the timing log names it by. Built from the catalog only, so every language reads
// the same offer.
package app.winters.octo.connect

import app.winters.octo.i18n.OctoCatalog
import app.winters.octo.subsonic.ConnectPlace

data class StripWords(
    val kind: String,
    val title: String,
    val detail: String?,
    val action: String?,
    val second: String? = null,
    val close: String,
)

object OfferWords {
    /** The strip's words for [offer], null when it shows none. [unnamed] names a device with no name. */
    fun of(strings: OctoCatalog, offer: ConnectOffer, unnamed: String): StripWords? {
        val notNow = strings["connect.not_now"]
        return when (offer) {
            ConnectOffer.None -> null
            is ConnectOffer.Moving -> StripWords(
                kind = "moving",
                title = when {
                    offer.slow -> ConnectWords.stillStarting(strings, offer.name?.ifBlank { unnamed })
                    else -> offer.name?.let { strings["connect.moving_to", "device" to it.ifBlank { unnamed }] } ?: strings["connect.moving_here"]
                },
                detail = null,
                action = strings["action.cancel"].takeIf { offer.name == null },
                close = notNow,
            )
            is ConnectOffer.Lost -> {
                val lost = offer.lost
                val place = lost.positionMs?.takeIf { lost.canPlayHere }?.let(ConnectWords::place)
                StripWords(
                    kind = "lost",
                    title = strings["connect.device_offline", "device" to lost.name.ifBlank { unnamed }],
                    detail = lost.title?.takeIf { it.isNotBlank() && place != null }?.let { strings["connect.song_at", "song" to it, "place" to place] },
                    action = place?.let { strings["connect.play_here_from", "place" to it] },
                    close = notNow,
                )
            }
            is ConnectOffer.Playing -> {
                val now = offer.place.current
                StripWords(
                    kind = "playing",
                    title = strings["connect.playing_on", "device" to offer.place.name.ifBlank { unnamed }],
                    detail = now?.let { ConnectWords.songLine(it.title, it.artist) }?.takeIf { it.isNotBlank() },
                    action = strings["connect.move_here"],
                    second = offer.place.deviceId?.let { strings["connect.control"] },
                    close = notNow,
                )
            }
            is ConnectOffer.Resume -> {
                val name = offer.place.name.ifBlank { unnamed }
                val first = if (offer.live) strings["connect.paused_on", "device" to name] else strings["connect.last_played_on", "device" to name]
                val song = offer.place.current?.title?.takeIf { it.isNotBlank() }
                StripWords(
                    kind = if (offer.live) "paused" else "resume",
                    title = ConnectWords.withAge(strings, first, offer.ageMs),
                    detail = song?.let { strings["connect.song_at", "song" to it, "place" to ConnectWords.place(offer.place.positionMs)] },
                    action = strings["connect.resume"],
                    close = notNow,
                )
            }
            is ConnectOffer.Saved -> {
                val saved = offer.saved
                val from = saved.changedBy?.takeIf { it.isNotBlank() }
                StripWords(
                    kind = "saved",
                    title = from?.let { strings["connect.last_played_on", "device" to it] } ?: strings["connect.last_played_elsewhere"],
                    detail = ConnectWords.songLine(saved.title, saved.artist).takeIf { it.isNotBlank() },
                    action = strings["connect.resume"],
                    close = notNow,
                )
            }
        }
    }

    /** What the Devices pill and button say from the facts: a move in flight, another device playing or paused. */
    fun pill(strings: OctoCatalog, movingTo: String?, live: List<ConnectPlace>?, selfBase: String?, activeDeviceId: String?, unnamed: String): PillWords? {
        if (movingTo != null) return PillWords(strings["connect.moving_to", "device" to movingTo.ifBlank { unnamed }], lit = true)
        val others = live.orEmpty().filter { it.live && it.baseDeviceId != selfBase }
        others.firstOrNull { it.playing }?.let { return PillWords(strings["connect.playing_on", "device" to it.name.ifBlank { unnamed }], lit = true) }
        val active = others.firstOrNull { it.deviceId != null && it.deviceId == activeDeviceId } ?: return null
        return PillWords(strings["connect.paused_on", "device" to active.name.ifBlank { unnamed }], lit = false)
    }
}

data class PillWords(val words: String, val lit: Boolean)
