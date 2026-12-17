package app.winters.octo.ui.family

import app.winters.octo.connection.shown
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.connection.DISTRUSTED_MESSAGE
import app.winters.octo.connection.GatewayWords
import app.winters.octo.connection.isDistrusted
import app.winters.octo.subsonic.FamilyWeb
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.gateway.Gateway
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import javax.net.ssl.SSLException

// What signing up from an invite came to: the member's username and the
// password they chose, to sign in with like any typed one, and the address
// that answered; a certificate the device does not trust yet, to ask about
// and try again; or why it did not work, and whether the server could not
// be reached at all.
sealed interface JoinOutcome {
    class SignedUp(val username: String, val password: String, val at: HttpUrl? = null) : JoinOutcome {
        override fun toString() = "SignedUp(username=$username, at=$at)"
    }
    class Untrusted(val host: String) : JoinOutcome
    // `gateway` is the sign-in page in front of the server that answered in
    // its place, and `loginSent` whether the app's sign-in for it went along.
    class Failed(
        val message: String,
        val unreachable: Boolean = false,
        val gateway: Gateway? = null,
        val loginSent: Boolean = false,
    ) : JoinOutcome
}

// What an invite still needs before it is accepted, or null when it can go.
fun inviteProblem(displayName: String, password: String, again: String): String? = when {
    displayName.isBlank() -> OctoStrings.t("join.type_name")
    password.length < MIN_PASSWORD -> OctoStrings.p("join.password_min", MIN_PASSWORD)
    password.length > MAX_PASSWORD -> OctoStrings.t("join.password_long")
    password != again -> OctoStrings.t("join.password_differ")
    else -> null
}

const val MIN_PASSWORD = 8
const val MAX_PASSWORD = 1024

// How strong a password looks, in plain words, while it is typed: its
// length and the kinds of character in it. Null before anything is typed.
fun passwordStrength(password: String): String? {
    if (password.isEmpty()) return null
    if (password.length < MIN_PASSWORD) return OctoStrings.p("join.strength_short", MIN_PASSWORD)
    val kinds = listOf(password.any(Char::isLowerCase), password.any(Char::isUpperCase), password.any(Char::isDigit), password.any { !it.isLetterOrDigit() }).count { it }
    return when {
        password.length >= 16 || (password.length >= 12 && kinds >= 3) -> "Strong"
        password.length >= 12 || kinds >= 3 -> OctoStrings.t("join.strength_good")
        else -> OctoStrings.t("join.strength_weak")
    }
}

// Accepts an invite on this device: the new member's name and the
// password they choose go to the family page, which makes the account. The
// caller then signs in with that username and password, like any typed
// sign-in. `home`, from the link, is the server's home network address:
// tried when `address` can't be reached at all (no connection, or its
// certificate failed), never after the server turned the invite down.
suspend fun joinWithInvite(
    address: HttpUrl,
    token: String,
    displayName: String,
    password: String,
    http: OkHttpClient,
    home: HttpUrl? = null,
): JoinOutcome = orAtHome(address, home) { at ->
    joining(at, { OctoStrings.t("join.refused") }) {
        val username = FamilyWeb(at, http).join(token, password, displayName)
        JoinOutcome.SignedUp(username, password, at)
    }
}

// Signs up at the address that works from anywhere; when that can't be
// reached at all and the link named a home address, signs up there instead.
// A certificate question from home is asked; otherwise the first answer
// stands.
private suspend fun orAtHome(address: HttpUrl, home: HttpUrl?, join: suspend (HttpUrl) -> JoinOutcome): JoinOutcome {
    val first = join(address)
    val unreached = (first is JoinOutcome.Failed && first.unreachable) || first is JoinOutcome.Untrusted
    if (home == null || home == address || !unreached) return first
    val second = join(home)
    return when {
        second is JoinOutcome.SignedUp -> second
        second is JoinOutcome.Untrusted && first !is JoinOutcome.Untrusted -> second
        else -> first
    }
}

private suspend fun joining(address: HttpUrl, refused: () -> String, join: suspend () -> JoinOutcome.SignedUp): JoinOutcome = try {
    val made = join()
    if (made.username.isBlank()) JoinOutcome.Failed(OctoStrings.t("join.no_username")) else made
} catch (e: SubsonicException.WrongCredentials) {
    JoinOutcome.Failed(shown(e.words, refused))
} catch (e: SubsonicException.Unreachable) {
    when {
        // Like a certificate question, the home address may still work.
        e.isDistrusted() -> JoinOutcome.Failed(DISTRUSTED_MESSAGE, unreachable = true)
        e.cause is SSLException -> JoinOutcome.Untrusted(address.host)
        else -> JoinOutcome.Failed(OctoStrings.t("join.unreachable"), unreachable = true)
    }
} catch (e: SubsonicException.NotSubsonic) {
    val gateway = e.gateway
    if (gateway != null) {
        JoinOutcome.Failed(GatewayWords.failure(gateway, e.loginSent), gateway = gateway, loginSent = e.loginSent)
    } else {
        JoinOutcome.Failed(
            when {
                e.status == 404 -> OctoStrings.t("join.no_family_signup")
                e.status != null -> shown(e.words) { OctoStrings.t("join.not_octo") }
                else -> OctoStrings.t("join.not_octo")
            },
        )
    }
} catch (e: SubsonicException) {
    JoinOutcome.Failed(shown(e.words, refused))
}
