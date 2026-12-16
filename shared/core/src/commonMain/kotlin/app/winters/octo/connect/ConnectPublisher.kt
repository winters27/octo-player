// What this device tells the server about its own playback: a report when play starts or stops
// (saying when a person pressed play here), a short wait to gather other changes, a jump in
// position at once, a heartbeat while playing, and the queue only when it changed. After a
// drop it also settles which device plays, so two never keep playing.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectQueueRow
import app.winters.octo.subsonic.ConnectReport
import app.winters.octo.subsonic.ConnectSleepTimer
import app.winters.octo.subsonic.ConnectTrackKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/** One song in this device's queue, as a report describes it. */
data class LocalQueueItem(
    val id: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverArtId: String? = null,
    val durationMs: Long = 0,
    val kind: String = ConnectTrackKind.LIBRARY,
) {
    val local: Boolean get() = kind == ConnectTrackKind.LOCAL
}

/** This device's playback, as the app's player has it now. */
data class LocalPlayback(
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val playbackRate: Float = 1f,
    val volume: Float? = null,
    val muted: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: String = "off",
    val sleepTimer: ConnectSleepTimer? = null,
    val current: ConnectNowPlaying? = null,
    val queue: List<LocalQueueItem> = emptyList(),
    val index: Int = -1,
    val radioSeedId: String? = null,
    val radio: Boolean = false,
)

data class DeviceAbout(val name: String, val platform: String, val appVersion: String)

class ConnectPublisher(
    private val controller: ConnectController,
    private val scope: CoroutineScope,
    private val snapshot: () -> LocalPlayback,
    private val about: () -> DeviceAbout,
    private val capabilities: () -> ConnectCapabilities,
    private val enabled: () -> Boolean,
    private val pauseWhenElsewhere: () -> Boolean,
    private val onPausedElsewhere: (byDeviceName: String) -> Unit,
    private val wallNow: () -> Long = { System.currentTimeMillis() },
) {
    private var lastPlaying = snapshot().playing
    private var lastKey = ""
    private var queueSig = ""
    private var queueIdsSig = ""
    private var queueRevision = 0L
    private var carryQueue = true
    private var remoteStart = false
    private var remoteStartJob: Job? = null
    private var pendingExplicit = false
    private var selfActiveRevision = 0L
    private var debounce: Job? = null
    private var heartbeat: Job? = null
    private var lastPositionMs = 0L
    private var lastPositionAt = 0L

    init {
        controller.addViewListener(::viewed)
    }

    /** A command from another device is about to start playback here: that is not a press of play. */
    fun markRemoteStart() {
        remoteStart = true
        remoteStartJob?.cancel()
        remoteStartJob = scope.launch {
            delay(REMOTE_START_WINDOW_MS)
            remoteStart = false
        }
    }

    fun changed(snap: LocalPlayback = snapshot()) {
        if (snap.playing != lastPlaying) {
            val explicit = snap.playing && !remoteStart
            lastPlaying = snap.playing
            if (snap.playing) {
                remoteStart = false
                remoteStartJob?.cancel()
            }
            pendingExplicit = if (explicit) !controller.isOnline else snap.playing && pendingExplicit
            lastKey = keyOf(snap)
            send(snap, explicit)
            syncHeartbeat(snap.playing)
            return
        }
        val key = keyOf(snap)
        if (key == lastKey) return
        lastKey = key
        debounce?.cancel()
        debounce = scope.launch {
            delay(DEBOUNCE_MS)
            send(snapshot(), false)
        }
    }

    /** Called with each progress tick: a jump in position (a seek, a skip back) goes out at once. */
    fun ticked(snap: LocalPlayback = snapshot()) {
        if (!controller.isOnline || !enabled()) return
        val rate = snap.playbackRate.takeIf { it.isFinite() && it > 0f } ?: 1f
        val expected = lastPositionMs + if (snap.playing) ((wallNow() - lastPositionAt) * rate).toLong() else 0L
        if (abs(snap.positionMs - expected) > SEEK_JUMP_MS) send(snap, false)
    }

    /** The stream is online again: report everything, the queue too, and a press of play made offline. */
    fun connected() {
        carryQueue = true
        lastKey = ""
        val snap = snapshot()
        val explicit = pendingExplicit && snap.playing
        pendingExplicit = false
        send(snap, explicit)
        syncHeartbeat(snap.playing)
    }

    private fun viewed(view: ConnectView) {
        if (view.selfDeviceId.isEmpty()) return
        if (view.activeDeviceId == view.selfDeviceId) {
            selfActiveRevision = maxOf(selfActiveRevision, view.activeRevision)
            return
        }
        if (!view.full || selfActiveRevision == 0L || view.activeDeviceId == null || pendingExplicit) return
        if (view.activeRevision <= selfActiveRevision) return
        selfActiveRevision = view.activeRevision
        if (!snapshot().playing || !pauseWhenElsewhere()) return
        onPausedElsewhere(view.active?.name ?: "")
    }

    private fun send(snap: LocalPlayback, explicit: Boolean) {
        debounce?.cancel()
        debounce = null
        if (!enabled() || !controller.isOnline) return
        lastPositionMs = snap.positionMs
        lastPositionAt = wallNow()
        val report = report(snap, explicit)
        scope.launch {
            val reply = controller.publish(report)
            if (reply?.ok != true && report.queueTrackIds != null) carryQueue = true
        }
    }

    private fun syncHeartbeat(playing: Boolean) {
        heartbeat?.cancel()
        heartbeat = null
        if (!playing) return
        heartbeat = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_MS)
                send(snapshot(), false)
            }
        }
    }

    fun stop() {
        debounce?.cancel()
        heartbeat?.cancel()
        remoteStartJob?.cancel()
    }

    internal fun report(snap: LocalPlayback, explicit: Boolean): ConnectReport {
        val queue = if (snap.radio) emptyList() else snap.queue
        val index = if (snap.radio) -1 else snap.index
        val window = QueueWindow.of(queue.map { it.id }, index)
        val idsSig = "${window.offset}\n${window.ids.joinToString("\n")}\n${window.count}"
        val sig = "$idsSig\n${window.rowsFirst}"
        val me = about()
        var report = ConnectReport(
            name = me.name,
            platform = me.platform,
            appVersion = me.appVersion,
            playing = snap.playing,
            buffering = snap.buffering,
            positionMs = snap.positionMs.coerceAtLeast(0),
            playbackRate = snap.playbackRate,
            volume = snap.volume,
            muted = snap.muted,
            shuffle = snap.shuffle,
            repeat = snap.repeat,
            sleepTimer = snap.sleepTimer,
            current = snap.current,
            queueIndex = index.takeIf { it >= 0 },
            radioSeedId = snap.radioSeedId,
            capabilities = capabilities(),
            explicitPlay = explicit,
        )
        if (sig != queueSig || carryQueue) {
            if (idsSig != queueIdsSig) queueRevision = maxOf(queueRevision + 1, wallNow())
            queueSig = sig
            queueIdsSig = idsSig
            carryQueue = false
            val offsets = window.ids.indices.filter { queue[window.offset + it].local }
            val rows = (window.rowsFirst until window.rowsFirst + window.rowsCount).map { i -> rowOf(queue[i], i) }
            report = report.copy(
                queueCount = window.count,
                queueRevision = queueRevision,
                queueWindowOffset = window.offset,
                queueTrackIds = window.ids,
                localTrackOffsets = offsets,
                queueTracks = rows,
            )
        }
        return report
    }

    /** The revision of the queue as last reported, which commands that edit it must name. */
    val currentQueueRevision: Long get() = queueRevision

    private fun keyOf(snap: LocalPlayback): String = listOf(
        snap.current?.trackId ?: snap.current?.stationName.orEmpty(),
        (snap.current?.durationMs ?: 0L) > 0L,
        snap.index,
        snap.buffering,
        snap.shuffle,
        snap.repeat,
        snap.volume,
        snap.muted,
        snap.sleepTimer?.kind,
        snap.queue.joinToString(",") { it.id },
    ).joinToString("|")

    private fun rowOf(item: LocalQueueItem, index: Int) = ConnectQueueRow(
        index = index,
        trackId = item.id,
        title = item.title,
        artist = item.artist,
        album = item.album,
        coverArtId = item.coverArtId,
        durationMs = item.durationMs,
        kind = item.kind,
        playableRemotely = !item.local,
    )

    companion object {
        const val DEBOUNCE_MS = 250L
        const val HEARTBEAT_MS = 30_000L
        const val SEEK_JUMP_MS = 2_500L
        const val REMOTE_START_WINDOW_MS = 3_000L
    }
}
