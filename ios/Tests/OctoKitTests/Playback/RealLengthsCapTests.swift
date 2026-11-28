import Foundation
import Testing
@testable import OctoKit

/// Real lengths keep the 5,000 learned most recently. The cap is written as a number here, so the
/// suite also builds against code without it.
@Suite struct RealLengthsCapTests {
    /// Counts what the lengths tell, from any thread.
    private final class Told: @unchecked Sendable {
        private let lock = NSLock()
        private var calls = 0
        private var most = 0

        func note(_ corrected: [String: Int]) {
            lock.withLock {
                calls += 1
                most = max(most, corrected.count)
            }
        }

        var count: Int { lock.withLock { calls } }
        var largest: Int { lock.withLock { most } }
    }

    /// The two learned longest ago go and read as listed; a changed length counts as learned now.
    @Test func theNewestLearnedLengthsAreKept() {
        let lengths = RealLengths()
        for i in 1...5_000 { lengths.learn("s\(i)", listedMs: 100_000, playerMs: 200_000) }
        #expect(lengths.learn("s2", listedMs: 100_000, playerMs: 210_000) == 210_000)
        lengths.learn("s5001", listedMs: 100_000, playerMs: 200_000)
        lengths.learn("s5002", listedMs: 100_000, playerMs: 200_000)
        #expect(lengths.corrected.count == 5_000)
        #expect(lengths.lengthMs("s1", listedMs: 100_000) == 100_000)
        #expect(lengths.lengthMs("s3", listedMs: 100_000) == 100_000)
        #expect(lengths.lengthMs("s2", listedMs: 100_000) == 210_000)
        #expect(lengths.lengthMs("s5002", listedMs: 100_000) == 200_000)
    }

    /// A changed length moves its song to the newest: it outlasts the next 4,999 songs learned,
    /// and goes with the 5,000th.
    @Test func aChangedLengthOutlastsTheNext4999() {
        let lengths = RealLengths()
        for i in 1...5_000 { lengths.learn("s\(i)", listedMs: 100_000, playerMs: 200_000) }
        lengths.learn("s1", listedMs: 100_000, playerMs: 220_000)
        for i in 5_001...9_999 { lengths.learn("s\(i)", listedMs: 100_000, playerMs: 200_000) }
        #expect(lengths.lengthMs("s1", listedMs: 100_000) == 220_000)
        lengths.learn("s10000", listedMs: 100_000, playerMs: 200_000)
        #expect(lengths.lengthMs("s1", listedMs: 100_000) == 100_000)
    }

    /// The same length again changes nothing: nothing is told, and the song does not count as
    /// learned now.
    @Test func theSameLengthAgainMovesNothing() {
        let lengths = RealLengths()
        let told = Told()
        lengths.onChange = { told.note($0) }
        for i in 1...5_000 { lengths.learn("s\(i)", listedMs: 100_000, playerMs: 200_000) }
        #expect(told.count == 5_000)
        #expect(lengths.learn("s1", listedMs: 100_000, playerMs: 200_000) == 200_000)
        #expect(told.count == 5_000)
        lengths.learn("s5001", listedMs: 100_000, playerMs: 200_000)
        #expect(lengths.lengthMs("s1", listedMs: 100_000) == 100_000)
        #expect(lengths.lengthMs("s2", listedMs: 100_000) == 200_000)
    }

    /// Eight threads learning at once lose no length and never hold more than the cap.
    @Test func learnsFromEightThreadsStayWithinTheCap() {
        let lengths = RealLengths()
        let told = Told()
        lengths.onChange = { told.note($0) }
        DispatchQueue.concurrentPerform(iterations: 8) { thread in
            for i in 0..<500 { lengths.learn("t\(thread)-\(i)", listedMs: 100_000, playerMs: 200_000) }
        }
        let first = lengths.corrected
        #expect(first.count == 4_000)
        let missing = (0..<8).flatMap { thread in (0..<500).map { "t\(thread)-\($0)" } }.filter { first[$0] == nil }
        #expect(missing.isEmpty, "\(missing.prefix(5))")
        DispatchQueue.concurrentPerform(iterations: 8) { thread in
            for i in 500..<1_000 { lengths.learn("t\(thread)-\(i)", listedMs: 100_000, playerMs: 200_000) }
        }
        #expect(lengths.corrected.count == 5_000)
        #expect(told.largest <= 5_000)
        #expect(told.count == 8_000)
    }
}
