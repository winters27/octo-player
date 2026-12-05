package app.winters.octo.desktop.system

import app.winters.octo.desktop.settings.SavedServer
import java.io.File

object CrashNeedles {
    const val KEPT_MS = 30L * 86_400_000
    private const val NAME = "removed-needles.json"
    const val SERVER_PREFIX = "server:"
    const val USER_PREFIX = "user:"

    fun removedFile(logs: File): File = File(logs, NAME)

    fun ofServer(server: SavedServer): List<String> = buildList {
        hostOf(server.address).takeIf { it.isNotBlank() }?.let { add(SERVER_PREFIX + it) }
        server.home?.let(::hostOf)?.takeIf { it.isNotBlank() }?.let { add(SERVER_PREFIX + it) }
        server.label.takeIf { it.isNotBlank() }?.let { add(SERVER_PREFIX + it) }
        server.username.takeIf { it.isNotBlank() }?.let { add(USER_PREFIX + it) }
    }

    private fun hostOf(address: String): String = runCatching { java.net.URI(address).host }.getOrNull().orEmpty()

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
