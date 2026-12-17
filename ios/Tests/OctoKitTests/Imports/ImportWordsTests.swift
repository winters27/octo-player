import Foundation
import Testing
@testable import OctoKit

/// Bring your music's shared words: the heads-up steps and the song states and count lines,
/// held to the server's word files that every Octo surface pins (`fixtures/import-guide.json`,
/// `fixtures/import-words.json` and their Russian twins), in both languages.
@Suite struct ImportWordsTests {
    struct Words: Decodable {
        let strings: [String: String]
        let plurals: [String: [String: String]]
    }

    static func fixture(_ name: String, from file: String = #filePath) throws -> Words {
        var dir = URL(fileURLWithPath: file).deletingLastPathComponent()
        for _ in 0..<10 {
            let candidate = dir.appendingPathComponent("fixtures").appendingPathComponent(name)
            if FileManager.default.fileExists(atPath: candidate.path) {
                return try JSONDecoder().decode(Words.self, from: Data(contentsOf: candidate))
            }
            dir = dir.deletingLastPathComponent()
        }
        throw NSError(domain: "ImportWordsTests", code: 1, userInfo: [NSLocalizedDescriptionKey: "fixtures/\(name) not found"])
    }

    static let languages: [(OctoLocale, String)] = [(.en, ""), (.ru, ".ru")]

    func fill(_ template: String, _ values: [String: String]) -> String {
        values.reduce(template) { $0.replacingOccurrences(of: "{\($1.key)}", with: $1.value) }
    }

    @Test func theCatalogsHoldTheSharedWordsExactly() throws {
        for (locale, suffix) in Self.languages {
            let catalog = OctoStrings.shared.forLocale(locale)
            for name in ["import-guide", "import-words"] {
                let words = try Self.fixture("\(name)\(suffix).json")
                for (key, value) in words.strings {
                    #expect(catalog.rawString(key) == value, "\(locale.code) \(key)")
                }
                for (key, forms) in words.plurals {
                    #expect(catalog.rawPlurals(key) == forms, "\(locale.code) \(key)")
                }
            }
        }
    }

    @Test func theStepsNameTheServiceInBothLanguages() throws {
        let services = [
            ImportServiceLink(id: "apple-music", name: "Apple Music", exportUrl: "https://www.tunemymusic.com/transfer/apple-music-to-file", tile: "Apple Music"),
            ImportServiceLink(id: "yandex-music", name: "Yandex Music", exportUrl: "https://www.tunemymusic.com/transfer/yandex-music-to-file", tile: "Yandex Music"),
            ImportServiceLink(id: "amazon-music", name: "Amazon Music", exportUrl: "https://www.tunemymusic.com/transfer/amazon-music-to-file", tile: "  "),
        ]
        for (locale, suffix) in Self.languages {
            let words = try Self.fixture("import-guide\(suffix).json").strings
            for service in services {
                let names = ["service": service.name, "tile": service.tile.trimmingCharacters(in: .whitespaces).isEmpty ? service.name : service.tile]
                let guide = OctoStrings.$taskLocale.withValue(locale) { ImportGuide(service) }
                #expect(guide.serviceId == service.id)
                #expect(guide.title == fill(words["imports.guide.title"] ?? "", names))
                #expect(guide.line == fill(words["imports.guide.line"] ?? "", names))
                #expect(guide.steps == ["step_pick", "step_sign_in", "step_export", "step_save"].map { fill(words["imports.guide.\($0)"] ?? "", names) })
                #expect(guide.back == words["imports.guide.back_ios"])
                #expect(guide.open == words["imports.guide.open"])
                #expect(guide.notNow == words["imports.guide.not_now"])
                #expect(!guide.steps.joined().contains("{"))
            }
        }
        #expect(OctoStrings.$taskLocale.withValue(.en) { ImportGuide(services[2]) }.steps[0] == fill(try Self.fixture("import-guide.json").strings["imports.guide.step_pick"] ?? "", ["service": "Amazon Music", "tile": "Amazon Music"]))
    }

    @Test func everySongStateReadsAsTheSharedWordsSay() throws {
        let names: [(ImportTrackState, String)] = [(.have, "have"), (.missing, "missing"), (.queued, "queued"), (.downloading, "downloading"),
                                                   (.done, "done"), (.notFound, "not_found"), (.skipped, "skipped")]
        for (locale, suffix) in Self.languages {
            let words = try Self.fixture("import-words\(suffix).json").strings
            OctoStrings.$taskLocale.withValue(locale) {
                for (state, name) in names {
                    #expect(trackStateLabel(state, streaming: true) == words["imports.state.\(name).streaming"])
                    #expect(trackStateLabel(state, streaming: false) == words["imports.state.\(name).not_streaming"])
                }
            }
        }
        OctoStrings.$taskLocale.withValue(.en) {
            for state in ImportTrackState.allCases {
                #expect(!trackStateLabel(state, streaming: true).lowercased().contains("ready"))
                #expect(!trackStateLabel(state, streaming: false).lowercased().contains("ready"))
            }
        }
    }

    @Test func theCountsGroupTheirNumbersInEachLanguage() throws {
        let big = ImportListSummary(total: 5_661, have: 88, missing: 5_573)
        let all = ImportListSummary(total: 1_200, have: 1_200)
        for (locale, suffix) in Self.languages {
            let words = try Self.fixture("import-words\(suffix).json").strings
            let separator = words["imports.count.separator"] ?? ""
            let n = { (value: Int) in formatCount(value, locale: locale) }
            OctoStrings.$taskLocale.withValue(locale) {
                #expect(big.countsLine(web: false) == fill(words["imports.count.not_streaming"] ?? "", ["onServer": n(88), "total": n(5_661)])
                    + separator + fill(words["imports.count.not_here"] ?? "", ["notHere": n(5_573)]))
                #expect(big.countsLine(web: true) == fill(words["imports.count.streaming"] ?? "", ["onServer": n(88)])
                    + separator + fill(words["imports.count.web"] ?? "", ["web": n(5_573)]))
                #expect(all.countsLine(web: false) == fill(words["imports.count.all"] ?? "", ["total": n(1_200)]))
            }
        }
        #expect(formatCount(5_661, locale: .ru) == "5\u{00A0}661")
    }

    @Test func howLongKeepingTakesIsHoursThenDays() {
        OctoStrings.$taskLocale.withValue(.en) {
            #expect(etaWords(1) == "1 hour")
            #expect(etaWords(47) == "47 hours")
            #expect(etaWords(48) == "2 days")
            #expect(etaWords(278) == "12 days")
        }
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(etaWords(21) == "21 час")
            #expect(etaWords(23) == "23 часа")
            #expect(etaWords(120) == "5 дней")
        }
    }

    @Test func noImportWordIsLeftInEnglishInRussian() {
        let ru = OctoStrings.shared.forLocale(.ru)
        let en = OctoStrings.shared.forLocale(.en)
        let keys = en.stringKeys.filter { $0.hasPrefix("imports.") }
        #expect(!keys.isEmpty)
        let sameInEveryLanguage: Set<String> = ["imports.count.separator", "imports.tally.separator", "imports.origin_spotify"]
        for key in keys where !sameInEveryLanguage.contains(key) {
            let value = ru.rawString(key)
            #expect(value != nil, "\(key)")
            #expect(value != en.rawString(key), "\(key)")
        }
        for key in en.pluralKeys.filter({ $0.hasPrefix("imports.") }) {
            #expect(Set(ru.rawPlurals(key)?.keys.map { $0 } ?? []) == ["one", "few", "many", "other"], "\(key)")
        }
    }
}
