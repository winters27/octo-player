package app.winters.octo.desktop

import app.winters.octo.server.OutsideRoute
import app.winters.octo.server.albumAddShown
import app.winters.octo.server.outsideRoute
import app.winters.octo.server.refusalNote
import app.winters.octo.subsonic.Song

// The one door for an add on a song or album found online. It asks the
// server for a download only for an account whose add downloads, toggles
// Family's Saved for one whose add saves, and otherwise says why. Only this
// file holds the grant Fetches' download asks take, so no other screen can
// start a download around the server's Outside music.

// The grant Fetches' download asks take.
sealed interface OutsideDownloadOk

private data object DownloadGranted : OutsideDownloadOk

// The grant, for tests that drive Fetches alone. The app never calls it
// (UxGuardrailsTest counts it).
internal fun downloadGrantForTests(): OutsideDownloadOk = DownloadGranted

// An add on songs found online: each is asked for, or all are saved (or
// taken off Saved once every one is), or the notice says why not.
fun AppState.addOutside(songs: List<Song>) {
    if (songs.isEmpty()) return
    val add = outside.add
    when (outsideRoute(add)) {
        OutsideRoute.AskDownload -> {
            val fetching = fetches
            if (fetching != null) songs.forEach { fetching.request(it.id, DownloadGranted) } else setStarred(songs, true)
        }
        OutsideRoute.ToggleSave -> setStarred(songs, !songs.all(::isStarred))
        OutsideRoute.Refuse -> passingNotice(refusalNote(outsideMusic, add))
    }
}

fun AppState.addOutside(song: Song) = addOutside(listOf(song))

// An add on a whole album found online, from its page: its songs and the
// ones the library lacks (`missing`).
fun AppState.addOutsideAlbum(albumId: String, songs: List<Song>, missing: Set<String>) {
    val add = outside.add
    if (!albumAddShown(add)) return passingNotice(refusalNote(outsideMusic, add))
    fetches?.requestAlbum(albumId, songs, missing, DownloadGranted)
}

// The same from a card, which holds none of its songs.
fun AppState.addOutsideAlbum(albumId: String) {
    val add = outside.add
    if (!albumAddShown(add)) return passingNotice(refusalNote(outsideMusic, add))
    fetches?.requestAlbum(albumId, library?.index, DownloadGranted)
}
