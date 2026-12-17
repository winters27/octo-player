// What a screen shows for an answer: the server's own words when they are in the language the
// app shows, and the app's own words for the same outcome otherwise (an older server, or a
// server that answered in another language). `Said` keeps both and renders when read, so a
// language switch shows the right words without asking the server again. Unreachable, and a
// sign-in page in front of the server, always read in the app's own words.
package app.winters.octo.connection

import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ServerWords
import app.winters.octo.subsonic.SubsonicException

fun shown(words: ServerWords?, fallback: () -> String): String =
    words?.takeIf { !it.isBlank && it.speaks(OctoStrings.currentLocale.code) }?.text ?: fallback()

class Said(val server: ServerWords? = null, private val app: () -> String) {
    fun text(): String = shown(server, app)

    override fun toString() = "Said(server=${server != null})"
}

fun said(app: () -> String): Said = Said(null, app)

fun failureSaid(error: SubsonicException, unreachable: () -> String, fallback: () -> String): Said {
    if (error is SubsonicException.Unreachable) return Said(null, unreachable)
    val page = error as? SubsonicException.NotSubsonic
    val gateway = page?.gateway
    if (page != null && gateway != null) return Said(null) { GatewayWords.failure(gateway, page.loginSent) }
    return Said(error.words, fallback)
}
