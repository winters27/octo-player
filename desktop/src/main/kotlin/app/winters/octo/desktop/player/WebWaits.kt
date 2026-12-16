// How long the desktop waits before trying a song from the web again after the server answered
// 429 (too busy fetching from the web). The audio engine reports the status but not the server's
// Retry-After, so the wait follows the server's own cooldown: a minute, doubling each time it is
// still busy, up to RETRY_AFTER_MAX_SECONDS, and back to a minute once a song from the web plays.
package app.winters.octo.desktop.player

import app.winters.octo.ui.imports.RETRY_AFTER_MAX_SECONDS

class WebWaits {
    private var waits = 0

    fun next(): Int {
        val seconds = (FIRST_WAIT_SECONDS shl waits.coerceAtMost(MAX_DOUBLINGS)).coerceAtMost(RETRY_AFTER_MAX_SECONDS)
        waits++
        return seconds
    }

    fun reset() {
        waits = 0
    }

    private companion object {
        const val FIRST_WAIT_SECONDS = 60
        const val MAX_DOUBLINGS = 4
    }
}
