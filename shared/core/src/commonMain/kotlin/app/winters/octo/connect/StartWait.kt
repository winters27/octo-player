// How long a start here is waited on, the same on the desktop and the phone: a move from a server
// that names when it gives up is waited on until just before then while it makes progress, a
// take-here planned for this device for 30 s, and a move from an older server as before (inside
// its expiry). While such a move starts, the server hears every 2 s, from its arrival, that it
// goes on; a reply that the move expired stops it.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectAckReply
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectLoadTransfer
import kotlinx.coroutines.delay

object StartWait {
    const val PROGRESS_EVERY_MS = 2_000L
    const val IDLE_FAILS_MS = 2_000L
    const val GIVE_UP_MARGIN_MS = 300L
    const val LOCAL_GIVE_UP_MS = 30_000L
    const val STARTING_WORDS_MS = 3_000L

    /**
     * How long [load] may wait for sound from its arrival: until [GIVE_UP_MARGIN_MS] before the
     * server's give-up time when it names one (never more than [LOCAL_GIVE_UP_MS] plus the
     * margin), [localMs] for a take-here planned here, else [oldBoundMs] inside the move's expiry.
     */
    fun waitMs(load: ConnectLoadTransfer, fromCommand: Boolean, serverNowMs: Long, oldBoundMs: Long, localMs: Long = LOCAL_GIVE_UP_MS): Long {
        if (!fromCommand) return localMs
        load.giveUpAtServerMs?.let { return (it - GIVE_UP_MARGIN_MS - serverNowMs).coerceIn(0, LOCAL_GIVE_UP_MS + GIVE_UP_MARGIN_MS) }
        val expires = load.expiresAtServerMs ?: return oldBoundMs
        return minOf(oldBoundMs, expires - serverNowMs - GIVE_UP_MARGIN_MS).coerceAtLeast(0)
    }

    /** Whether the server hears that [load] is still starting: a move that plays, from a server that names its give-up time. */
    fun pings(load: ConnectLoadTransfer, fromCommand: Boolean): Boolean = fromCommand && load.play && load.giveUpAtServerMs != null

    /**
     * Sends [send] now and every [PROGRESS_EVERY_MS] until cancelled. A reply that the move expired
     * runs [expired] once and ends the pings; any other reply, unknown_command included, changes
     * nothing.
     */
    suspend fun ping(send: suspend () -> ConnectAckReply?, expired: suspend () -> Unit) {
        while (true) {
            if (send()?.errorCode == ConnectErrorCode.TRANSFER_EXPIRED) {
                expired()
                return
            }
            delay(PROGRESS_EVERY_MS)
        }
    }
}
