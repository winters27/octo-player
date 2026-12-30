package app.winters.octo.playback

import app.winters.octo.catalog.SourceDao
import app.winters.octo.catalog.CatalogDao
import app.winters.octo.catalog.OnlineDao
import app.winters.octo.discovery.Resolved
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The same lookup whether a server song moves here or only its controls do.
// Read the links in pages; only songs with no link need the find lookup.
internal suspend fun connectLocalSongs(
    source: String,
    songs: List<Song>,
    sources: SourceDao,
    resolve: suspend (String, List<Song>) -> List<Resolved>,
    stillWanted: () -> Boolean = { true },
    allowUntitled: Boolean = true,
): List<Resolved?>? = withContext(Dispatchers.IO) {
    val links = songs.map { it.id }.distinct().chunked(900)
        .flatMap { sources.libraryLinks(source, it) }.associate { it.serverId to it.trackId }
    if (!stillWanted()) return@withContext null
    val unlinked = songs.withIndex().filter { it.value.id !in links && (allowUntitled || it.value.title.isNotBlank()) }
    val resolved = if (unlinked.isEmpty()) emptyList() else try {
        resolve(source, unlinked.map { it.value })
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
    if (!stillWanted()) return@withContext null
    val byIndex = unlinked.map { it.index }.zip(resolved).toMap()
    songs.mapIndexed { i, song -> links[song.id]?.let(Resolved::InLibrary) ?: byIndex[i] }
}

internal fun connectSong(
    id: String, title: String, album: String, artist: String, coverArtId: String?, durationMs: Long,
) = Song(
    id, title, album = album.ifEmpty { null }, artist = artist.ifEmpty { null },
    coverArt = coverArtId, duration = ((durationMs + 500) / 1_000).toInt(),
)

// An adopted find can name a library song before the server link is ready.
internal suspend fun List<Resolved>.useAdoptedSongs(catalog: CatalogDao): List<Resolved> {
    val adopted = filterIsInstance<Resolved.Found>().map { it.song.adoptedId }.filter { it.isNotEmpty() }.distinct()
    if (adopted.isEmpty()) return this
    val present = adopted.chunked(900).flatMap { catalog.tracksByIdsUnordered(it) }.mapTo(HashSet()) { it.id }
    return map { if (it is Resolved.Found && it.song.adoptedId in present) Resolved.InLibrary(it.song.adoptedId) else it }
}

// A queue listing only has a few fields. Make a menu row if none exists;
// a full answer that arrives between the read and write wins too.
internal suspend fun keepConnectFinds(online: OnlineDao, found: List<Resolved.Found>) {
    if (found.isEmpty()) return
    withContext(Dispatchers.IO) {
        val ids = found.map { it.song.id }.distinct()
        val stored = ids.chunked(900).flatMap { online.byIds(it) }.mapTo(HashSet()) { it.id }
        val missing = found.map { it.song }.filter { it.id !in stored }
        if (missing.isNotEmpty()) online.insertMissing(missing)
    }
}
