// A car's own start of the music as it connects, decided where play reaches the player: a play
// the car asks for within a few seconds of connecting holds (the music stays ready and paused)
// while music plays on another device, and otherwise goes ahead as a start nobody pressed, which
// never pauses another device. Any other play is a person's.
package app.winters.octo.playback

import android.os.SystemClock
import androidx.media3.session.MediaSession

/** How long after a car connects a play it asks for counts as its own start. */
internal const val CAR_AUTOPLAY_MS = 5_000L

/** How long a car's start waits to reach the player before it is forgotten. */
internal const val SYSTEM_START_MS = 3_000L

internal class CarAutoplay(
    private val isCar: (MediaSession.ControllerInfo) -> Boolean,
    private val holds: () -> Boolean,
    private val started: () -> Unit,
    private val log: (String) -> Unit,
    private val monoNow: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var carConnectedAtMs: Long? = null
    private var systemStartUntilMs: Long? = null

    /** A car connected now. */
    fun carConnected() {
        carConnectedAtMs = monoNow()
    }

    /** Whether a play asked for by [controller] goes on to the player. */
    fun beforeLocalPlay(controller: MediaSession.ControllerInfo?): Boolean {
        val connectedAt = carConnectedAtMs
        if (controller == null || !isCar(controller) || connectedAt == null || monoNow() - connectedAt > CAR_AUTOPLAY_MS) return true
        if (holds()) {
            log("resumption: car ${controller.packageName} held")
            return false
        }
        started()
        systemStartUntilMs = monoNow() + SYSTEM_START_MS
        return true
    }

    /** Whether a play that just reached the player was a car's own start, which is never a person's. */
    fun systemStarted(): Boolean {
        val until = systemStartUntilMs ?: return false
        systemStartUntilMs = null
        return monoNow() <= until
    }
}
