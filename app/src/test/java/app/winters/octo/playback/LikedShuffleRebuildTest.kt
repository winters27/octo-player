package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.winters.octo.catalog.LikedTrackEntity
import app.winters.octo.sort.SongScope
import app.winters.octo.sort.SortList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

// Rebuilding on the local player removes and inserts in the same looper turn.
// Hold the song in place so that a natural transition cannot move the window.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class LikedShuffleRebuildTest {
    private val count = 650
    private val sizes = WindowSizes()
    private val rig = QueueRig(
        sizes = sizes,
        random = Random(17),
        localSources = PcmSources(List(count) { PcmSong("s$it", 1_000) }),
    )

    @After
    fun close() = rig.close()

    @Test
    fun toggleWithTheCurrentSongInTheMiddle() = toggleAt(325)

    @Test
    fun toggleNearTheStart() = toggleAt(648)

    @Test
    fun toggleNearTheEnd() = toggleAt(1)

    private fun toggleAt(song: Int) {
        val spec = ListSpec.Songs(SongScope.Liked, SortList.Liked.default)
        rig.db.songs(count)
        rig.run {
            rig.db.userDao().likeAll(List(count) { LikedTrackEntity("s$it", "", it.toLong() + 1) })
        }
        val current = "s$song"
        val session = SessionQueuePlayer(rig.player)
        assertTrue(rig.play(PlayRequest(spec, ListStart.Row(current, null), playWhenReady = false)).started)
        rig.joined()
        rig.until("the initial window is filled") { rig.window.windowed && !rig.window.stepping && rig.held().size > 1 }
        val likedOrder = (count - 1 downTo 0).map { "s$it" }
        for (shuffle in listOf(true, false)) {
            session.shuffleModeEnabled = shuffle
            rig.until("the rebuilt window is ready") { !rig.window.stepping }
            assertEquals(shuffle, session.shuffleModeEnabled)
            assertEquals(current, session.currentMediaItem?.mediaId)
            val order = rig.songs(if (shuffle) QueueOrder.Shuffle else QueueOrder.Play)
            if (shuffle) {
                assertEquals(current, order.first())
                assertEquals(likedOrder.toSet(), order.toSet())
                assertEquals(count, order.size)
            } else {
                assertEquals(likedOrder, order)
            }
            val timeline = session.currentTimeline
            val held = generateSequence(timeline.getFirstWindowIndex(shuffle)) { at ->
                timeline.getNextWindowIndex(at, Player.REPEAT_MODE_OFF, shuffle).takeUnless { it == C.INDEX_UNSET }
            }.map { session.getMediaItemAt(it).mediaId }.toList()
            val at = order.indexOf(current)
            assertEquals(order.subList(maxOf(0, at - sizes.behind), minOf(order.size, at + sizes.ahead + 1)), held)
        }
    }
}
