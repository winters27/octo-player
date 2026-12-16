package app.winters.octo.subsonic

import app.winters.octo.subsonic.gateway.Gateway
import java.io.IOException

sealed class SubsonicException(message: String, cause: Throwable? = null, val words: ServerWords? = null) :
    Exception(message, cause) {
    // Username, password or API key rejected (codes 40 and 44).
    class WrongCredentials(
        message: String,
        words: ServerWords? = null,
        val status: Int? = null,
        val reason: String? = null,
    ) : SubsonicException(message, words = words)

    // The server cannot check this way of signing in (codes 41 and 42):
    // a token for a directory-backed account, or a kind it does not take.
    class AuthNotSupported(val code: Int, message: String) : SubsonicException(message)

    // The thing asked for does not exist (code 70).
    class NotFound(message: String, words: ServerWords? = null) : SubsonicException(message, words = words)

    // Any other error the server reported. `conflict` is Octo's answer to a
    // replace sent with octoIfStamp whose playlist changed since that stamp
    // (octoConflict): nothing was changed, and the list wants reading again.
    class Server(val code: Int, message: String, val conflict: Boolean = false, words: ServerWords? = null) :
        SubsonicException(message, words = words)

    // Something answered, but not a Subsonic server. `status` is the HTTP
    // status when the answer was an error page. `gateway` names the sign-in
    // page in front of the server when one answered, and `loginSent` is
    // whether the app's own sign-in for that page went with the request.
    class NotSubsonic(
        message: String,
        val status: Int? = null,
        val gateway: Gateway? = null,
        val loginSent: Boolean = false,
        words: ServerWords? = null,
    ) : SubsonicException(message, words = words) {
        // A proxy in front of the server saying the server behind it isn't
        // answering (restarting, or down for a moment), not a wrong address.
        val serverBusy: Boolean get() = status in BUSY_STATUSES
    }

    // Could not reach the server at all.
    class Unreachable(cause: IOException) :
        SubsonicException(cause.message ?: "Could not reach the server", cause)
}

// What a 2xx answer that is not the server's own JSON is called.
internal const val NOT_LIKE_SUBSONIC = "The server did not answer like a Subsonic server"

// What a proxy or tunnel answers while the server behind it is restarting
// or down: bad gateway, unavailable, gateway timeout, and Cloudflare's own
// "origin not answering" codes.
private val BUSY_STATUSES = setOf(502, 503, 504, 520, 521, 522, 523, 524, 530)
