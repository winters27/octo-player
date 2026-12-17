import Foundation

private struct CatalogJSON: Decodable {
    let strings: [String: String]
    let plurals: [String: [String: String]]
}

/// Immutable locale string catalog with safe English fallback and named placeholder formatting.
public final class OctoCatalog: @unchecked Sendable {
    public let locale: OctoLocale
    private let strings: [String: String]
    private let plurals: [String: [String: String]]
    private let fallback: OctoCatalog?

    init(locale: OctoLocale, strings: [String: String], plurals: [String: [String: String]], fallback: OctoCatalog?) {
        self.locale = locale
        self.strings = strings
        self.plurals = plurals
        self.fallback = fallback
    }

    public var stringKeys: Set<String> { Set(strings.keys) }
    public var pluralKeys: Set<String> { Set(plurals.keys) }

    public func rawString(_ key: String) -> String? { strings[key] }
    public func rawPlurals(_ key: String) -> [String: String]? { plurals[key] }

    public func get(_ key: String, _ args: [String: String] = [:]) -> String {
        let template = strings[key] ?? fallback?.strings[key] ?? key
        return format(template, args)
    }

    public func plural(_ key: String, count: Int64, _ args: [String: String] = [:]) -> String {
        let category = pluralCategory(locale: locale, count: count)
        let forms = plurals[key]
        let template: String
        if let direct = forms?[category.rawValue] ?? forms?[PluralCategory.other.rawValue] {
            template = direct
        } else if let fb = fallback {
            let fbCat = pluralCategory(locale: fb.locale, count: count)
            template = fb.plurals[key]?[fbCat.rawValue] ?? fb.plurals[key]?[PluralCategory.other.rawValue] ?? key
        } else {
            template = key
        }
        var merged = args
        merged["count"] = String(count)
        return format(template, merged)
    }

    public func plural(_ key: String, count: Int, _ args: [String: String] = [:]) -> String {
        plural(key, count: Int64(count), args)
    }

    public func pluralGrouped(_ key: String, count: Int64, _ args: [String: String] = [:]) -> String {
        let category = pluralCategory(locale: locale, count: count)
        let forms = plurals[key]
        let template: String
        if let direct = forms?[category.rawValue] ?? forms?[PluralCategory.other.rawValue] {
            template = direct
        } else if let fb = fallback {
            let fbCat = pluralCategory(locale: fb.locale, count: count)
            template = fb.plurals[key]?[fbCat.rawValue] ?? fb.plurals[key]?[PluralCategory.other.rawValue] ?? key
        } else {
            template = key
        }
        var merged = args
        merged["count"] = formatGroupedNumber(count, locale: locale)
        return format(template, merged)
    }

    public func pluralGrouped(_ key: String, count: Int, _ args: [String: String] = [:]) -> String {
        pluralGrouped(key, count: Int64(count), args)
    }

    public func systemOptionLabel(resolvedSystemLocale: OctoLocale) -> String {
        get("lang.system_with_locale", ["language": resolvedSystemLocale.nativeName])
    }

    public func choiceLabel(_ language: AppLanguage, resolvedSystemLocale: OctoLocale) -> String {
        switch language {
        case .system: systemOptionLabel(resolvedSystemLocale: resolvedSystemLocale)
        case .en: OctoLocale.en.nativeName
        case .ru: OctoLocale.ru.nativeName
        }
    }

    /// Single-pass `{token}` scanner so parameter values containing `{other}` never re-expand.
    private func format(_ template: String, _ args: [String: String]) -> String {
        guard !args.isEmpty, template.contains("{") else { return template }
        var out = ""
        out.reserveCapacity(template.count + 16)
        var i = template.startIndex
        while i < template.endIndex {
            let ch = template[i]
            if ch == "{", let close = template[template.index(after: i)...].firstIndex(of: "}") {
                let nameStart = template.index(after: i)
                if nameStart < close {
                    let key = String(template[nameStart..<close])
                    if let value = args[key] {
                        out.append(value)
                        i = template.index(after: close)
                        continue
                    }
                }
            }
            out.append(ch)
            i = template.index(after: i)
        }
        return out
    }
}

/// Thread-safe localization hub shared by OctoKit, SwiftUI views, SettingsIndex, and CarPlay.
public final class OctoStrings: @unchecked Sendable {
    public static let shared = OctoStrings()

    /// The language of the calling task, when one is set; it wins over the app's language.
    @TaskLocal public static var taskLocale: OctoLocale? = nil

    private let lock = NSLock()
    private var activeLocale: OctoLocale = .en
    private var cache: [OctoLocale: OctoCatalog] = [:]
    private var catalogFolder: URL?

    private init() {}

    public var currentLocale: OctoLocale {
        if let scoped = Self.taskLocale { return scoped }
        lock.lock()
        defer { lock.unlock() }
        return activeLocale
    }

    /// Reads the catalogs from this folder (one holding `Locales`, or the `Locales` folder itself)
    /// and never from this module's own bundle.
    public func useCatalogs(in folder: URL) {
        lock.lock()
        catalogFolder = folder
        cache = [:]
        lock.unlock()
    }

    private var chosenFolder: URL? {
        lock.lock()
        defer { lock.unlock() }
        return catalogFolder
    }

    public var current: OctoCatalog {
        forLocale(currentLocale)
    }

    public func setLocale(_ locale: OctoLocale) {
        lock.lock()
        activeLocale = locale
        lock.unlock()
    }

    @discardableResult
    public func setLanguage(_ language: AppLanguage, systemLanguageTag: String? = AppLanguage.defaultSystemLanguageTag()) -> OctoLocale {
        let resolved = language.resolve(systemLanguageTag: systemLanguageTag)
        setLocale(resolved)
        return resolved
    }

    public func forLocale(_ locale: OctoLocale) -> OctoCatalog {
        lock.lock()
        if let cached = cache[locale] {
            lock.unlock()
            return cached
        }
        lock.unlock()

        let english: OctoCatalog? = locale == .en ? nil : forLocale(.en)
        let parsed = Self.loadCatalog(locale)
        let built = OctoCatalog(locale: locale, strings: parsed.strings, plurals: parsed.plurals, fallback: english)

        lock.lock()
        if let existing = cache[locale] {
            lock.unlock()
            return existing
        }
        cache[locale] = built
        lock.unlock()
        return built
    }

    public static func t(_ key: String, _ args: [String: String] = [:]) -> String {
        shared.current.get(key, args)
    }

    public static func p(_ key: String, count: Int64, _ args: [String: String] = [:]) -> String {
        shared.current.plural(key, count: count, args)
    }

    public static func p(_ key: String, count: Int, _ args: [String: String] = [:]) -> String {
        shared.current.plural(key, count: Int64(count), args)
    }

    public static func pGrouped(_ key: String, count: Int, _ args: [String: String] = [:]) -> String {
        shared.current.pluralGrouped(key, count: Int64(count), args)
    }

    public static func rawCatalogData(for locale: OctoLocale) -> Data? {
        let name = locale.code
        if let folder = shared.chosenFolder {
            for url in [folder.appendingPathComponent("Locales").appendingPathComponent("\(name).json"),
                        folder.appendingPathComponent("\(name).json")] {
                if let data = try? Data(contentsOf: url) { return data }
            }
            return nil
        }
        let candidates: [URL?] = [
            Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "Locales"),
            Bundle.module.url(forResource: name, withExtension: "json"),
            Bundle.main.url(forResource: name, withExtension: "json", subdirectory: "Locales"),
            Bundle.main.url(forResource: name, withExtension: "json"),
        ]
        for url in candidates.compactMap({ $0 }) {
            if let data = try? Data(contentsOf: url) { return data }
        }
        return nil
    }

    private static func loadCatalog(_ locale: OctoLocale) -> CatalogJSON {
        guard let data = rawCatalogData(for: locale),
              let parsed = try? JSONDecoder().decode(CatalogJSON.self, from: data) else {
            return CatalogJSON(strings: [:], plurals: [:])
        }
        return parsed
    }
}
