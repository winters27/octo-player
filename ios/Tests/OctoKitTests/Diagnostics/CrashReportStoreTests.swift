import Foundation
import Testing
@testable import OctoKit

@Suite struct CrashReportStoreTests {
    private func report(_ id: String, at: String = "2026-12-03T10:00:00Z") -> CrashReport {
        CrashReport(id: id, platform: "iphone", os: nil, appVersion: "1.14.0", build: "200", system: "iOS", kind: "crash", happenedAt: at, signature: "s",
                    title: "t", problem: "p", place: "", message: nil, top: [], details: "d")
    }

    private func store(_ writes: CrashFixtures.Writes = CrashFixtures.Writes(), clock: @escaping @Sendable () -> Int64 = { 1_000 }) -> (CrashReportStore, URL) {
        let folder = CrashFixtures.folder().appending(path: "crash-reports")
        return (CrashReportStore.standalone(folder: folder, clock: clock, write: writes.writer), folder)
    }

    @Test func aReportIsStoredOnceAndADuplicateIsSkipped() {
        let (store, _) = store()
        guard case .stored(let record) = store.put(report("aaaa"), state: .waiting, serverId: "s1") else { Issue.record("not stored"); return }
        #expect(record.state == .waiting)
        #expect(record.storedAt == 1_000)
        #expect(store.put(report("aaaa"), state: .kept, serverId: nil) == .duplicate)
        #expect(store.count() == 1)
        #expect(store.get("aaaa")?.serverId == "s1")
        #expect(store.get("../etc") == nil)
        if case .failed = store.put(report("../x"), state: .kept, serverId: nil) {} else { Issue.record("an unsafe id was stored") }
    }

    @Test func newestTwentyAreKeptAndHeldAndWaitingGoLast() {
        let (store, _) = store()
        for index in 0..<22 {
            let id = String(format: "%04x", index)
            store.put(report(id, at: String(format: "2026-12-03T10:%02d:00Z", index)), state: index == 0 ? .waiting : .sent, serverId: "s")
        }
        #expect(store.count() == 20)
        #expect(store.get("0000") != nil)
        #expect(store.get("0001") == nil)
        #expect(store.get("0002") == nil)
        #expect(store.get("0003") != nil)
    }

    @Test func storedReportsAreWrittenWithTheClassCOption() {
        let writes = CrashFixtures.Writes()
        let (store, _) = store(writes)
        store.put(report("bbbb"), state: .waiting, serverId: "s")
        store.update("bbbb") { var next = $0; next.state = .sent; return next }
        #expect(writes.all.count == 2)
        #expect(writes.all.allSatisfy { $0.protected })
    }

    @Test func anUnreadableFileIsDeletedOnTheNextPut() throws {
        let (store, folder) = store()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data("not json".utf8).write(to: folder.appending(path: "dead.json"))
        store.put(report("cccc"), state: .kept, serverId: nil)
        #expect(!FileManager.default.fileExists(atPath: folder.appending(path: "dead.json").path))
    }

    @Test func releaseHeldMovesHeldRecordsAndClearsSignInWaits() {
        let (store, _) = store()
        store.put(report("dddd"), state: .held, serverId: "s", releaseAt: 5)
        store.put(report("eeee"), state: .waiting, serverId: "s")
        store.update("eeee") { var next = $0; next.retryAfter = Int64.max; return next }
        #expect(store.releaseHeld { _ in .waiting } == ["dddd"])
        #expect(store.get("dddd")?.state == .waiting)
        #expect(store.get("dddd")?.releaseAt == 0)
        #expect(store.clearSignInWaits() == 1)
        #expect(store.get("eeee")?.retryAfter == 0)
    }
}
