package app.winters.octo.songfix

import app.winters.octo.subsonic.FixIssue
import app.winters.octo.subsonic.FixRequestSpec
import app.winters.octo.subsonic.PutBackInfo
import app.winters.octo.subsonic.WrongVersionKind

object SongFixWords {
    const val MENU_ROW = "Fix this song"
    const val TITLE = "Fix this song"
    const val SUBTITLE = "What is wrong with this song?"
    const val DONE = "Done"
    const val CLOSE = "Close"
    const val CANCEL = "Cancel"
    const val BACK = "Back"
    const val TRY_AGAIN = "Try again"
    const val UNDO = "Undo"

    const val LOADING = "Checking options for this song..."
    const val OFFLINE = "Connect to your Octo server to fix this song."
    const val SERVER_UNREACHABLE = "Could not reach your Octo server just now."
    const val CONNECTION_LOST_POLLING = "Lost connection to server. Checking again..."
    const val SUBMIT_UNREACHABLE = "Could not reach your Octo server. Try again."
    const val NOTHING_AVAILABLE = "This song cannot be changed from this account."

    const val PUT_BACK_TITLE = "Put back previous copy"
    const val PUT_BACK_ACTION = "Put back"
    const val PUT_BACK_WORKING = "Putting back the previous copy..."
    const val PUT_BACK_DONE = "Previous copy put back."
    const val PUT_BACK_DEFAULT_SUMMARY = "Restore the copy from before the last swap."

    const val ISSUE_INSTRUMENTAL = "Instrumental or no vocals"
    const val ISSUE_INSTRUMENTAL_DETAIL = "Plays the beat or backing track instead of the vocals"
    const val ISSUE_WRONG_VERSION = "Wrong version"
    const val ISSUE_WRONG_VERSION_DETAIL = "Clean edit, live recording, remix, or a different song"
    const val ISSUE_QUALITY_GLITCH = "Glitchy, cut off, or low quality"
    const val ISSUE_QUALITY_GLITCH_DETAIL = "Skips, cuts out early, or sounds rough"
    const val ISSUE_METADATA = "Wrong tags, cover art, or lyrics"
    const val ISSUE_METADATA_DETAIL = "Audio is fine, but the title, cover, or lyrics are off"

    const val MISMATCH_PROMPT = "What kind of wrong version is it?"
    const val MISMATCH_CLEAN = "Clean instead of explicit"
    const val MISMATCH_LIVE_OR_ACOUSTIC = "Live or acoustic"
    const val MISMATCH_REMIX_OR_SPEED = "Remix or speed change"
    const val MISMATCH_DIFFERENT_SONG = "Different song"

    const val FIND_AND_REPLACE = "Find and replace"
    const val PICK_MANUALLY = "Pick a copy yourself"
    const val REQUEST_FIX = "Ask owner to fix"
    const val REQUEST_NOTE_HINT = "Optional note for the owner"
    const val REQUEST_SENT_TITLE = "Fix request sent"
    const val REQUEST_SENT_DETAIL = "Waiting for a family manager to review this song."
    const val SONG_FIX_REQUEST_KIND = "Song fix"

    const val ACTION_CHOOSE_LYRICS = "Choose synced lyrics"
    const val ACTION_LOOKUP_TAGS = "Look up tags"
    const val ACTION_SWAP_COVER = "Fix cover art"
    const val ACTION_OPEN_MANAGE = "Open in Manage"
    const val WRONG_LYRICS_LINK = "Wrong lyrics?"

    const val WORKING_DEFAULT = "Looking for a better copy..."
    const val DONE_TITLE = "Song replaced"
    const val DONE_DETAIL = "Your catalog is updated with the new copy."
    const val NOT_FOUND_TITLE = "No verified replacement found"
    const val NOT_FOUND_DETAIL = "Your original file was left untouched. You can pick a copy yourself."
    const val FAILED_TITLE = "Could not fix this song"
    const val FAILED_DETAIL = "Your original file was left untouched."
    const val MANUAL_PICK_OPENING = "Opening search results..."

    private const val DOT = " · "

    fun songLine(title: String, artist: String): String =
        if (artist.isBlank()) title else "$title by $artist"

    fun issueTitle(issue: FixIssue): String = when (issue) {
        FixIssue.Instrumental -> ISSUE_INSTRUMENTAL
        FixIssue.WrongVersion -> ISSUE_WRONG_VERSION
        FixIssue.QualityGlitch -> ISSUE_QUALITY_GLITCH
        FixIssue.Metadata -> ISSUE_METADATA
    }

    fun issueDetail(issue: FixIssue): String = when (issue) {
        FixIssue.Instrumental -> ISSUE_INSTRUMENTAL_DETAIL
        FixIssue.WrongVersion -> ISSUE_WRONG_VERSION_DETAIL
        FixIssue.QualityGlitch -> ISSUE_QUALITY_GLITCH_DETAIL
        FixIssue.Metadata -> ISSUE_METADATA_DETAIL
    }

    fun mismatchLabel(kind: WrongVersionKind): String = when (kind) {
        WrongVersionKind.Clean -> MISMATCH_CLEAN
        WrongVersionKind.LiveOrAcoustic -> MISMATCH_LIVE_OR_ACOUSTIC
        WrongVersionKind.RemixOrSpeed -> MISMATCH_REMIX_OR_SPEED
        WrongVersionKind.DifferentSong -> MISMATCH_DIFFERENT_SONG
    }

    fun fixRequestIssueLabel(fix: FixRequestSpec?): String {
        val rawIssue = fix?.issue?.trim().orEmpty()
        if (rawIssue.isEmpty()) return ""
        return when (FixIssue.of(rawIssue)) {
            FixIssue.Instrumental -> ISSUE_INSTRUMENTAL
            FixIssue.QualityGlitch -> ISSUE_QUALITY_GLITCH
            FixIssue.Metadata -> ISSUE_METADATA
            FixIssue.WrongVersion -> {
                val detail = WrongVersionKind.of(fix?.mismatch)?.let(::mismatchLabel)
                if (detail != null) "$ISSUE_WRONG_VERSION$DOT$detail" else ISSUE_WRONG_VERSION
            }
            null -> rawIssue
        }
    }

    fun candidateProgress(index: Int?, total: Int?): String? = when {
        index != null && index > 0 && total != null && total > 0 -> "Checking copy $index of $total"
        index != null && index > 0 -> "Checking copy $index"
        else -> null
    }

    fun replacedToast(title: String): String =
        if (title.isBlank()) DONE_TITLE else "Replaced $title"

    fun putBackSummary(info: PutBackInfo): String {
        info.summary?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
        val was = info.wasSummary?.trim()?.takeIf(String::isNotEmpty)
        val now = info.nowSummary?.trim()?.takeIf(String::isNotEmpty)
        return when {
            was != null && now != null -> "Restore $was (replaces $now)"
            was != null -> "Restore $was"
            else -> PUT_BACK_DEFAULT_SUMMARY
        }
    }

    fun allStaticWords(): List<String> = listOf(
        MENU_ROW,
        TITLE,
        SUBTITLE,
        DONE,
        CLOSE,
        CANCEL,
        BACK,
        TRY_AGAIN,
        UNDO,
        LOADING,
        OFFLINE,
        SERVER_UNREACHABLE,
        CONNECTION_LOST_POLLING,
        SUBMIT_UNREACHABLE,
        NOTHING_AVAILABLE,
        PUT_BACK_TITLE,
        PUT_BACK_ACTION,
        PUT_BACK_WORKING,
        PUT_BACK_DONE,
        PUT_BACK_DEFAULT_SUMMARY,
        ISSUE_INSTRUMENTAL,
        ISSUE_INSTRUMENTAL_DETAIL,
        ISSUE_WRONG_VERSION,
        ISSUE_WRONG_VERSION_DETAIL,
        ISSUE_QUALITY_GLITCH,
        ISSUE_QUALITY_GLITCH_DETAIL,
        ISSUE_METADATA,
        ISSUE_METADATA_DETAIL,
        MISMATCH_PROMPT,
        MISMATCH_CLEAN,
        MISMATCH_LIVE_OR_ACOUSTIC,
        MISMATCH_REMIX_OR_SPEED,
        MISMATCH_DIFFERENT_SONG,
        FIND_AND_REPLACE,
        PICK_MANUALLY,
        REQUEST_FIX,
        REQUEST_NOTE_HINT,
        REQUEST_SENT_TITLE,
        REQUEST_SENT_DETAIL,
        SONG_FIX_REQUEST_KIND,
        ACTION_CHOOSE_LYRICS,
        ACTION_LOOKUP_TAGS,
        ACTION_SWAP_COVER,
        ACTION_OPEN_MANAGE,
        WRONG_LYRICS_LINK,
        WORKING_DEFAULT,
        DONE_TITLE,
        DONE_DETAIL,
        NOT_FOUND_TITLE,
        NOT_FOUND_DETAIL,
        FAILED_TITLE,
        FAILED_DETAIL,
        MANUAL_PICK_OPENING,
    )
}
