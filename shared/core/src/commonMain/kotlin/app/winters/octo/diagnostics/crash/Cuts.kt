package app.winters.octo.diagnostics.crash

// Text cutting every report limit uses. Lengths count UTF-16 units (a String's
// own length) for text and UTF-8 bytes for storage, and a cut never splits a
// character.
object Cuts {
    fun units(text: String): Int = text.length

    // The Unicode White_Space characters, all of them in the basic plane.
    fun isWhite(cp: Int): Boolean =
        cp in 9..13 || cp == 0x20 || cp == 0x85 || cp == 0xA0 || cp == 0x1680 || cp in 0x2000..0x200A ||
            cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000

    // The text without leading and trailing White_Space characters.
    fun trim(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && isWhite(text[start].code)) start++
        while (end > start && isWhite(text[end - 1].code)) end--
        return text.substring(start, end)
    }

    // The longest start of `text` of at most `limit` units, never splitting a
    // character.
    fun cutUnits(text: String, limit: Int): String {
        var used = 0
        var i = 0
        while (i < text.length) {
            val width = Character.charCount(text.codePointAt(i))
            if (used + width > limit) break
            used += width
            i += width
        }
        return text.substring(0, i)
    }

    // The longest end of `text` of at most `limit` units, never splitting a
    // character.
    fun tailUnits(text: String, limit: Int): String {
        var used = 0
        var i = text.length
        while (i > 0) {
            val width = Character.charCount(text.codePointBefore(i))
            if (used + width > limit) break
            used += width
            i -= width
        }
        return text.substring(i)
    }

    // `text` as it is when it fits; otherwise cut at the last U+0020 whose
    // start is within the limit (trailing spaces dropped), and with none at the
    // limit.
    fun cutAtWord(text: String, limit: Int): String {
        if (text.length <= limit) return text
        var lastSpace = -1
        var i = 0
        while (i < text.length) {
            if (i > limit) break
            if (text[i] == ' ') lastSpace = i
            i++
        }
        if (lastSpace > 0) {
            val head = text.substring(0, lastSpace).trimEnd(' ')
            if (head.isNotEmpty()) return head
        }
        return cutUnits(text, limit)
    }

    // The size of `text` in UTF-8 bytes.
    fun utf8Size(text: String): Int {
        var size = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            size += utf8Width(cp)
            i += Character.charCount(cp)
        }
        return size
    }

    fun utf8Width(cp: Int): Int = when {
        cp < 0x80 -> 1
        cp < 0x800 -> 2
        cp < 0x10000 -> 3
        else -> 4
    }

    // The longest start of `text` of at most `limit` UTF-8 bytes, never
    // splitting a character.
    fun cutBytes(text: String, limit: Int): String {
        if (text.length <= limit / 3 || utf8Size(text) <= limit) return text
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val width = utf8Width(cp)
            if (bytes + width > limit) break
            bytes += width
            i += Character.charCount(cp)
        }
        return text.substring(0, i)
    }

    // Line breaks, tabs and other control characters as spaces, then trimmed.
    fun singleLine(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val control = cp in 0..0x1F || cp in 0x7F..0x9F || cp == 0x2028 || cp == 0x2029
            if (control) out.append(' ') else out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return trim(out.toString())
    }

    // CRLF and lone CR as LF.
    fun normalizeBreaks(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    // Every character outside [0-9A-Za-z.] (and +- when allowed) as _, at most
    // `max` of them.
    fun cleanToken(value: String, allowPlusMinus: Boolean, max: Int): String {
        val out = StringBuilder()
        var count = 0
        var i = 0
        while (i < value.length && count < max) {
            val cp = value.codePointAt(i)
            val keep = cp < 0x80 && (cp.toChar() in 'a'..'z' || cp.toChar() in 'A'..'Z' || cp.toChar() in '0'..'9' || cp == '.'.code ||
                (allowPlusMinus && (cp == '+'.code || cp == '-'.code)))
            if (keep) out.append(cp.toChar()) else out.append('_')
            count++
            i += Character.charCount(cp)
        }
        return out.toString()
    }
}
