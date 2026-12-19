package app.winters.octo.ui.album

import app.winters.octo.catalog.TrackEntity
import app.winters.octo.discovery.QueueTopUp
import app.winters.octo.discovery.albumQueueTopUp
import app.winters.octo.discovery.stillPlayingFromAlbum
import app.winters.octo.playback.ListSpec
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.playback.QueueEntry
import app.winters.octo.playback.QueueSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

// Songs an album's fill-in brought while the queue still plays what its
// page showed join the queue as the album's own (QueueTopUp in shared core).
// In order, each run goes in next and then moves to just after the album
// song before it. Shuffled, the songs go after those still to come, in an
// order of their own: the phone's queue places songs it is given by its
// shuffle rules, not at a random spot, so that is as near to "anywhere
// still to come" as it can put them.
internal class AlbumQueueTopUp(private val playback: PlaybackConnection) {
    suspend fun topUp(shown: List<String>, album: List<TrackEntity>, title: String?) {
        val upNext = playback.upNext.value
        val current = upNext.firstOrNull() ?: return
        if (current.source !is QueueSource.Played) return
        val queued = playback.played.value.map(QueueEntry::trackId) + upNext.map(QueueEntry::trackId)
        if (!stillPlayingFromAlbum(shown, queued, current.trackId)) return
        val shuffled = playback.now.value.shuffle
        val runs = albumQueueTopUp(album, TrackEntity::id, queued.toHashSet(), current.trackId, upNext.drop(1).map(QueueEntry::trackId), shuffled)
        if (runs.isEmpty()) return
        if (shuffled) {
            add(runs.flatMap { it.songs }.shuffled(), next = false, title)
            return
        }
        for (run in runs) place(run, current.trackId, title)
    }

    private suspend fun place(run: QueueTopUp<TrackEntity>, current: String, title: String?) {
        if (!add(run.songs, next = true, title) || run.after == current) return
        val ids = run.songs.map(TrackEntity::id)
        val entries = withTimeoutOrNull(SETTLE_MS) {
            playback.upNext.first { now -> now.drop(1).take(ids.size).map(QueueEntry::trackId) == ids }
        } ?: return
        val added = entries.drop(1).take(ids.size)
        val rest = entries.drop(1 + ids.size)
        val anchor = rest.indexOfFirst { it.trackId == run.after }
        if (anchor < 0) return
        val before = rest.getOrNull(anchor + 1)?.key
        added.forEach { playback.moveEntry(it.key, before) }
    }

    private suspend fun add(songs: List<TrackEntity>, next: Boolean, title: String?): Boolean =
        withTimeoutOrNull(SETTLE_MS) {
            suspendCancellableCoroutine { done ->
                playback.addList(ListSpec.Ids(songs.map(TrackEntity::id), title), next, source = title, inserted = { count, _ ->
                    if (done.isActive) done.resume(count > 0)
                })
            }
        } ?: false

    private companion object {
        const val SETTLE_MS = 3_000L
    }
}
