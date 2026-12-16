// Steering another of the person's devices from this one: what it plays shown here with its
// progress on this clock, every control sent there with the change shown at once and undone if
// it fails, seeks and volume batched to one command per 80 ms, control kept through this
// device's own reconnect, taken up at once when this device's music moves to another one,
// handed back after a long pause or a long time away, and given up (with the place it stopped
// at, when the server kept one) when the device goes away while this one is online.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectRepeat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The controlled device as this one shows it. */
data class RemotePlayback(
    val device: ConnectDevice,
    val positionMs: Long,
    val reconnecting: Boolean,
    val rows: List<ConnectQueueRow>,
    val rowIndex: Int,
    val queueTotal: Int,
)

/** A command to the controlled device that did not go through, and a way to send it again as meant. */
data class RemoteFailure(
    val device: ConnectDevice,
    val action: ConnectAction,
    val result: ConnectResult,
    val retry: (suspend () -> ConnectResult)?,
)

sealed class RemoteChange {
    data object Updated : RemoteChange()
    data object Reconnecting : RemoteChange()

    /**
     * The controlled device went away. [trackId] and [positionMs] are the place the server kept
     * for its install [base] (the place Play here starts from); null when it kept none.
     */
    data class Lost(
        val base: String?,
        val deviceId: String,
        val name: String,
        val trackId: String?,
        val title: String?,
        val positionMs: Long?,
    ) : RemoteChange() {
        val canPlayHere: Boolean get() = base != null && trackId != null
    }

    data class HandedBack(val deviceId: String, val name: String) : RemoteChange()
}

class ConnectRemote(
    private val controller: ConnectController,
    private val scope: CoroutineScope,
    private val monoNow: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onChange: (RemoteChange) -> Unit = {},
    private val onFailed: (RemoteFailure) -> Unit = {},
) {
    private val _target = MutableStateFlow<String?>(null)
    val target: StateFlow<String?> = _target.asStateFlow()

    private var optimistic: Optimistic? = null
    private var seekHold: SeekHold? = null
    private var held: Held? = null
    private var seekJob: Job? = null
    private var seekNext = 0L
    private var volumeJob: Job? = null
    private var volumeNext = 0f
    private var unlatchJob: Job? = null
    private var pausedSince = 0L
    private var awaySince = 0L
    private var absentSince = 0L
    private var absentJob: Job? = null

    private data class Optimistic(
        val revision: Long,
        val playing: Boolean? = null,
        val volume: Float? = null,
        val muted: Boolean? = null,
        val shuffle: Boolean? = null,
        val repeat: String? = null,
    )

    private data class Held(val device: ConnectDevice, val anchor: ConnectAnchor?)

    init {
        controller.addViewListener { viewChanged() }
        controller.addMovedAwayListener { to -> if (_target.value != to) control(to) }
    }

    val targetId: String? get() = _target.value

    fun control(deviceId: String?) {
        _target.value = deviceId
        optimistic = null
        seekHold = null
        held = null
        pausedSince = 0
        stopAbsence()
        syncUnlatch()
        onChange(RemoteChange.Updated)
    }

    fun release() = control(null)

    /** Whether this device is away (app in the background, screen off), for the hand-back timer. */
    fun setAway(away: Boolean) {
        if (!away && awaySince != 0L) checkUnlatch()
        awaySince = if (away) monoNow() else 0L
    }

    private fun reconnecting(): Boolean = controller.status.value != ConnectStatus.Online

    /** The controlled device: as last heard, or held still while this device reconnects. */
    fun device(): ConnectDevice? {
        val id = _target.value ?: return null
        val view = controller.view.value
        val found = view.device(id)
        if (found != null) {
            held = Held(found, view.anchors[id])
            return found
        }
        if (!reconnecting() && absentSince == 0L) return null
        val last = held ?: return null
        if (last.device.online) {
            val now = monoNow()
            val position = ConnectClock.positionAt(last.device, last.anchor, now)
            held = Held(last.device.copy(online = false), ConnectAnchor(position, now))
        }
        return held?.device
    }

    fun snapshot(): RemotePlayback? {
        val base = device() ?: return null
        val now = monoNow()
        val o = optimistic
        val d = if (o == null) {
            base
        } else {
            base.copy(
                playing = o.playing ?: base.playing,
                volume = o.volume ?: base.volume,
                muted = o.muted ?: base.muted,
                shuffle = o.shuffle ?: base.shuffle,
                repeat = o.repeat ?: base.repeat,
            )
        }
        val hold = seekHold?.takeUnless { it.settled(d, now) }
        if (hold == null) seekHold = null
        val anchor = controller.view.value.anchors[d.deviceId] ?: held?.takeIf { it.device.deviceId == d.deviceId }?.anchor
        val position = hold?.positionAt(d, now) ?: ConnectClock.positionAt(d, anchor, now)
        val rows = (d.queueTracks ?: emptyList()).sortedBy { it.index }
        return RemotePlayback(
            device = d,
            positionMs = position,
            reconnecting = reconnecting() || !d.online,
            rows = rows,
            rowIndex = rows.indexOfFirst { it.index == d.queueIndex },
            queueTotal = d.queueCount.takeIf { it > 0 } ?: rows.size,
        )
    }

    private fun viewChanged() {
        val id = _target.value ?: return
        val view = controller.view.value
        val found = view.device(id)
        if (reconnecting()) {
            stopAbsence()
            if (found == null) {
                if (controller.stopReason in OWN_PAUSES) onChange(RemoteChange.Reconnecting) else release()
                return
            }
        } else {
            val base = found?.baseDeviceId ?: held?.device?.baseDeviceId
            val row = base?.let { b -> view.places?.firstOrNull { it.baseDeviceId == b } }
            if (row != null && !row.live) {
                lose(id, base, row)
                return
            }
            if (found == null) {
                startAbsence(id)
                onChange(RemoteChange.Updated)
                return
            }
            stopAbsence()
        }
        val o = optimistic
        if (o != null && found?.revision != o.revision) optimistic = null
        onChange(RemoteChange.Updated)
    }

    private fun startAbsence(id: String) {
        if (absentSince != 0L) return
        absentSince = monoNow()
        absentJob = scope.launch {
            delay(LOST_AFTER_MS)
            absentJob = null
            val view = controller.view.value
            if (_target.value != id || reconnecting() || view.device(id) != null) return@launch
            val base = held?.device?.baseDeviceId
            lose(id, base, base?.let { b -> view.places?.firstOrNull { it.baseDeviceId == b } })
        }
    }

    private fun stopAbsence() {
        absentSince = 0
        absentJob?.cancel()
        absentJob = null
    }

    private fun lose(id: String, base: String?, row: ConnectPlace?) {
        val name = held?.device?.name?.takeIf(String::isNotBlank) ?: row?.name.orEmpty()
        val place = row?.takeIf { !it.live }
        _target.value = null
        optimistic = null
        seekHold = null
        held = null
        stopAbsence()
        syncUnlatch()
        onChange(RemoteChange.Lost(base, id, name, place?.trackId, place?.current?.title, place?.positionMs))
    }

    private suspend fun send(action: ConnectAction, commandId: String = "", guess: ((Optimistic) -> Optimistic)? = null): ConnectResult {
        val d = device() ?: return ConnectResult.failed("target_offline")
        if (reconnecting()) {
            val result = ConnectResult.failed("not_connected")
            onFailed(RemoteFailure(d, action, result, null))
            return result
        }
        if (guess != null) {
            optimistic = guess(optimistic?.takeIf { it.revision == d.revision } ?: Optimistic(d.revision))
            onChange(RemoteChange.Updated)
        }
        val result = controller.command(d.deviceId, action, commandId)
        if (!result.ok) {
            val meant = if (action == ConnectAction.TogglePlay) {
                optimistic?.playing?.let { if (it) ConnectAction.Play else ConnectAction.Pause } ?: action
            } else {
                action
            }
            optimistic = null
            seekHold = null
            onChange(RemoteChange.Updated)
            val sameId = if (meant == action) result.commandId else ""
            onFailed(RemoteFailure(d, action, result) { send(meant, sameId, guess) })
        }
        return result
    }

    suspend fun play() = send(ConnectAction.Play) { it.copy(playing = true) }

    suspend fun pause() = send(ConnectAction.Pause) { it.copy(playing = false) }

    suspend fun togglePlay(): ConnectResult {
        val playing = snapshot()?.device?.playing ?: return ConnectResult.failed("target_offline")
        return send(ConnectAction.TogglePlay) { it.copy(playing = !playing) }
    }

    suspend fun next() = send(ConnectAction.Next)

    suspend fun previous() = send(ConnectAction.Previous)

    suspend fun stop() = send(ConnectAction.Stop) { it.copy(playing = false) }

    suspend fun setShuffle(enabled: Boolean) = send(ConnectAction.SetShuffle(enabled)) { it.copy(shuffle = enabled) }

    suspend fun cycleRepeat(): ConnectResult {
        val now = snapshot()?.device?.repeat ?: return ConnectResult.failed("target_offline")
        val next = when (now) {
            ConnectRepeat.OFF -> ConnectRepeat.ALL
            ConnectRepeat.ALL -> ConnectRepeat.ONE
            else -> ConnectRepeat.OFF
        }
        return send(ConnectAction.SetRepeat(next)) { it.copy(repeat = next) }
    }

    /** Shows the new place at once and sends at most one seek per 80 ms, the last one always. */
    fun seek(positionMs: Long) {
        val d = device() ?: return
        val target = positionMs.coerceAtLeast(0)
        seekHold = SeekHold(target, monoNow(), d.revision)
        onChange(RemoteChange.Updated)
        seekNext = target
        if (seekJob?.isActive == true) return
        val first = target
        scope.launch { send(ConnectAction.Seek(first)) }
        seekJob = scope.launch {
            delay(BATCH_MS)
            seekJob = null
            val last = seekNext
            if (last != first) send(ConnectAction.Seek(last))
        }
    }

    /** Shows the new volume at once and sends at most one change per 80 ms, the last one always. */
    fun setVolume(volume: Float) {
        val value = volume.coerceIn(0f, 1f)
        val d = device() ?: return
        optimistic = (optimistic?.takeIf { it.revision == d.revision } ?: Optimistic(d.revision)).copy(volume = value, muted = value <= 0f)
        onChange(RemoteChange.Updated)
        volumeNext = value
        if (volumeJob?.isActive == true) return
        volumeJob = scope.launch {
            delay(BATCH_MS)
            volumeJob = null
            val next = volumeNext
            send(ConnectAction.SetVolume(next, next <= 0f))
        }
    }

    suspend fun toggleMute(): ConnectResult {
        val d = snapshot()?.device ?: return ConnectResult.failed("target_offline")
        val unmuteTo = (d.volume ?: 0f).takeIf { it > 0f } ?: UNMUTE_FLOOR
        return if (d.muted) {
            send(ConnectAction.SetVolume(unmuteTo, false)) { it.copy(muted = false, volume = unmuteTo) }
        } else {
            send(ConnectAction.SetVolume(d.volume ?: 0f, true)) { it.copy(muted = true) }
        }
    }

    private fun row(rowIndex: Int): ConnectQueueRow? = snapshot()?.rows?.getOrNull(rowIndex)

    suspend fun jumpTo(rowIndex: Int): ConnectResult {
        val row = row(rowIndex) ?: return ConnectResult.failed("stale_revision")
        return send(ConnectAction.JumpTo(row.index, row.trackId))
    }

    suspend fun moveRow(fromRow: Int, toRow: Int): ConnectResult {
        val d = device() ?: return ConnectResult.failed("target_offline")
        val a = row(fromRow) ?: return ConnectResult.failed("stale_revision")
        val b = row(toRow) ?: return ConnectResult.failed("stale_revision")
        return send(ConnectAction.MoveQueueItem(a.index, b.index, d.queueRevision))
    }

    suspend fun removeRow(rowIndex: Int): ConnectResult {
        val d = device() ?: return ConnectResult.failed("target_offline")
        val row = row(rowIndex) ?: return ConnectResult.failed("stale_revision")
        return send(ConnectAction.RemoveQueueItem(row.index, row.trackId, d.queueRevision))
    }

    suspend fun clearUpcoming() = send(ConnectAction.ClearUpcoming)

    /** The songs after the one playing there, as ids, to put back after a clear. */
    fun upcomingIds(): List<String> {
        val d = device() ?: return emptyList()
        val ids = d.queueTrackIds ?: return emptyList()
        val at = (d.queueIndex ?: -1) - d.queueWindowOffset
        return ids.drop((at + 1).coerceAtLeast(0))
    }

    /** Plays [ids] there from [start]: at most 400 around the start, so the tapped song is the one that plays. */
    suspend fun playTracks(ids: List<String>, start: Int, shuffle: Boolean? = null, radioSeedId: String? = null): ConnectResult {
        val (slice, at) = QueueWindow.around(ids.filter { it.isNotEmpty() }, start)
        if (slice.isEmpty()) return ConnectResult.failed("not_found")
        return send(ConnectAction.PlayTracks(slice, at, shuffle = shuffle, radioSeedId = radioSeedId))
    }

    suspend fun playNext(ids: List<String>) = send(ConnectAction.PlayNext(ids.take(QueueWindow.IDS_MAX)))

    suspend fun addToQueue(ids: List<String>) = send(ConnectAction.AddToQueue(ids.take(QueueWindow.IDS_MAX)))

    suspend fun playRadio(stationId: String?, stationUuid: String?): ConnectResult {
        val id = stationId?.takeIf { it.isNotBlank() && "://" !in it }
        if (id == null && stationUuid.isNullOrBlank()) return ConnectResult.failed("radio_not_transferable")
        return send(ConnectAction.PlayRadio(id, stationUuid))
    }

    suspend fun cancelSleepTimer() = send(ConnectAction.CancelSleepTimer)

    private fun syncUnlatch() {
        if (_target.value != null && unlatchJob?.isActive != true) {
            unlatchJob = scope.launch {
                while (isActive) {
                    delay(UNLATCH_CHECK_MS)
                    checkUnlatch()
                }
            }
        } else if (_target.value == null) {
            unlatchJob?.cancel()
            unlatchJob = null
            pausedSince = 0
        }
    }

    /** Hands control back after [IDLE_UNLATCH_MS] paused, or [AWAY_UNLATCH_MS] away while paused. */
    fun checkUnlatch() {
        val d = device() ?: return
        if (d.playing) {
            pausedSince = 0
            return
        }
        val now = monoNow()
        if (pausedSince == 0L) pausedSince = now
        val awayLong = awaySince != 0L && now - awaySince >= AWAY_UNLATCH_MS
        if (now - pausedSince >= IDLE_UNLATCH_MS || awayLong) {
            val id = d.deviceId
            val name = d.name
            release()
            onChange(RemoteChange.HandedBack(id, name))
        }
    }

    companion object {
        const val BATCH_MS = 80L
        const val UNMUTE_FLOOR = 0.15f
        const val IDLE_UNLATCH_MS = 10 * 60 * 1000L
        const val AWAY_UNLATCH_MS = 5 * 60 * 1000L
        const val UNLATCH_CHECK_MS = 30_000L

        /** How long the controlled device may be missing, counted while this one is online, before it is lost. */
        const val LOST_AFTER_MS = 5_000L

        /** Stops of this device's own that it comes back from (a drop, going idle): control is kept through them. */
        val OWN_PAUSES = setOf(ConnectStopReason.None, ConnectStopReason.Left)
    }
}
