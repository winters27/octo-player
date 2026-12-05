package app.winters.octo.diagnostics.crash

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

// A file written whole or not at all: to `<name>.part`, then moved over the
// target.
internal object AtomicFile {
    fun write(target: File, text: String): Boolean {
        val part = File(target.parentFile, target.name + ".part")
        return try {
            target.parentFile?.mkdirs()
            part.writeText(text, Charsets.UTF_8)
            try {
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (e: IOException) {
            runCatching { part.delete() }
            false
        }
    }
}

sealed interface CrashPut {
    data class Stored(val record: CrashRecord) : CrashPut

    // A report with this id is already stored.
    data object Duplicate : CrashPut

    data class Failed(val reason: String) : CrashPut
}

class CrashReportStore private constructor(private val folder: File, private val clock: () -> Long) {
    private val lock = Any()

    private fun fileOf(id: String) = File(folder, "$id.json")

    private fun safe(id: String) = id.isNotEmpty() && id.length <= 64 && id.all { it in '0'..'9' || it in 'a'..'f' || it == '-' }

    // The record stored under this id, or null when there is none or it cannot
    // be read.
    fun get(id: String): CrashRecord? = synchronized(lock) { read(id) }

    private fun read(id: String): CrashRecord? {
        if (!safe(id)) return null
        val file = fileOf(id)
        if (!file.isFile) return null
        return runCatching { CrashJson.decodeRecord(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    // Every readable record, newest first (by `happenedAt`, then when stored).
    fun list(): List<CrashRecord> = synchronized(lock) { readAll() }

    private fun readAll(): List<CrashRecord> {
        val files = folder.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { file -> runCatching { CrashJson.decodeRecord(file.readText(Charsets.UTF_8)) }.getOrNull() }
            .sortedWith(compareByDescending<CrashRecord> { it.report.happenedAt }.thenByDescending { it.storedAt }.thenBy { it.report.id })
    }

    // Stores a report unless its id is already stored. The newest KEPT stay;
    // an older one is evicted, a `held` or `waiting` one last.
    fun put(report: CrashReport, state: CrashState, serverId: String?, words: String? = null, releaseAt: Long = 0): CrashPut =
        synchronized(lock) {
            if (!safe(report.id)) return CrashPut.Failed("the report's id is not a file name")
            if (read(report.id) != null) return CrashPut.Duplicate
            val record = CrashRecord(
                report = report,
                serverId = serverId,
                state = state,
                releaseAt = releaseAt,
                words = words,
                storedAt = clock(),
            )
            if (!AtomicFile.write(fileOf(report.id), CrashJson.encode(record))) return CrashPut.Failed("the report could not be written")
            trim()
            CrashPut.Stored(record)
        }

    // Changes one record in place; false when it is not stored or the write
    // failed.
    fun update(id: String, change: (CrashRecord) -> CrashRecord): Boolean = synchronized(lock) {
        val record = read(id) ?: return false
        AtomicFile.write(fileOf(id), CrashJson.encode(change(record)))
    }

    fun remove(id: String): Boolean = synchronized(lock) { safe(id) && fileOf(id).delete() }

    fun count(): Int = list().size

    // Releases every held report: each becomes the state `decide` names (waiting
    // by default). A held report found at a later start is stale by definition.
    // Returns the ids released.
    fun releaseHeld(decide: (CrashRecord) -> CrashState = { CrashState.Waiting }): List<String> = synchronized(lock) {
        val released = ArrayList<String>()
        for (record in readAll()) {
            if (record.state != CrashState.Held) continue
            val next = record.copy(state = decide(record), releaseAt = 0)
            if (AtomicFile.write(fileOf(record.report.id), CrashJson.encode(next))) released.add(record.report.id)
        }
        released
    }

    // After a sign-in: every report waiting for one may be tried again.
    fun clearSignInWaits(): Int = synchronized(lock) {
        var changed = 0
        for (record in readAll()) {
            if (record.state == CrashState.Waiting && record.retryAfter == Long.MAX_VALUE) {
                if (AtomicFile.write(fileOf(record.report.id), CrashJson.encode(record.copy(retryAfter = 0)))) changed++
            }
        }
        changed
    }

    private fun trim() {
        folder.listFiles { f -> f.isFile && f.name.endsWith(".part") }?.forEach { runCatching { it.delete() } }
        folder.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { file ->
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
            val readable = runCatching { CrashJson.decodeRecord(raw) }.getOrNull() != null
            if (!readable) runCatching { file.delete() }
        }
        val records = readAll()
        if (records.size <= KEPT) return
        val order = records.sortedWith(
            compareBy<CrashRecord> { if (it.state == CrashState.Held || it.state == CrashState.Waiting) 1 else 0 }
                .thenBy { it.report.happenedAt }
                .thenBy { it.storedAt },
        )
        order.take(records.size - KEPT).forEach { runCatching { fileOf(it.report.id).delete() } }
    }

    companion object {
        const val FOLDER = "crash-reports"
        const val KEPT = 20

        private val open = ConcurrentHashMap<String, CrashReportStore>()

        // The store under `<logsDir>/crash-reports`. One instance per folder, so
        // every user of the folder shares the one lock; a later call's clock is
        // ignored.
        fun at(logsDir: File, clock: () -> Long = System::currentTimeMillis): CrashReportStore {
            val folder = File(logsDir, FOLDER)
            return open.getOrPut(folder.absoluteFile.normalize().path) { CrashReportStore(folder, clock) }
        }
    }
}
