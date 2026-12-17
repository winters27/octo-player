// This phone's own player as Octo Connect sees it: what it plays, in the words the other devices
// read (server song ids), and what another device may ask of it. The playback service offers it
// while it runs; tests stand in for it.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectRepeat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

data class PhoneNow(
    val loaded: Boolean = false,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val readAtMs: Long = 0,
    val speed: Float = 1f,
    val shuffle: Boolean = false,
    val repeat: String = ConnectRepeat.OFF,
    val current: ConnectNowPlaying? = null,
    val queue: List<LocalQueueItem> = emptyList(),
    val index: Int = -1,
    val radio: Boolean = false,
    val radioSeedId: String? = null,
    val problem: String? = null,
) {
    /** Where the song is now, carried on from when it was read while it plays. */
    fun positionAt(nowMs: Long): Long =
        if (playing && !buffering && !radio) positionMs + ((nowMs - readAtMs).coerceAtLeast(0) * speed).toLong() else positionMs
}

/**
 * A list of server songs to play here, as a move or a command carries it. [stillWanted] turns
 * false once nothing waits for the start any more; the player checks it after each lookup and
 * before setting the queue, so a start given up on never sounds. [position] is read right before
 * the queue is set, so the time the lookups took is counted in it.
 */
data class ServerPlay(
    val ids: List<String>,
    val start: Int = 0,
    val position: () -> Long = { 0L },
    val play: Boolean = true,
    val shuffle: Boolean? = null,
    val repeat: String? = null,
    val rows: Map<Int, ConnectQueueRow> = emptyMap(),
    val current: ConnectNowPlaying? = null,
    val stillWanted: () -> Boolean = { true },
)

/** What the player is doing this instant, read raw: whether it sounds, is loading, and where it is. */
data class SoundRead(val playing: Boolean, val buffering: Boolean, val positionMs: Long, val durationMs: Long = 0)

interface PhonePlayer {
    val now: StateFlow<PhoneNow>

    fun play()

    fun pause()

    /** A pause the server asked for: it saves no queue (another device has the music now). */
    fun pauseQuietly()

    /** The player as it is this instant, on the main thread, never the last report. */
    fun sounding(): SoundRead

    /** Stops a start that did not sound in time: paused quietly and its loading let go. */
    fun abandonStart()

    fun next()

    fun previous()

    fun seekTo(positionMs: Long)

    fun setShuffle(on: Boolean)

    fun setRepeat(mode: String)

    /** Plays the song at [index] of the order reported, if it is still [trackId]. */
    fun jumpTo(index: Int, trackId: String?): Boolean

    /** Moves a song still to come, by the order reported. */
    fun moveUpcoming(fromIndex: Int, toIndex: Int): Boolean

    fun remove(index: Int, trackId: String?): Boolean

    fun clearUpcoming()

    /** Plays server songs here; false when none of them can play. */
    suspend fun playServerSongs(request: ServerPlay): Boolean

    suspend fun addServerSongs(ids: List<String>, next: Boolean): Boolean

    /** Plays a server station here; [stillWanted] is checked after the station lookup, before it is set. */
    suspend fun playStation(stationId: String?, stationUuid: String?, stillWanted: () -> Boolean = { true }): Boolean

    /** Saves the queue on the server once, now, as this phone's. */
    fun saveQueueNow()
}

/** The phone's media volume, from 0 to 1, with mute kept apart. */
interface PhoneVolume {
    val level: Float
    val muted: Boolean
    val controllable: Boolean

    fun set(level: Float)

    fun setMuted(muted: Boolean)

    /** Each change made by anyone (the keys, another app, a command). */
    fun changes(): Flow<Unit> = emptyFlow()
}
