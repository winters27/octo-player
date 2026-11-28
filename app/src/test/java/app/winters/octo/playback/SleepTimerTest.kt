package app.winters.octo.playback

import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerTest {
    // Stands in for the player and remembers what the timer did to it. Its
    // queue edits are `feed` when given, else one first value and `edits`.
    private class FakePlayer(private val feed: Flow<Unit>? = null) : SleepTarget {
        val fades = mutableListOf<Float>()
        override var sleepFade = 1f
            set(value) {
                field = value
                fades += value
            }
        override var pauseAtEndOfSong = false
        override var currentKey: String? = "q:0"
        override var isBlending = false
        val entries = mutableSetOf("q:0", "q:1", "q:2", "q:3")
        var paused = false
        var listener: Player.Listener? = null

        // Queue edits the player does not show, and how often the timer
        // asked whether an entry is queued.
        val edits = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        var asked = 0

        override suspend fun hasEntry(key: String): Boolean {
            asked++
            return key in entries
        }

        override val queueEdits: Flow<Unit> get() = feed ?: merge(flowOf(Unit), edits)

        // The next song starts, for the given reason.
        fun moveTo(key: String, reason: Int) {
            currentKey = key
            listener?.onMediaItemTransition(null, reason)
        }

        override fun pause() {
            paused = true
        }

        override fun addListener(listener: Player.Listener) {
            this.listener = listener
        }

        override fun removeListener(listener: Player.Listener) {
            if (this.listener === listener) this.listener = null
        }
    }

    // A queue feed that follows Room's rule for a watched table: nothing is
    // seen before it starts, so a write made before that is its silent
    // baseline; once started it gives a first value only with
    // `emitInitialState`, then one for every later write.
    private class RoomRuleFeed(private val emitInitialState: Boolean) {
        val started = CompletableDeferred<Unit>()
        val writes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val flow: Flow<Unit> = flow {
            started.await()
            if (emitInitialState) emit(Unit)
            writes.collect { emit(it) }
        }
    }

    private fun TestScope.timerWith(player: FakePlayer) =
        SleepTimer({ testScheduler.currentTime }, backgroundScope).also { it.attach(player) }

    private fun TestScope.elapse(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun fadeIsFullUntilTheLastThirtySecondsThenFallsToSilence() {
        assertEquals(1f, sleepFade(60_000), 0f)
        assertEquals(1f, sleepFade(30_000), 0f)
        assertEquals(0.25f, sleepFade(15_000), 0.0001f)
        assertEquals(0f, sleepFade(0), 0f)
    }

    @Test
    fun countsDownThenPausesAndPutsTheVolumeBack() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.start(1)
        assertEquals(SleepState.Counting(60_000), timer.state.value)

        elapse(10_000)
        assertEquals(SleepState.Counting(50_000), timer.state.value)
        assertEquals(1f, player.sleepFade, 0f)
        assertFalse(player.paused)

        elapse(50_000)
        assertTrue(player.paused)
        assertEquals(SleepState.Off, timer.state.value)
        // Silent at the moment it pauses, then back to full.
        assertEquals(listOf(0f, 1f), player.fades.takeLast(2))
        assertEquals(1f, player.sleepFade, 0f)
    }

    @Test
    fun fadesThroughThePlayerOverTheLastThirtySeconds() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.start(1)
        elapse(30_000)
        assertEquals(SleepState.Counting(30_000), timer.state.value)
        assertEquals(1f, player.sleepFade, 0f)

        elapse(15_000)
        assertEquals(SleepState.Counting(15_000), timer.state.value)
        assertEquals(0.25f, player.sleepFade, 0.0001f)

        elapse(14_900)
        assertTrue(player.sleepFade < 0.0001f)
        assertFalse(player.paused)
    }

    @Test
    fun cancellingMidFadeRestoresTheVolume() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.start(1)
        elapse(45_000)
        assertEquals(0.25f, player.sleepFade, 0.0001f)

        timer.cancel()
        assertEquals(SleepState.Off, timer.state.value)
        assertEquals(1f, player.sleepFade, 0f)

        elapse(60_000)
        assertFalse(player.paused)
        assertEquals(1f, player.sleepFade, 0f)
    }

    @Test
    fun endOfSongIsClearedOnceThePlayerPausesThere() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startEndOfSong()
        assertEquals(SleepState.EndOfSong, timer.state.value)
        assertTrue(player.pauseAtEndOfSong)

        // A pause by hand leaves it waiting for the end of the song.
        player.listener?.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertTrue(player.pauseAtEndOfSong)

        player.listener?.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        assertFalse(player.pauseAtEndOfSong)
        assertEquals(SleepState.Off, timer.state.value)
    }

    @Test
    fun endOfSongIsClearedOnCancel() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startEndOfSong()
        timer.cancel()
        assertFalse(player.pauseAtEndOfSong)
        assertEquals(SleepState.Off, timer.state.value)
    }

    @Test
    fun aNewTimerReplacesTheOldOne() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.start(1)
        elapse(45_000)
        timer.start(5)
        assertEquals(SleepState.Counting(300_000), timer.state.value)
        assertEquals(1f, player.sleepFade, 0f)

        // The first timer's end passes without a pause.
        elapse(60_000)
        assertFalse(player.paused)
        assertEquals(SleepState.Counting(240_000), timer.state.value)

        timer.startEndOfSong()
        assertTrue(player.pauseAtEndOfSong)
        elapse(300_000)
        assertFalse(player.paused)
        assertEquals(SleepState.EndOfSong, timer.state.value)

        timer.start(1)
        assertFalse(player.pauseAtEndOfSong)
        assertEquals(SleepState.Counting(60_000), timer.state.value)
    }

    @Test
    fun extendingAddsTimeAndLiftsTheFade() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.start(1)
        elapse(45_000)
        assertEquals(0.25f, player.sleepFade, 0.0001f)

        timer.extend(5)
        assertEquals(SleepState.Counting(315_000), timer.state.value)
        assertEquals(1f, player.sleepFade, 0f)

        // The first timer's end passes without a pause.
        elapse(60_000)
        assertFalse(player.paused)
    }

    @Test
    fun extendingDoesNothingWithoutACountdown() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.extend(10)
        assertEquals(SleepState.Off, timer.state.value)
        timer.startEndOfSong()
        timer.extend(10)
        assertEquals(SleepState.EndOfSong, timer.state.value)
    }

    @Test
    fun countsSongsAsTheyEndAndStopsAfterTheLast() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startAfterSongs(3)
        assertEquals(SleepState.Songs(3), timer.state.value)
        assertFalse(player.pauseAtEndOfSong)

        // A skip does not count as a song played.
        player.moveTo("q:1", Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertEquals(SleepState.Songs(3), timer.state.value)

        player.moveTo("q:2", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(SleepState.Songs(2), timer.state.value)

        // A crossfade into the next song counts too.
        player.isBlending = true
        player.moveTo("q:3", Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        player.isBlending = false
        assertEquals(SleepState.EndOfSong, timer.state.value)
        assertTrue(player.pauseAtEndOfSong)

        player.listener?.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        assertEquals(SleepState.Off, timer.state.value)
        assertFalse(player.pauseAtEndOfSong)
    }

    @Test
    fun aNewQueueIsNotASongEnding() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startAfterSongs(2)
        player.moveTo("q:1", Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        assertEquals(SleepState.Songs(2), timer.state.value)
    }

    @Test
    fun oneSongIsTheEndOfThisSong() = runTest {
        val timer = timerWith(FakePlayer())
        timer.startAfterSongs(1)
        assertEquals(SleepState.EndOfSong, timer.state.value)
    }

    @Test
    fun stopsAfterAChosenSongOnceItPlays() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startAfter("q:2", "Song two")
        assertEquals(SleepState.AfterSong("q:2", "Song two"), timer.state.value)
        assertFalse(player.pauseAtEndOfSong)

        player.moveTo("q:1", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertFalse(player.pauseAtEndOfSong)
        // A pause at the end of a song that is not the chosen one leaves it waiting.
        player.listener?.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        assertEquals(SleepState.AfterSong("q:2", "Song two"), timer.state.value)

        player.moveTo("q:2", Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertTrue(player.pauseAtEndOfSong)

        player.listener?.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        assertEquals(SleepState.Off, timer.state.value)
        assertFalse(player.pauseAtEndOfSong)
    }

    @Test
    fun choosingTheSongOnNowIsTheEndOfThisSong() = runTest {
        val timer = timerWith(FakePlayer())
        timer.startAfter("q:0", "Song zero")
        assertEquals(SleepState.EndOfSong, timer.state.value)
    }

    @Test
    fun takingTheChosenSongOutOfTheQueueTurnsTheTimerOff() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startAfter("q:3", "Song three")
        player.entries -= "q:3"
        player.listener?.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        runCurrent()
        assertEquals(SleepState.Off, timer.state.value)
    }

    @Test
    fun detachingStopsTheTimerAndLetsGoOfThePlayer() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.start(1)
        elapse(45_000)
        timer.detach()
        assertEquals(SleepState.Off, timer.state.value)
        assertEquals(1f, player.sleepFade, 0f)
        assertNull(player.listener)
    }

    // Fails today: the timer asks only on a timeline change, so the queue
    // edit that took the song out goes unheard.
    @Test
    fun aChosenSongIsAskedAboutAtOnceOnTimelineChangesAndOnQueueEdits() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startAfter("q:3", "Song three")
        runCurrent()
        assertEquals("asked as the timer starts", 1, player.asked)

        player.listener?.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        runCurrent()
        assertEquals("asked on a timeline change", 2, player.asked)

        player.edits.emit(Unit)
        runCurrent()
        assertEquals("asked on a queue edit", 3, player.asked)
        assertEquals(SleepState.AfterSong("q:3", "Song three"), timer.state.value)

        // Taken out where the player does not show it: no timeline change.
        player.entries -= "q:3"
        player.edits.emit(Unit)
        runCurrent()
        assertEquals(SleepState.Off, timer.state.value)
    }

    // Fails today: there is no watching to stop (the counts only exist with
    // the change); it guards that a changed timer stops asking.
    @Test
    fun theTimerStopsAskingOnceItNoLongerWaitsForASong() = runTest {
        val player = FakePlayer()
        val timer = timerWith(player)

        timer.startAfter("q:3", "Song three")
        runCurrent()
        timer.startAfterSongs(2)
        runCurrent()
        val asked = player.asked
        player.edits.emit(Unit)
        player.listener?.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        runCurrent()
        assertEquals(asked, player.asked)
        assertEquals(SleepState.Songs(2), timer.state.value)
    }

    // Fails today: attaching while waiting for a song asks nothing, so a
    // song taken out before the service started keeps its timer.
    @Test
    fun attachingWhileWaitingForASongAsksAboutIt() = runTest {
        val timer = SleepTimer({ testScheduler.currentTime }, backgroundScope)
        timer.startAfter("q:3", "Song three")
        val player = FakePlayer()
        player.entries -= "q:3"
        timer.attach(player)
        runCurrent()
        assertEquals(1, player.asked)
        assertEquals(SleepState.Off, timer.state.value)
    }

    // Fails with the timer's own first ask (merging `flowOf(Unit)` beside
    // the feed): that ask runs before the removal and counts a second. With
    // a feed that gave no first value (Room's `emitInitialState = false`),
    // the removal would be the feed's silent baseline and the timer would
    // stay set; `QueueEditsFirstValueTest` pins that the window's feed gives
    // one.
    @Test
    fun aSongTakenOutBeforeTheQueueFeedStartsIsCaughtByItsFirstValue() = runTest {
        val feed = RoomRuleFeed(emitInitialState = true)
        val player = FakePlayer(feed.flow)
        val timer = timerWith(player)

        timer.startAfter("q:3", "Song three")
        runCurrent()
        // Taken out, and its write made, before the feed has started.
        player.entries -= "q:3"
        feed.writes.tryEmit(Unit)
        feed.started.complete(Unit)
        runCurrent()
        assertEquals(SleepState.Off, timer.state.value)
        assertEquals("asked once, after the removal", 1, player.asked)
    }
}
