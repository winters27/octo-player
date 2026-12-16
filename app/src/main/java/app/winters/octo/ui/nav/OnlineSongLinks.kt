package app.winters.octo.ui.nav

import app.winters.octo.catalog.FIND_PREFIX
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

internal data class OnlineSongLinks(
    val trackId: String,
    val albumName: String,
    val album: OnlineAlbumRoute?,
    val sourceId: String,
    val artists: List<ArtistRef>,
)

// Finds keep their server ids apart from the library catalog's ids.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun OnlineDao.songLinks(id: String, finds: FindMap, sessions: SessionRepository): Flow<OnlineSongLinks?> {
    if (!isFind(id)) return flowOf(null)
    val nativeId = id.removePrefix(FIND_PREFIX)
    return sessions.state.flatMapLatest { state ->
        val session = (state as? SessionState.SignedIn)?.session ?: return@flatMapLatest flowOf(null)
        combine(songFlow(id), session.playingArtists.learned) { row, learned ->
            onlineSongLinks(session.sourceId, finds[id], row, learned[nativeId])
        }
    }
}

// A play can hold a newer answer while its row is still being written.
internal fun onlineSongLinks(
    source: String?,
    pending: OnlineSongEntity?,
    saved: OnlineSongEntity?,
    learned: List<ArtistRef>? = null,
): OnlineSongLinks? {
    val song = pending?.takeIf { it.sourceId == source } ?: saved?.takeIf { it.sourceId == source } ?: return null
    val listed = song.artistCredits.readCredits()
    return OnlineSongLinks(
        trackId = song.id,
        albumName = song.album,
        album = song.albumId?.takeIf(String::isNotBlank)?.let(::OnlineAlbumRoute),
        sourceId = song.sourceId,
        artists = listed.takeIf { it.size > 1 } ?: learned ?: listed.ifEmpty {
            listOfNotNull(song.artistId?.takeIf(String::isNotBlank)?.let { ArtistRef(it, song.artist) })
        },
    )
}
