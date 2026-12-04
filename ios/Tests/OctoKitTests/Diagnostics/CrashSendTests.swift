import Foundation
import Testing
@testable import OctoKit

final class FakeClient: CrashClient, @unchecked Sendable {
    private let lock = NSLock()
    private(set) var letGoCount = 0
    func letGo() { lock.withLock { letGoCount += 1 } }
}

final class FakeClients: CrashClients, @unchecked Sendable {
    var opens: [String: ClientOpen] = [:]
    let client = FakeClient()
    func open(_ serverId: String) -> ClientOpen { opens[serverId] ?? .ready(client) }
}

final class ScriptedPoster: CrashPoster, @unchecked Sendable {
    private let lock = NSLock()
    var answers: [Result<CrashAnswer, Error>] = []
    private(set) var bodies: [String] = []

    func post(_ client: CrashClient, json: String) async throws -> CrashAnswer {
        let next: Result<CrashAnswer, Error> = lock.withLock {
            bodies.append(json)
            return answers.isEmpty ? .success(CrashAnswer(code: 200, body: "{\"stored\":true}")) : answers.removeFirst()
        }
        return try next.get()
    }
}

@Suite struct CrashSendTests {
    private let good = ServerFacts(label: "Home", signedIn: true, apiKey: false, octo: true)

    private func report(_ id: String, kind: String = "crash", at: String = "2026-12-03T10:00:00Z", details: String = "d") -> CrashReport {
        CrashReport(id: id, platform: "iphone", os: nil, appVersion: "1.14.0", build: "200", system: "iOS", kind: kind, happenedAt: at, signature: "s",
                    title: "t", problem: "p", place: "", message: nil, top: [], details: details)
    }

    private struct Rig {
        let store: CrashReportStore
        let clients = FakeClients()
        let poster = ScriptedPoster()
        let clock: ClockBox
        let send: CrashSend

        init(facts: @escaping @Sendable (String) -> ServerFacts?, switchOn: @escaping @Sendable () -> Bool = { true }) {
            let clock = ClockBox()
            self.clock = clock
            store = CrashReportStore.standalone(folder: CrashFixtures.folder().appending(path: "crash-reports"), clock: { clock.now })
            send = CrashSend(store: store, clients: clients, poster: poster, facts: facts, switchOn: switchOn, clock: { clock.now })
        }
    }

    private func rig(_ facts: ServerFacts? = nil, switchOn: Bool = true) -> Rig {
        let f = facts ?? good
        return Rig(facts: { _ in f }, switchOn: { switchOn })
    }

    @Test func aSentAnswerWithAStoredBooleanMarksSentAndRecordsTheServerLabel() async {
        let r = rig()
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        let result = await r.send.pass()
        #expect(result.sent == 1)
        #expect(r.store.get("aaaa")?.state == .sent)
        #expect(r.store.get("aaaa")?.sentTo == "Home")
        #expect(r.clients.client.letGoCount == 1)
    }

    @Test func aTwoHundredWithoutAStoredBooleanIsAWaitNotSent() async {
        let r = rig()
        r.poster.answers = [.success(CrashAnswer(code: 200, body: "<html>sign in</html>"))]
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        #expect(r.store.get("aaaa")?.state == .waiting)
        #expect(r.store.get("aaaa")?.retryAfter == Int64.max)
        #expect(!CrashAnswers.storedJson("{\"stored\":\"true\"}"))
        #expect(!CrashAnswers.storedJson("{\"stored\":1}"))
        #expect(CrashAnswers.storedJson("{\"stored\":false}"))
    }

    @Test func theAnswerTableClassifiesEveryCode() {
        func outcome(_ code: Int, _ body: String = "", header: String? = nil, resend: Bool = true) -> CrashOutcome {
            CrashAnswers.classify(CrashAnswer(code: code, body: body, retryAfterHeader: header), now: 1_000, canResend: resend)
        }
        #expect(outcome(200, "{\"stored\":true}") == .sent)
        #expect(outcome(302) == .wait(until: Int64.max, counted: false))
        #expect(outcome(400, "{\"message\":\"bad title\"}") == .refused(words: "bad title"))
        #expect(outcome(401) == .wait(until: Int64.max, counted: false))
        #expect(outcome(403) == .wait(until: Int64.max, counted: false))
        #expect(outcome(404) == .tooOld)
        #expect(outcome(405) == .tooOld)
        #expect(outcome(410) == .tooOld)
        #expect(outcome(413) == .resend)
        #expect(outcome(413, resend: false) == .refused(words: nil))
        #expect(outcome(429, "{\"retryAfter\":30}") == .wait(until: 31_000, counted: false))
        #expect(outcome(429, "", header: "7") == .wait(until: 8_000, counted: false))
        #expect(outcome(429) == .wait(until: 1_000 + 3_600_000, counted: false))
        #expect(outcome(500) == .wait(until: 0, counted: true))
        #expect(outcome(503) == .wait(until: 0, counted: true))
    }

    @Test func launchReportsGoFirstThenOldestFirst() async {
        let r = rig()
        r.store.put(report("aaaa", at: "2026-12-03T10:00:00Z"), state: .waiting, serverId: "s")
        r.store.put(report("bbbb", kind: "launch", at: "2026-12-03T12:00:00Z"), state: .waiting, serverId: "s")
        r.store.put(report("cccc", at: "2026-12-03T09:00:00Z"), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        let ids = r.poster.bodies.compactMap { body in ["aaaa", "bbbb", "cccc"].first { body.contains("\"id\":\"\($0)\"") } }
        #expect(ids == ["bbbb", "cccc", "aaaa"])
    }

    @Test func aKeychainFailedReadWaitsWithoutCounting() async {
        let r = rig()
        r.clients.opens["s"] = .unreadable
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        #expect(r.store.get("aaaa")?.state == .waiting)
        #expect(r.store.get("aaaa")?.tries == 0)
        #expect(r.poster.bodies.isEmpty)
    }

    @Test func anHttpGatewayServerIsNeverSentTo() async {
        let r = rig()
        r.clients.opens["s"] = .needsHttps
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        #expect(r.poster.bodies.isEmpty)
        #expect(r.store.get("aaaa")?.state == .waiting)
    }

    @Test func aServerErrorCountsATryAndIsNotRetriedInTheSamePass() async {
        let r = rig()
        r.poster.answers = [.success(CrashAnswer(code: 500, body: ""))]
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        #expect(r.store.get("aaaa")?.tries == 1)
        _ = await r.send.pass()
        #expect(r.poster.bodies.count == 1)
    }

    @Test func tenFailedTriesAndThirtyDaysGiveUp() async {
        let r = rig()
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        r.store.update("aaaa") { var next = $0; next.tries = 9; return next }
        r.poster.answers = [.success(CrashAnswer(code: 500, body: ""))]
        _ = await r.send.pass()
        #expect(r.store.get("aaaa")?.state == .gaveUp)
        let old = rig()
        old.store.put(report("bbbb"), state: .waiting, serverId: "s")
        old.clock.now += 31 * 86_400_000
        _ = await old.send.pass()
        #expect(old.store.get("bbbb")?.state == .gaveUp)
        #expect(old.poster.bodies.isEmpty)
    }

    @Test func aRefusedAnswerKeepsTheServersWords() async {
        let r = rig()
        r.poster.answers = [.success(CrashAnswer(code: 400, body: "{\"error\":\"title too long\"}"))]
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        #expect(r.store.get("aaaa")?.state == .refused)
        #expect(r.store.get("aaaa")?.words == "title too long")
    }

    @Test func a413ResendsOnceWithTheDetailsCutThenRefuses() async {
        let r = rig()
        let big = String(repeating: "x", count: 200_000)
        r.poster.answers = [.success(CrashAnswer(code: 413, body: "")), .success(CrashAnswer(code: 413, body: ""))]
        r.store.put(report("aaaa", details: big), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        #expect(r.poster.bodies.count == 2)
        #expect(r.poster.bodies[1].utf8.count < r.poster.bodies[0].utf8.count)
        #expect(r.store.get("aaaa")?.state == .refused)
    }

    @Test func a404MarksTheServerTooOldAndItIsNotRetriedUntilSignIn() async {
        let r = rig()
        r.poster.answers = [.success(CrashAnswer(code: 404, body: ""))]
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        _ = await r.send.pass()
        #expect(r.store.get("aaaa")?.state == .serverTooOld)
        _ = await r.send.pass()
        #expect(r.poster.bodies.count == 1)
        r.send.onSignIn()
        _ = await r.send.pass()
        #expect(r.poster.bodies.count == 2)
    }

    @Test func apiKeyMissingAndSignedOutServersAreKept() async {
        for facts in [ServerFacts(label: "H", signedIn: true, apiKey: true, octo: true), ServerFacts(label: "H", signedIn: false, apiKey: false, octo: true),
                      ServerFacts(label: "H", signedIn: true, apiKey: false, octo: false)] {
            let r = rig(facts)
            r.store.put(report("aaaa"), state: .waiting, serverId: "s")
            _ = await r.send.pass()
            #expect(r.store.get("aaaa")?.state == .kept)
            #expect(r.poster.bodies.isEmpty)
        }
        let none = Rig(facts: { _ in nil })
        none.store.put(report("bbbb"), state: .waiting, serverId: "s")
        _ = await none.send.pass()
        #expect(none.store.get("bbbb")?.state == .kept)
    }

    @Test func aSwitchThatIsOffSendsNothingAndSendNowNeedsTheSwitch() async {
        let off = rig(switchOn: false)
        off.store.put(report("aaaa"), state: .waiting, serverId: "s")
        #expect(await off.send.pass() == CrashSend.PassResult(sent: 0, stoppedByNetwork: false))
        #expect(await off.send.sendNow("aaaa") == nil)
        let on = rig()
        on.store.put(report("bbbb"), state: .kept, serverId: "s")
        #expect(await on.send.sendNow("bbbb") == .sent)
    }

    @Test func aNetworkFailureStopsThePassAndATlsFailureCountsATry() async {
        let r = rig()
        r.poster.answers = [.failure(URLError(.notConnectedToInternet))]
        r.store.put(report("aaaa"), state: .waiting, serverId: "s")
        r.store.put(report("bbbb", at: "2026-12-03T11:00:00Z"), state: .waiting, serverId: "s")
        let result = await r.send.pass()
        #expect(result.stoppedByNetwork)
        #expect(r.poster.bodies.count == 1)
        #expect(r.store.get("aaaa")?.tries == 0)
        let tls = rig()
        tls.poster.answers = [.failure(URLError(.serverCertificateUntrusted))]
        tls.store.put(report("cccc"), state: .waiting, serverId: "s")
        _ = await tls.send.pass()
        #expect(tls.store.get("cccc")?.tries == 1)
    }

    @Test func theKeepRuleReadsStoredServerRunsOcto() throws {
        let rules = try SourceText.read("OctoKit/Catalog/Discovery/DiscoveryRules.swift")
        #expect(rules.contains("public var runsOcto: Bool { isOctoServer(probed: isOcto, serverType: serverType, extensions: extensions) }"))
        #expect(isOctoServer(probed: false, serverType: "octo", extensions: [String]()))
        #expect(isOctoServer(probed: false, serverType: nil, extensions: ["octoFamily"]))
        #expect(!isOctoServer(probed: false, serverType: "navidrome", extensions: ["x"]))
    }
}

final class ClockBox: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Int64 = 1_764_756_000_000
    var now: Int64 {
        get { lock.withLock { value } }
        set { lock.withLock { value = newValue } }
    }
}
