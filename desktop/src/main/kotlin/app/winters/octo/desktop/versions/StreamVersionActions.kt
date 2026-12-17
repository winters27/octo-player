package app.winters.octo.desktop.versions

import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.songfix.currentServerSongId
import app.winters.octo.desktop.system.isOpenedFile
import app.winters.octo.playback.isRadio
import app.winters.octo.subsonic.STREAM_VERSIONS_EXTENSION
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.StreamVersions
import app.winters.octo.versions.FeedPlan

// Whether "Try another version" opens for a song: one found online that
// streams from the server (`landed` names no library copy fetched since),
// on a server that lets this person pick versions (`listed`). Never a
// station or a file opened from this computer.
fun streamVersionsOffered(listed: Boolean, song: Song?, landed: String?): Boolean =
    listed && song != null && song.isExternal && !isRadio(song.id) && !isOpenedFile(song.id) && landed == null

// Whether the server in use lets this person pick versions (it lists
// octoStreamVersions only for those who may).
val AppState.listsStreamVersions: Boolean
    get() = connection?.supports(STREAM_VERSIONS_EXTENSION) == true

// The same, for a queue entry here.
fun AppState.offersStreamVersions(entry: QueueEntry?): Boolean {
    val song = entry?.song
    return streamVersionsOffered(listsStreamVersions, song, song?.let { fetches?.landedId(it.id) })
}

// A pick (or Octo's pick back) was taken: what this computer kept of the
// song's old file goes for every id the song has, the entry starts over
// from its start when it still plays, and the list of changes is read for
// the rest.
fun AppState.streamVersionTaken(entry: QueueEntry, answer: StreamVersions) {
    streamVersionTakenForSong(entry.song.id, entry.key, answer)
}

fun AppState.streamVersionTakenForSong(songId: String, entryKey: Long?, answer: StreamVersions) {
    val ids = answer.ids.toSet() + songId
    versions.noteHandled(ids)
    filesChanged(ids)
    val playing = player.state.value.current
    val matches = playing != null && (
        (entryKey != null && playing.key == entryKey) ||
            playing.song.id in ids
    )
    if (matches) player.reloadCurrent(preservePosition = false)
    versions.refreshSoon()
}

fun AppState.streamVersionsDropped(plan: FeedPlan) {
    if (plan.dropAll) {
        versions.filterUnhandled(plan.dropIds)
        filesChanged(null)
        offline.poke()
        return
    }
    val unhandled = versions.filterUnhandled(plan.dropIds)
    if (unhandled.isNotEmpty()) {
        val currentServerId = currentServerSongId()
        val rawCurrentId = player.state.value.current?.song?.id
        var reloadedCurrent = false
        for (id in unhandled) {
            val shouldReload = !reloadedCurrent && (currentServerId == id || rawCurrentId == id)
            if (shouldReload) reloadedCurrent = true
            offline.invalidateAndRefetch(id) {
                filesChanged(setOf(id))
                if (shouldReload) player.reloadCurrent(preservePosition = true)
            }
        }
    }
}

fun AppState.filesChanged(ids: Set<String>?) {
    player.filesChanged(ids)
    val songs = if (ids == null) {
        player.state.value.queue.mapNotNullTo(HashSet()) { entry -> entry.song.id.takeIf { entry.song.isExternal } }
    } else {
        val aliases = player.state.value.queue.mapNotNullTo(HashSet()) { entry ->
            entry.song.id.takeIf { fetches?.landedId(it) in ids }
        }
        if (aliases.isEmpty()) ids else ids + aliases
    }
    forgetArtists(if (ids == null) null else songs)
    if (settings.current.lyrics.offsets.keys.none(songs::contains)) return
    settings.update { s -> s.copy(lyrics = s.lyrics.copy(offsets = s.lyrics.offsets - songs)) }
}
