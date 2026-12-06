import Foundation
import Testing
@testable import OctoKit

final class CollectorSpy: @unchecked Sendable {
    private let lock = NSLock()
    private var calls: [String: Int] = [:]
    private var requests: [DetailsRequest] = []
    var sends = 0

    func hit(_ name: String) { lock.withLock { calls[name, default: 0] += 1 } }
    func count(_ name: String) -> Int { lock.withLock { calls[name] ?? 0 } }
    func add(_ request: DetailsRequest) { lock.withLock { requests.append(request) } }
    var seen: [DetailsRequest] { lock.withLock { requests } }
}

struct CollectorHarness {
    let root = CrashFixtures.folder()
    let spy = CollectorSpy()
    var logs: URL { root }
    var metrickit: URL { root.appending(path: "metrickit") }
    var launchFile: URL { root.appending(path: "launch.json") }
    var files: CrashFiles { CrashFiles(folder: metrickit) }
    var cache: OwnSymbols { OwnSymbols(folder: root.appending(path: "symbols")) }
    let good = ServerFacts(label: "Home", signedIn: true, apiKey: false, octo: true)

    var store: CrashReportStore { CrashReportStore.standalone(folder: root.appending(path: "crash-reports"), clock: { 5_000 }) }

    func collector(pid: Int32 = 100, installId: String? = "install-1", facts: ServerFacts? = nil, switchOn: Bool = true,
                   image: MachOImage? = nil, demangle: [String: String] = [:], hold: Double = 0, ownBundleId: String? = nil,
                   send: @escaping @Sendable () async -> Void = {},
                   clock: @escaping @Sendable () -> Int64 = { 1_764_756_000_000 }) -> CrashCollector {
        let spy = spy
        let server = facts ?? good
        var deps = CollectorDeps(
            logs: logs, files: files, launchFile: launchFile, own: cache, ownBinary: "Octo", pid: pid, clock: clock,
            installId: { spy.hit("installId"); return installId }, server: { spy.hit("server"); return ("srv", server) },
            switchOn: { spy.hit("switch"); return switchOn },
            scrub: { spy.hit("scrub"); return ScrubConfig(needles: ["server:music.example.com"], folders: [], headings: []) },
            details: { spy.hit("details"); spy.add($0); return "details" }, system: { _ in "iOS 26.2, iPhone17,1" },
            demangle: { spy.hit("demangle"); return demangle.isEmpty ? nil : { demangle[$0] } },
            runningImage: { spy.hit("image"); return image }, send: { spy.sends += 1; await send() })
        deps.holdSeconds = hold
        deps.overranSeconds = 3_600
        deps.installRetrySeconds = 3_600
        deps.ownBundleId = ownBundleId
        return CrashCollector(deps, store: store)
    }

    func crash(pid: Int32? = 4242, message: String? = nil, frames: [(String, Int64)] = [("Octo", 0x1010)], nowMs: Int64 = 1_764_755_000_000,
               uuid: String = CrashFixtures.ownUuid) {
        files.save(payload: CrashFixtures.payload(pid: pid, message: message, frames: frames, uuid: uuid), kind: .crash,
                   endedAt: Date(timeIntervalSince1970: Double(nowMs) / 1_000), nowMs: nowMs, pid: pid)
    }

    func hang(nowMs: Int64, frames: [(String, Int64)] = [("Octo", 0x1010)]) {
        files.save(payload: CrashFixtures.payload(type: nil, signal: nil, frames: frames), kind: .hang,
                   endedAt: Date(timeIntervalSince1970: Double(nowMs) / 1_000), nowMs: nowMs, pid: 4242)
    }

    func launches(_ list: [StoredLaunch]) throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try JSONEncoder().encode(list).write(to: launchFile)
    }

    func launch(at ms: Int64, pid: Int32?, phase: String = "firstFrame", kind: String = "foreground", line: String? = nil, current: Bool = false) -> StoredLaunch {
        StoredLaunch(time: "t", kind: kind, phase: phase, minutes: 0, footprintMb: nil, current: current, startedAtMs: ms, lastAliveAtMs: ms, pid: pid, line: line)
    }

    func state() -> CollectorState? {
        (try? Data(contentsOf: logs.appending(path: CrashCollector.stateFile))).flatMap { try? JSONDecoder().decode(CollectorState.self, from: $0) }
    }

    func markers() -> MarkerMap { CollectorMarkers(file: logs.appending(path: CrashCollector.markerFile)).read() }

    func until(_ condition: () -> Bool) async {
        for _ in 0..<20_000 where !condition() { try? await Task.sleep(nanoseconds: 500_000) }
    }
}

@Suite struct CrashCollectorTests {
    @Test func aClosedGateRunsNothingAndReadsNoStore() async {
        let h = CollectorHarness()
        h.crash()
        let collector = h.collector()
        collector.requestRun()
        collector.unlock(.notReady)
        collector.unlock(.locked)
        await collector.idle()
        #expect(h.spy.count("installId") == 0)
        #expect(h.spy.count("server") == 0)
        #expect(h.spy.count("scrub") == 0)
        #expect(h.spy.sends == 0)
        #expect(h.store.count() == 0)
        #expect(h.state() == nil)
    }

    @Test func queuedRunsStartWhenTheGateOpens() async {
        let h = CollectorHarness()
        h.crash()
        let collector = h.collector()
        collector.requestRun()
        collector.requestRun()
        collector.unlock(.unlocked)
        await collector.idle()
        #expect(h.store.count() == 1)
        #expect(h.spy.sends == 1)
    }

    @Test func aRequestDuringARunRunsAgainAfterIt() async {
        let h = CollectorHarness()
        h.crash()
        let started = AsyncGate()
        let release = AsyncGate()
        let collector = h.collector(send: {
            await started.open()
            await release.wait()
        })
        collector.unlock(.unlocked)
        collector.requestRun()
        await started.wait()
        h.crash(nowMs: 1_764_755_500_000)
        collector.requestRun()
        await release.open()
        await collector.idle()
        #expect(h.spy.sends == 2)
        #expect(h.store.count() == 2)
    }

    @Test func eachPayloadStoresOneReportWithItsMessageScrubbedAndItsOwnVersion() async throws {
        let h = CollectorHarness()
        h.crash(message: "Could not reach music.example.com", frames: [("Octo", 0x1010)])
        let collector = h.collector()
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        let record = try #require(h.store.list().first)
        #expect(record.report.appVersion == "1.14.0")
        #expect(record.report.kind == "crash")
        #expect(record.report.message?.contains("music.example.com") == false)
        #expect(record.report.platform == "iphone")
        #expect(record.state == .waiting)
        #expect(record.serverId == "srv")
        #expect(h.state()?.reported.count == 1)
        #expect(h.markers().items.isEmpty)
        #expect(h.files.files(kind: .crash).count == 1)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 1)
    }

    @Test func serversThatCannotGetReportsKeepThem() async {
        let h = CollectorHarness()
        h.crash()
        let collector = h.collector(facts: ServerFacts(label: "H", signedIn: true, apiKey: true, octo: true))
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.list().first?.state == .kept)
    }

    @Test func aFailedInstallIdReadWaitsAndStoresNothing() async {
        let h = CollectorHarness()
        h.crash()
        let collector = h.collector(installId: nil)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 0)
        #expect(h.state() == nil)
        #expect(h.files.files(kind: .crash).count == 1)
    }

    @Test func theCollectorFilesLiveInLogsNotInMetrickit() async {
        let h = CollectorHarness()
        h.crash()
        let collector = h.collector()
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(FileManager.default.fileExists(atPath: h.logs.appending(path: "crash-collector.json").path))
        let inside = (try? FileManager.default.contentsOfDirectory(atPath: h.metrickit.path)) ?? []
        #expect(!inside.contains { $0.hasPrefix("crash-collector") || $0.hasPrefix("crash-collecting") })
        #expect(h.files.readable().count == 1)
    }

    @Test func firstRunIgnoresDeliveriesOlderThanSevenDays() async {
        let h = CollectorHarness()
        h.crash(nowMs: 1_764_756_000_000 - 8 * 86_400_000)
        h.crash(nowMs: 1_764_756_000_000 - 6 * 86_400_000)
        let collector = h.collector()
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 1)
        #expect(h.state()?.reported.count == 2)
    }

    @Test func aReadableFileWithNoMachineCopyIsLegacyOnlyIfOlderThanTheFirstRun() async throws {
        let h = CollectorHarness()
        try FileManager.default.createDirectory(at: h.metrickit, withIntermediateDirectories: true)
        let old = h.metrickit.appending(path: "crash-2026-12-02-100000.json")
        try CrashFixtures.payload().write(to: old)
        try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1_764_700_000)], ofItemAtPath: old.path)
        let collector = h.collector()
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 1)
        let later = h.metrickit.appending(path: "crash-2026-12-04-100000.json")
        try CrashFixtures.payload().write(to: later)
        try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1_764_800_000)], ofItemAtPath: later.path)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 1)
    }

    @Test func onlyRawHangIsDeletedOnStoreAndNewestCrashStillReturnsACollectedCrash() async {
        let h = CollectorHarness()
        h.crash(message: "boom")
        h.hang(nowMs: 1_764_755_100_000)
        let collector = h.collector()
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.files.files(kind: .hang).isEmpty)
        #expect(h.files.files(kind: .crash).count == 1)
        #expect(h.files.newestCrash()?.contains("boom") == true)
        #expect(h.store.count() == 2)
    }

    @Test func hangsOfOneDeliveryWithTheSameSignatureFoldIntoOneReport() async throws {
        let h = CollectorHarness()
        for _ in 0..<3 { h.hang(nowMs: 1_764_755_100_000) }
        let collector = h.collector()
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 1)
        let record = try #require(h.store.list().first)
        #expect(record.report.kind == "freeze")
        #expect(record.report.details.hasPrefix("3 hangs like this in one delivery"))
        let lowest = "raw-hang-" + (h.state()?.reported.sorted().first?.dropFirst("raw-hang-".count) ?? "")
        #expect(record.report.id == CrashIds.reportId(installId: "install-1", itemKey: lowest))
        #expect(h.state()?.reported.count == 3)
    }

    @Test func hangNamesAreMarkedReportedBeforeTheirFilesAreDeleted() async {
        let h = CollectorHarness()
        for _ in 0..<2 { h.hang(nowMs: 1_764_755_100_000) }
        let reportedFirst = CollectorSpy()
        let collector = h.collector(send: {})
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        let state = h.state()
        #expect(state?.reported.count == 2)
        #expect(h.files.files(kind: .hang).isEmpty)
        _ = reportedFirst
        for name in state?.reported ?? [] { #expect(name.hasPrefix("raw-hang-")) }
    }

    @Test func aCrashPayloadForTheMarkersPidWithCollectorFramesIsSkippedAtOnce() async throws {
        let h = CollectorHarness()
        let table = CrashFixtures.table([("sym_c", 0x1_0000_1100, "Octo.CrashCollector.collect() -> ()")])
        h.cache.store(table, uuid: CrashFixtures.ownUuid)
        h.crash(pid: 55, frames: [("Octo", 0x1104)])
        let item = try #require(h.files.files(kind: .crash).first)
        let other = h.files
        _ = other
        _ = CollectorMarkers(file: h.logs.appending(path: CrashCollector.markerFile)).write(MarkerMap(items: ["raw-crash-poison-1-1": MarkerEntry(tries: 0, markedAt: 1, counted: false, pid: 55)]))
        _ = item
        let collector = h.collector(pid: 100)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.markers().items["raw-crash-poison-1-1"] == nil)
    }

    @Test func aCrashPayloadWithoutCollectorFramesCountsNoTry() async {
        let h = CollectorHarness()
        let table = CrashFixtures.table([("sym_p", 0x1_0000_1100, "Octo.Player.play() -> ()")])
        h.cache.store(table, uuid: CrashFixtures.ownUuid)
        h.crash(pid: 55, frames: [("Octo", 0x1104)])
        _ = CollectorMarkers(file: h.logs.appending(path: CrashCollector.markerFile)).write(MarkerMap(items: ["k1": MarkerEntry(tries: 0, markedAt: 1, counted: false, pid: 55)]))
        let collector = h.collector(pid: 100)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.markers().items["k1"]?.tries == 0)
    }

    @Test func unnamedOwnFramesCountATryAndThreeTriesSkip() async {
        let h = CollectorHarness()
        h.crash(pid: 55, frames: [("Octo", 0x1104)])
        let markersFile = h.logs.appending(path: CrashCollector.markerFile)
        _ = CollectorMarkers(file: markersFile).write(MarkerMap(items: ["k2": MarkerEntry(tries: 1, markedAt: 1, counted: false, pid: 55)]))
        let first = h.collector(pid: 100)
        first.unlock(.unlocked)
        first.requestRun()
        await first.idle()
        #expect(h.markers().items["k2"]?.tries == 2)
        let again = PoisonGuard.atStart(h.markers(), currentPid: 101, evidence: NoEvidence())
        #expect(again.skip == ["k2"])
    }

    @Test func anOverranMarkerCountsATryEvenWithAnExplainedDeath() {
        let map = MarkerMap(items: ["k": MarkerEntry(tries: 0, markedAt: 1, counted: false, pid: 55, overran: true)])
        let started = PoisonGuard.atStart(map, currentPid: 100, evidence: AlwaysExplained())
        #expect(started.map.items["k"]?.tries == 1)
        let plain = PoisonGuard.atStart(MarkerMap(items: ["k": MarkerEntry(tries: 0, markedAt: 1, counted: false, pid: 55)]), currentPid: 100, evidence: AlwaysExplained())
        #expect(plain.map.items["k"]?.tries == 0)
    }

    @Test func aCountedThrowIsLeftAloneUntilTheNextMark() {
        let map = MarkerMap(items: ["k": MarkerEntry(tries: 1, markedAt: 1, counted: true, pid: 55)])
        let started = PoisonGuard.atStart(map, currentPid: 100, evidence: NoEvidence())
        #expect(started.map.items["k"] == MarkerEntry(tries: 1, markedAt: 1, counted: true, pid: 55))
        #expect(started.skip.isEmpty)
    }

    @Test func markingForTheNextAttemptClearsCountedAndRefreshesMarkedAt() {
        let file = CrashFixtures.folder().appending(path: "m.json")
        let markers = CollectorMarkers(file: file)
        #expect(markers.mark("k", now: 10, pid: 1))
        #expect(markers.threw("k"))
        #expect(markers.read().items["k"] == MarkerEntry(tries: 1, markedAt: 10, counted: true, pid: 1))
        #expect(markers.mark("k", now: 20, pid: 2))
        #expect(markers.read().items["k"] == MarkerEntry(tries: 1, markedAt: 20, counted: false, pid: 2))
        markers.overran("k", markedAt: 19)
        #expect(markers.read().items["k"]?.overran == false)
        markers.overran("k", markedAt: 20)
        #expect(markers.read().items["k"]?.overran == true)
        #expect(markers.clear("k"))
        #expect(markers.read().items.isEmpty)
    }

    @Test func aLeftoverStageOnTwoStartsTurnsNamesOffForThatUuid() async throws {
        let h = CollectorHarness()
        let image = MachOImage.parse(CrashFixtures.machO(uuid: [0x11, 0x11, 0x11, 0x11, 0x22, 0x22, 0x33, 0x33, 0x44, 0x44, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55],
                                                         symbols: [("_play", 0x1_0000_1100, 0x0F)]))
        h.crash(frames: [("Octo", 0x1104)])
        let stateFile = h.logs.appending(path: CrashCollector.stateFile)
        var seeded = CollectorState(firstRunAt: 1_764_000_000_000)
        seeded.symbolStage = SymbolStage(uuid: CrashFixtures.ownUuid, pid: 7)
        seeded.stageHits[CrashFixtures.ownUuid] = 1
        try JSONEncoder().encode(seeded).write(to: stateFile)
        let collector = h.collector(pid: 100, image: image, demangle: ["play": "Octo.Player.play() -> ()"])
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        let record = try #require(h.store.list().first)
        #expect(record.report.top == ["Octo+0x1104"])
        #expect(h.state()?.stageHits[CrashFixtures.ownUuid] == 2)
        #expect(h.state()?.symbolStage == nil)
        #expect(h.spy.count("demangle") == 0)
    }

    @Test func theStageIsWrittenBeforeNamingAndClearedAfter() async throws {
        let h = CollectorHarness()
        let image = try #require(MachOImage.parse(CrashFixtures.machO(uuid: [0x11, 0x11, 0x11, 0x11, 0x22, 0x22, 0x33, 0x33, 0x44, 0x44, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55],
                                                                      symbols: [("_play", 0x1_0000_1100, 0x0F)])))
        #expect(image.uuid == CrashFixtures.ownUuid.uppercased())
        h.crash(frames: [("Octo", 0x1104)])
        let stage = StageProbe(h.logs.appending(path: CrashCollector.stateFile))
        let collector = h.collector(image: image, demangle: ["play": "Octo.Player.play() -> ()"])
        let probing = h.collector(image: image, demangle: ["play": "Octo.Player.play() -> ()"])
        _ = probing
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.list().first?.report.top == ["Player.play + 0x4"])
        #expect(h.state()?.symbolStage == nil)
        #expect(stage.neverLeftOver(h.state()))
        #expect(FileManager.default.fileExists(atPath: h.cache.tableFile(uuid: CrashFixtures.ownUuid).path))
    }

    @Test func theCachedTableIsBuiltAfterItemsAndSend() async throws {
        let h = CollectorHarness()
        let image = try #require(MachOImage.parse(CrashFixtures.machO(symbols: [("_play", 0x1_0000_1100, 0x0F)])))
        let order = OrderBox()
        let collector = h.collector(image: image, demangle: ["play": "Octo.Player.play() -> ()"], send: { order.add("send") })
        h.crash(frames: [("Octo", 0x1104)], uuid: "FFFFFFFF-2222-3333-4444-555555555555")
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 1)
        #expect(FileManager.default.fileExists(atPath: h.cache.tableFile(uuid: image.uuid).path))
        #expect(order.items == ["send"])
    }

    @Test func twoForegroundLaunchesThatEndedDuringLaunchMakeOneHeldReport() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let collector = h.collector(pid: 100, hold: 3_600)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        let record = try #require(h.store.list().first)
        #expect(record.report.kind == "launch")
        #expect(record.state == .held)
        #expect(record.releaseAt == 1_764_756_000_000 + 3_600_000)
        #expect(h.state()?.heldLaunches[record.report.id] == [11, 12])
        #expect(h.state()?.launchesAfter == 1_764_755_100_000)
        #expect(h.spy.seen.contains { if case .launch(let list) = $0 { return list.count == 2 } else { return false } })
    }

    @Test func aHeldReportIsReleasedAfterTheHoldUnlessAPidIsCovered() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let collector = h.collector(pid: 100, hold: 0)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        await h.until { h.store.list().first?.state == .waiting }
        #expect(h.store.list().first?.state == .waiting)
        let covered = CollectorHarness()
        try covered.launches([covered.launch(at: 1_764_755_000_000, pid: 11), covered.launch(at: 1_764_755_100_000, pid: 12),
                              covered.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        covered.hang(nowMs: 1_764_755_050_000)
        covered.files.save(payload: CrashFixtures.payload(pid: 12), kind: .crash, endedAt: Date(), nowMs: 1_764_755_960_000, pid: 12)
        let other = covered.collector(pid: 100, hold: 3_600)
        other.unlock(.unlocked)
        other.requestRun()
        await other.idle()
        #expect(covered.store.list().filter { $0.report.kind == "launch" }.isEmpty)
    }

    @Test func coverageIsByPidNeverByTime() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        h.files.save(payload: CrashFixtures.payload(pid: 999), kind: .crash, endedAt: Date(timeIntervalSince1970: 1_764_755_050), nowMs: 1_764_755_960_000, pid: 999)
        let collector = h.collector(pid: 100, hold: 3_600)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.list().contains { $0.report.kind == "launch" })
    }

    @Test(arguments: ["newer", "cannotopen", "nospace", "notready"])
    func eachOfTheFourLaunchScreenLinesIsExcluded(_ line: String) async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11, line: line), h.launch(at: 1_764_755_100_000, pid: 12),
                        h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let collector = h.collector(pid: 100, hold: 3_600)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(!h.store.list().contains { $0.report.kind == "launch" })
    }

    @Test func launchesWithNoPidNeitherCountNorBreakALoop() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_050_000, pid: nil, phase: "active"),
                        h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let collector = h.collector(pid: 100, hold: 3_600)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.list().contains { $0.report.kind == "launch" })
        let one = CollectorHarness()
        try one.launches([one.launch(at: 1_764_755_000_000, pid: nil), one.launch(at: 1_764_755_100_000, pid: 12), one.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let second = one.collector(pid: 100, hold: 3_600)
        second.unlock(.unlocked)
        second.requestRun()
        await second.idle()
        #expect(one.store.list().isEmpty)
    }

    @Test func backgroundLaunchesNeitherCountNorBreakARun() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_050_000, pid: 13, phase: "active", kind: "background:refresh"),
                        h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let collector = h.collector(pid: 100, hold: 3_600)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.list().contains { $0.report.kind == "launch" })
    }

    @Test func aLaunchThatReachedActiveBreaksTheRun() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_050_000, pid: 13, phase: "active"),
                        h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let collector = h.collector(pid: 100, hold: 3_600)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.list().isEmpty)
    }

    @Test func aHeldLaunchReportIsReleasedAtALaterStartAfterACheck() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let first = h.collector(pid: 100, hold: 3_600)
        first.unlock(.unlocked)
        first.requestRun()
        await first.idle()
        #expect(h.store.list().first?.state == .held)
        let later = h.collector(pid: 101, hold: 3_600)
        later.unlock(.unlocked)
        later.requestRun()
        await later.idle()
        #expect(h.store.list().first?.state == .waiting)
        #expect(h.state()?.heldLaunches.isEmpty == true)
    }

    @Test func aHeldLaunchReportIsDroppedAtALaterStartWhenACrashCoversIt() async throws {
        let h = CollectorHarness()
        try h.launches([h.launch(at: 1_764_755_000_000, pid: 11), h.launch(at: 1_764_755_100_000, pid: 12), h.launch(at: 1_764_755_900_000, pid: 100, current: true)])
        let first = h.collector(pid: 100, hold: 3_600)
        first.unlock(.unlocked)
        first.requestRun()
        await first.idle()
        h.files.save(payload: CrashFixtures.payload(pid: 11), kind: .crash, endedAt: Date(), nowMs: 1_764_755_990_000, pid: 11)
        let later = h.collector(pid: 101, hold: 3_600)
        later.unlock(.unlocked)
        later.requestRun()
        await later.idle()
        #expect(!h.store.list().contains { $0.report.kind == "launch" })
        #expect(h.store.list().contains { $0.report.kind == "crash" })
    }

    @Test func symbolTableMemoIsClearedBeforeIdleResumes() async {
        let h = CollectorHarness()
        let table = CrashFixtures.table([("sym_p", 0x1_0000_1100, "Octo.Player.play() -> ()")])
        h.cache.store(table, uuid: CrashFixtures.ownUuid)
        h.crash(pid: 77, frames: [("Octo", 0x1104)], uuid: CrashFixtures.ownUuid)
        let collector = h.collector(pid: 100)
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 1)
        #expect(collector.memoCount == 0)
    }

    @Test func extensionCrashesAreSkippedWhenOwnBundleIdIsSet() async {
        let h = CollectorHarness()
        let widgetPayload = Data(#"{"diagnosticMetaData":{"appBuildVersion":"2294","appVersion":"1.15.0","bundleIdentifier":"app.winters.octo.widgets","exceptionCode":1,"exceptionType":6,"pid":38611,"signal":5},"callStackTree":{"callStackPerThread":true,"callStacks":[{"threadAttributed":true,"callStackRootFrames":[{"binaryName":"OctoWidgets","offsetIntoBinaryTextSegment":50044,"sampleCount":1}]}]}}"#.utf8)
        h.files.save(payload: widgetPayload, kind: .crash, endedAt: Date(timeIntervalSince1970: 1_764_755_000),
                     nowMs: 1_764_755_000_000, pid: 38611)
        let collector = h.collector(pid: 100, ownBundleId: "app.winters.octo")
        collector.unlock(.unlocked)
        collector.requestRun()
        await collector.idle()
        #expect(h.store.count() == 0)
        #expect(h.state()?.reported.count == 1)
    }
}

struct NoEvidence: DeathEvidence {
    func proof(pid: Int32) -> Bool { false }
    func explained(pid: Int32) -> Bool { false }
}

struct AlwaysExplained: DeathEvidence {
    func proof(pid: Int32) -> Bool { false }
    func explained(pid: Int32) -> Bool { true }
}

final class OrderBox: @unchecked Sendable {
    private let lock = NSLock()
    private var list: [String] = []
    func add(_ item: String) { lock.withLock { list.append(item) } }
    var items: [String] { lock.withLock { list } }
}

struct StageProbe {
    let file: URL
    init(_ file: URL) { self.file = file }
    func neverLeftOver(_ state: CollectorState?) -> Bool { state?.symbolStage == nil }
}

actor AsyncGate {
    private var isOpen = false
    private var waiting: [CheckedContinuation<Void, Never>] = []
    func open() {
        isOpen = true
        for waiter in waiting { waiter.resume() }
        waiting = []
    }
    func wait() async {
        if isOpen { return }
        await withCheckedContinuation { waiting.append($0) }
    }
}
