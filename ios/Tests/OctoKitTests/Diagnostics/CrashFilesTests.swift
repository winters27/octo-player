import Foundation
import Testing
@testable import OctoKit

@Suite struct CrashFilesTests {
    private let ended = Date(timeIntervalSince1970: 1_764_756_000)

    private func make(_ writes: CrashFixtures.Writes = CrashFixtures.Writes()) -> (CrashFiles, CrashFixtures.Writes, URL) {
        let folder = CrashFixtures.folder()
        return (CrashFiles(folder: folder, write: writes.writer), writes, folder)
    }

    @Test func theMachineCopyIsWrittenFirstThenTheReadableFile() throws {
        let (files, writes, _) = make()
        let saved = try #require(files.save(payload: CrashFixtures.payload(message: "boom"), kind: .crash, endedAt: ended, nowMs: 1_000, pid: 7))
        let names = writes.all.map(\.name)
        #expect(names.count == 2)
        #expect(names[0].hasPrefix("raw-crash-"))
        #expect(names[1].hasPrefix("crash-"))
        #expect(names[0].dropFirst("raw-".count) == names[1][...])
        #expect(writes.all.allSatisfy { $0.protected })
        #expect(String(decoding: try Data(contentsOf: saved.url), as: UTF8.self).contains("boom"))
        #expect(files.newestCrash()?.contains("boom") == true)
    }

    @Test func noReadableFileWhenTheMachineCopyFailed() {
        let writes = CrashFixtures.Writes()
        writes.refusePrefix = "raw-crash-"
        let (files, _, _) = make(writes)
        #expect(files.save(payload: CrashFixtures.payload(), kind: .crash, endedAt: ended, nowMs: 1_000, pid: 7) == nil)
        #expect(!writes.all.contains { $0.name.hasPrefix("crash-") })
        #expect(files.readable().isEmpty)
    }

    @Test func theRawPrefixIsNotMatchedByTheReadableFilter() throws {
        let (files, _, folder) = make()
        try Data("{}".utf8).write(to: folder.appending(path: "raw-crash-2026-12-03-100000-1.json"))
        #expect(files.readable().isEmpty)
        try Data("{}".utf8).write(to: folder.appending(path: "crash-2026-12-03-100000.json"))
        #expect(files.readable().count == 1)
        #expect(files.files(kind: .crash).count == 1)
    }

    @Test func pairsAreDeletedTogether() throws {
        let (files, _, _) = make()
        for index in 0..<7 {
            files.save(payload: CrashFixtures.payload(), kind: .crash, endedAt: ended.addingTimeInterval(Double(index) * 10), nowMs: 1_000 + Int64(index), pid: 7)
        }
        #expect(files.readable().count == 5)
        let raws = files.files(kind: .crash)
        #expect(raws.count == 5)
        for raw in raws { #expect(FileManager.default.fileExists(atPath: files.twin(of: raw).path)) }
        #expect(raws.map(\.writeMs) == [1_002, 1_003, 1_004, 1_005, 1_006])
    }

    @Test func twoDeliveriesWithTheSameStampGetDifferentNames() throws {
        let (files, _, _) = make()
        let first = try #require(files.save(payload: CrashFixtures.payload(), kind: .crash, endedAt: ended, nowMs: 5_000, pid: 7))
        let second = try #require(files.save(payload: CrashFixtures.payload(), kind: .crash, endedAt: ended, nowMs: 5_000, pid: 7))
        #expect(first.key != second.key)
        #expect(second.serial == 2)
        #expect(CrashIds.reportId(installId: "i", itemKey: first.key) != CrashIds.reportId(installId: "i", itemKey: second.key))
    }

    @Test func aWriterThatRefusesTheProtectedClassGetsTheUnprotectedPairWithoutTheMessage() throws {
        let writes = CrashFixtures.Writes()
        writes.refuseProtected = true
        let (files, _, folder) = make(writes)
        let saved = try #require(files.save(payload: CrashFixtures.payload(message: "secret words"), kind: .crash, endedAt: ended, nowMs: 1_000, pid: 7))
        #expect(saved.unprotected)
        #expect(saved.url.lastPathComponent.hasSuffix("-np.json"))
        #expect(!String(decoding: try Data(contentsOf: saved.url), as: UTF8.self).contains("composedMessage"))
        let readable = try #require(files.readable().first)
        #expect(readable.lastPathComponent.hasSuffix("-np.json"))
        #expect(!String(decoding: try Data(contentsOf: readable), as: UTF8.self).contains("secret words"))
        #expect(writes.all.contains { !$0.protected && $0.name.hasPrefix("raw-crash-") })
        #expect(FileManager.default.fileExists(atPath: folder.path))
    }

    @Test func aWriterThatAcceptsTheProtectedClassKeepsTheMessage() throws {
        let (files, _, _) = make()
        let saved = try #require(files.save(payload: CrashFixtures.payload(message: "kept words"), kind: .crash, endedAt: ended, nowMs: 1_000, pid: 7))
        #expect(!saved.unprotected)
        #expect(String(decoding: try Data(contentsOf: saved.url), as: UTF8.self).contains("kept words"))
    }

    @Test func rawHangKeepsTheNewestFive() {
        let (files, _, _) = make()
        for index in 0..<7 { files.save(payload: CrashFixtures.payload(), kind: .hang, endedAt: ended, nowMs: 2_000 + Int64(index), pid: 7) }
        #expect(files.files(kind: .hang).map(\.writeMs) == [2_002, 2_003, 2_004, 2_005, 2_006])
        #expect(files.readable().isEmpty)
    }

    @Test func anOrphanRawCrashOlderThanSevenDaysIsDeleted() throws {
        let (files, _, _) = make()
        let old = try #require(files.save(payload: CrashFixtures.payload(), kind: .crash, endedAt: ended, nowMs: 1_000, pid: 7))
        try FileManager.default.removeItem(at: files.twin(of: old))
        files.sweep(nowMs: 1_000 + 6 * 86_400_000)
        #expect(files.files(kind: .crash).count == 1)
        files.sweep(nowMs: 1_000 + 8 * 86_400_000)
        #expect(files.files(kind: .crash).isEmpty)
    }

    @Test func overFourMegabytesDropsOtherThreadsThenKeepsMetadata() throws {
        let huge = String(repeating: "x", count: 4_500_000)
        let big: [String: Any] = [
            "callStackTree": ["callStacks": [
                ["threadAttributed": true, "callStackRootFrames": [CrashFixtures.frame("Octo", 1)]],
                ["threadAttributed": false, "callStackRootFrames": [CrashFixtures.frame(huge, 2)]],
            ]],
            "diagnosticMetaData": ["pid": 5],
        ]
        let data = try JSONSerialization.data(withJSONObject: big)
        let shrunk = CrashFiles.shrunk(data)
        #expect(shrunk.count < CrashFiles.maxBytes)
        let parsed = try #require(CrashRender.parse(shrunk))
        #expect(parsed.stacks.count == 1)
        #expect(parsed.stacks[0].attributed)
        let hugeAttributed: [String: Any] = [
            "callStackTree": ["callStacks": [["threadAttributed": true, "callStackRootFrames": [CrashFixtures.frame(huge, 2)]]]],
            "diagnosticMetaData": ["pid": 5],
        ]
        let metaOnly = CrashFiles.shrunk(try JSONSerialization.data(withJSONObject: hugeAttributed))
        let object = try #require(JSONSerialization.jsonObject(with: metaOnly) as? [String: Any])
        #expect(Set(object.keys) == ["diagnosticMetaData"])
    }

    @Test func thePidIsWrittenFromTheTypedValue() throws {
        let data = CrashFixtures.payload(pid: nil)
        #expect(CrashRender.parse(data)?.pid == nil)
        #expect(CrashRender.parse(CrashFiles.withPid(data, 777))?.pid == 777)
        #expect(CrashFiles.withPid(data, nil) == data)
    }

    @Test func aFileNameParsesIntoItsParts() throws {
        let file = try #require(CrashFiles.parse(URL(fileURLWithPath: "/x/raw-crash-2026-12-03-100000-1764756000123-2-np.json")))
        #expect(file.stamp == "2026-12-03-100000")
        #expect(file.writeMs == 1_764_756_000_123)
        #expect(file.serial == 2)
        #expect(file.unprotected)
        #expect(CrashFiles.parse(URL(fileURLWithPath: "/x/crash-2026-12-03-100000-1.json")) == nil)
        #expect(CrashFiles.parse(URL(fileURLWithPath: "/x/raw-hang-2026-12-03-100000-9.json"))?.kind == .hang)
    }
}
