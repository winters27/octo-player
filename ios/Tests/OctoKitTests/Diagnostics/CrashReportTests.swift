import Foundation
import Testing
@testable import OctoKit

@Suite struct CrashReportTests {
    private func facts(message: String? = "Failed for brandon_w at music.example.com", problem: String = "NSInvalidArgumentException",
                       place: String = "Player.play", version: String = "1.14.0", kind: String = "crash") -> CrashFacts {
        CrashFacts(kind: kind, installId: "install-1", itemKey: "raw-crash-2026-12-03-100000-1764756000000", appVersion: version, build: "200",
                   system: "iPhone OS 26.2, iPhone17,1", happenedAtMs: 1_764_756_000_000, signature: "0123456789abcdef", problem: problem, place: place,
                   message: message, top: ["Player.play + 0x4", "Octo+0x1010"], details: "details")
    }

    private let config = ScrubConfig(needles: ["server:music.example.com", "user:brandon_w"], folders: [], headings: [])

    @Test func idsAreAUuidV5OfInstallAndKey() {
        #expect(CrashIds.uuidV5(namespace: "6ba7b810-9dad-11d1-80b4-00c04fd430c8", name: "python.org") == "886313e1-3b8a-5372-9b90-0c9aee199e5d")
        let id = CrashIds.reportId(installId: "install-1", itemKey: "key-a")
        #expect(id == CrashIds.reportId(installId: "install-1", itemKey: "key-a"))
        #expect(id != CrashIds.reportId(installId: "install-2", itemKey: "key-a"))
        #expect(id.count == 36)
    }

    @Test func theUploadJsonWritesExplicitNulls() throws {
        let report = CrashReports.make(facts(message: nil), config: config)
        let object = try #require(JSONSerialization.jsonObject(with: Data(CrashJson.encode(report).utf8)) as? [String: Any])
        #expect(object["message"] is NSNull)
        #expect(object["os"] is NSNull)
        #expect((object["schema"] as? Int) == 1)
        #expect(Set(object.keys) == ["schema", "id", "platform", "os", "appVersion", "build", "system", "kind", "happenedAt", "signature", "title",
                                     "problem", "place", "message", "top", "details"])
    }

    @Test func aMessageIsScrubbedThenCutAtAWordTo1000Units() {
        let long = "Failed for brandon_w at music.example.com " + String(repeating: "word ", count: 400)
        let report = CrashReports.make(facts(message: long), config: config)
        let message = report.message ?? ""
        #expect(!message.contains("music.example.com"))
        #expect(!message.contains("brandon_w"))
        #expect(Cuts.units(message) <= 1_000)
        #expect(!message.hasSuffix(" "))
        #expect(message.hasSuffix("word"))
    }

    @Test func aMessageOfOnlyWhitespaceIsNull() {
        #expect(CrashReports.make(facts(message: "  \n "), config: config).message == nil)
    }

    @Test func titlesComeFromTheProblemAndPlace() {
        let report = CrashReports.make(facts(), config: config)
        #expect(report.title == "iPhone 1.14.0: NSInvalidArgumentException in Player.play")
        #expect(CrashReports.make(facts(place: ""), config: config).title == "iPhone 1.14.0: NSInvalidArgumentException")
        #expect(report.happenedAt == "2025-12-03T10:00:00Z")
    }

    @Test func titleNeverPassesOneHundredTwentyUnits() {
        let place = String(repeating: "Very.Long.Name", count: 20)
        let report = CrashReports.make(facts(problem: "EXC_BAD_ACCESS", place: place), config: config)
        #expect(Cuts.units(report.title) <= 120)
        #expect(!report.title.contains("\u{2026}"))
        #expect(CrashTitle.make(app: "iPhone", version: "1", problem: "P", place: "a.b.c.d", placeShort: "c.d") == "iPhone 1: P in a.b.c.d")
        let tight = CrashTitle.make(app: "iPhone", version: "1", problem: String(repeating: "p", count: 100), place: "a.b.c.d", placeShort: "c.d")
        #expect(tight.hasSuffix("in c.d"))
    }

    @Test func topLinesAreScrubbedByPatternsOnlyAndCut() {
        let report = CrashReports.make(facts(), config: config)
        #expect(report.top == ["Player.play + 0x4", "Octo+0x1010"])
        #expect(CrashReports.make(CrashFacts(kind: "crash", installId: "i", itemKey: "k", appVersion: "1", build: "1", system: "s", happenedAtMs: 0,
                                             signature: "s", problem: "p", place: "", message: nil, top: [String(repeating: "x", count: 500)],
                                             details: ""), config: config).top[0].count == 300)
    }

    @Test func theStateRuleKeepsMissingSignedOutApiKeyAndNonOctoServers() {
        let good = ServerFacts(label: "Home", signedIn: true, apiKey: false, octo: true)
        #expect(CrashRules.stateAtCollection(good, switchOn: true) == .waiting)
        #expect(CrashRules.stateAtCollection(good, switchOn: false) == .kept)
        #expect(CrashRules.stateAtCollection(nil, switchOn: true) == .kept)
        #expect(CrashRules.stateAtCollection(ServerFacts(label: "H", signedIn: false, apiKey: false, octo: true), switchOn: true) == .kept)
        #expect(CrashRules.stateAtCollection(ServerFacts(label: "H", signedIn: true, apiKey: true, octo: true), switchOn: true) == .kept)
        #expect(CrashRules.stateAtCollection(ServerFacts(label: "H", signedIn: true, apiKey: false, octo: false), switchOn: true) == .kept)
    }

    @Test func theSignatureIsSixteenHexOfSha256OverTheLines() {
        let first = CrashSignature.hash(platform: "iphone", kind: "crash", keyLines: ["1", "11", ""])
        #expect(first.count == 16)
        #expect(first == CrashSignature.hash(platform: "iphone", kind: "crash", keyLines: ["1", "11", ""]))
        #expect(first != CrashSignature.hash(platform: "iphone", kind: "freeze", keyLines: ["1", "11", ""]))
        let text = "iphone\ncrash\n1\n11\n"
        #expect(first == String(Hashes.sha256Hex(Data(text.utf8)).prefix(16)))
    }
}
