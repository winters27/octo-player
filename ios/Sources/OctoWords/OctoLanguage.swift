import Foundation

/// Persisted app language choice. Unknown or corrupted values degrade to `.system`.
public enum AppLanguage: String, CaseIterable, Sendable, Equatable, Hashable, Codable {
    case system = "system"
    case en = "en"
    case ru = "ru"

    public var code: String { rawValue }

    /// The languages the apps show. A language joins only once every screen has it; until then a
    /// stored choice or a phone set to it falls back to English, and no app offers a language choice.
    public static let offeredLocales: Set<OctoLocale> = [.en]

    /// Whether the apps offer a language choice at all.
    public static var choiceOffered: Bool { offeredLocales.count > 1 }

    public func resolve(systemLanguageTag: String? = AppLanguage.defaultSystemLanguageTag(),
                        offered: Set<OctoLocale> = AppLanguage.offeredLocales) -> OctoLocale {
        let wanted: OctoLocale = switch self {
        case .system: OctoLocale.resolve(systemLanguageTag)
        case .en: .en
        case .ru: .ru
        }
        return offered.contains(wanted) ? wanted : .en
    }

    public static func fromCode(_ raw: String?) -> AppLanguage {
        let clean = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return allCases.first { $0.code == clean } ?? .system
    }

    public static func defaultSystemLanguageTag() -> String? {
        Locale.preferredLanguages.first ?? Locale.current.identifier
    }
}

/// Concrete UI locale backed by a canonical JSON string catalog.
public enum OctoLocale: String, CaseIterable, Sendable, Equatable, Hashable {
    case en = "en"
    case ru = "ru"

    public var code: String { rawValue }

    public var nativeName: String {
        switch self {
        case .en: "English"
        case .ru: "Русский"
        }
    }

    public static func resolve(_ systemLanguageTag: String?) -> OctoLocale {
        let tag = (systemLanguageTag ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if tag == "ru" || tag.hasPrefix("ru-") || tag.hasPrefix("ru_") {
            return .ru
        }
        return .en
    }
}

/// CLDR cardinal plural categories used across English and Russian catalogs.
public enum PluralCategory: String, Sendable, Equatable {
    case one
    case few
    case many
    case other
}

/// Exact CLDR cardinal plural selection for supported locales.
public func pluralCategory(locale: OctoLocale, count: Int64) -> PluralCategory {
    let n = count == Int64.min ? UInt64(Int64.max) + 1 : UInt64(abs(count))
    switch locale {
    case .en:
        return n == 1 ? .one : .other
    case .ru:
        let mod10 = n % 10
        let mod100 = n % 100
        if mod10 == 1 && mod100 != 11 { return .one }
        if (2...4).contains(mod10) && !(12...14).contains(mod100) { return .few }
        return .many
    }
}

public func pluralCategory(locale: OctoLocale, count: Int) -> PluralCategory {
    pluralCategory(locale: locale, count: Int64(count))
}

public func formatGroupedNumber(_ count: Int64, locale: OctoLocale) -> String {
    let sep: Character = locale == .ru ? "\u{00A0}" : ","
    let digits = String(count.magnitude)
    var out = count < 0 ? "-" : ""
    out.reserveCapacity(digits.count + digits.count / 3 + 1)
    for (i, ch) in digits.enumerated() {
        if i > 0, (digits.count - i) % 3 == 0 { out.append(sep) }
        out.append(ch)
    }
    return out
}
