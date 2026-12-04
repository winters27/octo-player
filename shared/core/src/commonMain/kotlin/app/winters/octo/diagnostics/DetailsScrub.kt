package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.crash.Cuts
import app.winters.octo.diagnostics.crash.Needles
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern

// What one scrub depends on besides the text: the known values (each
// "server:<value>", "user:<value>" or a bare value, which is a user), the
// folders the device itself holds (path prefixes, never known values) and the
// lines that are section headings (a line equal to one skips the known values).
data class ScrubConfig(
    val needles: List<String> = emptyList(),
    val folders: List<String> = emptyList(),
    val headings: Set<String> = emptySet(),
)

// Takes out of a report's text anything that could name the person, their
// server or their music, in this order: addresses, emails, the known values
// (when given), paths, IP numbers, JWTs, then any long token. The text is split
// on every line break kind, each line is scrubbed alone and the lines are
// joined with LF, so a path at the end of an inner line never reaches past it.
// A line a pattern cannot finish (a stack overflow in the regex engine)
// becomes REMOVED. The Rust server and the Swift app run the same steps; the
// cases every port passes are the shared bug-details/scrub-cases.txt.
object DetailsScrub {
    const val REMOVED = "<line removed>"

    private const val SERVER_MARK = "<server>"
    private const val USER_MARK = "<user>"

    // The words inside the scrub's own <...> marks, which a known value equal
    // to one of them leaves alone.
    private val MARKS = setOf("address", "email", "server", "user", "path", "ip", "token", "text", "query")

    // A run is a token when one of its pieces between _ is this long (and it
    // holds a digit).
    private const val PIECE_MIN = 16

    private const val CACHE_SIZE = 4

    // A character that is not a space, tab, line feed, vertical tab, form feed
    // or carriage return.
    private const val S = """[^ \t\n\x0B\x0C\r]"""

    private val FRAME = Regex(
        """^[ \t\n\x0B\x0C\r]*(?:at $S+\(.*\)$|at $S+\.rs:[0-9]+(?::[0-9]+)?$|at $S+!$S.*\+0x[0-9A-Fa-f]+$|at $S+\+0x[0-9A-Fa-f]+$|at $S+(?: .*)? \+ 0x[0-9A-Fa-f]+$|[0-9]+: (?:0x[0-9A-Fa-f]+ - )?(?:<.+>|[^ \t\n\x0B\x0C\r:<]+)::$S+(?:<.*>$S*)?$)""",
    )

    private val ADDRESS_START = Regex("""(?iu)(?:https?|wss?|content|file)(?:://|%3A%2F%2F|:\\/\\/)""")

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")

    // A line with none of these has no path in it.
    private val PATH_HINT = Regex("""(?iu)[/\\]|%2F|%5C""")

    // A slash plain, JSON-escaped or percent-encoded.
    private const val SEP = """(?:/|\\/|%2F)"""

    // The folders every device holds people's files under (each separator
    // plain, JSON-escaped or percent-encoded), a drive letter, and a UNC share.
    private val FIXED_PATH = Regex(
        """(?iu)(?:$SEP(?:storage|sdcard|data${SEP}user|data${SEP}data|mnt|var${SEP}mobile|private${SEP}var|home|Users|root|media|srv|Volumes|var${SEP}containers)$SEP|(?<![A-Za-z0-9_])[A-Za-z](?::|%3A)(?:[\\/]|%5C|%2F)|\\\\[^\\ \t\n\x0B\x0C\r]+\\)""",
    )

    // A configured folder's separators in any form, either slash.
    private const val FOLDER_SEP = """(?:\\\\|\\/|\\|/|%2F|%5C)"""

    private val IPV4_HINT = Regex("""[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}""")

    private val IPV4 = Regex("""(?<![A-Za-z0-9_.])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![A-Za-z0-9_]|\.[0-9])""")

    private const val HEX = "[0-9A-Fa-f]{1,4}"

    // Eight groups, or groups around one :: with at least one group.
    private const val IPV6 = "(?:(?:$HEX:){7}$HEX|(?:$HEX(?::$HEX)*)?::$HEX(?::$HEX)*|$HEX(?::$HEX)*::)"

    private val IPV6_HINT = Regex("""::|(?:[0-9A-Fa-f]{1,4}:){7}""")

    private val IPV6_IN_BRACKETS = Regex("""\[$IPV6(?:%[A-Za-z0-9_]+)?\]""")

    private val IPV6_BARE = Regex("""(?<![A-Za-z0-9_:])$IPV6(?:%[A-Za-z0-9_]+)?(?![A-Za-z0-9_:])""")

    private val JWT = Regex("""(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]*\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")

    // A run of 32 or more ASCII letters, digits and _.
    private val RUN = Regex("""[A-Za-z0-9_]{32,}""")

    // The text with every line scrubbed: the pattern rules, then the known
    // values of `needles` (none when null) and its folders as path prefixes.
    fun text(s: String, needles: ScrubNeedles? = null): String = text(s, needles?.config() ?: ScrubConfig())

    fun text(s: String, config: ScrubConfig): String {
        val compiled = compiled(config)
        return splitLines(s).joinToString("\n") { guarded { scrubLine(it, compiled) } }
    }

    // One line, for callers that hold a single line.
    internal fun line(line: String, config: ScrubConfig): String {
        val compiled = compiled(config)
        return guarded { scrubLine(line, compiled) }
    }

    // What a line becomes when the regex engine could not finish it.
    internal fun guarded(block: () -> String): String = try {
        block()
    } catch (overflow: StackOverflowError) {
        REMOVED
    }

    // Splits on CRLF, CR, LF, U+0085, U+2028 and U+2029 (never on a form
    // feed); the lines are the pieces between breaks, with the empty piece
    // after a final break kept.
    internal fun splitLines(s: String): List<String> {
        val lines = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\n' || c == '\r' || c == '\u0085' || c == ' ' || c == ' ') {
                lines.add(s.substring(start, i))
                if (c == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++
                start = i + 1
            }
            i++
        }
        lines.add(s.substring(start))
        return lines
    }

    private fun scrubLine(line: String, compiled: Compiled): String {
        val frame = FRAME.containsMatchIn(line)
        val skipKnown = frame || line in compiled.headings
        var out = maskEmails(scanAddresses(line))
        val set = compiled.needles
        if (!skipKnown && set != null) out = replaceKnown(out, set)
        out = scanPaths(out, compiled)
        out = maskIps(out)
        return maskTokens(out)
    }

    private fun isAsciiSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    private val LETTER_OR_DIGIT = setOf(
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
        Character.OTHER_LETTER, Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
    ).map { it.toInt() }.toSet()

    private val PUNCTUATION = setOf(
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
    ).map { it.toInt() }.toSet()

    // A letter or a digit in any script (Unicode categories L and N).
    internal fun isLetterOrDigit(cp: Int): Boolean = Character.getType(cp) in LETTER_OR_DIGIT

    // Punctuation in any script (Unicode category P).
    private fun isPunctuation(cp: Int): Boolean = Character.getType(cp) in PUNCTUATION

    private fun openedAfterQuote(line: String, start: Int): Boolean = start > 0 && line[start - 1] == '\''

    // The last ' at or after `from` that is followed by the end of the line, a
    // space or punctuation.
    private fun closingQuote(line: String, from: Int): Int? {
        var found: Int? = null
        var i = from
        while (i < line.length) {
            if (line[i] == '\'') {
                val closes = i + 1 >= line.length || line.codePointAt(i + 1).let { Cuts.isWhite(it) || isPunctuation(it) }
                if (closes) found = i
            }
            i++
        }
        return found
    }

    // Where an address that began at `start` and whose scheme ends at `from`
    // ends: just before an ASCII space, a double quote, < or >; when it began
    // right after a quote, spaces go with it and it ends at the last quote
    // that closes it.
    private fun addressEnd(line: String, start: Int, from: Int): Int {
        val afterQuote = openedAfterQuote(line, start)
        var end = line.length
        for (i in from until line.length) {
            val c = line[i]
            if (c == '"' || c == '<' || c == '>' || (!afterQuote && isAsciiSpace(c))) {
                end = i
                break
            }
        }
        if (afterQuote) end = minOf(end, closingQuote(line, from) ?: line.length)
        return maxOf(end, from)
    }

    // The first ", or the first ), , or ] followed by a space or the end of the
    // line, at or after `from`; else the end of the line.
    private fun lazyStop(line: String, from: Int): Int {
        var i = from
        while (i < line.length) {
            val c = line[i]
            if (c == '"') return i
            if ((c == ')' || c == ',' || c == ']') && (i + 1 >= line.length || line[i + 1] == ' ')) return i
            i++
        }
        return line.length
    }

    // Where a path that began at `start` and whose prefix ends at `from` ends.
    // Spaces inside it go with it. A path that began right after a quote ends
    // at the last quote that closes it (else at the end of the line) or at a
    // double quote; any other path ends at lazyStop.
    private fun pathEnd(line: String, start: Int, from: Int): Int {
        val end = if (openedAfterQuote(line, start)) {
            val closing = closingQuote(line, from) ?: line.length
            val double = line.indexOf('"', from)
            if (double >= 0) minOf(closing, double) else closing
        } else {
            lazyStop(line, from)
        }
        return maxOf(end, from)
    }

    private fun scanAddresses(line: String): String {
        val out = StringBuilder(line.length)
        var last = 0
        var pos = 0
        while (pos <= line.length) {
            val found = ADDRESS_START.find(line, pos) ?: break
            val start = found.range.first
            val end = addressEnd(line, start, found.range.last + 1)
            out.append(line, last, start).append("<address>")
            last = end
            pos = end
        }
        return out.append(line, last, line.length).toString()
    }

    private fun maskEmails(line: String): String = if (line.indexOf('@') < 0) line else EMAIL.replace(line, "<email>")

    // The path scan alone and how many rule searches it ran: each rule keeps
    // its next match, so it searches again only once the scan has passed it.
    internal fun pathScanSearches(line: String, config: ScrubConfig): Int {
        val searched = IntArray(1)
        scanPaths(line, compiled(config), searched)
        return searched[0]
    }

    private fun scanPaths(line: String, compiled: Compiled, searched: IntArray? = null): String {
        if (!PATH_HINT.containsMatchIn(line)) return line
        val rules = compiled.folders + FIXED_PATH
        val next = arrayOfNulls<MatchResult>(rules.size)
        val done = BooleanArray(rules.size)
        val out = StringBuilder(line.length)
        var last = 0
        var pos = 0
        while (pos <= line.length) {
            var bestStart = -1
            var bestFrom = -1
            for (index in rules.indices) {
                if (done[index]) continue
                var found = next[index]
                if (found == null || found.range.first < pos) {
                    found = rules[index].find(line, pos)
                    if (searched != null) searched[0]++
                    next[index] = found
                    if (found == null) {
                        done[index] = true
                        continue
                    }
                }
                if (bestStart < 0 || found.range.first < bestStart) {
                    bestStart = found.range.first
                    bestFrom = found.range.last + 1
                }
            }
            if (bestStart < 0) break
            val end = pathEnd(line, bestStart, bestFrom)
            out.append(line, last, bestStart).append("<path>")
            last = end
            pos = end
        }
        return out.append(line, last, line.length).toString()
    }

    private fun maskIps(input: String): String {
        var line = input
        if (IPV4_HINT.containsMatchIn(line)) line = IPV4.replace(line, "<ip>")
        if (IPV6_HINT.containsMatchIn(line)) {
            line = IPV6_IN_BRACKETS.replace(line, "<ip>")
            line = IPV6_BARE.replace(line, "<ip>")
        }
        return line
    }

    private fun maskTokens(input: String): String {
        var line = input
        if (line.contains("eyJ")) line = JWT.replace(line, "<token>")
        return RUN.replace(line) { run -> if (isToken(run.value)) "<token>" else run.value }
    }

    // Words joined by _, such as a launch verdict, and long class names are
    // not tokens: a token holds a digit and one unbroken piece of PIECE_MIN or
    // more.
    private fun isToken(run: String): Boolean =
        run.any { it in '0'..'9' } && run.split('_').any { it.length >= PIECE_MIN }

    // ---------------------------------------------------------------------
    // The known values
    // ---------------------------------------------------------------------

    // One form a known value is written in: the value, percent-encoded, or
    // JSON-escaped.
    private class Form(val text: String, val mark: String, val dotted: Boolean, val anchored: Pattern)

    // The known values compiled: one pattern that finds any form, and one
    // pattern per form to tell which form (and so which mark) a hit is.
    // Longest form first.
    private class NeedleSet(val any: Pattern, val forms: List<Form>, val byLower: Map<String, Int>)

    private fun parseNeedle(entry: String): Pair<String, String> = when {
        entry.startsWith("server:") -> SERVER_MARK to entry.removePrefix("server:")
        entry.startsWith("user:") -> USER_MARK to entry.removePrefix("user:")
        else -> USER_MARK to entry
    }

    // Every UTF-8 byte outside A-Z a-z 0-9 - . _ ~ as %XX.
    internal fun percent(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            if (code < 0x80 && (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-._~")) {
                append(char)
            } else {
                append('%').append("0123456789ABCDEF"[code shr 4]).append("0123456789ABCDEF"[code and 0x0F])
            }
        }
    }

    // The value as it sits inside a JSON string: \ as \\, " as \" and / as \/.
    internal fun jsonEscaped(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("/", "\\/")

    private fun buildNeedleSet(needles: List<String>): NeedleSet? {
        class Raw(val text: String, val mark: String, val dotted: Boolean)
        val raws = ArrayList<Raw>()
        val seen = HashSet<String>()
        for (entry in needles) {
            val (mark, raw) = parseNeedle(entry)
            val value = Cuts.trim(raw)
            if (!Needles.usable(value)) continue
            for (text in listOf(value, percent(value), jsonEscaped(value))) {
                if (seen.add(text.lowercase())) raws.add(Raw(text, mark, '.' in value))
            }
        }
        val ordered = raws.sortedByDescending { it.text.length }
        val forms = ArrayList<Form>()
        for (raw in ordered) {
            val anchored = runCatching { Pattern.compile("(?iu)(?:" + Pattern.quote(raw.text) + ")") }.getOrNull() ?: continue
            forms.add(Form(raw.text, raw.mark, raw.dotted, anchored))
        }
        if (forms.isEmpty()) return null
        val any = runCatching {
            Pattern.compile("(?iu)(?:" + forms.joinToString("|") { Pattern.quote(it.text) } + ")")
        }.getOrNull() ?: return null
        val byLower = HashMap<String, Int>()
        forms.forEachIndexed { index, form -> byLower.putIfAbsent(form.text.lowercase(), index) }
        return NeedleSet(any, forms, byLower)
    }

    // The character before `start` is not a letter or digit, or the text
    // before it ends in a percent escape (%2F).
    private fun leftOk(line: String, start: Int): Boolean {
        if (start == 0) return true
        if (!isLetterOrDigit(line.codePointBefore(start))) return true
        return start >= 3 && line[start - 3] == '%' && isHex(line[start - 2]) && isHex(line[start - 1])
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    // The character at `end` is not a letter or digit.
    private fun rightOk(line: String, end: Int): Boolean = end >= line.length || !isLetterOrDigit(line.codePointAt(end))

    // The form that matches at `start`, where `foundEnd` ends the match the
    // pattern for any form gave: that form when its right boundary holds, else
    // the first form in order that matches there with its right boundary
    // holding.
    private fun hitAt(set: NeedleSet, line: String, start: Int, foundEnd: Int): Pair<Int, Form>? {
        val matched = line.substring(start, foundEnd)
        val index = set.byLower[matched.lowercase()]
        if (index != null && rightOk(line, foundEnd)) return foundEnd to set.forms[index]
        for (form in set.forms) {
            val matcher = form.anchored.matcher(line)
            matcher.region(start, line.length)
            if (!matcher.lookingAt()) continue
            val end = matcher.end()
            if (rightOk(line, end)) return end to form
        }
        return null
    }

    // A hit sitting inside the scrub's own <...> mark, whose word equals a
    // known value.
    private fun inMark(line: String, start: Int, end: Int, matched: String): Boolean =
        start > 0 && end < line.length && line[start - 1] == '<' && line[end] == '>' && matched.lowercase() in MARKS

    private fun isRunChar(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '$' || c == '-' || c == '.'

    // The dot rule: a hit with . right before and after it is a package segment
    // of a class name, and stays, only when every segment before it starts
    // with a lowercase ASCII letter and the one after it starts with an
    // uppercase ASCII letter. In a host or a file name (nas.name.lan,
    // Playlists.name.Favorites.m3u8) it goes. A known value that itself holds
    // a . never stays.
    private fun dotRuleKeeps(line: String, start: Int, end: Int, dotted: Boolean): Boolean {
        if (dotted) return false
        if (start == 0 || line[start - 1] != '.') return false
        if (end >= line.length || line[end] != '.') return false
        val before = start - 1
        var runStart = before
        while (runStart > 0 && isRunChar(line[runStart - 1])) runStart--
        val left = line.substring(runStart, before)
        if (left.isEmpty()) return false
        val lowercaseBefore = left.split('.').all { it.isNotEmpty() && it[0] in 'a'..'z' }
        var runEnd = end + 1
        while (runEnd < line.length && isRunChar(line[runEnd])) runEnd++
        val right = line.substring(end + 1, runEnd)
        val first = right.split('.').first()
        val uppercaseAfter = first.isNotEmpty() && first[0] in 'A'..'Z'
        return lowercaseBefore && uppercaseAfter
    }

    // Each known value, longest first, case-blind, plain, percent-encoded and
    // JSON-escaped, only where the character before and after it is not a
    // letter or digit (a percent escape before it also counts as a boundary).
    // One pass: a replacement is never scanned again.
    private fun replaceKnown(line: String, set: NeedleSet): String {
        val out = StringBuilder(line.length)
        val matcher = set.any.matcher(line)
        var last = 0
        var pos = 0
        while (pos <= line.length) {
            if (!matcher.find(pos)) break
            val start = matcher.start()
            val foundEnd = matcher.end()
            val step = Character.charCount(line.codePointAt(start))
            val hit = if (leftOk(line, start)) hitAt(set, line, start, foundEnd) else null
            if (hit == null) {
                pos = start + step
                continue
            }
            val (end, form) = hit
            val matched = line.substring(start, end)
            out.append(line, last, start)
            val keep = inMark(line, start, end, matched) || dotRuleKeeps(line, start, end, form.dotted)
            out.append(if (keep) matched else form.mark)
            last = end
            pos = end
        }
        return out.append(line, last, line.length).toString()
    }

    // ---------------------------------------------------------------------
    // The compiled config, kept for the last few configs
    // ---------------------------------------------------------------------

    private class Compiled(val needles: NeedleSet?, val folders: List<Regex>, val headings: Set<String>)

    private fun folderRegex(folder: String): Regex? = runCatching {
        val segments = ArrayList<String>()
        folder.split('/', '\\').forEachIndexed { index, segment ->
            if (index == 0 || segment.isNotEmpty()) segments.add(Regex.escape(segment))
        }
        Regex("(?iu)(?<![A-Za-z0-9_.-])" + segments.joinToString(FOLDER_SEP) + FOLDER_SEP)
    }.getOrNull()

    private fun build(config: ScrubConfig): Compiled = Compiled(
        needles = buildNeedleSet(config.needles),
        folders = config.folders.mapNotNull { Needles.cleanFolder(it) }.mapNotNull { folderRegex(it) },
        headings = config.headings,
    )

    private val cache = AtomicReference<List<Pair<ScrubConfig, Compiled>>>(emptyList())

    private fun compiled(config: ScrubConfig): Compiled {
        cache.get().firstOrNull { it.first == config }?.let { return it.second }
        val built = build(config)
        while (true) {
            val old = cache.get()
            val updated = (listOf(config to built) + old.filter { it.first != config }).take(CACHE_SIZE)
            if (cache.compareAndSet(old, updated)) break
        }
        return built
    }
}
