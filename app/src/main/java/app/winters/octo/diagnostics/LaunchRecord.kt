package app.winters.octo.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

// A launch the person started by opening Octo.
const val KIND_FOREGROUND = "foreground"
private const val BACKGROUND = "background:"
private const val MINUTE_MS = 60_000L

// The start reasons Android 15 and later give, by their numbers.
private const val START_ALARM = 0
private const val START_BACKUP = 1
private const val START_BOOT = 2
private const val START_BROADCAST = 3
private const val START_PROVIDER = 4
private const val START_JOB = 5
private const val START_LAUNCHER = 6
private const val START_RECENTS = 7
private const val START_PUSH = 9
private const val START_SERVICE = 10
private const val START_ACTIVITY = 11

// A process the person sees.
private const val IMPORTANCE_FOREGROUND = 100

@Serializable
private data class StoredLaunch(
    val time: String,
    val kind: String,
    val phase: String,
    val startedAt: Long,
    val lastAliveAt: Long,
    val footprintMb: Long? = null,
    val version: String? = null,
    val build: String? = null,
)

private val json = Json { ignoreUnknownKeys = true }
private val launchList = ListSerializer(StoredLaunch.serializer())

// The app's last launches in one small file: when each began, how it was
// started, the last phase it reached, and when it was last seen alive with
// its footprint then. A launch is added as its process starts; the newest
// ten are kept. A file that cannot be read starts over.
class LaunchRecord(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    // Whether this process's launch is the last one in the file.
    private var began = false

    // Adds this process's launch and answers the launch before it, or null.
    @Synchronized
    fun begin(time: String, kind: String, version: String? = null, build: String? = null): LaunchFacts? {
        val before = load()
        val now = clock()
        save((before + StoredLaunch(time, kind, PHASE_INIT, now, now, version = version, build = build)).takeLast(BugDetails.LAUNCHES_KEPT))
        began = true
        return before.lastOrNull()?.let { facts(it, current = false) }
    }

    // This launch reached `name`; a phase earlier than the one reached is
    // never written back.
    @Synchronized
    fun phase(name: String) = update { last ->
        val later = PHASES.indexOf(name) > PHASES.indexOf(last.phase)
        last.copy(phase = if (later) name else last.phase, lastAliveAt = clock())
    }

    // This launch is alive now, with this footprint when it was read.
    @Synchronized
    fun alive(footprintMb: Long?) = update { it.copy(lastAliveAt = clock(), footprintMb = footprintMb ?: it.footprintMb) }

    // Every kept launch, oldest first; the last is current when it is this
    // process's.
    @Synchronized
    fun facts(): List<LaunchFacts> {
        val all = load()
        return all.mapIndexed { i, launch -> facts(launch, current = began && i == all.lastIndex) }
    }

    // Every kept launch with when it started, its version and build, oldest
    // first; the last is this process's when `current`.
    @Synchronized
    fun entries(): List<LaunchEntry> {
        val all = load()
        return all.mapIndexed { i, l ->
            LaunchEntry(l.time, l.kind, l.phase, l.startedAt, l.lastAliveAt, l.footprintMb, l.version, l.build, current = began && i == all.lastIndex)
        }
    }

    private fun update(change: (StoredLaunch) -> StoredLaunch) {
        if (!began) return
        val all = load()
        val last = all.lastOrNull() ?: return
        save(all.dropLast(1) + change(last))
    }

    private fun facts(launch: StoredLaunch, current: Boolean) = LaunchFacts(
        time = launch.time,
        kind = launch.kind,
        phase = launch.phase,
        minutes = (launch.lastAliveAt - launch.startedAt).coerceAtLeast(0L) / MINUTE_MS,
        footprintMb = launch.footprintMb,
        current = current,
    )

    private fun load(): List<StoredLaunch> =
        runCatching { json.decodeFromString(launchList, file.readText()) }.getOrDefault(emptyList())

    // Written beside the file and moved over it, so a reader never sees half.
    private fun save(launches: List<StoredLaunch>) {
        runCatching {
            file.parentFile?.mkdirs()
            val next = File(file.path + ".next")
            next.writeText(json.encodeToString(launchList, launches))
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

// One kept launch as the collector reads it.
data class LaunchEntry(
    val time: String,
    val kind: String,
    val phase: String,
    val startedAt: Long,
    val lastAliveAt: Long,
    val footprintMb: Long?,
    val version: String?,
    val build: String?,
    val current: Boolean,
) {
    // A foreground launch that never drew its first frame.
    val endedDuringLaunch: Boolean get() = kind == KIND_FOREGROUND && phase != PHASE_FIRST_FRAME && phase != PHASE_ACTIVE

    fun facts(): LaunchFacts = LaunchFacts(time, kind, phase, (lastAliveAt - startedAt).coerceAtLeast(0L) / MINUTE_MS, footprintMb, current)
}

// Which launch a time belongs to: a launch's span runs from its start to the
// next launch's start, the newest one's without an end. A time before the
// first kept launch belongs to none.
object LaunchSpans {
    fun holding(entries: List<LaunchEntry>, at: Long): LaunchEntry? = entries.sortedBy { it.startedAt }.lastOrNull { it.startedAt <= at }

    // When the launch's span ends: the next launch's start, else the end of time.
    fun end(entries: List<LaunchEntry>, entry: LaunchEntry): Long =
        entries.sortedBy { it.startedAt }.firstOrNull { it.startedAt > entry.startedAt }?.startedAt ?: Long.MAX_VALUE

    // The launches up to and including `entry`, oldest first.
    fun upTo(entries: List<LaunchEntry>, entry: LaunchEntry): List<LaunchEntry> =
        entries.sortedBy { it.startedAt }.filter { it.startedAt <= entry.startedAt }
}

// How this process was started: by Android's own reason on Android 15 and
// later, otherwise by whether the app was in front as it started.
object LaunchKinds {
    fun current(context: Context): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) startReason(context)?.let { return kindOf(it) }
        val importance = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance
        return if (importance == IMPORTANCE_FOREGROUND) KIND_FOREGROUND else BACKGROUND + "unknown"
    }

    fun kindOf(reason: Int): String = when (reason) {
        START_LAUNCHER, START_RECENTS, START_ACTIVITY -> KIND_FOREGROUND
        START_SERVICE -> BACKGROUND + "service"
        START_PROVIDER -> BACKGROUND + "provider"
        START_BROADCAST -> BACKGROUND + "broadcast"
        START_JOB -> BACKGROUND + "job"
        START_ALARM -> BACKGROUND + "alarm"
        START_BOOT -> BACKGROUND + "boot"
        START_BACKUP -> BACKGROUND + "backup"
        START_PUSH -> BACKGROUND + "push"
        else -> BACKGROUND + "unknown"
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun startReason(context: Context): Int? = runCatching {
        context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessStartReasons(1)?.firstOrNull()?.reason
    }.getOrNull()
}
