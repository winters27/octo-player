package app.winters.octo.diagnostics

import android.os.Build
import app.winters.octo.connection.modelName
import app.winters.octo.diagnostics.crash.JvmCrashText
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// The one note file 1.14.0 and before wrote; renamed to a note of its own
// before anything reads it.
const val CRASH_FILE = "crash.txt"

// The most one note keeps, and how many notes are kept.
const val CRASH_NOTE_MAX_BYTES = 64 * 1024
const val CRASH_NOTES_KEPT = 5

private const val OUT_OF_MEMORY = "java.lang.OutOfMemoryError"

// One crash note in the logs folder: when it was written, and its file.
data class NoteFile(val at: Long, val file: File)

// This phone as a report's `system` line: `Android <release>, <model>`.
fun thisSystemText(): String = "Android ${Build.VERSION.RELEASE}, ${modelName(Build.MANUFACTURER, Build.MODEL)}"

// A file written whole or not at all: beside the target, then moved over it.
internal fun writeWholeFile(file: File, text: String) {
    file.parentFile?.mkdirs()
    val part = File(file.path + ".part")
    part.writeText(text, Charsets.UTF_8)
    Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
}

// The crash notes: `crash-<epoch ms>.txt` in the logs folder, the newest five
// kept, each written to a `.part` file and moved into place so a reader never
// sees half a note.
object CrashNotes {
    private val NAME = Regex("""crash-(\d{1,18})(?:-(\d+))?\.txt""")
    private val AT = Regex("""(?:^|\s)at=(\d+)(?:\s|$)""")

    fun nameFor(at: Long, n: Int = 0): String = if (n == 0) "crash-$at.txt" else "crash-$at-$n.txt"

    // The notes, newest first. `.part` files and every other name are not notes.
    fun list(dir: File): List<NoteFile> =
        dir.listFiles { f -> f.isFile && NAME.matches(f.name) }.orEmpty()
            .mapNotNull { f -> NAME.matchEntire(f.name)?.let { NoteFile(it.groupValues[1].toLong(), f) } }
            .sortedWith(compareByDescending<NoteFile> { it.at }.thenByDescending { it.file.name })

    private fun free(dir: File, at: Long): File {
        var n = 0
        while (File(dir, nameFor(at, n)).exists() && n < 100) n++
        return File(dir, nameFor(at, n))
    }

    // Writes one note (cut to 64 KB), keeps the newest five, and answers the
    // file; null when it could not be written.
    fun write(dir: File, at: Long, bytes: ByteArray): File? {
        dir.mkdirs()
        val target = free(dir, at)
        val part = File(dir, target.name + ".part")
        return try {
            part.writeBytes(if (bytes.size > CRASH_NOTE_MAX_BYTES) bytes.copyOf(CRASH_NOTE_MAX_BYTES) else bytes)
            try {
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            prune(dir)
            target
        } catch (e: IOException) {
            runCatching { part.delete() }
            null
        }
    }

    // Deletes the notes past the newest five and any half-written note.
    fun prune(dir: File) {
        dir.listFiles { f -> f.isFile && f.name.startsWith("crash-") && f.name.endsWith(".txt.part") }?.forEach { runCatching { it.delete() } }
        list(dir).drop(CRASH_NOTES_KEPT).forEach { runCatching { it.file.delete() } }
    }

    // A 1.14.0 `crash.txt` becomes `crash-<at>.txt` (its own `at=`, else its
    // file time), so the newest-note readers and the collector find it.
    fun renameLegacy(dir: File) {
        val old = File(dir, CRASH_FILE)
        if (!old.isFile) return
        val text = runCatching { old.readText() }.getOrNull()
        val at = text?.lineSequence()?.firstOrNull()?.let { AT.find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: old.lastModified()
        val target = free(dir, at)
        runCatching { Files.move(old.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
        prune(dir)
    }

    // When a note was written and its text, or null when it cannot be read.
    fun read(file: File): Pair<Long, String>? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val at = text.lineSequence().firstOrNull()?.let { AT.find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: return null
        return at to text
    }

    // When each note naming an OutOfMemoryError was written.
    fun oomAts(dir: File): List<Long> = list(dir).mapNotNull { n ->
        val text = runCatching { n.file.readText() }.getOrNull() ?: return@mapNotNull null
        val note = JvmCrashText.parse(text) ?: return@mapNotNull null
        (note.header.atMs ?: n.at).takeIf { note.chain.any { it.className == OUT_OF_MEMORY } }
    }

    // The newest readable note as the details show it: every message
    // unescaped on lines of its own, never the raw `message=` line.
    fun newestRendered(dir: File): Pair<Long, String>? = list(dir).firstNotNullOfOrNull { n ->
        val text = runCatching { n.file.readText() }.getOrNull() ?: return@firstNotNullOfOrNull null
        n.at to (JvmCrashText.parse(text)?.let(JvmCrashText::render) ?: text)
    }
}
