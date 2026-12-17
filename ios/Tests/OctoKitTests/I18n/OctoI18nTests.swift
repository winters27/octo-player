import Foundation
import Testing
@testable import OctoKit

@Suite(.serialized)
struct OctoI18nTests {
    private func fixturesDir(from file: String = #filePath) throws -> URL {
        var dir = URL(fileURLWithPath: file).deletingLastPathComponent()
        for _ in 0..<10 {
            let candidate = dir.appendingPathComponent("fixtures/i18n")
            if FileManager.default.fileExists(atPath: candidate.path) {
                return candidate
            }
            dir = dir.deletingLastPathComponent()
        }
        throw NSError(domain: "OctoI18nTests", code: 1, userInfo: [NSLocalizedDescriptionKey: "fixtures/i18n not found"])
    }

    private func placeholders(in text: String) -> [String] {
        let pattern = #"\{[a-zA-Z0-9_]+\}|%[0-9$]*[dsf]"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return [] }
        let range = NSRange(text.startIndex..., in: text)
        return regex.matches(in: text, range: range).compactMap { match in
            Range(match.range, in: text).map { String(text[$0]) }
        }.sorted()
    }

    @Test func bundledCatalogsMatchCanonicalFixturesByteForByte() throws {
        let fixtures = try fixturesDir()
        for locale in OctoLocale.allCases {
            let canonical = try Data(contentsOf: fixtures.appendingPathComponent("\(locale.code).json"))
            let bundled = try #require(OctoStrings.rawCatalogData(for: locale), "Missing bundled \(locale.code).json")
            #expect(!canonical.contains(0x0D), "\(locale.code).json must use pure LF")
            #expect(canonical == bundled, "\(locale.code).json drifted from fixtures/i18n")
        }
    }

    @Test func englishAndRussianCatalogsHaveCompleteKeyPlaceholderAndDashParity() throws {
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        let forbidden: [Character] = ["\u{2014}", "\u{2013}"]

        #expect(!en.stringKeys.isEmpty)
        #expect(!en.pluralKeys.isEmpty)
        #expect(en.stringKeys == ru.stringKeys)
        #expect(en.pluralKeys == ru.pluralKeys)

        for key in en.stringKeys {
            let enVal = try #require(en.rawString(key))
            let ruVal = try #require(ru.rawString(key))
            #expect(!enVal.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, "en \(key) blank")
            #expect(!ruVal.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, "ru \(key) blank")
            #expect(placeholders(in: enVal) == placeholders(in: ruVal), "placeholder mismatch for \(key)")
            for dash in forbidden {
                #expect(!enVal.contains(dash), "en \(key) contains forbidden dash")
                #expect(!ruVal.contains(dash), "ru \(key) contains forbidden dash")
            }
        }

        for key in en.pluralKeys {
            let enForms = try #require(en.rawPlurals(key))
            let ruForms = try #require(ru.rawPlurals(key))
            let expectedPlaceholders = placeholders(in: try #require(enForms["other"]))
            for form in ["one", "other"] {
                let val = try #require(enForms[form], "en missing \(key).\(form)")
                #expect(!val.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                #expect(placeholders(in: val) == expectedPlaceholders)
                for dash in forbidden { #expect(!val.contains(dash)) }
            }
            for form in ["one", "few", "many", "other"] {
                let val = try #require(ruForms[form], "ru missing \(key).\(form)")
                #expect(!val.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                #expect(placeholders(in: val) == expectedPlaceholders)
                for dash in forbidden { #expect(!val.contains(dash)) }
            }
        }
    }

    private func russianNamesPlaced(_ value: String) -> Bool {
        let banned: [Character] = ["\"", "\u{201C}", "\u{201D}", "\u{0451}", "\u{0401}"]
        if value.contains(where: { banned.contains($0) }) { return false }
        guard let regex = try? NSRegularExpression(pattern: #"\{(device|from|name|owner|person)\}"#) else { return false }
        let range = NSRange(value.startIndex..., in: value)
        return regex.matches(in: value, range: range).allSatisfy { match in
            guard let found = Range(match.range, in: value) else { return false }
            let before = value[..<found.lowerBound]
            let after = value[found.upperBound...]
            return before.isEmpty || before.hasSuffix(": ") || (before.hasSuffix("\u{00AB}") && after.hasPrefix("\u{00BB}"))
        }
    }

    @Test func russianConnectNamesSitAtTheStartAfterAColonOrInGuillemets() throws {
        let ru = OctoStrings.shared.forLocale(.ru)
        var values: [(String, String)] = []
        for key in ru.stringKeys where key.hasPrefix("connect.") {
            values.append((key, try #require(ru.rawString(key))))
        }
        for key in ru.pluralKeys where key.hasPrefix("connect.") {
            for (form, value) in try #require(ru.rawPlurals(key)) {
                values.append(("plurals.\(key).\(form)", value))
            }
        }
        #expect(values.count > 60)
        let failing = values.filter { !russianNamesPlaced($0.1) }.map { $0.0 }
        #expect(failing.isEmpty, "names in Russian Connect words: \(failing)")
    }

    @Test func theRussianNameRuleCatchesEachWayANameCanBreakTheSentence() {
        #expect(russianNamesPlaced("{device}: без звука"))
        #expect(russianNamesPlaced("Играет: {device}"))
        #expect(russianNamesPlaced("Эта музыка уже на устройстве «{device}». Готово."))
        #expect(russianNamesPlaced("{song} · с {place}"))
        #expect(!russianNamesPlaced("Играет на {device}"))
        #expect(!russianNamesPlaced("Устройство {from} не в сети."))
        #expect(!russianNamesPlaced("на устройстве «{device} сейчас"))
        #expect(!russianNamesPlaced("Выберите \"Управлять\""))
        #expect(!russianNamesPlaced("Выберите \u{201C}Управлять\u{201D}"))
        #expect(!russianNamesPlaced("Попробуйте ещ\u{0451} раз."))
    }

    @Test func russianFourFormPluralizationMatchesCLDR() {
        let ru = OctoStrings.shared.forLocale(.ru)
        let cases: [(Int, String)] = [
            (0, "0 песен"),
            (1, "1 песня"),
            (2, "2 песни"),
            (3, "3 песни"),
            (4, "4 песни"),
            (5, "5 песен"),
            (10, "10 песен"),
            (11, "11 песен"),
            (12, "12 песен"),
            (14, "14 песен"),
            (21, "21 песня"),
            (22, "22 песни"),
            (24, "24 песни"),
            (25, "25 песен"),
            (101, "101 песня"),
            (111, "111 песен"),
            (112, "112 песен"),
            (1000, "1000 песен"),
        ]
        for (count, expected) in cases {
            #expect(ru.plural("count.songs", count: count) == expected, "count=\(count)")
        }
        #expect(OctoStrings.shared.forLocale(.en).plural("count.songs", count: 1) == "1 song")
        #expect(OctoStrings.shared.forLocale(.en).plural("count.songs", count: 2) == "2 songs")
    }

    @Test func languageParsingAndLocaleResolutionFallbackSafely() {
        #expect(AppLanguage.fromCode(nil) == .system)
        #expect(AppLanguage.fromCode("") == .system)
        #expect(AppLanguage.fromCode("xx") == .system)
        #expect(AppLanguage.fromCode("system") == .system)
        #expect(AppLanguage.fromCode("EN") == .en)
        #expect(AppLanguage.fromCode(" ru ") == .ru)

        for tag in ["ru", "ru-RU", "ru_RU", "ru-KZ", "RU-by"] {
            #expect(OctoLocale.resolve(tag) == .ru, "\(tag)")
        }
        for tag in [nil, "", "en", "en-US", "de-DE", "fr_FR"] {
            #expect(OctoLocale.resolve(tag) == .en, "\(String(describing: tag))")
        }
    }

    @Test func aStoredOrSystemRussianShowsEnglishWhileOnlyEnglishIsOffered() {
        #expect(AppLanguage.offeredLocales == [.en])
        #expect(!AppLanguage.choiceOffered)
        #expect(AppLanguage.ru.resolve(systemLanguageTag: "en-US") == .en)
        #expect(AppLanguage.system.resolve(systemLanguageTag: "ru-RU") == .en)
        #expect(!SettingsIndex.searchable(updaterOn: true, octoServer: true).contains { $0.id == SettingsIndex.language.id })

        let both = Set(OctoLocale.allCases)
        #expect(AppLanguage.ru.resolve(systemLanguageTag: "en-US", offered: both) == .ru)
        #expect(AppLanguage.system.resolve(systemLanguageTag: "ru-RU", offered: both) == .ru)
    }

    @Test func settingsIndexSearchesRussianAndEnglishInRussianLocale() {
        defer { OctoStrings.shared.setLocale(.en) }
        OctoStrings.shared.setLocale(.ru)

        #expect(SettingsPage.appearance.title == "Оформление")
        #expect(SettingsIndex.language.title == "Язык интерфейса")
        #expect(searchSettings("язык").first?.id == "language")
        #expect(searchSettings("русский").contains { $0.id == "language" })
        #expect(searchSettings("language").contains { $0.id == "language" })
        #expect(searchSettings("russian").contains { $0.id == "language" })
        #expect(searchSettings("звук").contains { $0.page == .sound })
        #expect(searchSettings("оформление").contains { $0.page == .appearance })
        #expect(searchSettings("eq").contains { $0.id == "sound_equalizer" })
        #expect(searchSettings("flac").contains { $0.id == "stream_wifi" })
        #expect(searchSettings("opus").contains { $0.id == "download_format" })
        #expect(searchSettings("crossfade").contains { $0.page == .playback })
        #expect(searchSettings("lrclib").contains { $0.id == "lyrics_online" })
    }

    @Test func singlePassFormattingGroupingAndLocalizedSummaries() {
        defer { OctoStrings.shared.setLocale(.en) }
        OctoStrings.shared.setLocale(.ru)

        // Single-pass token scanner prevents chained expansion when a value contains "{other}".
        #expect(OctoStrings.t("theme.match_help", ["light": "{dark}", "dark": "Светлая"]) == "Днем: {dark}. Ночью: Светлая.")

        // Int64.min pluralization never overflows.
        #expect(pluralCategory(locale: .ru, count: Int64.min) == .many)
        #expect(pluralCategory(locale: .en, count: Int64.min) == .other)

        // Locale-aware thousands grouping uses NBSP in Russian and comma in English.
        #expect(OctoStrings.pGrouped("count.songs", count: 1_234) == "1\u{00A0}234 песни")
        #expect(OctoStrings.shared.forLocale(.en).pluralGrouped("count.songs", count: 1_234) == "1,234 songs")

        // Localized summaries & system option label.
        #expect(OctoStrings.shared.forLocale(.ru).choiceLabel(.system, resolvedSystemLocale: .ru) == "Как в системе (Русский)")
        #expect(SettingsSummaries.radio(PlayerPrefs(), mode: .streamAndSave) == "Баланс (50%) · Радиостанции")
        #expect(SettingsSummaries.streaming(StreamPrefs(), OfflinePrefs()).contains("моб."))
    }

    @Test func backupRoundTripsLanguageAndFallsBackOnUnknownCode() throws {
        var backup = Backup()
        var prefs = PlayerPrefs()
        prefs.language = "ru"
        backup.player = PlayerBackup(prefs)

        let encoded = BackupFile.encode(backup)
        #expect(encoded.contains("\"language\": \"ru\""))
        guard case .read(let decoded) = BackupFile.decode(encoded) else {
            Issue.record("Failed to decode backup")
            return
        }
        #expect(decoded.player?.prefs.language == "ru")

        let unknownJSON = #"{"kind": "octo-settings", "version": 1, "player": {"language": "xx-unknown"}}"#
        guard case .read(let unknownDecoded) = BackupFile.decode(unknownJSON) else {
            Issue.record("Failed to decode unknown language backup")
            return
        }
        #expect(unknownDecoded.player?.prefs.language == "system")
    }
}
