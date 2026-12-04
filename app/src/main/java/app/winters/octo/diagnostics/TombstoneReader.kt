package app.winters.octo.diagnostics

// One frame of the crashing thread.
data class NativeFrame(val file: String?, val function: String?, val functionOffset: Long, val relPc: Long)

// What a tombstone says: the signal, the abort message, the causes the system
// found, and the crashing thread's name and first frames.
data class Tombstone(
    val signal: String?,
    val codeName: String?,
    val abortMessage: String?,
    val causes: List<String>,
    val threadId: Long?,
    val threadName: String?,
    val frames: List<NativeFrame>,
)

// Reads Android's tombstone (protobuf) from a byte array cut to 4 MiB. Never
// throws: bytes that run out end the read with what was found.
object TombstoneReader {
    const val MAX_BYTES = 4 * 1024 * 1024
    const val MAX_FRAMES = 64
    private const val MAX_STRING = 4096
    private const val MAX_THREADS = 512
    private const val MAX_CAUSES = 8
    private val WHITE = Regex("\\s")
    private val RUNS = Regex("0x[0-9a-fA-F]+|[0-9a-fA-F]{8,}|-?[0-9]+")
    private val SKIPPED_LIBRARIES = setOf("libc.so", "libart.so", "libbase.so")

    private class Field(val number: Int, val varint: Long, val start: Int, val end: Int, val wire: Int)

    private fun fields(bytes: ByteArray, from: Int, to: Int, visit: (Field) -> Unit) {
        var pos = from
        fun varint(): Long? {
            var result = 0L
            var shift = 0
            while (pos < to && shift < 64) {
                val b = bytes[pos++].toInt()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
            return null
        }
        while (pos < to) {
            val tag = varint() ?: return
            val number = (tag ushr 3).toInt()
            when ((tag and 7).toInt()) {
                0 -> visit(Field(number, varint() ?: return, 0, 0, 0))
                1 -> {
                    if (to - pos < 8) return
                    pos += 8
                }
                2 -> {
                    val length = varint() ?: return
                    if (length < 0 || length > to - pos) return
                    val start = pos
                    pos += length.toInt()
                    visit(Field(number, 0, start, pos, 2))
                }
                5 -> {
                    if (to - pos < 4) return
                    pos += 4
                }
                else -> return
            }
        }
    }

    private fun text(bytes: ByteArray, f: Field): String = String(bytes, f.start, minOf(f.end - f.start, MAX_STRING), Charsets.UTF_8)

    private fun frame(bytes: ByteArray, f: Field): NativeFrame {
        var relPc = 0L
        var function: String? = null
        var offset = 0L
        var file: String? = null
        fields(bytes, f.start, f.end) { g ->
            when {
                g.number == 1 && g.wire == 0 -> relPc = g.varint
                g.number == 4 && g.wire == 2 -> function = text(bytes, g)
                g.number == 5 && g.wire == 0 -> offset = g.varint
                g.number == 6 && g.wire == 2 -> file = text(bytes, g)
            }
        }
        return NativeFrame(file, function, offset, relPc)
    }

    // The tombstone, or null when the bytes hold nothing of one.
    fun read(bytes: ByteArray): Tombstone? {
        val data = if (bytes.size > MAX_BYTES) bytes.copyOf(MAX_BYTES) else bytes
        var signal: String? = null
        var codeName: String? = null
        var abort: String? = null
        var tid: Long? = null
        val causes = ArrayList<String>()
        val threads = LinkedHashMap<Long, Pair<String?, List<NativeFrame>>>()
        fields(data, 0, data.size) { f ->
            when {
                f.number == 6 && f.wire == 0 -> tid = f.varint
                f.number == 10 && f.wire == 2 -> fields(data, f.start, f.end) { s ->
                    if (s.number == 2 && s.wire == 2) signal = text(data, s)
                    if (s.number == 4 && s.wire == 2) codeName = text(data, s)
                }
                f.number == 14 && f.wire == 2 -> abort = text(data, f)
                f.number == 15 && f.wire == 2 && causes.size < MAX_CAUSES ->
                    fields(data, f.start, f.end) { c -> if (c.number == 1 && c.wire == 2) causes.add(text(data, c)) }
                f.number == 16 && f.wire == 2 && threads.size < MAX_THREADS -> {
                    var key: Long? = null
                    var inner: Long? = null
                    var name: String? = null
                    val frames = ArrayList<NativeFrame>()
                    fields(data, f.start, f.end) { e ->
                        if (e.number == 1 && e.wire == 0) key = e.varint
                        if (e.number == 2 && e.wire == 2) {
                            fields(data, e.start, e.end) { t ->
                                when {
                                    t.number == 1 && t.wire == 0 -> inner = t.varint
                                    t.number == 2 && t.wire == 2 -> name = text(data, t)
                                    t.number == 4 && t.wire == 2 && frames.size < MAX_FRAMES -> frames.add(frame(data, t))
                                }
                            }
                        }
                    }
                    (inner ?: key)?.let { threads[it] = name to frames }
                }
            }
        }
        if (signal == null && abort == null && threads.isEmpty()) return null
        val crashing = tid?.let { threads[it] }
        return Tombstone(signal, codeName, abort, causes, tid, crashing?.first, crashing?.second.orEmpty())
    }

    private fun base(file: String?): String = (file ?: "unknown").substringAfterLast('/').replace(WHITE, "_").ifEmpty { "unknown" }

    // A frame as a frame line the scrub keeps whole: `at lib!function+0xN`, or
    // `at lib+0xN` with no function name.
    fun frameText(frame: NativeFrame): String {
        val function = frame.function?.takeIf { it.isNotBlank() }?.replace(WHITE, "_")
        return if (function != null) {
            "at ${base(frame.file)}!$function+0x${frame.functionOffset.toString(16)}"
        } else {
            "at ${base(frame.file)}+0x${frame.relPc.toString(16)}"
        }
    }

    // The tombstone as the details show it: the signal, the abort message and
    // causes, then the crashing thread's frames.
    fun render(t: Tombstone): String = buildList {
        add("Signal: ${t.signal ?: "unknown"}" + (t.codeName?.let { " ($it)" } ?: ""))
        t.abortMessage?.takeIf { it.isNotBlank() }?.let { add("Abort message: $it") }
        t.causes.forEach { add("Cause: $it") }
        add("Crashing thread: ${t.threadName ?: t.threadId?.toString() ?: "unknown"}")
        t.frames.forEach { add("\t" + frameText(it)) }
    }.joinToString("\n")

    private fun fold(text: String): String = RUNS.replace(text, "#")

    private fun keyOf(frame: NativeFrame): String {
        val function = frame.function?.takeIf { it.isNotBlank() }
        return if (function != null) "${base(frame.file)}!$function" else "${base(frame.file)}+${frame.relPc.toString(16)}"
    }

    // The signature's key lines: the signal name; for SIGABRT the first line
    // of the abort message with digit and hex runs folded; then the first five
    // frames outside libc, libart and libbase.
    fun keyLines(t: Tombstone): List<String> = buildList {
        val signal = t.signal ?: "unknown"
        add(signal)
        if (signal == "SIGABRT") add(fold(t.abortMessage.orEmpty().lineSequence().firstOrNull().orEmpty()))
        addAll(t.frames.filter { base(it.file) !in SKIPPED_LIBRARIES }.take(5).map(::keyOf))
    }

    // The first frame outside the system libraries as `lib!function`, or empty.
    fun place(t: Tombstone): String = t.frames.firstOrNull { base(it.file) !in SKIPPED_LIBRARIES }?.let(::keyOf).orEmpty()

    fun placeShort(t: Tombstone): String =
        t.frames.firstOrNull { base(it.file) !in SKIPPED_LIBRARIES }?.function?.takeIf { it.isNotBlank() }?.replace(WHITE, "_").orEmpty()

    // The key lines with no tombstone (Android 11 keeps only the signal).
    fun keyLinesFor(signal: String): List<String> = listOf(signal)
}
