package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

// A timeline whose window indices already sit in the player's shuffled play
// order. Media3's legacy session bridge (Android Auto) builds its queue by
// walking 0 until windowCount and ignores ShuffleOrder, so presenting windows
// in play order while shuffle is on makes Android Auto's queue match what will
// actually play next and keeps tapping a queue row landing on the right song.
@OptIn(UnstableApi::class)
internal class PlayOrderTimeline(
    private val base: Timeline,
    internal val order: IntArray,
    internal val rankOf: IntArray,
) : Timeline() {
    override fun getWindowCount(): Int = order.size

    override fun getPeriodCount(): Int = order.size

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
        base.getWindow(order[windowIndex], window, defaultPositionProjectionUs)
        window.firstPeriodIndex = windowIndex
        window.lastPeriodIndex = windowIndex
        return window
    }

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        base.getPeriod(order[periodIndex], period, setIds)
        period.windowIndex = periodIndex
        return period
    }

    override fun getIndexOfPeriod(uid: Any): Int {
        val baseIndex = base.getIndexOfPeriod(uid)
        return if (baseIndex in rankOf.indices) rankOf[baseIndex] else C.INDEX_UNSET
    }

    override fun getUidOfPeriod(periodIndex: Int): Any = base.getUidOfPeriod(order[periodIndex])

    override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int =
        if (order.isEmpty()) C.INDEX_UNSET else 0

    override fun getLastWindowIndex(shuffleModeEnabled: Boolean): Int =
        if (order.isEmpty()) C.INDEX_UNSET else order.size - 1

    override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int = when {
        repeatMode == Player.REPEAT_MODE_ONE -> windowIndex
        windowIndex + 1 < order.size -> windowIndex + 1
        repeatMode == Player.REPEAT_MODE_ALL && order.isNotEmpty() -> 0
        else -> C.INDEX_UNSET
    }

    override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int = when {
        repeatMode == Player.REPEAT_MODE_ONE -> windowIndex
        windowIndex > 0 -> windowIndex - 1
        repeatMode == Player.REPEAT_MODE_ALL && order.isNotEmpty() -> order.size - 1
        else -> C.INDEX_UNSET
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PlayOrderTimeline) return false
        return base == other.base && order.contentEquals(other.order)
    }

    override fun hashCode(): Int = 31 * base.hashCode() + order.contentHashCode()
}

// Extracts the shuffled window traversal from `timeline` when it is a valid
// permutation of 0 until windowCount (and one period per window). Returns null
// when the timeline cannot be remapped safely.
internal fun shuffledOrderOf(timeline: Timeline): IntArray? {
    val count = timeline.windowCount
    if (count == 0 || timeline.periodCount != count) return null
    val order = IntArray(count)
    val seen = BooleanArray(count)
    var pos = 0
    var i = timeline.getFirstWindowIndex(true)
    while (i != C.INDEX_UNSET && pos < count) {
        if (i !in 0 until count || seen[i]) return null
        seen[i] = true
        order[pos++] = i
        i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
    }
    return if (pos == count) order else null
}

// The player handed to MediaLibrarySession. Keeps OutputSwitch and QueueWindow
// working in their natural play-key index space, while presenting shuffled
// queues in play order so Android Auto's legacy MediaSessionCompat queue
// reflects shuffle changes immediately and maps queue taps back cleanly.
@OptIn(UnstableApi::class)
internal class SessionQueuePlayer(private val inner: EditableQueue) : ForwardingSimpleBasePlayer(inner) {
    private var cachedBase: Timeline? = null
    private var cachedMapped: PlayOrderTimeline? = null

    private fun mappedFor(timeline: Timeline, shuffleModeEnabled: Boolean, currentMediaItemIndex: Int): PlayOrderTimeline? {
        if (!shuffleModeEnabled || timeline.isEmpty || liveLineupOf(timeline, currentMediaItemIndex) != null) {
            cachedBase = null
            cachedMapped = null
            return null
        }
        val order = shuffledOrderOf(timeline) ?: run {
            cachedBase = null
            cachedMapped = null
            return null
        }
        val existing = cachedMapped
        if (existing != null && cachedBase == timeline && existing.order.contentEquals(order)) {
            return existing
        }
        val rankOf = IntArray(order.size).also { ranks ->
            order.forEachIndexed { display, base -> ranks[base] = display }
        }
        return PlayOrderTimeline(timeline, order, rankOf).also {
            cachedBase = timeline
            cachedMapped = it
        }
    }

    private fun activeMapping(): PlayOrderTimeline? =
        mappedFor(inner.currentTimeline, inner.shuffleModeEnabled, inner.currentMediaItemIndex)

    private fun toBaseIndex(displayIndex: Int): Int {
        if (displayIndex == C.INDEX_UNSET) return C.INDEX_UNSET
        val mapping = activeMapping() ?: return displayIndex
        return if (displayIndex in mapping.order.indices) mapping.order[displayIndex] else displayIndex
    }

    override fun getState(): State {
        val state = super.getState()
        val mapped = mappedFor(state.timeline, state.shuffleModeEnabled, state.currentMediaItemIndex) ?: return state
        val current = state.currentMediaItemIndex
        val remapped = if (current in mapped.rankOf.indices) mapped.rankOf[current] else current
        return state.buildUpon()
            .setPlaylist(mapped, state.currentTracks, state.currentMetadata)
            .setCurrentMediaItemIndex(remapped)
            .build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (seekCommand == Player.COMMAND_SEEK_TO_MEDIA_ITEM) {
            return super.handleSeek(toBaseIndex(mediaItemIndex), positionMs, seekCommand)
        }
        return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        val mapping = activeMapping() ?: return super.handleAddMediaItems(index, mediaItems)
        val baseIndex = if (index in mapping.order.indices) mapping.order[index] else inner.mediaItemCount
        return super.handleAddMediaItems(baseIndex, mediaItems)
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        val mapping = activeMapping() ?: return super.handleRemoveMediaItems(fromIndex, toIndex)
        if (fromIndex <= 0 && toIndex >= mapping.order.size) {
            return super.handleRemoveMediaItems(0, inner.mediaItemCount)
        }
        val clampedTo = toIndex.coerceAtMost(mapping.order.size)
        if (fromIndex !in 0 until clampedTo) return Futures.immediateVoidFuture()
        if (clampedTo == fromIndex + 1) {
            val base = mapping.order[fromIndex]
            return super.handleRemoveMediaItems(base, base + 1)
        }
        val baseIndices = (fromIndex until clampedTo).map { mapping.order[it] }
        inner.removeRuns(removalRuns(baseIndices))
        return Futures.immediateVoidFuture()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        val mapping = activeMapping() ?: return super.handleMoveMediaItems(fromIndex, toIndex, newIndex)
        if (toIndex == fromIndex + 1 && fromIndex in mapping.order.indices) {
            val baseFrom = mapping.order[fromIndex]
            val baseTo = if (newIndex in mapping.order.indices) mapping.order[newIndex] else inner.mediaItemCount - 1
            return super.handleMoveMediaItems(baseFrom, baseFrom + 1, baseTo.coerceAtLeast(0))
        }
        return super.handleMoveMediaItems(fromIndex, toIndex, newIndex)
    }

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        val mapping = activeMapping() ?: return super.handleReplaceMediaItems(fromIndex, toIndex, mediaItems)
        if (toIndex == fromIndex + 1 && mediaItems.size == 1 && fromIndex in mapping.order.indices) {
            val base = mapping.order[fromIndex]
            return super.handleReplaceMediaItems(base, base + 1, mediaItems)
        }
        return super.handleReplaceMediaItems(fromIndex, toIndex, mediaItems)
    }
}
