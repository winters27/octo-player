package app.winters.octo.desktop.system

import java.io.File

object CrashNeedles {
    const val KEPT_MS = 30L * 86_400_000
    private const val NAME = "removed-needles.json"

    fun removedFile(logs: File): File = File(logs, NAME)

    // Adds `removed` (servers, user names) stamped `nowMs`. A writer that
    // throws loses only this update.
    fun record(logs: File, removed: List<String>, nowMs: Long, writer: (File, String) -> Unit = { f, t -> f.writeText(t, Charsets.UTF_8) }) {
        runCatching {
            if (removed.isEmpty()) return
            val kept = readEntries(logs, nowMs).toMutableMap()
            removed.filter { it.isNotBlank() }.forEach { kept[it] = nowMs }
            logs.mkdirs()
            writer(removedFile(logs), kept.entries.joinToString("\n") { (value, at) -> "$at\t${value.replace('\n', ' ').replace('\t', ' ')}" })
        }
    }

    fun load(logs: File, nowMs: Long): List<String> = readEntries(logs, nowMs).keys.toList()

    private fun readEntries(logs: File, nowMs: Long): Map<String, Long> = runCatching {
        removedFile(logs).readLines(Charsets.UTF_8).mapNotNull { line ->
            val at = line.substringBefore('\t').toLongOrNull() ?: return@mapNotNull null
            val value = line.substringAfter('\t', "")
            if (value.isBlank() || nowMs - at > KEPT_MS) null else value to at
        }.toMap()
    }.getOrDefault(emptyMap())
}
