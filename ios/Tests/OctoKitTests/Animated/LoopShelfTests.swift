import Foundation
import Testing
@testable import OctoKit

@Suite struct LoopShelfTests {
    private func tempDir() throws -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("octo-loop-shelf-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    @Test func posterURLUsesExpectedHashFilenameUnderPostersDir() throws {
        let dir = try tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let shelf = LoopShelf(dir: dir, maxBytes: 1_024, maxPosterBytes: 1_024)
        let key = "https://cdn.example.com/posters/album-1.jpg"
        let expectedHash = shelf.file(for: URL(string: key)!).deletingPathExtension().lastPathComponent
        let poster = shelf.posterURL(key: key)
        #expect(poster.deletingLastPathComponent().standardizedFileURL.path == shelf.postersDir.standardizedFileURL.path)
        #expect(poster.lastPathComponent == "\(expectedHash).jpg")
    }

    @Test func trimEvictsOldestPostersPastByteLimitHonoringKeepAndRemovesStaleParts() throws {
        let dir = try tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let shelf = LoopShelf(dir: dir, maxBytes: 10_000, maxPosterBytes: 150)
        try FileManager.default.createDirectory(at: shelf.postersDir, withIntermediateDirectories: true)

        let p1 = shelf.posterURL(key: "https://cdn.example.com/p1.jpg")
        let p2 = shelf.posterURL(key: "https://cdn.example.com/p2.jpg")
        let p3 = shelf.posterURL(key: "https://cdn.example.com/p3.jpg")
        let stalePart = shelf.postersDir.appendingPathComponent("abandoned.jpg.part")
        let freshPart = shelf.postersDir.appendingPathComponent("active.jpg.part")

        let payload = Data(repeating: 0xAB, count: 100)
        try payload.write(to: p1)
        try payload.write(to: p2)
        try payload.write(to: p3)
        try payload.write(to: stalePart)
        try payload.write(to: freshPart)

        let now = Date()
        try FileManager.default.setAttributes([.modificationDate: now.addingTimeInterval(-300)], ofItemAtPath: p1.path)
        try FileManager.default.setAttributes([.modificationDate: now.addingTimeInterval(-200)], ofItemAtPath: p2.path)
        try FileManager.default.setAttributes([.modificationDate: now.addingTimeInterval(-100)], ofItemAtPath: p3.path)
        try FileManager.default.setAttributes([.modificationDate: now.addingTimeInterval(-7_200)], ofItemAtPath: stalePart.path)
        try FileManager.default.setAttributes([.modificationDate: now.addingTimeInterval(-60)], ofItemAtPath: freshPart.path)

        // Protect oldest poster p1 via keep: p2 and p3 are candidates, oldest non-kept (p2) must go so total <= 150?
        // Wait: 3 files * 100 bytes = 300 bytes, limit = 150. With p1 kept, removing p2 leaves 200 > 150, so p3 is also removed,
        // leaving only kept p1 (100 bytes).
        shelf.trim(keep: [p1])
        #expect(FileManager.default.fileExists(atPath: p1.path))
        #expect(!FileManager.default.fileExists(atPath: p2.path))
        #expect(!FileManager.default.fileExists(atPath: p3.path))
        #expect(!FileManager.default.fileExists(atPath: stalePart.path))
        #expect(FileManager.default.fileExists(atPath: freshPart.path))

        // Without keep protection, oldest poster is evicted first when adding two new posters.
        let p4 = shelf.posterURL(key: "https://cdn.example.com/p4.jpg")
        try payload.write(to: p4)
        try FileManager.default.setAttributes([.modificationDate: now], ofItemAtPath: p4.path)
        shelf.trim()
        #expect(!FileManager.default.fileExists(atPath: p1.path))
        #expect(FileManager.default.fileExists(atPath: p4.path))
    }
}
