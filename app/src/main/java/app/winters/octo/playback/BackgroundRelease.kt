package app.winters.octo.playback

// How long a connection behind the screen waits after the last thing asked
// of the service, or answered by it, before it lets go.
const val BACKGROUND_SETTLE_MS = 5_000L

// When the app's connection to the playback service lets go: never while
// the app is in front, never while an answer is still to come, otherwise
// once `settleMs` has passed since the last thing asked or answered, and at
// once when nothing was. Times are the caller's clock, in milliseconds.
class BackgroundRelease(var settleMs: Long = BACKGROUND_SETTLE_MS) {
    var inFront = false
    private var open = 0
    private var lastAt: Long? = null

    // Something was asked of the service at `now`.
    fun acted(now: Long) {
        lastAt = now
    }

    // An answer is now to come.
    fun started() {
        open++
    }

    // A command's answer came at `now`: the settle time starts again.
    fun answered(now: Long) {
        if (open > 0) open--
        lastAt = now
    }

    // An answer that starts no settle time came: the connection itself.
    fun finished() {
        if (open > 0) open--
    }

    // When to let go, or null for not now.
    fun dueAt(now: Long): Long? {
        if (inFront || open > 0) return null
        val last = lastAt ?: return now
        return maxOf(now, last + settleMs)
    }
}
