package app.winters.octo.diagnostics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

// Reads the shared bug-details/ files the Android and iPhone tests both use:
// a leading BOM is dropped and CRLF becomes LF before anything is compared,
// so a checkout made with other line ends still reads the same lines.
internal object BugDetailsFiles {
    fun bytes(name: String): ByteArray =
        checkNotNull(javaClass.classLoader!!.getResource("bug-details/$name")) { "bug-details/$name is not on the test classpath" }.readBytes()

    fun text(name: String): String = bytes(name).decodeToString().removePrefix(BOM).replace("\r\n", "\n")

    private val BOM = Char(0xFEFF).toString()

    // The file's lines; the empty piece after the final LF is not a line.
    fun lines(name: String): List<String> = text(name).split('\n').let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }

    // Blocks separated by one empty line, with # lines left out.
    fun blocks(name: String): List<List<String>> {
        val blocks = ArrayList<List<String>>()
        var block = ArrayList<String>()
        for (line in lines(name)) {
            when {
                line.startsWith("#") -> Unit
                line.isEmpty() -> {
                    if (block.isNotEmpty()) blocks.add(block)
                    block = ArrayList()
                }
                else -> block.add(line)
            }
        }
        if (block.isNotEmpty()) blocks.add(block)
        return blocks
    }

    // What follows "<label>: " on a line, kept exactly.
    fun value(line: String, label: String): String {
        check(line.startsWith("$label: ")) { "expected \"$label: \" in: $line" }
        return line.substringAfter(": ")
    }

    fun decode(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c != '\\' || i + 1 >= text.length) {
                append(c)
                i++
                continue
            }
            when (val next = text[i + 1]) {
                'n' -> append('\n')
                'r' -> append('\r')
                '\\' -> append('\\')
                'u' -> {
                    check(text.getOrNull(i + 2) == '{') { "a \\u escape needs braces in: $text" }
                    val close = text.indexOf('}', i + 3)
                    check(close > 0) { "an unclosed \\u{ in: $text" }
                    appendCodePoint(text.substring(i + 3, close).toInt(16))
                    i = close - 1
                }
                else -> error("unknown escape \\$next in: $text")
            }
            i += 2
        }
    }

    fun JsonObject.str(key: String): String? = get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    // A key the case must carry; a missing one fails by its name.
    fun JsonObject.need(key: String): String = checkNotNull(str(key)) { "missing \"$key\" in $this" }

    fun JsonObject.long(key: String): Long?= get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.long

    fun JsonObject.bool(key: String): Boolean? = get(key)?.takeUnless { it is JsonNull }?.jsonPrimitive?.boolean

    // An array of [name, value] pairs, value a string or null.
    fun pairs(element: JsonElement?): List<Pair<String, String?>> = (element as? JsonArray).orEmpty().map { pair ->
        val parts = pair.jsonArray
        parts[0].jsonPrimitive.content to parts[1].takeUnless { it is JsonNull }?.jsonPrimitive?.content
    }

    fun launch(element: JsonElement?): LaunchFacts? = element?.takeUnless { it is JsonNull }?.jsonObject?.let {
        LaunchFacts(
            time = it.need("time"),
            kind = it.need("kind"),
            phase = it.need("phase"),
            minutes = it.need("minutes").toLong(),
            footprintMb = it.long("footprintMb"),
            current = it.need("current").toBooleanStrict(),
        )
    }

    fun exits(element: JsonElement?): List<ExitCount> = (element as? JsonArray).orEmpty().map {
        val exit = it.jsonObject
        ExitCount(exit.need("side"), exit.need("kind"), exit.need("count").toInt())
    }
}
