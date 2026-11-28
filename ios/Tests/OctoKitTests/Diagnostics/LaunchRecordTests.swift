import Foundation
import Testing
@testable import OctoKit

@Suite struct LaunchRecordTests {
    private func folder() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("launches-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    private func facts(_ kind: String, _ phase: String, minutes: Int64, footprintMb: Int64?, current: Bool = false) -> LaunchFacts {
        LaunchFacts(time: "2026-11-27T10:04:19", kind: kind, phase: phase, minutes: minutes, footprintMb: footprintMb, current: current)
    }

    private func events(_ list: [(LaunchEvent, Double)]) -> [TimedLaunchEvent] {
        list.map { TimedLaunchEvent($0.0, atMs: Int64(($0.1 * 1_000).rounded())) }
    }

    /// Red when a background launch is called "during launch", or a missing footprint is printed as
    /// a number.
    @Test func theVerdictsFollowTheSharedRule() {
        #expect(BugDetails.verdict(facts("foreground", "player", minutes: 0, footprintMb: 140)) == "during launch at player")
        #expect(BugDetails.verdict(facts("foreground", "active", minutes: 52, footprintMb: 310)) == "ran 52 min, last footprint 310 MB")
        #expect(BugDetails.verdict(facts("foreground", "active", minutes: 52, footprintMb: nil)) == "ran 52 min, last footprint unknown")
        #expect(BugDetails.verdict(facts("foreground", "init", minutes: 0, footprintMb: nil, current: true)) == "active")
        #expect(BugDetails.verdict(facts("background:refresh", "init", minutes: 3, footprintMb: 96)) == "ran 3 min, last footprint 96 MB")
        #expect(BugDetails.verdict(facts("foreground", "firstFrame", minutes: 7, footprintMb: 205)) == "ran 7 min, last footprint 205 MB")
    }

    /// Red when the record keeps other than the newest ten, oldest first, with only the last current.
    @Test func twelveLaunchesKeepTheNewestTenOldestFirst() throws {
        let dir = try folder()
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("launch.json")
        for n in 0..<12 { LaunchRecord(file: file).begin(time: "t\(n)", kind: "foreground", atMs: Int64(n) * 1_000) }
        let stored = try #require(LaunchRecord.read(file))
        #expect(stored.map(\.time) == (2..<12).map { "t\($0)" })
        #expect(stored.map(\.current) == Array(repeating: false, count: 9) + [true])
    }

    /// Red when what is written as a launch goes on reads back otherwise, or the next process reads
    /// another launch before it.
    @Test func aLaunchIsWrittenAsItGoesAndReadBackTheSame() throws {
        let dir = try folder()
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("logs/launch.json")
        let record = LaunchRecord(file: file)
        #expect(record.begin(time: "2026-11-27T10:04:19", kind: LaunchRecord.unknownKind, atMs: 1_000) == nil)
        #expect(LaunchRecord.read(file)?.first?.startedAtMs == 1_000)
        record.started(time: "2026-11-27T10:14:19", atMs: 601_000)
        record.settled(kind: "foreground")
        record.phase(.player, atMs: 601_500)
        record.phase(.data, atMs: 601_600)
        record.alive(footprintMb: 310, atMs: 601_000 + 52 * 60_000 + 30_000)
        record.alive(footprintMb: nil, atMs: 601_000 + 52 * 60_000 + 40_000)
        let expected = StoredLaunch(time: "2026-11-27T10:14:19", kind: "foreground", phase: "player", minutes: 52, footprintMb: 310,
                                    current: true, startedAtMs: 601_000, lastAliveAtMs: 601_000 + 52 * 60_000 + 40_000)
        #expect(LaunchRecord.read(file) == [expected])
        #expect(record.facts() == [expected.facts])
        let next = LaunchRecord(file: file)
        let previous = try #require(next.begin(time: "2026-11-27T12:00:00", kind: LaunchRecord.unknownKind, atMs: 9_000_000))
        #expect(previous == LaunchFacts(time: "2026-11-27T10:14:19", kind: "foreground", phase: "player", minutes: 52, footprintMb: 310,
                                        current: false))
        #expect(BugDetails.verdict(previous) == "during launch at player")
        #expect(LaunchRecord.read(file)?.map(\.current) == [false, true])
    }

    /// Red when an empty or damaged file reads as a record, or blocks the next launch's.
    @Test func anEmptyOrUnreadableFileIsNoRecord() throws {
        let dir = try folder()
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("launch.json")
        #expect(LaunchRecord.read(file) == nil)
        try Data().write(to: file)
        #expect(LaunchRecord.read(file) == nil)
        try Data("not json".utf8).write(to: file)
        #expect(LaunchRecord.read(file) == nil)
        #expect(LaunchRecord(file: file).begin(time: "t", kind: "foreground", atMs: 5) == nil)
        #expect(LaunchRecord.read(file)?.count == 1)
    }

    /// Red when a launch this process did not begin is changed.
    @Test func nothingIsWrittenForALaunchNotBegunHere() throws {
        let dir = try folder()
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("launch.json")
        LaunchRecord(file: file).begin(time: "t0", kind: "foreground", atMs: 0)
        let other = LaunchRecord(file: file)
        other.settled(kind: "background:siri")
        other.phase(.active, atMs: 50)
        #expect(LaunchRecord.read(file)?.last?.kind == "foreground")
        #expect(LaunchRecord.read(file)?.last?.phase == "init")
    }

    /// Red when the kind is anything but the first event within 10 s of the window's start, which is
    /// the first event, never the launch code's own start (a prewarm).
    @Test func theKindIsTheFirstEventWithinTenSecondsOfTheWindowsStart() {
        #expect(LaunchRecord.kind(events: events([(.scene, 600), (.foreground, 600.3)])) == LaunchWindow(startMs: 600_000, kind: "foreground"))
        #expect(LaunchRecord.phaseMs(reachedAtMs: 200, windowStartMs: 600_000) == 0)
        #expect(LaunchRecord.phaseMs(reachedAtMs: 300, windowStartMs: 600_000) == 0)
        #expect(LaunchRecord.phaseMs(reachedAtMs: 600_500, windowStartMs: 600_000) == 500)
        #expect(LaunchRecord.kind(events: events([(.scene, 0.1), (.foreground, 0.4)])).kind == "foreground")
        #expect(LaunchRecord.kind(events: events([(.refresh, 2)])) == LaunchWindow(startMs: 2_000, kind: "background:refresh"))
        #expect(LaunchRecord.kind(events: events([(.scene, 0), (.refresh, 2), (.foreground, 3)])).kind == "background:refresh")
        #expect(LaunchRecord.kind(events: events([(.scene, 0), (.carplay, 9.9)])).kind == "background:carplay")
        #expect(LaunchRecord.kind(events: events([(.scene, 0), (.siri, 10.1)])).kind == "background:unknown")
        #expect(LaunchRecord.kind(events: events([(.intent, 1)])).kind == "background:intent")
        #expect(LaunchRecord.kind(events: events([(.downloads, 4)])).kind == "background:downloads")
        #expect(LaunchRecord.kind(events: events([(.remote, 300)])) == LaunchWindow(startMs: 300_000, kind: "background:remote"))
        #expect(LaunchRecord.kind(events: events([(.scene, 0), (.foreground, 12)])).kind == "background:unknown")
        #expect(LaunchRecord.kind(events: []) == LaunchWindow(startMs: nil, kind: "background:unknown"))
    }

    /// Red when, live, the kind settles before its event or as unknown before 10 s have passed.
    @Test func aLiveWindowSettlesOnItsEventOrOnceTenSecondsPass() {
        let scene = events([(.scene, 0)])
        #expect(LaunchRecord.kind(events: [], nowMs: 5_000) == LaunchWindow(startMs: nil, kind: nil))
        #expect(LaunchRecord.kind(events: scene, nowMs: 9_999).kind == nil)
        #expect(LaunchRecord.kind(events: scene, nowMs: 10_000).kind == nil)
        #expect(LaunchRecord.kind(events: scene, nowMs: 10_001).kind == "background:unknown")
        #expect(LaunchRecord.kind(events: events([(.scene, 0), (.foreground, 0.3)]), nowMs: 300).kind == "foreground")
        #expect(LaunchRecord.kind(events: events([(.scene, 0), (.downloads, 10)]), nowMs: 10_000).kind == "background:downloads")
    }

    /// Red when an event's side or a phase's order changes.
    @Test func everyEventButSceneAndForegroundIsABackgroundStart() {
        #expect(LaunchEvent.allCases.filter(\.isBackground) == [.refresh, .downloads, .remote, .siri, .intent, .carplay])
        #expect(LaunchPhase.allCases.map(\.rawValue) == ["init", "opened", "data", "player", "stores", "initEnd", "firstFrame", "active"])
    }
}
