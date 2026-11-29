package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// While a timer waits for a song past the player's items and nothing
// changes, the queue is asked about it once: watching wakes on edits only,
// never on its own reads or on the values its flows start with.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class SleepCheckOnceTest {
    // The session's player, counting how often the timer asks it.
    private class Counting(private val to: SleepTarget) : SleepTarget by to {
        var asked = 0

        override suspend fun hasEntry(key: String): Boolean {
            asked++
            return to.hasEntry(key)
        }
    }

    private val rig = QueueRig()
    private val target = Counting(rig.player)
    private val timer = SleepTimer({ 0L }, rig.scope).also { it.attach(target) }

    @After
    fun close() {
        timer.detach()
        rig.close()
    }

    @Test
    fun aWaitingTimerAsksOnceWhileNothingChanges() {
        rig.db.songs(1_000)
        rig.play(PlayRequest(ListSpec.Album("al", withFinds = false), ListStart.Row("s0", null), shownOverWindow = true))
        rig.joined()
        rig.settle()
        // The window's top-ups and trims after the join end first, and so do
        // Room's reports of the join's own writes to the queue's tables, which
        // come on Room's thread after the store is idle: a timeline change or
        // a table report while the timer waits is an ask of its own.
        var changes = 0
        rig.player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                changes++
            }
        })
        var reports = 0
        val tables = rig.scope.launch {
            rig.db.invalidationTracker.createFlow("queue_entry", "queue_account", "queue_list", emitInitialState = false).collect { reports++ }
        }
        // Still means two rounds in a row with nothing new, each settling the
        // store and making Room check its tables on this thread, so a report
        // of the join's writes comes inside a round, never after the wait.
        var quiet = 0
        rig.until("the window and the queue's tables are still") {
            val seen = changes
            val reported = reports
            rig.settle()
            rig.db.invalidationTracker.refreshVersionsSync()
            rig.settle()
            quiet = if (changes == seen && reports == reported) quiet + 1 else 0
            quiet >= 2
        }
        val entry = rig.rows().first { it.trackId == "s30" }.entry
        assertNull("the row is past the player's songs", rig.window.indexOf(entry))
        timer.startAfter(entryKey(entry), "s30")
        // Room's first value comes on Room's own thread: the first ask is
        // awaited, then the rig settles with nothing changing.
        rig.until("the first ask") { target.asked >= 1 }
        rig.settle()
        rig.settle()
        assertEquals(SleepState.AfterSong(entryKey(entry), "s30"), timer.state.value)
        assertEquals("asks while nothing changed", 1, target.asked)
        tables.cancel()
    }
}
