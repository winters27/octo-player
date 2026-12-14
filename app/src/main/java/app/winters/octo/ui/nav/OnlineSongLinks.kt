package app.winters.octo.ui.nav

import app.winters.octo.catalog.OnlineDao
import app.winters.octo.catalog.OnlineSongEntity
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.isFind
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.discovery.asTrack
import app.winters.octo.server.OutsideMusic
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

internal data class OnlineSongLinks(
    val trackId: String,
    val albumName: String,
    val album: OnlineAlbumRoute?,
    val artist: OnlineArtistRoute?,
)

// Keep server IDs out of the library fields when shaping a find for the UI.
internal data class SongWithLinks(val track: TrackEntity, val links: OnlineSongLinks? = null)

internal fun OnlineSongEntity.linksFor(source: String, mode: OutsideMusic): OnlineSongLinks? {
    if (sourceId != source || !mode.showsOutside) return null
    return OnlineSongLinks(
        trackId = id,
        albumName = album,
        album = albumId?.takeIf(String::isNotBlank)?.let(::OnlineAlbumRoute),
        artist = artistId?.takeIf(String::isNotBlank)?.let(::OnlineArtistRoute),
    )
}

internal fun OnlineDao.songWithLinks(id: String, sessions: SessionRepository, pending: () -> OnlineSongEntity?): Flow<SongWithLinks?> {
    if (!isFind(id)) return flowOf(null)
    return combine(songFlow(id), sessions.state) { row, state ->
        val song = row ?: pending() ?: return@combine null
        val session = (state as? SessionState.SignedIn)?.session
        SongWithLinks(song.asTrack(), session?.let { song.linksFor(it.sourceId, it.outsideMusic) })
    }
}
