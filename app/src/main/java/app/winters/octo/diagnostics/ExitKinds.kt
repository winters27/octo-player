package app.winters.octo.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.abs

// Within this long of a crash note naming an OutOfMemoryError, a crash exit
// is the memory limit.
const val OOM_NOTE_WITHIN_MS = 10_000L

// How far back the report counts exits.
const val EXITS_COUNTED_MS = 24 * 60 * 60_000L

// One exit Android recorded for this app: why, its signal or exit status,
// how visible the app was, and when. The description is read only to tell a
// kill by the low memory killer, and is never written anywhere.
data class ExitRecord(val reason: Int, val status: Int, val importance: Int, val timestamp: Long, val description: String?, val pid: Int = 0)

// One exit record with the way to open its trace (a text trace, or a
// tombstone on Android 12 and later), read on demand and never kept.
class ExitItem(val record: ExitRecord, private val open: () -> InputStream?) {
    fun trace(capBytes: Int): ByteArray? = runCatching { open()?.use { readBytesUpTo(it, capBytes) } }.getOrNull()
}

// Android's exit records in the kinds and sides the iPhone's report uses,
// by the reasons' numbers so nothing newer than the phones Octo runs on is
// named.
object ExitKinds {
    private const val EXIT_SELF = 1
    private const val SIGNALED = 2
    private const val LOW_MEMORY = 3
    private const val CRASH = 4
    private const val CRASH_NATIVE = 5
    private const val ANR = 6
    private const val PERMISSION_CHANGE = 8
    private const val EXCESSIVE_RESOURCE_USAGE = 9
    private const val USER_REQUESTED = 10
    private const val USER_STOPPED = 11
    private const val PACKAGE_STATE_CHANGE = 15
    private const val PACKAGE_UPDATED = 16

    private const val SIGILL = 4
    private const val SIGBUS = 7
    private const val SIGKILL = 9
    private const val SIGSEGV = 11

    private const val IMPORTANCE_FOREGROUND = 100
    private const val IMPORTANCE_VISIBLE = 200

    const val FRONT = "front"
    const val BACK = "back"

    const val NORMAL = "normal"
    const val ABNORMAL = "abnormal"
    const val WATCHDOG = "watchdog"
    const val MEMORY_LIMIT = "memory limit"
    const val MEMORY_PRESSURE = "memory pressure"
    const val BAD_ACCESS = "bad access"
    const val ILLEGAL_INSTRUCTION = "illegal instruction"
    const val CPU_LIMIT = "CPU limit"

    // Front when the app was on screen; a service playing music is back.
    fun side(importance: Int): String =
        if (importance == IMPORTANCE_FOREGROUND || importance == IMPORTANCE_VISIBLE) FRONT else BACK

    // `oomNotes` are the times crash notes named an OutOfMemoryError: the
    // nearest one to the exit counts.
    fun kind(record: ExitRecord, oomNotes: List<Long>): String = kind(record, oomNotes.minByOrNull { abs(record.timestamp - it) })

    // `oomNoteAt` is when a crash note named an OutOfMemoryError, or null.
    fun kind(record: ExitRecord, oomNoteAt: Long?): String = when (record.reason) {
        EXIT_SELF, USER_REQUESTED, USER_STOPPED, PERMISSION_CHANGE, PACKAGE_STATE_CHANGE, PACKAGE_UPDATED -> NORMAL
        LOW_MEMORY -> MEMORY_PRESSURE
        SIGNALED -> if (record.status == SIGKILL && lowMemoryKiller(record.description)) MEMORY_PRESSURE else ABNORMAL
        CRASH -> if (oomNoteAt != null && abs(record.timestamp - oomNoteAt) <= OOM_NOTE_WITHIN_MS) MEMORY_LIMIT else ABNORMAL
        ANR -> WATCHDOG
        CRASH_NATIVE -> when (record.status) {
            SIGSEGV, SIGBUS -> BAD_ACCESS
            SIGILL -> ILLEGAL_INSTRUCTION
            else -> ABNORMAL
        }
        EXCESSIVE_RESOURCE_USAGE -> CPU_LIMIT
        else -> ABNORMAL
    }

    // The exits counted by side and kind, with every note that named an
    // OutOfMemoryError considered.
    fun counts(records: List<ExitRecord>, oomNotes: List<Long>): List<ExitCount> =
        records.groupingBy { side(it.importance) to kind(it, oomNotes) }.eachCount()
            .map { (key, count) -> ExitCount(key.first, key.second, count) }

    // The exits counted by side and kind.
    fun counts(records: List<ExitRecord>, oomNoteAt: Long?): List<ExitCount> =
        records.groupingBy { side(it.importance) to kind(it, oomNoteAt) }.eachCount()
            .map { (key, count) -> ExitCount(key.first, key.second, count) }

    // The exits recorded at or after `sinceMs`; none before Android 11, which
    // keeps no records.
    fun read(context: Context, sinceMs: Long): List<ExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return infos(context).filter { it.timestamp >= sinceMs }
            .map { ExitRecord(it.reason, it.status, it.importance, it.timestamp, it.description, it.pid) }
    }

    // The newest ANR at or after `sinceMs` with its text trace, at most
    // `capBytes` of it, or null.
    fun newestAnrTrace(context: Context, sinceMs: Long, capBytes: Int): Pair<Long, String>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val anr = infos(context).filter { it.reason == ANR && it.timestamp >= sinceMs }.maxByOrNull { it.timestamp } ?: return null
        val text = runCatching { anr.traceInputStream?.use { readUpTo(it, capBytes) } }.getOrNull() ?: return null
        return anr.timestamp to text
    }

    // The newest native crash among `records`, or null.
    fun newestNative(records: List<ExitRecord>): ExitRecord? =
        records.filter { it.reason == CRASH_NATIVE }.maxByOrNull { it.timestamp }

    // Whether Android keeps exit records at all (Android 11 and later).
    fun recordsAvailable(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.R

    fun isNativeCrash(record: ExitRecord): Boolean = record.reason == CRASH_NATIVE

    fun isCrash(record: ExitRecord): Boolean = record.reason == CRASH

    fun isAnr(record: ExitRecord): Boolean = record.reason == ANR

    // An exit that explains a death by itself, so an item open at the time was
    // not what killed the process: a native crash, an ANR or a kill for memory.
    fun explainsDeath(record: ExitRecord, oomNotes: List<Long>): Boolean =
        record.reason == CRASH_NATIVE || record.reason == ANR || kind(record, oomNotes) == MEMORY_PRESSURE

    // Crash-like for the launch loop: neither a normal exit nor memory pressure.
    fun crashLike(record: ExitRecord, oomNotes: List<Long>): Boolean =
        kind(record, oomNotes).let { it != NORMAL && it != MEMORY_PRESSURE }

    // The signal's name from the exit's status.
    fun signalName(status: Int): String = when (status) {
        4 -> "SIGILL"
        5 -> "SIGTRAP"
        6 -> "SIGABRT"
        7 -> "SIGBUS"
        8 -> "SIGFPE"
        9 -> "SIGKILL"
        11 -> "SIGSEGV"
        13 -> "SIGPIPE"
        else -> "SIG$status"
    }

    // The exits recorded at or after `sinceMs`, each with the way to open its
    // trace; none before Android 11.
    fun items(context: Context, sinceMs: Long): List<ExitItem> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return infos(context).filter { it.timestamp >= sinceMs }.map(::itemOf)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun itemOf(info: ApplicationExitInfo): ExitItem =
        ExitItem(ExitRecord(info.reason, info.status, info.importance, info.timestamp, info.description, info.pid)) { info.traceInputStream }

    private fun lowMemoryKiller(description: String?): Boolean =
        description != null && (description.contains("lmk", ignoreCase = true) || description.contains("low memory", ignoreCase = true))

    @RequiresApi(Build.VERSION_CODES.R)
    private fun infos(context: Context): List<ApplicationExitInfo> = runCatching {
        context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(null, 0, 0)
    }.getOrNull().orEmpty()
}

// At most `capBytes` of a stream, as UTF-8 text.
internal fun readUpTo(input: InputStream, capBytes: Int): String = String(readBytesUpTo(input, capBytes), Charsets.UTF_8)

// At most `capBytes` of a stream.
internal fun readBytesUpTo(input: InputStream, capBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (out.size() < capBytes) {
        val count = input.read(chunk, 0, minOf(chunk.size, capBytes - out.size()))
        if (count < 0) break
        out.write(chunk, 0, count)
    }
    return out.toByteArray()
}
