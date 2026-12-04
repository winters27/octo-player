import Foundation
import Testing
@testable import OctoKit

@Suite struct IssueDraftTests {
    private func expand(_ value: Any) -> Any {
        if let array = value as? [Any] { return array.map(expand) }
        guard let object = value as? [String: Any] else { return value }
        if let unit = object["repeat"] as? String {
            let count = (object["count"] as? Int) ?? 0
            let join = (object["join"] as? String) ?? "\n"
            return (1...max(count, 1)).prefix(count).map { unit.replacingOccurrences(of: "{i}", with: String($0)) }.joined(separator: join)
        }
        if let parts = object["concat"] as? [Any] { return parts.map { (expand($0) as? String) ?? "" }.joined() }
        return object.mapValues(expand)
    }

    private func input(_ raw: Any) -> DraftInput {
        let o = expand(raw) as? [String: Any] ?? [:]
        func text(_ key: String) -> String? { o[key] as? String }
        func list(_ key: String) -> [String] { o[key] as? [String] ?? [] }
        return DraftInput(platform: text("platform") ?? "", os: text("os"), kind: text("kind") ?? "", title: text("title") ?? "", message: text("message"),
                          top: list("top"), count: Int64((o["count"] as? Int) ?? 0), firstSeen: text("firstSeen") ?? "", lastSeen: text("lastSeen") ?? "",
                          versions: list("versions"), appVersion: text("appVersion") ?? "", build: text("build") ?? "", system: text("system") ?? "",
                          signature: text("signature") ?? "", log: text("log"))
    }

    private func document() throws -> [String: Any] {
        try JSONSerialization.jsonObject(with: Data(contentsOf: CrashFixtureFiles.url("cases.json"))) as? [String: Any] ?? [:]
    }

    private func cases() throws -> [[String: Any]] { (try document()["cases"] as? [[String: Any]]) ?? [] }

    private func caseInput(_ name: String) throws -> DraftInput {
        input(try cases().first { ($0["name"] as? String) == name }?["input"] ?? [:])
    }

    @Test func theCaseFileIsThePinnedOne() throws {
        let pin = try CrashFixtureFiles.text("cases.json.sha256").split(whereSeparator: \.isWhitespace).first.map(String.init) ?? ""
        let data = try Data(contentsOf: CrashFixtureFiles.url("cases.json"))
        #expect(Hashes.sha256Hex(data) == pin)
    }

    /// Every case of the shared file gives the draft the other apps give, byte for byte (large clipboards by length and hash).
    @Test func everySharedCaseGivesTheFixturesDraftByteForByte() throws {
        let doc = try document()
        #expect((doc["version"] as? Int) == 1)
        for entry in (doc["appWords"] as? [[String: Any]]) ?? [] {
            #expect(IssueDraft.appWords(entry["platform"] as? String ?? "", entry["os"] as? String) == entry["words"] as? String)
        }
        let all = try cases()
        #expect(all.count >= 28)
        for item in all {
            let name = item["name"] as? String ?? "?"
            let draft = IssueDraft.build(input(item["input"] ?? [:]))
            let expected = item["output"] as? [String: Any] ?? [:]
            #expect(expected.count == 8, "\(name): every output key")
            for (key, got) in draft.fields {
                if let want = expected[key] as? String {
                    #expect(got == want, "\(name): \(key)")
                } else if let size = expected[key] as? [String: Any] {
                    #expect(Cuts.units(got) == (size["len"] as? Int), "\(name): \(key) length")
                    #expect(Hashes.sha256Hex(Data(got.utf8)) == (size["sha256"] as? String), "\(name): \(key) hash")
                }
            }
            #expect(Cuts.units(draft.clipboard) <= 58_000, "\(name): clipboard")
            #expect(draft.url == draft.urlPrefix + draft.encodedBody, "\(name): prefix and body make the address")
            #expect(draft.clipboard.hasPrefix("\n"), "\(name): starts with a line break")
        }
    }

    @Test func theEmbeddedHeadingTableIsTheSharedFile() throws {
        #expect(HeadingTable.json == (try CrashFixtureFiles.text("headings.json")))
        #expect(HeadingTable.parse(HeadingTable.json) != nil)
        #expect(HeadingTable.embedded.headings().count == 10)
    }

    /// Drives the real builders: the lines `BugDetails.text` and `CrashRender` write that look like headings are all in the table.
    @Test func everyHeadingTheDetailsBuildersWriteIsInTheTable() {
        let rendered = CrashRender.render(CrashRender.parse(CrashFixtures.payload(other: [("Octo", 0x1500)]))!, ownBinary: "Octo", table: nil)
        let launch = LaunchFacts(time: "2026-12-03T10:00:00", kind: "foreground", phase: "active", minutes: 3, footprintMb: 100, current: false)
        let input = BugDetailsInput(version: "1.14.0", build: "200", system: "iOS 26.2, iPhone17,1", upMinutes: 5,
                                    memoryNow: [DetailField("footprint", "100")], settings: [DetailField("theme", "dark")], launches: [launch],
                                    exits: [ExitCount(side: "front", kind: "normal", count: 2)], logLines: ["2026-12-03T10:00:00 start version=1.14.0"],
                                    crash: rendered.text, needles: ScrubNeedles(servers: [], users: [], packageName: "app.winters.octo"))
        let shaped = try? NSRegularExpression(pattern: "^[A-Z][A-Za-z ()]*(:| \\(newest last\\):)$")
        var seen = 0
        for line in BugDetails.text(input).components(separatedBy: "\n") {
            guard shaped?.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)) != nil else { continue }
            seen += 1
            #expect(HeadingTable.embedded.roleOf(line) != nil, "\(line) is not in the heading table")
        }
        #expect(seen >= 5)
    }

    @Test func aPhoneReportWithABigMemoryLogKeepsTheNewestLinesUnderTheCap() throws {
        let draft = IssueDraft.build(try caseInput("phone_big_memory_log"))
        let lines = draft.clipboard.components(separatedBy: "\n")
        let heading = try #require(lines.firstIndex(of: "Memory log (newest last):"))
        #expect(lines[heading + 1] == HeadingTable.embedded.cutOlder)
        #expect(Cuts.units(draft.clipboard) <= 58_000)
    }

    @Test func theLooksLikeLineGoesBetweenTheAddressAndTheBody() throws {
        let plain = IssueDraft.build(try caseInput("plain"))
        #expect(IssueDraft.looksLikeLine("31") == "This looks like #31 again.\n\n")
        let url = IssueDraft.looksLikeUrl(plain, number: "31", copyFailed: false)
        #expect(url.hasPrefix(plain.urlPrefix + UrlEncode.component(IssueDraft.looksLikeLine("31"))))
        #expect(url.hasSuffix(plain.encodedBody))
    }
}
