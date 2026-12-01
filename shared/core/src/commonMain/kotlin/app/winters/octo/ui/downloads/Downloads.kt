package app.winters.octo.ui.downloads

import app.winters.octo.subsonic.Acquisition
import app.winters.octo.subsonic.AcquisitionEvent
import app.winters.octo.subsonic.AcquisitionKind
import app.winters.octo.subsonic.AcquisitionStage
import app.winters.octo.subsonic.FoundCandidate
import app.winters.octo.subsonic.FoundSongs
import app.winters.octo.subsonic.LogKind
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.Upgrade
import app.winters.octo.subsonic.UpgradeStage
import app.winters.octo.ui.upgrade.waitingWords
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// The downloads drawer, as the phone and the desktop both show it: one row
// for each download the server is doing for this person, or did lately,
// and the words for its log and for Find songs. The apps run the calls and
// draw; what each answer means is worked out here, once.

// The drawer's title, and the name of its button.
const val DOWNLOADS = "Downloads"

// The power user's way back into a search: the button and its page title.
const val FIND_SONGS = "Find songs"

// A finished upgrade the server keeps for a week shows this long in the
// drawer, as a finished download does.
const val FINISHED_SHOWN_MS = 3 * 60 * 60_000L

// What a row is for. An album is a hearted album's own row.
enum class RowKind { Download, Upgrade, Pick, Album }

// Where a row has got to, as the drawer draws it.
enum class RowPhase {
    Waiting,
    Searching,
    Downloading,
    Checking,
    Adding,
    Done,
    Failed,
    ;

    val finished: Boolean get() = this == Done || this == Failed
}

// One row of the drawer.
data class DownloadRow(
    // The row's own key: a download's, or "upgrade:<id>" for a higher
    // quality copy that has not started downloading.
    val key: String,
    val title: String,
    val artist: String,
    val album: String?,
    // The picture to draw, by its id on the server.
    val coverArt: String?,
    val kind: RowKind,
    val phase: RowPhase,
    // How far, from 0 to 1, while it downloads and the server knows.
    val fraction: Float?,
    // The one line under the title: "Downloading from Soulseek, 42%".
    val status: String,
    // The copy being fetched, once chosen: "FLAC 16-bit 44.1 kHz".
    val quality: String?,
    val source: String?,
    val startedAt: String?,
    val updatedAt: String?,
    // The download whose log opens from this row, when there is one.
    val logKey: String?,
    // What Find songs looks for from this row: the library song once it is
    // there, otherwise the found song.
    val findId: String?,
    // The id the download was asked for with, when it is one.
    val askedId: String? = null,
    // Whether the server offers to keep this held download anyway, by
    // `logKey`, and on an album's row how many of its tracks are held.
    val keepAnyway: Boolean = false,
    val heldTracks: Int? = null,
    // Whether the server offers to remove this download, by `logKey`.
    val removable: Boolean = false,
) {
    val finished: Boolean get() = phase.finished
}

// The rows to show, running ones first and newest first within each:
// every download the server lists, and every higher quality copy asked
// for, joined to its download once it has one. Finished upgrades leave
// after FINISHED_SHOWN_MS, and rows in `hidden` (cleared here) not at all.
fun drawerRows(
    acquisitions: List<Acquisition>,
    upgrades: List<Upgrade>,
    now: Long = System.currentTimeMillis(),
    hidden: Set<String> = emptySet(),
): List<DownloadRow> {
    val byKey = upgrades.filter { it.acquisition != null }.associateBy { it.acquisition!! }
    val fromDownloads = acquisitions.map { rowOf(it, it.key?.let(byKey::get)) }
    val joined = fromDownloads.map { it.key }.toSet()
    val fromUpgrades = upgrades
        .groupBy { it.id }
        .mapNotNull { (_, entries) -> entries.firstOrNull { it.stage.pending } ?: entries.maxByOrNull { it.updatedAt.orEmpty() } }
        .filter { it.acquisition == null || it.acquisition !in joined }
        .map(::rowOf)
        .filter { !it.finished || ageMs(it.updatedAt, now)?.let { age -> age < FINISHED_SHOWN_MS } ?: false }
    return (fromDownloads + fromUpgrades)
        .filter { it.key !in hidden }
        .sortedWith(compareBy<DownloadRow> { it.finished }.thenByDescending { if (it.finished) it.updatedAt.orEmpty() else it.startedAt.orEmpty() })
}

// A download as a row. `upgrade` is the higher quality copy it fetches,
// whose verdict comes after the download's own end.
fun rowOf(acquisition: Acquisition, upgrade: Upgrade? = null): DownloadRow {
    val kind = when (acquisition.kind) {
        AcquisitionKind.UPGRADE -> RowKind.Upgrade
        AcquisitionKind.PICK -> RowKind.Pick
        AcquisitionKind.ALBUM -> RowKind.Album
        else -> if (upgrade != null) RowKind.Upgrade else RowKind.Download
    }
    var phase = phaseOf(acquisition.stage)
    var status = statusOf(acquisition)
    // The upgrade's own answer is the last word: in the library is not yet
    // "upgraded", and a download that failed may still have kept your copy.
    if (upgrade != null) {
        when (upgrade.stage) {
            UpgradeStage.Upgraded -> { phase = RowPhase.Done; status = upgrade.detail?.let(::sentence) ?: "Upgraded" }
            UpgradeStage.NotFound -> { phase = RowPhase.Failed; status = "No higher quality copy found" }
            UpgradeStage.Failed, UpgradeStage.Skipped -> { phase = RowPhase.Failed; status = upgrade.detail?.let(::sentence) ?: "Your copy is unchanged" }
            UpgradeStage.Rehearsed -> { phase = RowPhase.Done; status = "Only rehearsed; nothing changed" }
            // Downloaded, but still being judged before it takes the old one's place.
            else -> if (phase.finished) { phase = RowPhase.Checking; status = "Checking it before it replaces your copy" }
        }
    }
    val title = acquisition.title.ifBlank { upgrade?.title.orEmpty() }
    return DownloadRow(
        key = acquisition.key ?: "${acquisition.id}:${acquisition.startedAt.orEmpty()}",
        title = title.ifBlank { "A song" },
        artist = acquisition.artist.ifBlank { upgrade?.artist.orEmpty() },
        album = acquisition.album ?: upgrade?.album,
        coverArt = acquisition.coverArt ?: acquisition.libraryId ?: acquisition.id.takeIf(String::isNotBlank),
        kind = kind,
        phase = phase,
        fraction = if (phase == RowPhase.Downloading) acquisition.fraction else null,
        status = status,
        quality = acquisition.quality,
        source = acquisition.source,
        startedAt = acquisition.startedAt,
        updatedAt = maxOf(acquisition.updatedAt.orEmpty(), upgrade?.updatedAt.orEmpty()).ifEmpty { null },
        logKey = acquisition.key,
        findId = upgrade?.id ?: acquisition.libraryId ?: acquisition.id.takeIf(String::isNotBlank),
        askedId = acquisition.id.takeIf(String::isNotBlank),
        keepAnyway = acquisition.keepAnyway && acquisition.key != null,
        heldTracks = acquisition.heldTracks,
        removable = acquisition.removable && acquisition.key != null,
    )
}

// A higher quality copy that has no download of its own yet, or whose
// download is gone from the server's list.
fun rowOf(upgrade: Upgrade): DownloadRow {
    val (phase, status) = when (upgrade.stage) {
        UpgradeStage.Queued -> RowPhase.Waiting to "Waiting its turn"
        UpgradeStage.Waiting -> RowPhase.Waiting to waitingWords(upgrade)
        UpgradeStage.Working -> RowPhase.Searching to "Looking for a higher quality copy"
        UpgradeStage.Upgraded -> RowPhase.Done to (upgrade.detail?.let(::sentence) ?: "Upgraded")
        UpgradeStage.NotFound -> RowPhase.Failed to "No higher quality copy found"
        UpgradeStage.Rehearsed -> RowPhase.Done to "Only rehearsed; nothing changed"
        UpgradeStage.Skipped, UpgradeStage.Failed -> RowPhase.Failed to (upgrade.detail?.let(::sentence) ?: "Your copy is unchanged")
        UpgradeStage.Unknown -> RowPhase.Searching to "Looking for a higher quality copy"
    }
    return DownloadRow(
        key = "upgrade:${upgrade.id}",
        title = upgrade.title.ifBlank { "A song" },
        artist = upgrade.artist,
        album = upgrade.album,
        coverArt = upgrade.id,
        kind = if (upgrade.picked != null) RowKind.Pick else RowKind.Upgrade,
        phase = phase,
        fraction = upgrade.fraction.takeIf { phase == RowPhase.Searching },
        status = status,
        quality = null,
        source = null,
        startedAt = upgrade.updatedAt,
        updatedAt = upgrade.updatedAt,
        logKey = upgrade.acquisition,
        findId = upgrade.id,
    )
}

fun phaseOf(stage: AcquisitionStage): RowPhase = when (stage) {
    AcquisitionStage.Queued -> RowPhase.Waiting
    AcquisitionStage.Searching, AcquisitionStage.Unknown -> RowPhase.Searching
    AcquisitionStage.Downloading -> RowPhase.Downloading
    AcquisitionStage.Verifying -> RowPhase.Checking
    AcquisitionStage.Importing -> RowPhase.Adding
    AcquisitionStage.Done -> RowPhase.Done
    AcquisitionStage.Failed -> RowPhase.Failed
}

// The line under a download's title.
fun statusOf(acquisition: Acquisition): String = when (acquisition.stage) {
    AcquisitionStage.Queued -> acquisition.ahead?.takeIf { it > 0 }?.let { "Waiting, $it ahead" } ?: "Waiting its turn"
    AcquisitionStage.Searching, AcquisitionStage.Unknown ->
        acquisition.note?.let(::sentence) ?: acquisition.source?.let { "Looking on $it" } ?: "Looking for a copy"
    AcquisitionStage.Downloading -> buildString {
        append("Downloading")
        acquisition.source?.takeIf(String::isNotBlank)?.let { append(" from $it") }
        acquisition.fraction?.let { append(", ${(it * 100).toInt()}%") }
    }
    AcquisitionStage.Verifying -> "Checking the file"
    AcquisitionStage.Importing -> "Adding to your library"
    AcquisitionStage.Done -> "In your library"
    AcquisitionStage.Failed -> acquisition.error?.let(::sentence) ?: "Could not get it"
}

// A held download's own way out, as a quiet button under its row's words
// and in its log's header: keeps the version the person heard, or an
// album's held tracks, though Octo could not prove them. An album holding
// two tracks or more says "these".
const val KEEP_ANYWAY = "Keep anyway"
const val KEEP_THESE_ANYWAY = "Keep these anyway"

// What a row's Keep anyway says when the server could not be asked.
const val KEEP_ANYWAY_UNREACHABLE = "Could not reach the server"

// The words on a Keep anyway button for a download holding `heldTracks`
// tracks: none for a song.
fun keepAnywayWords(heldTracks: Int?): String = if ((heldTracks ?: 0) >= 2) KEEP_THESE_ANYWAY else KEEP_ANYWAY

// The words on a row's Keep anyway button, or null when the row offers none.
fun keepAnywayLabel(row: DownloadRow): String? = if (row.keepAnyway && row.logKey != null) keepAnywayWords(row.heldTracks) else null

// What a row's Keep anyway says when the call failed: the server's own words
// when it gave a reason, otherwise that it could not be asked.
fun keepAnywayError(e: SubsonicException): String = when (e) {
    is SubsonicException.Unreachable, is SubsonicException.NotSubsonic -> KEEP_ANYWAY_UNREACHABLE
    else -> e.message?.let(::sentence) ?: KEEP_ANYWAY_UNREACHABLE
}

// A download's Remove, as a quiet button beside Keep anyway under its row's
// words and in its log's header, offered only on a row the server flags
// `removable`. It asks first, in the words of removeWords, then takes the
// person's own download off the server's list.
const val REMOVE = "Remove"
const val REMOVE_CANCEL = "Cancel"
const val REMOVE_TITLE = "Remove this download?"
const val REMOVE_TRACKS_TITLE = "Remove the tracks still waiting?"

// What a row's Remove says when the server could not be asked.
const val REMOVE_UNREACHABLE = "Could not reach the server"

// Words with their last two joined by a no-break space, so a wrap never
// leaves the last word alone on its line.
fun keptTogether(words: String): String {
    val at = words.lastIndexOf(' ')
    return if (at <= 0) words else words.substring(0, at) + ' ' + words.substring(at + 1)
}

// The question before a download is removed: its title and what it does.
data class RemoveWords(val title: String, val body: String)

// The words on a row's Remove button, or null when the row offers none.
fun removeLabel(row: DownloadRow): String? = if (row.removable && row.logKey != null) REMOVE else null

// The question for a row, by its kind: an album holding tracks says how many
// are deleted (songs already in the library stay), an album's row with none
// held and a song's say what Octo stops getting.
fun removeWords(row: DownloadRow): RemoveWords {
    val tracks = row.heldTracks ?: 0
    val album = row.album?.takeIf(String::isNotBlank) ?: row.title
    return when {
        tracks == 1 -> RemoveWords(REMOVE_TRACKS_TITLE, "The track of $album that waits is deleted; songs already in your library stay.")
        tracks > 1 -> RemoveWords(REMOVE_TRACKS_TITLE, "The $tracks tracks of $album that wait are deleted; songs already in your library stay.")
        row.kind == RowKind.Album -> RemoveWords(REMOVE_TITLE, "Octo stops getting $album for you.")
        else -> RemoveWords(REMOVE_TITLE, "Octo stops getting ${row.title} for you.")
    }
}

// What a row's Remove says when the call failed: the server's own words
// when it gave a reason, otherwise that it could not be asked.
fun removeError(e: SubsonicException): String = when (e) {
    is SubsonicException.Unreachable, is SubsonicException.NotSubsonic -> REMOVE_UNREACHABLE
    else -> e.message?.let(::sentence) ?: REMOVE_UNREACHABLE
}

// Whether the server said there is nothing to remove (code 70): the
// download is gone already, which is what was asked.
fun removeGone(e: SubsonicException): Boolean = e is SubsonicException.NotFound

// Whether Remove on `row` leaves the open log, which is `open`'s key: the
// log of the row removed goes back to the list.
fun removeLeavesLog(open: String?, row: DownloadRow): Boolean = open != null && open == row.key

// The album ids the phones may hold a removed album row's finds under: the
// row's own id (the server's bare tracker id) and the outside id the apps
// store (`ext-<provider>-album-<id>`, the provider being the row key's part
// before the colon). None for a song's row.
fun removedAlbumIds(row: DownloadRow): List<String> {
    if (row.kind != RowKind.Album) return emptyList()
    val id = row.askedId ?: return emptyList()
    return listOf(id, "ext-${row.key.substringBefore(':')}-album-$id")
}

// Whether a held download waits for the person rather than for Octo or a
// service it asked: it offers Keep anyway, it is an album holding tracks
// until they are played or kept, or its line asks for a play. Nothing runs
// until the person acts, so it is drawn still, with no spinner.
fun waitsForYou(row: DownloadRow): Boolean =
    row.phase == RowPhase.Searching &&
        (row.keepAnyway || (row.heldTracks ?: 0) > 0 || ASKS_THE_PERSON.any { row.status.endsWith(it) })

// How the server's lines that ask the person to play or keep end.
private val ASKS_THE_PERSON = listOf("so Octo can keep the version you hear", "or keep them anyway", "or keep it anyway")

// The song Find songs looks for from a download's log, or null: an album's
// row is no one song. A server older than the album kind marks an album's
// row only while it holds tracks.
fun logFindId(row: DownloadRow): String? = row.findId.takeIf { row.kind != RowKind.Album && row.heldTracks == null }

// "What it is for", as a small word beside the title, or null for a plain
// download.
fun kindLabel(kind: RowKind): String? = when (kind) {
    RowKind.Download, RowKind.Album -> null
    RowKind.Upgrade -> "Higher quality"
    RowKind.Pick -> "Picked"
}

// How many rows Octo is working on: open, and not waiting for the person.
fun onTheWayCount(rows: List<DownloadRow>): Int = rows.count { !it.finished && !waitsForYou(it) }

// How many rows wait for the person (waitsForYou).
fun waitingCount(rows: List<DownloadRow>): Int = rows.count(::waitsForYou)

// "1 waits for you", "2 wait for you".
fun waitsForYouWords(count: Int): String = if (count == 1) "1 waits for you" else "$count wait for you"

// What the drawer's way in says beside its name: "2 on the way, 1 waits
// for you", or null when neither.
fun drawerState(rows: List<DownloadRow>): String? = listOfNotNull(
    onTheWayCount(rows).takeIf { it > 0 }?.let { "$it on the way" },
    waitingCount(rows).takeIf { it > 0 }?.let(::waitsForYouWords),
).joinToString(", ").ifEmpty { null }

// The line over the list: "2 on the way, 1 waits for you, 5 finished".
fun drawerSummary(rows: List<DownloadRow>): String = listOfNotNull(
    drawerState(rows),
    rows.count { it.finished }.takeIf { it > 0 }?.let { "$it finished" },
).joinToString(", ")

// What the drawer's way in draws beside its name: a ring while a row is on
// its way, the accent dot that says something needs you when only rows
// waiting for the person are left, or nothing.
enum class DrawerMark { None, Ring, Waits }

fun drawerMark(rows: List<DownloadRow>): DrawerMark = when {
    onTheWayCount(rows) > 0 -> DrawerMark.Ring
    waitingCount(rows) > 0 -> DrawerMark.Waits
    else -> DrawerMark.None
}

// What the drawer says with nothing in it.
const val DOWNLOADS_EMPTY = "Nothing downloading. Songs you add show here, with every step on the way."

// What Find songs says about picking, for a song in the library and one
// that is not. A server that asks first about a copy that is not better
// says the second line; an older one only takes a better copy.
const val FIND_REPLACES = "Only a better copy can take your copy's place, and yours stays until the new one passes every check."
const val FIND_REPLACES_ASKS = "Picking a copy asks you before it replaces yours. Yours stays until the new one passes every check."

fun findReplaces(asksFirst: Boolean): String = if (asksFirst) FIND_REPLACES_ASKS else FIND_REPLACES
const val FIND_DOWNLOADS = "Pick a copy to download that one. It goes through the same checks as any download."

// Why no copy can be picked yet: the list still grows while sources answer.
const val FIND_PICK_WAIT = "You can pick a copy once the search is done."

// A pick from a list that a new search has since replaced.
const val FIND_LIST_CHANGED = "The list changed. Pick a copy from it again."

// Whether a copy on the list can be picked: once the search is done, and
// only a copy the server named.
fun canPick(found: FoundSongs?, copy: FoundCandidate): Boolean =
    found != null && !found.searching && (copy.id != null || copy.index != null)

// A copy's key on the list: its id, or its place on a server older than ids.
fun copyKey(copy: FoundCandidate): String = copy.id?.let { "id:$it" } ?: copy.index?.let { "at:$it" } ?: "copy:${copy.hashCode()}"

// The library's copy of a song, in words: "Your copy: MP3 220 kbps, 7.0 MB".
fun ownedCopyText(quality: String?, size: Long?, locale: Locale = Locale.getDefault()): String? {
    val what = listOfNotNull(quality?.takeIf(String::isNotBlank), size?.takeIf { it > 0 }?.let { bytesText(it, locale) })
    return if (what.isEmpty()) null else "Your copy: ${what.joinToString(", ")}"
}

// How many rows are still open, on their way or waiting for the person:
// the list is asked for more often while any is.
fun runningCount(rows: List<DownloadRow>): Int = rows.count { !it.finished }

// The overall progress the drawer's button shows: the mean of the rows
// downloading, or null when none says how far it is.
fun overallFraction(rows: List<DownloadRow>): Float? =
    rows.mapNotNull { it.fraction.takeIf { _ -> !it.finished } }.takeIf { it.isNotEmpty() }?.average()?.toFloat()

// ---------------------------------------------------------------------------
// The pill
// ---------------------------------------------------------------------------

// The row on its way the pill speaks for: the one furthest along, and of
// those the one that started first, so the pill does not hop between two
// songs at the same step. A row waiting for the person is not on its way.
fun pillLead(rows: List<DownloadRow>): DownloadRow? =
    rows.filter { !it.finished && !waitsForYou(it) }
        .sortedWith(compareByDescending<DownloadRow> { it.phase.ordinal }.thenBy { it.startedAt.orEmpty() })
        .firstOrNull()

// The step a row is on, in a word or two: "Downloading 42%", "Checking".
fun stepWords(row: DownloadRow): String = when (row.phase) {
    RowPhase.Waiting -> "Waiting"
    RowPhase.Searching -> "Searching"
    RowPhase.Downloading -> row.fraction?.let { "Downloading ${(it.coerceIn(0f, 1f) * 100).toInt()}%" } ?: "Downloading"
    RowPhase.Checking -> "Checking"
    RowPhase.Adding -> "Adding"
    RowPhase.Done -> "Done"
    RowPhase.Failed -> "Failed"
}

// A song asked for from this device that has not reached the library: the
// id it was asked for with on the server, when it was asked for, and
// whether it was asked for with its whole album.
data class AskedSong(val serverId: String, val askedAt: Long, val album: Boolean = false)

// The longest a song asked for here is taken as on its way while no list
// asked for after it has come back, as when the server cannot be reached.
const val ASKED_UNLISTED_MS = 2 * 60_000L

// The longest a song asked for with its album is taken as on its way while
// no list shows it: the server lists an album's songs only once it starts
// on the album, which can wait behind other downloads.
const val ASKED_ALBUM_UNLISTED_MS = 30 * 60_000L

// Whether a song asked for that the server's lists do not show is still
// taken as on its way. The server lists a song's download before it
// answers the ask, so the first list asked for after the ask settles it:
// not on that list, it is not on its way (refused, forgotten, or ended and
// cleared). Until such a list comes back it is, for ASKED_UNLISTED_MS at
// most. A song asked for with its album waits for the album instead, for
// ASKED_ALBUM_UNLISTED_MS at most. `listedSince` is when the newest list
// that came back was asked for, or null before any did.
fun stillAsked(ask: AskedSong, listedSince: Long?, now: Long): Boolean {
    val age = now - ask.askedAt
    return if (ask.album) age in 0 until ASKED_ALBUM_UNLISTED_MS
    else age in 0 until ASKED_UNLISTED_MS && (listedSince == null || listedSince < ask.askedAt)
}

// How long until stillAsked turns false for `ask` by the clock alone, or
// null when it already is.
fun stillAskedForMs(ask: AskedSong, listedSince: Long?, now: Long): Long? =
    if (!stillAsked(ask, listedSince, now)) null
    else ask.askedAt + (if (ask.album) ASKED_ALBUM_UNLISTED_MS else ASKED_UNLISTED_MS) - now

// How many songs the pill counts: the drawer's rows on their way, and
// songs asked for here that no list shows but that are still taken as on
// their way (stillAsked).
fun pillCount(rows: List<DownloadRow>, asked: List<AskedSong>, listedSince: Long?, now: Long): Int =
    onTheWayCount(rows) + unlisted(rows, asked, listedSince, now).size

// How long until pillCount may change with no new list or ask: when the
// first ask it counts runs out, or null when it counts none.
fun pillRecheckMs(rows: List<DownloadRow>, asked: List<AskedSong>, listedSince: Long?, now: Long): Long? =
    unlisted(rows, asked, listedSince, now).mapNotNull { stillAskedForMs(it, listedSince, now) }.minOrNull()

// The asks pillCount counts beside the rows: not on a running row, and
// still taken as on their way.
private fun unlisted(rows: List<DownloadRow>, asked: List<AskedSong>, listedSince: Long?, now: Long): List<AskedSong> {
    val running = rows.filter { !it.finished }.flatMapTo(HashSet()) { listOfNotNull(it.askedId, it.findId) }
    return asked.filter { ask -> ask.serverId !in running && stillAsked(ask, listedSince, now) }
}

// What the pill says aloud: "Downloading 42%, Da Funk. 2 more on the way".
fun pillSpoken(rows: List<DownloadRow>): String {
    val lead = pillLead(rows) ?: return ""
    val more = onTheWayCount(rows) - 1
    return "${stepWords(lead)}, ${lead.title}" + if (more > 0) ". $more more on the way" else ""
}

// ---------------------------------------------------------------------------
// The steps
// ---------------------------------------------------------------------------

// The steps every download walks, as the log's head draws them.
enum class DownloadStep(val label: String) {
    Find("Find"),
    Download("Download"),
    Check("Check"),
    Add("Add"),
}

// Where a row is on those steps: the step it is on, or DownloadStep.entries.size
// once it is in. A failed row stops on the step its log last reached, and a
// searching one waits on it: a held download's file was already fetched and
// checked, while a search begun again is back on Find.
fun stepOf(row: DownloadRow, events: List<AcquisitionEvent> = emptyList()): Int = when (row.phase) {
    RowPhase.Waiting -> DownloadStep.Find.ordinal
    RowPhase.Searching -> lastStep(events) ?: DownloadStep.Find.ordinal
    RowPhase.Downloading -> DownloadStep.Download.ordinal
    RowPhase.Checking -> DownloadStep.Check.ordinal
    RowPhase.Adding -> DownloadStep.Add.ordinal
    RowPhase.Done -> DownloadStep.entries.size
    RowPhase.Failed -> lastStep(events) ?: DownloadStep.Find.ordinal
}

// The step of a log's last line that says which step it reached, or null.
private fun lastStep(events: List<AcquisitionEvent>): Int? =
    events.lastOrNull { markOf(it.logKind) !in AFTERWORDS }?.let { stepOfMark(markOf(it.logKind)) }

// The step a log line belongs to.
fun stepOfMark(mark: LogMark): Int = when (mark) {
    LogMark.Queued, LogMark.Search, LogMark.Found, LogMark.Note -> DownloadStep.Find.ordinal
    LogMark.Try, LogMark.Transfer -> DownloadStep.Download.ordinal
    LogMark.Check -> DownloadStep.Check.ordinal
    LogMark.Tags, LogMark.Cover, LogMark.Lyrics, LogMark.Library -> DownloadStep.Add.ordinal
    LogMark.Done -> DownloadStep.entries.size
    LogMark.Failed -> DownloadStep.Find.ordinal
}

// Lines that say how it ended, not which step it reached.
private val AFTERWORDS = setOf(LogMark.Failed, LogMark.Note, LogMark.Done)

// ---------------------------------------------------------------------------
// The log
// ---------------------------------------------------------------------------

// What a line of the log is drawn with. The apps pick an icon for each.
enum class LogMark { Queued, Search, Found, Try, Transfer, Check, Tags, Cover, Lyrics, Library, Done, Failed, Note }

fun markOf(kind: LogKind): LogMark = when (kind) {
    LogKind.Queued -> LogMark.Queued
    LogKind.Search -> LogMark.Search
    LogKind.Found -> LogMark.Found
    LogKind.Try -> LogMark.Try
    LogKind.Transfer -> LogMark.Transfer
    LogKind.Check -> LogMark.Check
    LogKind.Tags -> LogMark.Tags
    LogKind.Cover -> LogMark.Cover
    LogKind.Lyrics -> LogMark.Lyrics
    LogKind.Library -> LogMark.Library
    LogKind.Done -> LogMark.Done
    LogKind.Failed -> LogMark.Failed
    LogKind.Note, LogKind.Unknown -> LogMark.Note
}

// The clock time of a line, "18:04:31", in this computer's time zone.
fun logTime(at: String?, zone: ZoneId = ZoneId.systemDefault()): String =
    at?.let { runCatching { Instant.parse(it) }.getOrNull() }
        ?.let { DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(zone).format(it) }
        .orEmpty()

// The facts of a copy, in the order a person weighs them: its quality, its
// size and length, then where it comes from and how soon.
fun candidateFacts(copy: FoundCandidate, locale: Locale = Locale.getDefault()): List<String> = buildList {
    (copy.quality ?: copy.format?.uppercase(Locale.ROOT))?.takeIf(String::isNotBlank)?.let(::add)
    copy.size?.takeIf { it > 0 }?.let { add(bytesText(it, locale)) }
    copy.length?.takeIf { it > 0 }?.let { add(clockText(it)) }
    copy.source.takeIf(String::isNotBlank)?.let(::add)
    copy.peer?.takeIf(String::isNotBlank)?.let(::add)
    val queue = copy.queueLength
    when {
        copy.freeSlot == true -> add("Free to send now")
        queue != null && queue > 0 -> add("$queue in queue")
    }
    copy.speed?.takeIf { it > 0 }?.let { add(speedText(it, locale)) }
}

// A copy's kind in one short word for its badge: "FLAC", "MP3", or null.
fun copyBadge(copy: FoundCandidate): String? =
    (copy.format?.trim()?.trimStart('.') ?: copy.quality?.substringBefore(' '))
        ?.takeIf(String::isNotBlank)?.uppercase(Locale.ROOT)

// A copy's facts beside its badge: the quality's remainder ("16-bit
// 44.1 kHz") in place of the whole quality, then the rest as candidateFacts.
fun badgeFacts(copy: FoundCandidate, locale: Locale = Locale.getDefault()): List<String> {
    val facts = candidateFacts(copy, locale)
    val badge = copyBadge(copy) ?: return facts
    val first = facts.firstOrNull() ?: return facts
    if (!first.uppercase(Locale.ROOT).startsWith(badge)) return facts
    val rest = first.substring(badge.length).trim()
    return (if (rest.isEmpty()) emptyList() else listOf(rest)) + facts.drop(1)
}

// "1st choice" beside the copy Octo would try first, "2nd choice" and on.
fun rankWords(rank: Int): String {
    val suffix = if (rank % 100 in 11..13) "th" else when (rank % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
    return "$rank$suffix choice"
}

// How many copies a log line shows before "Show all".
const val LOG_COPIES_SHOWN = 3

// The line a copy is known by: its title, or its file's name.
fun candidateTitle(copy: FoundCandidate): String =
    copy.title?.takeIf(String::isNotBlank) ?: copy.file?.takeIf(String::isNotBlank) ?: copy.source

// "Octo's first choice", or the server's reason for passing it over.
fun candidateVerdict(copy: FoundCandidate): String? = when {
    copy.rank == 1 -> "Octo's first choice"
    copy.rank != null -> "Octo's choice ${copy.rank}"
    else -> copy.note?.let(::sentence)
}

// Whether a copy is lossless, by its kind.
fun isLosslessCopy(copy: FoundCandidate): Boolean =
    copy.format?.trim()?.trimStart('.')?.lowercase(Locale.ROOT)?.substringBefore(' ')?.substringBefore('-') in LOSSLESS

private val LOSSLESS = setOf("flac", "wav", "alac", "ape", "aiff", "aif", "wv")

// Kilobytes under a megabyte, megabytes above.
fun bytesText(bytes: Long, locale: Locale = Locale.getDefault()): String = when {
    bytes < 1_048_576 -> "%.0f KB".format(locale, bytes / 1024.0)
    bytes < 1_073_741_824 -> "%.1f MB".format(locale, bytes / 1_048_576.0)
    else -> "%.2f GB".format(locale, bytes / 1_073_741_824.0)
}

// "3:07".
fun clockText(seconds: Int): String = "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)

// Bytes a second as "1.4 MB/s" or "340 KB/s".
fun speedText(bytesPerSecond: Int, locale: Locale = Locale.getDefault()): String =
    if (bytesPerSecond >= 1_048_576) "%.1f MB/s".format(locale, bytesPerSecond / 1_048_576.0)
    else "%d KB/s".format(locale, maxOf(1, bytesPerSecond / 1024))

// How long ago an ISO time was, or null when it cannot be read.
internal fun ageMs(at: String?, now: Long): Long? =
    at?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }?.let { now - it }

// The server's words as one line: trimmed, without a closing full stop.
internal fun sentence(text: String): String? = text.trim().trimEnd('.').trim().ifEmpty { null }
