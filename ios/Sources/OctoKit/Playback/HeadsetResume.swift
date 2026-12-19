import Foundation
import OctoWords

/// Default window after headphones went away (10 minutes).
public let resumeWindowMs = 10 * 60_000

/// How long after headphones or Bluetooth disconnect the music still resumes on reconnect,
/// or "Resume anyway" to play regardless of when or how it paused. Stored by enum name across
/// UserDefaults, DataStore, and cross-platform backups.
public enum ResumeWindow: String, StoredChoice, Codable {
    case min5 = "Min5"
    case min10 = "Min10"
    case min30 = "Min30"
    case hour1 = "Hour1"
    case always = "Always"

    public var minutes: Int? {
        switch self {
        case .min5: 5
        case .min10: 10
        case .min30: 30
        case .hour1: 60
        case .always: nil
        }
    }

    public var windowMs: Int? { minutes.map { $0 * 60_000 } }

    public var label: String {
        switch self {
        case .min5: OctoStrings.t("playback.resume_window_5m")
        case .min10: OctoStrings.t("playback.resume_window_10m")
        case .min30: OctoStrings.t("playback.resume_window_30m")
        case .hour1: OctoStrings.t("playback.resume_window_1h")
        case .always: OctoStrings.t("playback.resume_window_always")
        }
    }

    public var detail: String {
        if self == .always { return OctoStrings.t("playback.resume_always_help") }
        return OctoStrings.t("playback.resume_window_timed_detail", ["window": resumeWindowWords(self)])
    }
}

public func parseResumeWindow(_ raw: String?) -> ResumeWindow? {
    guard let raw else { return nil }
    return ResumeWindow(rawValue: raw)
}

public func needsResumeWindowReconcile(rawWindow: String?, rawLegacyAlways: Bool?) -> Bool {
    guard let parsed = parseResumeWindow(rawWindow), let rawLegacyAlways else { return false }
    return (parsed == .always) != rawLegacyAlways
}

public func resolveResumeWindow(rawWindow: String?, rawLegacyAlways: Bool?) -> ResumeWindow {
    let parsed = parseResumeWindow(rawWindow)
    if let parsed, let rawLegacyAlways, (parsed == .always) != rawLegacyAlways {
        return rawLegacyAlways ? .always : .min10
    }
    if let parsed { return parsed }
    if rawLegacyAlways == true { return .always }
    return .min10
}

/// One-time migration for existing iOS users who enabled wired or Bluetooth auto-resume
/// before the window was configurable (when iOS hardcoded 30 minutes).
public func firstReadIosResumeWindow(rawWindow: String?, wired: Bool, bluetooth: Bool, legacyAlways: Bool?) -> ResumeWindow? {
    guard rawWindow == nil, wired || bluetooth, legacyAlways != true else { return nil }
    return .min30
}

public func resumeWindowWords(_ window: ResumeWindow = .min10) -> String {
    switch window {
    case .min5: OctoStrings.p("playback.resume_window", count: 5)
    case .min10: OctoStrings.p("playback.resume_window", count: 10)
    case .min30: OctoStrings.p("playback.resume_window", count: 30)
    case .hour1: OctoStrings.t("playback.resume_window_hour")
    case .always: OctoStrings.t("playback.resume_window_always")
    }
}

/// How long the silent audio keepalive holds the background session after a pause.
/// Matches the chosen resume window (at least the 10-minute baseline, capped at 1 hour
/// so "Resume anyway" does not drain the battery overnight).
public func silentWaitSecondsForHeadset(anyOn: Bool, window: ResumeWindow) -> Double {
    guard anyOn else { return 600 }
    switch window {
    case .min5, .min10: return 600
    case .min30: return 1_800
    case .hour1, .always: return 3_600
    }
}

/// Headphones that can bring the music back: over a cable (a USB headset counts), or over
/// Bluetooth.
public enum HeadsetKind: String, Sendable { case wired = "Wired", bluetooth = "Bluetooth" }

/// The headphone switches and window, as the settings keep them.
public struct ResumePrefs: Sendable, Equatable {
    public var resumeWired = false
    public var resumeBluetooth = false
    public var resumeAlways = false
    public var resumeWindow: ResumeWindow = .min10

    public init(resumeWired: Bool = false, resumeBluetooth: Bool = false, resumeAlways: Bool = false, resumeWindow: ResumeWindow = .min10) {
        self.resumeWired = resumeWired
        self.resumeBluetooth = resumeBluetooth
        self.resumeAlways = resumeAlways
        self.resumeWindow = resumeWindow
    }
}

public func effectiveResumeWindow(_ prefs: ResumePrefs) -> ResumeWindow {
    (prefs.resumeAlways || prefs.resumeWindow == .always) ? .always : prefs.resumeWindow
}

public func effectiveResumeWindow(_ prefs: PlayerPrefs) -> ResumeWindow {
    (prefs.resumeAlways || prefs.resumeWindow == .always) ? .always : prefs.resumeWindow
}

/// The kind of an output by the system's name for its port: wired headphones, a USB headset,
/// Bluetooth music and Bluetooth LE. The speaker and Bluetooth for calls are neither.
public func headsetKind(portType: String) -> HeadsetKind? {
    switch portType {
    case "Headphones", "USBAudio": .wired
    case "BluetoothA2DPOutput", "BluetoothLE": .bluetooth
    default: nil
    }
}

/// Whether headphones that just connected should start the music: their kind is switched on,
/// nothing is playing, there is a queue, no phone/VoIP call is active, and either the music was
/// paused by the output going away within the chosen resume window, or "Resume anyway" is selected.
public func shouldResumeOnConnect(
    _ kind: HeadsetKind,
    prefs: ResumePrefs,
    playing: Bool,
    hasQueue: Bool,
    lostOutputAt: Int?,
    now: Int,
    inCall: Bool = false,
) -> Bool {
    let wanted = kind == .wired ? prefs.resumeWired : prefs.resumeBluetooth
    if !wanted || playing || !hasQueue || inCall { return false }
    let window = effectiveResumeWindow(prefs)
    guard let limitMs = window.windowMs else { return true }
    guard let lostOutputAt else { return false }
    return (0...limitMs).contains(now - lostOutputAt)
}

/// Whether music carries on on the phone when playing on another device (AirPlay) ends. Picking
/// the phone moves the music across as it was. When it ends any other way (the device went away,
/// or was taken over from elsewhere), the music pauses unless the listener asked for it to keep
/// playing.
public func playsOnReturn(wasPlaying: Bool, chosen: Bool, keepPlaying: Bool) -> Bool {
    wasPlaying && (chosen || keepPlaying)
}

/// The sound needs a moment to move to newly connected headphones; Bluetooth takes longer than a
/// cable. Playing sooner would start on the speaker.
public let wiredSettleMs = 500
public let bluetoothSettleMs = 1_500

/// Songs played this recently are not picked again by Autoplay.
public let autoplayRecentPlays = 50

/// How near the end of the last song Autoplay's songs go in: early enough for the server to
/// answer and for a crossfade to load the next one.
public let autoplayLeadMs = 20_000
public let autoplayLoadAheadMs = 15_000

/// How often Autoplay looks at how far into the last song the player is.
public let autoplayWatchEveryMs = 1_000

/// Whether it is time to add songs: Autoplay is on, repeat is off, nothing comes after the song
/// that is on, and it is within `leadMs` of its end.
public func autoplayDue(_ enabled: Bool, repeatMode: RepeatMode, hasNext: Bool, remainingMs: Int, leadMs: Int) -> Bool {
    enabled && repeatMode == .off && !hasNext && remainingMs <= leadMs
}

/// How far ahead of the end Autoplay adds: a planned blend can start up to
/// `longestEarlyExitMs` before the end.
public func autoplayLead(crossfadeMs: Int) -> Int {
    let early = crossfadeMs > 0 ? longestEarlyExitMs : 0
    return max(autoplayLeadMs, crossfadeMs + early + autoplayLoadAheadMs)
}
