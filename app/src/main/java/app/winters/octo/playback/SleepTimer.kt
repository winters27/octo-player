package app.winters.octo.playback

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// What the sleep timer works on: the player, or a stand-in in tests.
interface SleepTarget {
    // Volume on top of any ducking: 1 is full, 0 is silent.
    var sleepFade: Float
    var pauseAtEndOfSong: Boolean

    // The queue entry playing now.
    val currentKey: String? get() = null

    // Whether a crossfade is under way, so a song change is the song ending.
    val isBlending: Boolean get() = false

    // Whether a queue entry is still in the queue. It may read the queue's
    // store, so it suspends; the timer asks on its own scope.
    suspend fun hasEntry(key: String): Boolean = true

    // Moves once as the timer starts watching, then whenever the queue may
    // have changed where the player does not show it: an entry taken out
    // past the player's items changes no timeline.
    val queueEdits: Flow<Unit> get() = flowOf(Unit)
    fun pause()
    fun addListener(listener: Player.Listener)
    fun removeListener(listener: Player.Listener)
}

// A song changed because the one before it ended, not by a skip or a new
// queue: on its own, on repeat, or through a crossfade.
private fun endedOnItsOwn(reason: Int, blending: Boolean): Boolean =
    reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
        reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ||
        (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && blending)

// Stops the music after a while, or at the end of the song. The service
// attaches its player; the app starts and cancels it. The clock is passed
// in so tests can run it on their own time.
@Singleton
class SleepTimer internal constructor(
    private val clock: () -> Long,
    private val scope: CoroutineScope,
) {
    @Inject constructor() : this(SystemClock::elapsedRealtime, MainScope())

    private val _state = MutableStateFlow<SleepState>(SleepState.Off)
    val state: StateFlow<SleepState> = _state

    private var target: SleepTarget? = null
    private var ticker: Job? = null
    private var endsAt = 0L

    // While a timer waits for one song: the asking, and the player's
    // timeline changes it hears, the latest kept.
    private var watch: Job? = null
    private val timelineTicks = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // A timer waiting on songs follows them: it counts songs as they end,
    // is done once the player pauses at the end of the last one, and goes
    // when the song it waits for leaves the queue.
    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val songEnded = !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
            if (songEnded && stopsAfterThisSong()) cancel()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val now = _state.value
            if (now is SleepState.Songs && endedOnItsOwn(reason, target?.isBlending == true)) {
                set(if (now.left <= 2) SleepState.EndOfSong else SleepState.Songs(now.left - 1))
            } else if (now is SleepState.AfterSong) {
                target?.let(::apply)
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            timelineTicks.tryEmit(Unit)
        }
    }

    fun attach(player: SleepTarget) {
        target = player
        player.addListener(listener)
        rewatch()
        apply(player)
    }

    // A running timer goes with the service: there is nothing left for it to stop.
    fun detach() {
        cancel()
        target?.removeListener(listener)
        target = null
    }

    // Replaces any timer that is already set.
    fun start(minutes: Int) = startFor(minutes * 60_000L)

    // A countdown of `ms`, as a timer carried over from another device keeps
    // the time it had left there.
    fun startFor(ms: Long) {
        ticker?.cancel()
        endsAt = clock() + ms.coerceAtLeast(0)
        val first = tick()
        ticker = scope.launch {
            var left = first
            while (left > 0) {
                delay(untilNextSleepTick(left))
                left = tick()
            }
        }
    }

    fun startEndOfSong() {
        ticker?.cancel()
        ticker = null
        set(SleepState.EndOfSong)
    }

    // Adds time to a running countdown, lifting any fade already begun.
    fun extend(minutes: Int) {
        if (_state.value !is SleepState.Counting) return
        endsAt += minutes * 60_000L
        tick()
    }

    // Stops once this many songs have ended, the one playing included.
    fun startAfterSongs(count: Int) {
        if (count <= 1) return startEndOfSong()
        ticker?.cancel()
        ticker = null
        set(SleepState.Songs(count))
    }

    // Stops once one song in the queue has ended: `key` is its queue entry.
    fun startAfter(key: String, title: String) {
        if (key == target?.currentKey) return startEndOfSong()
        ticker?.cancel()
        ticker = null
        set(SleepState.AfterSong(key, title))
    }

    // Also puts the volume back and stops pausing at the end of the song.
    fun cancel() {
        ticker?.cancel()
        ticker = null
        set(SleepState.Off)
    }

    // Moves the countdown and the fade along; at zero, pauses and turns off.
    private fun tick(): Long {
        val remaining = (endsAt - clock()).coerceAtLeast(0)
        set(SleepState.Counting(remaining))
        if (remaining == 0L) {
            target?.pause()
            cancel()
        }
        return remaining
    }

    private fun set(state: SleepState) {
        _state.value = state
        rewatch()
        target?.let(::apply)
    }

    // While the timer waits for one song, that song is asked about on the
    // queue's first value (the player's queue edits start with one), on
    // every timeline change and on every queue edit, a burst asked once,
    // and the timer goes when the queue no longer holds it. Any other state,
    // or no player, ends the asking. The state is read again after the
    // answer, which may come after the timer changed.
    private fun rewatch() {
        watch?.cancel()
        watch = null
        val after = _state.value as? SleepState.AfterSong ?: return
        val on = target ?: return
        watch = scope.launch {
            merge(timelineTicks, on.queueEdits).conflate().collect {
                if (_state.value == after && !on.hasEntry(after.key) && _state.value == after) this@SleepTimer.cancel()
            }
        }
    }

    private fun apply(player: SleepTarget) {
        val now = _state.value
        player.sleepFade = if (now is SleepState.Counting) sleepFade(now.remainingMs) else 1f
        player.pauseAtEndOfSong = stopsAfterThisSong()
    }

    // Whether the song playing now is the last one before stopping.
    private fun stopsAfterThisSong(): Boolean {
        val now = _state.value
        return now == SleepState.EndOfSong || (now is SleepState.AfterSong && now.key == target?.currentKey)
    }
}
