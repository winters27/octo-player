package app.winters.octo.server

import app.winters.octo.subsonic.FixIssue
import app.winters.octo.ui.downloads.DOWNLOADS_EMPTY
import app.winters.octo.ui.family.REQUEST_A_COPY

// The server's Outside music mode, as octoOutsideMusic reports it, and every
// rule both apps draw from it: what an add on a song found online does, the
// words a person reads where a control is missing, and what leaves the
// queue, the library views and the phone's saved songs while the server
// does not save songs found online.

const val OCTO_OUTSIDE_MUSIC = "octoOutsideMusic"

// What the server does with songs it does not own: Off (no outside row,
// stream or save), Stream only (they stream, nothing is ever saved), Stream
// and save, or Unreported, an older server, which streams and saves.
enum class OutsideMusic {
    Off,
    StreamOnly,
    StreamAndSave,
    Unreported,
    ;

    val showsOutside: Boolean get() = this != Off
    val savesOutside: Boolean get() = this == StreamAndSave || this == Unreported
}

const val STREAM_ONLY_NOTE = "This server plays songs found online but doesn't save them."
const val OUTSIDE_OFF_NOTE = "Songs found online are off on this server."
const val STREAM_ONLY_SAVE_NOTE = "This server doesn't keep songs found online. Save one to find it in Saved; it plays from where it was found."
const val STREAM_ONLY_OFFERS = "Plays songs found online. This server doesn't save them."
const val STREAM_ONLY_PLAN_LINE = "Songs you save play from the internet. This server doesn't keep copies."
const val IMPORT_NO_SAVE_NOTE = "This server doesn't save songs found online, so missing songs play from the internet."
const val FAMILY_SAVES_NOTE = "Your family plan saves songs found online instead of adding them. Use Save on the song."
const val OUTSIDE_SAVED_HIDDEN = "Saved songs found online are hidden while outside music is off."

// The mode an extension list ("name:version") reports: one version of
// octoOutsideMusic names it (1 Off, 2 Stream only, 3 Stream and save); none
// is an older server; any other value, or several, reads as Stream and save.
fun outsideMusicOf(extensions: Collection<String>): OutsideMusic {
    val prefix = "$OCTO_OUTSIDE_MUSIC:"
    val versions = extensions.filter { it.startsWith(prefix) }.mapTo(HashSet()) { it.removePrefix(prefix) }
    if (versions.isEmpty()) return OutsideMusic.Unreported
    return when (versions.singleOrNull()) {
        "1" -> OutsideMusic.Off
        "2" -> OutsideMusic.StreamOnly
        else -> OutsideMusic.StreamAndSave
    }
}

// What an add on a song found online does for this account: Download asks
// the server to download it into the library, Save saves it to Family's
// Saved (it plays from the internet), None shows no add control.
enum class OutsideAdd { Download, Save, None }

// Where an add on a song found online goes.
enum class OutsideRoute { AskDownload, ToggleSave, Refuse }

fun outsideRoute(add: OutsideAdd): OutsideRoute = when (add) {
    OutsideAdd.Download -> OutsideRoute.AskDownload
    OutsideAdd.Save -> OutsideRoute.ToggleSave
    OutsideAdd.None -> OutsideRoute.Refuse
}

// Whether the server may be asked to download a song found online for this
// account.
fun mayDownloadOutside(add: OutsideAdd): Boolean = add == OutsideAdd.Download

// Why an add that mayDownloadOutside refuses was not asked for, in the words
// a person reads. A family Save account under Stream only reads where its
// saves go.
fun refusalNote(mode: OutsideMusic, add: OutsideAdd): String = when (mode) {
    OutsideMusic.Off -> OUTSIDE_OFF_NOTE
    OutsideMusic.StreamOnly -> if (add == OutsideAdd.Save) STREAM_ONLY_SAVE_NOTE else STREAM_ONLY_NOTE
    OutsideMusic.StreamAndSave, OutsideMusic.Unreported -> FAMILY_SAVES_NOTE
}

// Library songs only as it holds: the person's choice, or a server with
// songs found online off.
fun effectiveLibraryOnly(choice: Boolean, mode: OutsideMusic): Boolean = choice || !mode.showsOutside

// Whether a song stays in the queue: a song found online leaves while the
// server has them off.
fun keepsInQueue(isFind: Boolean, mode: OutsideMusic): Boolean = !isFind || mode.showsOutside

// The words for songs found online that left the queue, null when none did.
fun queueModeNotice(left: Int): String? {
    if (left <= 0) return null
    return "Songs found online are off on this server, so ${if (left == 1) "1 song" else "$left songs"} left the queue."
}

// A queue after the server's mode: the songs kept, the songs found online
// that left, and the words.
data class QueueAfterMode<T>(val kept: List<T>, val left: List<T>) {
    val dropped: Int get() = left.size
    val notice: String? get() = queueModeNotice(left.size)
}

fun <T> queueAfterMode(items: List<T>, mode: OutsideMusic, isFind: (T) -> Boolean): QueueAfterMode<T> {
    val (kept, left) = items.partition { keepsInQueue(isFind(it), mode) }
    return QueueAfterMode(kept, left)
}

// Whether album adds show (a card's plus, an album page's Add, Add the
// missing songs): only for an account whose adds download.
fun albumAddShown(add: OutsideAdd): Boolean = add == OutsideAdd.Download

// Whether an import's Get missing songs switch and its "Get the N missing
// songs now" show.
fun importGetMissingShown(mode: OutsideMusic): Boolean = mode.savesOutside

// Whether an import's Go on and Try again show: they fetch songs.
fun importRetryShown(mode: OutsideMusic): Boolean = mode.savesOutside

// What stands where an import's fetching controls were, null while they
// show.
fun importMissingNote(mode: OutsideMusic): String? = when (mode) {
    OutsideMusic.StreamOnly -> IMPORT_NO_SAVE_NOTE
    OutsideMusic.Off -> OUTSIDE_OFF_NOTE
    OutsideMusic.StreamAndSave, OutsideMusic.Unreported -> null
}

// Settings' "Songs found online" group: whether Library songs only shows,
// and the line in it.
data class FoundOnlineGroup(val showsSwitch: Boolean, val note: String?)

fun librarySongsFoundOnlineGroup(mode: OutsideMusic): FoundOnlineGroup = when (mode) {
    OutsideMusic.Off -> FoundOnlineGroup(showsSwitch = false, note = OUTSIDE_OFF_NOTE)
    OutsideMusic.StreamOnly -> FoundOnlineGroup(showsSwitch = true, note = STREAM_ONLY_NOTE)
    OutsideMusic.StreamAndSave, OutsideMusic.Unreported -> FoundOnlineGroup(showsSwitch = true, note = null)
}

// What holds radio's Discovery at 0%: the server, or the person's Library
// songs only.
enum class DiscoveryLock { Server, Setting }

fun discoveryHelperCause(mode: OutsideMusic, choice: Boolean): DiscoveryLock? = when {
    !mode.showsOutside -> DiscoveryLock.Server
    choice -> DiscoveryLock.Setting
    else -> null
}

// The extensions to keep after reading them again: a read that lists none
// keeps the last ones.
fun <T : Collection<String>> keepExtensions(old: T, new: T): T = if (new.isEmpty()) old else new

// How long after one read of the server's extensions on coming back to the
// app the next may be sent.
const val RETURN_READ_GAP_MS = 60_000L

// When the server's extensions are read again on coming back to the app: at
// most once a minute, counted from the last read actually sent, so a check
// while the app is still signing in never holds back the next. Used from the
// main thread.
class ReturnReads(private val gapMs: Long = RETURN_READ_GAP_MS) {
    private var lastSent: Long? = null

    fun due(nowMs: Long): Boolean = lastSent?.let { nowMs - it >= gapMs } ?: true

    fun sent(nowMs: Long) {
        lastSent = nowMs
    }
}

// Whether a song found online may be written to the phone's or computer's
// saved songs and stream cache.
fun cachesFoundSongs(mode: OutsideMusic): Boolean = mode.savesOutside

// The kinds of fix Fix this song offers, from `all` in the order a screen
// lists them: every one while the server saves songs found online, else
// only the details, since every other fix fetches a copy.
fun songFixIssues(savesOutside: Boolean, all: List<FixIssue> = FixIssue.entries): List<FixIssue> =
    if (savesOutside) all else all.filter { it == FixIssue.Metadata }

// Family's Saved page with nothing on it.
fun familySavedEmptyLine(mode: OutsideMusic): String =
    if (mode.showsOutside) "Songs and albums found online that you save show here." else OUTSIDE_SAVED_HIDDEN

// Family's Requests with none yet.
fun familyRequestsEmptyLine(mode: OutsideMusic): String =
    if (mode.savesOutside) {
        "No requests yet. Ask for a copy of a song found online from its menu: $REQUEST_A_COPY."
    } else {
        refusalNote(mode, OutsideAdd.None)
    }

// The hint over songs found online in Search, in the words of what an add
// does for this account, or null when there is no add.
fun searchAddHint(add: OutsideAdd): String? = when (add) {
    OutsideAdd.Download -> "Tap + to add a song to your library."
    OutsideAdd.Save -> "Tap the heart to save a song."
    OutsideAdd.None -> null
}

// The empty Server downloads list under the server's mode: why nothing will
// come while it saves no song found online.
fun downloadsEmptyLine(mode: OutsideMusic): String =
    if (mode.savesOutside) DOWNLOADS_EMPTY else refusalNote(mode, OutsideAdd.None)

// Whether the Server downloads entry shows: on a server that keeps a log,
// while it saves songs found online or still lists past rows.
fun serverDownloadsShown(supported: Boolean, mode: OutsideMusic, hasRows: Boolean): Boolean =
    supported && (mode.savesOutside || hasRows)
