// Octo Connect over a signed-in server: the /rest/octoConnect* calls, each signed with
// f=json and this device's headers, and the event stream read through a data delegate into an
// async stream (45 s with nothing heard ends it; it never gives up on its own while events
// come). Foundation only, so the same code runs in the Linux tests.
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The calls the Connect engine needs, so tests can stand in for the server.
@MainActor
public protocol ConnectTransport: AnyObject {
    /// The event stream until it ends; it throws when it cannot open or drops.
    func events() -> AsyncThrowingStream<ConnectEvent, Error>
    func devices() async throws -> ConnectDevices
    func report(_ report: ConnectReport) async throws -> ConnectStateReply
    func command(target: String, commandId: String, action: ConnectAction) async throws -> ConnectCommandReply
    func ack(commandId: String, fromDeviceId: String?, ok: Bool, errorCode: String?, message: String?) async throws -> ConnectAckReply
    /// Tells the server a move here is still starting, so it keeps waiting for it.
    func progress(commandId: String, fromDeviceId: String?) async throws -> ConnectAckReply
    func transfer(to: String, from: String?, play: Bool) async throws -> ConnectTransferResult
    /// Takes the music of the install `fromBaseDeviceId` here (octoConnect 2 only).
    func resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) async throws -> ConnectResumeReply
    func leave() async throws
}

public enum ConnectFailure: Error, Equatable {
    /// An action only the server may send.
    case serverOnly(String)
}

/// How a session answers a certificate or sign-in challenge, as the app's own session does.
public typealias ConnectTrust = @Sendable (URLAuthenticationChallenge) -> (URLSession.AuthChallengeDisposition, URLCredential?)

@MainActor
public final class ConnectClient: ConnectTransport {
    public static let idleSeconds: TimeInterval = 45
    public static let callSeconds: TimeInterval = 30
    /// A move and a take-here are answered only once the device taking the music sounds, up to 32 s.
    public static let moveCallSeconds: TimeInterval = 40
    static let eventsEndpoint = "octoConnectEvents"
    static let transferEndpoint = "octoConnectTransfer"
    static let resumeEndpoint = "octoConnectResume"

    /// How long a call to `endpoint` may take.
    public static func callTimeout(_ endpoint: String) -> TimeInterval {
        endpoint == transferEndpoint || endpoint == resumeEndpoint ? moveCallSeconds : callSeconds
    }

    private let current: @MainActor () -> SubsonicClient
    private let deviceName: @MainActor () -> String?
    private let connectSession: String?
    private let trust: ConnectTrust?

    /// `client` is read for every call and every stream opened, so a new address or password
    /// is used at once; `deviceName` is the name the person gave this device, read for every
    /// call; `connectSession` separates two Connect devices on one install (the web player's
    /// tabs), nil for an app.
    public init(client: @escaping @MainActor () -> SubsonicClient, deviceName: @escaping @MainActor () -> String? = { nil },
                connectSession: String? = nil, trust: ConnectTrust? = nil) {
        current = client
        self.deviceName = deviceName
        self.connectSession = connectSession
        self.trust = trust
    }

    public convenience init(_ client: SubsonicClient, deviceName: @escaping @MainActor () -> String? = { nil }, connectSession: String? = nil,
                            trust: ConnectTrust? = nil) {
        self.init(client: { client }, deviceName: deviceName, connectSession: connectSession, trust: trust)
    }

    /// The server's client as it is now.
    public var client: SubsonicClient { current() }

    /// This device's Connect headers: its id, its name percent-encoded and cut to 64, and the
    /// Connect session when there is one.
    public func headers() -> [String: String] {
        let named = (deviceName() ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let identity = DeviceIdentity(id: client.device.id, name: named.isEmpty ? client.device.name : named)
        var out = identity.headers
        if let connectSession, !connectSession.isEmpty { out["X-Octo-Connect-Session"] = String(connectSession.prefix(64)) }
        return out
    }

    /// The event stream's request: signed, f=json, asking for events, and 45 s at most between bytes.
    public func streamRequest() -> URLRequest {
        let client = client
        var request = client.request(client.url(Self.eventsEndpoint), timeout: Self.idleSeconds)
        request.timeoutInterval = Self.idleSeconds
        request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
        for (name, value) in headers() { request.setValue(value, forHTTPHeaderField: name) }
        return client.prepared(request)
    }

    /// The stream's session settings: the app session's own, with the 45 s idle limit, no limit
    /// on how long the stream lives, and no cookie jar of its own (the request carries the
    /// sign-in page's cookies, and the answer's are kept in the client's store).
    public func streamConfiguration() -> URLSessionConfiguration {
        let configuration = (client.session.configuration.copy() as? URLSessionConfiguration) ?? .ephemeral
        configuration.timeoutIntervalForRequest = Self.idleSeconds
        configuration.timeoutIntervalForResource = SseReader.unlimitedSeconds
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        return configuration
    }

    public func events() -> AsyncThrowingStream<ConnectEvent, Error> {
        let request = streamRequest()
        let configuration = streamConfiguration()
        let client = client
        let trust = trust
        return AsyncThrowingStream { continuation in
            let reader = SseReader(continuation: continuation, client: client, trust: trust)
            continuation.onTermination = { _ in reader.cancel() }
            reader.start(request, configuration: configuration)
        }
    }

    public func devices() async throws -> ConnectDevices {
        try await post("octoConnectDevices", Data("{}".utf8))
    }

    public func report(_ report: ConnectReport) async throws -> ConnectStateReply {
        try await post("octoConnectState", try JSONEncoder().encode(report))
    }

    public func command(target: String, commandId: String, action: ConnectAction) async throws -> ConnectCommandReply {
        guard !action.fromServer else { throw ConnectFailure.serverOnly(action.type) }
        return try await post("octoConnectCommand", try JSONEncoder().encode(CommandBody(targetDeviceId: target, commandId: commandId, action: action)))
    }

    public func ack(commandId: String, fromDeviceId: String?, ok: Bool, errorCode: String?, message: String?) async throws -> ConnectAckReply {
        let body = AckBody(commandId: commandId, fromDeviceId: fromDeviceId, ok: ok, errorCode: errorCode, message: message)
        return try await post("octoConnectAck", try JSONEncoder().encode(body))
    }

    public func progress(commandId: String, fromDeviceId: String?) async throws -> ConnectAckReply {
        try await post("octoConnectAck", try JSONEncoder().encode(ProgressBody(commandId: commandId, fromDeviceId: fromDeviceId)))
    }

    public func transfer(to: String, from: String?, play: Bool) async throws -> ConnectTransferResult {
        try await post(Self.transferEndpoint, try JSONEncoder().encode(TransferBody(fromDeviceId: from, toDeviceId: to, play: play)))
    }

    public func resume(fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) async throws -> ConnectResumeReply {
        let body = ResumeBody(fromBaseDeviceId: fromBaseDeviceId, expectTrackId: expectTrackId, capabilities: capabilities)
        return try await post(Self.resumeEndpoint, try JSONEncoder().encode(body))
    }

    public func leave() async throws {
        let _: ConnectStateReply = try await post("octoConnectLeave", Data("{}".utf8))
    }

    private func post<T: Decodable>(_ endpoint: String, _ body: Data) async throws -> T {
        let client = client
        var request = client.request(client.url(endpoint), timeout: Self.callTimeout(endpoint))
        request.httpMethod = "POST"
        request.httpBody = body
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        for (name, value) in headers() { request.setValue(value, forHTTPHeaderField: name) }
        let data = try await client.body(of: request)
        let answer: ConnectPayload<T> = try SubsonicClient.decode(data, key: nil)
        return answer.value
    }
}

/// The `octoConnect` part of an answer, or the empty one when the server left it out.
private struct ConnectPayload<T: Decodable>: Decodable {
    let value: T

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        if let found = (try? c.decodeIfPresent(T.self, forKey: AnyKey(connectExtension))) ?? nil {
            value = found
        } else {
            value = try JSONDecoder().decode(T.self, from: Data("{}".utf8))
        }
    }
}

private struct CommandBody: Encodable {
    let targetDeviceId: String
    let commandId: String
    let action: ConnectAction
}

private struct AckBody: Encodable {
    let commandId: String
    let fromDeviceId: String?
    let ok: Bool
    let errorCode: String?
    let message: String?
}

private struct ProgressBody: Encodable {
    let commandId: String
    let fromDeviceId: String?
    let progress = true

    enum CodingKeys: String, CodingKey { case commandId, fromDeviceId, progress }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(commandId, forKey: .commandId)
        try c.encodeIfPresent(fromDeviceId, forKey: .fromDeviceId)
        try c.encode(progress, forKey: .progress)
    }
}

private struct TransferBody: Encodable {
    let fromDeviceId: String?
    let toDeviceId: String
    let play: Bool
}

private struct ResumeBody: Encodable {
    let fromBaseDeviceId: String
    let expectTrackId: String?
    let capabilities: ConnectCapabilities

    enum CodingKeys: String, CodingKey { case fromBaseDeviceId, expectTrackId, capabilities }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(fromBaseDeviceId, forKey: .fromBaseDeviceId)
        try c.encode(expectTrackId, forKey: .expectTrackId)
        try c.encode(capabilities, forKey: .capabilities)
    }
}

/// One event stream: its own session over the app session's settings, bytes read through the
/// line parser into events as they come, and the server's own refusal read when it answers with
/// JSON instead of a stream.
final class SseReader: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    static let unlimitedSeconds: TimeInterval = 7 * 24 * 60 * 60
    private static let bodyCap = 64 * 1024

    private let continuation: AsyncThrowingStream<ConnectEvent, Error>.Continuation
    private let client: SubsonicClient
    private let trust: ConnectTrust?
    private let lock = NSLock()
    private var session: URLSession?
    private var task: URLSessionDataTask?
    private var parser = SseLineParser()
    private var decided = false
    private var streaming = false
    private var body = Data()
    private var refused: Error?

    init(continuation: AsyncThrowingStream<ConnectEvent, Error>.Continuation, client: SubsonicClient, trust: ConnectTrust?) {
        self.continuation = continuation
        self.client = client
        self.trust = trust
    }

    func start(_ request: URLRequest, configuration: URLSessionConfiguration) {
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: queue)
        let task = session.dataTask(with: request)
        lock.withLock {
            self.session = session
            self.task = task
        }
        task.resume()
    }

    func cancel() {
        let (session, task) = lock.withLock { (self.session, self.task) }
        task?.cancel()
        session?.invalidateAndCancel()
    }

    /// Reads the answer's status and type once, before its first bytes: its sign-in page cookies
    /// are kept, a sign-in page answering in the server's place or an error status ends the
    /// stream, and an answer that is not a stream is kept whole to read the server's words.
    private func decide(_ task: URLSessionTask) {
        guard !decided else { return }
        decided = true
        guard let http = task.response as? HTTPURLResponse else {
            refused = URLError(.badServerResponse)
            return
        }
        storeCookies(of: http, in: client.cookies, scope: client.scope)
        if let gateway = signInPageInstead(of: http, sent: task.originalRequest, scope: client.scope) {
            refused = OctoError.http(http.statusCode, gateway: gateway, loginSent: carriesGatewayLogin(task.originalRequest))
            return
        }
        guard (200..<300).contains(http.statusCode) else {
            refused = OctoError.http(http.statusCode)
            return
        }
        streaming = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased().hasPrefix("text/event-stream")
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        decide(dataTask)
        if refused != nil {
            dataTask.cancel()
            return
        }
        if streaming {
            for frame in parser.feed(data) {
                if let event = ConnectEvent.parse(name: frame.name, data: frame.data) { continuation.yield(event) }
            }
        } else if body.count < Self.bodyCap {
            body.append(data)
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        decide(task)
        session.finishTasksAndInvalidate()
        if let refused {
            continuation.finish(throwing: refused)
        } else if let error {
            continuation.finish(throwing: error)
        } else if streaming {
            continuation.finish()
        } else {
            do {
                let _: Empty = try SubsonicClient.decode(body, key: nil)
                continuation.finish(throwing: OctoError.server(code: 0, message: OctoStrings.t("connect.err_stream_ended")))
            } catch {
                continuation.finish(throwing: error)
            }
        }
    }

    #if canImport(Darwin)
    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge)
        async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        trust?(challenge) ?? (.performDefaultHandling, nil)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge)
        async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        trust?(challenge) ?? (.performDefaultHandling, nil)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        let signed = client
        return hop(response: response, newRequest: request, first: task.originalRequest?.url, cookies: signed.cookies, scope: signed.scope,
                   headers: signed.headers(for:))
    }
    #endif
}
