// Finds how a typed address answers (https or http, and on which port)
// before anything private is sent there: what to ask, what each answer means,
// and which address to sign in at. The iPhone's ServerSearch.swift is the
// same, and both run fixtures/gateway/address-search.json.
package app.winters.octo.subsonic

import app.winters.octo.subsonic.gateway.answerFacts
import app.winters.octo.subsonic.gateway.recognizeGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

// Octo's own port, then Navidrome's.
val USUAL_PORTS = listOf(5274, 4533)

const val LOOK_SECONDS = 6L
const val BETTER_ANSWER_MS = 1_000L

// Where the address's scheme came from. Automatic follows what is typed,
// Picked is the person's own choice, Given came with a kept server or a
// family link, and Found is where a search settled.
enum class SchemeSource { Automatic, Picked, Given, Found }

// Where the scheme comes from once the person types `rest` over the address.
// A scheme typed with it is their pick, and an emptied field starts over. An
// https that came with a kept server or a link stays as if picked; http never
// follows to another address by itself.
fun SchemeSource.afterTyping(rest: String, named: Scheme?, scheme: Scheme): SchemeSource = when {
    named != null -> SchemeSource.Picked
    rest.isBlank() -> SchemeSource.Automatic
    this == SchemeSource.Given && scheme == Scheme.Https -> SchemeSource.Picked
    this == SchemeSource.Given || this == SchemeSource.Found -> SchemeSource.Automatic
    else -> this
}

// Guarded is something that stands at the address and won't say more without
// a sign-in, a certificate or a moment to restart.
enum class AddressAnswer { Music, Guarded, Other, Nothing }

data class AddressLook(val answer: AddressAnswer, val movedTo: HttpUrl? = null)

sealed interface AddressResult {
    val url: HttpUrl

    data class Found(override val url: HttpUrl) : AddressResult

    data class AsksFirst(override val url: HttpUrl) : AddressResult

    data class NotFound(override val url: HttpUrl) : AddressResult
}

data class AddressSearch(
    val tries: List<HttpUrl>,
    val home: Boolean,
    val asksForPlain: Boolean,
    val usedHttps: Boolean,
    val otherwise: HttpUrl,
) {
    private val secure: HttpUrl = tries.first { it.isHttps }
    private val plain: List<HttpUrl> = tries.filterNot { it.isHttps }

    val triesPlain: Boolean get() = plain.isNotEmpty()
    val triesUsualPorts: Boolean get() = plain.size > 1

    // The address to sign in at once the looks so far decide it, or null
    // while one still running could change that. Where plain http has to be
    // asked about, it never wins over an https that stands there, certificate
    // trouble included.
    fun settle(looks: Map<HttpUrl, AddressLook>): AddressResult? {
        if (asksForPlain) {
            val answer = (looks[secure] ?: return null).answer
            if (answer == AddressAnswer.Music || answer == AddressAnswer.Guarded) return AddressResult.Found(secure)
        }
        for (url in tries) {
            val look = looks[url] ?: return null
            if (look.movedTo != null && look.answer != AddressAnswer.Other) return AddressResult.Found(look.movedTo)
            if (look.answer == AddressAnswer.Music) return if (asksForPlain && !url.isHttps) AddressResult.AsksFirst(url) else AddressResult.Found(url)
        }
        val guarded = tries.filter { looks[it]?.answer == AddressAnswer.Guarded }
        val stands = guarded.firstOrNull { it.isHttps } ?: guarded.firstOrNull()
        return if (stands != null && (stands.isHttps || !asksForPlain)) AddressResult.Found(stands) else AddressResult.NotFound(otherwise)
    }

    // A music server already answered, and only a better place for it is
    // still awaited.
    fun couldSettle(looks: Map<HttpUrl, AddressLook>): Boolean =
        looks.values.any { it.answer == AddressAnswer.Music } && (!asksForPlain || secure in looks)
}

// What to ask about a typed address, or null when there is nothing to find
// out. `kept` are the kept servers' addresses: one that was reached over
// https is never looked for without it, unless the person picked http.
// `plainRefused` is a sign-in that may not cross the internet readable.
fun addressSearch(
    rest: String,
    scheme: Scheme,
    source: SchemeSource,
    kept: Collection<HttpUrl> = emptyList(),
    plainRefused: Boolean = false,
): AddressSearch? {
    if (source == SchemeSource.Given || source == SchemeSource.Found) return null
    val secure = serverUrl(Scheme.Https, rest) ?: return null
    val plain = serverUrl(Scheme.Http, rest) ?: return null
    val home = isPrivateHost(plain)
    val picksPlain = source == SchemeSource.Picked && scheme == Scheme.Http
    val usedHttps = !picksPlain && kept.any { it.isHttps && it.host == secure.host && it.port == secure.port }
    val refused = plainRefused && !home
    if (refused && picksPlain) return null
    if (usedHttps || refused) return AddressSearch(listOf(secure), home, asksForPlain = true, usedHttps = usedHttps, otherwise = secure)
    val bare = secure.port != plain.port && plain.encodedPath == "/"
    val ports = if (bare) USUAL_PORTS.map { plain.newBuilder().port(it).build() } else emptyList()
    return AddressSearch(
        tries = if (picksPlain) listOf(plain) + ports + secure else listOf(secure, plain) + ports,
        home = home,
        asksForPlain = !picksPlain && (source == SchemeSource.Picked || !home),
        usedHttps = false,
        otherwise = if (scheme == Scheme.Http) plain else secure,
    )
}

// Asks every address at once and settles as soon as the answers allow.
suspend fun AddressSearch.run(betterAnswerMs: Long = BETTER_ANSWER_MS, look: suspend (HttpUrl) -> AddressLook): AddressResult = coroutineScope {
    val answers = Channel<Pair<HttpUrl, AddressLook>>(Channel.UNLIMITED)
    val asking = tries.map { url -> launch { answers.send(url to look(url)) } }
    val looks = HashMap<HttpUrl, AddressLook>()
    try {
        var settled = settle(looks)
        while (settled == null) {
            val next = if (couldSettle(looks)) withTimeoutOrNull(betterAnswerMs) { answers.receive() } else answers.receive()
            if (next != null) looks += next else tries.forEach { looks.getOrPut(it) { AddressLook(AddressAnswer.Nothing) } }
            settled = settle(looks)
        }
        settled
    } finally {
        asking.forEach { it.cancel() }
    }
}

// Asks one address who it is. The question names nobody and carries none of
// the form: no username, password, key, header, cookie or certificate.
// `http` must be a client with none of those either.
suspend fun lookAt(base: HttpUrl, http: OkHttpClient): AddressLook {
    val url = base.newBuilder().addPathSegments(LOOK_PATH)
        .addQueryParameter("v", "1.16.1").addQueryParameter("c", "Octo").addQueryParameter("f", "json").build()
    return try {
        http.newCall(Request.Builder().url(url).build()).await().use { response ->
            val hops = generateSequence(response) { it.priorResponse }.map { it.request.url }.toList().asReversed()
            val moved = hops.firstOrNull { !base.isHttps && it.isHttps && it.host == base.host }?.let(::baseOfLook)
            AddressLook(answerOf(response), moved)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        AddressLook(if (base.isHttps && metTls(e)) AddressAnswer.Guarded else AddressAnswer.Nothing)
    }
}

private const val LOOK_PATH = "rest/ping.view"
private const val LOOK_PEEK = 16 * 1024L
private val inTheWay = setOf(401, 403, 407, 502, 503, 504, 520, 521, 522, 523, 524, 530)

private fun answerOf(response: Response): AddressAnswer {
    val start = runCatching { response.peekBody(LOOK_PEEK).string() }.getOrDefault("")
    return when {
        "subsonic-response" in start -> AddressAnswer.Music
        response.code in inTheWay || recognizeGateway(response.answerFacts()) != null -> AddressAnswer.Guarded
        else -> AddressAnswer.Other
    }
}

// The server's address from where a look landed: "https://host/rest/ping.view"
// is "https://host/". Null when it landed anywhere else.
private fun baseOfLook(landed: HttpUrl): HttpUrl? {
    if (!landed.encodedPath.endsWith("/$LOOK_PATH")) return null
    return normalizeServerUrl(landed.newBuilder().encodedPath(landed.encodedPath.removeSuffix(LOOK_PATH)).query(null).build().toString())
}

// Whether a failed https look reached something that speaks TLS: a certificate
// was refused, or the far side answered with an alert of its own. A plain http
// server answers with neither.
internal fun metTls(e: Throwable): Boolean {
    val seen = HashSet<Throwable>()
    val queue = ArrayDeque(listOf(e))
    while (queue.isNotEmpty()) {
        val next = queue.removeFirst()
        if (!seen.add(next)) continue
        if (next is CertificateException || next is SSLPeerUnverifiedException) return true
        if (next is SSLException && next.message.orEmpty().contains("alert", ignoreCase = true)) return true
        next.cause?.let(queue::add)
        queue.addAll(next.suppressed)
    }
    return false
}

// An address as people name it: its host, with its port when one was typed.
fun namedAddress(url: HttpUrl): String = shownAddress(url).substringAfter("://")
