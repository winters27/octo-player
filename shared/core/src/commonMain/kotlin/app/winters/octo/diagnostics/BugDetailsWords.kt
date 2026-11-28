package app.winters.octo.diagnostics

// Every word of the "Details for a bug report" row, its search entry and its
// sheet. Each value equals the key of the same name in the shared
// bug-details/words.json, which both phones' tests read.
object BugDetailsWords {
    const val GROUP = "Help"
    const val ROW_TITLE = "Details for a bug report"
    const val ROW_HELPER = "Version, memory and how Octo started and stopped lately, to share in an issue."
    const val SEARCH_ID = "bug_details"
    const val SEARCH_HELPER = "Version, memory and how Octo started and stopped lately, to share in an issue"
    val KEYWORDS: List<String> = listOf("bug", "issue", "report", "logs", "version", "copy", "support", "share", "diagnostics", "crash")
    const val HEADING = "Details for a bug report"

    // Holds <device> once, replaced by the device word.
    const val PARAGRAPH_ONE =
        "These details help find what went wrong. They hold Octo's version, this <device>'s model and system version, " +
            "memory use, how Octo started and stopped lately, and the settings below."
    const val DEVICE_ANDROID = "phone"
    const val DEVICE_IPHONE = "iPhone"
    const val PARAGRAPH_TWO = "They never hold your server's address, your user name, passwords, what you listened to, or song titles."
    const val NOT_READY = "Some details weren't ready and are left out."
    const val CANNOT_WRITE = "Octo couldn't make the file. You can copy the text below."
    const val SHOW_EVERYTHING = "Show everything"
    const val SHARE = "Share"
    const val CANCEL = "Cancel"
    const val SHARE_TITLE = "Octo details for a bug report"
    const val FILE_NAME = "octo-details-<yyyy-MM-dd-HHmm>.txt"

    fun paragraphOne(device: String): String = PARAGRAPH_ONE.replace("<device>", device)
}
