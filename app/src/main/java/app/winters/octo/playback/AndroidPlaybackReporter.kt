package app.winters.octo.playback

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import app.winters.octo.subsonic.OCTO_PLAYBACK_REPORT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// What the signed-in server offers for playback reporting, detached from
// SessionRepository so unit tests can drive AndroidPlaybackReporter directly.
internal data class ReportSession<C>(
    val client: C,
    val sourceId: String,
    val extensions: Set<String>,
) {
    val supportsPlaybackReport: Boolean
        get() = "$OCTO_PLAYBACK_REPORT:1" in extensions
}

// Bridges Media3's Player.Listener callbacks (attached directly to OutputSwitch,
// never SessionQueuePlayer) to the shared PlaybackReports state machine and
// serial PlaybackReportSender.
internal class AndroidPlaybackReporter<C>(
    private val scope: CoroutineScope,
    private val currentItem: () -> MediaItem?,
    private val positionMs: () -> Long,
    private val isPlaying: () -> Boolean,
    private val speed: () -> Double,
    private val session: () -> ReportSession<C>?,
    private val fromAnotherServer: (StreamRef, String?) -> Boolean,
    private val restartCount: (String) -> Int,
    private val send: suspend (C, PlaybackReport) -> Boolean?,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val reportPlays: () -> Boolean = { true },
) : Player.Listener {
    private val lock = Any()
    private val reports = PlaybackReports()
    private val sender = PlaybackReportSender(
        scope = scope,
        nowMs = nowMs,
        send = send,
        onAnswer = { report, listening ->
            synchronized(lock) {
                reports.answer(report.mediaId, report.octoPlay, report.mayStopBeats, listening)
                rescheduleBeatLocked()
            }
        },
    )

    private var activeClient: C? = null
    private var restarting: Boolean = false
    private var pendingPreviousPosMs: Long? = null
    private var beatJob: Job? = null

    private data class EligiblePlay<C>(
        val client: C,
        val mediaId: String,
        val token: String,
    )

    private fun eligibleOf(item: MediaItem?): EligiblePlay<C>? {
        if (!reportPlays()) return null
        if (item == null || isRadio(item.mediaId)) return null
        val activeSession = session()?.takeIf { it.supportsPlaybackReport } ?: return null
        val uri = item.localConfiguration?.uri?.toString() ?: return null
        val ref = parseStreamUri(uri) ?: return null
        if (fromAnotherServer(ref, activeSession.sourceId)) return null
        val token = playTokenOf(ref, restartCount) ?: return null
        return EligiblePlay(activeSession.client, ref.serverId, token)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val now = nowMs()
        val pos = positionMs().coerceAtLeast(0L)
        val playing = isPlaying()
        val rate = speed()
        val target = eligibleOf(mediaItem)
        synchronized(lock) {
            val prevPos = pendingPreviousPosMs
            pendingPreviousPosMs = null
            if (target == null) {
                stopLocked(now, prevPos ?: pos, rate)
                return
            }
            val emitted = reports.track(
                nowMs = now,
                id = target.mediaId,
                token = target.token,
                positionMs = pos,
                soundPlaying = playing,
                rate = rate,
                previousPositionMs = prevPos,
            )
            dispatchTrackLocked(emitted, target.client)
            rescheduleBeatLocked()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        val now = nowMs()
        val pos = positionMs().coerceAtLeast(0L)
        val rate = speed()
        val target = if (isPlaying) eligibleOf(currentItem()) else null
        synchronized(lock) {
            if (isPlaying) {
                if (reports.current == null) {
                    if (target == null) return
                    val emitted = reports.track(
                        nowMs = now,
                        id = target.mediaId,
                        token = target.token,
                        positionMs = pos,
                        soundPlaying = true,
                        rate = rate,
                    )
                    dispatchTrackLocked(emitted, target.client)
                } else {
                    val client = activeClient ?: return
                    sender.enqueue(client, reports.sound(now, pos, rate))
                }
                rescheduleBeatLocked()
            } else if (!restarting) {
                val client = activeClient ?: return
                sender.enqueue(client, reports.pause(now, pos, rate))
                rescheduleBeatLocked()
            }
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_ENDED && playbackState != Player.STATE_IDLE) return
        val now = nowMs()
        val pos = positionMs().coerceAtLeast(0L)
        val rate = speed()
        synchronized(lock) {
            if (playbackState == Player.STATE_IDLE && restarting) return
            stopLocked(now, pos, rate)
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val switchedItem = oldPosition.mediaItemIndex != newPosition.mediaItemIndex ||
            oldPosition.mediaItem?.entryId != newPosition.mediaItem?.entryId
        if (switchedItem) {
            synchronized(lock) {
                pendingPreviousPosMs = oldPosition.positionMs.coerceAtLeast(0L)
            }
            return
        }
        if (reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
        val now = nowMs()
        val pos = newPosition.positionMs.coerceAtLeast(0L)
        val rate = speed()
        synchronized(lock) {
            if (restarting) return
            val client = activeClient ?: return
            sender.enqueue(client, reports.seek(now, pos, rate))
            rescheduleBeatLocked()
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        val now = nowMs()
        val pos = positionMs().coerceAtLeast(0L)
        val rate = playbackParameters.speed.toDouble()
        synchronized(lock) {
            val client = activeClient ?: return
            sender.enqueue(client, reports.rate(now, pos, rate))
            rescheduleBeatLocked()
        }
    }

    // Called right after `streams.restarted(entryId)` inside `restartFresh`.
    fun onRestart(item: MediaItem, startMs: Long = 0L, wasPlaying: Boolean = true) {
        val now = nowMs()
        val rate = speed()
        val pos = startMs.coerceAtLeast(0L)
        val target = eligibleOf(item)
        synchronized(lock) {
            if (target == null) {
                stopLocked(now, positionMs().coerceAtLeast(0L), rate)
                return
            }
            if (!wasPlaying) {
                stopLocked(now, pos, rate)
                return
            }
            activeClient = target.client
            sender.enqueue(target.client, reports.restart(now, target.mediaId, target.token, pos, rate))
            rescheduleBeatLocked()
        }
    }

    // Runs `block` while suppressing the transient STATE_IDLE, isPlaying(false),
    // and SEEK callbacks produced by `restartFresh` (never STATE_ENDED).
    inline fun <T> whileRestarting(block: () -> T): T {
        setRestarting(true)
        return try {
            block()
        } finally {
            setRestarting(false)
        }
    }

    @PublishedApi
    internal fun setRestarting(value: Boolean) {
        synchronized(lock) {
            restarting = value
        }
    }

    fun stop() {
        val now = nowMs()
        val pos = positionMs().coerceAtLeast(0L)
        val rate = speed()
        synchronized(lock) {
            stopLocked(now, pos, rate)
        }
    }

    fun release() {
        synchronized(lock) {
            beatJob?.cancel()
            beatJob = null
        }
    }

    private fun dispatchTrackLocked(emitted: List<PlaybackReport>, nextClient: C) {
        val previousClient = activeClient
        for (report in emitted) {
            val client = if (report.state == "stopped") previousClient ?: nextClient else nextClient
            sender.enqueue(client, report)
        }
        activeClient = nextClient
    }

    private fun stopLocked(now: Long, pos: Long, rate: Double) {
        val client = activeClient
        val emitted = reports.stop(now, pos, rate)
        if (client != null) {
            sender.enqueue(client, emitted)
        }
        activeClient = null
        pendingPreviousPosMs = null
        rescheduleBeatLocked()
    }

    private fun rescheduleBeatLocked() {
        beatJob?.cancel()
        val dueAt = reports.nextBeatAtMs()
        if (dueAt == null) {
            beatJob = null
            return
        }
        val waitMs = (dueAt - nowMs()).coerceAtLeast(0L)
        beatJob = scope.launch {
            delay(waitMs)
            onBeatDue()
        }
    }

    private fun onBeatDue() {
        val now = nowMs()
        val pos = positionMs().coerceAtLeast(0L)
        val rate = speed()
        synchronized(lock) {
            if (!reportPlays()) {
                stopLocked(now, pos, rate)
                return
            }
            val client = activeClient ?: return
            val emitted = reports.tick(now, pos, rate)
            sender.enqueue(client, emitted)
            rescheduleBeatLocked()
        }
    }
}
