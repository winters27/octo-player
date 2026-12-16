// What the players say about a song that plays from the web. An Octo server answers a stream
// of such a song with 429 and Retry-After (whole seconds) while YouTube rate-limits it: the
// player pauses songs from the web for that long and says when it tries again ("in a minute" up
// to 60 seconds, else whole minutes rounded up). While the server's songs from the web are
// blocked it answers 404 code 70 like any song that cannot play, and the player skips it with
// the skip words, as for every other failure.
package app.winters.octo.ui.imports

import app.winters.octo.i18n.OctoStrings
import kotlin.math.ceil

const val RETRY_AFTER_MAX_SECONDS = 900

fun retryAfterSeconds(header: String?): Int? =
    header?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(RETRY_AFTER_MAX_SECONDS)

fun webRateLimitWords(seconds: Int): String =
    if (seconds <= 60) {
        OctoStrings.t("imports.play.rate_limited_minute")
    } else {
        OctoStrings.p("imports.play.rate_limited_minutes", ceil(seconds / 60.0).toInt())
    }

fun webSkipWords(title: String): String = OctoStrings.t("imports.play.skipped", "title" to title)
