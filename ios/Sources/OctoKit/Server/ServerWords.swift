import Foundation
import OctoWords

// A server's own sentences with the language they are in, and sentences the app keeps until it
// shows them, so every screen speaks the language of the moment (PLAN §4.14b A2, A7).

public let octoLanguageHeader = "X-Octo-Language"

/// The primary subtag of a language tag, lowercased ("ru-RU" -> "ru"); "en" when there is none.
public func primaryLanguage(_ tag: String?) -> String {
    let trimmed = (tag ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    let first = trimmed.split(whereSeparator: { $0 == "-" || $0 == "_" || $0 == "," || $0 == ";" }).first
    let code = first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
    return code.isEmpty ? "en" : code
}

/// Words the server wrote, and the language it wrote them in.
public struct ServerWords: Sendable, Equatable, Hashable {
    public let text: String
    public let language: String

    public init(_ text: String, language: String? = nil) {
        self.text = text
        self.language = primaryLanguage(language)
    }

    public var isBlank: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    public func speaks(_ locale: OctoLocale) -> Bool { language == locale.code }

    /// The server's words when they are in the catalog's language, else the app's own.
    public func shown(_ fallback: String, _ args: [String: String] = [:], catalog: OctoCatalog = OctoStrings.shared.current) -> String {
        !isBlank && speaks(catalog.locale) ? text : catalog.get(fallback, args)
    }

    /// The server's own words in a failure, or nil when the app's words must stand in.
    public static func of(_ error: Error) -> ServerWords? {
        if let said = error as? ServerSaid { return said.words.isBlank ? nil : said.words }
        switch SubsonicError(error) {
        case .server(_, let message), .notFound(let message), .wrongCredentials(let message), .authNotSupported(_, let message):
            let words = ServerWords(message)
            return words.isBlank ? nil : words
        case .notSubsonic, .unreachable:
            return nil
        }
    }
}

/// A server's refusal, with the language its words are in.
public struct ServerSaid: Error, Sendable, Equatable {
    public let failure: SubsonicError
    public let words: ServerWords

    public init(failure: SubsonicError, words: ServerWords) {
        self.failure = failure
        self.words = words
    }
}

extension CodingUserInfoKey {
    public static let serverLanguage = CodingUserInfoKey(rawValue: "octo.serverLanguage")!
}

extension Decoder {
    /// The language of the answer being read; "en" when the answer did not say.
    public var serverLanguage: String { userInfo[.serverLanguage] as? String ?? "en" }
}

/// A sentence kept until it is shown.
public enum Said: Sendable, Equatable, Hashable {
    case key(String, [String: String] = [:])
    case count(String, Int, [String: String] = [:])
    case server(ServerWords, fallback: String, [String: String] = [:])
    case joined([Said])

    public func text(_ catalog: OctoCatalog = OctoStrings.shared.current) -> String {
        switch self {
        case .key(let key, let args):
            catalog.get(key, args)
        case .count(let key, let count, let args):
            catalog.pluralGrouped(key, count: count, args)
        case .server(let words, let fallback, let args):
            words.shown(fallback, args, catalog: catalog)
        case .joined(let parts):
            parts.map { $0.text(catalog) }.filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }.joined(separator: " ")
        }
    }

    public static func failure(_ error: Error, fallback: String, _ args: [String: String] = [:]) -> Said {
        guard let words = ServerWords.of(error) else { return .key(fallback, args) }
        return .server(words, fallback: fallback, args)
    }
}
