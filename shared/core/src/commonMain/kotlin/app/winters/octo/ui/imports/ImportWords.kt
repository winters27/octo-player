package app.winters.octo.ui.imports

import app.winters.octo.connection.shown
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.i18n.formatGroupedNumber
import app.winters.octo.subsonic.ImportListSummary
import app.winters.octo.subsonic.ImportOverview
import app.winters.octo.subsonic.ImportSource
import app.winters.octo.subsonic.ImportTrack
import app.winters.octo.subsonic.ImportTrackState
import app.winters.octo.subsonic.TrickleState
import app.winters.octo.subsonic.TrickleStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Imports as the phone and the desktop both show them: the words for each
// state and what a list's line says, read from the catalog (imports.*) when
// they are shown. The server does the reading, matching and fetching; the
// apps draw what it says and pass on what was tapped.

// How often to ask how things are going while songs are on their way, and
// otherwise while the view is open.
const val IMPORTS_BUSY_POLL_MS = 3_000L
const val IMPORTS_IDLE_POLL_MS = 20_000L

// Whether anything is moving on the server, so the view asks again soon.
fun ImportOverview.moving(): Boolean = trickle.queued > 0 || trickle.downloading > 0

val KEEP_AS_PLAYLIST: String get() = OctoStrings.t("imports.keep_as_playlist")
val KEEP_COPIES_SWITCH: String get() = OctoStrings.t("imports.switch.keep")
val PLAY_FROM_WEB_SWITCH: String get() = OctoStrings.t("imports.switch.stream")

fun grouped(count: Int): String = formatGroupedNumber(count.toLong(), OctoStrings.currentLocale)

// One song's state, by whether its list plays from the web.
fun ImportTrackState.label(streaming: Boolean): String = if (streaming) {
    when (this) {
        ImportTrackState.Have -> OctoStrings.t("imports.state.have.streaming")
        ImportTrackState.Missing -> OctoStrings.t("imports.state.missing.streaming")
        ImportTrackState.Queued -> OctoStrings.t("imports.state.queued.streaming")
        ImportTrackState.Downloading -> OctoStrings.t("imports.state.downloading.streaming")
        ImportTrackState.Done -> OctoStrings.t("imports.state.done.streaming")
        ImportTrackState.NotFound -> OctoStrings.t("imports.state.not_found.streaming")
        ImportTrackState.Skipped -> OctoStrings.t("imports.state.skipped.streaming")
        ImportTrackState.Unknown -> OctoStrings.t("imports.state.unknown")
    }
} else {
    when (this) {
        ImportTrackState.Have -> OctoStrings.t("imports.state.have.not_streaming")
        ImportTrackState.Missing -> OctoStrings.t("imports.state.missing.not_streaming")
        ImportTrackState.Queued -> OctoStrings.t("imports.state.queued.not_streaming")
        ImportTrackState.Downloading -> OctoStrings.t("imports.state.downloading.not_streaming")
        ImportTrackState.Done -> OctoStrings.t("imports.state.done.not_streaming")
        ImportTrackState.NotFound -> OctoStrings.t("imports.state.not_found.not_streaming")
        ImportTrackState.Skipped -> OctoStrings.t("imports.state.skipped.not_streaming")
        ImportTrackState.Unknown -> OctoStrings.t("imports.state.unknown")
    }
}

// Where a list came from, who made it when someone else did, and that a
// list from a Spotify account sign-in no longer updates.
fun ImportListSummary.originLine(): String = listOfNotNull(
    when (origin) {
        ImportSource.SpotifyLiked, ImportSource.SpotifyPlaylist -> OctoStrings.t("imports.origin_spotify")
        ImportSource.Link -> OctoStrings.t("imports.origin_link")
        ImportSource.File -> OctoStrings.t("imports.origin_file")
        ImportSource.Unknown -> null
    },
    by?.let { OctoStrings.t("imports.origin_by", "owner" to it) },
    if (origin.fromSignIn) OctoStrings.t("imports.origin_not_updating") else null,
).joinToString(OctoStrings.t("imports.count.separator"))

// What a list has, in the words of fixtures/import-words.json: all of it
// here; or, for a list that plays from the web, what is here and what plays
// from the web; or what is here of all of it and what is not here yet; then
// what is being kept, and, for a list that does not play from the web, what
// had no copy. `cleanOnly` reads every list as one that does not play from
// the web, since songs from the web never play on such an account.
fun ImportListSummary.countsLine(cleanOnly: Boolean = false): String {
    val streams = streamWithoutDownloading && !cleanOnly
    val onServer = have + done
    val web = missing + notFound
    val keeping = queued + downloading
    if (total > 0 && onServer >= total) return OctoStrings.t("imports.count.all", "total" to grouped(total))
    val parts = if (streams) {
        listOfNotNull(
            OctoStrings.t("imports.count.streaming", "onServer" to grouped(onServer)),
            if (web > 0) OctoStrings.t("imports.count.web", "web" to grouped(web)) else null,
        )
    } else {
        listOfNotNull(
            OctoStrings.t("imports.count.not_streaming", "onServer" to grouped(onServer), "total" to grouped(total)),
            if (missing > 0) OctoStrings.t("imports.count.not_here", "notHere" to grouped(missing)) else null,
        )
    } + listOfNotNull(
        if (keeping > 0) OctoStrings.t("imports.count.keeping", "keeping" to grouped(keeping)) else null,
        if (!streams && notFound > 0) OctoStrings.t("imports.count.no_copy", "notFound" to grouped(notFound)) else null,
    )
    return parts.joinToString(OctoStrings.t("imports.count.separator"))
}

// Removing a list is asked first: the question, and what goes and what
// stays. The server keeps the songs it fetched and the playlist it made.
val REMOVE_LIST: String get() = OctoStrings.t("imports.remove_title")

fun ImportListSummary.removeLine(): String = when {
    getMissing && playlistId != null -> OctoStrings.t("imports.remove_line_keeping_playlist", "list" to name)
    getMissing -> OctoStrings.t("imports.remove_line_keeping", "list" to name)
    playlistId != null -> OctoStrings.t("imports.remove_line_playlist", "list" to name)
    else -> OctoStrings.t("imports.remove_line", "list" to name)
}

// What the trickle is doing, as a heading. A state this app does not know yet
// reads as the server's own words, or as work while songs wait, never as
// nothing to fetch.
fun TrickleStatus.title(): String = when (stage) {
    TrickleState.Idle -> OctoStrings.t("imports.trickle.idle")
    TrickleState.Unknown -> shown(label) {
        if (queued > 0 || downloading > 0) OctoStrings.t("imports.trickle.working") else OctoStrings.t("imports.trickle.idle")
    }
    TrickleState.Running -> if (downloading > 0) OctoStrings.t("imports.trickle.fetching") else OctoStrings.t("imports.trickle.next_turn")
    TrickleState.Paused -> OctoStrings.t("imports.trickle.paused")
    TrickleState.Off -> OctoStrings.t("imports.trickle.off")
    TrickleState.Yielding -> OctoStrings.t("imports.trickle.yielding")
    TrickleState.WaitingForSoulseek -> OctoStrings.t("imports.trickle.soulseek")
    TrickleState.WaitingForMusicDatabase -> OctoStrings.t("imports.trickle.musicbrainz")
    TrickleState.WaitingForMornyeCheck -> OctoStrings.t("imports.trickle.mornye_check")
    TrickleState.WaitingForMornye -> OctoStrings.t("imports.trickle.mornye")
    TrickleState.WaitingForMusicFolder -> OctoStrings.t("imports.trickle.music_folder")
    TrickleState.SavesOff -> OctoStrings.t("imports.trickle.saves_off")
}

// The trickle's line under it: why it waits (when it does), the pace, when the next song starts, and the counts, each count held to its word and the counts kept together as one group.
fun TrickleStatus.line(zone: ZoneId = ZoneId.systemDefault()): String {
    val parts = ArrayList<String>()
    when (stage) {
        TrickleState.Yielding -> parts += OctoStrings.t("imports.trickle.yielding_line")
        TrickleState.WaitingForSoulseek -> parts += OctoStrings.t("imports.trickle.soulseek_line")
        TrickleState.WaitingForMornyeCheck -> parts += OctoStrings.t("imports.trickle.mornye_check_line")
        TrickleState.WaitingForMornye -> parts += OctoStrings.t("imports.trickle.mornye_line")
        TrickleState.WaitingForMusicDatabase -> parts += OctoStrings.t("imports.trickle.musicbrainz_line")
        TrickleState.WaitingForMusicFolder -> parts += OctoStrings.t("imports.trickle.music_folder_line")
        else -> Unit
    }
    if (stage == TrickleState.Off) parts += OctoStrings.t("imports.trickle.off_line")
    else parts += OctoStrings.pGrouped("imports.trickle.pace", perHour)
    if (stage == TrickleState.Running && downloading == 0) nextUtc?.let { parts += OctoStrings.t("imports.trickle.next_at", "time" to time(it, zone)) }
    val tally = listOfNotNull(
        if (queued > 0) OctoStrings.t("imports.tally.waiting", "count" to grouped(queued)) else null,
        if (downloading > 0) OctoStrings.t("imports.tally.fetching", "count" to grouped(downloading)) else null,
        if (done > 0) OctoStrings.t("imports.tally.fetched", "count" to grouped(done)) else null,
        if (notFound > 0) OctoStrings.t("imports.tally.not_found", "count" to grouped(notFound)) else null,
        if (skipped > 0) OctoStrings.t("imports.tally.skipped", "count" to grouped(skipped)) else null,
    ).joinToString(OctoStrings.t("imports.tally.separator"))
    if (tally.isNotEmpty()) parts += "$tally."
    return parts.joinToString(" ")
}

// The next songs as shown: while every one waits for MusicBrainz the heading says so once, so
// their rows leave out the same words.
fun TrickleStatus.shownNext(): List<ImportTrack> =
    if (stage == TrickleState.WaitingForMusicDatabase) next.map { it.copy(detail = null) } else next

private fun time(utc: String, zone: ZoneId): String = runCatching {
    DateTimeFormatter.ofPattern("HH:mm").format(Instant.parse(utc).atZone(zone))
}.getOrDefault(utc)
