// A server of the listener's own that takes plays the way ListenBrainz does (Koito, Maloja): what a
// typed address means, where below it plays go, what each answer means, and the words for it.
// Nobody's key is part of the question: an address is asked who it is first, and the key goes only
// to one that answered. The Android app's ListenServer.kt is the same, and both run
// fixtures/listens/listen-servers.json.

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public let listenBrainzName = "ListenBrainz"
public let maxListensToOwnServer = 10
public let mostListenAnswerBytes = 64 * 1024

private let compatiblePath = "/apis/listenbrainz"
private let copiedTails = ["/submit-listens", "/validate-token", "/1"]
private let listenBrainzHosts: Set<String> = ["listenbrainz.org", "www.listenbrainz.org", "api.listenbrainz.org"]

public enum ListenWords {
    public static let notAnAddress = "Type the server's address, such as http://192.168.1.5:4110."
    public static let signInInAddress = "Leave the username and password out of the address. The API key goes in its own box."
    public static let keyNote = "Make an API key in your Koito or Maloja server's own settings, then paste it here. It stays encrypted on this phone."

    public static func notAListenServer(_ name: String) -> String { "\(name) answered, but not the way ListenBrainz does. Check the address." }

    public static func trouble(_ name: String, _ status: Int) -> String { "\(name) answered with an error (\(status)). Check that it is running." }

    public static func movedOnItsOwnHost(_ name: String, _ to: String) -> String { "\(name) sends callers on to \(to). Use that address instead." }

    public static func movedElsewhere(_ name: String, _ to: String) -> String {
        "\(name) sends callers on to \(to). If that is a sign-in page, use an address that skips it, such as the server's own on your network."
    }

    public static func untrusted(_ name: String) -> String { "Your phone doesn't trust \(name)'s certificate, so nothing was sent there." }

    public static func unreachable(_ name: String) -> String {
        "Couldn't reach \(name). Check the address, that it is running, and that you're on the right network."
    }

    public static func keyRefused(_ name: String) -> String { "\(name) did not accept that API key. Copy it again from its settings." }

    public static func keyStopped(_ name: String) -> String {
        "\(name) no longer accepts the saved API key. Paste a new one; plays wait here until then."
    }

    public static func notAnswering(_ name: String) -> String { "\(name) isn't answering right now. Plays wait here until it does." }

    public static func answersOtherwise(_ name: String) -> String {
        "\(name) answered, but not the way ListenBrainz does, so plays wait here. Check its address."
    }

    public static func serverSendsHere(_ name: String) -> String {
        "Your server already sends its plays to this \(name) account. Choose Only songs on this phone so none count twice."
    }

    public static func serverSendsMaybeHere(_ name: String) -> String {
        "Your server already sends its plays to \(name). If that is this same account, choose Only songs on this phone so none count twice."
    }

    public static func serverSendsItsOwn(_ name: String) -> String {
        "Your server sends its own plays to \(name), so songs it also has are left out here."
    }
}

public enum ListenAddress: Equatable, Sendable {
    case listenBrainz
    case refused(String)
    case own(OwnListenServer)

    public init(_ typed: String) {
        let (named, after) = ServerAddress.split(typed.trimmingCharacters(in: .whitespacesAndNewlines))
        let rest = after.trimmingCharacters(in: .whitespacesAndNewlines)
        if rest.isEmpty {
            self = named == nil ? .listenBrainz : .refused(ListenWords.notAnAddress)
            return
        }
        guard !rest.contains("://"), rest.rangeOfCharacter(from: .whitespacesAndNewlines) == nil,
              let plain = URLComponents(string: "http://" + rest), let host = plain.host?.lowercased(), !host.isEmpty
        else {
            self = .refused(ListenWords.notAnAddress)
            return
        }
        if listenBrainzHosts.contains(host) {
            self = .listenBrainz
            return
        }
        if plain.user != nil || plain.password != nil {
            self = .refused(ListenWords.signInInAddress)
            return
        }
        guard plain.query == nil, plain.fragment == nil,
              let secureURL = listenURL(plain, scheme: "https"), let plainURL = listenURL(plain, scheme: "http")
        else {
            self = .refused(ListenWords.notAnAddress)
            return
        }
        let home = ServerAddress.isPrivate(plainURL)
        self = .own(OwnListenServer(tries: home && named == .http ? [plainURL, secureURL] : [secureURL, plainURL],
                                    home: home, asksForPlain: !home || named == .https))
    }
}

private func listenURL(_ typed: URLComponents, scheme: String) -> URL? {
    var parts = typed
    parts.scheme = scheme
    parts.host = typed.host?.lowercased()
    if parts.port == (scheme == "https" ? 443 : 80) { parts.port = nil }
    var path = ServerAddress.trimmedSlash(typed.path)
    for tail in copiedTails where path.hasSuffix(tail) { path = ServerAddress.trimmedSlash(String(path.dropLast(tail.count))) }
    parts.path = path + "/"
    return parts.url
}

public func possibleBases(_ address: URL) -> [URL] {
    let path = ServerAddress.trimmedSlash(address.path)
    if path.hasSuffix(compatiblePath) { return [address] }
    var below = URLComponents(url: address, resolvingAgainstBaseURL: false)
    below?.path = path + compatiblePath + "/"
    return [below?.url, address].compactMap { $0 }
}

public func listenServerName(_ url: URL) -> String { String(listenOrigin(url).drop { $0 != "/" }.dropFirst(2)) }

public func listenServerName(_ base: String) -> String { ServerAddress.httpURL(base).map(listenServerName) ?? listenBrainzName }

public func shownListenAddress(_ base: String) -> String {
    let address = ServerAddress.trimmedSlash(base)
    return address.hasSuffix(compatiblePath) ? String(address.dropLast(compatiblePath.count)) : address
}

private func listenOrigin(_ url: URL) -> String {
    var parts = URLComponents(url: url, resolvingAgainstBaseURL: true)
    parts?.path = ""
    parts?.query = nil
    parts?.fragment = nil
    if parts?.port == (url.isSecure ? 443 : 80) { parts?.port = nil }
    return parts?.string ?? ""
}

public enum ListenLook: Equatable, Sendable {
    case takes(URL), moved(URL), trouble(Int), untrusted, other, nothing

    /// What one answer to the key check, asked without a key, says of `base`; nil when the next base
    /// may still be the one.
    public static func read(base: URL, asked: URL, status: Int, body: Data, location: String?) -> ListenLook? {
        if (300..<400).contains(status) {
            guard let location, let onward = URL(string: location, relativeTo: asked)?.absoluteURL,
                  ["http", "https"].contains(onward.scheme?.lowercased() ?? ""), onward.host != nil,
                  listenOrigin(onward) != listenOrigin(asked)
            else { return nil }
            return .moved(onward)
        }
        if let answer = jsonObject(in: body), status == 400 || status == 401 || (status == 200 && answer["valid"] != nil) { return .takes(base) }
        return (500..<600).contains(status) ? .trouble(status) : nil
    }
}

func jsonObject(in body: Data) -> [String: Any]? {
    guard body.count <= mostListenAnswerBytes else { return nil }
    return (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
}

public enum ListenServerFound: Equatable, Sendable {
    case found(URL), asksFirst(base: URL, address: URL), missed(String)
}

public struct OwnListenServer: Equatable, Sendable {
    public let tries: [URL]
    public let home: Bool
    public let asksForPlain: Bool

    public var name: String { tries.first.map(listenServerName) ?? "" }

    /// Where plain http has to be asked about, it never wins over an https that stands there.
    public func settle(_ looks: [URL: ListenLook]) -> ListenServerFound {
        let secure = tries.filter(\.isSecure)
        let stands = asksForPlain && secure.contains { looks[$0] != .nothing } ? secure : tries
        for url in stands {
            guard case .takes(let base) = looks[url] else { continue }
            return asksForPlain && !url.isSecure ? .asksFirst(base: base, address: url) : .found(base)
        }
        let tried = tries.map(listenOrigin)
        let telling = stands.first { url in
            switch looks[url] {
            case .nothing, nil: false
            case .moved(let to): !tried.contains(listenOrigin(to))
            default: true
            }
        }
        guard let url = telling ?? stands.first else { return .missed(ListenWords.notAnAddress) }
        return .missed(Self.words(url, telling.flatMap { looks[$0] } ?? .nothing))
    }

    private static func words(_ url: URL, _ look: ListenLook) -> String {
        let name = listenServerName(url)
        return switch look {
        case .moved(let to):
            to.host?.lowercased() == url.host?.lowercased()
                ? ListenWords.movedOnItsOwnHost(name, listenOrigin(to)) : ListenWords.movedElsewhere(name, listenOrigin(to))
        case .trouble(let status): ListenWords.trouble(name, status)
        case .untrusted: ListenWords.untrusted(name)
        case .nothing: ListenWords.unreachable(name)
        case .takes, .other: ListenWords.notAListenServer(name)
        }
    }

    public func find(_ look: @escaping @Sendable (URL) async -> ListenLook) async -> ListenServerFound {
        await withTaskGroup(of: (URL, ListenLook).self) { group in
            for url in tries { group.addTask { (url, await look(url)) } }
            var looks: [URL: ListenLook] = [:]
            for await (url, answer) in group { looks[url] = answer }
            return settle(looks)
        }
    }
}

/// Asks addresses whether they take plays, through a session of its own with nothing of the signed-in
/// server's. `waits` lets a look at the home network wait while the phone asks the person to allow it;
/// `heldBack` says afterwards that the phone never let one through.
public final class ListenLooker: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let lock = NSLock()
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

    public func look(_ address: URL) async -> ListenLook {
        for base in possibleBases(address) {
            let asked = base.appendingPathComponent("1/validate-token")
            do {
                let (data, response) = try await session.data(for: URLRequest(url: asked))
                lock.withLock { through = true }
                guard let http = response as? HTTPURLResponse else { continue }
                if let said = ListenLook.read(base: base, asked: asked, status: http.statusCode, body: data,
                                              location: http.value(forHTTPHeaderField: "Location")) { return said }
            } catch {
                return address.isSecure && AddressLooker.metTls(error) ? .untrusted : .nothing
            }
        }
        return .other
    }

    #if canImport(Darwin)
    public func urlSession(_ session: URLSession, taskIsWaitingForConnectivity task: URLSessionTask) {
        lock.withLock { waiting = true }
    }
    #endif

    public func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                           newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
