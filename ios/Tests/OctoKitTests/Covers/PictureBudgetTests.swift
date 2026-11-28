import Foundation
import Testing
@testable import OctoKit

/// The size a picture is decoded at, its cost, the touch and trim rules, and the ledger of what a
/// picture cache holds.
@Suite struct PictureBudgetTests {
    @Test func aSquarePictureIsDecodedAtItsStepOrItsOwnSize() {
        #expect(PictureBudget.decodeSide(step: 600, width: 3000, height: 3000) == 600)
        #expect(PictureBudget.decodeSide(step: 600, width: 700, height: 700) == 700)
        #expect(PictureBudget.decodeSide(step: 600, width: 760, height: 760) == 600)
    }

    /// A picture that is not square keeps its short side on the step.
    @Test func aWidePictureKeepsItsShortSideOnTheStep() {
        #expect(PictureBudget.decodeSide(step: 600, width: 3000, height: 2000) == 900)
        #expect(PictureBudget.decodeSide(step: 600, width: 2000, height: 3000) == 900)
        #expect(PictureBudget.decodeSide(step: 600, width: 1000, height: 700) == 1000)
        #expect(PictureBudget.decodeSide(step: 600, width: 3000, height: 760) == 2369)
    }

    /// Over sides from 1 to 5,000 at every step: never larger than the picture, and the short side
    /// never below the step unless the picture's own is.
    @Test func noPictureIsDecodedLargerThanItIsOrSofterThanItsStep() {
        var wrong: [String] = []
        for step in serverCoverSizes {
            for width in stride(from: 1, through: 5_000, by: 13) {
                for height in stride(from: 1, through: 5_000, by: 17) where wrong.count < 5 {
                    let side = PictureBudget.decodeSide(step: step, width: width, height: height)
                    let long = max(width, height)
                    let short = min(width, height)
                    let shortDrawn = Double(side) * Double(short) / Double(long)
                    if side > long || side < 1 || (short >= step && shortDrawn < Double(step) - 1e-9) {
                        wrong.append("\(step): \(width)x\(height) gives \(side)")
                    }
                }
            }
        }
        #expect(wrong.isEmpty, "\(wrong)")
    }

    @Test func aDecodedPictureCostsFourBytesAPixel() {
        #expect(PictureBudget.cost(width: 600, height: 600) == 1_440_000)
        #expect(PictureBudget.cost(width: 1200, height: 900) == 4_320_000)
        #expect(PictureBudget.cost(width: 0, height: 600) == 0)
    }

    @Test func aFileIsTouchedAtMostOnceADay() {
        let now = Date(timeIntervalSince1970: 1_000_000)
        #expect(PictureBudget.shouldTouch(modified: now.addingTimeInterval(-(24 * 3600 + 1)), now: now))
        #expect(!PictureBudget.shouldTouch(modified: now.addingTimeInterval(-24 * 3600), now: now))
        #expect(!PictureBudget.shouldTouch(modified: now.addingTimeInterval(-23 * 3600), now: now))
    }

    @Test func aTrimIsDueOnceADay() {
        let day: Int64 = 86_400_000
        #expect(PictureBudget.trimDue(lastMs: nil, nowMs: 1_000))
        #expect(!PictureBudget.trimDue(lastMs: 0, nowMs: day))
        #expect(PictureBudget.trimDue(lastMs: 0, nowMs: day + 1))
        #expect(PictureBudget.trimDue(lastMs: day, nowMs: 5))
    }

    /// A folder past its limit lets the files used longest ago go until it is under its target;
    /// one at its limit keeps them all.
    @Test func aTrimLetsTheLongestUnusedGoUntilUnderItsTarget() {
        let base = Date(timeIntervalSince1970: 1_000_000)
        let files = (0..<10).map { CacheFile(name: "f\($0)", bytes: 100, modified: base.addingTimeInterval(Double(($0 * 7) % 10))) }
        #expect(CacheTrimPlan.deletions(files, within: DiskTrim(limit: 1_000, target: 500)).isEmpty)
        #expect(CacheTrimPlan.deletions(files, within: DiskTrim(limit: 999, target: 650)) == ["f0", "f3", "f6", "f9"])
    }

    /// Over many random folders: a trim never lets go of a file used more lately than one it keeps,
    /// and leaves the folder at or under its target.
    @Test func aTrimNeverLetsGoOfAFileUsedMoreLatelyThanOneItKeeps() {
        var seed: UInt64 = 7
        func next(_ bound: Int) -> Int {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int(seed >> 33) % bound
        }
        let base = Date(timeIntervalSince1970: 1_000_000)
        var wrong: [String] = []
        for round in 0..<200 where wrong.isEmpty {
            let files = (0..<(1 + next(40))).map { CacheFile(name: "f\($0)", bytes: Int64(1 + next(500)), modified: base.addingTimeInterval(Double(next(50)))) }
            let total = files.reduce(Int64(0)) { $0 + $1.bytes }
            let trim = DiskTrim(limit: Int64(next(Int(total) + 1)), target: Int64(next(Int(total) + 1)))
            let gone = Set(CacheTrimPlan.deletions(files, within: trim))
            let kept = files.filter { !gone.contains($0.name) }
            let newestGone = files.filter { gone.contains($0.name) }.map(\.modified).max()
            if let newestGone, let oldestKept = kept.map(\.modified).min(), newestGone > oldestKept {
                wrong.append("round \(round): let go of a file used at \(newestGone), kept one used at \(oldestKept)")
            }
            let left = kept.reduce(Int64(0)) { $0 + $1.bytes }
            if total > trim.limit && left > trim.target { wrong.append("round \(round): \(left) left over a target of \(trim.target)") }
            if total <= trim.limit && !gone.isEmpty { wrong.append("round \(round): trimmed a folder at its limit") }
        }
        #expect(wrong.isEmpty, "\(wrong)")
    }

    @Test func theLedgerAddsSubtractsAndNeverGoesBelowZero() {
        let ledger = PictureLedger()
        ledger.add(100)
        ledger.add(50)
        #expect(ledger.bytes == 150)
        ledger.subtract(120)
        #expect(ledger.bytes == 30)
        ledger.subtract(100)
        #expect(ledger.bytes == 0)
        ledger.add(-5)
        #expect(ledger.bytes == 0)
    }

    #if canImport(Darwin)
    /// A picture as a test cache holds it, with its cost.
    private final class Picture {
        let cost: Int

        init(_ cost: Int) { self.cost = cost }
    }

    /// Apple's own cache with the app's pattern (the delegate kept by its owner, every insert
    /// through `keep`, the ledger's lock taken only for its sums): after 120 inserts of known costs
    /// past the limit and 10 inserts for keys still held, the ledger equals the costs the cache
    /// still finds; after `removeAllObjects` it is 0 from the delegate's own subtractions. Apple's
    /// `NSCache` only, so the Mac runs it and Linux does not.
    @Test func theLedgerMatchesWhatARealCacheHolds() {
        let evictions = PictureEvictions(cost: { ($0 as? Picture)?.cost ?? 0 })
        let cache = NSCache<NSString, Picture>()
        cache.totalCostLimit = 1_000
        cache.delegate = evictions
        defer {
            cache.delegate = nil
            withExtendedLifetime(evictions) {}
        }
        let keys = (0..<120).map { "p\($0)" as NSString }
        for (index, key) in keys.enumerated() { evictions.keep(Picture(10 + index % 7 * 5), forKey: key, in: cache) }
        let held = keys.filter { cache.object(forKey: $0) != nil }.suffix(10)
        #expect(held.count == 10)
        for key in held { evictions.keep(Picture(40), forKey: key, in: cache) }
        let found = keys.compactMap { cache.object(forKey: $0)?.cost }.reduce(0, +)
        #expect(found > 0)
        #expect(evictions.ledger.bytes == found)
        cache.removeAllObjects()
        #expect(evictions.ledger.bytes == 0)
    }
    #endif
}
