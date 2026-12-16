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
}

private val MarkdownLink = Regex("""\[([^\]]+)]\([^)\s]*\)""")
private val AutoLink = Regex("""<(https?://[^>\s]+)>""")
