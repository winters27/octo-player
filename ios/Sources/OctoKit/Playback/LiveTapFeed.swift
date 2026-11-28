import Dispatch
import Foundation
import Synchronization

/// Room for about 2.7 s of 48 kHz stereo between the audio thread and the worker; anything that
/// does not fit is dropped.
public let tapRingSamples = 1 << 18

/// How often the worker takes what the audio thread left for it while sound comes in.
public let tapDrainMs = 100

/// Song starts the feed has room for before the worker takes them, so the audio thread never
/// grows the list.
private let startsReserved = 16

/// What a deck's LiveTap knows about the song it is playing: how much of it has been heard, its
/// body level, and its tempo when that is trusted.
public struct TapReading: Sendable, Equatable {
    public var heardMs: Int
    public var bodyLevelDb: Double?
    public var tempoPrior: Double?

    public init(heardMs: Int, bodyLevelDb: Double?, tempoPrior: Double?) {
        self.heardMs = heardMs
        self.bodyLevelDb = bodyLevelDb
        self.tempoPrior = tempoPrior
    }

    /// The reading of a tap's snapshot: its body level, and its tempo when trusted, the octave
    /// picked by `tagBpm`. Runs on the caller's thread with no lock held.
    public static func of(_ snapshot: TapSnapshot, tagBpm: Double? = nil) -> TapReading {
        let tempo = SectionAnalysis.of(snapshot.envelope, tagBpm: tagBpm).features.tempo
        return TapReading(heardMs: snapshot.heardMs, bodyLevelDb: bodyLevelOf(snapshot.envelope),
                          tempoPrior: tempo.flatMap { $0.confident ? $0.bpm : nil })
    }
}

/// How much of a song a LiveTap has heard and the envelope it holds, taken at one moment.
public struct TapSnapshot: Sendable {
    public let heardMs: Int
    public let envelope: SectionEnvelope

    public init(heardMs: Int, envelope: SectionEnvelope) {
        self.heardMs = heardMs
        self.envelope = envelope
    }
}

/// Feeds a deck's sound to a LiveTap without slowing the audio thread down: the audio thread
/// only copies samples into a ring, and a worker takes them from there into the tap of the song
/// they belong to. A new song (or a new format) starts a new tap exactly where its first sample
/// is in the ring; a song it does not listen to (a radio station) has no tap. Samples in the
/// ring are interleaved. The worker's timer is made with the feed and slows down while nothing
/// comes in (`TapDrainPace`); a feed made with `drivesItself` false has no timer, and its
/// owner calls `tick()`.
public final class LiveTapFeed: @unchecked Sendable {
    /// One low-priority queue every feed's worker runs on.
    public static let sharedWorker = DispatchQueue(label: "octo-live-tap", qos: .background)

    private let worker: DispatchQueue
    private let drivesItself: Bool
    private let ring: UnsafeMutablePointer<Float>

    /// Absolute sample counts: written by the audio thread, read by the worker.
    private let written = Atomic<Int>(0)
    private let read = Atomic<Int>(0)

    private struct Start {
        let at: Int
        let entryId: String?
        let sampleRate: Int
        let channels: Int
        let listens: Bool
    }

    private let starts: Mutex<[Start]>
    private let lock = NSLock()
    private var tap: LiveTap?
    private var tapEntry: String?
    private let timerLock = NSLock()
    private var timer: DispatchSourceTimer?
    private var pace = TapDrainPace()
    private var intervalMs = tapDrainMs
    /// Called by a reading after it lets go of the lock and before it analyzes, for checks.
    var analysisHook: (@Sendable () -> Void)?

    public init(worker: DispatchQueue = LiveTapFeed.sharedWorker, drivesItself: Bool = true) {
        self.worker = worker
        self.drivesItself = drivesItself
        ring = .allocate(capacity: tapRingSamples)
        ring.initialize(repeating: 0, count: tapRingSamples)
        var reserved: [Start] = []
        reserved.reserveCapacity(startsReserved)
        starts = Mutex(reserved)
        if drivesItself { startTimer() }
    }

    deinit {
        close()
        ring.deallocate()
    }

    /// Makes and starts the worker's timer at the busy pace. `timerLock` is held, or the feed is
    /// still being made.
    private func startTimer() {
        pace = TapDrainPace()
        intervalMs = TapDrainPace.busyMs
        let source = DispatchSource.makeTimerSource(queue: worker)
        source.schedule(deadline: .now() + .milliseconds(intervalMs), repeating: .milliseconds(intervalMs))
        source.setEventHandler { [weak self] in self?.tick() }
        timer = source
        source.resume()
    }

    /// Audio thread: the samples from here on are the start of this song. A song it does not
    /// listen to keeps no tap.
    public func begin(_ entryId: String?, sampleRate: Int, channels: Int, listens: Bool) {
        let at = written.load(ordering: .acquiring)
        starts.withLock { $0.append(Start(at: at, entryId: entryId, sampleRate: sampleRate, channels: channels, listens: listens)) }
        guard drivesItself else { return }
        timerLock.lock()
        defer { timerLock.unlock() }
        // Only after a close: the timer is made with the feed.
        if timer == nil { startTimer() }
    }

    /// Audio thread: interleaved samples heard by the listener.
    public func push(_ samples: UnsafePointer<Float>, count: Int) {
        let w = written.load(ordering: .relaxed)
        if count > tapRingSamples - (w - read.load(ordering: .acquiring)) { return }
        var at = w & (tapRingSamples - 1)
        var left = count
        var from = 0
        while left > 0 {
            let n = min(left, tapRingSamples - at)
            (ring + at).update(from: samples + from, count: n)
            from += n
            left -= n
            at = 0
        }
        written.store(w + count, ordering: .releasing)
    }

    public func push(_ samples: [Float], count: Int) {
        samples.withUnsafeBufferPointer { push($0.baseAddress!, count: count) }
    }

    /// Audio thread: `frames` frames held one buffer per channel, interleaved into the ring.
    public func push(channels buffers: [UnsafeMutablePointer<Float>], frames: Int) {
        let channels = buffers.count
        let count = frames * channels
        guard count > 0 else { return }
        let w = written.load(ordering: .relaxed)
        if count > tapRingSamples - (w - read.load(ordering: .acquiring)) { return }
        let mask = tapRingSamples - 1
        var at = w
        for i in 0..<frames {
            for ch in 0..<channels {
                ring[at & mask] = buffers[ch][i]
                at += 1
            }
        }
        written.store(w + count, ordering: .releasing)
    }

    /// Stops the worker for this feed; a later begin starts it again.
    public func close() {
        timerLock.lock()
        let source = timer
        timer = nil
        timerLock.unlock()
        source?.cancel()
    }

    /// Worker, or the owner of a feed that does not drive itself: one drain, then the wait until
    /// the next by `TapDrainPace`.
    public func tick() {
        let moved = drain()
        timerLock.lock()
        let next = pace.after(moved: moved)
        let changed = next != intervalMs
        intervalMs = next
        let source = timer
        timerLock.unlock()
        if changed, let source { source.schedule(deadline: .now() + .milliseconds(next), repeating: .milliseconds(next)) }
    }

    /// Worker: takes every sample written so far into its song's tap. Answers whether it took
    /// any sample or song start.
    @discardableResult
    public func drain() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return drainHeld()
    }

    /// A drain only when the lock is free at once, for checks: answers whether it ran.
    func tryDrain() -> Bool {
        guard lock.try() else { return false }
        defer { lock.unlock() }
        drainHeld()
        return true
    }

    /// The drain itself; `lock` is held.
    @discardableResult
    private func drainHeld() -> Bool {
        let end = written.load(ordering: .acquiring)
        let from = read.load(ordering: .relaxed)
        var r = from
        var started = false
        while r < end {
            let start = starts.withLock { $0.first }
            if let start, start.at <= r {
                starts.withLock { _ = $0.removeFirst() }
                take(start)
                started = true
                continue
            }
            let stop = start.map { $0.at < end ? $0.at : end } ?? end
            var left = stop - r
            var at = r & (tapRingSamples - 1)
            while left > 0 {
                let n = min(left, tapRingSamples - at)
                tap?.push(UnsafeBufferPointer(start: ring + at, count: n))
                left -= n
                at = 0
            }
            r = stop
            read.store(r, ordering: .releasing)
        }
        // A song that starts with no samples yet.
        while true {
            let start = starts.withLock { $0.first }
            guard let start, start.at <= r else { break }
            starts.withLock { _ = $0.removeFirst() }
            take(start)
            started = true
        }
        return started || r != from
    }

    /// A song starts: a new tap for it, or none when it is not listened to.
    private func take(_ start: Start) {
        tap = start.listens ? LiveTap(sampleRate: start.sampleRate, channels: start.channels) : nil
        tapEntry = start.entryId
    }

    /// Any thread: what the tap knows about this queue entry, or nil when it is not the song this
    /// deck is playing or the deck does not listen to it. `tagBpm`, the song's tag tempo, picks
    /// the octave of the tempo heard. The envelope is taken under the lock and analyzed after it
    /// is let go, so the worker never waits on the analysis.
    public func reading(_ entryId: String?, tagBpm: Double? = nil) -> TapReading? {
        drain()
        lock.lock()
        guard let current = tap, tapEntry == entryId else {
            lock.unlock()
            return nil
        }
        let snapshot = current.snapshot()
        lock.unlock()
        analysisHook?()
        return TapReading.of(snapshot, tagBpm: tagBpm)
    }

    /// Any thread: the hops the current song's tap holds, 0 with no tap.
    public var heldHops: Int {
        lock.lock()
        defer { lock.unlock() }
        return tap?.heldHops ?? 0
    }

    /// Whether a timer drives the drains, and the wait until the next one, for checks.
    var hasTimer: Bool {
        timerLock.lock()
        defer { timerLock.unlock() }
        return timer != nil
    }

    var drainIntervalMs: Int {
        timerLock.lock()
        defer { timerLock.unlock() }
        return intervalMs
    }
}
