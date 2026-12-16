// Octo's license and trademark notice as the phone and desktop apps show them
// in About: the face the text reads in, the trademark notice made plain, and
// the text Copy puts on the clipboard.
package app.winters.octo.legal

object LegalText {
    /** The PolyForm Noncommercial 1.0.0 terms, named when the bundled license cannot be read. */
    const val POLYFORM_URL = "https://polyformproject.org/licenses/noncommercial/1.0.0"

    /** Up to this text scale the license reads in monospace; above it, the body face fits more words on a line. */
    const val MONOSPACE_UP_TO_SCALE = 1.3f

    /** Whether the license and trademark text read in monospace at this text scale. */
    fun monospaced(textScale: Float): Boolean = textScale <= MONOSPACE_UP_TO_SCALE

    /** The text with every line break as "\n". */
    fun lines(raw: String): String = raw.replace("\r\n", "\n").replace("\r", "\n")

    /** The repo's TRADEMARK.md as read in the app: each link reads as its words, each bare address as itself. */
    fun trademark(raw: String): String = lines(raw)
        .replace(MarkdownLink) { it.groupValues[1] }
        .replace(AutoLink) { it.groupValues[1] }
        .trim()

    /** What Copy puts on the clipboard: the license, then the trademark notice under its heading. */
    fun copyText(license: String, heading: String, trademark: String): String =
        "${license.trimEnd()}\n\n\n$heading\n\n${trademark.trim()}\n"

    /** A line at least this long in the bundled texts was broken only to fit a 72 to 80 column file. */
    const val WRAPPED_AT = 50

    /**
     * The text as a screen shows it: lines broken only to fit the file run on as one paragraph, so a
     * narrow phone never shows half lines; short lines, list items, numbered clauses and capital
     * headings keep their breaks; ruler lines of = or - go; a markdown heading loses its # marks.
     * Copy keeps the file's own text.
     */
    fun readable(text: String): String {
        val kept = mutableListOf<String>()
        var joinsNext = false
        for (raw in lines(text).split("\n")) {
            val trimmed = raw.trim()
            if (Ruler.matches(trimmed)) {
                joinsNext = false
                continue
            }
            val heading = HeadingMark.find(raw)
            val line = heading?.let { raw.substring(it.range.last + 1) } ?: raw
            val continues = joinsNext && trimmed.isNotEmpty() && heading == null && !ListItem.containsMatchIn(line)
            if (continues) kept[kept.lastIndex] = kept.last().trimEnd() + " " + trimmed else kept += line.trimEnd()
            joinsNext = heading == null && trimmed.length >= WRAPPED_AT && trimmed != trimmed.uppercase()
        }
        return kept.joinToString("\n").replace(InlineCode) { it.groupValues[1] }
    }
}

private val MarkdownLink = Regex("""\[([^\]]+)]\([^)\s]*\)""")
private val AutoLink = Regex("""<(https?://[^>\s]+)>""")
private val InlineCode = Regex("""`([^`\n]+)`""")
private val Ruler = Regex("""^[=\-_*]{3,}$""")
private val HeadingMark = Regex("""^#{1,6}\s+""")
private val ListItem = Regex("""^\s*(?:[-*•]\s|\d+[.)]\s|\([a-z0-9]+\)\s)""")
