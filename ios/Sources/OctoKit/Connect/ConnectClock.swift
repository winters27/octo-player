// Time for Octo Connect: a monotonic clock that sleep, a new time zone or NTP never moves, the
// wall clock for queue revisions, and sleeps the tests can run on virtual time. Where another
// device's song is now, read on this clock from the server's last word; a seek held until the
// device catches up; and the queue cut to what a report carries.
import Foundation

public protocol ConnectTime: Sendable {
    func monoMs() -> Int64
    func wallMs() -> Int64
    func sleep(ms: Int64) async throws
}

public struct SystemConnectTime: ConnectTime {
    private static let origin = ContinuousClock.now

    public init() {}

    public func monoMs() -> Int64 {
        let parts = (ContinuousClock.now - Self.origin).components
        return parts.seconds * 1_000 + parts.attoseconds / 1_000_000_000_000_000
    }

    public func wallMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1_000) }

    public func sleep(ms: Int64) async throws {
        try await Task.sleep(for: .milliseconds(max(0, ms)))
    }
}

/// Waits for `work` at most `capMs`; past that answers `whenLong` and leaves `work` running.
@MainActor
public func waitAtMost<T: Sendable>(_ capMs: Int64, on time: ConnectTime, whenLong: T, _ work: @escaping @MainActor () async -> T) async -> T {
    let answer = FirstAnswer<T>()
    Task { @MainActor in answer.finish(await work()) }
    let timer = Task { @MainActor in
        do {
            try await time.sleep(ms: capMs)
            answer.finish(whenLong)
        } catch {}
    }
    let got = await answer.result()
    timer.cancel()
    return got
}

/// The first of several answers, handed over once.
@MainActor
private final class FirstAnswer<T: Sendable> {
    private var got: [T] = []
    private var waiter: CheckedContinuation<T, Never>?

    func finish(_ value: T) {
        guard got.isEmpty else { return }
        got = [value]
        waiter?.resume(returning: value)
        waiter = nil
    }

    func result() async -> T {
        if let first = got.first { return first }
        return await withCheckedContinuation { continuation in
            if let first = got.first {
                continuation.resume(returning: first)
            } else {
                waiter = continuation
            }
        }
    }
}

public struct ConnectAnchor: Sendable, Equatable {
    public var positionMs: Int64
    public var monoMs: Int64

    public init(_ positionMs: Int64, _ monoMs: Int64) {
        self.positionMs = positionMs
        self.monoMs = monoMs
    }
}

public enum ConnectClock {
    public static let seekSettleMs: Int64 = 1_500

    static func rate(_ device: ConnectDevice) -> Double {
        device.playbackRate.isFinite && device.playbackRate > 0 ? device.playbackRate : 1
    }

    private static func moving(_ device: ConnectDevice) -> Bool {
        device.playing && !device.buffering && device.online && device.current?.kind != ConnectTrackKind.radio
    }

    /// The anchor for `device` as a view the server stamped `serverNowMs` arrived at `monoMs`.
    public static func anchor(_ device: ConnectDevice, serverNowMs: Int64, monoMs: Int64) -> ConnectAnchor {
        let age = max(0, serverNowMs - device.updatedAtServerMs)
        let running = device.playing && !device.buffering && device.current?.kind != ConnectTrackKind.radio
        let ahead = running ? Int64(Double(age) * rate(device)) : 0
        return ConnectAnchor(device.positionMs + ahead, monoMs)
    }

    /// The position now, never past the song's end and never below zero.
    public static func position(_ device: ConnectDevice, _ anchor: ConnectAnchor?, monoMs: Int64) -> Int64 {
        guard let anchor else { return 0 }
        let elapsed = moving(device) ? Int64(Double(max(0, monoMs - anchor.monoMs)) * rate(device)) : 0
        let raw = anchor.positionMs + elapsed
        let duration = device.current?.durationMs ?? 0
        return max(0, duration > 0 ? min(raw, duration) : raw)
    }
}

/// A seek this device asked for, shown until the device reports past it or the settle time passes.
public struct SeekHold: Sendable, Equatable {
    public var positionMs: Int64
    public var atMonoMs: Int64
    public var revision: Int64

    public func settled(_ device: ConnectDevice, monoMs: Int64) -> Bool {
        device.revision > revision || monoMs - atMonoMs > ConnectClock.seekSettleMs
    }

    public func position(_ device: ConnectDevice, monoMs: Int64) -> Int64 {
        positionMs + (device.playing ? Int64(Double(max(0, monoMs - atMonoMs)) * ConnectClock.rate(device)) : 0)
    }
}

/// A queue cut to what a report carries: ids around the current song, and titled rows close to it.
public struct QueueWindow: Sendable, Equatable {
    public static let idsMax = 400
    public static let keepBefore = 50
    public static let rowsBefore = 5
    public static let rowsMax = 40

    public var count: Int
    public var offset: Int
    public var ids: [String]
    public var rowsFirst: Int
    public var rowsCount: Int

    public static func of(_ ids: [String], index: Int) -> QueueWindow {
        let count = ids.count
        let at = max(0, index)
        let offset = count > idsMax ? min(max(at - keepBefore, 0), count - idsMax) : 0
        let first = min(max(at - rowsBefore, 0), count)
        return QueueWindow(count: count, offset: offset, ids: Array(ids[offset..<min(offset + idsMax, count)]), rowsFirst: first,
                           rowsCount: min(count - first, rowsMax))
    }

    /// A list to send to another device: at most `idsMax` ids around `start`, and where `start` lands in them.
    public static func around(_ ids: [String], start: Int) -> (ids: [String], start: Int) {
        guard !ids.isEmpty else { return ([], 0) }
        let at = min(max(start, 0), ids.count - 1)
        let offset = min(max(at - keepBefore, 0), max(ids.count - idsMax, 0))
        return (Array(ids[offset..<min(offset + idsMax, ids.count)]), at - offset)
    }
}
