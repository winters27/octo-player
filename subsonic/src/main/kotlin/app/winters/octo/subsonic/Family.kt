package app.winters.octo.subsonic

import app.winters.octo.subsonic.gateway.jsonBody
import java.io.IOException
import okhttp3.Request
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The OpenSubsonic extension an Octo server lists while Family is on: one
// owner, members with their own libraries and devices, and the abilities
// the owner gives each of them. Listed only while the owner has it on.
const val OCTO_FAMILY = "octoFamily"

// Who an account is in the family. Owner and CoAdmin manage it; Unmanaged
// is an account the family rules do not touch.
@Serializable
enum class FamilyRole { Owner, CoAdmin, Member, Listener, Kid, Unmanaged }

// What adding an outside song does for this account: adds it straight to
// their library, asks for a copy, or only saves a link that plays from
// the source.
@Serializable
enum class AddToLibrary { Direct, Request, SaveOnly }

// The quality a copy is asked in. Best takes the best copy the server
// finds; the order here is lowest first, so a limit can be compared.
@Serializable
enum class RequestQuality {
    Mp3,
    Flac,
    Best,
    ;

    // Whether asking in this quality is within a limit of `max`.
    fun allowedUnder(max: RequestQuality) = ordinal <= max.ordinal
}

// Where a device listens from: on the home network or away from it.
@Serializable
enum class FamilyPlace { Home, Away }

@Serializable
enum class FamilyRequestKind { Song, Album, Upgrade, Import, PlaylistAdd, Fix }

@Serializable
data class FixRequestSpec(
    val issue: String = "",
    val mismatch: String? = null,
    val songId: String? = null,
)

@Serializable
enum class FamilyRequestState { Pending, Approved, Declined, Cancelled, Done, Failed }

// How a request that is Done was met: a new download, a song the shared
// library already had, or a copy another member already had on the
// server, added without a second download.
@Serializable
enum class FamilyRequestOutcome { Downloaded, AlreadyShared, AddedFromFamily }

// The platform an Octo app runs on, as a sign-in hand-over names it.
enum class FamilyPlatform(val wire: String) {
    Android("Android"),
    Windows("Windows"),
    MacOs("macOS"),
    Linux("Linux"),
    Ios("iOS"),
}

// How a stream is sent: the file as it is, or Opus at a lower bitrate.
@Serializable
enum class StreamQuality(val kbps: Int) {
    Original(0),
    High(256),
    Standard(160),
    DataSaver(96),
}

// The account's own audio quality at home and away, and the family's
// limits on it (0 for none), as the server keeps them.
@Serializable
data class FamilyQuality(
    val home: StreamQuality = StreamQuality.Original,
    val away: StreamQuality = StreamQuality.Original,
    val familyLimitKbps: Int = 0,
    val familyAwayLimitKbps: Int = 0,
)

// Who picks a device's audio quality: the account's own setting, or the
// app on the device (only the family's limit applies then).
@Serializable
enum class DeviceQualityMode { Account, App }

// What the owner lets an account do. A limit of 0 means no limit, and a
// stream cap of 0 means the original file.
@Serializable
data class FamilyAbilities(
    val addToLibrary: AddToLibrary = AddToLibrary.Direct,
    val requestQuality: RequestQuality = RequestQuality.Best,
    val autoApprove: Boolean = false,
    val weeklyRequestLimit: Int = 0,
    // In kbps; 0 is the original.
    val streamCap: Int = 0,
    val awayCap: Int = 0,
    val away: Boolean = true,
    val devicesAtOnce: Int = 0,
    val downloadFiles: Boolean = true,
    val offlineCopies: Boolean = true,
    val share: Boolean = true,
    val importPlaylists: Boolean = true,
    val cleanOnly: Boolean = false,
    val familyPlaylistsEdit: Boolean = true,
    val manageFamily: Boolean = false,
    val approveRequests: Boolean = false,
    val storageLimitGb: Int = 0,
    val instantFromFamily: Boolean = true,
    // Where the songs they add land, as the server names it: "Own" (their
    // own library) or "Shared" (the shared library). Read as text, so an
    // older server (none) or a newer name reads as their own library.
    @SerialName("musicGoesTo") val musicGoesToName: String = MUSIC_GOES_TO_OWN,
) {
    val musicGoesToShared: Boolean get() = musicGoesToName == MUSIC_GOES_TO_SHARED
}

// The server's names for where a member's songs land.
const val MUSIC_GOES_TO_OWN = "Own"
const val MUSIC_GOES_TO_SHARED = "Shared"

// The signed-in account as the family sees it.
@Serializable
data class FamilyMe(
    val username: String = "",
    val displayName: String = "",
    // The role as the server names it; `role` reads it when this app knows it.
    @SerialName("role") val roleName: String = FamilyRole.Unmanaged.name,
    val managed: Boolean = false,
    val abilities: FamilyAbilities = FamilyAbilities(),
    val requestsThisWeek: Int = 0,
    val storageUsedBytes: Long = 0,
    val place: FamilyPlace = FamilyPlace.Home,
    // Null for the owner and for unmanaged accounts.
    val deviceId: String? = null,
    val quality: FamilyQuality = FamilyQuality(),
    val ownerName: String? = null,
    val mayLeave: Boolean? = null,
    val listsImported: Int? = null,
    val songsWaiting: Int? = null,
) {
    // Null for a role a newer server has and this app does not know yet.
    val role: FamilyRole? get() = familyRole(roleName)
}

// One member, as a manager sees them.
@Serializable
data class FamilyMember(
    val username: String = "",
    val displayName: String = "",
    @SerialName("role") val roleName: String = FamilyRole.Member.name,
    val suspended: Boolean = false,
    val devices: Int = 0,
    val playingNow: Boolean = false,
    val pendingRequests: Int = 0,
    val storageUsedBytes: Long = 0,
    val storageLimitGb: Int = 0,
    // Where the songs they add land (FamilyAbilities.musicGoesToName).
    @SerialName("musicGoesTo") val musicGoesToName: String = MUSIC_GOES_TO_OWN,
    val removing: Boolean = false,
    @Contextual val removeProblem: ServerWords? = null,
) {
    val role: FamilyRole? get() = familyRole(roleName)
    val musicGoesToShared: Boolean get() = musicGoesToName == MUSIC_GOES_TO_SHARED
}

// A role by the name the server gives it, or null for one this app does
// not know.
fun familyRole(name: String): FamilyRole? = FamilyRole.entries.firstOrNull { it.name == name }

// A join or invite link two ways: through the server's outside address,
// which works anywhere, and through its home address.
@Serializable
data class FamilyLinkChoices(val anywhere: String? = null, val home: String? = null) {
    // Never print a link: it carries a code or an invite.
    override fun toString() = "FamilyLinkChoices(anywhere=${anywhere != null}, home=${home != null})"
}

// What a manager sees of the whole family.
@Serializable
data class FamilyManager(
    val members: List<FamilyMember> = emptyList(),
    val pendingRequests: Int = 0,
    val liveStreams: Int = 0,
)

// getFamily's answer. `manager` is there only for accounts that manage
// the family.
@Serializable
data class FamilyInfo(
    val me: FamilyMe = FamilyMe(),
    val manager: FamilyManager? = null,
)

// One request for a copy: a song, an album, a better copy of a library
// song, an import list or a family playlist addition.
@Serializable
data class FamilyRequest(
    val id: String = "",
    val username: String = "",
    val displayName: String = "",
    val kind: FamilyRequestKind = FamilyRequestKind.Song,
    val target: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverArt: String? = null,
    val quality: RequestQuality = RequestQuality.Best,
    val state: FamilyRequestState = FamilyRequestState.Pending,
    val created: String = "",
    val decided: String? = null,
    val decidedBy: String? = null,
    val note: String = "",
    @Contextual val failure: ServerWords? = null,
    val librarySongId: String? = null,
    // Set once it is Done.
    val outcome: FamilyRequestOutcome? = null,
    val fix: FixRequestSpec? = null,
    @Contextual val titleWords: ServerWords? = null,
)

@Serializable
internal data class FamilyRequests(val request: List<FamilyRequest> = emptyList())

// What a device is playing now.
@Serializable
data class FamilyDevicePlaying(
    val songId: String = "",
    val title: String = "",
    val artist: String = "",
)

// One device the account signed in from, noticed by the server: an Octo
// app, another Subsonic app, or the web player.
@Serializable
data class FamilyDevice(
    val id: String = "",
    val username: String = "",
    val name: String = "",
    val app: String = "",
    val firstSeen: String = "",
    val lastSeen: String = "",
    val place: FamilyPlace = FamilyPlace.Home,
    // Null while idle.
    val playing: FamilyDevicePlaying? = null,
    // The device asking.
    val current: Boolean = false,
    // Who picks its audio quality.
    val quality: DeviceQualityMode = DeviceQualityMode.Account,
)

@Serializable
internal data class FamilyDevices(val device: List<FamilyDevice> = emptyList())

// A member's one login: the username, and the server's addresses (the
// outside one, which works anywhere, and the home one). It works in any
// Subsonic app as well as Octo.
@Serializable
data class FamilyLogin(
    val username: String = "",
    val servers: FamilyLinkChoices = FamilyLinkChoices(),
    val anywhereAvailable: Boolean = true,
    // Whether this member may listen away from home at all.
    val awayAllowed: Boolean = true,
)

// The signed-in account's place in the family, with the whole family for
// a manager.
suspend fun SubsonicClient.family(): FamilyInfo =
    get("getFamily", key = "family", serializer = FamilyInfo.serializer())

// The signed-in account's requests, or with `all` every member's (managers
// only), optionally only those in one state.
suspend fun SubsonicClient.familyRequests(all: Boolean = false, state: FamilyRequestState? = null): List<FamilyRequest> =
    get(
        "getFamilyRequests",
        buildMap {
            if (all) put("all", "true")
            state?.let { put("state", it.name) }
        },
        "familyRequests",
        FamilyRequests.serializer(),
        FamilyRequests(),
    ).request

// Asks for a copy of an outside song or album, or a better copy of a
// library song. A song the server already has comes back Done at once,
// with how it was met.
suspend fun SubsonicClient.requestCopy(
    id: String,
    quality: RequestQuality = RequestQuality.Best,
    kind: FamilyRequestKind? = null,
): FamilyRequest =
    get(
        "requestCopy",
        buildMap {
            put("id", id)
            put("quality", quality.name)
            kind?.let { put("kind", it.name) }
        },
        "familyRequest",
        FamilyRequest.serializer(),
    )

// Takes back one of the signed-in account's own requests while it waits.
suspend fun SubsonicClient.cancelFamilyRequest(id: String): FamilyRequest =
    get("cancelFamilyRequest", mapOf("id" to id), "familyRequest", FamilyRequest.serializer())

// Approves or declines a member's request, with a note for them.
suspend fun SubsonicClient.decideFamilyRequest(id: String, approve: Boolean, note: String? = null): FamilyRequest =
    get(
        "decideFamilyRequest",
        buildMap {
            put("id", id)
            put("approve", approve.toString())
            note?.trim()?.takeIf(String::isNotEmpty)?.let { put("note", it) }
        },
        "familyRequest",
        FamilyRequest.serializer(),
    )

// The signed-in account's devices, or with `all` every member's (managers
// only).
suspend fun SubsonicClient.familyDevices(all: Boolean = false): List<FamilyDevice> =
    get(
        "getFamilyDevices",
        if (all) mapOf("all" to "true") else emptyMap(),
        "familyDevices",
        FamilyDevices.serializer(),
        FamilyDevices(),
    ).device

// Takes a device off the account's list. It comes back if it signs in again;
// signing a device out is done by changing the password.
suspend fun SubsonicClient.forgetFamilyDevice(id: String) = send("forgetFamilyDevice", listOf("id" to id))

// The signed-in member's login, for the Your login card.
suspend fun SubsonicClient.familyLogin(): FamilyLogin = get("getFamilyLogin", key = "familyLogin", serializer = FamilyLogin.serializer())

// Sets the account's own audio quality at home, away, or both; left out
// keeps what it is. Answers the quality as the server now has it.
suspend fun SubsonicClient.setFamilyQuality(home: StreamQuality? = null, away: StreamQuality? = null): FamilyQuality =
    get(
        "setFamilyQuality",
        buildMap {
            home?.let { put("home", it.name) }
            away?.let { put("away", it.name) }
        },
        "quality",
        FamilyQuality.serializer(),
        FamilyQuality(home ?: StreamQuality.Original, away ?: StreamQuality.Original),
    )

// Sets who picks one of the account's devices' audio quality.
suspend fun SubsonicClient.setFamilyDeviceQuality(id: String, mode: DeviceQualityMode): FamilyDevice =
    get("setFamilyDeviceQuality", mapOf("id" to id, "mode" to mode.name), "device", FamilyDevice.serializer(), FamilyDevice(id = id, quality = mode))

// Takes a song out of the signed-in member's own library. The server
// refuses songs of the shared library.
suspend fun SubsonicClient.removeFromMyLibrary(id: String) = send("removeFromMyLibrary", listOf("id" to id))

// Makes a family playlist every member can add to. `approveAdditions`
// (managers only) holds additions for a manager to approve.
suspend fun SubsonicClient.createFamilyPlaylist(name: String, approveAdditions: Boolean = false): PlaylistWithSongs =
    get(
        "createFamilyPlaylist",
        buildMap {
            put("name", name.trim())
            if (approveAdditions) put("approveAdditions", "true")
        },
        "playlist",
        PlaylistWithSongs.serializer(),
    )

// A sign-in hand-over just started on this device: its token, when it
// ends, the family page's address each way (`links`, each
// <base>/family/signin) and the server's address each way (`servers`).
@Serializable
data class FamilySignInStart(
    val token: String = "",
    val expires: String? = null,
    val links: FamilyLinkChoices = FamilyLinkChoices(),
    val servers: FamilyLinkChoices = FamilyLinkChoices(),
    val anywhereAvailable: Boolean = true,
) {
    override fun toString() = "FamilySignInStart(expires=$expires)"
}

// A device that redeemed this device's hand-over and waits for an answer.
@Serializable
data class FamilySignInPending(val id: String = "", val deviceName: String = "", val platform: String = "")

@Serializable
internal data class FamilySignInRedeemed(val id: String = "")

@Serializable
internal data class FamilySignInDecided(val state: String = "")

// How a redeemed hand-over stands, from the new device's side.
@Serializable
enum class FamilySignInState { Waiting, Allowed, Denied, Expired }

@Serializable
data class FamilySignInStatus(val state: FamilySignInState = FamilySignInState.Waiting, val box: String? = null) {
    override fun toString() = "FamilySignInStatus(state=$state)"
}

// Starts handing this device's sign-in to the same person's other device:
// a short-lived token for the QR code.
suspend fun SubsonicClient.startFamilySignIn(): FamilySignInStart =
    get("startFamilySignIn", key = "familySignIn", serializer = FamilySignInStart.serializer())

// The device that redeemed the token, or null while none has.
suspend fun SubsonicClient.familySignInPending(token: String): FamilySignInPending? =
    getOptional("getFamilySignInPending", mapOf("token" to token), "familySignInPending", FamilySignInPending.serializer())?.takeIf { it.id.isNotEmpty() }

// Allows or denies the device that redeemed the token.
suspend fun SubsonicClient.decideFamilySignIn(token: String, allow: Boolean) {
    getOptional("decideFamilySignIn", mapOf("token" to token, "allow" to allow.toString()), "familySignInDecided", FamilySignInDecided.serializer())
}

// The sealed sign-in for the allowed device, in a form body; the server
// cannot open it.
suspend fun SubsonicClient.putFamilySignInBox(token: String, box: String) = sendForm("putFamilySignInBox", listOf("token" to token, "box" to box))

// On the new device, with no sign-in: redeems the token from the QR code,
// naming this device, and answers the id to wait on. Open calls: no
// sign-in goes with them.
suspend fun redeemFamilySignIn(server: HttpUrl, http: OkHttpClient, token: String, deviceName: String, platform: FamilyPlatform): String =
    openCall(server, http, "redeemFamilySignIn", listOf("token" to token, "deviceName" to deviceName.trim(), "platform" to platform.wire), "familySignInRedeemed", FamilySignInRedeemed.serializer()).id

// How the redeemed hand-over stands, with the sealed sign-in once allowed.
suspend fun familySignInRedeem(server: HttpUrl, http: OkHttpClient, id: String): FamilySignInStatus =
    openCall(server, http, "getFamilySignInRedeem", listOf("id" to id), "familySignInRedeem", FamilySignInStatus.serializer())

private suspend fun <T> openCall(
    server: HttpUrl,
    http: OkHttpClient,
    endpoint: String,
    params: List<Pair<String, String>>,
    key: String,
    serializer: kotlinx.serialization.KSerializer<T>,
    clientName: String = "Octo",
): T {
    val url = server.newBuilder()
        .addPathSegment("rest")
        .addPathSegment(endpoint)
        .addQueryParameter("v", API_VERSION)
        .addQueryParameter("c", clientName)
        .addQueryParameter("f", "json")
        .apply { params.forEach { (name, value) -> addQueryParameter(name, value) } }
        .build()
    val (body, language) = try {
        val response = http.speakingTo(server).newCall(Request.Builder().url(url).build()).await()
        withContext(Dispatchers.IO) { response.use { it.jsonBody(endpoint) to it.wordsLanguage() } }
    } catch (e: IOException) {
        throw SubsonicException.Unreachable(e)
    }
    // A client only for reading the answer: it never makes a call.
    val reader = SubsonicClient(server, Credentials("", ""), http)
    return withContext(Dispatchers.Default) { reader.decode(body, key, serializer, null, language) }
}

internal suspend fun okhttp3.Call.awaitBody(endpoint: String): String {
    val response = await()
    return withContext(Dispatchers.IO) { response.use { it.jsonBody(endpoint) } }
}
