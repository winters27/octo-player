package app.winters.octo.playback

// A single playback report ready to send to an Octo server's `reportPlayback`
// endpoint (marked with `octoBeats=1`). `mayStopBeats` is false for `starting`
// and any report sent before the play's first `playing`, so a late
// `octoListening: false` on `starting` cannot silence beats once audio begins.
data class PlaybackReport(
    val mediaId: String,
    val octoPlay: String,
    val state: String,
    val positionMs: Long,
    val rate: Double,
    val mayStopBeats: Boolean,
    val isBeat: Boolean = false,
)

// The song and play token `PlaybackReports` is currently tracking.
data class ActivePlay(
    val id: String,
    val token: String,
)

// Pure 3-state machine shared by Android and Desktop (and mirrored in Swift
// OctoKit against fixtures/playback-reports.json). Every event takes a
// monotonic `nowMs` from one clock so beat deadlines and tests stay exact.
class PlaybackReports {
    enum class PlayState(val wire: String) {
        Starting("starting"),
        Playing("playing"),
        Paused("paused"),
    }

    var current: ActivePlay? = null
        private set

    private var playState: PlayState = PlayState.Starting
    private var listening: Boolean = false
    private var playingSent: Boolean = false
    private var lastSentAtMs: Long = 0L
    private var lastPositionMs: Long = 0L
    private var lastRate: Double = 1.0

    // Monotonic timestamp (ms) when the next 10-second `tick` beat is due, or
    // null when no beat should be scheduled (stopped, starting, paused, or the
    // server already answered `octoListening: false` on a `mayStopBeats` call).
    fun nextBeatAtMs(): Long? =
        if (current != null && playState == PlayState.Playing && listening) {
            lastSentAtMs + BEAT_INTERVAL_MS
        } else {
            null
        }

    fun track(
        nowMs: Long,
        id: String,
        token: String,
        positionMs: Long,
        soundPlaying: Boolean,
        rate: Double = 1.0,
        previousPositionMs: Long? = null,
    ): List<PlaybackReport> {
        val active = current
        if (active != null && active.id == id && active.token == token) {
            // Same play (Repeat One loop, local<->cast handoff, metadata refresh):
            // never emit `stopped` or `starting`, and keep `listening` unchanged.
            return if (soundPlaying) {
                playState = PlayState.Playing
                playingSent = true
                listOf(emit(nowMs, id, token, PlayState.Playing.wire, positionMs, rate, mayStopBeats = true))
            } else if (playState == PlayState.Playing) {
                playState = PlayState.Paused
                listOf(emit(nowMs, id, token, PlayState.Paused.wire, positionMs, rate, mayStopBeats = playingSent))
            } else {
                listOf(emit(nowMs, id, token, playState.wire, positionMs, rate, mayStopBeats = playingSent))
            }
        }

        val out = ArrayList<PlaybackReport>(3)
        if (active != null) {
            out += emit(
                nowMs = nowMs,
                id = active.id,
                token = active.token,
                state = "stopped",
                positionMs = previousPositionMs ?: lastPositionMs,
                rate = lastRate,
                mayStopBeats = playingSent,
            )
        }
        current = ActivePlay(id, token)
        playState = if (soundPlaying) PlayState.Playing else PlayState.Starting
        listening = true
        playingSent = soundPlaying
        out += emit(nowMs, id, token, PlayState.Starting.wire, positionMs, rate, mayStopBeats = false)
        if (soundPlaying) {
            out += emit(nowMs, id, token, PlayState.Playing.wire, positionMs, rate, mayStopBeats = true)
        }
        return out
    }

    // Same song restarted in place (e.g. picking another stream version):
    // switches to the new token without emitting `stopped` for the old token,
    // resets to `Starting` so no beats fire while buffering, and emits `starting`.
    fun restart(
        nowMs: Long,
        id: String,
        newToken: String,
        positionMs: Long,
        rate: Double = 1.0,
    ): List<PlaybackReport> {
        current = ActivePlay(id, newToken)
        playState = PlayState.Starting
        listening = true
        playingSent = false
        return listOf(emit(nowMs, id, newToken, PlayState.Starting.wire, positionMs, rate, mayStopBeats = false))
    }

    fun sound(nowMs: Long, positionMs: Long, rate: Double = 1.0): List<PlaybackReport> {
        val active = current ?: return emptyList()
        if (playState == PlayState.Playing) return emptyList()
        playState = PlayState.Playing
        playingSent = true
        return listOf(emit(nowMs, active.id, active.token, PlayState.Playing.wire, positionMs, rate, mayStopBeats = true))
    }

    fun pause(nowMs: Long, positionMs: Long, rate: Double = 1.0): List<PlaybackReport> {
        val active = current ?: return emptyList()
        if (playState != PlayState.Playing) return emptyList()
        playState = PlayState.Paused
        return listOf(emit(nowMs, active.id, active.token, PlayState.Paused.wire, positionMs, rate, mayStopBeats = playingSent))
    }

    fun seek(nowMs: Long, positionMs: Long, rate: Double = 1.0): List<PlaybackReport> {
        val active = current ?: return emptyList()
        return listOf(emit(nowMs, active.id, active.token, playState.wire, positionMs, rate, mayStopBeats = playingSent))
    }

    fun rate(nowMs: Long, positionMs: Long, rate: Double): List<PlaybackReport> {
        val active = current ?: return emptyList()
        val clean = sanitizeRate(rate)
        if (playState != PlayState.Playing || clean == lastRate) return emptyList()
        return listOf(emit(nowMs, active.id, active.token, PlayState.Playing.wire, positionMs, clean, mayStopBeats = true))
    }

    fun tick(nowMs: Long, positionMs: Long, rate: Double = 1.0): List<PlaybackReport> {
        val active = current ?: return emptyList()
        if (playState != PlayState.Playing || !listening) return emptyList()
        if (nowMs - lastSentAtMs < BEAT_INTERVAL_MS) return emptyList()
        return listOf(
            emit(
                nowMs = nowMs,
                id = active.id,
                token = active.token,
                state = PlayState.Playing.wire,
                positionMs = positionMs,
                rate = rate,
                mayStopBeats = true,
                isBeat = true,
            ),
        )
    }

    fun stop(nowMs: Long, positionMs: Long, rate: Double = 1.0): List<PlaybackReport> {
        val active = current ?: return emptyList()
        val report = emit(nowMs, active.id, active.token, "stopped", positionMs, rate, mayStopBeats = playingSent)
        current = null
        playState = PlayState.Starting
        playingSent = false
        listening = false
        return listOf(report)
    }

    fun answer(id: String, token: String, mayStopBeats: Boolean, listening: Boolean) {
        val active = current ?: return
        if (active.id == id && active.token == token && mayStopBeats && !listening) {
            this.listening = false
        }
    }

    private fun emit(
        nowMs: Long,
        id: String,
        token: String,
        state: String,
        positionMs: Long,
        rate: Double,
        mayStopBeats: Boolean,
        isBeat: Boolean = false,
    ): PlaybackReport {
        val pos = positionMs.coerceAtLeast(0L)
        val cleanRate = sanitizeRate(rate)
        lastSentAtMs = nowMs
        lastPositionMs = pos
        lastRate = cleanRate
        return PlaybackReport(
            mediaId = id,
            octoPlay = token,
            state = state,
            positionMs = pos,
            rate = cleanRate,
            mayStopBeats = mayStopBeats,
            isBeat = isBeat,
        )
    }

    companion object {
        const val BEAT_INTERVAL_MS: Long = 10_000L

        private fun sanitizeRate(rate: Double): Double =
            if (rate.isFinite() && rate > 0.0) rate else 1.0

        // True when `nextToken` is a version-pick restart of `previousToken`
        // (same `<entryId>` prefix before the last `.` and higher restart count).
        fun isRestartToken(previousToken: String, nextToken: String): Boolean {
            val prevDot = previousToken.lastIndexOf('.')
            val nextDot = nextToken.lastIndexOf('.')
            if (prevDot <= 0 || nextDot <= 0) return false
            if (previousToken.substring(0, prevDot) != nextToken.substring(0, nextDot)) return false
            val prevCount = previousToken.substring(prevDot + 1).toIntOrNull() ?: return false
            val nextCount = nextToken.substring(nextDot + 1).toIntOrNull() ?: return false
            return nextCount > prevCount
        }
    }
}
