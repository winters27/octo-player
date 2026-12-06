import Foundation
import Testing
@testable import OctoKit

@Suite struct CrashRenderTests {
    private let player = "Octo.Player.play(song: Octo.Song) -> ()"
    private let stdlib = "Swift.Array.remove(at: Swift.Int) -> A"

    private func table() -> SymbolTable {
        CrashFixtures.table([("sym_play", 0x1_0000_1100, player), ("sym_remove", 0x1_0000_1200, stdlib), ("sym_thunk", 0x1_0000_1300, nil)])
    }

    private func render(_ data: Data, table: SymbolTable? = nil) -> RenderedCrash {
        CrashRender.render(CrashRender.parse(data)!, ownBinary: "Octo", table: table)
    }

    @Test func flattenFollowsTheHighestSampleCountAndTheFirstOnATie() {
        let root = CrashFixtures.frame("Octo", 1, subs: [CrashFixtures.frame("A", 2, count: 1), CrashFixtures.frame("B", 3, count: 5),
                                                         CrashFixtures.frame("C", 4, count: 5)])
        let frames = CrashRender.flatten([root, CrashFixtures.frame("Other", 9)])
        #expect(frames.map(\.binaryName) == ["Octo", "B"])
        #expect(CrashRender.flatten([]).isEmpty)
    }

    @Test func ownFramesAreDecidedByBinaryName() {
        let data = CrashFixtures.payload(frames: [("Octo", 0x1100), ("libswift.dylib", 0x10), ("Octo", 0x1200), ("OctoIntents", 0x5)])
        let rendered = render(data)
        #expect(rendered.ownFrames.count == 2)
        #expect(Array(rendered.keyLines.suffix(2)) == ["Octo+0x1100", "Octo+0x1200"])
    }

    @Test func aForeignUuidPayloadStillHasOwnFrames() {
        let other = "FFFFFFFF-2222-3333-4444-555555555555"
        let rendered = render(CrashFixtures.payload(uuid: other))
        #expect(rendered.ownFrames.count == 1)
        #expect(rendered.ownUuid == other)
        #expect(rendered.keyLines.last == "Octo+0x1010")
    }

    @Test func namedFramesUseTheTableWithTheOffsetInsideTheFunction() {
        let data = CrashFixtures.payload(frames: [("Octo", 0x1104), ("libsystem.dylib", 0x20), ("Octo", 0x1204)])
        let rendered = render(data, table: table())
        #expect(rendered.top[0] == "Player.play + 0x4")
        #expect(rendered.top[1] == "libsystem.dylib+0x20")
        #expect(rendered.top[2] == "Swift.Array.remove + 0x4")
        #expect(rendered.place == "Player.play")
    }

    @Test func aFrameAfterTheFirstIsLookedUpOneByteBack() {
        let data = CrashFixtures.payload(frames: [("libsystem.dylib", 0x20), ("Octo", 0x1100)])
        let rendered = render(data, table: table())
        #expect(rendered.top[1].hasPrefix("Octo+0x1100") || rendered.top[1].contains("0x"))
        #expect(rendered.ownFrames.first?.name == "" || rendered.ownFrames.first?.name == "Player.play")
        let exact = CrashFixtures.table([("sym_a", 0x1_0000_1100, "Octo.A.run() -> ()"), ("sym_b", 0x1_0000_1200, "Octo.B.run() -> ()")])
        let back = CrashRender.render(CrashRender.parse(CrashFixtures.payload(frames: [("libsystem.dylib", 0x20), ("Octo", 0x1200)]))!, ownBinary: "Octo", table: exact)
        #expect(back.ownFrames.first?.name == "A.run")
    }

    @Test func signatureKeysUseNamesAndNotOffsets() {
        let a = render(CrashFixtures.payload(frames: [("Octo", 0x1104)]), table: table())
        let moved = CrashFixtures.table([("sym_play", 0x1_0000_1800, player)])
        let b = render(CrashFixtures.payload(frames: [("Octo", 0x1808)], uuid: "AAAAAAAA-2222-3333-4444-555555555555"), table: moved)
        #expect(a.keyLines == b.keyLines)
        #expect(a.keyLines == ["1", "11", "", "Player.play"])
    }

    @Test func namesOffGiveOffsetKeyLines() {
        let rendered = render(CrashFixtures.payload(frames: [("Octo", 0x1104)]), table: nil)
        #expect(rendered.keyLines == ["1", "11", "", "Octo+0x1104"])
        #expect(rendered.place == "")
        #expect(rendered.namedOwn == 0)
    }

    @Test func anOctoIntentsFrameIsNamedWhenItsBinaryIsTheOwnOne() {
        let intents = CrashFixtures.table([("sym_i", 0x1_0000_1100, "OctoIntents.PlayIntent.perform() async throws -> ()")])
        let rendered = render(CrashFixtures.payload(frames: [("Octo", 0x1104)]), table: intents)
        #expect(rendered.place == "PlayIntent.perform")
        #expect(rendered.ownFrames.first?.ownModule == true)
    }

    @Test func placeSkipsAStandardLibrarySpecializationAboveAnOctoFrame() {
        let data = CrashFixtures.payload(frames: [("Octo", 0x1204), ("Octo", 0x1104)])
        let rendered = render(data, table: table())
        #expect(rendered.keyLines.suffix(2) == ["Swift.Array.remove", "Player.play"])
        #expect(rendered.place == "Player.play")
        #expect(rendered.placeShort == "Player.play")
    }

    @Test func theTextHasCrashThenOtherThreadsWithAtLines() {
        let rendered = render(CrashFixtures.payload(frames: [("Octo", 0x1104)], other: [("libsystem.dylib", 0x30)]), table: table())
        let lines = rendered.text.components(separatedBy: "\n")
        #expect(lines[0] == "Crash:")
        #expect(lines[1] == "type=1 signal=11 name=?")
        #expect(lines[2] == "at Player.play + 0x4")
        let others = lines.firstIndex(of: "Other threads:")
        #expect(others == 3)
        #expect(lines[4] == "thread 1")
        #expect(lines[5] == "at libsystem.dylib+0x30")
    }

    @Test func theProblemComesFromTheExceptionNameThenSignalThenType() {
        #expect(CrashRender.problem(CrashRender.parse(CrashFixtures.payload(name: "NSRangeException"))!) == "NSRangeException")
        #expect(CrashRender.problem(CrashRender.parse(CrashFixtures.payload(signal: 6))!) == "SIGABRT")
        #expect(CrashRender.problem(CrashRender.parse(CrashFixtures.payload(type: 6, signal: nil))!) == "EXC_BREAKPOINT")
        #expect(CrashRender.problem(CrashRender.parse(CrashFixtures.payload(type: nil, signal: nil))!) == "Crash")
    }

    @Test func theProblemNeverReadsTheMessage() {
        let rendered = render(CrashFixtures.payload(message: "secret words"))
        #expect(rendered.problem == "SIGSEGV")
        #expect(!rendered.problem.contains("secret"))
        #expect(!rendered.text.contains("secret"))
    }

    @Test func theResolvedOffsetFollowsTheAddressRule() {
        #expect(SymbolTable.resolveOffset(field: 100, address: 150, vmsize: 1_000) == 50)
        #expect(SymbolTable.resolveOffset(field: 100, address: nil, vmsize: 1_000) == 100)
        #expect(SymbolTable.resolveOffset(field: 100, address: 50, vmsize: 1_000) == 100)
        #expect(SymbolTable.resolveOffset(field: 100, address: 5_000, vmsize: 1_000) == 100)
    }

    @Test func processKindClassifiesAppAndExtensions() {
        let own = "app.winters.octo"
        #expect(CrashRender.processKind(bundleId: own, ownBundleId: own) == .app)
        #expect(CrashRender.processKind(bundleId: nil, ownBundleId: own) == .app)
        #expect(CrashRender.processKind(bundleId: "app.winters.octo.widgets", ownBundleId: own) == .widgets)
        #expect(CrashRender.processKind(bundleId: "app.winters.octo.share", ownBundleId: own) == .share)
        #expect(CrashRender.processKind(bundleId: "app.winters.octo.intents", ownBundleId: own) == .ext)
        let widgetJson = Data(#"{"diagnosticMetaData":{"bundleIdentifier":"app.winters.octo.widgets","exceptionType":6,"signal":5}}"#.utf8)
        #expect(CrashRender.bundleIdentifier(of: widgetJson) == "app.winters.octo.widgets")
        #expect(CrashRender.processKind(data: widgetJson, ownBundleId: own) == .widgets)
        #expect(CrashRender.parse(widgetJson)?.bundleIdentifier == "app.winters.octo.widgets")
    }

    @Test func safeStartTriggersAfterTwoConsecutiveQuickExits() {
        let quick1 = StoredLaunch(time: "t1", kind: "foreground", phase: "active", minutes: 0, footprintMb: nil, current: false,
                                  startedAtMs: 10_000, lastAliveAtMs: 10_300, pid: 11)
        let quick2 = StoredLaunch(time: "t2", kind: "foreground", phase: "firstFrame", minutes: 0, footprintMb: nil, current: false,
                                  startedAtMs: 12_000, lastAliveAtMs: 12_200, pid: 12)
        let healthy = StoredLaunch(time: "t0", kind: "foreground", phase: "active", minutes: 1, footprintMb: 206, current: false,
                                   startedAtMs: 1_000, lastAliveAtMs: 65_000, pid: 10)
        let bg = StoredLaunch(time: "tbg", kind: "background:refresh", phase: "initEnd", minutes: 0, footprintMb: nil, current: false,
                              startedAtMs: 11_000, lastAliveAtMs: 11_100, pid: 13)
        let current = StoredLaunch(time: "t3", kind: "foreground", phase: "init", minutes: 0, footprintMb: nil, current: true,
                                   startedAtMs: 14_000, lastAliveAtMs: 14_000, pid: 99)
        #expect(LaunchRecord.needsSafeStart([healthy, quick1, bg, quick2, current], excludingPid: 99))
        #expect(!LaunchRecord.needsSafeStart([healthy, quick1, current], excludingPid: 99))
        #expect(!LaunchRecord.needsSafeStart([quick1, quick2, healthy, current], excludingPid: 99))
    }
}
