package app.winters.octo.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

// Verifies SessionQueuePlayer presents shuffled queues in play order so
// Android Auto's legacy queue (which walks 0 until windowCount) reflects
// shuffle immediately and maps queue row taps back to the right song.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class SessionQueuePlayerTest {
    private fun item(id: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).build())
        .build()

    // Minimal EditableQueue backed by QueueTimeline for Robolectric unit tests.
    private class FakeQueuePlayer(initial: List<MediaItem>, private var playOrder: IntArray) :
        SimpleBasePlayer(Looper.getMainLooper()), EditableQueue {
        private val items = initial.toMutableList()
        private var current = 0
        private var shuffle = false
        private var repeat = Player.REPEAT_MODE_OFF

        override fun addNext(items: List<MediaItem>) = Unit
        override fun setPlayOrder(order: IntArray) {
            playOrder = order.copyOf()
            invalidateState()
        }
        override fun putBack(runs: List<Pair<Int, List<MediaItem>>>, order: IntArray) = Unit
        override fun removeRuns(runs: List<IntRange>) {
            for (range in runs) {
                for (i in range.last downTo range.first) items.removeAt(i)
            }
            playOrder = IntArray(items.size) { it }
            current = current.coerceIn(0, (items.size - 1).coerceAtLeast(0))
            invalidateState()
        }
        override fun upkeep(write: () -> Unit) = write()

        fun bumpUnrelatedState() = invalidateState()

        override fun getState(): State {
            val snapshot = items.toList()
            val timeline = app.winters.octo.output.QueueTimeline(
                items = snapshot,
                uids = snapshot.map { it.mediaId },
                durationsMs = snapshot.map { 180_000L },
                order = playOrder.toList(),
            )
            val commands = Player.Commands.Builder().addAllCommands().build()
            return State.Builder()
                .setAvailableCommands(commands)
                .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else Player.STATE_READY)
                .setShuffleModeEnabled(shuffle)
                .setRepeatMode(repeat)
                .setPlaylist(timeline, androidx.media3.common.Tracks.EMPTY, MediaMetadata.EMPTY)
                .setCurrentMediaItemIndex(if (items.isEmpty()) androidx.media3.common.C.INDEX_UNSET else current)
                .build()
        }

        override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
            shuffle = shuffleModeEnabled
            return Futures.immediateVoidFuture()
        }

        override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
            repeat = repeatMode
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            if (mediaItemIndex in items.indices) current = mediaItemIndex
            return Futures.immediateVoidFuture()
        }

        override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
            for (i in (toIndex - 1) downTo fromIndex) items.removeAt(i)
            playOrder = IntArray(items.size) { it }
            current = current.coerceIn(0, (items.size - 1).coerceAtLeast(0))
            return Futures.immediateVoidFuture()
        }
    }

    private fun linearIds(timeline: Timeline): List<String> {
        val w = Timeline.Window()
        return List(timeline.windowCount) { i -> timeline.getWindow(i, w).mediaItem.mediaId }
    }

    @Test
    fun enablingShuffleReordersTimelineIntoPlayOrderAndMapsQueueTapsBack() {
        val base = FakeQueuePlayer(
            initial = listOf(item("a"), item("b"), item("c"), item("d")),
            playOrder = intArrayOf(2, 0, 3, 1),
        )
        val sessionPlayer = SessionQueuePlayer(base)
        shadowOf(Looper.getMainLooper()).idle()

        // Unshuffled: linear order matches base.
        assertEquals(listOf("a", "b", "c", "d"), linearIds(sessionPlayer.currentTimeline))
        assertEquals(0, sessionPlayer.currentMediaItemIndex)

        // Enable shuffle: timeline windows now sit in shuffled play order [c, a, d, b].
        // Base is still on "a" (index 0), which sits at display index 1.
        sessionPlayer.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("c", "a", "d", "b"), linearIds(sessionPlayer.currentTimeline))
        assertEquals(1, sessionPlayer.currentMediaItemIndex)
        assertEquals("a", sessionPlayer.currentMediaItem?.mediaId)

        // Tapping row 2 ("d") in Android Auto seeks base to index 3 ("d").
        sessionPlayer.seekToDefaultPosition(2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, base.currentMediaItemIndex)
        assertEquals(2, sessionPlayer.currentMediaItemIndex)
        assertEquals("d", sessionPlayer.currentMediaItem?.mediaId)

        // Turning shuffle off restores play order [a, b, c, d], staying on "d" (index 3).
        sessionPlayer.shuffleModeEnabled = false
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("a", "b", "c", "d"), linearIds(sessionPlayer.currentTimeline))
        assertEquals(3, sessionPlayer.currentMediaItemIndex)
    }

    @Test
    fun unrelatedStateInvalidationsDoNotFireSpuriousTimelineChanges() {
        val base = FakeQueuePlayer(
            initial = listOf(item("a"), item("b"), item("c")),
            playOrder = intArrayOf(2, 0, 1),
        )
        val sessionPlayer = SessionQueuePlayer(base)
        sessionPlayer.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()

        var timelineEvents = 0
        sessionPlayer.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                timelineEvents++
            }
        })

        base.bumpUnrelatedState()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, timelineEvents)
    }

    @Test
    fun removingItemWhileShuffledRemovesUnderlyingBaseItem() {
        val base = FakeQueuePlayer(
            initial = listOf(item("a"), item("b"), item("c"), item("d")),
            playOrder = intArrayOf(2, 0, 3, 1),
        )
        val sessionPlayer = SessionQueuePlayer(base)
        sessionPlayer.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()

        // Display index 2 is "d" (base index 3).
        sessionPlayer.removeMediaItem(2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("a", "b", "c"), List(base.mediaItemCount) { base.getMediaItemAt(it).mediaId })
    }
}
