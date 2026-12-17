// What the Devices list offers for each device, and which of its four states it is in, decided
// the same way on every app: a device with music loaded is controlled, an empty one takes the
// music, this device takes it back, and two playing devices ask which is meant. Also the words
// Connect says, chosen as the other apps choose them, and the volume rules every Octo app keeps.
import Foundation

public enum ConnectTap: Sendable, Equatable {
    case none, control, moveThere, moveHere, choose
}

public enum ConnectHint: Sendable, Equatable {
    case none, control, controlling, moveHere, moveTo, playingHere
}

public struct ConnectRowChoice: Sendable, Equatable {
    public var tap: ConnectTap
    public var hint: ConnectHint
}

public enum ConnectListState: Sendable, Equatable {
    case disabled
    case offline(connecting: Bool, stopReason: ConnectStopReason)
    case devices(me: ConnectDevice?, others: [ConnectDevice], active: ConnectDevice?)
}

public enum ConnectChoice {
    public static func forRow(_ device: ConnectDevice, selfId: String, activeId: String?, selfPlaying: Bool, selfLoaded: Bool,
                              targetId: String?) -> ConnectRowChoice {
        if device.deviceId == selfId {
            if targetId != nil || (activeId != nil && activeId != selfId) { return ConnectRowChoice(tap: .moveHere, hint: .moveHere) }
            return ConnectRowChoice(tap: .none, hint: selfPlaying ? .playingHere : .none)
        }
        if !device.online { return ConnectRowChoice(tap: .none, hint: .none) }
        if device.deviceId == targetId { return ConnectRowChoice(tap: .none, hint: .controlling) }
        let loaded = device.playing || device.current != nil
        if device.playing && selfPlaying && targetId == nil { return ConnectRowChoice(tap: .choose, hint: .none) }
        if loaded { return ConnectRowChoice(tap: .control, hint: .control) }
        return ConnectRowChoice(tap: .moveThere, hint: .moveTo)
    }

    public static func listState(_ view: ConnectView, enabled: Bool, status: ConnectStatus, stopReason: ConnectStopReason) -> ConnectListState {
        if !enabled { return .disabled }
        if status != .online { return .offline(connecting: status == .connecting, stopReason: stopReason) }
        return .devices(me: view.me, others: view.others, active: view.active)
    }

    /// Which device a move takes the music from: the one controlled, this one when it plays, else the one playing.
    public static func moveSource(_ view: ConnectView, targetId: String?, selfPlaying: Bool, selfLoaded: Bool, explicitFrom: String? = nil) -> String {
        if let explicitFrom { return explicitFrom }
        if let targetId { return targetId }
        if selfPlaying || (selfLoaded && view.activeDeviceId == nil) { return view.selfDeviceId }
        return view.activeDeviceId ?? view.selfDeviceId
    }
}

public enum ConnectWords {
    public static func moveFailed(_ strings: OctoCatalog, _ code: String?, to: String, from: String) -> String {
        switch code {
        case "target_unresponsive", "target_offline", "target_busy", "target_failed", "target_cannot_play", "timeout":
            strings.get("connect.err_unresponsive", ["device": to])
        case "autoplay_blocked": strings.get("connect.err_autoplay", ["device": to])
        case "all_tracks_local": strings.get("connect.err_local_only", ["from": from, "device": to])
        case "outside_music_disabled": strings.get("connect.err_outside", ["device": to])
        case "radio_not_transferable", "station_not_found": strings.get("connect.err_radio", ["device": to])
        case "nothing_playing", "nothing_to_play": strings.get("connect.err_nothing_playing")
        case "already_there": strings.get("connect.err_already_there", ["device": to])
        case "source_offline": strings.get("connect.err_source_offline", ["from": from])
        case "transfer_expired": strings.get("connect.err_too_late", ["device": to])
        case "target_slow": strings.get("connect.err_target_slow", ["device": to])
        case "not_connected", "signed_out": strings.get("connect.err_reconnecting")
        case "rate_limited": strings.get("connect.err_rate_limited")
        case "unreachable": strings.get("connect.err_unreachable")
        case "remote_off": strings.get("connect.err_remote_off", ["device": to])
        default: strings.get("connect.err_move_generic", ["device": to])
        }
    }

    public static func commandFailed(_ strings: OctoCatalog, _ code: String?, device: String) -> String {
        switch code {
        case "timeout", "target_offline", "unreachable", "target_unresponsive": strings.get("connect.err_unresponsive", ["device": device])
        case "stale_revision": strings.get("connect.err_stale", ["device": device])
        case "autoplay_blocked": strings.get("connect.err_autoplay", ["device": device])
        case "remote_off": strings.get("connect.err_remote_off", ["device": device])
        case "station_not_found", "radio_not_transferable": strings.get("connect.err_radio", ["device": device])
        case "not_found": strings.get("connect.err_not_found", ["device": device])
        case "rate_limited": strings.get("connect.err_rate_limited")
        case "not_connected", "signed_out": strings.get("connect.err_reconnecting")
        default: strings.get("connect.err_generic", ["device": device])
        }
    }

    /// Whether trying the same move again could help.
    public static func moveRetries(_ code: String?) -> Bool {
        ["target_unresponsive", "unreachable", "timeout", "not_connected", "transfer_expired"].contains(code ?? "")
    }

    /// The line a finished move shows: where it plays, this device by no name of its own, and what stayed behind.
    public static func moved(_ strings: OctoCatalog, _ result: ConnectTransferResult, to: String, from: String, here: Bool = false) -> String {
        let playing = here ? strings.get("connect.playing_on_this_iphone") : strings.get("connect.playing_on", ["device": to])
        var notes = [playing + "."]
        if result.skippedLocalCount > 0 { notes.append(strings.plural("connect.songs_stayed", count: result.skippedLocalCount, ["device": from])) }
        if result.sleepTimerDropped { notes.append(strings.get("connect.sleep_not_moved", ["device": to])) }
        return notes.count == 1 ? playing : notes.joined(separator: " ")
    }

    /// The line on a device another one paused: the music moved only when it did; otherwise the other device started its own.
    public static func pausedBy(_ strings: OctoCatalog, device: String, moved: Bool) -> String {
        strings.get(moved ? "connect.moved_to" : "connect.paused_elsewhere", ["device": device])
    }

    /// What a device is doing, under its name: the song, paused, idle or reconnecting.
    public static func subtitle(_ strings: OctoCatalog, _ device: ConnectDevice) -> String {
        if !device.online { return strings.get("connect.reconnecting") }
        guard let current = device.current else { return strings.get("connect.idle") }
        let label: String
        if current.kind == ConnectTrackKind.radio {
            let station = (current.stationName ?? "").trimmingCharacters(in: .whitespaces)
            label = station.isEmpty ? current.title : station
        } else {
            label = [current.title, current.artist].filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.joined(separator: " · ")
        }
        return device.playing ? label : strings.get("connect.paused_song", ["song": label])
    }
}

/// The volume as a person sets it, with mute kept apart from it: a step down while muted stays
/// muted, a step up while muted comes back at no more than 15%, and a level of zero counts as muted.
public struct VolumeLevel: Sendable, Equatable {
    public static let unmuteFloor = 0.15
    public static let defaultLevel = 0.8
    public static let keyStep = 0.05

    public var level: Double
    public var muted: Bool
    public var comeBackTo: Double

    public init(_ level: Double, muted: Bool? = nil, comeBackTo: Double? = nil) {
        self.level = level
        self.muted = muted ?? (level <= 0)
        self.comeBackTo = comeBackTo ?? (level > 0 ? level : Self.defaultLevel)
    }

    public func set(_ volume: Double) -> VolumeLevel {
        let next = min(max(volume, 0), 1)
        if next <= 0 {
            var out = self
            out.level = 0
            out.muted = true
            return out
        }
        return VolumeLevel(next, muted: false, comeBackTo: next)
    }

    public func step(_ delta: Double) -> VolumeLevel {
        if !muted { return set(level + delta) }
        if delta <= 0 { return self }
        return VolumeLevel(min(comeBackTo > 0 ? comeBackTo : Self.unmuteFloor, Self.unmuteFloor), muted: false, comeBackTo: comeBackTo)
    }
}
