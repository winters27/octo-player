package app.winters.octo.playback

// The type a download is made as when it is made smaller than the server's
// file. `param` is the Subsonic `format` the server is asked for, `mimeType`
// what a download of it is labeled before its bytes say otherwise, and
// `label` what people read. The order is the order the choices are shown in.
enum class DownloadFormat(val param: String, val mimeType: String, val label: String) {
    Opus("opus", "audio/opus", "Opus"),
    Aac("aac", "audio/aac", "AAC"),
    Mp3("mp3", "audio/mpeg", "MP3"),
    ;

    companion object {
        // The choice stored under `name`; anything else, a name from a newer
        // app included, is Opus, the default.
        fun named(name: String?): DownloadFormat = entries.firstOrNull { it.name == name } ?: Opus
    }
}

// What one Download format choice says under its name.
val DownloadFormat.detail: String
    get() = when (this) {
        DownloadFormat.Opus -> "Best sound for its size"
        DownloadFormat.Aac -> "Close to Opus, opens almost anywhere"
        DownloadFormat.Mp3 -> "Opens anywhere, a little worse for its size"
    }

// The line under the Download format setting, and its search line.
const val DOWNLOAD_FORMAT_TITLE = "Download format"
const val DOWNLOAD_FORMAT_HELP = "What smaller downloads are saved as"

// A download quality as people read it, in the format smaller downloads
// are made as: "128 kbps Opus", or "Original" for the file as it is.
fun downloadQualityLabel(kbps: Int?, format: DownloadFormat): String = kbps?.let { "$it kbps ${format.label}" } ?: "Original"

const val STREAM_FORMAT_TITLE = "Streaming format"
const val STREAM_FORMAT_HELP = "What smaller streams are sent as"
const val STREAM_FORMAT_MP3_ONLY = "MP3 for now: this server can't start the others partway through a song"

val DownloadFormat.streamDetail: String
    get() = when (this) {
        DownloadFormat.Opus -> "Best sound for the data it uses"
        DownloadFormat.Aac -> "Close to Opus for the data it uses"
        DownloadFormat.Mp3 -> "Works with every server, a little worse for the data it uses"
    }

fun streamFormatOf(picked: DownloadFormat?, hadSmallerStreams: Boolean): DownloadFormat =
    picked ?: if (hadSmallerStreams) DownloadFormat.Mp3 else DownloadFormat.Opus

const val TRANSCODE_OFFSET_EXTENSION = "transcodeOffset"

fun startsPartway(extensions: Set<String>, isOcto: Boolean): Boolean =
    isOcto || extensions.any { it.startsWith("$TRANSCODE_OFFSET_EXTENSION:") || it.startsWith("octo") }

fun streamFormatFrom(choice: DownloadFormat, startsPartway: Boolean): DownloadFormat =
    if (startsPartway) choice else DownloadFormat.Mp3
