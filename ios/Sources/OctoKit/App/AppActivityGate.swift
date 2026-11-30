import Foundation

// MARK: The first active

/// The app's first active in this run. Work that waits for the listener runs once, when the app
/// is first in front, through either of two doors: the app becoming active, or the car's screen
/// connecting (a launch for the car alone may never make the app active).
@MainActor
public final class AppActivityGate {
    /// Whether the app has been active, or the car has connected, in this run.
    public private(set) var isOpen = false
    private var waiting: [@MainActor () -> Void] = []

    public init() {}

    /// Runs `run` once the gate is open: at once when it already is.
    public func whenFirstActive(_ run: @escaping @MainActor () -> Void) {
        if isOpen {
            run()
        } else {
            waiting.append(run)
        }
    }

    /// The app became active.
    public func becameActive() { open() }

    /// The car's screen connected.
    public func carPlayConnected() { open() }

    private func open() {
        guard !isOpen else { return }
        isOpen = true
        let runs = waiting
        waiting = []
        for run in runs { run() }
    }
}

// MARK: The unlock

/// Whether this process can read the app's stores, as the unlock probe answers it.
public enum UnlockAnswer: String, Sendable {
    /// The phone has been unlocked since it started, and this process reads its settings.
    case unlocked
    /// The phone has not been unlocked since it started.
    case locked
    /// The phone has been unlocked, and this process, started before that, may still read its
    /// settings as empty.
    case notReady

    /// The word the log lines write for it.
    public var logWord: String {
        switch self {
        case .unlocked: "yes"
        case .locked: "no"
        case .notReady: "notready"
        }
    }
}

/// What reading the unlock probe's file found.
public enum UnlockFileRead: Sendable, Equatable {
    /// The file was read.
    case read
    /// There is no file.
    case missing
    /// The file is there and could not be read.
    case failed
}

/// The UserDefaults canary the unlock probe reads and writes, reached only through these two.
public struct UnlockCanary {
    /// Whether the canary reads true.
    public let read: () -> Bool
    /// Writes the canary.
    public let write: () -> Void

    public init(read: @escaping () -> Bool, write: @escaping () -> Void) {
        self.read = read
        self.write = write
    }
}

/// The unlock rule: the app's stores take the protection that makes them readable from the
/// phone's first unlock after it starts until it restarts, locked or not. A one-byte file with
/// that protection says whether it is readable now; a UserDefaults canary written with it says
/// whether this process reads UserDefaults, which a process started before the unlock may keep
/// reading as empty. The canary is read and written only after the file's read or make worked,
/// so a locked phone never has UserDefaults read or written by the probe.
public enum ProtectedDataProbe {
    /// `read` reads the probe file, `make` writes the new file beside it, `rename` moves that
    /// into the probe file's place. `startedLocked` is whether this process's first probe
    /// answered locked; the first probe itself passes false.
    public static func unlocked(read: () -> UnlockFileRead, make: () -> Bool, rename: () -> Bool,
                                canary: UnlockCanary, startedLocked: Bool) -> UnlockAnswer {
        switch read() {
        case .read:
            if canary.read() { return .unlocked }
            // A process that started locked may go on reading UserDefaults as empty; one that read
            // the file at its first probe read UserDefaults from the start, so its canary was lost.
            guard !startedLocked else { return .notReady }
            canary.write()
            return .unlocked
        case .missing:
            // The new file, then the canary, then the rename: a probe file in its place always had
            // its canary written first.
            guard make() else { return .locked }
            canary.write()
            guard rename() else { return .locked }
            return startedLocked ? .notReady : .unlocked
        case .failed:
            return .locked
        }
    }
}

// MARK: What the shell says

/// The words of the launch: the lines the launch shell shows under its picture, and the notice
/// a library that started over gives at the first active.
public enum LaunchWords {
    public static let newerFile = "This library was saved by a newer version of Octo, so it can't be shown here. Install the newer version to see it again."
    public static let cannotOpen = "Octo can't open its library right now. It will keep trying."
    public static let outOfSpace = "This phone is out of space, so Octo can't open its library. Free up some space and it will keep trying."
    public static let notReady = "Octo can't open its library yet. Close Octo and open it again."

    static let startedOverAlone = "Octo couldn't read its library on this phone, so it started a new one."
    static let startedOverKept = startedOverAlone + " Your server's library will copy again."
    static let lostDownloads = "Your downloaded songs went with the old library. Octo downloads your kept songs again as it copies; download any others again."

    /// The started-over notice: the copy line only for a phone that keeps a server, and the
    /// downloads line only beside it, when the set-aside downloads folder held downloads.
    public static func startedOver(keptServer: Bool, heldDownloads: Bool) -> String {
        guard keptServer else { return startedOverAlone }
        return heldDownloads ? startedOverKept + " " + lostDownloads : startedOverKept
    }
}

/// The line the launch shell shows under its picture. The raw values are the debug drive step's
/// names (`shell:newer`, `shell:cannotopen`, `shell:nospace`, `shell:notready`).
public enum LaunchLine: String, Sendable, CaseIterable {
    case newer
    case cannotOpen = "cannotopen"
    case outOfSpace = "nospace"
    case notReady = "notready"

    public var words: String {
        switch self {
        case .newer: LaunchWords.newerFile
        case .cannotOpen: LaunchWords.cannotOpen
        case .outOfSpace: LaunchWords.outOfSpace
        case .notReady: LaunchWords.notReady
        }
    }

    /// The car's words for the line, longest first, so a small screen has a short one. They name the
    /// condition alone: the car never asks for anything to be done on the phone.
    public var carWords: [String] {
        switch self {
        case .newer: ["This library was saved by a newer version of Octo.", "Newer library"]
        case .cannotOpen: [LaunchWords.cannotOpen, "Library unavailable"]
        case .outOfSpace: ["This phone is out of space, so Octo can't open its library.", "Phone out of space"]
        case .notReady: ["Octo can't open its library yet.", "Library not ready"]
        }
    }

    /// The shell state a drive script's `shell:` step asks for: steps split on `;`, the first
    /// `shell:` step with a known state wins.
    public static func driveShell(_ script: String) -> LaunchLine? {
        for step in script.split(separator: ";") {
            let step = step.trimmingCharacters(in: .whitespaces)
            guard step.hasPrefix("shell:"), let line = LaunchLine(rawValue: String(step.dropFirst(6))) else { continue }
            return line
        }
        return nil
    }
}

/// How ready the app is, as an App Intent that started it sees it at the end of its wait.
public enum LaunchReadiness: Sendable, Equatable {
    /// The parts exist.
    case ready
    /// The library was saved by a newer build: nothing is made in this run.
    case newer
    /// The probe answers not ready.
    case notReady
    /// Anything else: locked, the library still opening or failing to.
    case waiting
}

// MARK: Remote commands before the parts

/// The lock screen's, the headphones' and the car's buttons the launch holds.
public enum RemoteCommand: String, Sendable, CaseIterable {
    case play, pause, togglePlayPause, next, previous
}

/// What a held button answers the system.
public enum RemoteAnswer: Sendable, Equatable {
    case success
    case noActionableNowPlayingItem
}

/// The button pressed before the parts exist: the latest one only, with the time it came, handed
/// to the player when the parts are made, or dropped when it is older than 10 seconds by then.
public struct HeldCommand: Sendable, Equatable {
    /// What the player is asked to do with a kept press.
    public enum Kept: Sendable, Equatable { case resume, pause, next, previous }

    /// A press older than this when the parts are made is dropped.
    public static let keptSeconds: Double = 10

    public private(set) var command: RemoteCommand?
    public private(set) var at: Double = 0

    public init() {}

    /// Keeps `pressed`, made at `seconds`, in place of any earlier press, when the press can be
    /// acted on later; else keeps nothing at all.
    public mutating func take(_ pressed: RemoteCommand, at seconds: Double, canAct: Bool) -> RemoteAnswer {
        guard canAct else {
            clear()
            return .noActionableNowPlayingItem
        }
        command = pressed
        at = seconds
        return .success
    }

    /// The kept press for the parts made at `seconds`, and nothing kept after.
    public mutating func handOver(at seconds: Double) -> Kept? {
        defer { clear() }
        guard let command = self.command, seconds - at <= Self.keptSeconds else { return nil }
        return Self.kept(command)
    }

    public mutating func clear() {
        command = nil
        at = 0
    }

    /// Play and play or pause both resume: nothing played before the parts, and a toggle with an
    /// empty queue would shuffle the whole library.
    public static func kept(_ command: RemoteCommand) -> Kept {
        switch command {
        case .play, .togglePlayPause: .resume
        case .pause: .pause
        case .next: .next
        case .previous: .previous
        }
    }
}

// MARK: The launch gate

/// What one open of the catalog answered.
public enum LaunchOpenAnswer<Opened: Sendable>: Sendable {
    case opened(Opened)
    /// The file was saved by a newer build: nothing is made for the rest of the run.
    case newer
    /// The file cannot be opened now, with SQLite's primary code; it is tried again.
    case unavailable(code: Int32)
}

/// A wait the launch gate asked for, which it can call off.
public struct LaunchTimer {
    public let cancel: @MainActor () -> Void

    public init(cancel: @escaping @MainActor () -> Void) {
        self.cancel = cancel
    }
}

/// How long the app is active, with the library still not shown, before the shell says why.
public let launchLineWaitSeconds: Double = 10

/// SQLite's code for a full disk, which the shell names as being out of space.
private let sqliteFullCode: Int32 = 13

/// The launch, as a state: nothing is made until the probe says this process can read the
/// app's stores and the catalog has opened, and then the parts are made once. A newer file makes
/// nothing for the run; a catalog that cannot open is tried again on a growing wait and at once
/// at each door; a debug shell state shows its line and does nothing else.
@MainActor
public final class LaunchGate<Opened: Sendable, Parts: AnyObject & Sendable> {
    /// What the gate does outside itself, each on main.
    public struct Effects {
        /// Probes the unlock, passing whether this process's first probe answered locked.
        public var probe: @MainActor (_ startedLocked: Bool) -> UnlockAnswer
        /// Starts one open of the catalog; its answer comes back through `openAnswered`.
        public var open: @MainActor () -> Void
        /// Makes the parts from the opened catalog and the press kept for them.
        public var build: @MainActor (Opened, HeldCommand.Kept?) -> Parts
        /// Runs `run` after `seconds`, unless the timer is called off first.
        public var after: @MainActor (_ seconds: Double, _ run: @escaping @MainActor () -> Void) -> LaunchTimer
        /// Seconds on a clock that only moves forward.
        public var now: @MainActor () -> Double
        /// The line or the parts may have changed.
        public var changed: @MainActor () -> Void

        public init(probe: @escaping @MainActor (_ startedLocked: Bool) -> UnlockAnswer,
                    open: @escaping @MainActor () -> Void,
                    build: @escaping @MainActor (Opened, HeldCommand.Kept?) -> Parts,
                    after: @escaping @MainActor (_ seconds: Double, _ run: @escaping @MainActor () -> Void) -> LaunchTimer,
                    now: @escaping @MainActor () -> Double,
                    changed: @escaping @MainActor () -> Void) {
            self.probe = probe
            self.open = open
            self.build = build
            self.after = after
            self.now = now
            self.changed = changed
        }
    }

    /// The line a debug build's drive step asked for: shown, with nothing probed, opened or made.
    public let shell: LaunchLine?
    /// The probe's latest answer.
    public private(set) var unlock: UnlockAnswer?
    /// Whether this process's first probe answered locked; nil before it.
    public private(set) var startedLocked: Bool?
    /// An open of the catalog is running.
    public private(set) var opening = false
    /// The parts, once made.
    public private(set) var built: Parts?
    /// The catalog was saved by a newer build.
    public private(set) var newer = false
    /// The latest open's code while its answer was unavailable; nil once one opens.
    public private(set) var unavailableCode: Int32?
    /// The line the shell shows, if any.
    public private(set) var line: LaunchLine?

    private let effects: Effects
    private var held = HeldCommand()
    private var openFailures = 0
    private var notReadyAnswers = 0
    /// The timed next try: of the open after an unavailable answer, or of the probe while it
    /// answers not ready and the app is active.
    private var retry: LaunchTimer?
    private var activeWait: LaunchTimer?
    private var active = false
    /// The car's screen is connected: a not-ready answer probes again on its timer while it is,
    /// as while the app is active, since a launch for the car alone may never make the app active.
    private var car = false
    /// The app has been active for `launchLineWaitSeconds` in one stretch, at some time.
    private var longActive = false
    private var waiters: [Int: CheckedContinuation<Parts?, Never>] = [:]
    private var nextWaiter = 0

    public init(shell: LaunchLine?, effects: Effects) {
        self.shell = shell
        self.effects = effects
        line = shell
    }

    /// Waiters still waiting for the parts.
    public var waiting: Int { waiters.count }

    /// How ready the app is, for an App Intent.
    public var readiness: LaunchReadiness {
        if built != nil { return .ready }
        if newer { return .newer }
        if unlock == .notReady { return .notReady }
        return .waiting
    }

    /// The first probe, made once the doors are listened to.
    public func start() { door() }

    /// A door: the protected data turning available, the app becoming active, the window scene
    /// coming to the front, the car connecting, the downloads' events, or a waiter while nothing
    /// is open. It probes, and opens the catalog when the probe answers unlocked; no door counts
    /// as an unlock by itself. A timed next try waiting is replaced by this one.
    public func door() {
        guard shell == nil, built == nil, !newer, !opening else { return }
        retry?.cancel()
        retry = nil
        probe()
        update()
    }

    /// The app became active: a door, and the start of the wait before the shell says why.
    public func becameActive() {
        if !active {
            active = true
            if !longActive {
                activeWait = effects.after(launchLineWaitSeconds) { [weak self] in self?.activeLong() }
            }
        }
        door()
    }

    /// The app left the front: the wait before the shell's line and the timed probes stop.
    public func resignedActive() {
        active = false
        activeWait?.cancel()
        activeWait = nil
        if unlock == .notReady && !car {
            retry?.cancel()
            retry = nil
        }
    }

    /// The car's screen connected: a door, and the timed probes run while it stays connected.
    public func carConnected() {
        car = true
        door()
    }

    /// The car's screen went away: the timed probes stop unless the app is active.
    public func carDisconnected() {
        car = false
        if unlock == .notReady && !active {
            retry?.cancel()
            retry = nil
        }
    }

    /// The words the car's screen shows while the parts are not made: the shell's lines, at once,
    /// since the car shows no shell and never waits for the app to be active a while.
    public var carLine: LaunchLine? {
        if let shell { return shell }
        if built != nil { return nil }
        if newer { return .newer }
        return storeLine
    }

    /// The answer of the open the gate started.
    public func openAnswered(_ answer: LaunchOpenAnswer<Opened>) {
        guard opening else { return }
        switch answer {
        case .opened(let opened):
            unavailableCode = nil
            openFailures = 0
            // The parts are made while the open still counts as running, so no door can start
            // another open meanwhile.
            let parts = effects.build(opened, held.handOver(at: effects.now()))
            opening = false
            built = parts
            answerWaiters(parts)
        case .newer:
            opening = false
            newer = true
            held.clear()
            answerWaiters(nil)
        case .unavailable(let code):
            opening = false
            unavailableCode = code
            openFailures += 1
            held.clear()
            retry = effects.after(CatalogOpenPolicy.wait(afterFailures: openFailures)) { [weak self] in self?.door() }
        }
        update()
    }

    /// A button pressed before the parts exist: kept while the catalog opens; refused, and
    /// nothing kept, while the stores cannot be read, after a newer file, while the latest open
    /// answered unavailable, or once the parts exist (their own buttons take it then).
    public func remote(_ command: RemoteCommand) -> RemoteAnswer {
        let canAct = shell == nil && built == nil && !newer && unlock == .unlocked && unavailableCode == nil
        return held.take(command, at: effects.now(), canAct: canAct)
    }

    /// The parts, waiting for them: a door when nothing is open. Nil after a newer file, in a
    /// debug shell state, and for a waiter whose task is canceled, whose wait alone ends.
    public func parts() async -> Parts? {
        if let built { return built }
        guard shell == nil, !newer else { return nil }
        door()
        if let built { return built }
        if newer { return nil }
        let id = nextWaiter
        nextWaiter += 1
        return await withTaskCancellationHandler {
            await withCheckedContinuation { (continuation: CheckedContinuation<Parts?, Never>) in
                if Task.isCancelled {
                    continuation.resume(returning: nil)
                } else {
                    waiters[id] = continuation
                }
            }
        } onCancel: {
            Task { @MainActor [weak self] in self?.endWait(id) }
        }
    }

    private func endWait(_ id: Int) {
        waiters.removeValue(forKey: id)?.resume(returning: nil)
    }

    private func answerWaiters(_ parts: Parts?) {
        let all = waiters
        waiters = [:]
        for continuation in all.values { continuation.resume(returning: parts) }
    }

    private func probe() {
        let answer = effects.probe(startedLocked ?? false)
        if startedLocked == nil { startedLocked = answer == .locked }
        unlock = answer
        switch answer {
        case .unlocked:
            notReadyAnswers = 0
            opening = true
            effects.open()
        case .notReady:
            notReadyAnswers += 1
            // Not ready probes again while the app is active or the car is connected; a locked
            // phone waits for a door.
            if active || car {
                retry = effects.after(CatalogOpenPolicy.wait(afterFailures: notReadyAnswers)) { [weak self] in self?.door() }
            }
        case .locked:
            notReadyAnswers = 0
        }
    }

    private func activeLong() {
        activeWait = nil
        longActive = true
        update()
    }

    private func update() {
        let next = currentLine()
        if next != line { line = next }
        effects.changed()
    }

    private func currentLine() -> LaunchLine? {
        if let shell { return shell }
        if built != nil { return nil }
        if newer { return .newer }
        // A slow open or a locked phone is not a failure: words come only after the app has been
        // active a while, and only for not ready or an open that answered unavailable.
        guard longActive else { return nil }
        return storeLine
    }

    /// Why the stores cannot be read now: not ready, or an open that answered unavailable.
    private var storeLine: LaunchLine? {
        switch unlock {
        case .notReady?:
            return .notReady
        case .unlocked?:
            guard let code = unavailableCode else { return nil }
            return code == sqliteFullCode ? .outOfSpace : .cannotOpen
        case .locked?, nil:
            return nil
        }
    }
}
