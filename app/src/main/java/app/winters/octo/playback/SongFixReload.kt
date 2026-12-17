package app.winters.octo.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.isFind
import app.winters.octo.offline.OfflineDownloads
import app.winters.octo.offline.normalizeDownloadPath
import app.winters.octo.server.ServerSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class QueueRewritePlan(
    val index: Int,
    val entryId: String?,
    val item: MediaItem,
    val uriChanged: Boolean,
)

internal data class SplitQueueRewrites(
    val current: QueueRewritePlan?,
    val nonCurrent: List<QueueRewritePlan>,
)

internal fun splitQueueRewrites(
    rewrites: List<QueueRewritePlan>,
    currentIndex: Int,
    currentEntryId: String?,
): SplitQueueRewrites {
    var current: QueueRewritePlan? = null
    val nonCurrent = ArrayList<QueueRewritePlan>(rewrites.size)
    for (rewrite in rewrites) {
        val isCurrent = rewrite.index == currentIndex || (currentEntryId != null && rewrite.entryId == currentEntryId)
        if (isCurrent) {
            if (current == null) current = rewrite
        } else {
            nonCurrent += rewrite
        }
    }
    return SplitQueueRewrites(current = current, nonCurrent = nonCurrent)
}

internal fun matchedDownloadServerId(
    item: MediaItem,
    rawUri: String,
    sourceId: String,
    songIds: Set<String>,
    ownedDownloadPaths: Map<String, String>,
): String? {
    if (!rawUri.startsWith("file://")) return null
    val extraSource = item.mediaMetadata.extra(EXTRA_DOWNLOAD_SOURCE_ID)
    val extraServer = item.mediaMetadata.extra(EXTRA_DOWNLOAD_SERVER_ID)
    if (extraSource != null || extraServer != null) {
        return extraServer?.takeIf { extraSource == sourceId && it in songIds }
    }
    val normalized = normalizeDownloadPath(rawUri)
    if (normalized.isEmpty()) return null
    return ownedDownloadPaths[normalized]?.takeIf { it in songIds }
}

internal fun rewriteFixedQueueItem(
    index: Int,
    item: MediaItem,
    sourceId: String,
    songIds: Set<String>,
    ownedDownloadPaths: Map<String, String> = emptyMap(),
    freshTracks: Map<String, TrackEntity> = emptyMap(),
): QueueRewritePlan? {
    val rawUri = item.localConfiguration?.uri?.toString()
    val streamRef = rawUri?.let(::parseStreamUri)
    val entry = item.entryId ?: streamRef?.entry
    val matchedServerId = when {
        streamRef != null &&
            streamRef.serverId in songIds &&
            (streamRef.sourceId == null || streamRef.sourceId == sourceId) -> streamRef.serverId
        rawUri != null && rawUri.startsWith("file://") ->
            matchedDownloadServerId(item, rawUri, sourceId, songIds, ownedDownloadPaths)
        else -> null
    } ?: return null

    val fresh = freshTracks[item.mediaId]
    val newRef = if (streamRef != null) {
        streamRef.copy(
            sourceId = streamRef.sourceId ?: sourceId,
            mimeType = fresh?.mimeType ?: streamRef.mimeType,
            size = null,
            pinned = null,
            entry = entry,
            find = streamRef.find || isFind(item.mediaId),
        )
    } else {
        StreamRef(
            sourceId = sourceId,
            serverId = matchedServerId,
            mimeType = fresh?.mimeType ?: item.mediaMetadata.extra(EXTRA_MIME),
            bitrate = null,
            pinned = null,
            size = null,
            entry = entry,
            find = false,
        )
    }
    val nextUri = streamUri(newRef)
    val baseExtras = item.mediaMetadata.extras
    val hadDownloadExtras = baseExtras?.containsKey(EXTRA_DOWNLOAD_SOURCE_ID) == true ||
        baseExtras?.containsKey(EXTRA_DOWNLOAD_SERVER_ID) == true
    val metadata = if (fresh != null || hadDownloadExtras) {
        val extras = Bundle(baseExtras ?: Bundle.EMPTY).apply {
            remove(EXTRA_DOWNLOAD_SOURCE_ID)
            remove(EXTRA_DOWNLOAD_SERVER_ID)
            if (fresh != null) {
                putString(EXTRA_ARTWORK, fresh.artwork)
                putString(EXTRA_ALBUM_ID, fresh.albumId)
                putString(EXTRA_ARTIST_ID, fresh.artistId)
                remove(EXTRA_ARTIST_LINE)
                putString(EXTRA_MIME, fresh.mimeType)
            }
        }
        val builder = item.mediaMetadata.buildUpon().setExtras(extras)
        if (fresh != null) {
            builder
                .setTitle(fresh.title)
                .setArtist(fresh.artist)
                .setAlbumTitle(fresh.album)
                .setDurationMs(fresh.durationMs)
                .setArtworkUri(artworkUri(fresh.artwork))
        }
        builder.build()
    } else {
        item.mediaMetadata
    }
    val updated = item.buildUpon()
        .setUri(nextUri)
        .setMimeType(null)
        .setMediaMetadata(metadata)
        .build()
    return QueueRewritePlan(
        index = index,
        entryId = entry,
        item = updated,
        uriChanged = rawUri != nextUri,
    )
}

internal fun planQueueRewrites(
    items: List<MediaItem>,
    sourceId: String,
    songIds: Set<String>,
    ownedDownloadPaths: Map<String, String> = emptyMap(),
    freshTracks: Map<String, TrackEntity> = emptyMap(),
): List<QueueRewritePlan> =
    items.mapIndexedNotNull { index, item ->
        rewriteFixedQueueItem(index, item, sourceId, songIds, ownedDownloadPaths, freshTracks)
    }

internal fun planOutsideDropAllRewrites(
    items: List<MediaItem>,
    sourceId: String,
): List<QueueRewritePlan> =
    items.mapIndexedNotNull { index, item ->
        val rawUri = item.localConfiguration?.uri?.toString() ?: return@mapIndexedNotNull null
        val ref = parseStreamUri(rawUri) ?: return@mapIndexedNotNull null
        if (!ref.find && !isFind(item.mediaId)) return@mapIndexedNotNull null
        if (ref.sourceId != null && ref.sourceId != sourceId) return@mapIndexedNotNull null
        val entry = item.entryId ?: ref.entry
        val nextUri = streamUri(ref.copy(sourceId = ref.sourceId ?: sourceId, size = null, pinned = null, entry = entry, find = true))
        val updated = item.buildUpon().setUri(nextUri).setMimeType(null).build()
        QueueRewritePlan(index = index, entryId = entry, item = updated, uriChanged = rawUri != nextUri)
    }

internal fun matchedFixedSongId(
    item: MediaItem?,
    sourceId: String,
    songIds: Set<String>,
    ownedDownloadPaths: Map<String, String> = emptyMap(),
): String? {
    if (item == null || songIds.isEmpty()) return null
    val rawUri = item.localConfiguration?.uri?.toString()
    val ref = rawUri?.let(::parseStreamUri)
    if (ref != null) {
        return ref.serverId.takeIf { it in songIds && (ref.sourceId == null || ref.sourceId == sourceId) }
    }
    if (rawUri != null && rawUri.startsWith("file://")) {
        return matchedDownloadServerId(item, rawUri, sourceId, songIds, ownedDownloadPaths)
    }
    return null
}

internal fun matchesFixedSong(
    item: MediaItem?,
    sourceId: String,
    songId: String,
    ownedDownloadPaths: Map<String, String> = emptyMap(),
): Boolean = songId.isNotBlank() && matchedFixedSongId(item, sourceId, setOf(songId), ownedDownloadPaths) == songId

internal fun reloadFreshOnPlayer(
    entryId: String,
    preservePosition: Boolean,
    currentItem: MediaItem?,
    isRemote: Boolean,
    localEntryId: String?,
    wasPlaying: Boolean,
    currentPositionMs: Long,
    replacementItem: MediaItem? = null,
    bumpRestart: (String) -> Int,
    onReporterRestart: (MediaItem, Long, Boolean) -> Unit,
    clearReopened: () -> Unit,
    forgetProfile: (String) -> Unit,
    whileRestarting: (() -> Boolean) -> Boolean,
    reloadRemote: (startMs: Long, wasPlaying: Boolean, replacementItem: MediaItem?) -> Unit,
    reloadLocal: (entryId: String, startMs: Long, wasPlaying: Boolean, replacementItem: MediaItem?, fence: () -> Unit) -> Boolean,
    dropSaved: (StreamRef) -> Unit,
): Boolean {
    val existing = currentItem?.takeIf { it.entryId == entryId } ?: return false
    val effectiveItem = replacementItem ?: existing
    val ref = effectiveItem.localConfiguration?.uri?.toString()?.let(::parseStreamUri) ?: return false
    if (!isRemote && localEntryId != entryId) return false
    val startMs = if (preservePosition) currentPositionMs.coerceAtLeast(0L) else 0L
    bumpRestart(entryId)
    onReporterRestart(effectiveItem, startMs, wasPlaying)
    clearReopened()
    forgetProfile(ref.serverId)
    return whileRestarting {
        if (isRemote) {
            reloadRemote(startMs, wasPlaying, replacementItem)
            true
        } else {
            reloadLocal(entryId, startMs, wasPlaying, replacementItem) { dropSaved(ref) }
        }
    }
}

internal suspend fun runSongFixReloadSteps(
    drop: suspend () -> Unit,
    refreshSong: suspend () -> Unit,
    invalidateDownload: suspend () -> Unit,
    reloadPlayback: suspend () -> Unit,
) {
    try {
        drop()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
    try {
        refreshSong()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
    try {
        invalidateDownload()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
    reloadPlayback()
}

internal suspend fun executeSongReplaced(
    sourceId: String,
    songId: String,
    preservePosition: Boolean,
    reloadIfPlaying: Boolean,
    loadContext: suspend () -> Pair<Map<String, TrackEntity>, Map<String, String>>,
    snapshotItems: () -> List<MediaItem>,
    currentIndex: () -> Int,
    currentItem: () -> MediaItem?,
    capturePlayback: () -> Pair<Boolean, Long>,
    applyNonCurrent: (List<QueueRewritePlan>) -> Unit,
    reloadCurrent: (entryId: String, preservePosition: Boolean, startMs: Long, wasPlaying: Boolean, replacementItem: MediaItem?) -> Boolean,
): Boolean {
    val (freshTracks, ownedPaths) = loadContext()
    val items = snapshotItems()
    val curIndex = currentIndex()
    val curItem = currentItem()
    val rewrites = planQueueRewrites(items, sourceId, setOf(songId), ownedPaths, freshTracks)
    val split = splitQueueRewrites(rewrites, curIndex, curItem?.entryId)
    val (capturedWasPlaying, capturedPositionMs) = capturePlayback()
    applyNonCurrent(split.nonCurrent)
    if (!reloadIfPlaying) return true
    val liveCurrent = currentItem()
    if (!matchesFixedSong(liveCurrent, sourceId, songId, ownedPaths)) return true
    val entryId = liveCurrent?.entryId ?: return true
    val replacement = split.current?.takeIf { it.entryId == entryId }?.item
        ?: rewriteFixedQueueItem(currentIndex(), liveCurrent, sourceId, setOf(songId), ownedPaths, freshTracks)?.item
    return reloadCurrent(
        entryId,
        preservePosition,
        if (preservePosition) capturedPositionMs.coerceAtLeast(0L) else 0L,
        capturedWasPlaying,
        replacement,
    )
}

internal suspend fun executeFeedDrop(
    event: DroppedVersions,
    refreshSong: suspend (String) -> Unit,
    invalidateDownload: suspend (String, String) -> Unit,
    loadContext: suspend (Set<String>) -> Pair<Map<String, TrackEntity>, Map<String, String>>,
    snapshotItems: () -> List<MediaItem>,
    currentIndex: () -> Int,
    currentItem: () -> MediaItem?,
    capturePlayback: () -> Pair<Boolean, Long>,
    applyNonCurrent: (List<QueueRewritePlan>) -> Unit,
    dropNow: suspend (String, List<String>) -> Unit,
    reloadCurrent: (entryId: String, startMs: Long, wasPlaying: Boolean, replacementItem: MediaItem?) -> Boolean,
) {
    val ids = event.ids
    if (ids == null) {
        val items = snapshotItems()
        val rewrites = planOutsideDropAllRewrites(items, event.sourceId)
        val split = splitQueueRewrites(rewrites, currentIndex(), currentItem()?.entryId)
        applyNonCurrent(split.nonCurrent)
        return
    }
    if (ids.isEmpty()) return
    for (songId in ids) {
        try {
            refreshSong(songId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        try {
            invalidateDownload(event.sourceId, songId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
    val (freshTracks, ownedPaths) = loadContext(ids)
    val items = snapshotItems()
    val curIndex = currentIndex()
    val curItem = currentItem()
    val rewrites = planQueueRewrites(items, event.sourceId, ids, ownedPaths, freshTracks)
    val split = splitQueueRewrites(rewrites, curIndex, curItem?.entryId)
    applyNonCurrent(split.nonCurrent)
    val matchedSongId = matchedFixedSongId(curItem, event.sourceId, ids, ownedPaths) ?: return
    val entryId = curItem?.entryId ?: return
    try {
        dropNow(event.sourceId, listOf(matchedSongId))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
    val liveCurrent = currentItem()
    if (liveCurrent?.entryId != entryId) return
    val (capturedWasPlaying, capturedPositionMs) = capturePlayback()
    val replacement = split.current?.takeIf { it.entryId == entryId }?.item
        ?: rewriteFixedQueueItem(currentIndex(), liveCurrent, event.sourceId, setOf(matchedSongId), ownedPaths, freshTracks)?.item
    reloadCurrent(entryId, capturedPositionMs.coerceAtLeast(0L), capturedWasPlaying, replacement)
}

@Singleton
class SongFixReloader @Inject constructor(
    private val drops: VersionDrops,
    private val offlineDownloads: OfflineDownloads,
    private val serverSync: ServerSync,
    private val playback: PlaybackConnection,
    private val feed: StreamVersionFeed,
) {
    suspend fun onSongReplaced(
        sourceId: String,
        songId: String,
        preservePosition: Boolean,
        reloadIfPlaying: Boolean = true,
    ) {
        if (sourceId.isBlank() || songId.isBlank()) return
        feed.noteHandled(sourceId, songId)
        runSongFixReloadSteps(
            drop = { drops.drop(sourceId, listOf(songId), now = true) },
            refreshSong = { serverSync.refreshSong(songId) },
            invalidateDownload = { offlineDownloads.invalidateAndRefetch(sourceId, songId) },
            reloadPlayback = {
                withContext(Dispatchers.Main.immediate) {
                    playback.reloadFixedSong(
                        sourceId = sourceId,
                        songId = songId,
                        preservePosition = preservePosition,
                        reloadIfPlaying = reloadIfPlaying,
                    )
                }
            },
        )
    }
}
