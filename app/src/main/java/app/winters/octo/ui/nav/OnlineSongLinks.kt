package app.winters.octo.ui.nav

import app.winters.octo.catalog.OnlineDao
import app.winters.octo.catalog.OnlineSongEntity
import app.winters.octo.catalog.isFind
import app.winters.octo.catalog.readCredits
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.playback.FindMap
import app.winters.octo.subsonic.ArtistRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

internal data class OnlineSongLinks(
    val trackId: String,
    val albumName: String,
    val album: OnlineAlbumRoute?,
    val sourceId: String,
    val artists: List<ArtistRef>,
)

// Finds keep their server ids apart from the library catalog's ids.
internal fun OnlineDao.songLinks(id: String, finds: FindMap, sessions: SessionRepository): Flow<OnlineSongLinks?> {
    if (!isFind(id)) return flowOf(null)
    return combine(songFlow(id), sessions.state) { row, state ->
        val source = (state as? SessionState.SignedIn)?.session?.sourceId
        onlineSongLinks(source, finds[id], row)
    }
}

// A play can hold a newer answer while its row is still being written.
internal fun onlineSongLinks(source: String?, pending: OnlineSongEntity?, saved: OnlineSongEntity?): OnlineSongLinks? {
    val song = pending?.takeIf { it.sourceId == source } ?: saved?.takeIf { it.sourceId == source } ?: return null
    return OnlineSongLinks(
        trackId = song.id,
        albumName = song.album,
        album = song.albumId?.takeIf(String::isNotBlank)?.let(::OnlineAlbumRoute),
        sourceId = song.sourceId,
        artists = song.artistCredits.readCredits().ifEmpty {
            listOfNotNull(song.artistId?.takeIf(String::isNotBlank)?.let { ArtistRef(it, song.artist) })
        },
    )
}
