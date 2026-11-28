package app.winters.octo.diagnostics

import android.content.Context
import android.os.Looper
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

// The crash note's file in the logs folder, and the most it keeps.
const val CRASH_FILE = "crash.txt"
const val CRASH_NOTE_MAX_BYTES = 64 * 1024

private const val OUT_OF_MEMORY = "java.lang.OutOfMemoryError"
private const val CAUSED_BY = "Caused by: "
private const val FRAME = "\tat "
private const val AT = "at="

// Notes an uncaught crash for a bug report, then hands it on to the handler
// that was there before: the thread's kind, each throwable's class with its
// frames, and the causes the same way, never a message (messages can hold
// file paths, and file names hold song titles). Only the newest crash is
// kept, at most 64 KB. The memory log gets a crash line too.
class CrashNote(
    private val dir: File,
    private val log: RollingLog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { note(thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    internal fun note(thread: Thread, error: Throwable) {
        val now = clock()
        val kind = if (thread === Looper.getMainLooper().thread) "main" else "other"
        val text = buildString {
            append("time=").append(localTime(now)).append(" thread=").append(kind).append(' ').append(AT).append(now).append('\n')
            val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            var current: Throwable? = error
            while (current != null && seen.add(current) && length < CRASH_NOTE_MAX_BYTES) {
                if (current !== error) append(CAUSED_BY)
                append(current.javaClass.name).append('\n')
                current.stackTrace.forEach { append(FRAME).append(it.toString()).append('\n') }
                current = current.cause
            }
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        dir.mkdirs()
        File(dir, CRASH_FILE).writeBytes(if (bytes.size > CRASH_NOTE_MAX_BYTES) bytes.copyOf(CRASH_NOTE_MAX_BYTES) else bytes)
        log.append(HealthLines.crash(localTime(now), listOf("thread" to kind, "class" to error.javaClass.name)))
    }

    companion object {
        // Installs the note for this process, ahead of the handler already there.
        fun install(context: Context) {
            val dir = logsDir(context)
            CrashNote(dir, RollingLog(dir)).install()
        }

        // When the note was written and its text, or null with no note.
        fun read(file: File): Pair<Long, String>? {
            val text = runCatching { file.readText() }.getOrNull() ?: return null
            val at = text.lineSequence().firstOrNull()?.split(' ')?.firstOrNull { it.startsWith(AT) }?.removePrefix(AT)?.toLongOrNull() ?: return null
            return at to text
        }

        // When the note was written, when it names an OutOfMemoryError.
        fun oomAt(file: File): Long? {
            val (at, text) = read(file) ?: return null
            val classes = text.lineSequence().drop(1).filter { it.isNotEmpty() && !it.startsWith(FRAME) }.map { it.removePrefix(CAUSED_BY) }
            return at.takeIf { OUT_OF_MEMORY in classes }
        }
    }
}
