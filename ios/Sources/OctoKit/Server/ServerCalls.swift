import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// Calls that read their answer the way every Octo app does: an error page is "HTTP <code> from
// <endpoint>", a missing key falls back to a default when there is one, and every failure is
// one of the SubsonicError kinds.
extension SubsonicClient {
    /// The part of the answer under `key` (the whole answer when nil), or `fallback` when the
    /// answer leaves it out. Without a fallback a missing key is an error.
    public func answer<T: Decodable>(_ endpoint: String, _ params: [(String, String)] = [], key: String?,
                                     fallback: T? = nil, timeout: TimeInterval = 30) async throws -> T {
        let data = try await exchange(request(url(endpoint, params), timeout: timeout), endpoint: endpoint)
        return try Self.read(data, key: key, fallback: fallback)
    }

    /// The same as `answer`, read in the language of the answer: its decoder knows it
    /// (`Decoder.serverLanguage`), and a refusal comes back as `ServerSaid` in it.
    public func heard<T: Decodable>(_ endpoint: String, _ params: [(String, String)] = [], key: String?,
                                    fallback: T? = nil, timeout: TimeInterval = 30) async throws -> T {
        let (data, language) = try await exchangeHeard(request(url(endpoint, params), timeout: timeout), endpoint: endpoint)
        return try Self.read(data, key: key, fallback: fallback, language: language)
    }

    /// A call that answers only ok or an error.
    public func answerOK(_ endpoint: String, _ params: [(String, String)] = []) async throws {
        _ = try await exchange(request(url(endpoint, params)), endpoint: endpoint)
    }

    /// A call whose answer may leave its key out, or send null: nil then.
    public func answerIfAny<T: Decodable>(_ endpoint: String, _ params: [(String, String)] = [], key: String) async throws -> T? {
        let data = try await exchange(request(url(endpoint, params)), endpoint: endpoint)
        guard let found = try Self.payload(data, key: key) else { return nil }
        return try Self.decodeValue(found)
    }

    /// Sends the params in a form body rather than the address, which proxies and servers write
    /// to their logs. Only the sign-in is in the address.
    @discardableResult
    public func postForm(_ endpoint: String, _ params: [(String, String)], timeout: TimeInterval = 30) async throws -> Data {
        try await exchange(formRequest(endpoint, params, timeout: timeout), endpoint: endpoint)
    }

    /// The same as `postForm`, with the language of the answer.
    public func postFormHeard(_ endpoint: String, _ params: [(String, String)], timeout: TimeInterval = 30) async throws -> (Data, String) {
        try await exchangeHeard(formRequest(endpoint, params, timeout: timeout), endpoint: endpoint)
    }

    private func formRequest(_ endpoint: String, _ params: [(String, String)], timeout: TimeInterval) -> URLRequest {
        var request = request(url(endpoint), timeout: timeout)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data(Self.formBody(params).utf8)
        return request
    }

    /// The same server, headers and address signed in with another secret, for checking a
    /// password without touching this client.
    public func withSecret(_ secret: String) -> SubsonicClient {
        with(Credentials(username: credentials.username, password: secret, mode: credentials.mode))
    }

    /// What this client signs in with, for sealing into a hand-over to the same person's other
    /// device. Never logged or sent anywhere else.
    public func handOverSecret() -> String { credentials.secret }

    /// Runs one request through `ServerExchange` and hands back its body once it is known to be
    /// an ok answer.
    func exchange(_ request: URLRequest, endpoint: String) async throws -> Data {
        let (data, _) = try await sent(request, endpoint: endpoint)
        _ = try Self.payload(data, key: nil)
        return data
    }

    /// The same, with the language of the answer's words (`Content-Language`, "en" when it names
    /// none); a refusal comes back as `ServerSaid` in that language.
    func exchangeHeard(_ request: URLRequest, endpoint: String) async throws -> (Data, String) {
        let (data, response) = try await sent(request, endpoint: endpoint)
        let language = primaryLanguage(response.value(forHTTPHeaderField: "Content-Language"))
        _ = try Self.payload(data, key: nil, language: language)
        return (data, language)
    }

    private func sent(_ request: URLRequest, endpoint: String) async throws -> (Data, HTTPURLResponse) {
        do {
            return try await ServerExchange.data(for: request, client: self, endpoint: endpoint)
        } catch let error as SubsonicError {
            throw error
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError where error.code == .cancelled && Task.isCancelled {
            throw CancellationError()
        } catch {
            throw SubsonicError(error)
        }
    }

    /// The `subsonic-response` object's part under `key`, after checking its status. With a
    /// language, a refusal is thrown as `ServerSaid` holding the server's words in it.
    static func payload(_ data: Data, key: String?, language: String? = nil) throws -> Any? {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let root = object["subsonic-response"] as? [String: Any]
        else { throw SubsonicError.notSubsonic(SubsonicError.notSubsonicWords, status: nil) }
        if (root["status"] as? String) != "ok" {
            let error = root["error"] as? [String: Any]
            let code = JSONValue.int(error?["code"]) ?? 0
            let said = error?["message"] as? String
            let message = said ?? "Request failed"
            let failure: SubsonicError = switch code {
            case 40, 44: .wrongCredentials(message)
            case 41, 42: .authNotSupported(code: code, message: message)
            case 70: .notFound(message)
            default: .server(code: code, message: message)
            }
            if let language { throw ServerSaid(failure: failure, words: ServerWords(said ?? "", language: language)) }
            throw failure
        }
        guard let key else { return root }
        guard let value = root[key], !(value is NSNull) else { return nil }
        return value
    }

    static func read<T: Decodable>(_ data: Data, key: String?, fallback: T?, language: String = "en") throws -> T {
        if let found = try payload(data, key: key) { return try decodeValue(found, language: language) }
        if let fallback { return fallback }
        throw SubsonicError.server(code: 0, message: "Missing \"\(key ?? "")\" in the answer")
    }

    static func decodeValue<T: Decodable>(_ value: Any, language: String = "en") throws -> T {
        let decoder = JSONDecoder()
        decoder.userInfo[.serverLanguage] = language
        guard let json = try? JSONSerialization.data(withJSONObject: value, options: [.fragmentsAllowed]),
              let decoded = try? decoder.decode(T.self, from: json)
        else { throw SubsonicError.notSubsonic(SubsonicError.notSubsonicWords, status: nil) }
        return decoded
    }

    /// A form body, every value percent-encoded.
    static func formBody(_ params: [(String, String)]) -> String {
        params.map { "\(formEncode($0.0))=\(formEncode($0.1))" }.joined(separator: "&")
    }

    static func formEncode(_ text: String) -> String {
        text.addingPercentEncoding(withAllowedCharacters: formSafe) ?? text
    }

    static let formSafe = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._*")

    /// The server's own extensions as "name:version" strings, or nil when it could not be asked.
    public func extensionList() async throws -> [String] {
        let list: [Extension] = try await answer("getOpenSubsonicExtensions", key: "openSubsonicExtensions", fallback: [])
        return list.flatMap { e in e.versions.map { "\(e.name):\($0)" } }
    }

    /// Whether the server lists an extension at this version, or nil when it could not be
    /// asked: out of reach, a proxy answering while it restarts, a sign-in page in front of the
    /// server, a page that is not the server's, or the sign-in refused. A server that answers
    /// with an error, or has no such address (a 404), has no extensions to list, which is a no.
    public func supportsIfKnown(_ name: String, version: Int = 1) async -> Bool? {
        do {
            return try await extensionList().contains("\(name):\(version)")
        } catch let error as SubsonicError {
            switch error {
            case .unreachable, .wrongCredentials: return nil
            case .notSubsonic(_, let status, let gateway, _): return gateway == nil && status != nil && !error.serverBusy ? false : nil
            default: return false
            }
        } catch {
            return nil
        }
    }

    /// Pings the server and answers what it says about itself.
    public func ping() async throws -> ServerInfo {
        try await answer("ping", key: nil)
    }

    /// Tells an Octo server listing `octoPlaybackReport` where a streamed song
    /// is playing right now, so Listen first counts real playing time. Returns
    /// `octoListening`, or `nil` if the answer omitted the field.
    public func reportPlayback(
        mediaId: String,
        octoPlay: String,
        state: String,
        positionMs: Int64,
        playbackRate: Double = 1.0
    ) async throws -> Bool? {
        struct Answer: Decodable {
            let octoListening: Bool?
        }
        let body: Answer = try await answer(
            "reportPlayback",
            [
                ("mediaId", mediaId),
                (PLAY_TOKEN_PARAM, octoPlay),
                ("mediaType", "song"),
                ("positionMs", "\(max(0, positionMs))"),
                ("state", state),
                ("playbackRate", formatPlaybackRate(playbackRate)),
                ("ignoreScrobble", "true"),
                (OCTO_BEATS_PARAM, "1"),
            ],
            key: nil,
            timeout: 15
        )
        return body.octoListening
    }
}

/// Lenient reads of JSON values found by JSONSerialization.
enum JSONValue {
    static func int(_ value: Any?) -> Int? {
        switch value {
        case let int as Int: return int
        case let double as Double: return double.isFinite ? Int(double) : nil
        case let number as NSNumber: return number.intValue
        case let text as String: return Int(text.trimmingCharacters(in: .whitespaces))
        default: return nil
        }
    }
}

// Lenient reads for answers whose fields may be missing, null, or of another type.
extension KeyedDecodingContainer {
    func long(_ key: Key) -> Int64? {
        if let i = try? decodeIfPresent(Int64.self, forKey: key) { return i }
        if let d = try? decodeIfPresent(Double.self, forKey: key), d.isFinite { return Int64(d) }
        if let s = try? decodeIfPresent(String.self, forKey: key) { return Int64(s.trimmingCharacters(in: .whitespaces)) }
        return nil
    }

    func double(_ key: Key) -> Double? {
        if let d = try? decodeIfPresent(Double.self, forKey: key) { return d }
        if let s = try? decodeIfPresent(String.self, forKey: key) { return Double(s) }
        return nil
    }

    /// A list that reads as empty when it is missing or of another shape.
    func list<T: Decodable>(_ key: Key, of type: T.Type = T.self) -> [T] {
        (try? decodeIfPresent([T].self, forKey: key)) ?? []
    }

    func object<T: Decodable>(_ key: Key, of type: T.Type = T.self) -> T? {
        try? decodeIfPresent(T.self, forKey: key)
    }

    /// Text that is a string or a list of strings, for fields servers send either way.
    func strings(_ key: Key) -> [String] {
        if let list = try? decodeIfPresent([String].self, forKey: key) { return list }
        if let one = string(key) { return [one] }
        return []
    }
}
