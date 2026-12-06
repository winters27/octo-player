import Foundation

/// What happens to a launch as it starts: the window scene connects, the app comes in front, or
/// one of the starts in the background (the refresh task, the background downloads' events, a
/// remote command, Siri, an App Intent, CarPlay).
public enum LaunchEvent: String, Sendable, CaseIterable {
    case scene, foreground, refresh, downloads, remote, siri, intent, carplay

    /// A start in the background, which settles the launch's kind by itself.
    public var isBackground: Bool { self != .scene && self != .foreground }
}

/// How far a launch got, in the order a launch gets there.
public enum LaunchPhase: String, Sendable, CaseIterable {
    case `init`, opened, data, player, stores, initEnd, firstFrame, active

    /// The phase's place in that order.
    public var rank: Int { Self.allCases.firstIndex(of: self) ?? 0 }
}

/// One event and when it happened, in wall-clock milliseconds.
public struct TimedLaunchEvent: Sendable, Equatable {
    public let event: LaunchEvent
    public let atMs: Int64

    public init(_ event: LaunchEvent, atMs: Int64) {
        self.event = event
        self.atMs = atMs
    }
}

/// When the launch window started, and the launch's kind once it is settled.
public struct LaunchWindow: Sendable, Equatable {
    public let startMs: Int64?
    /// `foreground` or `background:<reason>`; nil while an event could still settle it.
    public let kind: String?

    public init(startMs: Int64?, kind: String?) {
        self.startMs = startMs
        self.kind = kind
    }
}

/// One launch as `launch.json` keeps it: the facts the report shows, and the times its minutes
/// come from.
public struct StoredLaunch: Codable, Sendable, Equatable {
    public var time: String
    public var kind: String
    public var phase: String
    public var minutes: Int64
    public var footprintMb: Int64?
    public var current: Bool
    public var startedAtMs: Int64
    public var lastAliveAtMs: Int64
    /// The process id of this launch; nil in a record an older version wrote.
    public var pid: Int32?
    /// The launch screen's line (`LaunchLine`'s raw value) this launch showed, when it showed one.
    public var line: String?

    public init(time: String, kind: String, phase: String, minutes: Int64, footprintMb: Int64?, current: Bool, startedAtMs: Int64,
                lastAliveAtMs: Int64, pid: Int32? = nil, line: String? = nil) {
        self.pid = pid
        self.line = line
        self.time = time
        self.kind = kind
        self.phase = phase
        self.minutes = minutes
        self.footprintMb = footprintMb
        self.current = current
        self.startedAtMs = startedAtMs
        self.lastAliveAtMs = lastAliveAtMs
    }

    /// The launch as the report and the launch line read it.
    public var facts: LaunchFacts {
        LaunchFacts(time: time, kind: kind, phase: phase, minutes: minutes, footprintMb: footprintMb, current: current)
    }
}

/// The app's last launches in one small file, oldest first: how each started, the last phase it
/// reached, how long it ran and its footprint when last seen. A launch is added as its process
/// starts and the newest ten are kept. Each write goes beside the file and is moved over it, so a
/// reader never sees half of one; a file that is missing, empty or cannot be read is no record.
public final class LaunchRecord: @unchecked Sendable {
    public static let foregroundKind = "foreground"
    public static let unknownKind = "background:unknown"
    /// How long after the window's start an event still settles the kind.
    public static let windowMs: Int64 = 10_000
    public static let kept = BugDetails.launchesKept

    private let file: URL
    private let lock = NSLock()
    /// Whether this process's launch is the last one in the file.
    private var began = false

    public init(file: URL) {
        self.file = file
    }

    /// The kept launches, oldest first; nil when the file is missing, empty or cannot be read.
    public static func read(_ file: URL) -> [StoredLaunch]? {
        guard let data = try? Data(contentsOf: file), !data.isEmpty else { return nil }
        return try? JSONDecoder().decode([StoredLaunch].self, from: data)
    }

    /// Adds this process's launch, begun at `atMs` with `kind` until its window settles it, and
    /// answers the launch before it as the report reads it, or nil.
    @discardableResult
    public func begin(time: String, kind: String, atMs: Int64, pid: Int32? = nil) -> LaunchFacts? {
        lock.withLock {
            var all = Self.read(file) ?? []
            let before = all.last
            for index in all.indices { all[index].current = false }
            all.append(StoredLaunch(time: time, kind: kind, phase: LaunchPhase.`init`.rawValue, minutes: 0, footprintMb: nil, current: true,
                                    startedAtMs: atMs, lastAliveAtMs: atMs, pid: pid))
            save(Array(all.suffix(Self.kept)))
            began = true
            guard var previous = before else { return nil }
            previous.current = false
            return previous.facts
        }
    }

    /// The launch window started at `atMs`: the launch counts from there, and its time is that start.
    public func started(time: String, atMs: Int64) {
        update { launch in
            launch.time = time
            launch.startedAtMs = atMs
            launch.lastAliveAtMs = max(launch.lastAliveAtMs, atMs)
        }
    }

    /// The window settled the launch's kind.
    public func settled(kind: String) {
        update { $0.kind = kind }
    }

    /// This launch showed a launch screen line (`LaunchLine`'s raw value).
    public func screenLine(_ line: String) {
        update { $0.line = line }
    }

    /// This launch reached `phase` at `atMs`; a phase earlier than the one reached is never written back.
    public func phase(_ phase: LaunchPhase, atMs: Int64) {
        update { launch in
            if phase.rank > (LaunchPhase(rawValue: launch.phase)?.rank ?? -1) { launch.phase = phase.rawValue }
            launch.lastAliveAtMs = max(launch.lastAliveAtMs, atMs)
        }
    }

    /// This launch is alive at `atMs`, with this footprint when it was read; an unread one keeps the last.
    public func alive(footprintMb: Int64?, atMs: Int64) {
        update { launch in
            launch.lastAliveAtMs = max(launch.lastAliveAtMs, atMs)
            if let footprintMb { launch.footprintMb = footprintMb }
        }
    }

    /// Every kept launch as the report reads it, oldest first.
    public func facts() -> [LaunchFacts] {
        lock.withLock { (Self.read(file) ?? []).map(\.facts) }
    }

    /// The launch window and the kind its events give. The window starts at the first event, so
    /// launch code run early (a prewarm) counts nothing until the scene connects or a background
    /// start comes. The first `foreground` or background event at or after the start and within
    /// `windowMs` of it settles the kind: `foreground`, or `background:<reason>`; a scene alone
    /// settles nothing. With `nowMs` the answer is live: no kind while the window is open and
    /// unsettled, or before any event. Without it the window is over: an unsettled one, or none at
    /// all, is `background:unknown`.
    public static func kind(events: [TimedLaunchEvent], nowMs: Int64? = nil) -> LaunchWindow {
        let ordered = events.enumerated().sorted { a, b in
            a.element.atMs != b.element.atMs ? a.element.atMs < b.element.atMs : a.offset < b.offset
        }.map(\.element)
        guard let start = ordered.first?.atMs else {
            return LaunchWindow(startMs: nil, kind: nowMs == nil ? unknownKind : nil)
        }
        let end = start + windowMs
        if let settling = ordered.first(where: { $0.event != .scene && $0.atMs >= start && $0.atMs <= end }) {
            let kind = settling.event == .foreground ? foregroundKind : "background:" + settling.event.rawValue
            return LaunchWindow(startMs: start, kind: kind)
        }
        if let nowMs, nowMs <= end { return LaunchWindow(startMs: start, kind: nil) }
        return LaunchWindow(startMs: start, kind: unknownKind)
    }

    /// A phase line's `ms`: from the window's start, 0 for a phase reached before it.
    public static func phaseMs(reachedAtMs: Int64, windowStartMs: Int64) -> Int64 {
        max(0, reachedAtMs - windowStartMs)
    }

    /// True when the last two or more foreground launches ended within 5 seconds without ever
    /// recording a memory sample or launch-screen notice, so the shell can skip restoring scene
    /// state and break a startup crash loop.
    public static func needsSafeStart(_ launches: [StoredLaunch], excludingPid: Int32, quickMs: Int64 = 5_000) -> Bool {
        var streak = 0
        for launch in launches.reversed() {
            if launch.pid == excludingPid || launch.current { continue }
            guard launch.kind == foregroundKind, launch.line == nil else { continue }
            let ranMs = max(0, launch.lastAliveAtMs - launch.startedAtMs)
            if launch.footprintMb == nil && launch.minutes == 0 && ranMs < quickMs {
                streak += 1
                if streak >= 2 { return true }
            } else {
                break
            }
        }
        return false
    }

    private func update(_ change: (inout StoredLaunch) -> Void) {
        lock.withLock {
            guard began, var all = Self.read(file), var last = all.popLast() else { return }
            change(&last)
            last.minutes = max(0, last.lastAliveAtMs - last.startedAtMs) / 60_000
            all.append(last)
            save(all)
        }
    }

    private func save(_ launches: [StoredLaunch]) {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(launches) else { return }
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true,
                                                 attributes: LogFiles.folderAttributes)
        try? data.write(to: file, options: LogFiles.writeOptions)
    }
}
