import Foundation
import Testing
@testable import OctoKit

@Suite struct HealthLinesTests {
    private let kinds: Set<String> = ["start", "memory", "launch", "phase", "memory_warning", "exits", "crash"]

    private func line(_ kind: String, _ input: BugDetailsFiles.LineInput) throws -> String? {
        let extra = try BugDetailsFiles.fields(input.extra)
        switch kind {
        case "start":
            return HealthLines.start(time: input.time, version: input.version, os: try BugDetailsFiles.need(input.os, "os"),
                                     osVersion: input.osVersion, model: input.model, extra: extra)
        case "memory":
            return HealthLines.memory(time: input.time, min: input.min, footprintMb: input.footprintMb, availableMb: input.availableMb,
                                      app: input.app, playing: input.playing, tapHops: input.tapHops, extra: extra)
        case "launch":
            return HealthLines.launch(time: input.time, kind: try BugDetailsFiles.need(input.kind, "kind"), previous: input.previous, extra: extra)
        case "phase":
            return HealthLines.phase(time: input.time, name: try BugDetailsFiles.need(input.name, "name"), ms: input.ms)
        case "memory_warning":
            return HealthLines.memoryWarning(time: input.time, beforeMb: input.beforeMb, afterMb: input.afterMb, extra: extra)
        case "exits":
            return HealthLines.exits(time: input.time, exits: input.exits ?? [])
        case "crash":
            return HealthLines.crash(time: input.time, extra: extra)
        default:
            throw BugDetailsFiles.Problem(description: "unknown line kind \(kind)")
        }
    }

    /// Red when any line form differs from Android's for a shared case, or a kind has no case.
    @Test func everySharedCaseGivesItsLine() throws {
        var seen: Set<String> = []
        var failures: [String] = []
        for block in try BugDetailsFiles.blocks("log-lines.txt") {
            #expect(block.count == 4, "a case is four lines: \(block)")
            guard block.count == 4 else { continue }
            let name = try BugDetailsFiles.value(block[0], "case")
            let kind = try BugDetailsFiles.value(block[1], "line")
            seen.insert(kind)
            let input = try JSONDecoder().decode(BugDetailsFiles.LineInput.self, from: Data(try BugDetailsFiles.value(block[2], "in").utf8))
            let out = try BugDetailsFiles.value(block[3], "out")
            let expected: String? = out == "(none)" ? nil : out
            let actual = try line(kind, input)
            if actual != expected { failures.append("\(name)\n  want: \(expected ?? "(none)")\n  got:  \(actual ?? "(none)")") }
        }
        #expect(failures.isEmpty, "\(failures.joined(separator: "\n"))")
        #expect(seen == kinds)
    }

    /// Red when the report's Memory now differs from the memory line from footprint on.
    @Test func memoryFieldsAreTheLineFromFootprintOn() {
        let extra = [DetailField("rss", "402"), DetailField("fds", nil)]
        let line = HealthLines.memory(time: "2026-11-27T10:09:19", min: 5, footprintMb: 310, availableMb: nil, app: "front", playing: true,
                                      tapHops: 412, extra: extra)
        let fields = HealthLines.memoryFields(footprintMb: 310, availableMb: nil, app: "front", playing: true, tapHops: 412, extra: extra)
            .map { "\($0.name)=\($0.value ?? "")" }.joined(separator: " ")
        #expect(line == "2026-11-27T10:09:19 min=5 \(fields)")
        #expect(fields == "footprint=310 available=? app=front playing=yes tap=412 rss=402 fds=?")
    }

    /// Red when an iPhone kind or field is out of order, lets free text in or uses a wrong unit.
    @Test func theIPhonesOwnKindsAndFieldsHaveTheirForms() {
        let t = "2026-11-27T10:04:19"
        #expect(HealthLines.catalogOpen(time: t, result: .ok, ms: 12, code: 0, walKB: nil, tries: 1)
            == "\(t) catalog_open result=ok ms=12 code=0 wal=? tries=1")
        #expect(HealthLines.catalogOpen(time: t, result: .unavailable, ms: 3, code: 14, walKB: 412, tries: 3)
            == "\(t) catalog_open result=unavailable ms=3 code=14 wal=412 tries=3")
        #expect(HealthLines.catalogOpen(time: t, result: .empty, ms: 5, code: 0, walKB: 0, tries: 2)
            == "\(t) catalog_open result=empty ms=5 code=0 wal=0 tries=2")
        #expect(HealthLines.catalogSetAside(time: t, kb: 2_048) == "\(t) catalog_set_aside kb=2048")
        #expect(HealthLines.unlock(time: t, answer: .unlocked) == "\(t) unlock answer=yes")
        #expect(HealthLines.unlock(time: t, answer: .locked) == "\(t) unlock answer=no")
        #expect(HealthLines.unlock(time: t, answer: .notReady) == "\(t) unlock answer=notready")
        #expect(HealthLines.copyStart(time: t, origin: "signIn", app: "front") == "\(t) copy_start origin=signIn app=front")
        #expect(HealthLines.copyStart(time: t, origin: "auto", app: "back") == "\(t) copy_start origin=auto app=back")
        #expect(HealthLines.copyStart(time: t, origin: "music.example.com", app: "Den Server") == "\(t) copy_start origin=? app=?")
        #expect(HealthLines.copyStart(time: t, origin: "switched", app: nil) == "\(t) copy_start origin=switched app=?")
        #expect(HealthLines.copyEnd(time: t, peakMb: 388) == "\(t) copy_end peak=388")
        #expect(HealthLines.copyEnd(time: t, peakMb: nil) == "\(t) copy_end peak=?")
        #expect(HealthLines.hang(time: t, ms: 2_500) == "\(t) hang ms=2500")
        #expect(HealthLines.diskWrites(time: t, mb: 1_024) == "\(t) disk_writes mb=1024")
        let extra = HealthLines.iphoneMemoryFields(statements: 42, missedColumns: 0, artworkBytes: 13 * 1_048_576 + 5, coverBytes: nil,
                                                   pendingBytes: 65_536)
        #expect(HealthLines.memory(time: t, min: 5, footprintMb: 310, availableMb: 1_840, app: "front", playing: true, tapHops: 1_442, extra: extra)
            == "\(t) min=5 footprint=310 available=1840 app=front playing=yes tap=1442 stmts=42 missed=0 artwork=13 covers=? pending=64")
        let ran = LaunchFacts(time: "2026-11-27T08:10:12", kind: "foreground", phase: "active", minutes: 52, footprintMb: 310, current: false)
        #expect(HealthLines.launch(time: t, kind: "foreground", previous: ran, extra: HealthLines.launchExtra(protected: .notReady))
            == "\(t) launch kind=foreground previous=ran_52_min_last_footprint_310_MB protected=notready")
        #expect(HealthLines.launch(time: t, kind: "background:refresh", previous: ran, extra: HealthLines.launchExtra(protected: .unlocked))
            == "\(t) launch kind=background:refresh previous=ran_52_min_last_footprint_310_MB protected=yes")
        #expect(HealthLines.launch(time: t, kind: "background:unknown", previous: nil, extra: HealthLines.launchExtra(protected: nil))
            == "\(t) launch kind=background:unknown previous=none protected=?")
        #expect(HealthLines.crash(time: t, extra: HealthLines.crashExtra(type: 1, code: nil, signal: 9)) == "\(t) crash type=1 code=? signal=9")
        #expect(HealthLines.crash(time: t, extra: HealthLines.crashExtra(type: 6, code: 1, signal: 5, process: .app))
            == "\(t) crash type=6 code=1 signal=5")
        #expect(HealthLines.crash(time: t, extra: HealthLines.crashExtra(type: 6, code: 1, signal: 5, process: .widgets))
            == "\(t) crash type=6 code=1 signal=5 process=widgets")
        #expect(HealthLines.hang(time: t, ms: 4_000, process: .widgets) == "\(t) hang ms=4000 process=widgets")
    }

    /// Red when an iPhone line looks like a token, path or address to the scrub.
    @Test func theIPhonesLinesPassTheScrubUnchanged() {
        let t = "2026-11-27T10:04:19"
        let ran = LaunchFacts(time: "2026-11-27T08:10:12", kind: "background:refresh", phase: "initEnd", minutes: 1_030, footprintMb: 388,
                              current: false)
        let lines = [
            HealthLines.catalogOpen(time: t, result: .unavailable, ms: 3, code: 14, walKB: 412, tries: 3),
            HealthLines.launch(time: t, kind: "background:downloads", previous: ran, extra: HealthLines.launchExtra(protected: .notReady)),
            HealthLines.memory(time: t, min: 9_999, footprintMb: 1_234, availableMb: 5_678, app: "back", playing: false, tapHops: 210_000,
                               extra: HealthLines.iphoneMemoryFields(statements: 512, missedColumns: 3, artworkBytes: 40 << 20,
                                                                     coverBytes: 24 << 20, pendingBytes: 1 << 20)),
            HealthLines.copyStart(time: t, origin: "signIn", app: "front"),
        ]
        let needles = ScrubNeedles(servers: ["music.example.com", "Den Server"], users: ["brandon_w"], packageName: "app.winters.octo")
        for line in lines { #expect(DetailsScrub.line(line, needles: needles) == line, "\(line)") }
    }
}
