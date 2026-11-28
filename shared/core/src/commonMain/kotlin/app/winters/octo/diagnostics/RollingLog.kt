package app.winters.octo.diagnostics

import java.io.File
import java.util.concurrent.ConcurrentHashMap

// A log file in a folder that rolls: when the file has passed the cap, the
// next line first turns it into <name>.1 (the one before is dropped), so the
// two files hold the recent past. Every RollingLog of the same folder takes
// one lock, so two of them never roll twice or mix their lines.
class RollingLog(
    private val dir: File,
    private val name: String = "memory.log",
    private val capBytes: Long = DEFAULT_CAP_BYTES,
) {
    internal val lock: Any = lockFor(dir)
    private val current get() = File(dir, name)
    private val older get() = File(dir, "$name.1")

    // Adds one line (a line break inside it becomes a space); a failure to
    // write is let go.
    fun append(line: String) {
        synchronized(lock) {
            runCatching {
                dir.mkdirs()
                if (current.length() > capBytes) {
                    older.delete()
                    current.renameTo(older)
                }
                current.appendText(line.replace('\r', ' ').replace('\n', ' ') + "\n", Charsets.UTF_8)
            }
        }
    }

    // The last n lines across both files, oldest first; none when they cannot
    // be read.
    fun lastLines(n: Int): List<String> = synchronized(lock) {
        runCatching {
            listOf(older, current).filter { it.isFile }.flatMap { it.readLines(Charsets.UTF_8) }.takeLast(n)
        }.getOrDefault(emptyList())
    }

    companion object {
        const val DEFAULT_CAP_BYTES: Long = 512L * 1024

        private val locks = ConcurrentHashMap<String, Any>()

        private fun lockFor(dir: File): Any {
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            return locks.computeIfAbsent(key) { Any() }
        }
    }
}
