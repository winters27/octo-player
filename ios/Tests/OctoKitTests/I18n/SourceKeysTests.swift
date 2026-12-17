import Foundation
import Testing
@testable import OctoKit

/// Every key the iPhone sources name is in both catalogs, in the right table, including the forms
/// `scripts/sync-i18n.py` does not scan (`Said`, `ServerWords.shown`, `fallback:`); and no test
/// switches the app's language for every test at once.
@Suite struct SourceKeysTests {
    private static let stringForms = [
        #"OctoStrings\.(?:shared\.)?t\(\s*"([a-z][a-z0-9_.]*)""#,
        #"\blanguage\.t\(\s*"([a-z][a-z0-9_.]*)""#,
        #"\.key\(\s*"([a-z][a-z0-9_]*\.[a-z0-9_.]+)""#,
        #"\.shown\(\s*"([a-z][a-z0-9_]*\.[a-z0-9_.]+)""#,
        #"\bfallback:\s*"([a-z][a-z0-9_]*\.[a-z0-9_.]+)""#,
    ]
    private static let pluralForms = [
        #"OctoStrings\.(?:shared\.)?(?:p|pGrouped)\(\s*"([a-z][a-z0-9_.]*)""#,
        #"\blanguage\.p\(\s*"([a-z][a-z0-9_.]*)""#,
        #"\.count\(\s*"([a-z][a-z0-9_]*\.[a-z0-9_.]+)""#,
    ]

    private func swiftFiles(_ relative: String) throws -> [(String, String)] {
        let root = try repoFile(relative)
        guard let walker = FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil) else { return [] }
        var files: [(String, String)] = []
        for case let url as URL in walker where url.pathExtension == "swift" {
            files.append((url.path, try String(contentsOf: url, encoding: .utf8)))
        }
        return files
    }

    private func keys(_ patterns: [String], in text: String) throws -> [String] {
        var found: [String] = []
        for pattern in patterns {
            let regex = try NSRegularExpression(pattern: pattern)
            for match in regex.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
                if let range = Range(match.range(at: 1), in: text) { found.append(String(text[range])) }
            }
        }
        return found
    }

    @Test func everyKeyTheSourcesNameIsInBothCatalogs() throws {
        let files = try swiftFiles("ios/Sources")
        #expect(files.count > 100)
        var seen = 0
        for (path, text) in files {
            for key in try keys(Self.stringForms, in: text) {
                seen += 1
                #expect(catalog(.en).stringKeys.contains(key), "\(key) in \(path) is not an English string")
                #expect(catalog(.ru).stringKeys.contains(key), "\(key) in \(path) is not a Russian string")
            }
            for key in try keys(Self.pluralForms, in: text) {
                seen += 1
                #expect(catalog(.en).pluralKeys.contains(key), "\(key) in \(path) is not an English plural")
                #expect(catalog(.ru).pluralKeys.contains(key), "\(key) in \(path) is not a Russian plural")
            }
        }
        #expect(seen > 100)
    }

    @Test func theShareExtensionSpeaksOnlyFromTheCatalog() throws {
        let share = try String(contentsOf: repoFile("ios/Sources/OctoShare/ShareViewController.swift"), encoding: .utf8)
        let named = try keys(Self.stringForms, in: share)
        #expect(Set(named) == ["share.reading", "share.waiting", "share.nothing", "share.failed",
                               "share.waiting_line", "share.nothing_line", "share.failed_line", "share.done"])
        #expect(share.contains("SharedLanguage.read(from: UserDefaults(suiteName: OctoAppGroup.name))"))
        for english in ["\"Sending to Octo\"", "\"Done\"", "in Import."] {
            #expect(!share.contains(english), "\(english)")
        }
    }

    @Test func noTestSwitchesTheLanguageForEveryTest() throws {
        let banned = ["OctoStrings.shared." + "setLocale(", "OctoStrings.shared." + "setLanguage("]
        for (path, text) in try swiftFiles("ios/Tests") {
            for call in banned {
                #expect(!text.contains(call), "\(path) calls \(call)")
            }
        }
    }
}
