// Stand-ins for Octo Connect's tests: virtual time that only moves when a test moves it, a
// pretend server whose event stream the test feeds, and a pretend player.
import Foundation
@testable import OctoKit

/// Time that stands still until `advance`: each sleeper due on the way wakes at its own moment,
/// and what it does then runs before time moves on.
final class VirtualTime: ConnectTime, @unchecked Sendable {
    private struct Sleeper {
        let id: Int
        let at: Int64
        let wake: CheckedContinuation<Void, Error>
    }

    private let lock = NSLock()
    private var now: Int64 = 0
    var wallBase: Int64 = 1_000
    private var sleepers: [Sleeper] = []
    private var cancelled: Set<Int> = []
    private var nextId = 0

    func monoMs() -> Int64 { lock.withLock { now } }

    func wallMs() -> Int64 { lock.withLock { wallBase + now } }

    func sleep(ms: Int64) async throws {
        let (id, at) = lock.withLock { () -> (Int, Int64) in
            nextId += 1
            return (nextId, now + max(0, ms))
        }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (wake: CheckedContinuation<Void, Error>) in
                let early: Bool = lock.withLock {
                    if cancelled.remove(id) != nil { return true }
                    sleepers.append(Sleeper(id: id, at: at, wake: wake))
                    return false
                }
                if early { wake.resume(throwing: CancellationError()) }
            }
        } onCancel: {
            let found: CheckedContinuation<Void, Error>? = lock.withLock {
                if let index = sleepers.firstIndex(where: { $0.id == id }) { return sleepers.remove(at: index).wake }
                cancelled.insert(id)
                return nil
            }
            found?.resume(throwing: CancellationError())
        }
    }

    var waiting: Int { lock.withLock { sleepers.count } }

    @MainActor
    func advance(_ ms: Int64) async {
        let target = lock.withLock { now + ms }
        await drainMain()
        while true {
            let due: Sleeper? = lock.withLock {
                guard let next = sleepers.filter({ $0.at <= target }).min(by: { ($0.at, $0.id) < ($1.at, $1.id) }) else { return nil }
                sleepers.removeAll { $0.id == next.id }
                now = max(now, next.at)
                return next
            }
            guard let due else { break }
            due.wake.resume()
            await drainMain()
        }
        lock.withLock { now = target }
        await drainMain()
    }
}

/// Lets the main actor's waiting work run.
@MainActor
func drainMain() async {
    for _ in 0..<60 { await Task.yield() }
}

/// Waits a little real time for a check to hold, for work that leaves the main actor.
@MainActor
func eventually(_ check: @MainActor () -> Bool) async -> Bool {
    for _ in 0..<300 {
        if check() { return true }
        await drainMain()
        try? await Task.sleep(nanoseconds: 5_000_000)
    }
    return check()
}

/// A pretend Octo server. Frames sent while no stream is open wait for the next one, as a real
/// server's would be read once the app connects.
@MainActor
final class FakeConnect: ConnectTransport {
    enum Frame {
        case event(ConnectEvent)
        case end
        case fail(Error)
    }

    var opened = 0
    var commands: [(target: String, id: String, action: ConnectAction)] = []
    var acks: [(id: String, from: String?, ok: Bool, code: String?)] = []
    var reports: [ConnectReport] = []
    var transfers: [(to: String, from: String?)] = []
    var transferAnswer = ConnectTransferResult(ok: true)
    var accept = true
    var left = 0
    var ackAnswer = ConnectAckReply(ok: true)
    var resumes: [(base: String, expect: String?)] = []
    var resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.moved)
    /// Holds a take-here's answer until the test opens it.
    var resumeGate: ConnectGate?
    private var open: AsyncThrowingStream<ConnectEvent, Error>.Continuation?
    private var pending: [Frame] = []

    func events() -> AsyncThrowingStream<ConnectEvent, Error> {
        opened += 1
        let (stream, continuation) = AsyncThrowingStream<ConnectEvent, Error>.makeStream()
        open = continuation
        let waiting = pending
        pending = []
        for frame in waiting { deliver(frame) }
        return stream
    }

    func send(_ event: ConnectEvent) { deliver(.event(event)) }

    func end() { deliver(.end) }

    func fail(_ error: Error) { deliver(.fail(error)) }

    private func deliver(_ frame: Frame) {
        guard let open else {
            pending.append(frame)
            return
        }
        switch frame {
        case .event(let event): open.yield(event)
        case .end:
            open.finish()
            self.open = nil
        case .fail(let error):
            open.finish(throwing: error)
            self.open = nil
        }
    }

    func devices() async throws -> ConnectDevices { ConnectDevices() }

    /// How many reports to come fail as a dropped network would.
    var reportFailures = 0
    var failedReports: [ConnectReport] = []

    func report(_ report: ConnectReport) async throws -> ConnectStateReply {
        if reportFailures > 0 {
            reportFailures -= 1
            failedReports.append(report)
            throw URLError(.networkConnectionLost)
        }
        reports.append(report)
        return ConnectStateReply(ok: true)
    }

    func command(target: String, commandId: String, action: ConnectAction) async throws -> ConnectCommandReply {
        commands.append((target, commandId, action))
        return accept ? ConnectCommandReply(accepted: true, commandId: commandId) : ConnectCommandReply(errorCode: "target_offline")
    }

    /// Told of each answer as it reaches the pretend server.
    var onAck: (@MainActor () -> Void)?

    func ack(commandId: String, fromDeviceId: String?, ok: Bool, errorCode: String?, message: String?) async throws -> ConnectAckReply {
        acks.append((commandId, fromDeviceId, ok, errorCode))
        onAck?()
        return ackAnswer
    }

    var progresses: [(id: String, from: String?, atMs: Int64)] = []
    var progressAnswer = ConnectAckReply(ok: true)
    /// Holds a progress reply until the test opens it.
    var progressGate: ConnectGate?
    var clock: VirtualTime?

    func progress(commandId: String, fromDeviceId: String?) async throws -> ConnectAckReply {
        progresses.append((commandId, fromDeviceId, clock?.monoMs() ?? 0))
        if let progressGate { await progressGate.wait() }
        return progressAnswer
    }

    /// Holds a move's answer until the test opens it.
    var transferGate: ConnectGate?

    func transfer(to: String, from: String?, play: Bool) async throws -> ConnectTransferResult {
        transfers.append((to, from))
        if let transferGate { await transferGate.wait() }
        return transferAnswer
    }

    func resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) async throws -> ConnectResumeReply {
        resumes.append((fromBaseDeviceId, expectTrackId))
        if let resumeGate { await resumeGate.wait() }
        return resumeAnswer
    }

    func leave() async throws { left += 1 }
}

/// A door a command waits at until the test opens it.
@MainActor
final class ConnectGate {
    private var isOpen = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func wait() async {
        if isOpen { return }
        await withCheckedContinuation { waiters.append($0) }
    }

    func open() {
        isOpen = true
        for waiter in waiters { waiter.resume() }
        waiters = []
    }
}

/// A pretend player: what another device asks of it is written down, and it plays at once. With
/// a clock, its place moves while it plays, so a start that waits for sound hears it.
@MainActor
final class FakeConnectPlayer: ConnectPlayer {
    var now = LocalNow() {
        didSet { if now.playing != oldValue.playing || now.positionMs != oldValue.positionMs { mark() } }
    }
    var calls: [String] = []
    var clock: VirtualTime?
    /// Whether playing makes sound; false holds every start silent, as a stalled stream would.
    var sounds = true
    /// Whether a song given to play sits idle instead: not loading, not playing, no error.
    var idles = false
    var stops = 0
    private var markedAt: Int64 = 0
    private var markedMs: Int64 = 0

    private func mark() {
        markedMs = now.positionMs
        markedAt = clock?.monoMs() ?? 0
    }

    var sounding: ConnectSound {
        let elapsed = now.playing && sounds ? max(0, (clock?.monoMs() ?? 0) - markedAt) : 0
        return ConnectSound(playing: now.playing, waiting: now.buffering, positionMs: markedMs + elapsed, radio: now.radio,
                            trackId: now.current?.trackId, problem: now.problem)
    }

    func stopStart() {
        stops += 1
        calls.append("stopStart")
        now.playing = false
        now.loaded = false
        now.queue = []
        changed()
    }
    var played: [ServerPlay] = []
    var saves = 0
    var quietPauses = 0
    var sleepMs: Int?
    var playable = true
    weak var state: ConnectState?

    private func changed() { state?.localChanged() }

    func play() {
        calls.append("play")
        now.playing = true
        changed()
    }

    func pause() {
        calls.append("pause")
        now.playing = false
        changed()
    }

    func pauseQuietly() {
        calls.append("pauseQuietly")
        quietPauses += 1
        now.playing = false
        changed()
    }

    func next() { calls.append("next") }
    func previous() { calls.append("previous") }
    func seek(toMs: Int64) { calls.append("seek \(toMs)") }
    func setShuffle(_ on: Bool) { calls.append("shuffle \(on)") }
    func setRepeat(_ wire: String) { calls.append("repeat \(wire)") }

    func jumpTo(index: Int, trackId: String?) -> Bool {
        calls.append("jump \(index)")
        return now.queue.indices.contains(index)
    }

    func moveUpcoming(from: Int, to: Int) -> Bool {
        calls.append("move \(from) \(to)")
        return true
    }

    func remove(index: Int, trackId: String?) -> Bool {
        calls.append("remove \(index)")
        return true
    }

    func clearUpcoming() { calls.append("clear") }

    /// Songs the library does not know yet, each looked up on the server one at a time.
    var unresolved: Set<String> = []
    var resolveMsPerSong: Int64 = 0
    var time: VirtualTime?
    var filled: [ServerPlay] = []

    private func resolve(_ ids: [String]) async {
        guard let time, resolveMsPerSong > 0 else { return }
        for id in ids where unresolved.contains(id) { try? await time.sleep(ms: resolveMsPerSong) }
    }

    /// Songs that cannot play here (only on the sender, gone from the library).
    var unplayable: Set<String> = []

    /// Holds the song lookup until the test opens it.
    var lookupGate: ConnectGate?

    func playServerSongs(_ request: ServerPlay, stillWanted: @escaping @MainActor () -> Bool) async -> Bool {
        guard playable, !request.ids.allSatisfy(unplayable.contains) else { return false }
        await resolve(request.ids)
        if let lookupGate { await lookupGate.wait() }
        guard stillWanted() else { return false }
        played.append(request)
        now.loaded = true
        now.positionMs = request.positionMs
        now.current = ConnectNowPlaying(trackId: request.ids.indices.contains(request.start) ? request.ids[request.start] : nil)
        now.playing = request.play && !idles
        now.queue = request.ids.map { LocalQueueItem($0) }
        now.index = request.start
        changed()
        return true
    }

    func fillServerSongs(_ request: ServerPlay, stillWanted: @escaping @MainActor () -> Bool) async {
        var rest = request.ids
        if rest.indices.contains(request.start) { rest.remove(at: request.start) }
        await resolve(rest)
        guard stillWanted() else { return }
        filled.append(request)
        now.queue = request.ids.map { LocalQueueItem($0) }
        now.index = request.start
        if let shuffle = request.shuffle { now.shuffle = shuffle }
        changed()
    }

    func addServerSongs(_ ids: [String], next: Bool) async -> Bool {
        calls.append(next ? "playNext \(ids)" : "add \(ids)")
        return !ids.isEmpty
    }

    func playStation(id: String?, uuid: String?, stillWanted: @escaping @MainActor () -> Bool) async -> Bool {
        if let lookupGate { await lookupGate.wait() }
        guard stillWanted() else { return false }
        calls.append("station \(id ?? uuid ?? "")")
        guard id != nil else { return false }
        now.loaded = true
        now.radio = true
        now.playing = true
        changed()
        return true
    }

    func saveQueueNow() { saves += 1 }
    func cancelSleep() { calls.append("cancelSleep") }
    func startSleep(forMs: Int) { sleepMs = forMs }
    func sleepAtEndOfSong() { calls.append("sleepEnd") }
    func sleepAfterSongs(_ count: Int) { calls.append("sleepSongs \(count)") }
}

@MainActor
final class FakeConnectVolume: ConnectVolume {
    var level = 0.5
    var muted = false
    var controllable = true

    func set(_ level: Double) { self.level = level }
    func setMuted(_ muted: Bool) { self.muted = muted }
}
