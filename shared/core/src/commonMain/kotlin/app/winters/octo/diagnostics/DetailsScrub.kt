package app.winters.octo.diagnostics

// Takes out of a bug report line anything that could name the person, their
// server or their music, in this order: addresses, emails, the known values
// (when given), paths, IP numbers, JWTs, then any long token. Both phones run
// these steps; the cases are in the shared bug-details/scrub-cases.txt.
object DetailsScrub {
    // A scheme and ://, also percent-encoded or with JSON-escaped slashes, up
    // to just before a space, a quote, < or >.
    private val ADDRESS = Regex("""(?i)(?:https?|wss?|content|file)(?:://|%3A%2F%2F|:\\/\\/)[^\s"'<>]*""")

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")

    // A slash plain, JSON-escaped or percent-encoded.
    private const val SEP = """(?:/|\\/|%2F)"""

    // A path under a folder that holds the person's files, up to just before a
    // quote, the line end, or a ), , or ] followed by a space or the line end;
    // spaces inside it go with it.
    private val PATH = Regex(
        """(?i)$SEP(?:storage|sdcard|data${SEP}user|data${SEP}data|mnt|var${SEP}mobile|private${SEP}var)$SEP.*?(?=["']|[),\]](?: |$)|$)""",
    )

    private val IPV4 = Regex("""(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?!\w|\.\d)""")

    private const val HEX = "[0-9A-Fa-f]{1,4}"

    // Eight groups, or groups around one :: with at least one group.
    private const val IPV6 = "(?:(?:$HEX:){7}$HEX|(?:$HEX(?::$HEX)*)?::$HEX(?::$HEX)*|$HEX(?::$HEX)*::)"

    private val IPV6_IN_BRACKETS = Regex("""\[$IPV6(?:%\w+)?\]""")

    private val IPV6_BARE = Regex("""(?<![\w:])$IPV6(?:%\w+)?(?![\w:])""")

    private val JWT = Regex("""(?<![\w-])eyJ[\w-]*\.[\w-]+\.[\w-]+""")

    // A run of 32 or more letters, digits and _ is a token when it holds a
    // digit and one of its pieces between _ is 16 or more long; words joined
    // by _, such as a launch verdict, and long class names are not.
    private val RUN = Regex("""\w{32,}""")

    private const val PIECE_MIN = 16

    // A known value shorter than this is never replaced: it would hit
    // ordinary words.
    private const val NEEDLE_MIN = 3

    // The words inside the scrub's own <...> marks, which a known value equal
    // to one of them must leave alone.
    private val MARKS = setOf("address", "email", "server", "user", "path", "ip", "token")

    private class Known(val needles: ScrubNeedles, val regex: Regex?, val marks: Map<String, String>)

    @Volatile
    private var known: Known? = null

    fun line(text: String, needles: ScrubNeedles?): String {
        var out = ADDRESS.replace(text, "<address>")
        out = EMAIL.replace(out, "<email>")
        if (needles != null) out = replaceKnown(out, needles)
        out = PATH.replace(out, "<path>")
        out = IPV4.replace(out, "<ip>")
        out = IPV6_IN_BRACKETS.replace(out, "<ip>")
        out = IPV6_BARE.replace(out, "<ip>")
        out = JWT.replace(out, "<token>")
        out = RUN.replace(out) { run ->
            if (run.value.any { it.isDigit() } && run.value.split('_').any { it.length >= PIECE_MIN }) "<token>" else run.value
        }
        return out
    }

    // Each known value of NEEDLE_MIN or more characters, longest first,
    // case-blind, plain, percent-encoded and JSON-escaped, only where the
    // character before and after it is not a letter or digit. A value equal
    // to a part of the package name is skipped.
    private fun replaceKnown(text: String, needles: ScrubNeedles): String {
        val compiled = compiled(needles)
        val regex = compiled.regex ?: return text
        return regex.replace(text) { match ->
            val start = match.range.first
            val end = match.range.last + 1
            val inMark = start > 0 && end < text.length && text[start - 1] == '<' && text[end] == '>' &&
                match.value.lowercase() in MARKS
            if (inMark) match.value else compiled.marks[match.value.lowercase()] ?: match.value
        }
    }

    private fun compiled(needles: ScrubNeedles): Known {
        known?.takeIf { it.needles == needles }?.let { return it }
        val parts = needles.packageName.split('.').filter { it.isNotEmpty() }
        fun usable(value: String) = value.length >= NEEDLE_MIN && parts.none { it.equals(value, ignoreCase = true) }
        val forms = (
            needles.servers.map { it.trim() }.filter(::usable).flatMap { value -> formsOf(value).map { it to "<server>" } } +
                needles.users.map { it.trim() }.filter(::usable).flatMap { value -> formsOf(value).map { it to "<user>" } }
            ).distinctBy { it.first.lowercase() }.sortedByDescending { it.first.length }
        val regex = if (forms.isEmpty()) {
            null
        } else {
            Regex(
                "(?<![\\p{L}\\p{N}])(?:" + forms.joinToString("|") { Regex.escape(it.first) } + ")(?![\\p{L}\\p{N}])",
                RegexOption.IGNORE_CASE,
            )
        }
        return Known(needles, regex, forms.associate { it.first.lowercase() to it.second }).also { known = it }
    }

    private fun formsOf(value: String): List<String> = listOf(value, percent(value), jsonEscaped(value)).distinct()

    private fun percent(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            if (code < 0x80 && (char.isLetterOrDigit() || char in "-._~")) append(char) else append("%%%02X".format(code))
        }
    }

    private fun jsonEscaped(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("/", "\\/")
}
