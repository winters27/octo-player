package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.crash.CrashSignature
import app.winters.octo.diagnostics.crash.JvmFrame

// What an ANR trace says: the subject line, what kind of work stalled, the main
// thread's `at` frames (text after `at `), and the lines kept for the details.
data class AnrReading(val subject: String?, val subjectKind: String, val frames: List<String>, val lines: List<String>)

// Reads an ANR's text trace: the `Subject:` line and the `"main"` thread's
// block with its frames and lock lines, at most 200 lines in all.
object AnrTrace {
    const val MAX_LINES = 200
    const val TRACE_BYTES = 256 * 1024
    private const val SUBJECT_UNITS = 300
    private val KEPT = Regex("""^\s+(at |- |native: ).*""")
    private val AT = Regex("""^\s+at (.+)$""")

    private fun kindOf(subject: String?): String {
        val s = subject.orEmpty()
        return when {
            s.startsWith("Input dispatching timed out", ignoreCase = true) -> "input"
            s.startsWith("executing service", ignoreCase = true) -> "service " + serviceClass(s)
            s.startsWith("Broadcast of", ignoreCase = true) -> "broadcast"
            s.contains("ContentProvider", ignoreCase = true) -> "provider"
            else -> "other"
        }
    }

    private fun serviceClass(subject: String): String {
        val component = subject.substringAfter("executing service", "").trim().substringBefore(' ')
        val name = component.substringAfter('/', component).trimStart('.').substringAfterLast('.')
        return CrashSignature.foldDigits(name)
    }

    fun read(text: String): AnrReading {
        val all = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val subject = all.firstOrNull { it.startsWith("Subject:") }?.removePrefix("Subject:")?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { if (it.length > SUBJECT_UNITS) it.substring(0, SUBJECT_UNITS) else it }
        val start = all.indexOfFirst { it == "\"main\"" || it.startsWith("\"main\" ") }
        val block = ArrayList<String>()
        if (start >= 0) {
            block.add(all[start])
            for (i in start + 1 until all.size) {
                val line = all[i]
                if (line.isBlank() || line.startsWith("\"")) break
                if (KEPT.matches(line)) block.add(line.trimEnd())
            }
        }
        val lines = (listOfNotNull(subject?.let { "Subject: $it" }) + block).take(MAX_LINES)
        val frames = block.mapNotNull { AT.matchEntire(it)?.groupValues?.get(1) }
        return AnrReading(subject, kindOf(subject), frames, lines)
    }

    fun render(reading: AnrReading): String = reading.lines.joinToString("\n")

    // The signature's key lines: `anr`, the main thread's first five frames
    // as `class.method` folded, and the subject's kind when none of them is in
    // the app.
    fun keyLines(reading: AnrReading): List<String> {
        val five = reading.frames.take(5).map { JvmFrame.parse(it) }
        val own = five.any { it.className.startsWith("app.winters.octo") }
        return listOf("anr") + five.map { CrashSignature.frameKey(it.className, it.method) } + if (own) emptyList() else listOf(reading.subjectKind)
    }
}
