import Foundation
import Testing

/// iOS answers some UIKit requests on a background queue. A closure written inside a main-actor
/// type is main-actor isolated unless marked `@Sendable`, and Swift 6 traps when such a closure runs
/// off the main thread (octo-player #37, #38: SIGTRAP in `checkClipboard`).
struct BackgroundCallbackSourceTests {
    static let backgroundCallbackCalls = ["detectPatterns(for:"]

    static func appSources() throws -> [(name: String, text: String)] {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        var root: URL?
        while root == nil && dir.path != "/" && !dir.path.isEmpty {
            let candidate = dir.appendingPathComponent("Sources/Octo")
            if FileManager.default.fileExists(atPath: candidate.path) { root = candidate }
            dir = dir.deletingLastPathComponent()
        }
        let base = try #require(root, "Sources/Octo not found above \(#filePath)")
        let files = FileManager.default.enumerator(at: base, includingPropertiesForKeys: nil)?
            .compactMap { $0 as? URL }
            .filter { $0.pathExtension == "swift" } ?? []
        return try files.map { ($0.lastPathComponent, try String(contentsOf: $0, encoding: .utf8)) }
    }

    @Test func everyBackgroundCallbackIsSendable() throws {
        let sources = try Self.appSources()
        #expect(!sources.isEmpty)
        var calls = 0
        for (name, text) in sources {
            for line in text.split(separator: "\n") {
                for call in Self.backgroundCallbackCalls where line.contains(call) {
                    calls += 1
                    #expect(line.contains("@Sendable"), "\(name): \(line.trimmingCharacters(in: .whitespaces))")
                }
            }
        }
        #expect(calls > 0, "no detectPatterns call found; update the list if the clipboard check moved")
    }
}
