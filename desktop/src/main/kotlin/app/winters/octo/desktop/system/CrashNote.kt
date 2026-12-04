package app.winters.octo.desktop.system

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import app.winters.octo.diagnostics.crash.JvmCrashText
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class NoteKind(val word: String) { Crash("crash"), Error("error"), Freeze("freeze") }

// `<kind>-<atMs>-<startMs>-<n>.txt`: the note's header line has no room for a
// kind or a process start, so the file's name carries them.
data class NoteName(val kind: NoteKind, val atMs: Long, val startMs: Long, val n: Int) {
    fun fileName(): String = "${kind.word}-$atMs-$startMs-$n.txt"

    companion object {
        private val PATTERN = Regex("""^(crash|error|freeze)-(\d+)-(\d+)-(\d+)\.txt$""")

        fun parse(name: String): NoteName? {
            val m = PATTERN.matchEntire(name) ?: return null
            val kind = NoteKind.entries.first { it.word == m.groupValues[1] }
            return NoteName(kind, m.groupValues[2].toLong(), m.groupValues[3].toLong(), m.groupValues[4].toInt())
        }
    }
}

object CrashNote {
    const val NOTES_PER_RUN = 20
    const val KEPT_PER_KIND = 10
    const val RESERVE_BYTES = 64 * 1024
    const val FOLDER = "crash-notes"

    private class State(val dir: File, val clock: () -> Long, val processStartMs: Long, val onNote: (File) -> Unit)

    @Volatile private var state: State? = null
    private val reserve = AtomicReference<ByteArray?>(ByteArray(RESERVE_BYTES))
    private val seen: MutableSet<Throwable> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Throwable, Boolean>()))
    private val signatures = ConcurrentHashMap<String, Boolean>()
    private val counter = AtomicInteger()
    private val written = AtomicInteger()
    private val lock = Any()
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    // The folder for notes under `logs`. Nothing is recorded before this.
    fun install(
        dir: File,
        clock: () -> Long = System::currentTimeMillis,
        processStartMs: Long = ProcessHandle.current().info().startInstant().map { it.toEpochMilli() }.orElse(clock()),
        onNote: (File) -> Unit = {},
    ) {
        runCatching { dir.mkdirs() }
        state = State(dir, clock, processStartMs, onNote)
    }

    // For tests: forget everything this run recorded.
    fun reset() {
        state = null
        seen.clear()
        signatures.clear()
        counter.set(0)
        written.set(0)
        reserve.set(ByteArray(RESERVE_BYTES))
    }

    // Records `error` as a note and returns its file, or null when it was
    // already recorded, is over a limit, or could not be written. Never throws.
    fun record(thread: Thread?, error: Throwable, kind: NoteKind): File? {
        val freed = reserve.getAndSet(null)
        try {
            return write(thread, error, kind)
        } catch (_: Throwable) {
            return null
        } finally {
            if (kind != NoteKind.Crash || freed == null) {
                try {
                    reserve.compareAndSet(null, ByteArray(RESERVE_BYTES))
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun recordFreeze(thread: Thread, stack: Array<StackTraceElement>): File? {
        val error = FrozenWindow().also { it.stackTrace = stack }
        return record(thread, error, NoteKind.Freeze)
    }

    // An uncaught-exception handler that records, then always hands on.
    fun chain(next: Thread.UncaughtExceptionHandler?, kind: NoteKind = NoteKind.Error): Thread.UncaughtExceptionHandler =
        Thread.UncaughtExceptionHandler { thread, error ->
            try {
                record(thread, error, kind)
            } catch (_: Throwable) {
            } finally {
                next?.uncaughtException(thread, error)
            }
        }

    // Compose's default window handler shows a dialog, closes the window and
    // rethrows on the event thread, so a window failure is a crash. The
    // rethrow reaches `chain` and is skipped there as already recorded.
    @OptIn(ExperimentalComposeUiApi::class)
    fun windowFactory(next: WindowExceptionHandlerFactory): WindowExceptionHandlerFactory =
        WindowExceptionHandlerFactory { window ->
            val inner = next.exceptionHandler(window)
            WindowExceptionHandler { error ->
                try {
                    record(Thread.currentThread(), error, NoteKind.Crash)
                } catch (_: Throwable) {
                } finally {
                    inner.onException(error)
                }
            }
        }

    private fun write(thread: Thread?, error: Throwable, kind: NoteKind): File? {
        val s = state ?: return null
        if (!seen.add(error)) return null
        val now = s.clock()
        val threadWord = if (thread?.name == "main" || thread?.name?.startsWith("AWT-EventQueue") == true) "main" else "other"
        val text = JvmCrashText.note(
            timeText = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()).format(stamp),
            thread = threadWord,
            atMs = now,
            version = System.getProperty("octo.version") ?: "unknown",
            build = System.getProperty("octo.build") ?: "0",
            system = "${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")} java ${System.getProperty("java.version")}",
            error = error,
        )
        if (kind != NoteKind.Crash) {
            val parsed = JvmCrashText.parse(text) ?: return null
            val signature = JvmCrashText.summarize("desktop", kind.word, parsed)?.signature ?: return null
            synchronized(lock) {
                if (written.get() >= NOTES_PER_RUN) return null
                if (signatures.putIfAbsent(signature, true) != null) return null
                written.incrementAndGet()
            }
        }
        val name = NoteName(kind, now, s.processStartMs, counter.incrementAndGet()).fileName()
        val part = File(s.dir, "$name.part")
        val done = File(s.dir, name)
        synchronized(lock) {
            s.dir.mkdirs()
            part.writeText(text, Charsets.UTF_8)
            Files.move(part.toPath(), done.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        runCatching { s.onNote(done) }
        runCatching { prune(s.dir) }
        return done
    }

    // The newest KEPT_PER_KIND notes of the JVM kinds stay; the collector's
    // poison guard reads them as proof of a death.
    private fun prune(dir: File) {
        val notes = dir.listFiles().orEmpty().mapNotNull { f -> NoteName.parse(f.name)?.let { it to f } }
        notes.groupBy { it.first.kind }.values.forEach { group ->
            group.sortedByDescending { it.first.atMs }.drop(KEPT_PER_KIND).forEach { it.second.delete() }
        }
    }

    // The error a freeze note carries: the event thread's captured stack.
    class FrozenWindow : RuntimeException("The window did not respond")
}
