package app.winters.octo.ui.imports

import app.winters.octo.connection.shown
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ImportServiceLink
import app.winters.octo.subsonic.ServerWords
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// "Bring your music" as the phone and the desktop both show it: a tile for
// each service, a heads-up sheet with the steps on TuneMyMusic, its export
// page opened in the browser only from that sheet, then a wait for the file
// it saves, which comes back to Octo by a picker, a drop, a share or a paste.

const val IMPORT = "Import"
val BRING_YOUR_MUSIC: String get() = OctoStrings.t("imports.title")
val BRING_MY_MUSIC: String get() = OctoStrings.t("imports.bring_button")
val BRING_MORE: String get() = OctoStrings.t("imports.bring_more")
val USE_DOWNLOADED_FILE: String get() = OctoStrings.t("imports.use_downloaded_file")
val USE_A_FILE: String get() = OctoStrings.t("imports.use_a_file")
val PASTE_A_LIST: String get() = OctoStrings.t("imports.paste_a_list")
val ADD_THE_LIST: String get() = OctoStrings.t("imports.add_list")
val PASTED_LIST_NAME: String get() = OctoStrings.t("imports.pasted_list")
val SHOW_THE_STEPS: String get() = OctoStrings.t("imports.show_steps")
val OPEN_TUNEMYMUSIC_AGAIN: String get() = OctoStrings.t("imports.open_again")

// Every service Octo imports from, by the ids the server lists them under,
// and their names as one search text, for finding Bring your music by a
// service's name before the server has listed them.
val IMPORT_SERVICE_IDS = listOf(
    "spotify",
    "apple-music",
    "youtube-music",
    "amazon-music",
    "tidal",
    "deezer",
    "qobuz",
    "soundcloud",
    "pandora",
    "youtube",
    "yandex-music",
)
val IMPORT_SERVICE_WORDS: String = IMPORT_SERVICE_IDS.joinToString(" ") { it.replace('-', ' ') }

// What the grid says above its tiles.
val WHERE_TITLE: String get() = OctoStrings.t("imports.where_title")
val WHERE_LINE: String get() = OctoStrings.t("imports.where_line")

// The paste sheet's words.
val PASTE_LINE: String get() = OctoStrings.t("imports.paste_line")

// The file types a list can come in, by name ending.
val IMPORT_FILE_ENDINGS = listOf("txt", "csv", "zip", "json")

// Whether a file's name says it is a list Octo reads.
fun isImportFileName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in IMPORT_FILE_ENDINGS

// Where a "Bring your music" visit stands. A heads-up sheet opens over the
// step it came from and goes back to it.
sealed interface ImportStep {
    sealed interface Returnable : ImportStep

    // The grid of services.
    data object Choose : Returnable

    // The export page is open in the browser; the file comes back here.
    // `service` is null when a file is used without a service picked.
    data class Waiting(val service: ImportServiceLink?) : Returnable

    // A file or text on its way to the server.
    data class Sending(val service: ImportServiceLink?, val name: String) : ImportStep

    // The server read it: its own words, and the lists it made.
    data class Sent(val answer: ServerWords, val listIds: List<String> = emptyList()) : Returnable {
        val message: String get() = shown(answer) { OctoStrings.t("imports.sent") }
    }

    data class HeadsUp(val service: ImportServiceLink, val from: Returnable) : ImportStep
}

// The tile a step lights up, if any. Under a heads-up sheet, the step it
// came from.
val ImportStep.service: ImportServiceLink?
    get() = when (this) {
        is ImportStep.Waiting -> service
        is ImportStep.Sending -> service
        is ImportStep.HeadsUp -> from.service
        else -> null
    }

val ImportStep.waitingServiceId: String?
    get() = when (this) {
        is ImportStep.Waiting -> service?.id
        is ImportStep.HeadsUp -> (from as? ImportStep.Waiting)?.service?.id
        else -> null
    }

// The only export pages Octo opens: https on tunemymusic.com or
// www.tunemymusic.com, with no sign-in and the usual port. Answers the
// address as it will be opened, or null for anything else.
fun tuneMyMusicUrl(url: String): String? {
    val parsed = url.trim().toHttpUrlOrNull() ?: return null
    if (parsed.scheme != "https") return null
    if (parsed.host != "tunemymusic.com" && parsed.host != "www.tunemymusic.com") return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    if (parsed.port != 443) return null
    return parsed.toString()
}

// What to do on TuneMyMusic for this service.
fun waitingLine(service: ImportServiceLink): String =
    OctoStrings.t("imports.waiting_line", "tile" to service.tile.ifBlank { service.name })

// What to do with a file already saved, with no service picked.
val WAITING_ANY_LINE: String get() = OctoStrings.t("imports.waiting_any_line")

// The waiting step's heading.
fun waitingTitle(service: ImportServiceLink?): String =
    service?.let { OctoStrings.t("imports.waiting_title", "service" to it.name) } ?: OctoStrings.t("imports.waiting_title_any")

// Why an export page was not opened.
val NOT_TUNEMYMUSIC: String get() = OctoStrings.t("imports.not_tunemymusic")

val FILE_TOO_BIG: String get() = OctoStrings.t("imports.file_too_big")
val FILE_EMPTY: String get() = OctoStrings.t("imports.file_empty")
val NOT_A_LIST_FILE: String get() = OctoStrings.t("imports.not_a_list_file")
val FILE_UNREADABLE: String get() = OctoStrings.t("imports.file_unreadable")
