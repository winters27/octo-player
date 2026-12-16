package app.winters.octo.ui.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.i18n.OctoStrings
import kotlinx.coroutines.launch
import app.winters.octo.catalog.CatalogDatabase
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.rawQuery
import app.winters.octo.ui.paging.SqlValue
import app.winters.octo.ui.paging.tableChanges
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import app.winters.octo.design.OctoIcons
import app.winters.octo.offline.DownloadEntity
import app.winters.octo.offline.DownloadStatus
import app.winters.octo.offline.OfflineDownloads
import app.winters.octo.ui.common.MoreItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class AlbumDownloadViewModel @Inject constructor(
    private val offline: OfflineDownloads,
    private val db: CatalogDatabase,
) : ViewModel() {
    // The download rows of these songs, read again on every download write.
    fun keptAmong(trackIds: List<String>): Flow<Map<String, DownloadEntity>> = offline.keptAmong(trackIds)

    fun download(trackIds: List<String>) = offline.download(trackIds)

    fun retry(trackIds: List<String>) = offline.retry(trackIds)

    // A big album's download counts, by counts on its songs: those only on a
    // server, those with a download row (following every download write, so
    // a tap shows at once), those downloaded and those that could not be.
    fun counts(albumId: String): Flow<AlbumKeepCounts> =
        combine(offline.version, offline.doneVersion, db.tableChanges(arrayOf("track")).onStart { emit(Unit) }) { _, _, _ -> }
            .conflate()
            .map {
                val lists = db.listsDao()
                val args = listOf(SqlValue.Text(albumId))
                val base = "SELECT COUNT(*) FROM track t WHERE t.albumId = ? AND t.onPhone = 0"
                AlbumKeepCounts(
                    serverOnly = lists.count(rawQuery(base, args)),
                    held = lists.count(rawQuery("$base AND EXISTS (SELECT 1 FROM download d WHERE d.trackId = t.id)", args)),
                    done = lists.count(rawQuery("$base AND EXISTS (SELECT 1 FROM download d WHERE d.trackId = t.id AND d.state = 'Done')", args)),
                    failed = lists.count(rawQuery("$base AND EXISTS (SELECT 1 FROM download d WHERE d.trackId = t.id AND d.state = 'Failed')", args)),
                )
            }

    // Downloads a big album's songs only on a server, a page at a time.
    fun downloadAlbum(albumId: String) = offline.downloadAlbum(albumId)

    // Tries a big album's failed downloads again.
    fun retryAlbum(albumId: String) {
        viewModelScope.launch {
            val ids = db.listsDao().ids(rawQuery("SELECT d.trackId FROM download d JOIN track t ON t.id = d.trackId WHERE t.albumId = ? AND d.state = 'Failed'", listOf(SqlValue.Text(albumId))))
            offline.retry(ids)
        }
    }
}

data class AlbumKeepCounts(val serverOnly: Int, val held: Int, val done: Int, val failed: Int = 0)

// Whether every download the album asked for has ended, some of them
// without the song: the button then offers those again.
fun albumDownloadRetries(counts: AlbumKeepCounts): Boolean =
    counts.failed > 0 && counts.held >= counts.serverOnly && counts.done + counts.failed >= counts.held

// What the album's download button says: what is left to do, if anything.
// On a page that also lists songs outside the library (`outside`), it
// counts the songs it saves, so it never says the whole album is on the
// phone. Once the rest is done, songs that could not download are offered
// again (`failed`), never left as "Downloading".
fun albumDownloadLabel(songs: Int, held: Int, done: Int, outside: Int = 0, failed: Int = 0): String = when {
    albumDownloadRetries(AlbumKeepCounts(songs, held, done, failed)) -> OctoStrings.p("keep.retry", failed)
    outside <= 0 && held < songs -> "Download album"
    outside <= 0 && done < songs -> "Downloading"
    outside <= 0 -> "Downloaded"
    held < songs -> "Download ${songCount(songs)} to this phone"
    done < songs -> "Downloading"
    else -> "${songCount(songs)} downloaded"
}

private fun songCount(songs: Int): String = if (songs == 1) "1 song" else "%,d songs".format(songs)

// "Download album" in an album's More menu, for an album with songs only
// on a server: each such song is downloaded to the phone. Nothing when
// every song is already on it. `outside`: the page's songs outside the
// library, as the page's library note counts them.
@Composable
fun albumDownloadItem(
    tracks: List<TrackEntity>,
    outside: Int = 0,
    vm: AlbumDownloadViewModel = hiltViewModel(),
): MoreItem? {
    val serverOnly = remember(tracks) { tracks.filter { !it.onPhone } }
    val kept by remember(serverOnly) { vm.keptAmong(serverOnly.map { it.id }) }.collectAsStateWithLifecycle(emptyMap())
    if (serverOnly.isEmpty()) return null
    val held = serverOnly.count { it.id in kept }
    val done = serverOnly.count { kept[it.id]?.state == DownloadStatus.Done }
    val failed = serverOnly.filter { kept[it.id]?.state == DownloadStatus.Failed }.map { it.id }
    return albumDownloadMore(AlbumKeepCounts(serverOnly.size, held, done, failed.size), outside, retry = { vm.retry(failed) }) {
        vm.download(serverOnly.map { it.id })
    }
}

// The same for an album too big to hold: its counts by counts on its
// songs, and its download walks the album a page at a time.
@Composable
fun bigAlbumDownloadItem(
    albumId: String,
    outside: Int = 0,
    vm: AlbumDownloadViewModel = hiltViewModel(),
): MoreItem? {
    val counts by remember(albumId) { vm.counts(albumId) }.collectAsStateWithLifecycle(null)
    val known = counts ?: return null
    if (known.serverOnly == 0) return null
    return albumDownloadMore(known, outside, retry = { vm.retryAlbum(albumId) }) { vm.downloadAlbum(albumId) }
}

private fun albumDownloadMore(counts: AlbumKeepCounts, outside: Int, retry: () -> Unit, download: () -> Unit): MoreItem {
    val retries = albumDownloadRetries(counts)
    return MoreItem(
        albumDownloadLabel(counts.serverOnly, counts.held, counts.done, outside, counts.failed),
        when {
            retries || counts.held < counts.serverOnly -> OctoIcons.Download
            counts.done < counts.serverOnly -> OctoIcons.Downloading
            else -> OctoIcons.Downloaded
        },
        enabled = retries || counts.held < counts.serverOnly,
        onClick = if (retries) retry else download,
    )
}
