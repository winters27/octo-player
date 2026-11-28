package app.winters.octo.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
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
data class ExitRecord(val reason: Int, val status: Int, val importance: Int, val timestamp: Long, val description: String?)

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

    // `oomNoteAt` is when the crash note last named an OutOfMemoryError, or null.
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

    // The exits counted by side and kind.
    fun counts(records: List<ExitRecord>, oomNoteAt: Long?): List<ExitCount> =
        records.groupingBy { side(it.importance) to kind(it, oomNoteAt) }.eachCount()
            .map { (key, count) -> ExitCount(key.first, key.second, count) }

    // The exits recorded at or after `sinceMs`; none before Android 11, which
    // keeps no records.
    fun read(context: Context, sinceMs: Long): List<ExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return infos(context).filter { it.timestamp >= sinceMs }
            .map { ExitRecord(it.reason, it.status, it.importance, it.timestamp, it.description) }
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

    private fun lowMemoryKiller(description: String?): Boolean =
        description != null && (description.contains("lmk", ignoreCase = true) || description.contains("low memory", ignoreCase = true))

    @RequiresApi(Build.VERSION_CODES.R)
    private fun infos(context: Context): List<ApplicationExitInfo> = runCatching {
        context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(null, 0, 0)
    }.getOrNull().orEmpty()
}

// At most `capBytes` of a stream, as UTF-8 text.
internal fun readUpTo(input: InputStream, capBytes: Int): String {
    val buffer = ByteArray(capBytes)
    var total = 0
    while (total < capBytes) {
        val count = input.read(buffer, total, capBytes - total)
        if (count < 0) break
        total += count
    }
    return String(buffer, 0, total, Charsets.UTF_8)
}
