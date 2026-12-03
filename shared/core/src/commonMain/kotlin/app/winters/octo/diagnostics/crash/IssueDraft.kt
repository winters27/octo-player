package app.winters.octo.diagnostics.crash

// What the draft is made from. Apps build it from one local report (count 1).
data class DraftInput(
    val platform: String,
    val os: String?,
    val kind: String,
    val title: String,
    val message: String?,
    val top: List<String>,
    val count: Long,
    val firstSeen: String,
    val lastSeen: String,
    val versions: List<String>,
    val appVersion: String,
    val build: String,
    val system: String,
    val signature: String,
    val log: String?,
)

// The draft: `url` opens a new issue, `urlNoCopy` is the same when the copy
// failed, and `clipboard` is what the person pastes. `urlPrefix` is everything
// in `url` up to and including `body=`, and `encodedBody` the rest.
data class Draft(
    val repo: String,
    val title: String,
    val body: String,
    val url: String,
    val urlNoCopy: String,
    val urlPrefix: String,
    val encodedBody: String,
    val clipboard: String,
) {
    // The draft by its JSON key, as cases.json names them.
    val fields: Map<String, String>
        get() = linkedMapOf(
            "repo" to repo,
            "title" to title,
            "body" to body,
            "url" to url,
            "urlNoCopy" to urlNoCopy,
            "urlPrefix" to urlPrefix,
            "encodedBody" to encodedBody,
            "clipboard" to clipboard,
        )
}

object IssueDraft {
    const val APP_REPO = "winters27/octo-player"
    const val SERVER_REPO = "winters27/octo"
    const val TITLE_UNITS = 120

    private const val BODY_COPIED = "Octo copied them to your clipboard. Paste them below."
    private const val BODY_COPIED_LOG = " The whole log is also a .txt file on this crash's page in Octo, if you want to attach it."
    private const val BODY_NOT_COPIED = "Copy them from this crash's page in Octo and paste them below."
    private const val BODY_NOT_COPIED_LOG = " The whole log is also a .txt file there, if you want to attach it."

    fun repoFor(platform: String): String = if (platform == "server") SERVER_REPO else APP_REPO

    // The words for an app in titles and in the facts table.
    fun appWords(platform: String, os: String?): String = when (platform) {
        "android" -> "Android"
        "iphone" -> "iPhone"
        "server" -> "Server"
        "desktop" -> when (os) {
            "windows" -> "Desktop (Windows)"
            "linux" -> "Desktop (Linux)"
            "mac" -> "Desktop (Mac)"
            else -> "Desktop"
        }
        else -> platform
    }

    // The line a new issue starts with when an earlier issue for the crash was
    // closed.
    fun looksLikeLine(number: String): String = "This looks like #$number again.\n\n"

    // The new-issue address with the looks-like line in front of the body.
    fun looksLikeUrl(draft: Draft, number: String, copyFailed: Boolean): String {
        val base = if (copyFailed) draft.urlNoCopy else draft.url
        val tail = if (draft.urlPrefix.length <= base.length) base.substring(draft.urlPrefix.length) else ""
        return draft.urlPrefix + UrlEncode.component(looksLikeLine(number)) + tail
    }

    // Backticks removed, | escaped, line breaks as spaces; `unknown` when
    // nothing is left.
    private fun cell(value: String): String {
        val cleaned = value.replace("`", "").replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').replace("|", "\\|")
        return if (Cuts.trim(cleaned).isEmpty()) "unknown" else cleaned
    }

    // Backticks removed and line breaks as spaces, for text inside a code span.
    private fun inline(value: String): String = value.replace("`", "").replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')

    // Backticks, one more than the longest run inside `content`, at least
    // three.
    private fun fenceFor(content: String): String {
        var longest = 0
        var run = 0
        for (ch in content) {
            if (ch == '`') {
                run++
                longest = maxOf(longest, run)
            } else {
                run = 0
            }
        }
        return "`".repeat(maxOf(longest + 1, 3))
    }

    private fun seenText(count: Long, first: String, last: String): String {
        val firstCell = cell(first)
        val lastCell = cell(last)
        return when {
            count <= 1 -> "once, $lastCell"
            firstCell == lastCell -> "$count times, $firstCell"
            else -> "$count times, $firstCell to $lastCell"
        }
    }

    private fun textBlock(title: String, content: String, fence: String): String = "**$title**\n\n${fence}text\n$content\n$fence"

    private fun detailsBlock(fence: String, content: String): String =
        "<details><summary>Full log</summary>\n\n${fence}text\n$content\n$fence\n\n</details>"

    private fun issueBody(app: String, version: String, signature: String, words: String): String =
        "**What happened:** (a line about what you were doing helps)\n\n`$app ${inline(version)}` signature `${inline(signature)}`\n\n**Crash details:** $words\n"

    // Builds the draft. The clipboard is at most 58,000 units whenever the
    // message (1,000 units), the top lines (24 of 300) and the facts are within
    // their own limits; the log is cut to fit.
    fun build(input: DraftInput, table: HeadingTable = HeadingTable.embedded): Draft {
        val app = appWords(input.platform, input.os)
        val repo = repoFor(input.platform)
        val title = Cuts.cutAtWord(input.title, TITLE_UNITS)
        val hasLog = input.log != null
        val copied = if (hasLog) BODY_COPIED + BODY_COPIED_LOG else BODY_COPIED
        val notCopied = if (hasLog) BODY_NOT_COPIED + BODY_NOT_COPIED_LOG else BODY_NOT_COPIED
        val body = issueBody(app, input.appVersion, input.signature, copied)
        val bodyNoCopy = issueBody(app, input.appVersion, input.signature, notCopied)
        val urlPrefix = "https://github.com/$repo/issues/new?title=${UrlEncode.component(title)}&body="
        val encodedBody = UrlEncode.component(body)
        val url = urlPrefix + encodedBody
        val urlNoCopy = urlPrefix + UrlEncode.component(bodyNoCopy)

        val buildPart = if (input.build.isEmpty()) "" else " (${cell(input.build)})"
        val versions = if (input.versions.isEmpty()) "unknown" else input.versions.take(3).joinToString(", ") { cell(it) }
        val table1 = "| | |\n|---|---|\n| App | `$app ${cell(input.appVersion)}$buildPart` |\n| Device | `${cell(input.system)}` |\n" +
            "| Kind | `${cell(input.kind)}` |\n| Seen | ${seenText(input.count, input.firstSeen, input.lastSeen)} |\n" +
            "| Versions | `$versions` |\n| Signature | `${cell(input.signature)}` |"

        val blocks = arrayListOf(table1)
        input.message?.let { raw ->
            val message = Cuts.normalizeBreaks(raw)
            blocks.add(textBlock("Message", message, fenceFor(message)))
        }
        if (input.top.isNotEmpty()) {
            val top = input.top.joinToString("\n") { Cuts.normalizeBreaks(it) }
            blocks.add(textBlock("Top of the stack", top, fenceFor(top)))
        }
        input.log?.let { raw ->
            val full = Cuts.normalizeBreaks(raw)
            val fence = fenceFor(full)
            val sized = blocks + detailsBlock(fence, "")
            val fixed = ("\n" + sized.joinToString("\n\n")).length
            val budget = maxOf(0, table.total - fixed).toLong()
            blocks.add(detailsBlock(fence, LogCut.cut(full, budget, table)))
        }
        val clipboard = "\n" + blocks.joinToString("\n\n")
        return Draft(repo, title, body, url, urlNoCopy, urlPrefix, encodedBody, clipboard)
    }
}
