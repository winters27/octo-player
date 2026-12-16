package app.winters.octo.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import app.winters.octo.catalog.FIND_PREFIX
import app.winters.octo.catalog.artistLine
import app.winters.octo.catalog.OnlineDao
import app.winters.octo.catalog.OnlineSongEntity
import app.winters.octo.catalog.isFind
import app.winters.octo.catalog.readCredits
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.playback.FindMap
import app.winters.octo.playback.NowPlaying
import app.winters.octo.subsonic.ArtistRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

// One subscription for all visible rows. Looking at a list never reads a song.
internal data class LearnedArtists(val sourceId: String?, val credits: Map<String, List<ArtistRef>>) {
    fun line(id: String?, artist: String, source: String? = sourceId): String {
        if (source != sourceId || id == null || !isFind(id)) return artist
        return credits[id.removePrefix(FIND_PREFIX)]?.artistLine(artist) ?: artist
    }
}

internal val LocalLearnedArtists = compositionLocalOf { LearnedArtists(null, emptyMap()) }

@Composable
internal fun shownArtist(id: String, artist: String, source: String): String =
    if (isFind(id)) LocalLearnedArtists.current.line(id, artist, source) else artist

@Composable
internal fun NowPlaying.withShownArtist(): NowPlaying {
    val line = LocalLearnedArtists.current.line(trackId, artist.orEmpty())
    return if (line == artist.orEmpty()) this else copy(artist = line)
}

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
