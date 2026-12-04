import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Testing
@testable import OctoKit

@Suite struct RedirectPolicyTests {
    private let response = HTTPURLResponse(url: URL(string: "http://a.test/x")!, statusCode: 302, httpVersion: nil, headerFields: ["Location": "http://a.test/y"])!
    private let next = URLRequest(url: URL(string: "http://a.test/y")!)
    private let scope = ServerScope(main: URL(string: "http://a.test")!, home: nil)

    @Test func refuseGivesNilAndFollowGivesTodaysHop() {
        let cookies = ServerCookies()
        #expect(redirectHop(policy: .refuse, response: response, newRequest: next, first: next.url, cookies: cookies, scope: scope, headers: { _ in [:] }) == nil)
        let followed = redirectHop(policy: .follow, response: response, newRequest: next, first: next.url, cookies: cookies, scope: scope, headers: { _ in [:] })
        let today = hop(response: response, newRequest: next, first: next.url, cookies: cookies, scope: scope, headers: { _ in [:] })
        #expect(followed != nil)
        #expect(followed == today)
    }

    @Test func theExchangeTakesAPolicyThatDefaultsToFollow() throws {
        let code = try SourceText.read("OctoKit/Server/ServerExchange.swift")
        #expect(code.contains("redirects: RedirectPolicy = .follow"))
        #expect(code.contains("redirectHop(policy: policy,"))
        #expect(code.contains("ExchangeHops(client: client, first: request.url, policy: policy)"))
    }
}

@Suite struct LaunchRecordCrashFieldsTests {
    @Test func aLaunchJsonFrom1140Decodes() throws {
        let old = """
        [{"time":"2026-12-01T10:00:00","kind":"foreground","phase":"active","minutes":4,"footprintMb":120,"current":false,"startedAtMs":1000,"lastAliveAtMs":241000}]
        """
        let decoded = try JSONDecoder().decode([StoredLaunch].self, from: Data(old.utf8))
        #expect(decoded.count == 1)
        #expect(decoded[0].pid == nil)
        #expect(decoded[0].line == nil)
        #expect(decoded[0].minutes == 4)
    }

    @Test func beginWritesThePidAndTheLaunchScreenLineIsKept() throws {
        let file = CrashFixtures.folder().appending(path: "launch.json")
        let record = LaunchRecord(file: file)
        record.begin(time: "t", kind: LaunchRecord.unknownKind, atMs: 1_000, pid: 4242)
        record.screenLine("notready")
        let read = try #require(LaunchRecord.read(file))
        #expect(read.last?.pid == 4242)
        #expect(read.last?.line == "notready")
        let again = LaunchRecord(file: file)
        again.begin(time: "t2", kind: LaunchRecord.unknownKind, atMs: 2_000)
        #expect(LaunchRecord.read(file)?.last?.pid == nil)
    }

    @Test func aLaunchWithNoPidWritesNoPidKey() throws {
        let file = CrashFixtures.folder().appending(path: "launch.json")
        LaunchRecord(file: file).begin(time: "t", kind: "foreground", atMs: 1)
        #expect(!String(decoding: try Data(contentsOf: file), as: UTF8.self).contains("pid"))
    }
}

@Suite struct CrashSettingsIndexTests {
    @Test func theCrashRowIsAlwaysSearchableAndTheSwitchOnlyWithAnOctoServer() {
        let away = SettingsIndex.searchable(updaterOn: true, octoServer: false).map(\.id)
        #expect(away.contains(SettingsIndex.crashReports.id))
        #expect(!away.contains(SettingsIndex.crashSend.id))
        let octo = SettingsIndex.searchable(updaterOn: true, octoServer: true).map(\.id)
        #expect(octo.contains(SettingsIndex.crashSend.id))
        #expect(octo.contains(SettingsIndex.crashReports.id))
    }

    @Test func theUpdaterRowsStillFilterAndTheEntriesAreInTheIndex() {
        let off = SettingsIndex.searchable(updaterOn: false, octoServer: true).map(\.id)
        #expect(!off.contains(SettingsIndex.checkUpdates.id))
        #expect(SettingsIndex.byId(CrashWords.rowSearchId) != nil)
        #expect(SettingsIndex.byId(CrashWords.switchSearchId) != nil)
        #expect(SettingsIndex.crashSend.title == "Send crash reports to your Octo server")
    }
}

@Suite struct ReleaseBinaryTests {
    @Test func theTableBuildNamesAnInboxLikeSymbolInAFixture() throws {
        let image = try #require(MachOImage.parse(CrashFixtures.machO(symbols: [("_inbox", 0x1_0000_1100, 0x0F)])))
        let table = try #require(OwnSymbols.build(image: image, demangle: { _ in "Octo.MetricKitInbox.didReceive(_: [__C.MXDiagnosticPayload]) -> ()" }))
        #expect(table.name(forOffset: 0x1104, isFrameZero: true)?.name == "MetricKitInbox.didReceive")
    }

    /// Gated by the release script: the Linux build of the table over the shipped binary names `MetricKitInbox.didReceive`.
    @Test(.enabled(if: ProcessInfo.processInfo.environment["OCTO_RELEASE_BINARY"] != nil))
    func theLinuxTableBuildNamesTheMetricKitInbox() throws {
        let path = try #require(ProcessInfo.processInfo.environment["OCTO_RELEASE_BINARY"])
        let image = try #require(MachOImage.parse(try Data(contentsOf: URL(fileURLWithPath: path), options: .alwaysMapped)))
        let demangle = try #require(SwiftDemangle.runtime())
        let table = try #require(OwnSymbols.build(image: image, demangle: demangle))
        #expect(table.entries.count > 10_000)
        let found = table.entries.contains { entry in
            table.name(forOffset: Int64(entry.address - image.textVmaddr), isFrameZero: true)?.name.contains("MetricKitInbox.didReceive") == true
        }
        #expect(found)
    }
}
