import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct ServerFacts: Equatable, Sendable {
    public var label: String
    public var signedIn: Bool
    public var apiKey: Bool
    public var octo: Bool

    public init(label: String, signedIn: Bool, apiKey: Bool, octo: Bool) {
        self.label = label
        self.signedIn = signedIn
        self.apiKey = apiKey
        self.octo = octo
    }
}

public enum CrashRules {
    /// Kept on the device: the switch is off, or the server is missing, signed out, in API-key mode or not Octo.
    public static func kept(_ facts: ServerFacts?, switchOn: Bool) -> Bool {
        !switchOn || facts == nil || !facts!.signedIn || facts!.apiKey || !facts!.octo
    }

    public static func stateAtCollection(_ facts: ServerFacts?, switchOn: Bool) -> CrashState { kept(facts, switchOn: switchOn) ? .kept : .waiting }
}

public struct CrashAnswer: Equatable, Sendable {
    public var code: Int
    public var body: String
    public var retryAfterHeader: String?
    public var location: String?

    public init(code: Int, body: String, retryAfterHeader: String? = nil, location: String? = nil) {
        self.code = code
        self.body = body
        self.retryAfterHeader = retryAfterHeader
        self.location = location
    }
}

public enum CrashOutcome: Equatable, Sendable {
    case sent
    case wait(until: Int64, counted: Bool)
    case refused(words: String?)
    case tooOld
    case resend
}

public enum CrashAnswers {
    public static let resendBytes = 128 * 1024
    public static let defaultRetrySeconds = 3_600.0
    public static let maxRetrySeconds = 7 * 86_400.0
    public static let wordsUnits = 300

    public static func classify(_ answer: CrashAnswer, now: Int64, canResend: Bool) -> CrashOutcome {
        let code = answer.code
        switch code {
        case 200: return storedJson(answer.body) ? .sent : .wait(until: Int64.max, counted: false)
        case 300...399: return .wait(until: Int64.max, counted: false)
        case 400: return .refused(words: words(answer.body))
        case 401, 403: return .wait(until: Int64.max, counted: false)
        case 404, 405, 410: return .tooOld
        case 413: return canResend ? .resend : .refused(words: nil)
        case 429: return .wait(until: now + Int64(retrySeconds(answer) * 1_000), counted: false)
        case 400...599: return .wait(until: 0, counted: true)
        default: return .wait(until: Int64.max, counted: false)
        }
    }

    private static func object(_ body: String) -> [String: Any]? {
        body.data(using: .utf8).flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
    }

    /// A JSON object with a boolean `stored`: only the server's own answer counts as sent.
    public static func storedJson(_ body: String) -> Bool {
        guard let value = object(body)?["stored"] else { return false }
        return CFBooleanLike.isBool(value)
    }

    public static func words(_ body: String) -> String? {
        let obj = object(body)
        let said = (obj?["message"] as? String) ?? (obj?["error"] as? String)
        let text = Cuts.trim(Cuts.singleLine(said ?? body))
        let cut = Cuts.cutUnits(text, wordsUnits)
        return cut.isEmpty ? nil : cut
    }

    private static func retrySeconds(_ answer: CrashAnswer) -> Double {
        var fromBody: Double?
        if let value = object(answer.body)?["retryAfter"], !(value is String), !CFBooleanLike.isBool(value) { fromBody = (value as? NSNumber)?.doubleValue }
        let fromHeader = answer.retryAfterHeader.flatMap { Double(Cuts.trim($0)) }
        return min(max(fromBody ?? fromHeader ?? defaultRetrySeconds, 1), maxRetrySeconds)
    }
}

/// JSONSerialization hands booleans back as NSNumber; this tells a real boolean from a number.
enum CFBooleanLike {
    static func isBool(_ value: Any) -> Bool {
        #if canImport(Darwin)
        guard let number = value as? NSNumber else { return false }
        return CFGetTypeID(number) == CFBooleanGetTypeID()
        #else
        if value is Bool, !(value is NSNumber) { return true }
        guard let number = value as? NSNumber else { return false }
        return String(cString: number.objCType) == "c"
        #endif
    }
}

public protocol CrashClient: Sendable {
    func letGo()
}

public enum ClientOpen: Sendable {
    case noPassword
    case unreadable
    case needsHttps
    case ready(CrashClient)
}

public protocol CrashClients: Sendable {
    func open(_ serverId: String) -> ClientOpen
}

public protocol CrashPoster: Sendable {
    func post(_ client: CrashClient, json: String) async throws -> CrashAnswer
}

actor RunGate {
    private var busy = false
    private var waiting: [CheckedContinuation<Void, Never>] = []

    func acquire() async {
        if !busy {
            busy = true
            return
        }
        await withCheckedContinuation { waiting.append($0) }
    }

    func release() {
        if waiting.isEmpty { busy = false } else { waiting.removeFirst().resume() }
    }
}

public final class CrashSend: @unchecked Sendable {
    public static let maxTries = 10
    public static let giveUpMs: Int64 = 30 * 86_400_000

    private let store: CrashReportStore
    private let clients: CrashClients
    private let poster: CrashPoster
    private let facts: @Sendable (String) -> ServerFacts?
    private let switchOn: @Sendable () -> Bool
    private let clock: @Sendable () -> Int64
    private let gate = RunGate()
    private let lock = NSLock()
    private var tooOldTried: Set<String> = []
    private var failedHere: Set<String> = []

    public struct PassResult: Equatable, Sendable {
        public var sent: Int
        public var stoppedByNetwork: Bool
    }

    public init(store: CrashReportStore, clients: CrashClients, poster: CrashPoster, facts: @escaping @Sendable (String) -> ServerFacts?,
                switchOn: @escaping @Sendable () -> Bool, clock: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1_000) }) {
        self.store = store
        self.clients = clients
        self.poster = poster
        self.facts = facts
        self.switchOn = switchOn
        self.clock = clock
    }

    public func onSignIn() {
        store.clearSignInWaits()
        lock.withLock {
            failedHere = []
            tooOldTried = []
        }
    }

    private func due(_ record: CrashRecord, _ now: Int64) -> Bool {
        lock.withLock {
            switch record.state {
            case .waiting: record.retryAfter <= now && !failedHere.contains(record.report.id)
            case .serverTooOld: record.serverId.map { !tooOldTried.contains($0) } ?? false
            default: false
            }
        }
    }

    private enum Step { case sent, went, tooOld, waitServer(Int64), stop }

    /// One pass: `launch` reports first, then oldest first, grouped by server; the pass stops at the first network failure.
    public func pass() async -> PassResult {
        await gate.acquire()
        defer { Task { await gate.release() } }
        guard switchOn() else { return PassResult(sent: 0, stoppedByNetwork: false) }
        var sent = 0
        let now = clock()
        for record in store.list() where record.state == .waiting && now - record.storedAt > Self.giveUpMs {
            store.update(record.report.id) { var next = $0; next.state = .gaveUp; return next }
        }
        let candidates = store.list().filter { due($0, now) }.sorted { a, b in
            let left = a.report.kind == "launch" ? 0 : 1
            let right = b.report.kind == "launch" ? 0 : 1
            if left != right { return left < right }
            if a.report.happenedAt != b.report.happenedAt { return a.report.happenedAt < b.report.happenedAt }
            return a.storedAt < b.storedAt
        }
        var order: [String?] = []
        var groups: [String?: [CrashRecord]] = [:]
        for record in candidates {
            if groups[record.serverId] == nil { order.append(record.serverId) }
            groups[record.serverId, default: []].append(record)
        }
        for serverId in order {
            let records = groups[serverId] ?? []
            let serverFacts = serverId.flatMap(facts)
            guard let serverId, !CrashRules.kept(serverFacts, switchOn: true) else {
                for record in records { store.update(record.report.id) { var next = $0; next.state = .kept; return next } }
                continue
            }
            switch clients.open(serverId) {
            case .noPassword:
                for record in records {
                    store.update(record.report.id) { var next = $0; next.state = .waiting; next.retryAfter = Int64.max; return next }
                }
            case .unreadable:
                for record in records {
                    lock.withLock { _ = failedHere.insert(record.report.id) }
                    store.update(record.report.id) { var next = $0; next.state = .waiting; next.retryAfter = 0; return next }
                }
            case .needsHttps:
                break
            case .ready(let client):
                defer { client.letGo() }
                var stopServer = false
                for (index, record) in records.enumerated() {
                    switch await sendOne(record, client, serverFacts?.label) {
                    case .sent: sent += 1
                    case .went: break
                    case .tooOld:
                        for rest in records.dropFirst(index + 1) {
                            store.update(rest.report.id) { var next = $0; next.state = .serverTooOld; return next }
                        }
                        stopServer = true
                    case .waitServer(let until):
                        for rest in records.dropFirst(index + 1) {
                            store.update(rest.report.id) { var next = $0; next.state = .waiting; next.retryAfter = until; return next }
                        }
                        stopServer = true
                    case .stop: return PassResult(sent: sent, stoppedByNetwork: true)
                    }
                    if stopServer { break }
                }
            }
        }
        return PassResult(sent: sent, stoppedByNetwork: false)
    }

    /// The detail's Send button: the one report now, when the switch is on and its server qualifies. Answers its state afterward.
    public func sendNow(_ id: String) async -> CrashState? {
        await gate.acquire()
        defer { Task { await gate.release() } }
        guard let record = store.get(id), let serverId = record.serverId else { return nil }
        let serverFacts = facts(serverId)
        guard !CrashRules.kept(serverFacts, switchOn: switchOn()), case .ready(let client) = clients.open(serverId) else { return nil }
        defer { client.letGo() }
        _ = await sendOne(record, client, serverFacts?.label)
        return store.get(id)?.state
    }

    public static func isTls(_ error: Error) -> Bool {
        guard let url = error as? URLError else { return false }
        switch url.code {
        case .secureConnectionFailed, .serverCertificateHasBadDate, .serverCertificateUntrusted, .serverCertificateHasUnknownRoot,
             .serverCertificateNotYetValid, .clientCertificateRejected, .clientCertificateRequired: return true
        default: return false
        }
    }

    private func sendOne(_ record: CrashRecord, _ client: CrashClient, _ label: String?) async -> Step {
        var report = record.report
        var resent = false
        while true {
            let answer: CrashAnswer
            do {
                answer = try await poster.post(client, json: CrashJson.encode(report))
            } catch {
                markFailed(record, counted: Self.isTls(error))
                return .stop
            }
            switch CrashAnswers.classify(answer, now: clock(), canResend: !resent) {
            case .sent:
                store.update(record.report.id) { var next = $0
                    next.state = .sent
                    next.sentAt = self.clock()
                    next.sentTo = label
                    next.retryAfter = 0
                    next.words = nil
                    return next
                }
                return .sent
            case .resend:
                report.details = Cuts.cutBytes(report.details, CrashAnswers.resendBytes)
                resent = true
            case .refused(let words):
                store.update(record.report.id) { var next = $0; next.state = .refused; next.words = words; return next }
                return .went
            case .tooOld:
                lock.withLock { if let id = record.serverId { tooOldTried.insert(id) } }
                store.update(record.report.id) { var next = $0; next.state = .serverTooOld; return next }
                return .tooOld
            case .wait(let until, let counted):
                let now = clock()
                if counted || until == 0 { lock.withLock { _ = failedHere.insert(record.report.id) } }
                store.update(record.report.id) { current in
                    var next = current
                    next.tries += counted ? 1 : 0
                    let gaveUp = next.tries >= Self.maxTries || now - current.storedAt > Self.giveUpMs
                    next.state = gaveUp ? .gaveUp : .waiting
                    next.retryAfter = until
                    return next
                }
                return (!counted && (until == Int64.max || until > now)) ? .waitServer(until) : .went
            }
        }
    }

    private func markFailed(_ record: CrashRecord, counted: Bool) {
        lock.withLock { _ = failedHere.insert(record.report.id) }
        store.update(record.report.id) { current in
            var next = current
            next.tries += counted ? 1 : 0
            let gaveUp = next.tries >= Self.maxTries || self.clock() - current.storedAt > Self.giveUpMs
            next.state = gaveUp ? .gaveUp : .waiting
            next.retryAfter = 0
            return next
        }
    }
}
