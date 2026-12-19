// Playing what Bring your music brought in: an imported list is a playlist on the server (its
// streaming playlist, where songs not on this server play from the web, else the playlist kept of
// it), read and played from a row's song, or opened as a playlist page. The account's family plan
// decides what a list offers, so the page reads it from here.
package app.winters.octo.desktop.pages

import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.addOutside
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.playlistSongs
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.ImportListSummary
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.launch

val AppState.importsMe: FamilyMe? get() = family.me.takeIf { connection?.family == true }

val ImportListSummary.playlistToPlay: String? get() = streamingPlaylistId ?: playlistId

fun List<ImportListSummary>.playableBiggest(): ImportListSummary? =
    filter { !it.gone && it.playlistToPlay != null }.maxByOrNull { it.total }

fun startOf(songs: List<Song>, songId: String?): Int =
    songId?.let { wanted -> songs.indexOfFirst { it.id == wanted } }?.takeIf { it >= 0 } ?: 0

fun AppState.playImportList(list: ImportListSummary, songId: String?) {
    val id = list.playlistToPlay ?: return
    scope.launch {
        val songs = try {
            playlistSongs(id)
        } catch (e: SubsonicException) {
            emptyList()
        }
        if (songs.isEmpty()) {
            passingNotice(OctoStrings.t("imports.desktop.nothing_to_play", "list" to list.name))
            return@launch
        }
        play(songs, startOf(songs, songId), source = list.name)
    }
}

fun AppState.openImportList(list: ImportListSummary) {
    val id = list.playlistToPlay ?: return
    navigator.go(Page.Playlist(id))
}

fun AppState.keepFromImport(list: ImportListSummary, songId: String, title: String, ask: Boolean) {
    val id = list.playlistToPlay ?: return
    scope.launch {
        val song = try {
            playlistSongs(id).firstOrNull { it.id == songId }
        } catch (e: SubsonicException) {
            null
        }
        when {
            song == null -> passingNotice(OctoStrings.t("imports.desktop.keep_unknown", "title" to title))
            ask -> askForCopy(popups, this@keepFromImport, song.id, song.title)
            else -> addOutside(song)
        }
    }
}
