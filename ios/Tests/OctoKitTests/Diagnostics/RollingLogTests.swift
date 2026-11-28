import Foundation
import Testing
@testable import OctoKit

@Suite struct RollingLogTests {
    private func folder(_ name: String) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("rolling-\(name)-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    private func padded(_ n: Int, _ width: Int) -> String {
        let digits = String(n)
        return String(repeating: "0", count: max(0, width - digits.count)) + digits
    }

    /// 63 characters and the LF: 64 bytes a line.
    private func line(_ n: Int) -> String {
        let head = "line-" + padded(n, 4)
        return head + String(repeating: ".", count: 63 - head.count)
    }

    /// Red when the log never rolls, keeps a .2, or reads one file only.
    @Test func rollsAtTheCapAndReadsBothFilesOldestFirst() throws {
        let dir = try folder("roll")
        defer { try? FileManager.default.removeItem(at: dir) }
        let log = RollingLog(folder: dir, capBytes: 1_024)
        for n in 1...48 { log.append(line(n)) }
        let size = try dir.appendingPathComponent("memory.log").resourceValues(forKeys: [.fileSizeKey]).fileSize ?? -1
        #expect(size <= 1_024 + 64, "memory.log is \(size) bytes")
        #expect(FileManager.default.fileExists(atPath: dir.appendingPathComponent("memory.log.1").path))
        #expect(!FileManager.default.fileExists(atPath: dir.appendingPathComponent("memory.log.2").path))
        #expect(log.lastLines(20) == (29...48).map { line($0) })
        #expect(log.lastLines(5) == (44...48).map { line($0) })
        log.append("a\nb")
        #expect(log.lastLines(1) == ["a b"])
        log.append("c\r\nd")
        #expect(log.lastLines(1) == ["c  d"])
    }

    /// Red when a folder that cannot be made throws, or its line reads as written.
    @Test func aFolderThatCannotBeMadeLosesLinesWithoutThrowing() throws {
        let dir = try folder("blocked")
        defer { try? FileManager.default.removeItem(at: dir) }
        let blocker = dir.appendingPathComponent("not-a-folder")
        #expect(FileManager.default.createFile(atPath: blocker.path, contents: Data()))
        let log = RollingLog(folder: blocker.appendingPathComponent("logs"), capBytes: 1_024)
        #expect(!log.append(line(1)))
        #expect(log.lastLines(5).isEmpty)
    }

    /// Red when two logs of one folder, however it is spelled, take two locks, or another folder's
    /// log shares theirs.
    @Test func logsOfOneFolderShareOneLock() throws {
        let dir = try folder("locks")
        defer { try? FileManager.default.removeItem(at: dir) }
        let logs = dir.appendingPathComponent("logs")
        let other = dir.appendingPathComponent("other")
        try FileManager.default.createDirectory(at: logs, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: other, withIntermediateDirectories: true)
        let first = RollingLog(folder: logs)
        #expect(first.lock === RollingLog(folder: logs.appendingPathComponent("..").appendingPathComponent("logs"), name: "other.log").lock)
        #expect(first.lock === RollingLog(folder: URL(fileURLWithPath: logs.path)).lock)
        #expect(first.lock !== RollingLog(folder: other).lock)
    }

    /// A stress run beside the lock pin above: two logs on one folder, from four threads, keep every
    /// line whole and once, each thread's in order, and as many as one log alone keeps for the same
    /// lines. Red when they split, lose or double a line, or roll twice.
    @Test func twoLogsOnOneFolderNeverLoseSplitOrDoubleALine() throws {
        let threads = 4
        let perThread = 1_500
        let width = 31
        func line(_ thread: Int, _ n: Int) -> String {
            let head = "t\(thread)-" + padded(n, 5)
            return head + String(repeating: ".", count: width - head.count)
        }
        let alone = try folder("alone")
        let shared = try folder("shared")
        defer {
            try? FileManager.default.removeItem(at: alone)
            try? FileManager.default.removeItem(at: shared)
        }
        let one = RollingLog(folder: alone, capBytes: 512)
        for n in 0..<(threads * perThread) { one.append(line(0, n)) }
        let expected = one.lastLines(Int.max).count

        let logs = [RollingLog(folder: shared, capBytes: 512), RollingLog(folder: shared, capBytes: 512)]
        let lines = (0..<threads).map { thread in (0..<perThread).map { line(thread, $0) } }
        DispatchQueue.concurrentPerform(iterations: threads) { thread in
            for text in lines[thread] { logs[thread % 2].append(text) }
        }
        let kept = logs[0].lastLines(Int.max)
        #expect(kept.count == expected)
        let whole = try NSRegularExpression(pattern: #"^t[0-9]-[0-9]{5}\.+$"#)
        let broken = kept.filter { $0.count != width || whole.firstMatch(in: $0, range: NSRange(location: 0, length: ($0 as NSString).length)) == nil }
        #expect(broken.isEmpty, "\(broken)")
        #expect(Set(kept).count == kept.count)
        for thread in 0..<threads {
            let mine = kept.filter { $0.hasPrefix("t\(thread)-") }
            #expect(mine.sorted() == mine)
        }
        #expect(!FileManager.default.fileExists(atPath: shared.appendingPathComponent("memory.log.2").path))
    }

    /// Red when lines that cannot be written while holding are lost (past the first 64 they are),
    /// go out out of order once a write works, or are still held after the hold ends.
    @Test func heldLinesGoOutFirstOnceAWriteWorks() throws {
        let dir = try folder("held")
        defer { try? FileManager.default.removeItem(at: dir) }
        let logs = dir.appendingPathComponent("logs")
        #expect(FileManager.default.createFile(atPath: logs.path, contents: Data()))
        let held = HeldLog(log: RollingLog(folder: logs))
        for n in 1...70 { held.write(line(n)) }
        #expect(held.heldCount == HeldLog.heldMax)
        try FileManager.default.removeItem(at: logs)
        held.write("next")
        #expect(held.heldCount == 0)
        #expect(RollingLog(folder: logs).lastLines(100) == (1...64).map { line($0) } + ["next"])
        held.stopHolding()
        try FileManager.default.removeItem(at: logs)
        #expect(FileManager.default.createFile(atPath: logs.path, contents: Data()))
        held.write("lost")
        #expect(held.heldCount == 0)
    }
}
