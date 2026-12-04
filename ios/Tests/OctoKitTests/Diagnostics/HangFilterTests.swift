import Foundation
import Testing
@testable import OctoKit

@Suite struct HangFilterTests {
    private func file(_ ms: Int64, _ serial: Int = 1) -> CrashFile {
        CrashFile(url: URL(fileURLWithPath: "/x/raw-hang-2026-12-03-100000-\(ms)\(serial > 1 ? "-\(serial)" : "").json"), kind: .hang,
                  stamp: "2026-12-03-100000", writeMs: ms, serial: serial, unprotected: false)
    }

    @Test func hangsOfOneDeliveryWithTheSameSignatureFoldIntoOneGroup() {
        let groups = HangFilter.group([(file(100), "aaaa"), (file(100, 2), "aaaa"), (file(100, 3), "aaaa")])
        #expect(groups.count == 1)
        #expect(groups[0].count == 3)
        #expect(CrashWords.hangsInOneDelivery(3) == "3 hangs like this in one delivery")
    }

    @Test func differentSignaturesOrDeliveriesStaySeparate() {
        let groups = HangFilter.group([(file(100), "aaaa"), (file(100, 2), "bbbb"), (file(200), "aaaa")])
        #expect(groups.count == 3)
        #expect(groups.map { $0.lowest.writeMs } == [100, 100, 200])
    }

    @Test func theGroupIdComesFromTheLowestFileName() {
        let groups = HangFilter.group([(file(100, 3), "aaaa"), (file(100, 2), "aaaa"), (file(100), "aaaa")])
        #expect(groups[0].lowest.url.lastPathComponent == "raw-hang-2026-12-03-100000-100.json")
    }

    @Test func onlyHangsOfThreeSecondsOrMoreCount() {
        #expect(!HangFilter.counts(ms: 2_999))
        #expect(HangFilter.counts(ms: 3_000))
    }
}
