package app.winters.octo.subsonic

import app.winters.octo.subsonic.gateway.isGatewayCookie
import app.winters.octo.subsonic.gateway.jsonBody
import app.winters.octo.subsonic.gateway.notSubsonic
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

// Who a family page sign-in is.
@Serializable
data class FamilyWebUser(val username: String = "", val role: String = "")

// A member just added by a manager, and the link that invites them.
@Serializable
data class FamilyMemberAdded(
    val member: FamilyMember = FamilyMember(),
    val inviteLink: String = "",
    val links: FamilyLinkChoices? = null,
    val inviteDays: Int = 7,
    val anywhereAvailable: Boolean = true,
    val awayAllowed: Boolean = true,
    val homeOnly: Boolean = false,
    val publicUrl: String? = null,
) {
    override fun toString() = "FamilyMemberAdded(member=${member.username})"
}

// A fresh sign-up link: a new invite for a member who has not signed up
// yet, or, after a manager resets their password, one to choose a new one.
// The same shape answers both.
@Serializable
data class FamilyNewInvite(
    val inviteLink: String = "",
    val links: FamilyLinkChoices? = null,
    val inviteDays: Int = 7,
    val expires: String? = null,
    val anywhereAvailable: Boolean = true,
    val awayAllowed: Boolean = true,
    val homeOnly: Boolean = false,
    val publicUrl: String? = null,
) {
    override fun toString() = "FamilyNewInvite(anywhereAvailable=$anywhereAvailable)"
}

// The presets a manager picks for a new member.
enum class FamilyPreset { CoAdmin, Member, Listener, Kid }

enum class MemberFiles(val wire: String) {
    Keep("keep"),
    Promote("promote"),
    Delete("delete"),
}

enum class Removal { Done, Working, Gone }

const val NOT_MEMBER = "not_member"

val SubsonicException.alreadyLeft: Boolean
    get() = this is SubsonicException.WrongCredentials && (status == 401 || (status == 403 && reason == NOT_MEMBER))

// The family page's calls (/api/family): JSON both ways. From an app
// signed in to the server, each call carries the same sign-in as every
// Subsonic call (`sign` adds it to the address), so no password is ever
// asked for. Without one (joining with an invite, before this device has a
// sign-in) the page's cookie, kept only as long as this object, signs in
// the new member after the invite is accepted.
class FamilyWeb(
    private val server: HttpUrl,
    http: OkHttpClient,
    private val sign: ((HttpUrl) -> HttpUrl)? = null,
) {
    private val cookies = object : CookieJar {
        private val kept = mutableListOf<Cookie>()

        // A sign-in page's cookies are kept by the client's own security,
        // never here, so a request never carries one twice.
        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val own = cookies.filterNot { isGatewayCookie(it.name) }
            kept.removeAll { old -> own.any { it.name == old.name } }
            kept += own
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> = kept.filter { it.matches(url) }
    }

    private val http = http.newBuilder().cookieJar(cookies).build().speakingTo(server)

    // Accepts an invite: the new member's name and the password they chose.
    // Signs this page in as them, and answers their username.
    suspend fun join(token: String, password: String, displayName: String): String =
        call("POST", "join", body("token" to token, "password" to password, "displayName" to displayName.trim()), FamilyWebUser.serializer()).username

    private fun body(vararg fields: Pair<String, String>) = JsonObject(fields.associate { (k, v) -> k to JsonPrimitive(v) })

    // A manager adds a member, and gets the link that invites them. Then
    // whether they may listen away from home is set as an edit to their
    // abilities.
    suspend fun addMember(username: String, displayName: String, preset: FamilyPreset, away: Boolean = true): FamilyMemberAdded {
        val added = call(
            "POST",
            "members",
            body("username" to username.trim(), "displayName" to displayName.trim(), "preset" to preset.name),
            FamilyMemberAdded.serializer(),
        )
        val name = added.member.username.ifBlank { username.trim() }
        call(
            "PUT",
            "members/${encodeComponent(name)}",
            JsonObject(mapOf("edits" to JsonObject(mapOf("away" to JsonPrimitive(away))))),
            FamilyMember.serializer(),
        )
        return added
    }

    // A new invite link for a member, in place of the last one.
    suspend fun newInvite(username: String): FamilyNewInvite =
        call("POST", "members/${encodeComponent(username)}/invite", null, FamilyNewInvite.serializer())

    // A manager resets a member's password: it stops working at once, and
    // the answer is a new single-use link to choose another.
    suspend fun resetMember(username: String): FamilyNewInvite =
        call("POST", "members/${encodeComponent(username)}/reset", null, FamilyNewInvite.serializer())

    suspend fun removeMember(username: String, confirm: String, files: MemberFiles, keepAccount: Boolean): Removal {
        val choices = JsonObject(
            mapOf(
                "confirm" to JsonPrimitive(confirm.trim()),
                "files" to JsonPrimitive(files.wire),
                "keepAccount" to JsonPrimitive(keepAccount),
            ),
        )
        return try {
            removal(exchange("DELETE", "members/${encodeComponent(username)}", choices))
        } catch (e: SubsonicException.NotSubsonic) {
            if (e.status == 404 && e.words != null) Removal.Gone else throw e
        }
    }

    suspend fun leave(confirm: String): Removal = removal(exchange("POST", "me/leave", body("confirm" to confirm.trim())))

    private fun removal(reply: Reply): Removal = if (reply.status == 202) Removal.Working else Removal.Done

    private suspend fun <T> call(method: String, path: String, body: JsonObject?, serializer: kotlinx.serialization.KSerializer<T>): T =
        callOrNull(method, path, body, serializer) ?: json.decodeFromString(serializer, "{}")

    // As `call`, but an empty answer (204) is null.
    private suspend fun <T> callOrNull(method: String, path: String, body: JsonObject?, serializer: kotlinx.serialization.KSerializer<T>): T? {
        val reply = exchange(method, path, body)
        if (reply.text.isBlank()) return null
        return try {
            jsonIn(reply.language).decodeFromString(serializer, reply.text)
        } catch (e: IllegalArgumentException) {
            throw SubsonicException.NotSubsonic(NOT_LIKE_SUBSONIC)
        }
    }

    private suspend fun exchange(method: String, path: String, body: JsonObject?): Reply {
        val plain = server.newBuilder().addPathSegment("api").addPathSegment("family").addEncodedPathSegments(path).build()
        val url = sign?.invoke(plain) ?: plain
        val payload = if (method == "GET") null else (body?.let { json.encodeToString(JsonObject.serializer(), it) } ?: "{}").toRequestBody(JSON)
        val request = Request.Builder().url(url).header("X-Octo-Family", "1").header("Accept", "application/json").method(method, payload).build()
        return try {
            val response = http.newCall(request).await()
            withContext(Dispatchers.IO) {
                response.use {
                    // A sign-in page in front of the server is named; the
                    // family page's own refusals keep their own words.
                    if (!it.isSuccessful) throw it.notSubsonic(path).takeIf { page -> page.gateway != null } ?: failure(it.code, it.body.string(), it.wordsLanguage())
                    Reply(it.code, it.jsonBody(path), it.wordsLanguage())
                }
            }
        } catch (e: IOException) {
            throw SubsonicException.Unreachable(e)
        }
    }

    private class Reply(val status: Int, val text: String, val language: String)

    private fun failure(status: Int, body: String, language: String): SubsonicException {
        val answer = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val said = answer?.let { it["message"] ?: it["error"] }?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
        val words = said?.let { ServerWords(it, language) }
        val reason = answer?.get("code")?.jsonPrimitive?.contentOrNull
        return when (status) {
            401, 403 -> SubsonicException.WrongCredentials(said ?: REFUSED, words, status, reason)
            404 -> SubsonicException.NotSubsonic(said ?: NO_FAMILY_PAGE, status, words = words)
            410 -> SubsonicException.NotFound(said ?: INVITE_GONE, words)
            else -> SubsonicException.Server(status, said ?: SAID_NO, words = words)
        }
    }

    private companion object {
        const val REFUSED = "family:refused"
        const val NO_FAMILY_PAGE = "family:no_family_page"
        const val INVITE_GONE = "family:invite_gone"
        const val SAID_NO = "family:said_no"
        val JSON = "application/json".toMediaType()
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
        }
        val byLanguage = ConcurrentHashMap<String, Json>()

        fun jsonIn(language: String): Json = byLanguage.getOrPut(language) { json.readingWordsIn(language) }
    }
}
