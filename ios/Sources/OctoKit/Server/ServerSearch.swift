// Finds how a typed address answers (https or http, and on which port) before anything private is
// sent there: what to ask, what each answer means, and which address to sign in at. The Android and
// desktop apps' ServerSearch.kt is the same, and both run fixtures/gateway/address-search.json.

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Where the address's scheme came from. Automatic follows what is typed, picked is the person's own
/// choice, given came with a kept server or a family link, and found is where a search settled.
public enum SchemeSource: String, Sendable {
    case automatic = "Automatic", picked = "Picked", given = "Given", found = "Found"

    /// Where the scheme comes from once the person types `rest` over the address. A scheme typed with
    /// it is their pick, and an emptied field starts over. An https that came with a kept server or a
    /// link stays as if picked; http never follows to another address by itself.
    public func afterTyping(_ rest: String, named: ServerAddress.Scheme?, scheme: ServerAddress.Scheme) -> SchemeSource {
        if named != nil { return .picked }
        if rest.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return .automatic }
        return switch self {
        case .given: scheme == .https ? .picked : .automatic
        case .found, .automatic: .automatic
        case .picked: .picked
        }
    }
}

/// Guarded is something that stands at the address and won't say more without a sign-in, a
/// certificate or a moment to restart.
public enum AddressAnswer: String, Sendable {
    case music = "Music", guarded = "Guarded", other = "Other", nothing = "Nothing"
}

public struct AddressLook: Equatable, Sendable {
    public let answer: AddressAnswer
    public let movedTo: URL?

    public init(_ answer: AddressAnswer, movedTo: URL? = nil) {
        self.answer = answer
        self.movedTo = movedTo
    }
}

public enum AddressResult: Equatable, Sendable {
    case found(URL), asksFirst(URL), notFound(URL)

    public var url: URL {
        switch self {
        case .found(let url), .asksFirst(let url), .notFound(let url): url
        }
    }
}

public struct AddressSearch: Equatable, Sendable {
    /// Octo's own port, then Navidrome's.
    public static let knownPorts = [5274, 4533]
    public static let lookSeconds: TimeInterval = 6
    /// How long the phone's own question about the home network may keep a look waiting.
    public static let permissionSeconds: TimeInterval = 20
    public static let betterAnswer: Duration = .seconds(1)

    public let tries: [URL]
    public let home: Bool
    public let asksForPlain: Bool
    public let usedHttps: Bool
    public let otherwise: URL

    private var plainTries: Int { tries.filter { !$0.isSecure }.count }
    public var triesPlain: Bool { plainTries > 0 }
    public var triesUsualPorts: Bool { plainTries > 1 }

    /// What to ask about a typed address, or nil when there is nothing to find out. `kept` are the
    /// kept servers' addresses: one that was reached over https is never looked for without it,
    /// unless the person picked http. `plainRefused` is a sign-in that may not cross the internet
    /// readable.
    public init?(rest: String, scheme: ServerAddress.Scheme, source: SchemeSource, kept: [URL] = [], plainRefused: Bool = false) {
        guard source == .automatic || source == .picked,
              let secure = ServerAddress.url(.https, rest).map(ServerAddress.lowercasingHost),
              let plain = ServerAddress.url(.http, rest).map(ServerAddress.lowercasingHost)
        else { return nil }
        home = ServerAddress.isPrivate(plain)
        let picksPlain = source == .picked && scheme == .http
        usedHttps = !picksPlain && kept.contains { $0.isSecure && ServerAddress.origin($0) == ServerAddress.origin(secure) }
        let refused = plainRefused && !home
        if refused && picksPlain { return nil }
        if usedHttps || refused {
            tries = [secure]
            asksForPlain = true
            otherwise = secure
            return
        }
        let bare = plain.port == nil && plain.path.isEmpty
        let ports = bare ? Self.knownPorts.compactMap(plain.onPort) : []
        tries = picksPlain ? [plain] + ports + [secure] : [secure, plain] + ports
        asksForPlain = !picksPlain && (source == .picked || !home)
        otherwise = scheme == .http ? plain : secure
    }

    /// The address to sign in at once the looks so far decide it, or nil while one still running
    /// could change that. Where plain http has to be asked about, it never wins over an https that
    /// stands there, certificate trouble included.
    public func settle(_ looks: [URL: AddressLook]) -> AddressResult? {
        if asksForPlain {
            guard let secure = tries.first(where: \.isSecure), let look = looks[secure] else { return nil }
            if look.answer == .music || look.answer == .guarded { return .found(secure) }
        }
        for url in tries {
            guard let look = looks[url] else { return nil }
            if let moved = look.movedTo, look.answer != .other { return .found(moved) }
            if look.answer == .music { return asksForPlain && !url.isSecure ? .asksFirst(url) : .found(url) }
        }
        let guarded = tries.filter { looks[$0]?.answer == .guarded }
        guard let stands = guarded.first(where: \.isSecure) ?? guarded.first, stands.isSecure || !asksForPlain else { return .notFound(otherwise) }
        return .found(stands)
    }

    /// A music server already answered, and only a better place for it is still awaited.
    func couldSettle(_ looks: [URL: AddressLook]) -> Bool {
        looks.values.contains { $0.answer == .music } && (!asksForPlain || looks.keys.contains(where: \.isSecure))
    }

    private enum Heard: Sendable {
        case look(URL, AddressLook), enoughWaiting(Int)
    }

    /// Asks every address at once and settles as soon as the answers allow.
    public func run(betterAnswer: Duration = AddressSearch.betterAnswer, look: @escaping @Sendable (URL) async -> AddressLook) async -> AddressResult {
        await withTaskGroup(of: Heard.self) { group in
            for url in tries { group.addTask { .look(url, await look(url)) } }
            var looks: [URL: AddressLook] = [:]
            while true {
                if let settled = settle(looks) {
                    group.cancelAll()
                    return settled
                }
                let heard = looks.count
                if couldSettle(looks) {
                    group.addTask {
                        try? await Task.sleep(for: betterAnswer)
                        return .enoughWaiting(heard)
                    }
                }
                switch await group.next() {
                case .look(let url, let answer): looks[url] = answer
                case .enoughWaiting(heard), nil: for url in tries where looks[url] == nil { looks[url] = AddressLook(.nothing) }
                case .enoughWaiting: break
                }
            }
        }
    }
}

extension URL {
    var isSecure: Bool { scheme?.lowercased() == "https" }

    fileprivate func onPort(_ port: Int) -> URL? {
        var parts = URLComponents(url: self, resolvingAgainstBaseURL: false)
        parts?.port = port
        return parts?.url
    }
}

/// A server that answers only over plain http, where the person has to agree to that first.
public struct PlainAsk: Equatable, Sendable {
    public let url: URL
    public let detail: String
    public var refused: String { SignInWords.plainRefused(namedAddress(url)) }

    public init(_ url: URL, search: AddressSearch, mode: AuthMode) { self.init(url, home: search.home, mode: mode) }

    public init(_ url: URL, home: Bool, mode: AuthMode) {
        self.url = url
        detail = SignInWords.plainDetail(namedAddress(url), home: home, mode: mode)
    }
}

/// A failed sign-in's words, or what the search before it tried when neither reached anything.
public func wordsAfterSearch(_ words: String, missed: String?) -> String {
    if let missed, words == SignInWords.unreachable { missed } else { words }
}

/// An address as people name it: its host, with its port when one was typed.
public func namedAddress(_ url: URL) -> String {
    String(ServerAddress.shown(url).drop { $0 != "/" }.dropFirst(2))
}

/// Asks addresses who they are, through a session of its own with no sign-in, header, cookie or
/// certificate of the app's. `waits` lets a look at the home network wait while the phone asks the
/// person to allow it; `heldBack` says afterwards that the phone never let one through.
public final class AddressLooker: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private static let path = "rest/ping.view"
    private static let inTheWay: Set<Int> = [401, 403, 407, 502, 503, 504, 520, 521, 522, 523, 524, 530]

    private let lock = NSLock()
    private var hops: [Int: [AnswerHop]] = [:]
    private var waiting = false
    private var through = false
    private var session: URLSession!

    public init(version: String, waits: Bool) {
        super.init()
        let setup = URLSessionConfiguration.ephemeral.namingOcto(version)
        setup.httpCookieStorage = nil
        setup.httpShouldSetCookies = false
        setup.urlCache = nil
        setup.timeoutIntervalForRequest = AddressSearch.lookSeconds
        setup.timeoutIntervalForResource = waits ? AddressSearch.permissionSeconds : AddressSearch.lookSeconds
        #if canImport(Darwin)
        setup.waitsForConnectivity = waits
        #endif
        session = URLSession(configuration: setup, delegate: self, delegateQueue: nil)
    }

    public var heldBack: Bool { lock.withLock { waiting && !through } }

    public func finish() { session.finishTasksAndInvalidate() }

    /// The question names nobody: the API's version, the app's name and the answer's format.
    static func question(_ base: URL) -> URL? {
        guard var parts = URLComponents(url: base, resolvingAgainstBaseURL: false) else { return nil }
        parts.path = (parts.path.hasSuffix("/") ? parts.path : parts.path + "/") + path
        parts.queryItems = [URLQueryItem(name: "v", value: "1.16.1"), URLQueryItem(name: "c", value: "Octo"), URLQueryItem(name: "f", value: "json")]
        return parts.url
    }

    public func look(_ base: URL) async -> AddressLook {
        guard let url = Self.question(base) else { return AddressLook(.nothing) }
        var request = URLRequest(url: url)
        request.httpShouldHandleCookies = false
        do {
            let (data, response, earlier) = try await ask(request)
            lock.withLock { through = true }
            guard let http = response as? HTTPURLResponse else { return AddressLook(.other) }
            return Self.read(data, hops: earlier + [AnswerHop(http)], type: http.value(forHTTPHeaderField: "Content-Type"), base: base, asked: url)
        } catch {
            return AddressLook(base.isSecure && Self.metTls(error) ? .guarded : .nothing)
        }
    }

    static func read(_ data: Data, hops: [AnswerHop], type: String?, base: URL, asked: URL) -> AddressLook {
        let start = String(decoding: data.prefix(htmlPeek), as: UTF8.self)
        let moved = base.isSecure ? nil : hops.compactMap(\.url)
            .first { $0.isSecure && $0.host?.lowercased() == base.host?.lowercased() }.flatMap(baseOfLook)
        if start.contains("subsonic-response") { return AddressLook(.music, movedTo: moved) }
        let facts = AnswerFacts(requested: asked, hops: hops, htmlBody: isHtml(type) ? start : nil, loginSent: false)
        let stands = inTheWay.contains(hops.last?.status ?? 0) || recognizeGateway(facts) != nil
        return AddressLook(stands ? .guarded : .other, movedTo: moved)
    }

    /// The server's address from where a look landed, or nil when it landed anywhere else.
    private static func baseOfLook(_ landed: URL) -> URL? {
        guard landed.path.hasSuffix("/" + path), var parts = URLComponents(url: landed, resolvingAgainstBaseURL: false) else { return nil }
        parts.path = String(parts.path.dropLast(path.count))
        parts.query = nil
        return parts.string.flatMap(ServerAddress.normalized)
    }

    /// Whether a failed https look reached something that speaks TLS and showed a certificate, or
    /// asked for one.
    static func metTls(_ error: any Error) -> Bool {
        guard let code = (error as? URLError)?.code else { return false }
        return [.serverCertificateUntrusted, .serverCertificateHasBadDate, .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid,
                .clientCertificateRejected, .clientCertificateRequired].contains(code)
    }

    #if canImport(Darwin)
    private func ask(_ request: URLRequest) async throws -> (Data, URLResponse, [AnswerHop]) {
        let task = LookTask()
        let (data, response) = try await session.data(for: request, delegate: task)
        return (data, response, task.recorded)
    }

    public func urlSession(_ session: URLSession, taskIsWaitingForConnectivity task: URLSessionTask) {
        lock.withLock { waiting = true }
    }

    private final class LookTask: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        private let lock = NSLock()
        private var hops: [AnswerHop] = []

        var recorded: [AnswerHop] { lock.withLock { hops } }

        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest) async -> URLRequest? {
            lock.withLock { hops.append(AnswerHop(response)) }
            return request
        }
    }
    #else
    private func ask(_ request: URLRequest) async throws -> (Data, URLResponse, [AnswerHop]) {
        let (data, response) = try await session.data(for: request)
        return (data, response, [])
    }
    #endif
}
