package app.winters.octo.player

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import app.winters.octo.playback.NowPlaying
import app.winters.octo.ui.common.delayToNextTick
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

internal data class SeekAnnouncement(val songKey: Any?, val targetMs: Long, val seq: Long, val expiresAtMs: Long, val source: Any? = null)

@Stable
internal class SeekSync {
    private val listeners = LinkedHashSet<SeekHoldingLongState>()
    private var nextSeq = 0L
    val current = mutableStateOf<SeekAnnouncement?>(null)

    fun attach(state: SeekHoldingLongState) {
        listeners += state
        val recent = current.value ?: return
        if (recent.songKey == state.boundSongKey && state.syncSeq < recent.seq && SystemClock.uptimeMillis() < recent.expiresAtMs) {
            state.adoptRemote(state.convertFromPlayer(recent.targetMs), state.readSampleNow(), recent.seq, recent.expiresAtMs)
        }
    }

    fun detach(state: SeekHoldingLongState) {
        listeners -= state
    }

    fun announce(songKey: Any?, playerTargetMs: Long, source: Any? = null) {
        announceFrom(null, songKey, playerTargetMs, SystemClock.uptimeMillis() + SEEK_HOLD_MS, source)
    }

    fun announceFrom(
        source: SeekHoldingLongState?,
        songKey: Any?,
        playerTargetMs: Long,
        expiresAtMs: Long,
        sourceKey: Any? = source,
    ) {
        val seq = ++nextSeq
        val announcement = SeekAnnouncement(songKey, playerTargetMs, seq, expiresAtMs, sourceKey)
        current.value = announcement
        if (source != null) source.syncSeq = seq
        for (listener in listeners.toList()) {
            if (listener !== source && listener.boundSongKey == songKey) {
                listener.adoptRemote(listener.convertFromPlayer(playerTargetMs), listener.readSampleNow(), seq, expiresAtMs)
            }
        }
    }
}

internal val LocalSeekSync = staticCompositionLocalOf<SeekSync?> { null }

// How far into the song playback is. While music plays it is read on a
// frame, so progress glides instead of stepping, even on a short song.
// Reading it is cheap: the player works the position out locally. It is
// writable so a seek shows at once. Read it while drawing, not composing,
// so a moving line only redraws.
//
// `lengthPx` is how long the drawn line is, in pixels. A line that long
// only needs a new frame each time it moves half a pixel, so the position
// is read that often instead of on every frame; 0 reads it on every frame,
// for what moves faster than any line (the words being sung).
//
// `everyMs`, when set, reads it once each whole `everyMs` of the clock
// instead (`delayToNextTick`), for a small line that moves a pixel or two
// a second and so shares its frames with the other slow things on screen.
//
// While a `LocalFrameTicker` has frames coming (the player's moving
// background), the line steps on those frames, as often as it needs, so it
// adds no frames of its own.
@Composable
fun rememberPositionMs(
    now: NowPlaying,
    positionMs: () -> Long,
    lengthPx: Float = 0f,
    everyMs: Long = 0,
    timeEvents: Flow<Int>? = null,
    toPlayerMs: (Long) -> Long = { it },
    fromPlayerMs: (Long) -> Long = { it },
): MutableLongState {
    val songKey = now.entryId ?: now.trackId
    val currentSongKey by rememberUpdatedState(songKey)
    val currentPositionMs by rememberUpdatedState(positionMs)
    val currentToPlayer by rememberUpdatedState(toPlayerMs)
    val currentFromPlayer by rememberUpdatedState(fromPlayerMs)
    val seekSync = LocalSeekSync.current
    val currentSeekSync by rememberUpdatedState(seekSync)
    val position = remember {
        SeekHoldingLongState(
            initialValue = positionMs(),
            sampleNow = { currentPositionMs() },
            fromPlayer = { currentFromPlayer(it) },
        ).apply {
            boundSongKey = currentSongKey
            onSeekStarted = { self, target, expiresAtMs ->
                currentSeekSync?.announceFrom(self, currentSongKey, currentToPlayer(target), expiresAtMs)
            }
        }
    }
    position.boundSongKey = songKey
    DisposableEffect(seekSync, position) {
        seekSync?.attach(position)
        onDispose { seekSync?.detach(position) }
    }
    val length by rememberUpdatedState(lengthPx)
    val ticker = LocalFrameTicker.current
    val shared = ticker != null && ticker.running && everyMs == 0L
    LaunchedEffect(songKey) {
        position.reset(currentPositionMs())
    }
    LaunchedEffect(songKey, timeEvents) {
        val events = timeEvents ?: return@LaunchedEffect
        var skipInitial = events is StateFlow<*>
        events.collect {
            if (skipInitial) {
                skipInitial = false
                return@collect
            }
            position.sync(currentPositionMs(), fromDiscontinuity = true)
        }
    }
    LaunchedEffect(songKey, now.isPlaying, position.holdGeneration) {
        if (!now.isPlaying && position.isHolding) {
            val gen = position.holdGeneration
            val remaining = (position.holdUntilMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            delay(remaining + 16L)
            position.expireHold(gen, currentPositionMs())
        }
    }
    LaunchedEffect(songKey, now.isPlaying, now.durationMs, everyMs, shared) {
        position.sync(currentPositionMs())
        if (shared && now.isPlaying) {
            var last = 0L
            val stop = ticker.listen { nanos ->
                val stepNanos = progressStepMs(now.durationMs, length) * 1_000_000
                // A twentieth short, so a frame landing a hair early still counts.
                if (nanos - last >= stepNanos - stepNanos / 20) {
                    last = nanos
                    position.sync(currentPositionMs())
                }
            }
            try {
                awaitCancellation()
            } finally {
                stop()
            }
        }
        while (now.isPlaying) {
            if (everyMs > 0) {
                delayToNextTick(everyMs)
                withFrameMillis { position.sync(currentPositionMs()) }
                continue
            }
            withFrameMillis { position.sync(currentPositionMs()) }
            val step = progressStepMs(now.durationMs, length)
            if (step > 0) delay(step)
        }
    }
    return position
}

internal fun syncSamplePosition(state: MutableLongState, sample: Long) {
    if (state is SeekHoldingLongState) state.sync(sample) else state.longValue = sample
}

internal class SeekHoldingLongState(
    initialValue: Long,
    private val sampleNow: () -> Long = { initialValue },
    private val fromPlayer: (Long) -> Long = { it },
) : MutableLongState {
    private val backing = mutableLongStateOf(initialValue)
    private var seekOriginMs = -1L
    private var seekTargetMs = -1L
    var boundSongKey: Any? = null
    var syncSeq: Long = 0L
    var onSeekStarted: (SeekHoldingLongState, Long, Long) -> Unit = { _, _, _ -> }
    var holdUntilMs = 0L
        private set
    var holdGeneration by mutableIntStateOf(0)
        private set

    val isHolding: Boolean
        get() = seekTargetMs >= 0L

    fun readSampleNow(): Long = sampleNow()

    fun convertFromPlayer(playerMs: Long): Long = fromPlayer(playerMs)

    override var longValue: Long
        get() = backing.longValue
        set(value) {
            val expires = SystemClock.uptimeMillis() + SEEK_HOLD_MS
            armHold(value, sampleNow(), expires)
            onSeekStarted(this, value, expires)
        }

    fun adoptRemote(targetMs: Long, actualNowMs: Long, seq: Long, expiresAtMs: Long) {
        syncSeq = seq
        if (seekTargetMs == targetMs && backing.longValue == targetMs) return
        armHold(targetMs, actualNowMs, expiresAtMs)
    }

    private fun armHold(target: Long, origin: Long, expiresAtMs: Long) {
        seekOriginMs = origin
        seekTargetMs = target
        holdUntilMs = expiresAtMs
        backing.longValue = target
        holdGeneration++
    }

    fun sync(sample: Long, fromDiscontinuity: Boolean = false) {
        val target = seekTargetMs
        if (target >= 0L) {
            val delta = abs(target - seekOriginMs)
            val tol = when {
                fromDiscontinuity -> SEEK_SETTLE_TOLERANCE_MS
                delta > 20L -> minOf(SEEK_SETTLE_TOLERANCE_MS, maxOf(25L, delta / 3L))
                else -> SEEK_SETTLE_TOLERANCE_MS
            }
            val originMoved = sample != seekOriginMs || delta <= 10L
            val settled = abs(sample - target) <= tol && (fromDiscontinuity || originMoved)
            if (!settled && SystemClock.uptimeMillis() < holdUntilMs) return
            seekTargetMs = -1L
        }
        backing.longValue = sample
    }

    fun expireHold(generation: Int, sample: Long) {
        if (holdGeneration != generation) return
        seekTargetMs = -1L
        backing.longValue = sample
    }

    fun reset(sample: Long) {
        seekTargetMs = -1L
        backing.longValue = sample
    }

    override operator fun component1(): Long = longValue

    override operator fun component2(): (Long) -> Unit = { longValue = it }
}

private const val SEEK_HOLD_MS = 1_500L
private const val SEEK_SETTLE_TOLERANCE_MS = 400L

// The time a `durationMs` song takes to move a `lengthPx` line on by half a
// pixel, at most a second, or 0 when that is about a frame or less (or the
// line or song has no length), meaning every frame.
fun progressStepMs(durationMs: Long, lengthPx: Float): Long {
    if (durationMs <= 0 || lengthPx <= 0f) return 0
    val step = (durationMs / (lengthPx * 2f)).toLong()
    return if (step < EVERY_FRAME_BELOW_MS) 0 else step.coerceAtMost(MAX_STEP_MS)
}

private const val EVERY_FRAME_BELOW_MS = 16L
private const val MAX_STEP_MS = 1_000L

fun NowPlaying.fractionAt(positionMs: Long): Float =
    if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
