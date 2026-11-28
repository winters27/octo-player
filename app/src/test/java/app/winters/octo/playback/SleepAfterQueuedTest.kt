package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// "Stop after this song" on a row of Up next follows the queue Room keeps,
// not the songs the player holds: a row past them keeps its timer as songs
// change, and taking it out of the queue anywhere turns the timer off,
// also when the row's song left the player long ago.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class SleepAfterQueuedTest {
    private val rig = QueueRig()
    private val timer = SleepTimer({ 0L }, rig.scope).also { it.attach(rig.player) }

    // Timeline changes of the session's player, to wait until the window
    // stops moving before a timer is set.
    private var windowChanges = 0

    init {
        rig.player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                windowChanges++
            }
        })
    }

    @After
    fun close() {
        timer.detach()
        rig.close()
    }

    // Waits until a settle of the rig moves the window no more.
    private fun stillWindow() = rig.until("the window is still") {
        val seen = windowChanges
        rig.settle()
        windowChanges == seen
    }

    // A thousand songs on one album, played from the first as a big list,
    // so the player holds a window of them and Room the rest.
    private fun playThousand() {
        rig.db.songs(1_000)
        rig.play(PlayRequest(ListSpec.Album("al", withFinds = false), ListStart.Row("s0", null), shownOverWindow = true))
        rig.joined()
        rig.settle()
        stillWindow()
    }

    // The thousand songs, then 700 more added at the end and written whole.
    private fun withBigAdd(): Added {
        rig.db.songs(700, album = "other", prefix = "o")
        playThousand()
        val added = rig.run { rig.window.addList(ListSpec.Album("other", withFinds = false), next = false, source = null) }!!
        rig.joined()
        rig.settle()
        stillWindow()
        assertNull("the row is past the player's songs", rig.window.indexOf(entryOfSong("o300")))
        return added
    }

    // The thousand songs, twelve of them played, so a trim took the first
    // out of the player.
    private fun pastTheFirst(): Long {
        playThousand()
        val first = entryOfSong("s0")
        repeat(12) { rig.next() }
        rig.settle()
        stillWindow()
        assertNull("a trim took the first song out of the player", rig.window.indexOf(first))
        return first
    }

    // The row of a song in the queue in use, read on the store's worker.
    private fun entryOfSong(song: String): Long = rig.rows().first { it.trackId == song }.entry

    private fun waitFor(entry: Long, title: String) {
        timer.startAfter(entryKey(entry), title)
        rig.settle()
        assertEquals("the timer waits for $title", SleepState.AfterSong(entryKey(entry), title), timer.state.value)
    }

    private fun offOnce(what: String) = rig.until("the timer is off once $what") { timer.state.value == SleepState.Off }

    // Fails today: the row was never in the player, so the first timeline
    // change asks the player and the timer goes.
    @Test
    fun aTimerOnARowPastThePlayersSongsSurvivesSongChanges() {
        playThousand()
        val entry = entryOfSong("s600")
        assertNull("the row is past the player's songs", rig.window.indexOf(entry))
        var moved = 0
        rig.player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                moved++
            }
        })
        waitFor(entry, "s600")
        repeat(10) { rig.next() }
        rig.settle()
        assertTrue("the window moved as songs changed", moved > 0)
        assertEquals(SleepState.AfterSong(entryKey(entry), "s600"), timer.state.value)
    }

    // Fails today: taking out a row past the player changes no timeline,
    // so nothing asks and the timer stays.
    @Test
    fun takingThatRowOutTurnsTheTimerOff() {
        playThousand()
        val entry = entryOfSong("s600")
        waitFor(entry, "s600")
        rig.window.removeEntries(listOf(entry))
        offOnce("its row was taken out")
    }

    // Fails today: the set of rows a trim took keeps the old entry, so the
    // new queue still "holds" it.
    @Test
    fun playingAnotherListTurnsOffATimerOnARowTheWindowLetGo() {
        rig.db.songs(1, album = "x", prefix = "x")
        val first = pastTheFirst()
        waitFor(first, "s0")
        rig.play(PlayRequest(ListSpec.Ids(listOf("x0")), null))
        offOnce("another list played")
    }

    // Fails today: removing a list past the player changes no timeline.
    @Test
    fun removingTheRowsListTurnsTheTimerOff() {
        val added = withBigAdd()
        waitFor(entryOfSong("o300"), "o300")
        rig.window.removeList(added.listId)
        offOnce("its list was taken out")
    }

    // Fails today: removing a song past the player changes no timeline.
    @Test
    fun removingTheRowsSongTurnsTheTimerOff() {
        withBigAdd()
        waitFor(entryOfSong("o300"), "o300")
        rig.run { rig.window.removeSongs(setOf("o300")) }
        offOnce("its song was taken out")
    }

    // Fails today: the trimmed row is in the set of rows a trim took, so
    // the timeline change of Remove played still finds it.
    @Test
    fun removePlayedBelowTheRowTurnsTheTimerOff() {
        val first = pastTheFirst()
        waitFor(first, "s0")
        rig.run { rig.window.removePlayed() }
        offOnce("Remove played took it")
    }

    // Fails today: the added row is neither in the player nor in the set of
    // rows a trim took, so the join's timeline change turns the timer off.
    @Test
    fun aRowAddedWhileAListIsWrittenKeepsItsTimerUntilTheJoinSettlesIt() {
        rig.db.songs(700, album = "other", prefix = "o")
        rig.db.songs(1, album = "x", prefix = "x")
        playThousand()
        // The big add stops before its second page until the test lets it on.
        val gate = CompletableDeferred<Unit>()
        rig.builds.buildHooks = object : BuildHooks() {
            override suspend fun beforePage(listId: Long, page: Int) {
                if (page >= 1) gate.await()
            }
        }
        val big = rig.run { rig.window.addList(ListSpec.Album("other", withFinds = false), next = false, source = null) }!!
        rig.settle()
        assertTrue("the big add is still being written", big.building)
        val small = rig.run { rig.window.addList(ListSpec.Ids(listOf("x0")), next = false, source = null) }!!
        rig.settle()
        val entry = entryOf(small.listId, 0)
        assertNull("the small add is not in the player", rig.window.indexOf(entry))
        stillWindow()
        waitFor(entry, "x0")
        gate.complete(Unit)
        rig.joined()
        rig.settle()
        assertEquals("kept once the join wrote its row", SleepState.AfterSong(entryKey(entry), "x0"), timer.state.value)
        rig.window.removeEntries(listOf(entry))
        offOnce("the joined row was taken out")
    }
}
