package app.winters.octo.diagnostics

import app.winters.octo.data.StoredServer
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class RemovedEntry(val at: Long, val servers: List<String> = emptyList(), val users: List<String> = emptyList())

@Serializable
private data class RemovedFile(val items: List<RemovedEntry> = emptyList())

// Known values that are no longer in the stored list.
data class RemovedValues(val servers: List<String>, val users: List<String>)

private val removedJson = Json { ignoreUnknownKeys = true }

class RemovedNeedles(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val write: (File, String) -> Unit = ::writeWholeFile,
) {
    // Notes the values `before` held and `after` no longer holds (a removed
    // server, an edited address, label or user name). Never throws.
    fun record(before: List<StoredServer>, after: List<StoredServer>) {
        runCatching {
            val was = needlesOf(before, "")
            val now = needlesOf(after, "")
            val servers = was.servers - now.servers.toSet()
            val users = was.users - now.users.toSet()
            if (servers.isEmpty() && users.isEmpty()) return
            val kept = fresh(read().items) + RemovedEntry(clock(), servers, users)
            write(file, removedJson.encodeToString(RemovedFile.serializer(), RemovedFile(kept)))
        }
    }

    // The values removed in the last 30 days; older entries are dropped from
    // the file when it is read.
    fun current(): RemovedValues {
        val items = read().items
        val kept = fresh(items)
        if (kept.size != items.size) runCatching { write(file, removedJson.encodeToString(RemovedFile.serializer(), RemovedFile(kept))) }
        return RemovedValues(kept.flatMap { it.servers }.distinct(), kept.flatMap { it.users }.distinct())
    }

    private fun read(): RemovedFile =
        runCatching { removedJson.decodeFromString(RemovedFile.serializer(), file.readText(Charsets.UTF_8)) }.getOrDefault(RemovedFile())

    private fun fresh(items: List<RemovedEntry>): List<RemovedEntry> = items.filter { clock() - it.at <= KEPT_MS }

    companion object {
        const val FILE = "removed-needles.json"
        const val KEPT_MS = 30L * 86_400_000L

        fun at(logsDir: File): RemovedNeedles = RemovedNeedles(File(logsDir, FILE))
    }
}
