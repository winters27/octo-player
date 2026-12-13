// What an Octo server itself sends on for the signed-in person, so the app
// does not send the same plays to the same place. The iPhone's
// ScrobbleLinks.swift is the same.
package app.winters.octo.subsonic

import kotlinx.serialization.Serializable

@Serializable
data class ScrobbleLinks(
    val scrobblingAllowed: Boolean = true,
    val listenBrainz: ListenBrainzLink = ListenBrainzLink(),
)

@Serializable
data class ListenBrainzLink(
    val linked: Boolean = false,
    val sharedToken: Boolean = false,
    val server: String = "ListenBrainz",
    val sending: Boolean = false,
    val valid: Boolean? = null,
    val account: String? = null,
)

// `account` is null where the server did not say whose the token is.
data class ServerListens(val server: String, val account: String?)

enum class ListenOverlap { None, Maybe, Same }

fun ScrobbleLinks.listens(): ServerListens? = listenBrainz
    .takeIf { scrobblingAllowed && it.sending && (it.sharedToken || (it.linked && it.valid != false)) }
    ?.let { ServerListens(it.server, it.account?.trim()?.ifEmpty { null }) }

fun ServerListens?.overlap(server: String, account: String): ListenOverlap = when {
    this == null || !this.server.equals(server, ignoreCase = true) -> ListenOverlap.None
    this.account == null || account.isBlank() -> ListenOverlap.Maybe
    this.account.equals(account, ignoreCase = true) -> ListenOverlap.Same
    else -> ListenOverlap.None
}

suspend fun SubsonicClient.scrobbleLinks(): ScrobbleLinks =
    get("getScrobbleLinks", mapOf("verify" to "true"), "scrobbleLinks", ScrobbleLinks.serializer())
