import Foundation
import Testing
@testable import OctoKit

/// Set from another thread by a reading's analysis hook.
private final class TapHookFlag: @unchecked Sendable {
    var value = false
}

@Suite struct LiveTapWindowTests {
    /// One second at 1 kHz of a 500 Hz tone at `db` (samples of plus and minus its amplitude), so
    /// every 10 ms hop reads exactly `db`.
    func toneSecond(_ db: Double) -> [Float] {
        let amplitude = Float(pow(10, db / 20))
        return (0..<1_000).map { $0 % 2 == 0 ? amplitude : -amplitude }
    }

    /// One minute at 8 kHz of the automix tests' beat at 100 BPM from 0 (a kick on every bar and a
    /// click on every beat over a quiet pad, the layers of `AutomixCases`' beat songs). A minute holds
    /// exactly 100 beats, so minutes pushed one after another keep the beat's grid.
    func beatMinute() -> [Float] {
        SyntheticSong(rate: 8_000, channels: 1, lengthMs: 60_000, layers: [
            SongLayer("tone", 0, 60_000, hz: 300, db: -26),
            SongLayer("pulse", 0, 60_000, hz: 60, db: -6, bpm: 100, firstMs: 0, every: 4, decayMs: 80),
            SongLayer("pulse", 0, 60_000, hz: 2_000, db: -16, bpm: 100, firstMs: 0, every: 1, decayMs: 10),
        ]).renderMono(0, 60_000)
    }

    /// `seconds` of 48 kHz stereo pushed in 4,096-frame buffers, as the render thread hands them on.
    func pushStereo(_ feed: LiveTapFeed, seconds: Double) {
        let left = UnsafeMutablePointer<Float>.allocate(capacity: 4_096)
        let right = UnsafeMutablePointer<Float>.allocate(capacity: 4_096)
        defer {
            left.deallocate()
            right.deallocate()
        }
        left.initialize(repeating: 0.5, count: 4_096)
        right.initialize(repeating: -0.5, count: 4_096)
        var frames = Int(seconds * 48_000)
        while frames > 0 {
            let n = min(4_096, frames)
            feed.push(channels: [left, right], frames: n)
            frames -= n
        }
    }

    /// Room for the 30 minutes kept and the 5 dropped at a time, 210,000 hops; the allocator may
    /// round it up to a whole page.
    func capacitiesHoldTheWindow(_ tap: LiveTap) -> Bool {
        tap.capacities.allSatisfy { $0 >= 210_000 && $0 <= 218_192 }
    }

    // Fails without the window: the whole 50 minutes read as one, so the 75th percentile lands in
    // the loud part (about -6 dB), and 300,000 hops are held. Fails without the reserve: the
    // arrays start at 1,024 and doubling takes them to 262,144.
    @Test func aLongEntryReadsItsLastThirtyMinutesAndHoldsNoMoreThanTheWindow() {
        let tap = LiveTap(sampleRate: 1_000, channels: 1)
        #expect(capacitiesHoldTheWindow(tap))
        let loud = toneSecond(-6)
        let quiet = toneSecond(-30)
        var heldSnapshot: TapSnapshot?
        for second in 0..<3_000 {
            tap.push(second < 1_200 ? loud : quiet)
            #expect(tap.heldHops <= 210_000)
            // Just after the first drop (210,000 hops), a reading's snapshot shares the arrays and
            // is held over the next 400 hops.
            if second == 2_099 {
                #expect(tap.heldHops == 180_000)
                heldSnapshot = tap.snapshot()
            }
            if (2_100...2_103).contains(second) || second % 100 == 99 { #expect(capacitiesHoldTheWindow(tap), "second \(second)") }
            if second == 2_103 {
                #expect(tap.heldHops == 180_400)
                #expect(heldSnapshot?.envelope.size == 180_000)
                #expect(heldSnapshot?.envelope.startMs == 300_000)
                #expect(heldSnapshot?.heardMs == 2_100_000)
                heldSnapshot = nil
            }
        }
        #expect(tap.heardMs() == 3_000_000)
        #expect(tap.heldHops == 180_000)
        let body = tap.bodyLevelDb()
        #expect(body != nil)
        #expect(abs((body ?? 0) + 30) <= 0.5, "\(String(describing: body))")
        #expect(tap.snapshot().envelope.startMs == 1_200_000)
    }

    // Fails when the scouts' builder took the window's room: a scout would hold 3.4 MB for 45 s.
    @Test func aScoutsBuilderKeepsItsSmallStart() {
        let builder = EnvelopeBuilder(sampleRate: 48_000, channels: 2, startMs: 0)
        #expect(builder.capacities.allSatisfy { $0 >= 1_024 && $0 < 2_048 }, "\(builder.capacities)")
    }

    // Fails when the window drops or moves anything in the first 30 minutes (a 1 minute window:
    // the last minute is the quiet part, so the body level's bits differ), or when a reading
    // made from one snapshot differs from the tap's own answers.
    @Test func readingsInTheFirstThirtyMinutesAreBitForBitTheWholeSongs() throws {
        let tap = LiveTap(sampleRate: 8_000, channels: 1)
        let whole = EnvelopeBuilder(sampleRate: 8_000, channels: 1, startMs: 0)
        let loud = beatMinute()
        let quiet = loud.map { $0 * 0.25 }
        for minute in 0..<29 {
            let samples = minute < 15 ? loud : quiet
            tap.push(samples)
            whole.push(samples)
        }
        #expect(tap.heardMs() == 1_740_000)
        #expect(whole.heardMs == 1_740_000)
        let envelope = whole.build()
        let found = SectionAnalysis.of(envelope).features.tempo
        let trusted = found.flatMap { $0.confident ? $0.bpm : nil }
        let tempo = tap.tempoPrior()
        // Both sides must find the beat, or nil == nil would pass the bit check below.
        try #require(tempo != nil)
        try #require(trusted != nil)
        let body = tap.bodyLevelDb()
        #expect(body != nil)
        #expect(body?.bitPattern == bodyLevelOf(envelope)?.bitPattern)
        #expect(abs((tempo ?? 0) - 100) <= 1, "\(String(describing: tempo))")
        #expect(tempo?.bitPattern == trusted?.bitPattern)
        #expect(TapReading.of(tap.snapshot()) == TapReading(heardMs: tap.heardMs(), bodyLevelDb: body, tempoPrior: tempo))
    }

    // Fails when a station's start keeps a tap: its reading reports 1,000 ms heard.
    @Test func aStationNeverFeedsTheTap() {
        let feed = LiveTapFeed(drivesItself: false)
        let processor = DeckProcessor(keepActive: { true }, tap: feed, stage: nil)
        processor.configure(sampleRate: 48_000, channels: 2)
        var left = [Float](repeating: 0.5, count: 4_800)
        var right = [Float](repeating: -0.5, count: 4_800)
        func play(seconds: Int) {
            for _ in 0..<(seconds * 10) {
                left.withUnsafeMutableBufferPointer { l in
                    right.withUnsafeMutableBufferPointer { r in processor.process([l.baseAddress!, r.baseAddress!], frames: 4_800) }
                }
                feed.tick()
            }
        }
        processor.flush(streamStartMs: 0, entryId: "s", listens: false)
        play(seconds: 1)
        #expect(feed.reading("s") == nil)
        #expect(processor.heldHops == 0)
        processor.flush(streamStartMs: 0, entryId: "t", listens: true)
        play(seconds: 5)
        #expect(feed.reading("t")?.heardMs == 5_000)
        #expect(processor.heldHops == 500)
        #expect(feed.reading("s") == nil)
    }

    // Fails with a constant pace: the tenth empty drain still answers 100 ms.
    @Test func theDrainSlowsWhenIdleAndComesBackAtOnce() {
        var pace = TapDrainPace()
        var waits: [Int] = []
        for _ in 0..<11 { waits.append(pace.after(moved: false)) }
        #expect(waits == [100, 100, 100, 100, 100, 100, 100, 100, 100, 1_000, 1_000])
        let back = pace.after(moved: true)
        #expect(back == 100)
        #expect(pace.emptyDrains == 0)

        let feed = LiveTapFeed(drivesItself: false)
        #expect(!feed.hasTimer)
        feed.begin("q:1", sampleRate: 48_000, channels: 2, listens: true)
        #expect(!feed.hasTimer)
        // The song's start is taken: busy.
        feed.tick()
        #expect(feed.drainIntervalMs == 100)
        for _ in 0..<9 { feed.tick() }
        #expect(feed.drainIntervalMs == 100)
        feed.tick()
        #expect(feed.drainIntervalMs == 1_000)
        pushStereo(feed, seconds: 0.1)
        feed.tick()
        #expect(feed.drainIntervalMs == 100)
        #expect(!feed.hasTimer)
    }

    // Fails with a longer idle wait (3 s: 3.1 s of sound overflows the 2.7 s ring and buffers
    // are dropped) or a smaller ring.
    @Test func soundThatStartsDuringAnIdleWaitAllReachesTheTap() {
        let feed = LiveTapFeed(drivesItself: false)
        feed.begin("q:1", sampleRate: 48_000, channels: 2, listens: true)
        feed.tick()
        for _ in 0..<TapDrainPace.idleAfter { feed.tick() }
        #expect(feed.drainIntervalMs == TapDrainPace.idleMs)
        // The longest the worker can wait from sound starting to its drain.
        let worstMs = TapDrainPace.idleMs + TapDrainPace.busyMs
        pushStereo(feed, seconds: Double(worstMs) / 1_000)
        feed.tick()
        #expect(feed.reading("q:1")?.heardMs == worstMs)
    }

    // Fails when the analysis runs under the feed's lock: the drain on the other thread finds the
    // lock taken.
    @Test func aReadingLetsTheDrainRunWhileItAnalyzes() {
        let feed = LiveTapFeed(drivesItself: false)
        feed.begin("q:1", sampleRate: 48_000, channels: 2, listens: true)
        pushStereo(feed, seconds: 2)
        let drained = TapHookFlag()
        feed.analysisHook = {
            let done = DispatchSemaphore(value: 0)
            Thread {
                drained.value = feed.tryDrain()
                done.signal()
            }.start()
            done.wait()
        }
        let reading = feed.reading("q:1")
        feed.analysisHook = nil
        #expect(drained.value)
        #expect(reading?.heardMs == 2_000)
    }
}
