// A server of the listener's own that takes plays the way ListenBrainz does
// (Koito, Maloja): what a typed address means, where below it plays go, what
// each answer means, and the words for it. Nobody's key is part of the
// question: an address is asked who it is first, and the key goes only to
// one that answered. The iPhone's ListenServer.swift is the same, and both
// run fixtures/listens/listen-servers.json.
package app.winters.octo.listening

import app.winters.octo.connection.ownServerTrust
import app.winters.octo.connection.phoneTls
import app.winters.octo.subsonic.LOOK_SECONDS
import app.winters.octo.subsonic.Scheme
import app.winters.octo.subsonic.isPrivateHost
import app.winters.octo.subsonic.metTls
import app.winters.octo.subsonic.splitScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.internal.tls.OkHostnameVerifier
import java.io.IOException
import java.util.concurrent.TimeUnit

const val LISTENBRAINZ_NAME = "ListenBrainz"
const val MAX_LISTENS_TO_OWN_SERVER = 10
const val OWN_SERVER_SECONDS = 30L
const val MOST_ANSWER_BYTES = 64 * 1024L

private const val COMPATIBLE_PATH = "/apis/listenbrainz"
private val copiedTails = listOf("/submit-listens", "/validate-token", "/1")
private val listenBrainzHosts = setOf("listenbrainz.org", "www.listenbrainz.org", "api.listenbrainz.org")

object ListenWords {
    const val NOT_AN_ADDRESS = "Type the server's address, such as http://192.168.1.5:4110."
    const val SIGN_IN_IN_ADDRESS = "Leave the username and password out of the address. The API key goes in its own box."
    const val KEY_NOTE = "Make an API key in your Koito or Maloja server's own settings, then paste it here. It stays encrypted on this phone."

    fun notAListenServer(name: String) = "$name answered, but not the way ListenBrainz does. Check the address."

    fun trouble(name: String, status: Int) = "$name answered with an error ($status). Check that it is running."

    fun movedOnItsOwnHost(name: String, to: String) = "$name sends callers on to $to. Use that address instead."

    fun movedElsewhere(name: String, to: String) =
        "$name sends callers on to $to. If that is a sign-in page, use an address that skips it, such as the server's own on your network."

    fun untrusted(name: String) = "Your phone doesn't trust $name's certificate, so nothing was sent there."

    fun unreachable(name: String) = "Couldn't reach $name. Check the address, that it is running, and that you're on the right network."

    fun keyRefused(name: String) = "$name did not accept that API key. Copy it again from its settings."

    fun keyStopped(name: String) = "$name no longer accepts the saved API key. Paste a new one; plays wait here until then."

    fun notAnswering(name: String) = "$name isn't answering right now. Plays wait here until it does."

    fun answersOtherwise(name: String) = "$name answered, but not the way ListenBrainz does, so plays wait here. Check its address."

    fun serverSendsHere(name: String) = "Your server already sends its plays to this $name account. Choose Only songs on this phone so none count twice."

    fun serverSendsMaybeHere(name: String) =
        "Your server already sends its plays to $name. If that is this same account, choose Only songs on this phone so none count twice."

    fun serverSendsItsOwn(name: String) = "Your server sends its own plays to $name, so songs it also has are left out here."
}

sealed interface ListenAddress {
    data object ListenBrainz : ListenAddress

    data class Refused(val words: String) : ListenAddress

    data class Own(val tries: List<HttpUrl>, val home: Boolean, val asksForPlain: Boolean) : ListenAddress {
        val name: String get() = listenServerName(tries.first())
    }
}

fun listenAddress(typed: String): ListenAddress {
    val (named, rest) = splitScheme(typed.trim())
    if (rest.isBlank()) return if (named == null) ListenAddress.ListenBrainz else ListenAddress.Refused(ListenWords.NOT_AN_ADDRESS)
    if ("://" in rest) return ListenAddress.Refused(ListenWords.NOT_AN_ADDRESS)
    val plain = (Scheme.Http.prefix + rest).toHttpUrlOrNull()
    val secure = (Scheme.Https.prefix + rest).toHttpUrlOrNull()
    if (plain == null || secure == null) return ListenAddress.Refused(ListenWords.NOT_AN_ADDRESS)
    if (plain.host in listenBrainzHosts) return ListenAddress.ListenBrainz
    if (plain.username.isNotEmpty() || plain.password.isNotEmpty()) return ListenAddress.Refused(ListenWords.SIGN_IN_IN_ADDRESS)
    if (plain.query != null || plain.fragment != null) return ListenAddress.Refused(ListenWords.NOT_AN_ADDRESS)
    val home = isPrivateHost(plain)
    val tries = listOf(secure, plain).map(::withoutCopiedTail)
    return ListenAddress.Own(
        tries = if (home && named == Scheme.Http) tries.reversed() else tries,
        home = home,
        asksForPlain = !home || named == Scheme.Https,
    )
}

private fun withoutCopiedTail(url: HttpUrl): HttpUrl {
    val path = copiedTails.fold(url.encodedPath.trimEnd('/')) { kept, tail -> kept.removeSuffix(tail).trimEnd('/') }
    return url.newBuilder().encodedPath("$path/").build()
}

fun possibleBases(address: HttpUrl): List<HttpUrl> {
    val path = address.encodedPath.trimEnd('/')
    if (path.endsWith(COMPATIBLE_PATH)) return listOf(address)
    return listOf(address.newBuilder().encodedPath("$path$COMPATIBLE_PATH/").build(), address)
}

fun listenServerName(url: HttpUrl): String = originOf(url).substringAfter("://")

fun listenServerName(base: String): String = base.toHttpUrlOrNull()?.let(::listenServerName) ?: LISTENBRAINZ_NAME

fun shownListenAddress(base: String): String = base.trimEnd('/').removeSuffix(COMPATIBLE_PATH)

private fun originOf(url: HttpUrl): String = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().removeSuffix("/")

sealed interface ListenLook {
    data class Takes(val base: HttpUrl) : ListenLook
    data class Moved(val to: HttpUrl) : ListenLook
    data class Trouble(val status: Int) : ListenLook
    data object Untrusted : ListenLook
    data object Other : ListenLook
    data object Nothing : ListenLook
}

// What one answer to the key check, asked without a key, says of `base`;
// null when the next base may still be the one.
fun readListenLook(base: HttpUrl, asked: HttpUrl, status: Int, body: String, location: String?): ListenLook? {
    if (status in 300..399) {
        val onward = location?.let(asked::resolve) ?: return null
        return ListenLook.Moved(onward).takeIf { originOf(onward) != originOf(asked) }
    }
    val answer = jsonObjectIn(body)
    return when {
        answer != null && (status == 400 || status == 401 || (status == 200 && "valid" in answer)) -> ListenLook.Takes(base)
        status in 500..599 -> ListenLook.Trouble(status)
        else -> null
    }
}

internal fun jsonObjectIn(body: String): JsonObject? = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()

sealed interface ListenServerFound {
    data class Found(val base: HttpUrl) : ListenServerFound
    data class AsksFirst(val base: HttpUrl, val address: HttpUrl) : ListenServerFound
    data class Missed(val words: String) : ListenServerFound
}

// Where plain http has to be asked about, it never wins over an https that
// stands there.
fun ListenAddress.Own.settle(looks: Map<HttpUrl, ListenLook>): ListenServerFound {
    val secure = tries.first { it.isHttps }
    val stands = if (asksForPlain && looks[secure] != ListenLook.Nothing) listOf(secure) else tries
    for (url in stands) {
        val takes = looks[url] as? ListenLook.Takes ?: continue
        return if (asksForPlain && !url.isHttps) ListenServerFound.AsksFirst(takes.base, url) else ListenServerFound.Found(takes.base)
    }
    val tried = tries.map(::originOf)
    val telling = stands.firstOrNull { url ->
        val look = looks[url]
        look != null && look != ListenLook.Nothing && !(look is ListenLook.Moved && originOf(look.to) in tried)
    }
    return ListenServerFound.Missed(wordsFor(telling ?: stands.first(), telling?.let(looks::get) ?: ListenLook.Nothing))
}

private fun wordsFor(url: HttpUrl, look: ListenLook): String {
    val name = listenServerName(url)
    return when (look) {
        is ListenLook.Moved ->
            if (look.to.host == url.host) ListenWords.movedOnItsOwnHost(name, originOf(look.to)) else ListenWords.movedElsewhere(name, originOf(look.to))
        is ListenLook.Trouble -> ListenWords.trouble(name, look.status)
        ListenLook.Untrusted -> ListenWords.untrusted(name)
        ListenLook.Nothing -> ListenWords.unreachable(name)
        else -> ListenWords.notAListenServer(name)
    }
}

suspend fun ListenAddress.Own.find(http: OkHttpClient): ListenServerFound = coroutineScope {
    settle(tries.map { url -> async { url to lookForListens(url, http) } }.awaitAll().toMap())
}

private suspend fun lookForListens(address: HttpUrl, http: OkHttpClient): ListenLook = withContext(Dispatchers.IO) {
    try {
        possibleBases(address).firstNotNullOfOrNull { base ->
            val asked = base.resolve("1/validate-token")!!
            http.newCall(Request.Builder().url(asked).build()).execute().use { response ->
                readListenLook(base, asked, response.code, response.start(), response.header("Location"))
            }
        } ?: ListenLook.Other
    } catch (e: IOException) {
        if (address.isHttps && metTls(e)) ListenLook.Untrusted else ListenLook.Nothing
    }
}

internal fun Response.start(): String = peekBody(MOST_ANSWER_BYTES).string()

// The client that asks an address who it is: nothing of the signed-in
// server's goes with it, no redirect is followed, and a certificate from an
// authority the person installed on the phone is trusted, as for their
// music server.
fun listenLookClient(shared: OkHttpClient, userAgent: String): OkHttpClient =
    bareClient(shared)
        .addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", userAgent).build()) }
        .phoneTls(ownServerTrust())
        .callTimeout(LOOK_SECONDS, TimeUnit.SECONDS)
        .build()

fun ownServerClient(shared: OkHttpClient, userAgent: String, base: HttpUrl): OkHttpClient =
    listenBrainzClient(shared, userAgent, allowed = base).newBuilder()
        .phoneTls(ownServerTrust())
        .readTimeout(OWN_SERVER_SECONDS, TimeUnit.SECONDS)
        .callTimeout(2 * OWN_SERVER_SECONDS, TimeUnit.SECONDS)
        .build()

internal fun bareClient(shared: OkHttpClient): OkHttpClient.Builder =
    shared.newBuilder()
        .apply {
            interceptors().clear()
            networkInterceptors().clear()
        }
        .cookieJar(CookieJar.NO_COOKIES)
        .hostnameVerifier(OkHostnameVerifier)
        .followRedirects(false)
        .followSslRedirects(false)
