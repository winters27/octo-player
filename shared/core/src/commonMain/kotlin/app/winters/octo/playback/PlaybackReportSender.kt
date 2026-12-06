package app.winters.octo.playback

import app.winters.octo.subsonic.SubsonicClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Sends playback reports one HTTP request at a time in strict FIFO order.
//
// Holds a bounded FIFO of at most 16 state-change reports plus at most 1
// waiting beat slot:
// - Enqueueing any state-change report clears any unsent waiting beat, so a
//   stale beat can never land after `paused` or `stopped`.
// - State-change reports always drain before the waiting beat slot.
// - If the state-change FIFO is full at 16, the oldest queued state change
//   (and any waiting beat) is dropped before appending the new one.
// - Any report older than 30 seconds when its turn arrives is dropped unsent.
// - Each queued report captures the client at enqueue time and survives HTTP
//   or parsing failures without stopping the worker.
class PlaybackReportSender<C>(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    private val send: suspend (C, PlaybackReport) -> Boolean?,
    private val onAnswer: (PlaybackReport, Boolean) -> Unit,
) {
    private data class Queued<C>(
        val client: C,
        val report: PlaybackReport,
        val queuedAtMs: Long,
    )

    private val lock = Any()
    private val changes = ArrayDeque<Queued<C>>(MAX_QUEUED_CHANGES)
    private var waitingBeat: Queued<C>? = null
    private var worker: Job? = null

    fun enqueue(client: C, report: PlaybackReport) {
        synchronized(lock) {
            val item = Queued(client, report, nowMs())
            if (report.isBeat) {
                waitingBeat = item
            } else {
                waitingBeat = null
                if (changes.size >= MAX_QUEUED_CHANGES) {
                    changes.removeFirst()
                }
                changes.addLast(item)
            }
            if (worker?.isActive != true) {
                worker = scope.launch { drain() }
            }
        }
    }

    fun enqueue(client: C, reports: List<PlaybackReport>) {
        if (reports.isEmpty()) return
        for (report in reports) {
            enqueue(client, report)
        }
    }

    private suspend fun drain() {
        while (true) {
            val next = popNext() ?: return
            val listening = try {
                send(next.client, next.report)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (listening != null) {
                onAnswer(next.report, listening)
            }
        }
    }

    private fun popNext(): Queued<C>? = synchronized(lock) {
        val now = nowMs()
        while (changes.isNotEmpty()) {
            val head = changes.removeFirst()
            if (now - head.queuedAtMs <= MAX_STALE_MS) {
                return head
            }
        }
        val beat = waitingBeat
        if (beat != null) {
            waitingBeat = null
            if (now - beat.queuedAtMs <= MAX_STALE_MS) {
                return beat
            }
        }
        worker = null
        return null
    }

    companion object {
        const val MAX_QUEUED_CHANGES: Int = 16
        const val MAX_STALE_MS: Long = 30_000L

        fun forSubsonic(
            scope: CoroutineScope,
            nowMs: () -> Long,
            onAnswer: (PlaybackReport, Boolean) -> Unit,
        ): PlaybackReportSender<SubsonicClient> = PlaybackReportSender(
            scope = scope,
            nowMs = nowMs,
            send = { client, report ->
                client.reportPlayback(
                    mediaId = report.mediaId,
                    octoPlay = report.octoPlay,
                    state = report.state,
                    positionMs = report.positionMs,
                    playbackRate = report.rate,
                )
            },
            onAnswer = onAnswer,
        )
    }
}
