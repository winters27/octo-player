// Octo Connect's wire contract (octoConnect v1 and v2): the models a device reports and reads,
// the places where each install last had the music, the actions one of a person's devices sends
// another, the server's event stream, and the /rest/octoConnect* calls. Every name the server
// reads or writes for it lives here.
package app.winters.octo.subsonic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Response
import java.io.IOException

const val CONNECT_EXTENSION = "octoConnect"
const val CONNECT_VERSION = 1

/** The octoConnect version whose servers keep places and answer octoConnectResume. */
const val CONNECT_PLACES_VERSION = 2
const val CONNECT_QUEUE_IDS_MAX = 400
const val CONNECT_QUEUE_ROWS_MAX = 40
internal const val CONNECT_IDLE_SECONDS = 45L
internal const val CONNECT_EVENTS = "octoConnectEvents"

/** A move waits on the server while the target starts, up to its 32 s cap: these calls read for 40 s. */
internal const val CONNECT_MOVE_READ_MS = 40_000L
internal val CONNECT_MOVE_ENDPOINTS = setOf("octoConnectTransfer", "octoConnectResume")

/** Server error codes after which reconnecting cannot help: the sign-in is wrong or gone. */
val CONNECT_STOP_CODES: Set<Int> = setOf(40, 41, 43, 44, 50)

/** HTTP answers (a sign-in gateway's) after which reconnecting cannot help either. */
val CONNECT_STOP_STATUSES: Set<Int> = setOf(401, 403)

/** Whether this error means the sign-in is wrong or gone, so reconnecting cannot help. */
fun SubsonicException.stopsConnect(): Boolean = when (this) {
    is SubsonicException.WrongCredentials -> true
    is SubsonicException.AuthNotSupported -> true
    is SubsonicException.Server -> code in CONNECT_STOP_CODES
    is SubsonicException.NotSubsonic -> status in CONNECT_STOP_STATUSES
    else -> false
}

/** Whether the server lists octoConnect at [version]: 1 for Connect itself, 2 for places and take-here. */
suspend fun SubsonicClient.hasConnect(version: Int = CONNECT_VERSION): Boolean = supports(CONNECT_EXTENSION, version)

/** The error codes Connect answers carry that the apps act on. */
object ConnectErrorCode {
    const val TARGET_SLOW = "target_slow"
    const val SUPERSEDED = "superseded"
    const val CHANGED = "changed"
    const val NO_PLACE = "no_place"
    const val UNKNOWN_COMMAND = "unknown_command"
    const val TRANSFER_EXPIRED = "transfer_expired"
    const val NOT_CONNECTED = "not_connected"
    const val UNREACHABLE = "unreachable"
    const val NOT_PLAYABLE = "not_playable"
}

internal val connectJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
    coerceInputValues = true
}

@Serializable
data class ConnectCapabilities(
    val canReceivePlayback: Boolean = false,
    val canControlVolume: Boolean = false,
    val canPlayOutside: Boolean = false,
    val canPlayRadio: Boolean = false,
    val autoplayRestricted: Boolean = false,
)

@Serializable
data class ConnectSleepTimer(
    val kind: String,
    val endsAtServerMs: Long? = null,
    val remainingSongs: Int? = null,
) {
    companion object {
        const val TIME = "time"
        const val END_OF_TRACK = "end_of_track"
        const val AFTER_SONGS = "after_songs"
    }
}

object ConnectTrackKind {
    const val LIBRARY = "library"
    const val OUTSIDE = "outside"
    const val RADIO = "radio"
    const val LOCAL = "local"
}

object ConnectRepeat {
    const val OFF = "off"
    const val ALL = "all"
    const val ONE = "one"
}

@Serializable
data class ConnectNowPlaying(
    val trackId: String? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverArtId: String? = null,
    val durationMs: Long = 0,
    val kind: String = ConnectTrackKind.LIBRARY,
    val playableRemotely: Boolean = true,
    val stationId: String? = null,
    val stationUuid: String? = null,
    val stationName: String? = null,
)

@Serializable
data class ConnectQueueRow(
    val index: Int,
    val trackId: String? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverArtId: String? = null,
    val durationMs: Long = 0,
    val kind: String = ConnectTrackKind.LIBRARY,
    val playableRemotely: Boolean = true,
)

/** One of the person's devices as the server last heard it. */
@Serializable
data class ConnectDevice(
    val deviceId: String,
    val name: String = "",
    val platform: String = "",
    val appVersion: String = "",
    val online: Boolean = true,
    val isActive: Boolean = false,
    val revision: Long = 0,
    val updatedAtServerMs: Long = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val playbackRate: Float = 1f,
    val volume: Float? = null,
    val muted: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: String = ConnectRepeat.OFF,
    val sleepTimer: ConnectSleepTimer? = null,
    val current: ConnectNowPlaying? = null,
    val queueIndex: Int? = null,
    val queueCount: Int = 0,
    val queueRevision: Long = 0,
    val queueWindowOffset: Int = 0,
    val queueTrackIds: List<String>? = null,
    val localTrackOffsets: List<Int>? = null,
    val queueTracks: List<ConnectQueueRow>? = null,
    val radioSeedId: String? = null,
    val capabilities: ConnectCapabilities = ConnectCapabilities(),
    val baseDeviceId: String? = null,
)

/**
 * Where one install of the person's has the music now ([live]) or last had it. [session] is the
 * server time its listening session began, and keys a dismissal; [positionMs] is the place at
 * the server time [positionAtServerMs].
 */
@Serializable
data class ConnectPlace(
    val baseDeviceId: String,
    val deviceId: String? = null,
    val name: String = "",
    val platform: String = "",
    val live: Boolean = false,
    val playing: Boolean = false,
    val session: Long = 0,
    val playedAtServerMs: Long = 0,
    val positionMs: Long = 0,
    val positionAtServerMs: Long = 0,
    val current: ConnectNowPlaying? = null,
    val queueCount: Long = 0,
) {
    val trackId: String? get() = current?.trackId
}

/** Reads a list of places, leaving out a row it cannot read or that names no install or no song. */
object ConnectPlacesSerializer : KSerializer<List<ConnectPlace>> {
    private val list = ListSerializer(ConnectPlace.serializer())
    override val descriptor: SerialDescriptor = list.descriptor

    override fun serialize(encoder: Encoder, value: List<ConnectPlace>) = list.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<ConnectPlace> {
        val json = decoder as? JsonDecoder ?: return list.deserialize(decoder)
        val rows = json.decodeJsonElement() as? JsonArray ?: return emptyList()
        return rows.mapNotNull { row ->
            runCatching { json.json.decodeFromJsonElement(ConnectPlace.serializer(), row) }.getOrNull()
                ?.takeIf { it.baseDeviceId.isNotBlank() && it.current != null }
        }
    }
}

/**
 * A snapshot or devices update: every device of the person, which one plays, and (from servers
 * listing octoConnect 2) every install's place. [places] is null when the event carried none:
 * an older server, or [placesUnavailable] when the server could not read them this time.
 */
@Serializable
data class ConnectDevices(
    val serverNowMs: Long = 0,
    val selfDeviceId: String? = null,
    val activeDeviceId: String? = null,
    val activeRevision: Long = 0,
    val devices: List<ConnectDevice> = emptyList(),
    val selfBaseDeviceId: String? = null,
    @Serializable(with = ConnectPlacesSerializer::class)
    val places: List<ConnectPlace>? = null,
    val placesUnavailable: Boolean = false,
)

/** What this device reports about its playback. Queue fields left null keep their last value. */
@Serializable
data class ConnectReport(
    val name: String? = null,
    val platform: String? = null,
    val appVersion: String? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val playbackRate: Float = 1f,
    val volume: Float? = null,
    val muted: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: String = ConnectRepeat.OFF,
    val sleepTimer: ConnectSleepTimer? = null,
    val current: ConnectNowPlaying? = null,
    val queueIndex: Int? = null,
    val queueCount: Int? = null,
    val queueRevision: Long? = null,
    val queueWindowOffset: Int? = null,
    val queueTrackIds: List<String>? = null,
    val localTrackOffsets: List<Int>? = null,
    val queueTracks: List<ConnectQueueRow>? = null,
    val radioSeedId: String? = null,
    val capabilities: ConnectCapabilities? = null,
    val explicitPlay: Boolean = false,
    val heartbeatMs: Int? = null,
    val listSerial: Long? = null,
    val playedOffline: Boolean = false,
    val playedOfflineAtServerMs: Long? = null,
)

@Serializable
data class ConnectStateReply(
    val ok: Boolean = false,
    val revision: Long? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class ConnectCommandReply(
    val accepted: Boolean = false,
    val commandId: String = "",
    val errorCode: String? = null,
    val ok: Boolean? = null,
    val message: String? = null,
)

@Serializable
data class ConnectTransferResult(
    val ok: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
    val skippedLocalCount: Int = 0,
    val skippedCurrentTitle: String? = null,
    val sleepTimerDropped: Boolean = false,
    val fromDevicePaused: Boolean = false,
)

/** The server's answer to an answer this device gave a command. */
@Serializable
data class ConnectAckReply(
    val ok: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * The answer to take-here: [MOVED] (the music moved here as a move does), [LOCAL] (the place is
 * stored only: [action] is the plan to start here), or a refusal with [errorCode].
 */
@Serializable
data class ConnectResumeReply(
    val ok: Boolean = false,
    val mode: String? = null,
    val action: ConnectLoadTransfer? = null,
    val errorCode: String? = null,
    val message: String? = null,
    val skippedLocalCount: Int = 0,
    val skippedCurrentTitle: String? = null,
    val sleepTimerDropped: Boolean = false,
    val fromDevicePaused: Boolean = false,
) {
    companion object {
        const val MOVED = "moved"
        const val LOCAL = "local"
    }
}

/** What a move carries to the device that takes the music over. */
@Serializable
data class ConnectLoadTransfer(
    val queueTrackIds: List<String> = emptyList(),
    val queueTracks: List<ConnectQueueRow> = emptyList(),
    val current: ConnectNowPlaying? = null,
    val startIndex: Int = 0,
    val positionMs: Long = 0,
    val play: Boolean = true,
    val shuffle: Boolean = false,
    val repeat: String = ConnectRepeat.OFF,
    val sleepTimer: ConnectSleepTimer? = null,
    val radioSeedId: String? = null,
    val fromDeviceName: String? = null,
    val skippedLocalCount: Int = 0,
    val skippedCurrentTitle: String? = null,
    val expiresAtServerMs: Long? = null,
    val positionAtServerMs: Long? = null,
    val giveUpAtServerMs: Long? = null,
)

/** Every action a device can be asked to carry out: by another device, or by the server itself. */
sealed class ConnectAction {
    data object Play : ConnectAction()
    data object Pause : ConnectAction()
    data object TogglePlay : ConnectAction()
    data object Stop : ConnectAction()
    data object Next : ConnectAction()
    data object Previous : ConnectAction()
    data class Seek(val positionMs: Long) : ConnectAction()
    data class SetVolume(val volume: Float, val muted: Boolean? = null) : ConnectAction()
    data class StepVolume(val delta: Float) : ConnectAction()
    data class SetShuffle(val enabled: Boolean) : ConnectAction()
    data class SetRepeat(val mode: String) : ConnectAction()
    data class JumpTo(val index: Int, val trackId: String? = null) : ConnectAction()
    data class PlayTracks(
        val trackIds: List<String>,
        val startIndex: Int = 0,
        val positionMs: Long? = null,
        val shuffle: Boolean? = null,
        val radioSeedId: String? = null,
    ) : ConnectAction()
    data class PlayNext(val trackIds: List<String>) : ConnectAction()
    data class AddToQueue(val trackIds: List<String>) : ConnectAction()
    data class MoveQueueItem(val fromIndex: Int, val toIndex: Int, val expectedQueueRevision: Long) : ConnectAction()
    data class RemoveQueueItem(val index: Int, val trackId: String?, val expectedQueueRevision: Long) : ConnectAction()
    data object ClearUpcoming : ConnectAction()
    data class PlayRadio(val stationId: String? = null, val stationUuid: String? = null) : ConnectAction()
    data object CancelSleepTimer : ConnectAction()

    /**
     * The server's: stop playing here, because of [reason] ("transferred", "playing_elsewhere",
     * "transfer_expired"). [commandId] names the move a "transfer_expired" ends.
     */
    data class PauseSystem(val reason: String, val byDeviceName: String?, val commandId: String? = null) : ConnectAction()

    /** The server's: take the music over, as [load] carries it. */
    data class LoadTransfer(val load: ConnectLoadTransfer) : ConnectAction()

    /** A type this app does not know yet; answered as unsupported. */
    data class Unknown(val name: String) : ConnectAction()

    val type: String
        get() = when (this) {
            Play -> "play"
            Pause -> "pause"
            TogglePlay -> "togglePlay"
            Stop -> "stop"
            Next -> "next"
            Previous -> "previous"
            is Seek -> "seek"
            is SetVolume -> "setVolume"
            is StepVolume -> "stepVolume"
            is SetShuffle -> "setShuffle"
            is SetRepeat -> "setRepeat"
            is JumpTo -> "jumpTo"
            is PlayTracks -> "playTracks"
            is PlayNext -> "playNext"
            is AddToQueue -> "addToQueue"
            is MoveQueueItem -> "moveQueueItem"
            is RemoveQueueItem -> "removeQueueItem"
            ClearUpcoming -> "clearUpcoming"
            is PlayRadio -> "playRadio"
            CancelSleepTimer -> "cancelSleepTimer"
            is PauseSystem -> "pauseSystem"
            is LoadTransfer -> "loadTransfer"
            is Unknown -> name
        }

    /** Whether only the server may send it. */
    val fromServer: Boolean get() = this is PauseSystem || this is LoadTransfer

    fun toJson(): JsonObject = buildJsonObject {
        put("type", type)
        when (val a = this@ConnectAction) {
            is Seek -> put("positionMs", a.positionMs)
            is SetVolume -> {
                put("volume", a.volume)
                a.muted?.let { put("muted", it) }
            }
            is StepVolume -> put("delta", a.delta)
            is SetShuffle -> put("enabled", a.enabled)
            is SetRepeat -> put("mode", a.mode)
            is JumpTo -> {
                put("index", a.index)
                a.trackId?.let { put("trackId", it) }
            }
            is PlayTracks -> {
                put("trackIds", connectJson.encodeToJsonElement(a.trackIds))
                put("startIndex", a.startIndex)
                a.positionMs?.let { put("positionMs", it) }
                a.shuffle?.let { put("shuffle", it) }
                a.radioSeedId?.let { put("radioSeedId", it) }
            }
            is PlayNext -> put("trackIds", connectJson.encodeToJsonElement(a.trackIds))
            is AddToQueue -> put("trackIds", connectJson.encodeToJsonElement(a.trackIds))
            is MoveQueueItem -> {
                put("fromIndex", a.fromIndex)
                put("toIndex", a.toIndex)
                put("expectedQueueRevision", a.expectedQueueRevision)
            }
            is RemoveQueueItem -> {
                put("index", a.index)
                a.trackId?.let { put("trackId", it) }
                put("expectedQueueRevision", a.expectedQueueRevision)
            }
            is PlayRadio -> {
                a.stationId?.let { put("stationId", it) }
                a.stationUuid?.let { put("stationUuid", it) }
            }
            is PauseSystem -> {
                put("reason", a.reason)
                a.byDeviceName?.let { put("byDeviceName", it) }
                a.commandId?.let { put("commandId", it) }
            }
            is LoadTransfer -> connectJson.encodeToJsonElement(a.load).jsonObject.forEach { (k, v) -> put(k, v) }
            else -> Unit
        }
    }

    companion object {
        fun fromJson(json: JsonObject): ConnectAction {
            val type = json.text("type").orEmpty()
            return try {
                when (type) {
                    "play" -> Play
                    "pause" -> Pause
                    "togglePlay" -> TogglePlay
                    "stop" -> Stop
                    "next" -> Next
                    "previous" -> Previous
                    "seek" -> Seek(json.long("positionMs") ?: 0)
                    "setVolume" -> SetVolume(json.float("volume") ?: 0f, json.bool("muted"))
                    "stepVolume" -> StepVolume(json.float("delta") ?: 0f)
                    "setShuffle" -> SetShuffle(json.bool("enabled") == true)
                    "setRepeat" -> SetRepeat(json.text("mode") ?: ConnectRepeat.OFF)
                    "jumpTo" -> JumpTo(json.long("index")?.toInt() ?: 0, json.text("trackId"))
                    "playTracks" -> PlayTracks(
                        json.ids("trackIds"),
                        json.long("startIndex")?.toInt() ?: 0,
                        json.long("positionMs"),
                        json.bool("shuffle"),
                        json.text("radioSeedId"),
                    )
                    "playNext" -> PlayNext(json.ids("trackIds"))
                    "addToQueue" -> AddToQueue(json.ids("trackIds"))
                    "moveQueueItem" -> MoveQueueItem(
                        json.long("fromIndex")?.toInt() ?: 0,
                        json.long("toIndex")?.toInt() ?: 0,
                        json.long("expectedQueueRevision") ?: 0,
                    )
                    "removeQueueItem" -> RemoveQueueItem(
                        json.long("index")?.toInt() ?: 0,
                        json.text("trackId"),
                        json.long("expectedQueueRevision") ?: 0,
                    )
                    "clearUpcoming" -> ClearUpcoming
                    "playRadio" -> PlayRadio(json.text("stationId"), json.text("stationUuid"))
                    "cancelSleepTimer" -> CancelSleepTimer
                    "pauseSystem" -> PauseSystem(json.text("reason").orEmpty(), json.text("byDeviceName"), json.text("commandId"))
                    "loadTransfer" -> LoadTransfer(connectJson.decodeFromJsonElement<ConnectLoadTransfer>(json))
                    else -> Unknown(type)
                }
            } catch (e: IllegalArgumentException) {
                Unknown(type)
            }
        }
    }
}

/** A command another device (or the server) sent this one. */
data class ConnectCommand(
    val commandId: String,
    val fromDeviceId: String?,
    val fromDeviceName: String?,
    val serverNowMs: Long,
    val action: ConnectAction,
)

/** The answer to a command this device sent. */
@Serializable
data class ConnectCommandAck(
    val commandId: String,
    val targetDeviceId: String? = null,
    val ok: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

sealed class ConnectEvent {
    data class Snapshot(val devices: ConnectDevices) : ConnectEvent()
    data class Devices(val devices: ConnectDevices) : ConnectEvent()
    data class Command(val command: ConnectCommand) : ConnectEvent()
    data class CommandAck(val ack: ConnectCommandAck) : ConnectEvent()
    data class Revoked(val reason: String) : ConnectEvent()

    /** The server forgot this device after it went quiet, and closes the stream: reconnect at once. */
    data class Stale(val reason: String) : ConnectEvent()

    companion object {
        /** The event for one SSE frame, or null for a frame this app does not read. */
        fun parse(name: String, data: String): ConnectEvent? {
            val json = runCatching { connectJson.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
            return try {
                when (name) {
                    "snapshot" -> Snapshot(connectJson.decodeFromJsonElement(json))
                    "devices" -> Devices(connectJson.decodeFromJsonElement(json))
                    "commandAck" -> CommandAck(connectJson.decodeFromJsonElement(json))
                    "revoked" -> Revoked(json.text("reason").orEmpty())
                    "stale" -> Stale(json.text("reason").orEmpty())
                    "command" -> {
                        val id = json.text("commandId") ?: return null
                        val action = (json["action"] as? JsonObject) ?: return null
                        Command(
                            ConnectCommand(
                                commandId = id,
                                fromDeviceId = json.text("fromDeviceId"),
                                fromDeviceName = json.text("fromDeviceName"),
                                serverNowMs = json.long("serverNowMs") ?: 0,
                                action = ConnectAction.fromJson(action),
                            ),
                        )
                    }
                    else -> null
                }
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

/**
 * Reads server-sent events a line at a time: `event:` names the next frame, `data:` lines join
 * with newlines, a blank line ends the frame, `:` lines are keepalives. CR LF and CR line ends
 * read the same as LF.
 */
class SseParser(private val onFrame: (name: String, data: String) -> Unit) {
    private var name = ""
    private val data = StringBuilder()
    private var hasData = false

    fun line(raw: String) {
        val text = raw.removeSuffix("\r")
        when {
            text.isEmpty() -> dispatch()
            text.startsWith(":") -> Unit
            else -> {
                val colon = text.indexOf(':')
                val field = if (colon < 0) text else text.substring(0, colon)
                val value = if (colon < 0) "" else text.substring(colon + 1).removePrefix(" ")
                when (field) {
                    "event" -> name = value
                    "data" -> {
                        if (hasData) data.append('\n')
                        data.append(value)
                        hasData = true
                    }
                }
            }
        }
    }

    private fun dispatch() {
        if (hasData) onFrame(name.ifEmpty { "message" }, data.toString())
        name = ""
        data.setLength(0)
        hasData = false
    }
}

/** The calls the Connect engine needs, so tests can stand in for the server. */
interface ConnectTransport {
    /** Reads the event stream until it ends. Throws [SubsonicException] when it cannot open or drops. */
    suspend fun events(onEvent: suspend (ConnectEvent) -> Unit)
    suspend fun devices(): ConnectDevices
    suspend fun report(report: ConnectReport): ConnectStateReply
    suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction): ConnectCommandReply
    suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?): ConnectAckReply

    /** Tells the server the move [commandId] is still starting here, so it keeps waiting (octoConnect 2 only). */
    suspend fun progress(commandId: String, fromDeviceId: String?): ConnectAckReply
    suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean): ConnectTransferResult

    /** Takes the music of the install [fromBaseDeviceId] here (octoConnect 2 only). */
    suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities): ConnectResumeReply
    suspend fun leave()
}

/** Octo Connect over a signed-in [SubsonicClient]: its address, sign-in and device headers. */
class ConnectApi(private val client: SubsonicClient) : ConnectTransport {
    suspend fun supported(): Boolean = client.hasConnect(CONNECT_VERSION)

    suspend fun hasPlaces(): Boolean = client.hasConnect(CONNECT_PLACES_VERSION)

    override suspend fun events(onEvent: suspend (ConnectEvent) -> Unit) {
        val call = client.connectStreamCall()
        val response = client.openConnectStream(call)
        coroutineScope {
            val hangUp = launch {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                read(response, onEvent)
            } finally {
                hangUp.cancel()
                response.close()
            }
        }
    }

    private suspend fun read(response: Response, onEvent: suspend (ConnectEvent) -> Unit) {
        if (!response.isSuccessful) throw SubsonicException.NotSubsonic(NOT_LIKE_SUBSONIC, response.code)
        val type = response.header("Content-Type").orEmpty().lowercase()
        if (!type.startsWith("text/event-stream")) {
            val body = withContext(Dispatchers.IO) { response.body.string() }
            client.checkConnectAnswer(body)
            throw SubsonicException.Server(0, "The server ended Octo Connect's stream")
        }
        val frames = ArrayList<ConnectEvent>()
        val parser = SseParser { name, data -> ConnectEvent.parse(name, data)?.let(frames::add) }
        val source = response.body.source()
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = try {
                withContext(Dispatchers.IO) { source.readUtf8Line() }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw SubsonicException.Unreachable(e)
            } ?: break
            parser.line(line)
            if (frames.isNotEmpty()) {
                val ready = frames.toList()
                frames.clear()
                ready.forEach { onEvent(it) }
            }
        }
    }

    override suspend fun devices(): ConnectDevices =
        connectJson.decodeFromJsonElement(client.postConnect("octoConnectDevices", "{}"))

    override suspend fun report(report: ConnectReport): ConnectStateReply =
        connectJson.decodeFromJsonElement(client.postConnect("octoConnectState", connectJson.encodeToString(ConnectReport.serializer(), report)))

    override suspend fun command(targetDeviceId: String, commandId: String, action: ConnectAction): ConnectCommandReply {
        require(!action.fromServer) { "Only the server sends ${action.type}" }
        val body = buildJsonObject {
            put("targetDeviceId", targetDeviceId)
            put("commandId", commandId)
            put("action", action.toJson())
        }
        return connectJson.decodeFromJsonElement(client.postConnect("octoConnectCommand", body.toString()))
    }

    override suspend fun ack(commandId: String, fromDeviceId: String?, ok: Boolean, errorCode: String?, message: String?): ConnectAckReply {
        val body = buildJsonObject {
            put("commandId", commandId)
            fromDeviceId?.let { put("fromDeviceId", it) }
            put("ok", ok)
            errorCode?.let { put("errorCode", it) }
            message?.let { put("message", it) }
        }
        return connectJson.decodeFromJsonElement(client.postConnect("octoConnectAck", body.toString()))
    }

    override suspend fun progress(commandId: String, fromDeviceId: String?): ConnectAckReply {
        val body = buildJsonObject {
            put("commandId", commandId)
            fromDeviceId?.let { put("fromDeviceId", it) }
            put("progress", true)
        }
        return connectJson.decodeFromJsonElement(client.postConnect("octoConnectAck", body.toString()))
    }

    override suspend fun resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities): ConnectResumeReply {
        val body = buildJsonObject {
            put("fromBaseDeviceId", fromBaseDeviceId)
            put("expectTrackId", expectTrackId)
            put("capabilities", connectJson.encodeToJsonElement(ConnectCapabilities.serializer(), capabilities))
        }
        return connectJson.decodeFromJsonElement(client.postConnect("octoConnectResume", body.toString()))
    }

    override suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean): ConnectTransferResult {
        val body = buildJsonObject {
            fromDeviceId?.let { put("fromDeviceId", it) }
            put("toDeviceId", toDeviceId)
            put("play", play)
        }
        return connectJson.decodeFromJsonElement(client.postConnect("octoConnectTransfer", body.toString()))
    }

    override suspend fun leave() {
        client.postConnect("octoConnectLeave", "{}")
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong()

private fun JsonObject.float(key: String): Float? = (this[key] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull()

private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

private fun JsonObject.ids(key: String): List<String> =
    (this[key] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
