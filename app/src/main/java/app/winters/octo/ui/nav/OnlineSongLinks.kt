package app.winters.octo.ui.nav

import app.winters.octo.catalog.OnlineDao
import app.winters.octo.catalog.isFind
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.playback.FindMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

internal data class OnlineSongLinks(
    val trackId: String,
    val albumName: String,
    val album: OnlineAlbumRoute?,
    val artist: OnlineArtistRoute?,
)

// Finds keep their server ids apart from the library catalog's ids.
internal fun OnlineDao.songLinks(id: String, finds: FindMap, sessions: SessionRepository): Flow<OnlineSongLinks?> {
    if (!isFind(id)) return flowOf(null)
    return combine(songFlow(id), sessions.state) { row, state ->
        val source = (state as? SessionState.SignedIn)?.session?.sourceId
        val song = (row ?: finds[id])?.takeIf { it.sourceId == source } ?: return@combine null
        OnlineSongLinks(
            trackId = song.id,
            albumName = song.album,
            album = song.albumId?.takeIf(String::isNotBlank)?.let(::OnlineAlbumRoute),
            artist = song.artistId?.takeIf(String::isNotBlank)?.let(::OnlineArtistRoute),
        )
    }
}
