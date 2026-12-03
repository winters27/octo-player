package app.winters.octo.diagnostics.crash

import java.util.Collections
import java.util.IdentityHashMap

// One frame of a note: the class and method it names and the text after `at `.
data class JvmFrame(val className: String, val method: String, val text: String) {
    companion object {
        // A hidden class's name, `Foo$$Lambda/0x000001f2.run`, loses the `/0x...`
        // before the loader and module prefix is taken off.
        private val HIDDEN = Regex("/0x[0-9A-Fa-f]+(?=\\.)")

        // `raw` is what follows `at ` in a note line, as StackTraceElement.toString
        // wrote it: `[loader/][module@version/]class.method(file:line)`.
        fun parse(raw: String): JvmFrame {
            val call = raw.substringBeforeLast('(', raw)
            val named = HIDDEN.replace(call, "").substringAfterLast('/')
            return JvmFrame(named.substringBeforeLast('.', ""), named.substringAfterLast('.'), raw)
        }
    }
}

enum class JvmBlockKind { Main, Cause, Suppressed }

// One throwable of a note. `frames` are the kept frames (the text after `at `),
// `cut` the frames of its own left out after them and `more` the frames it
// shares with the enclosing throwable.
data class JvmBlock(
    val kind: JvmBlockKind,
    val className: String,
    val message: String?,
    val frames: List<String>,
    val cut: Int,
    val more: Int,
) {
    // The whole length of the trace this block stood for.
    val total: Int get() = frames.size + cut + more
}

data class JvmNoteHeader(
    val time: String?,
    val thread: String?,
    val atMs: Long?,
    val version: String?,
    val build: String?,
    val system: String?,
)

data class JvmNote(val header: JvmNoteHeader, val blocks: List<JvmBlock>) {
    // The main throwable and its causes, outermost first.
    val chain: List<JvmBlock> get() = blocks.filter { it.kind != JvmBlockKind.Suppressed }

    // Each chain block's frames: the kept ones, then the elided ones rebuilt from
    // the enclosing trace. A cause's elided frame `i` of `N` is the enclosing
    // trace's frame `total - N + i`, and is rebuilt only when that frame was kept
    // and no frames of the cause itself were cut before the elision.
    fun resolved(): List<List<String>> {
        val chain = chain
        val out = ArrayList<List<String>>()
        for ((index, block) in chain.withIndex()) {
            if (index == 0 || block.more == 0 || block.cut > 0) {
                out.add(block.frames)
                continue
            }
            val enclosing = chain[index - 1]
            val enclosingFrames = out[index - 1]
            val rebuilt = ArrayList<String>()
            for (i in 0 until block.more) {
                val frame = enclosingFrames.getOrNull(enclosing.total - block.more + i) ?: break
                rebuilt.add(frame)
            }
            out.add(block.frames + rebuilt)
        }
        return out
    }

    // Whether any chain frame is in one of the classes (by simple name).
    fun hasFrameIn(simpleNames: Collection<String>): Boolean = resolved().flatten().any { raw ->
        JvmFrame.parse(raw).className.substringAfterLast('.').substringBefore('$') in simpleNames
    }
}

// What a collector takes from a note.
data class JvmSummary(
    val problem: String,
    val place: String,
    val placeShort: String,
    val message: String?,
    val top: List<String>,
    val signature: String,
)

object JvmCrashText {
    const val NOTE_BYTES = 64 * 1024

    // The throwable blocks' share of the note; the header takes the rest.
    const val BODY_BYTES = 60 * 1024
    const val INNERMOST_RESERVE_BYTES = 16 * 1024
    const val MESSAGES_BYTES = 8_000
    const val OUTER_FRAMES = 256
    const val SUPPRESSED_KEPT = 3
    const val SUPPRESSED_FRAMES = 16

    // Room for a `\t... 123456 cut` line, kept free when frames are left out.
    private const val CUT_RESERVE = 24
    private const val CAUSED_BY = "Caused by: "
    private const val SUPPRESSED = "Suppressed: "
    private const val OWN_PACKAGE = "app.winters.octo"
    private val JSON_TAIL = Regex("(?:^|\n)JSON input: ")
    private val HEADER = Regex("""^time=(\S+) thread=(\S+) at=(\d+)(?: version=(\S*))?(?: build=(\S*))?(?: system=(.*))?$""")
    private val MORE = Regex("""^\t\.\.\. (\d+) (cut|more)$""")

    // ---------------------------------------------------------------------
    // Writing
    // ---------------------------------------------------------------------

    fun header(timeText: String, thread: String, atMs: Long, version: String, build: String, system: String): String {
        val one = system.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')
        return "time=$timeText thread=$thread at=$atMs version=${token(version)} build=${token(build)} system=${Cuts.cutUnits(one, 200)}"
    }

    private fun token(value: String): String = value.map { if (it.isWhitespace()) '_' else it }.joinToString("").ifEmpty { "unknown" }

    // The whole note: the header line, then the throwables.
    fun note(timeText: String, thread: String, atMs: Long, version: String, build: String, system: String, error: Throwable): String =
        header(timeText, thread, atMs, version, build, system) + "\n" + write(error)

    // The throwable blocks of `error`, its causes (a cause loop ends at the first
    // repeat) and the first few suppressed ones, within BODY_BYTES: all messages
    // together at most MESSAGES_BYTES, 16 KB kept free for the innermost cause,
    // the rest shared among the outer throwables (each at most OUTER_FRAMES
    // frames), and the suppressed ones last from what is left.
    fun write(error: Throwable): String {
        val chain = causes(error)
        val traces = chain.map { traceOf(it) }
        val suppressed = suppressedOf(error)
        val suppressedTraces = suppressed.map { traceOf(it) }
        val all = chain + suppressed
        val raw = all.map { messageOf(it) }
        val escaped = raw.map { it?.let(::escape) }
        val shares = fairShares(escaped.map { it?.let(Cuts::utf8Size) ?: 0 }, MESSAGES_BYTES)
        val messages = raw.mapIndexed { i, text -> text?.let { escapedCut(it, shares[i]) } }

        val more = IntArray(chain.size)
        for (i in 1 until chain.size) more[i] = inCommon(traces[i], traces[i - 1])
        fun own(i: Int): List<String> = traces[i].take(traces[i].size - more[i])
        fun blockHeader(i: Int): String = (if (i == 0) "" else CAUSED_BY) + chain[i].javaClass.name

        val last = chain.size - 1
        val outers = (0 until last).toList()
        val wanted = outers.map { block(blockHeader(it), messages[it], own(it), more[it], OUTER_FRAMES, Int.MAX_VALUE).bytes() }
        val outerShares = fairShares(wanted, BODY_BYTES - INNERMOST_RESERVE_BYTES)
        val blocks = ArrayList<Block>()
        for ((slot, i) in outers.withIndex()) {
            blocks.add(block(blockHeader(i), messages[i], own(i), more[i], OUTER_FRAMES, outerShares[slot]))
        }
        val used = blocks.sumOf { it.bytes() }
        blocks.add(block(blockHeader(last), messages[last], own(last), more[last], Int.MAX_VALUE, BODY_BYTES - used))
        var left = BODY_BYTES - blocks.sumOf { it.bytes() }
        for ((i, throwable) in suppressed.withIndex()) {
            val slot = chain.size + i
            val candidate = block(SUPPRESSED + throwable.javaClass.name, messages[slot], suppressedTraces[i], 0, SUPPRESSED_FRAMES, left)
            if (candidate.bytes() > left) break
            blocks.add(candidate)
            left -= candidate.bytes()
        }
        return blocks.joinToString("") { b -> b.lines().joinToString("") { it + "\n" } }
    }

    private class Block(val header: String, val message: String?, val frames: List<String>, val cut: Int, val more: Int) {
        fun lines(): List<String> = buildList {
            add(header)
            message?.let { add("message=$it") }
            frames.forEach { add("\tat $it") }
            if (cut > 0) add("\t... $cut cut")
            if (more > 0) add("\t... $more more")
        }

        fun bytes(): Int = lines().sumOf { Cuts.utf8Size(it) + 1 }
    }

    // A block with as many leading frames as fit `maxBytes` (at most `cap`),
    // room kept for the cut line when frames are left out. A block that fits
    // whole is kept whole. `message` is already escaped.
    private fun block(header: String, message: String?, frames: List<String>, more: Int, cap: Int, maxBytes: Int): Block {
        var used = Cuts.utf8Size(header) + 1
        if (message != null) used += Cuts.utf8Size("message=$message") + 1
        if (more > 0) used += Cuts.utf8Size("\t... $more more") + 1
        val capped = frames.take(cap)
        val cutLine = if (capped.size < frames.size) Cuts.utf8Size("\t... ${frames.size - capped.size} cut") + 1 else 0
        val whole = capped.sumOf { Cuts.utf8Size("\tat $it") + 1 }
        if (used.toLong() + whole + cutLine <= maxBytes) return Block(header, message, capped, frames.size - capped.size, more)
        val kept = ArrayList<String>()
        for (frame in frames.take(cap)) {
            val size = Cuts.utf8Size("\tat $frame") + 1
            val reserve = if (kept.size + 1 < frames.size) CUT_RESERVE else 0
            if (used.toLong() + size + reserve > maxBytes) break
            kept.add(frame)
            used += size
        }
        return Block(header, message, kept, frames.size - kept.size, more)
    }

    // The frames a trace shares with its enclosing trace, counted from the
    // bottom, as Throwable.printStackTrace counts them.
    private fun inCommon(trace: List<String>, enclosing: List<String>): Int {
        var m = trace.size - 1
        var n = enclosing.size - 1
        while (m >= 0 && n >= 0 && trace[m] == enclosing[n]) {
            m--
            n--
        }
        return trace.size - 1 - m
    }

    // Each size's share of `total`: a size that fits its fair part is kept whole
    // and what it leaves over goes to the larger ones.
    internal fun fairShares(sizes: List<Int>, total: Int): List<Int> {
        val shares = IntArray(sizes.size)
        var remaining = total
        var left = sizes.size
        for (index in sizes.indices.sortedBy { sizes[it] }) {
            val give = minOf(sizes[index], maxOf(0, remaining) / left)
            shares[index] = give
            remaining -= give
            left--
        }
        return shares.toList()
    }

    internal fun escape(message: String): String =
        message.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")

    // The escaped start of `message` of at most `maxBytes` UTF-8 bytes, whole
    // characters and whole escapes only.
    internal fun escapedCut(message: String, maxBytes: Int): String {
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < message.length) {
            val cp = message.codePointAt(i)
            val piece = when (cp) {
                '\\'.code -> "\\\\"
                '\n'.code -> "\\n"
                '\r'.code -> "\\r"
                else -> String(Character.toChars(cp))
            }
            val width = if (cp == '\\'.code || cp == '\n'.code || cp == '\r'.code) 2 else Cuts.utf8Width(cp)
            if (bytes + width > maxBytes) break
            out.append(piece)
            bytes += width
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    internal fun unescape(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (val next = text[i + 1]) {
                    '\\' -> out.append('\\')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    else -> out.append('\\').append(next)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    // The message with a kotlinx.serialization `JSON input: ...` tail removed (it
    // holds the whole input); null when it has none or reading it throws.
    internal fun messageOf(error: Throwable): String? {
        val message = runCatching { error.message }.getOrNull() ?: return null
        val tail = JSON_TAIL.find(message) ?: return message
        return message.substring(0, tail.range.first).trimEnd('\n', '\r', ' ')
    }

    private fun causes(error: Throwable): List<Throwable> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val out = ArrayList<Throwable>()
        var current: Throwable? = error
        while (current != null && seen.add(current)) {
            out.add(current)
            current = runCatching { current!!.cause }.getOrNull()
        }
        return out
    }

    private fun suppressedOf(error: Throwable): List<Throwable> =
        runCatching { error.suppressed.toList() }.getOrDefault(emptyList()).take(SUPPRESSED_KEPT)

    private fun traceOf(error: Throwable): List<String> =
        runCatching { error.stackTrace.map { it.toString() } }.getOrDefault(emptyList())

    // ---------------------------------------------------------------------
    // Reading
    // ---------------------------------------------------------------------

    // The note's header and throwables; null for text with no throwable in it.
    fun parse(text: String): JvmNote? {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var start = 0
        var header = JvmNoteHeader(null, null, null, null, null, null)
        lines.firstOrNull()?.let { first ->
            HEADER.find(first)?.let { m ->
                val g = m.groupValues
                header = JvmNoteHeader(g[1], g[2], g[3].toLongOrNull(), g[4].ifEmpty { null }, g[5].ifEmpty { null }, if (m.groups[6] == null) null else g[6])
                start = 1
            }
        }
        val blocks = ArrayList<JvmBlock>()
        var kind = JvmBlockKind.Main
        var className: String? = null
        var message: String? = null
        var frames = ArrayList<String>()
        var cut = 0
        var more = 0
        fun close() {
            className?.let { blocks.add(JvmBlock(kind, it, message, frames, cut, more)) }
            className = null
            message = null
            frames = ArrayList()
            cut = 0
            more = 0
        }
        for (line in lines.drop(start)) {
            when {
                line.startsWith("\tat ") -> if (className != null) frames.add(line.removePrefix("\tat "))
                line.startsWith("\t... ") -> MORE.find(line)?.let { m ->
                    val count = m.groupValues[1].toIntOrNull() ?: 0
                    if (m.groupValues[2] == "cut") cut = count else more = count
                }
                line.startsWith("message=") && className != null && message == null && frames.isEmpty() && cut == 0 && more == 0 ->
                    message = unescape(line.removePrefix("message="))
                line.startsWith(CAUSED_BY) -> {
                    close()
                    kind = JvmBlockKind.Cause
                    className = line.removePrefix(CAUSED_BY).trim()
                }
                line.startsWith(SUPPRESSED) -> {
                    close()
                    kind = JvmBlockKind.Suppressed
                    className = line.removePrefix(SUPPRESSED).trim()
                }
                line.isEmpty() -> Unit
                className == null && blocks.isEmpty() -> className = line.trim()
            }
        }
        close()
        return if (blocks.isEmpty()) null else JvmNote(header, blocks)
    }

    // The note as `printStackTrace` shows it: the class and the message's first
    // line, the message's other lines, the frames four spaces in, then the cut
    // and shared counts.
    fun render(note: JvmNote): String {
        val out = ArrayList<String>()
        for (block in note.blocks) {
            val prefix = when (block.kind) {
                JvmBlockKind.Main -> ""
                JvmBlockKind.Cause -> CAUSED_BY
                JvmBlockKind.Suppressed -> SUPPRESSED
            }
            val message = block.message?.let { Cuts.normalizeBreaks(it).split('\n') }
            out.add(prefix + block.className + (if (message == null) "" else ": " + message[0]))
            message?.drop(1)?.let { out.addAll(it) }
            block.frames.forEach { out.add("    at $it") }
            if (block.cut > 0) out.add("    ... ${block.cut} cut")
            if (block.more > 0) out.add("    ... ${block.more} more")
        }
        return out.joinToString("\n")
    }

    // The simple class name of a problem: `Inner` for `pkg.Outer$Inner`, the
    // outer name when the part after `$` is empty or a number.
    fun simpleName(className: String): String {
        val simple = className.substringAfterLast('.')
        val last = simple.substringAfterLast('$')
        return if (last.isEmpty() || last.all { it in '0'..'9' }) simple.substringBefore('$').ifEmpty { simple } else last
    }

    // `Outer` for `pkg.Outer$Inner$1`: the type a place names.
    fun typeName(className: String): String {
        val simple = className.substringAfterLast('.')
        return simple.substringBefore('$').ifEmpty { simple }
    }

    // The problem, place, message, top lines and signature of a JVM `crash` or
    // `error` note, from the raw frames (never from scrubbed text). The problem is
    // the innermost cause's simple class; the place is its first own frame as
    // `Type.method` (else its first frame); the message is the innermost cause's
    // non-blank message, else the nearest outer one; the top lines are that
    // class's name and up to 23 of its frames as `at <frame>`.
    fun summarize(platform: String, kind: String, note: JvmNote): JvmSummary? {
        val chain = note.chain
        if (chain.isEmpty()) return null
        val inner = chain.last()
        val frames = note.resolved().last().map { JvmFrame.parse(it) }
        val own = frames.firstOrNull { it.className.startsWith(OWN_PACKAGE) } ?: frames.firstOrNull()
        val message = chain.asReversed().firstNotNullOfOrNull { it.message?.takeIf { text -> text.isNotBlank() } }
        return JvmSummary(
            problem = simpleName(inner.className),
            place = own?.let { "${typeName(it.className)}.${it.method}" } ?: "",
            placeShort = own?.method ?: "",
            message = message,
            top = listOf(inner.className) + frames.take(23).map { "at ${it.text}" },
            signature = CrashSignature.jvm(platform, kind, chain.first().className, inner.className, frames),
        )
    }
}
