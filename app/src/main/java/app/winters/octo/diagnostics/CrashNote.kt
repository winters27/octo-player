package app.winters.octo.diagnostics

import android.content.Context
import android.os.Looper
import app.winters.octo.BuildConfig
import app.winters.octo.diagnostics.crash.JvmCrashText
import java.io.File
import java.util.concurrent.atomic.AtomicReference

// Notes an uncaught crash for a bug report, then hands it on to the handler
// that was there before: the thread's kind, each throwable's class, scrubbed
// later and never here, its frames, and the causes the same way. The text is
// the shared note, written to a file of its own (the newest five are kept).
// The memory log gets a crash line too. A reserve is held from install and
// let go first thing in the handler, so writing the note has room to run
// after an out-of-memory crash.
class CrashNote(
    private val dir: File,
    private val log: RollingLog,
    private val version: String,
    private val build: String,
    private val system: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val reserve = AtomicReference<ByteArray?>(ByteArray(CRASH_NOTE_MAX_BYTES))

    fun install() {
        CrashNotes.renameLegacy(dir)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            reserve.getAndSet(null)
            runCatching { note(thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    internal fun note(thread: Thread, error: Throwable) {
        val now = clock()
        val kind = if (thread === Looper.getMainLooper().thread) "main" else "other"
        val text = JvmCrashText.note(localTime(now), kind, now, version, build, system, error)
        CrashNotes.write(dir, now, text.toByteArray(Charsets.UTF_8))
        log.append(HealthLines.crash(localTime(now), listOf("thread" to kind, "class" to error.javaClass.name)))
    }

    companion object {
        // Installs the note for this process, ahead of the handler already there.
        fun install(context: Context) {
            val dir = logsDir(context)
            CrashNote(dir, RollingLog(dir), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toString(), thisSystemText()).install()
        }
    }
}
