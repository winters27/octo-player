package app.winters.octo.diagnostics

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The files both phones' tests read in shared/core's bug-details folder,
// from the app module or from the repo's root. A leading byte order mark
// and CRLF line ends are taken out first.
internal object BugDetailsFiles {
    fun text(name: String): String {
        val file = listOf(
            "../shared/core/src/commonTest/resources/bug-details/$name",
            "shared/core/src/commonTest/resources/bug-details/$name",
        ).map(::File).first { it.exists() }
        return file.readText().removePrefix(Char(0xFEFF).toString()).replace("\r\n", "\n")
    }

    // The file's lines, the empty piece after the final line end left out.
    fun lines(name: String): List<String> = text(name).split('\n').let { if (it.last().isEmpty()) it.dropLast(1) else it }

    val words: JsonObject by lazy { Json.parseToJsonElement(text("words.json")).jsonObject }

    fun word(key: String): String = words.getValue(key).jsonPrimitive.content

    fun device(platform: String): String = words.getValue("device").jsonObject.getValue(platform).jsonPrimitive.content
}
