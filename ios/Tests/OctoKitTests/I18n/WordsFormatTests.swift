import Foundation
import Testing
@testable import OctoKit

/// Numbers, sizes and days in the app's language (PLAN §4.14b A5), the language a task asks for,
/// and the language the share extension reads from the app group.
@Suite struct WordsFormatTests {
    @Test func countsAreGroupedPerLanguage() {
        #expect(formatCount(5_661, locale: .en) == "5,661")
        #expect(formatCount(5_661, locale: .ru) == "5\u{00A0}661")
        #expect(formatCount(88, locale: .ru) == "88")
        OctoStrings.$taskLocale.withValue(.ru) { #expect(formatCount(1_000) == "1\u{00A0}000") }
    }

    @Test func sizesReadInTheLanguagesUnitsAndDecimalMark() {
        #expect(formatSize(0, locale: .en) == "0\u{00A0}GB")
        #expect(formatSize(870_000_000, locale: .en) == "0.9\u{00A0}GB")
        #expect(formatSize(50_000_000, locale: .en) == "50\u{00A0}MB")
        #expect(formatSize(3_100_000_000, locale: .en) == "3.1\u{00A0}GB")
        #expect(formatSize(5_000_000_000, locale: .en) == "5\u{00A0}GB")
        #expect(formatSize(250_000_000_000, locale: .en) == "250\u{00A0}GB")
        #expect(formatSize(3_100_000_000, locale: .ru) == "3,1\u{00A0}ГБ")
        #expect(formatSize(50_000_000, locale: .ru) == "50\u{00A0}МБ")
    }

    @Test func daysUseTheAppsLanguageNotTheDevices() {
        let day = Date(timeIntervalSince1970: 1_797_379_200)
        let utc = TimeZone(identifier: "UTC")!
        #expect(formatDay(day, locale: .en, zone: utc) == "Dec 16, 2026")
        let russian = formatDay(day, locale: .ru, zone: utc)
        #expect(russian.contains("дек"))
        #expect(russian.contains("2026"))
        #expect(formatClock(Date(timeIntervalSince1970: 1_797_379_200 + 13 * 3_600 + 5 * 60), zone: utc) == "13:05")
    }

    @Test func aTasksLanguageWinsOnlyInsideIt() async {
        let outside = OctoStrings.shared.currentLocale
        OctoStrings.$taskLocale.withValue(.ru) { #expect(OctoStrings.shared.currentLocale == .ru) }
        #expect(OctoStrings.shared.currentLocale == outside)
        async let russian = OctoStrings.$taskLocale.withValue(.ru) { OctoStrings.t("common.ok") }
        async let english = OctoStrings.$taskLocale.withValue(.en) { OctoStrings.t("common.ok") }
        #expect(await russian == catalog(.ru).get("common.ok"))
        #expect(await english == "OK")
    }

    @Test func theSharedLanguageRoundTripsThroughTheGroup() throws {
        let suite = "octo-words-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        #expect(SharedLanguage.read(from: defaults) == .en)
        SharedLanguage.save(.ru, to: defaults)
        #expect(defaults.string(forKey: SharedLanguage.key) == "ru")
        #expect(SharedLanguage.read(from: defaults) == .ru)
        defaults.set("xx", forKey: SharedLanguage.key)
        #expect(SharedLanguage.read(from: defaults) == .en)
        #expect(SharedLanguage.read(from: nil) == .en)
    }

    @Test func theCatalogsLoadFromOctoWords() throws {
        for locale in OctoLocale.allCases {
            let data = try #require(OctoStrings.rawCatalogData(for: locale), "\(locale.code)")
            let object = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            #expect(object["strings"] is [String: Any])
            #expect(object["plurals"] is [String: Any])
        }
        #expect(catalog(.ru).get("share.done") != "share.done")
    }
}
