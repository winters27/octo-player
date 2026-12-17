// Where another device's song is now, read on this device's monotonic clock: the server's last
// word on its position becomes an anchor, and progress runs from there at the device's rate.
// A wall clock that jumps (sleep, a changed time zone, NTP) never moves the bar.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectTrackKind

data class ConnectAnchor(val positionMs: Long, val monoMs: Long)

object ConnectClock {
    const val SEEK_SETTLE_MS = 1_500L

    private fun moving(device: ConnectDevice): Boolean =
        device.playing && !device.buffering && device.online && device.current?.kind != ConnectTrackKind.RADIO

    /** The anchor for [device] as a view that the server stamped [serverNowMs] arrived at [monoMs]. */
    fun anchorFor(device: ConnectDevice, serverNowMs: Long, monoMs: Long): ConnectAnchor {
        val age = (serverNowMs - device.updatedAtServerMs).coerceAtLeast(0)
        val running = device.playing && !device.buffering && device.current?.kind != ConnectTrackKind.RADIO
        val ahead = if (running) (age * rate(device)).toLong() else 0L
        return ConnectAnchor(device.positionMs + ahead, monoMs)
    }

    /** The position now, never past the song's end and never below zero. */
    fun positionAt(device: ConnectDevice, anchor: ConnectAnchor?, monoMs: Long): Long {
        if (anchor == null) return 0
        val elapsed = if (moving(device)) ((monoMs - anchor.monoMs).coerceAtLeast(0) * rate(device)).toLong() else 0L
        val raw = anchor.positionMs + elapsed
        val duration = device.current?.durationMs ?: 0
        return (if (duration > 0) raw.coerceAtMost(duration) else raw).coerceAtLeast(0)
    }

    private fun rate(device: ConnectDevice): Double =
        device.playbackRate.toDouble().takeIf { it.isFinite() && it > 0.0 } ?: 1.0
}

/** A seek this device asked for, shown until the device reports past it or [ConnectClock.SEEK_SETTLE_MS] pass. */
data class SeekHold(val positionMs: Long, val atMonoMs: Long, val revision: Long) {
    fun settled(device: ConnectDevice, monoMs: Long): Boolean =
        device.revision > revision || monoMs - atMonoMs > ConnectClock.SEEK_SETTLE_MS

    fun positionAt(device: ConnectDevice, monoMs: Long): Long {
        val rate = device.playbackRate.toDouble().takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        return positionMs + if (device.playing) ((monoMs - atMonoMs).coerceAtLeast(0) * rate).toLong() else 0L
    }
}

/** A queue cut to what a report carries: ids around the current song, and titled rows close to it. */
data class QueueWindow(
    val count: Int,
    val offset: Int,
    val ids: List<String>,
    val rowsFirst: Int,
    val rowsCount: Int,
) {
    companion object {
        const val IDS_MAX = 400
        const val KEEP_BEFORE = 50
        const val ROWS_BEFORE = 5
        const val ROWS_MAX = 40

        fun of(ids: List<String>, index: Int): QueueWindow {
            val count = ids.size
            val at = index.coerceAtLeast(0)
            val offset = if (count > IDS_MAX) (at - KEEP_BEFORE).coerceIn(0, count - IDS_MAX) else 0
            val first = (at - ROWS_BEFORE).coerceAtLeast(0).coerceAtMost(count)
            return QueueWindow(
                count = count,
                offset = offset,
                ids = ids.subList(offset, (offset + IDS_MAX).coerceAtMost(count)),
                rowsFirst = first,
                rowsCount = (count - first).coerceAtMost(ROWS_MAX),
            )
        }

        /** A list to send to another device: at most [IDS_MAX] ids around [start], and where [start] lands in them. */
        fun around(ids: List<String>, start: Int): Pair<List<String>, Int> {
            if (ids.isEmpty()) return emptyList<String>() to 0
            val at = start.coerceIn(0, ids.size - 1)
            val offset = (at - KEEP_BEFORE).coerceIn(0, (ids.size - IDS_MAX).coerceAtLeast(0))
            val slice = ids.subList(offset, (offset + IDS_MAX).coerceAtMost(ids.size))
            return slice to (at - offset)
        }
    }
}
