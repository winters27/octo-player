package app.winters.octo.subsonic

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val SONG_FIX_EXTENSION = "octoSongFix"

const val SONG_FIX_ACTION_PUT_BACK = "putBack"
const val SONG_FIX_ACTION_REPLACE = "replace"
const val SONG_FIX_ACTION_REQUEST_FIX = "requestFix"

private val ACTIVE_FIX_STATES = setOf(
    "queued",
    "waiting",
    "working",
    "searching",
    "downloading",
    "checking",
    "replacing",
    "running",
    "pending",
    "inprogress",
)

@Serializable
enum class FixIssue(val wire: String) {
    @SerialName("instrumental")
    Instrumental("instrumental"),

    @SerialName("wrongVersion")
    WrongVersion("wrongVersion"),

    @SerialName("qualityGlitch")
    QualityGlitch("qualityGlitch"),

    @SerialName("metadata")
    Metadata("metadata"),
    ;

    companion object {
        fun of(text: String?): FixIssue? =
            entries.firstOrNull { it.wire.equals(text?.trim(), ignoreCase = true) }
    }
}

@Serializable
enum class WrongVersionKind(val wire: String) {
    @SerialName("clean")
    Clean("clean"),

    @SerialName("liveOrAcoustic")
    LiveOrAcoustic("liveOrAcoustic"),

    @SerialName("remixOrSpeed")
    RemixOrSpeed("remixOrSpeed"),

    @SerialName("differentSong")
    DifferentSong("differentSong"),
    ;

    companion object {
        fun of(text: String?): WrongVersionKind? =
            entries.firstOrNull { it.wire.equals(text?.trim(), ignoreCase = true) }
    }
}

@Serializable
enum class ReloadMode(val wire: String) {
    @SerialName("restart")
    Restart("restart"),

    @SerialName("keepPosition")
    KeepPosition("keepPosition"),

    @SerialName("none")
    None("none"),
    ;

    companion object {
        fun of(text: String?): ReloadMode =
            entries.firstOrNull { it.wire.equals(text?.trim(), ignoreCase = true) } ?: None
    }
}

@Serializable
enum class FixOrigin(val wire: String) {
    @SerialName("library")
    Library("library"),

    @SerialName("stream")
    Stream("stream"),
    ;

    companion object {
        fun of(text: String?): FixOrigin =
            entries.firstOrNull { it.wire.equals(text?.trim(), ignoreCase = true) } ?: Library
    }
}

@Serializable
data class PutBackInfo(
    val available: Boolean = false,
    val action: String? = null,
    val swappedAt: String? = null,
    val wasSummary: String? = null,
    val nowSummary: String? = null,
    val summary: String? = null,
)

@Serializable
data class MetadataPaths(
    val canLookupTags: Boolean = false,
    val canSwapCover: Boolean = false,
    val canChooseLyrics: Boolean = false,
    val canOpenManage: Boolean = false,
) {
    val anyAvailable: Boolean
        get() = canLookupTags || canSwapCover || canChooseLyrics || canOpenManage
}

@Serializable
data class SongFixSnapshot(
    val fixId: String? = null,
    @Serializable(with = LooseString::class) val id: String = "",
    val issue: FixIssue? = null,
    val mismatch: WrongVersionKind? = null,
    val state: String = "",
    val stageText: String? = null,
    val candidateIndex: Int? = null,
    val candidateTotal: Int? = null,
    val reloadMode: ReloadMode = ReloadMode.None,
    @Serializable(with = LooseString::class) val revision: String? = null,
    val detail: String? = null,
    val putBackAvailable: Boolean = false,
    val searchId: String? = null,
) {
    private val normalizedState: String
        get() = state.trim().lowercase()

    val isActive: Boolean
        get() = searchId.isNullOrBlank() && normalizedState in ACTIVE_FIX_STATES

    val isTerminal: Boolean
        get() = !isActive

    val isDone: Boolean
        get() = normalizedState == "done"

    val isRequested: Boolean
        get() = normalizedState == "requested"

    val isNotFound: Boolean
        get() = normalizedState == "notfound"

    val isFailed: Boolean
        get() = normalizedState == "failed" || normalizedState == "busy"
}

@Serializable
data class SongFixOptions(
    @Serializable(with = LooseString::class) val id: String = "",
    val origin: FixOrigin = FixOrigin.Library,
    val canReplace: Boolean = false,
    val canRequestFix: Boolean = false,
    val canEditMetadata: Boolean = false,
    val canPickManually: Boolean = false,
    val canPickStreamVersion: Boolean = false,
    val canOpenManage: Boolean = false,
    val roleReason: String? = null,
    val serverMode: String = "octo",
    val putBack: PutBackInfo? = null,
    val activeFix: SongFixSnapshot? = null,
    val metadataPaths: MetadataPaths = MetadataPaths(),
)
