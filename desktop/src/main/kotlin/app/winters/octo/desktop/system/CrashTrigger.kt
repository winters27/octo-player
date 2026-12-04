package app.winters.octo.desktop.system

import java.io.File

class TriggerContext(
    val window: () -> Unit,
    val main: () -> Unit,
    val engine: () -> Unit,
    val freeze: () -> Unit,
    val error: () -> Unit,
    val native: () -> Unit,
)

object CrashTrigger {
    const val FILE = "crash-test"
    val WORDS = setOf("native", "engine-panic", "window", "main", "error", "freeze")

    // The word in the file, trimmed of whitespace and a byte-order mark, only
    // when this call removed the file. Null otherwise.
    fun read(logs: File, delete: (File) -> Boolean = File::delete): String? {
        val file = File(logs, FILE)
        val word = runCatching {
            if (!file.isFile) return null
            file.readText(Charsets.UTF_8).trim().trim('﻿').trim().lowercase()
        }.getOrNull() ?: return null
        val removed = runCatching { delete(file) }.getOrDefault(false)
        if (!removed) return null
        return word.takeIf { it in WORDS }
    }

    fun fire(word: String, ctx: TriggerContext) {
        when (word) {
            "window" -> ctx.window()
            "main" -> ctx.main()
            "engine-panic" -> ctx.engine()
            "freeze" -> ctx.freeze()
            "error" -> ctx.error()
            "native" -> ctx.native()
        }
    }
}
