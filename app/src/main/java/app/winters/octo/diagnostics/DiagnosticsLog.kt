package app.winters.octo.diagnostics

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import app.winters.octo.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// How often the memory log takes a reading while the process lives.
const val MEMORY_LINE_EVERY_MS = 5 * 60_000L

// How long after Android asks for memory back the second reading is taken.
const val MEMORY_WARNING_AFTER_MS = 2_000L

// A launch's phases, in the order a launch reaches them.
const val PHASE_INIT = "init"
const val PHASE_INIT_END = "initEnd"
const val PHASE_FIRST_FRAME = "firstFrame"
const val PHASE_ACTIVE = "active"
val PHASES = listOf(PHASE_INIT, PHASE_INIT_END, PHASE_FIRST_FRAME, PHASE_ACTIVE)

// The files kept beside the memory log.
const val LAUNCHES_FILE = "launches.json"
const val EXITS_SEEN_FILE = "exits.seen"

// The folder of the memory log, the launch record and the crash note. It
// outlives cache clears and is left out of Android's backups.
fun logsDir(context: Context): File = File(context.filesDir, "logs")

// A time as the logs and the report write it: local, seconds always shown,
// no zone.
fun localTime(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(ms))

// Milliseconds since this process started.
fun sinceProcessStart(): Long = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()

// The memory log: a start line, the launch and the phases it reaches, the
// exits Android recorded since the last start, a memory reading every five
// minutes, and a line each time Android asks for memory back. Lines are
// written on the one writer thread in the order they were asked for, and a
// line that cannot be written is let go. A reading reads plain values the
// parts of the app keep up to date and builds none of those parts.
class DiagnosticsLog(
    private val dir: File,
    private val reader: MemoryReader,
    writer: CoroutineDispatcher,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val sinceStart: () -> Long = ::sinceProcessStart,
    private val paceMs: Long = MEMORY_LINE_EVERY_MS,
    private val exitRecords: () -> List<ExitRecord> = { emptyList() },
    private val launchKind: () -> String = { KIND_FOREGROUND },
) {
    private val scope = CoroutineScope(SupervisorJob() + writer)

    // The phases this process has logged; each is logged once.
    private val reached = HashSet<String>()

    val log = RollingLog(dir)
    val launches = LaunchRecord(File(dir, LAUNCHES_FILE), wallClock)

    // Called once, on the writer thread, when the first frame is drawn.
    @Volatile
    var onFirstFrame: (() -> Unit)? = null

    // The start, launch and exits lines, the first phase, then a memory
    // reading every `paceMs`. The launch's kind is read now, as the process
    // starts.
    fun start(initMs: Long) {
        val kind = launchKind()
        scope.launch {
            val time = localTime(wallClock())
            log.append(
                HealthLines.start(
                    time,
                    BuildConfig.VERSION_NAME,
                    "Android",
                    Build.VERSION.RELEASE,
                    "${Build.MANUFACTURER} ${Build.MODEL}",
                    listOf("api" to Build.VERSION.SDK_INT.toString()),
                ),
            )
            log.append(HealthLines.launch(time, kind, launches.begin(time, kind, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toString())))
            logNewExits(time)
        }
        phase(PHASE_INIT, initMs)
        scope.launch {
            while (isActive) {
                delay(paceMs)
                memoryNow()
            }
        }
    }

    // The launch reached `name`, `ms` after the process started. Only the
    // first time counts.
    fun phase(name: String, ms: Long = sinceStart()) {
        synchronized(reached) { if (!reached.add(name)) return }
        if (name == PHASE_FIRST_FRAME) runCatching { onFirstFrame?.invoke() }
        scope.launch {
            log.append(HealthLines.phase(localTime(wallClock()), name, ms))
            launches.phase(name)
        }
    }

    // Takes a reading, writes it as a memory line, and answers it. The
    // launch record notes the time and the footprint, for how long this
    // launch ran.
    fun memoryNow(): MemoryReading {
        val reading = reader.read()
        log.append(
            HealthLines.memory(
                localTime(wallClock()),
                sinceStart() / 60_000L,
                reading.footprintMb,
                reading.availableMb,
                reading.app,
                reading.playing,
                reading.tapHops,
                reading.extra,
            ),
        )
        launches.alive(reading.footprintMb)
        return reading
    }

    // Android asked for memory back at `level`: the footprint now and
    // MEMORY_WARNING_AFTER_MS later.
    fun trimmed(level: Int) {
        scope.launch {
            val before = reader.footprintMb()
            delay(MEMORY_WARNING_AFTER_MS)
            val after = reader.footprintMb()
            log.append(HealthLines.memoryWarning(localTime(wallClock()), before, after, listOf("level" to level.toString())))
        }
    }

    // A line from the crash collector: a fixed word and a count.
    fun collector(event: CollectorEvent, count: Int) {
        log.append(CollectorLines.line(localTime(wallClock()), event, count))
    }

    // Deletes the details files shared more than an hour ago.
    fun sweepDetails(folder: File) {
        scope.launch { BugDetailsShare.sweep(folder, wallClock()) }
    }

    internal fun stop() = scope.cancel()

    // One exits line for the exits newer than the newest one already
    // logged, none when there are none.
    private fun logNewExits(time: String) {
        val seenFile = File(dir, EXITS_SEEN_FILE)
        val seen = runCatching { seenFile.readText().trim().toLong() }.getOrDefault(0L)
        val fresh = exitRecords().filter { it.timestamp > seen }
        if (fresh.isEmpty()) return
        HealthLines.exits(time, ExitKinds.counts(fresh, CrashNotes.oomAts(dir)))?.let(log::append)
        runCatching {
            dir.mkdirs()
            seenFile.writeText(fresh.maxOf { it.timestamp }.toString())
        }
    }

    companion object {
        // This process's log, once the app has started it.
        @Volatile
        var current: DiagnosticsLog? = null
            private set

        // Starts this process's memory log, and deletes details files shared
        // more than an hour ago.
        fun begin(context: Context, initMs: Long) {
            val app = context.applicationContext
            val log = DiagnosticsLog(
                logsDir(app),
                MemoryReader(app),
                Dispatchers.IO.limitedParallelism(1),
                exitRecords = { ExitKinds.read(app, 0L) },
                launchKind = { LaunchKinds.current(app) },
            )
            current = log
            log.start(initMs)
            log.sweepDetails(BugDetailsShare.folder(app))
        }

        // The launch reached `name`.
        fun mark(name: String) {
            current?.phase(name)
        }

        // Android asked for memory back.
        fun memoryWarning(level: Int) {
            current?.trimmed(level)
        }

        // Whether a trim level is a memory warning. The screen going away
        // (20) comes on every Home press and asks for nothing a leak would
        // show, so it writes no line. Before Android 14 the app moving to
        // the back list (40) comes with it and writes none either; from
        // Android 14 on, 20 and 40 are the only levels Android sends, and 40
        // is the one that says the app may now be stopped for memory.
        fun warnsAt(level: Int, sdk: Int = Build.VERSION.SDK_INT): Boolean =
            level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
                (level != ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    }
}
