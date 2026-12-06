package app.winters.octo.subsonic

import kotlinx.serialization.Serializable
import kotlin.math.roundToLong

// The OpenSubsonic extension an Octo server lists when it counts real playing
// time from reportPlayback calls marked with octoBeats=1.
const val OCTO_PLAYBACK_REPORT = "octoPlaybackReport"

// The query parameter carried on stream requests and reportPlayback calls when
// the app will keep the server told of real playing time for that play.
const val OCTO_BEATS_PARAM = "octoBeats"

@Serializable
internal data class PlaybackReportAnswer(
    val octoListening: Boolean? = null,
)

// Formats a playback rate as a plain decimal without locale separators (e.g.
// 1.0 -> "1", 1.25 -> "1.25", 2.0 -> "2").
fun formatPlaybackRate(rate: Double): String {
    val clean = if (rate.isFinite() && rate > 0.0) rate else 1.0
    val thousandths = (clean * 1000.0).roundToLong()
    val whole = thousandths / 1000L
    val frac = (thousandths % 1000L).toInt()
    if (frac == 0) return whole.toString()
    val padded = frac.toString().padStart(3, '0').trimEnd('0')
    return "$whole.$padded"
}
