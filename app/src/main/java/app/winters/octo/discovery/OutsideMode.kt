package app.winters.octo.discovery

import app.winters.octo.catalog.TrackEntity
import app.winters.octo.data.SessionRepository
import app.winters.octo.family.FamilyHub
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.OutsideRoute
import app.winters.octo.server.albumAddShown
import app.winters.octo.server.outsideRoute
import app.winters.octo.server.refusalNote
import app.winters.octo.ui.common.Feedback
import app.winters.octo.ui.family.OutsideActions
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

// What an add on a song found online does, in one place: the account's
// OutsideActions under the server's Outside music decide whether it asks
// the server to download the song, saves it to Family's Saved, or says why
// it does nothing. Only this file makes the OutsideDownloadOk a download
// asks for, so no other path can have the server download a song found
// online.

// Proof that the account's add read as Download just now. Downloads'
// requests and AlbumAdds take one; Granted below is the only one the app
// makes (a source test pins that).
abstract class OutsideDownloadOk internal constructor()

private object Granted : OutsideDownloadOk()

@Singleton
class OutsideMode @Inject constructor(
    sessions: SessionRepository,
    private val downloads: Downloads,
    private val albums: AlbumAdds,
    private val family: FamilyHub,
    private val feedback: Feedback,
) {
    // The server in use's Outside music.
    val mode: StateFlow<OutsideMusic> = sessions.outsideMusic

    // What a song found online offers this account now.
    val actions: StateFlow<OutsideActions> = family.outside

    // Adds one song found online as this account's add does: a download
    // asked for, the family save toggled, or the words saying why nothing
    // happens. `notifyError` false keeps a failure quiet, for a caller that
    // says one line for many songs.
    suspend fun addOutside(track: TrackEntity, notifyError: Boolean = true): DownloadAskResult {
        val add = actions.value.add
        val result = when (outsideRoute(add)) {
            OutsideRoute.AskDownload -> downloads.requestResult(track, Granted)
            OutsideRoute.ToggleSave -> {
                family.toggleSaved(track.id, track.title)
                DownloadAskResult(asked = true)
            }
            OutsideRoute.Refuse -> DownloadAskResult(asked = false, refused = refusalNote(mode.value, add))
        }
        if (notifyError) say(result, track.title)
        return result
    }

    // A card's album found online, asked for whole, or the words saying why
    // it is not.
    fun startOutsideAlbum(albumId: String, title: String) {
        val add = actions.value.add
        if (albumAddShown(add)) albums.start(albumId, title, Granted) else feedback.show(refusalNote(mode.value, add))
    }

    // An album page's album found online, its finds handed on by `pages`.
    // False when it was not asked for.
    suspend fun addOutsideAlbum(albumId: String, title: String, pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit): Boolean {
        val add = actions.value.add
        if (albumAddShown(add)) return albums.add(albumId, title, Granted, pages)
        feedback.show(refusalNote(mode.value, add))
        return false
    }

    private fun say(result: DownloadAskResult, title: String) {
        if (result.asked) return
        val refused = result.refused
        if (refused != null) {
            feedback.show(refused)
            return
        }
        result.error?.let { feedback.show("Could not add \"$title\": $it") }
    }
}
