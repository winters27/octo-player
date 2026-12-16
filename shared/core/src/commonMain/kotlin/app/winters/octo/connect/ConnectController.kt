// Octo Connect on this device: the live event stream to the server (reconnecting with backoff,
// halting for good on a refused sign-in or a removed device), the view of every device of the
// person, commands sent to another device and their answers, and commands from other devices
// carried out here one after another and answered.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectAction
import app.winters.octo.subsonic.ConnectCommand
import app.winters.octo.subsonic.ConnectDevice
import app.winters.octo.subsonic.ConnectDevices
import app.winters.octo.subsonic.ConnectEvent
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectStateReply
import app.winters.octo.subsonic.ConnectTransferResult
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.stopsConnect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

enum class ConnectStatus { Off, Connecting, Online, Offline, Stopped }

enum class ConnectStopReason { None, SignedOut, Revoked, TurnedOff, Left }

/** Every device of the person as this device last heard, with each one's clock anchor. */
data class ConnectView(
    val selfDeviceId: String = "",
    val activeDeviceId: String? = null,
    val activeRevision: Long = 0,
    val serverNowMs: Long = 0,
    val devices: List<ConnectDevice> = emptyList(),
    val anchors: Map<String, ConnectAnchor> = emptyMap(),
    val full: Boolean = false,
) {
    fun device(id: String?): ConnectDevice? = id?.let { wanted -> devices.firstOrNull { it.deviceId == wanted } }
    val self: ConnectDevice? get() = device(selfDeviceId)
    val others: List<ConnectDevice> get() = devices.filter { it.deviceId != selfDeviceId }
    val active: ConnectDevice? get() = device(activeDeviceId)
}

/** How a command, sent or carried out, went. */
data class ConnectResult(
    val ok: Boolean,
    val errorCode: String? = null,
    val message: String? = null,
    val commandId: String = "",
) {
    companion object {
        val Ok = ConnectResult(true)
        fun failed(code: String, message: String? = null) = ConnectResult(false, code, message)
    }
}

class ConnectController(
    private val scope: CoroutineScope,
    private val transport: () -> ConnectTransport?,
    private val onCommand: suspend (ConnectCommand) -> ConnectResult,
    private val monoNow: () -> Long = { System.nanoTime() / 1_000_000 },
    private val random: Random = Random.Default,
) {
    private val _status = MutableStateFlow(ConnectStatus.Off)
    val status: StateFlow<ConnectStatus> = _status.asStateFlow()

    private val _view = MutableStateFlow(ConnectView())
    val view: StateFlow<ConnectView> = _view.asStateFlow()

    @Volatile var stopReason: ConnectStopReason = ConnectStopReason.None
        private set

    private var loop: Job? = null
    private var running = false
    private var attempt = 0
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<ConnectResult>>()
    private val seen = ArrayDeque<String>()
    private var inbox = Channel<ConnectCommand>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var commandCount = 0L
    private val viewListeners = ArrayList<(ConnectView) -> Unit>()
    private val movedAwayListeners = ArrayList<(toDeviceId: String) -> Unit>()

    val isOnline: Boolean get() = _status.value == ConnectStatus.Online

    fun addViewListener(listener: (ConnectView) -> Unit) {
        viewListeners += listener
    }

    /** Hears each time the server moves this device's music to another device, with that device's id. */
    fun addMovedAwayListener(listener: (toDeviceId: String) -> Unit) {
        movedAwayListeners += listener
    }

    fun start() {
        if (running) return
        running = true
        stopReason = ConnectStopReason.None
        attempt = 0
        startWorker()
        open()
    }

    /** Opens the stream again at once, as after coming online or waking from sleep. */
    fun reconnect() {
        if (!running) {
            resume()
            return
        }
        attempt = 0
        open()
    }

    /** Starts again after a stop that was not final (a network drop or the app away). */
    fun resume() {
        if (running) {
            if (_status.value != ConnectStatus.Online) reconnect()
            return
        }
        if (stopReason in FINAL_STOPS) return
        start()
    }

    /** Stops the stream; a later [resume] starts it again unless [reason] is final. */
    fun stop(reason: ConnectStopReason = ConnectStopReason.TurnedOff) {
        halt(if (reason == ConnectStopReason.TurnedOff || reason == ConnectStopReason.Left) ConnectStatus.Off else ConnectStatus.Stopped, reason)
    }

    /** A sign-in that stopped Connect for good was made new (a new password, signed in again): it may start again. */
    fun forgetStop() {
        if (!running && stopReason in SIGN_IN_STOPS) stopReason = ConnectStopReason.None
    }

    /**
     * Signs this device off at once, so the others stop showing it. [via] is the server to tell
     * when [transport] no longer gives one (Remote control was just turned off).
     */
    suspend fun leave(via: ConnectTransport? = null) {
        val wasOn = running || _status.value == ConnectStatus.Online
        val t = via ?: transport()
        halt(ConnectStatus.Off, ConnectStopReason.Left)
        if (!wasOn || t == null) return
        try {
            t.leave()
        } catch (e: SubsonicException) {
            Unit
        }
    }

    /** A different person signed in: forget this one's devices and commands, and sign off. */
    suspend fun switchAccount() {
        leave()
        seen.clear()
        stopReason = ConnectStopReason.None
    }

    suspend fun command(targetDeviceId: String, action: ConnectAction, commandId: String = ""): ConnectResult {
        val id = commandId.ifEmpty { newCommandId() }
        if (_status.value != ConnectStatus.Online) return ConnectResult(false, "not_connected", commandId = id)
        val t = transport() ?: return ConnectResult(false, "not_connected", commandId = id)
        val answer = CompletableDeferred<ConnectResult>()
        waiting[id] = answer
        try {
            val reply = t.command(targetDeviceId, id, action)
            if (!reply.accepted) return ConnectResult(false, reply.errorCode ?: "failed", reply.message, id)
            return withTimeoutOrNull(ACK_TIMEOUT_MS) { answer.await() }?.copy(commandId = id)
                ?: ConnectResult(false, "timeout", commandId = id)
        } catch (e: SubsonicException) {
            if (e.stopsConnect()) halt(ConnectStatus.Stopped, ConnectStopReason.SignedOut)
            return ConnectResult(false, if (e.stopsConnect()) "signed_out" else "unreachable", commandId = id)
        } finally {
            waiting.remove(id)
        }
    }

    suspend fun transfer(toDeviceId: String, fromDeviceId: String?, play: Boolean = true): ConnectTransferResult {
        val t = transport() ?: return ConnectTransferResult(ok = false, errorCode = "not_connected")
        return try {
            t.transfer(toDeviceId, fromDeviceId, play)
        } catch (e: SubsonicException) {
            if (e.stopsConnect()) halt(ConnectStatus.Stopped, ConnectStopReason.SignedOut)
            ConnectTransferResult(ok = false, errorCode = "unreachable")
        }
    }

    /** Sends this device's report; nothing while the stream is not online. */
    suspend fun publish(report: ConnectReport): ConnectStateReply? {
        if (_status.value != ConnectStatus.Online) return null
        val t = transport() ?: return null
        return try {
            t.report(report)
        } catch (e: SubsonicException) {
            if (e.stopsConnect()) halt(ConnectStatus.Stopped, ConnectStopReason.SignedOut)
            null
        }
    }

    private fun newCommandId(): String {
        commandCount += 1
        val salt = random.nextInt(0x1000, 0xFFFF).toString(16)
        return "k${System.currentTimeMillis().toString(36)}-$commandCount-$salt"
    }

    private fun open() {
        loop?.cancel()
        loop = scope.launch { stream() }
    }

    private suspend fun stream() {
        while (running) {
            val t = transport()
            if (t == null) {
                halt(ConnectStatus.Stopped, ConnectStopReason.SignedOut)
                return
            }
            if (_status.value != ConnectStatus.Online) setStatus(ConnectStatus.Connecting)
            try {
                t.events { event -> handle(event) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Revoked) {
                halt(ConnectStatus.Stopped, ConnectStopReason.Revoked)
                return
            } catch (e: SubsonicException) {
                if (e.stopsConnect()) {
                    halt(ConnectStatus.Stopped, ConnectStopReason.SignedOut)
                    return
                }
            }
            if (!running) return
            dropped()
            val base = BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.size - 1)]
            attempt += 1
            delay((base * (0.8 + random.nextDouble() * 0.4)).toLong())
        }
    }

    private suspend fun handle(event: ConnectEvent) {
        when (event) {
            is ConnectEvent.Snapshot -> {
                attempt = 0
                setStatus(ConnectStatus.Online)
                apply(event.devices, full = true)
            }
            is ConnectEvent.Devices -> apply(event.devices, full = false)
            is ConnectEvent.CommandAck -> waiting[event.ack.commandId]?.complete(
                ConnectResult(event.ack.ok, event.ack.errorCode, event.ack.message, event.ack.commandId),
            )
            is ConnectEvent.Command -> received(event.command)
            is ConnectEvent.Revoked -> throw Revoked()
        }
    }

    private fun apply(payload: ConnectDevices, full: Boolean) {
        val before = _view.value
        val devices = if (full) payload.devices else mergeDevices(before.devices, payload.devices)
        val now = monoNow()
        val next = ConnectView(
            selfDeviceId = payload.selfDeviceId ?: before.selfDeviceId,
            activeDeviceId = payload.activeDeviceId,
            activeRevision = payload.activeRevision,
            serverNowMs = payload.serverNowMs,
            devices = devices,
            anchors = devices.associate { it.deviceId to ConnectClock.anchorFor(it, payload.serverNowMs, now) },
            full = full,
        )
        publishView(next)
    }

    private fun publishView(next: ConnectView) {
        _view.value = next
        viewListeners.toList().forEach { it(next) }
    }

    private fun received(command: ConnectCommand) {
        if (command.commandId in seen) return
        seen.addLast(command.commandId)
        while (seen.size > SEEN_MAX) seen.removeFirst()
        val action = command.action
        if (action is ConnectAction.PauseSystem) {
            scope.launch { runCatching { onCommand(command) } }
            val to = command.fromDeviceId?.takeIf { it.isNotBlank() && it != _view.value.selfDeviceId }
            if (action.reason == REASON_TRANSFERRED && to != null) movedAwayListeners.toList().forEach { it(to) }
            return
        }
        inbox.trySend(command)
    }

    private fun startWorker() {
        if (worker?.isActive == true) return
        inbox = Channel(Channel.UNLIMITED)
        val queue = inbox
        worker = scope.launch {
            for (command in queue) {
                val result = try {
                    onCommand(command)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ConnectResult.failed("failed", e.message)
                }
                val t = transport() ?: continue
                try {
                    t.ack(command.commandId, command.fromDeviceId, result.ok, result.errorCode, result.message)
                } catch (e: SubsonicException) {
                    Unit
                }
            }
        }
    }

    private fun dropped() {
        setStatus(ConnectStatus.Offline)
        if (_view.value.devices.isNotEmpty()) publishView(ConnectView(selfDeviceId = _view.value.selfDeviceId))
    }

    private fun halt(next: ConnectStatus, reason: ConnectStopReason) {
        running = false
        stopReason = reason
        loop?.cancel()
        loop = null
        worker?.cancel()
        worker = null
        inbox.close()
        waiting.values.forEach { it.complete(ConnectResult(false, "not_connected")) }
        waiting.clear()
        setStatus(next)
        publishView(ConnectView())
    }

    private fun setStatus(next: ConnectStatus) {
        _status.value = next
    }

    private class Revoked : Exception()

    companion object {
        const val ACK_TIMEOUT_MS = 4_000L
        const val SEEN_MAX = 64
        const val REASON_TRANSFERRED = "transferred"
        val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)
        private val FINAL_STOPS = setOf(ConnectStopReason.SignedOut, ConnectStopReason.Revoked, ConnectStopReason.TurnedOff)
        val SIGN_IN_STOPS = setOf(ConnectStopReason.SignedOut, ConnectStopReason.Revoked)

        /**
         * A devices update leaves out each queue field that did not change: keep the one already
         * held. Rows that come under the same queue revision (the window moved on) are taken.
         */
        fun mergeDevices(previous: List<ConnectDevice>, incoming: List<ConnectDevice>): List<ConnectDevice> {
            val before = previous.associateBy { it.deviceId }
            return incoming.map { device ->
                val old = before[device.deviceId]
                if (old == null || old.queueRevision != device.queueRevision) {
                    device
                } else {
                    device.copy(
                        queueTrackIds = device.queueTrackIds ?: old.queueTrackIds,
                        localTrackOffsets = device.localTrackOffsets ?: old.localTrackOffsets,
                        queueTracks = device.queueTracks ?: old.queueTracks,
                    )
                }
            }
        }
    }
}
