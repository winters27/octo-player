package app.winters.octo.desktop.system

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class HsErr(
    val signal: String,
    val problematic: List<String>,
    val jre: String,
    val version: String,
    val build: String,
    val timeMs: Long,
    val elapsedSeconds: Long,
    val native: List<String>,
    val java: List<String>,
    val file: File?,
)

fun ownedByUser(file: File): Boolean = runCatching {
    val path = file.toPath()
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return@runCatching false
    val owner = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).name
    val user = System.getProperty("user.name").orEmpty()
    owner.equals(user, ignoreCase = true) || owner.substringAfterLast('\\').equals(user, ignoreCase = true)
}.getOrDefault(false)

object HsErrScan {
    const val MAX_READ = 2 * 1024 * 1024
    const val MAX_AGE_MS = 7L * 86_400_000
    const val SECTION_LINES = 60
    private val NAME = Regex("""hs_err_pid\d+\.log""")
    private val TIME = Regex("""^Time: (.+?) elapsed time: (\d+(?:\.\d+)?) seconds""")
    private val TIME_ZONES = Regex("""^Time: (\w{3} \w{3} +\d+ \d\d:\d\d:\d\d \d{4}) (\S+)""")
    private val STAMP = DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", java.util.Locale.ENGLISH)
    private val JNA_TEMP = Regex("""jna\d+\.tmp""")
    private val BRACKET = Regex("""\[([^\]+]+)""")

    fun scan(folders: List<File>, sinceMs: Long, nowMs: Long, owner: (File) -> Boolean = ::ownedByUser): List<HsErr> {
        val seen = HashSet<String>()
        val out = ArrayList<HsErr>()
        for (folder in folders) {
            val files = runCatching { folder.listFiles { f -> NAME.matches(f.name) } }.getOrNull().orEmpty()
            for (f in files) {
                val key = runCatching { f.canonicalPath }.getOrDefault(f.path)
                if (!seen.add(key)) continue
                if (f.lastModified() <= sinceMs || nowMs - f.lastModified() > MAX_AGE_MS) continue
                if (!owner(f)) continue
                val text = runCatching { f.inputStream().use { String(it.readNBytes(MAX_READ), Charsets.UTF_8) } }.getOrNull() ?: continue
                parse(text, f.path)?.let { out += it.copy(file = f) }
            }
        }
        return out.sortedBy { it.timeMs }
    }

    // Null when the file is not Octo's: `Command Line:` must name app.winters.octo.
    fun parse(text: String, file: String): HsErr? {
        val lines = text.lines()
        val command = lines.firstOrNull { it.startsWith("Command Line:") } ?: return null
        if ("app.winters.octo" !in command) return null
        val signal = lines.firstOrNull { it.startsWith("#  ") && ("SIG" in it || "EXCEPTION_" in it) }?.removePrefix("#").orEmpty().trim()
        val at = lines.indexOfFirst { it.startsWith("# Problematic frame:") }
        val problematic = if (at >= 0) listOfNotNull(lines.getOrNull(at), lines.getOrNull(at + 1)).map { it.removePrefix("#").trim() } else emptyList()
        val jre = lines.firstOrNull { it.startsWith("# JRE version:") }?.removePrefix("#")?.trim().orEmpty()
        val args = lines.firstOrNull { it.startsWith("jvm_args:") }.orEmpty()
        val version = Regex("""-Docto\.version=(\S+)""").find(args)?.groupValues?.get(1).orEmpty()
        val build = Regex("""-Docto\.build=(\S+)""").find(args)?.groupValues?.get(1).orEmpty()
        val timeLine = lines.firstOrNull { it.startsWith("Time:") }.orEmpty()
        val elapsed = TIME.find(timeLine)?.groupValues?.get(2)?.toDouble()?.toLong() ?: 0L
        val timeMs = parseTime(timeLine) ?: return null
        val native = section(lines, "Native frames:")
        val java = section(lines, "Java frames:")
        return HsErr(signal, problematic, jre, version, build, timeMs, elapsed, native, java, null)
    }

    // `Time:` is local time with a zone word; the offset comes from the
    // machine's zone at that instant, which is the zone the file was written in.
    private fun parseTime(line: String): Long? {
        val m = TIME_ZONES.find(line) ?: return null
        val local = runCatching { LocalDateTime.parse(m.groupValues[1].replace(Regex(" +"), " "), STAMP) }.getOrNull() ?: return null
        return local.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    private fun section(lines: List<String>, title: String): List<String> {
        val start = lines.indexOfFirst { it.startsWith(title) }
        if (start < 0) return emptyList()
        val body = lines.drop(start + 1).takeWhile { it.isNotBlank() && !it.endsWith(":") }
        return body.take(SECTION_LINES).map { it.trimEnd() }
    }

    // The `Problematic frame` kind letter, then for the
    // native frames `<library basename>!<symbol>` when the line names a
    // symbol, else the library basename plus offset, JNA's per-start temp
    // library as `jna-temp`; Java frames as folded `class.method`. With no
    // `Problematic frame`, the signal line with digit runs folded.
    fun keyLines(h: HsErr): List<String> {
        val frame = h.problematic.getOrNull(1)?.removePrefix("#")?.trim()
        if (frame == null) return listOf(app.winters.octo.diagnostics.crash.CrashSignature.foldDigits(h.signal))
        val kind = frame.firstOrNull()?.toString().orEmpty()
        val frames = (listOf(frame) + h.native.drop(1).take(4) + h.java.take(5)).take(5)
        return listOf(kind) + frames.mapNotNull(::frameKey)
    }

    private fun frameKey(line: String): String? {
        val t = line.trim()
        val letter = t.firstOrNull() ?: return null
        if (letter == 'J' || letter == 'j' || letter == 'A') {
            val m = Regex("""^[jJA]\s+(?:\d+\s+(?:c1|c2)\s+)?([\w.$]+)\(""").find(t) ?: return null
            val name = m.groupValues[1]
            return app.winters.octo.diagnostics.crash.CrashSignature.frameKey(name.substringBeforeLast('.', ""), name.substringAfterLast('.'))
        }
        val m = BRACKET.find(t) ?: return null
        val lib = JNA_TEMP.replace(m.groupValues[1].substringAfterLast('/').substringAfterLast('\\'), "jna-temp")
        val offset = Regex("""\+0x[0-9a-fA-F]+""").find(t.substringAfter('[').substringBefore(']'))?.value.orEmpty()
        val symbol = t.substringAfter(']', "").trim().substringBefore('+').takeIf { it.isNotBlank() }
        return if (symbol != null) "$lib!$symbol" else "$lib$offset"
    }
}
