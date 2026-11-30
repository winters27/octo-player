package app.winters.octo.diagnostics

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The folder under the app's cache that the details provider hands out.
const val DETAILS_FOLDER = "details"

// How long a shared details file is kept for the app it went to.
const val DETAILS_KEPT_MS = 60 * 60_000L

// The details file and how it reaches another app: through the phone's own
// share sheet, readable only by the app picked, kept an hour or until the
// next share (the app it went to may read it late).
object BugDetailsShare {
    fun folder(context: Context): File = File(context.cacheDir, DETAILS_FOLDER)

    fun authority(context: Context): String = context.packageName + ".files"

    // The file's name for a share made at `nowMs`, in local time.
    fun fileName(nowMs: Long): String {
        val pattern = BugDetailsWords.FILE_NAME.substringAfter('<').substringBefore('>')
        return BugDetailsWords.FILE_NAME.replace("<$pattern>", SimpleDateFormat(pattern, Locale.US).format(Date(nowMs)))
    }

    // Writes the text as the only file in the folder, or answers null when
    // it cannot be written.
    fun write(folder: File, text: String, nowMs: Long): File? = runCatching {
        folder.mkdirs()
        folder.listFiles()?.forEach { it.delete() }
        File(folder, fileName(nowMs)).also { file ->
            file.writeText(text, Charsets.UTF_8)
            file.setLastModified(nowMs)
        }
    }.getOrNull()

    // Deletes the files shared more than an hour before `nowMs`.
    fun sweep(folder: File, nowMs: Long) {
        folder.listFiles()?.forEach { if (nowMs - it.lastModified() > DETAILS_KEPT_MS) it.delete() }
    }

    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    // The system share sheet for one details file, without `own`: Octo's own
    // screen that takes shared text, which would read the report as music.
    fun intent(stream: Uri, own: ComponentName): Intent {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, stream)
            .putExtra(Intent.EXTRA_SUBJECT, BugDetailsWords.SHARE_TITLE)
        // The chooser passes the read grant on only for addresses in the clip.
        send.clipData = ClipData.newRawUri(null, stream)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, BugDetailsWords.SHARE_TITLE).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(own))
    }
}
