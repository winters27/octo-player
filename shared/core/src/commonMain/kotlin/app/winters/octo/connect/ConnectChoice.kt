// What the Devices list offers for each device, and which of its four states it is in, decided
// the same way on every app: a device with music loaded is controlled, an empty one takes the
// music, this device takes it back, and the two-button choice shows only when both play (or
// both are paused with songs loaded, so neither is clearly meant).
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectDevice

enum class ConnectTap { None, Control, MoveThere, MoveHere, Choose }

data class ConnectRowChoice(val tap: ConnectTap, val hint: ConnectHint)

enum class ConnectHint { None, Control, Controlling, MoveHere, MoveTo, PlayingHere }

sealed class ConnectListState {
    data object Disabled : ConnectListState()
    data class Offline(val connecting: Boolean, val stopReason: ConnectStopReason) : ConnectListState()
    data class Devices(val self: ConnectDevice?, val others: List<ConnectDevice>, val active: ConnectDevice?) : ConnectListState() {
        val alone: Boolean get() = others.isEmpty()
    }
}

object ConnectChoice {
    fun forRow(
        device: ConnectDevice,
        selfId: String,
        activeId: String?,
        selfPlaying: Boolean,
        selfLoaded: Boolean,
        targetId: String?,
    ): ConnectRowChoice {
        if (device.deviceId == selfId) {
            if (targetId != null || (activeId != null && activeId != selfId)) return ConnectRowChoice(ConnectTap.MoveHere, ConnectHint.MoveHere)
            return ConnectRowChoice(ConnectTap.None, if (selfPlaying) ConnectHint.PlayingHere else ConnectHint.None)
        }
        if (!device.online) return ConnectRowChoice(ConnectTap.None, ConnectHint.None)
        if (device.deviceId == targetId) return ConnectRowChoice(ConnectTap.None, ConnectHint.Controlling)
        val loaded = device.playing || device.current != null
        val bothMeant = selfPlaying || !device.playing
        if (loaded && selfLoaded && targetId == null && bothMeant) return ConnectRowChoice(ConnectTap.Choose, ConnectHint.None)
        if (loaded) return ConnectRowChoice(ConnectTap.Control, ConnectHint.Control)
        return ConnectRowChoice(ConnectTap.MoveThere, ConnectHint.MoveTo)
    }

    fun listState(view: ConnectView, enabled: Boolean, status: ConnectStatus, stopReason: ConnectStopReason): ConnectListState {
        if (!enabled) return ConnectListState.Disabled
        if (status != ConnectStatus.Online) return ConnectListState.Offline(status == ConnectStatus.Connecting, stopReason)
        return ConnectListState.Devices(view.self, view.others, view.active)
    }

    /** Which device a move takes the music from: the one controlled, this one when it plays, else the one playing. */
    fun moveSource(view: ConnectView, targetId: String?, selfPlaying: Boolean, selfLoaded: Boolean, explicitFrom: String? = null): String =
        explicitFrom
            ?: targetId
            ?: (if (selfPlaying || (selfLoaded && view.activeDeviceId == null)) view.selfDeviceId else view.activeDeviceId)
            ?: view.selfDeviceId
}
