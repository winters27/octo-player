package app.winters.octo.ui.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.catalog.CatalogDatabase
import app.winters.octo.catalog.rawQuery
import app.winters.octo.design.OctoIcons
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.ui.common.MoreItem
import app.winters.octo.offline.OfflineDownloads
import app.winters.octo.offline.OfflinePrefs
import app.winters.octo.offline.OfflineSettings
import app.winters.octo.ui.paging.SqlValue
import app.winters.octo.ui.paging.tableChanges
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

// How many distinct songs a list has that can be on the phone (`total`),
// how many of those are only on a server, how many of those have a finished
// download, and how many have only a download that gave up (`failed`):
// counts, never the songs. A song twice counts once.
data class KeepCounts(val serverOnly: Int, val done: Int, val total: Int = serverOnly, val failed: Int = 0) {
    val onPhone: Int get() = total - serverOnly + done
    val onTheirWay: Int get() = (serverOnly - done - failed).coerceAtLeast(0)
}

internal data class KeepCountsSql(val serverOnly: String, val done: String, val total: String, val failed: String, val failedIds: String)

private const val HAS_DONE = "EXISTS (SELECT 1 FROM download d WHERE d.trackId = t.id AND d.state = 'Done')"
private const val HAS_FAILED = "EXISTS (SELECT 1 FROM download d WHERE d.trackId = t.id AND d.state = 'Failed')"

// Distinct songs not found online, those of them only on a server, those of
// them with a finished download, and those whose download gave up with no
// finished copy, over the rows `from` names (`t` the song).
internal fun keepCountsSql(from: String, where: String): KeepCountsSql {
    val songs = "SELECT COUNT(DISTINCT t.id) FROM $from WHERE $where AND t.id NOT LIKE 'find:%'"
    val failedOnly = "t.onPhone = 0 AND $HAS_FAILED AND NOT $HAS_DONE"
    return KeepCountsSql(
        serverOnly = "$songs AND t.onPhone = 0",
        done = "$songs AND t.onPhone = 0 AND $HAS_DONE",
        total = songs,
        failed = "$songs AND $failedOnly",
        failedIds = "SELECT DISTINCT t.id FROM $from WHERE $where AND t.id NOT LIKE 'find:%' AND $failedOnly",
    )
}

internal fun playlistKeepCountsSql() = keepCountsSql(
    "playlist p CROSS JOIN playlist_item i ON i.playlistId = p.id AND i.itemSet = p.itemSet CROSS JOIN track t ON t.id = i.trackId",
    "p.id = ?",
)

internal fun likedKeepCountsSql() =
    keepCountsSql("liked_track l CROSS JOIN track t ON t.id = l.trackId", "1")

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class KeepDownloadedViewModel @Inject constructor(
    private val offline: OfflineDownloads,
    settings: OfflineSettings,
    private val db: CatalogDatabase,
) : ViewModel() {
    val prefs: StateFlow<OfflinePrefs> =
        settings.prefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OfflinePrefs())

    fun setPlaylistKept(id: String, on: Boolean) = offline.setPlaylistKept(id, on)
    fun setLikedKept(on: Boolean) = offline.setKeepLiked(on)

    // Read again when a download finishes, gives up or goes, and when the
    // list's own rows change.
    private fun counts(tables: Array<String>, sql: KeepCountsSql, args: List<SqlValue>): Flow<KeepCounts> =
        combine(offline.version, db.tableChanges(tables).onStart { emit(Unit) }) { _, _ -> }.conflate().map {
            val dao = db.listsDao()
            KeepCounts(
                serverOnly = dao.count(rawQuery(sql.serverOnly, args)),
                done = dao.count(rawQuery(sql.done, args)),
                total = dao.count(rawQuery(sql.total, args)),
                failed = dao.count(rawQuery(sql.failed, args)),
            )
        }

    fun likedCounts(): Flow<KeepCounts> =
        counts(arrayOf("liked_track", "track"), likedKeepCountsSql(), emptyList())

    fun playlistCounts(id: String): Flow<KeepCounts> =
        counts(arrayOf("playlist", "playlist_item", "track"), playlistKeepCountsSql(), listOf(SqlValue.Text(id)))

    private fun retryFailed(sql: KeepCountsSql, args: List<SqlValue>) {
        viewModelScope.launch { offline.retry(db.listsDao().ids(rawQuery(sql.failedIds, args))) }
    }

    fun retryLikedFailed() = retryFailed(likedKeepCountsSql(), emptyList())

    fun retryPlaylistFailed(id: String) = retryFailed(playlistKeepCountsSql(), listOf(SqlValue.Text(id)))
}

// The line under a switched-on rule: how many of its songs are on the phone,
// local files and downloads alike, out of every song it can keep there, and
// how many could not download, so a count that stops short says why.
fun keptSummary(counts: KeepCounts): String = when {
    counts.total == 0 -> OctoStrings.t("keep.no_songs")
    counts.serverOnly == 0 -> OctoStrings.t("keep.all_local")
    counts.done >= counts.serverOnly -> OctoStrings.p("keep.all_on_phone", counts.total)
    else -> listOfNotNull(
        OctoStrings.t("keep.some_on_phone", "on" to counts.onPhone, "total" to counts.total),
        keepFailedNote(counts),
    ).joinToString(". ")
}

// How many songs could not download, or nothing.
fun keepFailedNote(counts: KeepCounts): String? =
    if (counts.failed > 0) OctoStrings.p("keep.failed", counts.failed) else null

// The words of a Keep downloaded switch: its quiet line, how many are on
// the phone while it is on, and what it does while it is off, with how many
// are already there (downloaded through another playlist, say) when any are.
val keepDownloadedTitle: String get() = OctoStrings.t("playlist.keep_downloaded")
val keepDownloadedOff: String get() = OctoStrings.t("keep.off_help")

fun keepDetail(checked: Boolean, counts: KeepCounts): String = when {
    checked -> keptSummary(counts)
    counts.serverOnly == 0 || counts.onPhone == 0 -> keepDownloadedOff
    counts.done >= counts.serverOnly -> OctoStrings.p("keep.off_all_there", counts.total)
    else -> OctoStrings.t("keep.off_some_there", "on" to counts.onPhone, "total" to counts.total)
}

// Whether a playlist's More menu offers a plain Download: only while it is
// not kept (Keep downloaded already fetches everything) and some of its
// songs are not on the phone yet. One that only failed is offered too, and
// Download tries it again.
fun offersDownload(kept: Boolean, counts: KeepCounts?): Boolean =
    !kept && counts != null && counts.done < counts.serverOnly

// The More menu's way to try again the songs a kept list could not
// download, while there are any.
fun keepRetryLabel(counts: KeepCounts): String? =
    if (counts.failed > 0) OctoStrings.p("keep.retry", counts.failed) else null

// "Keep downloaded" for a playlist, as a switch in its More menu: its
// songs only on a server are downloaded to the phone, and the downloads
// follow the playlist as songs come and go. Nothing when there is nothing
// to download and it is off.
@Composable
fun keepPlaylistItem(playlistId: String, vm: KeepDownloadedViewModel = hiltViewModel()): MoreItem? {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val counts by remember(playlistId) { vm.playlistCounts(playlistId) }.collectAsStateWithLifecycle(null)
    return keepItem(playlistId in prefs.keptPlaylists, counts) { vm.setPlaylistKept(playlistId, it) }
}

// The same for Liked songs, the switch the Offline settings have too.
@Composable
fun keepLikedItem(vm: KeepDownloadedViewModel = hiltViewModel()): MoreItem? {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val counts by remember { vm.likedCounts() }.collectAsStateWithLifecycle(null)
    return keepItem(prefs.keepLiked, counts, vm::setLikedKept)
}

private fun keepItem(checked: Boolean, counts: KeepCounts?, onChange: (Boolean) -> Unit): MoreItem? {
    val known = counts ?: return null
    if (known.serverOnly == 0 && !checked) return null
    return MoreItem(keepDownloadedTitle, OctoIcons.Download, detail = keepDetail(checked, known), checked = checked) { onChange(!checked) }
}

// "Try 2 songs again" in a kept playlist's More menu while some could not
// download.
@Composable
fun keepPlaylistRetryItem(playlistId: String, vm: KeepDownloadedViewModel = hiltViewModel()): MoreItem? {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val counts by remember(playlistId) { vm.playlistCounts(playlistId) }.collectAsStateWithLifecycle(null)
    if (playlistId !in prefs.keptPlaylists) return null
    val label = counts?.let(::keepRetryLabel) ?: return null
    return MoreItem(label, OctoIcons.Download) { vm.retryPlaylistFailed(playlistId) }
}

// The same for Liked songs.
@Composable
fun keepLikedRetryItem(vm: KeepDownloadedViewModel = hiltViewModel()): MoreItem? {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val counts by remember { vm.likedCounts() }.collectAsStateWithLifecycle(null)
    if (!prefs.keepLiked) return null
    val label = counts?.let(::keepRetryLabel) ?: return null
    return MoreItem(label, OctoIcons.Download) { vm.retryLikedFailed() }
}

// While Keep downloaded is on and songs are still coming, how far it has
// got, for a page's details line. Nothing once they are all on the phone.
@Composable
fun keepPlaylistProgress(playlistId: String, vm: KeepDownloadedViewModel = hiltViewModel()): String? {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val counts by remember(playlistId) { vm.playlistCounts(playlistId) }.collectAsStateWithLifecycle(null)
    if (playlistId !in prefs.keptPlaylists) return null
    val known = counts ?: return null
    return keepingNote(known)
}

// The progress note while songs are still on their way, or nothing.
fun keepingNote(counts: KeepCounts): String? =
    if (counts.serverOnly > 0 && counts.done < counts.serverOnly) keptSummary(counts) else null
