import Foundation
import Testing
@testable import OctoKit

struct PlaybackReportsTests {
    private struct FixtureFile: Decodable {
        let version: Int
        let cases: [FixtureCase]
    }

    private struct FixtureCase: Decodable {
        let name: String
        let steps: [FixtureStep]
    }

    private struct FixtureStep: Decodable {
        let event: String
        let nowMs: Int64?
        let id: String?
        let token: String?
        let positionMs: Int64?
        let soundPlaying: Bool?
        let rate: Double?
        let previousPositionMs: Int64?
        let mayStopBeats: Bool?
        let listening: Bool?
        let expect: [ExpectedReport]?
        let nextBeatAtMs: Int64?
    }

    private struct ExpectedReport: Decodable {
        let mediaId: String
        let octoPlay: String
        let state: String
        let positionMs: Int64
        let rate: Double
        let mayStopBeats: Bool
        let isBeat: Bool?

        func toReport() -> PlaybackReport {
            PlaybackReport(
                mediaId: mediaId,
                octoPlay: octoPlay,
                state: state,
                positionMs: positionMs,
                rate: rate,
                mayStopBeats: mayStopBeats,
                isBeat: isBeat ?? false
            )
        }
    }

    private func loadFixture() throws -> FixtureFile {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        for _ in 0..<8 {
            let candidate = dir.appendingPathComponent("fixtures/playback-reports.json")
            if FileManager.default.fileExists(atPath: candidate.path) {
                let data = try Data(contentsOf: candidate)
                return try JSONDecoder().decode(FixtureFile.self, from: data)
            }
            dir = dir.deletingLastPathComponent()
        }
        throw NSError(domain: "PlaybackReportsTests", code: 1, userInfo: [NSLocalizedDescriptionKey: "fixtures/playback-reports.json not found"])
    }

    @Test("shared fixture vectors match every step and beat deadline")
    func sharedFixtureVectors() throws {
        let fixture = try loadFixture()
        #expect(fixture.version == 1)
        #expect(!fixture.cases.isEmpty)
        for testCase in fixture.cases {
            var machine = PlaybackReports()
            for (index, step) in testCase.steps.enumerated() {
                let actual: [PlaybackReport]
                switch step.event {
                case "track":
                    actual = machine.track(
                        nowMs: step.nowMs ?? 0,
                        id: step.id!,
                        token: step.token!,
                        positionMs: step.positionMs ?? 0,
                        soundPlaying: step.soundPlaying ?? false,
                        rate: step.rate ?? 1.0,
                        previousPositionMs: step.previousPositionMs
                    )
                case "restart":
                    actual = machine.restart(
                        nowMs: step.nowMs ?? 0,
                        id: step.id!,
                        newToken: step.token!,
                        positionMs: step.positionMs ?? 0,
                        rate: step.rate ?? 1.0
                    )
                case "sound":
                    actual = machine.sound(nowMs: step.nowMs ?? 0, positionMs: step.positionMs ?? 0, rate: step.rate ?? 1.0)
                case "pause":
                    actual = machine.pause(nowMs: step.nowMs ?? 0, positionMs: step.positionMs ?? 0, rate: step.rate ?? 1.0)
                case "seek":
                    actual = machine.seek(nowMs: step.nowMs ?? 0, positionMs: step.positionMs ?? 0, rate: step.rate ?? 1.0)
                case "rate":
                    actual = machine.rate(nowMs: step.nowMs ?? 0, positionMs: step.positionMs ?? 0, rate: step.rate ?? 1.0)
                case "tick":
                    actual = machine.tick(nowMs: step.nowMs ?? 0, positionMs: step.positionMs ?? 0, rate: step.rate ?? 1.0)
                case "stop":
                    actual = machine.stop(nowMs: step.nowMs ?? 0, positionMs: step.positionMs ?? 0, rate: step.rate ?? 1.0)
                case "answer":
                    machine.answer(
                        id: step.id!,
                        token: step.token!,
                        mayStopBeats: step.mayStopBeats ?? false,
                        listening: step.listening ?? false
                    )
                    actual = []
                default:
                    Issue.record("Unknown event \(step.event)")
                    return
                }
                let expected = (step.expect ?? []).map { $0.toReport() }
                #expect(actual == expected, "case=\(testCase.name) step=\(index) (\(step.event))")
                #expect(machine.nextBeatAtMs() == step.nextBeatAtMs, "case=\(testCase.name) step=\(index) nextBeatAtMs")
            }
        }
    }

    @Test("markStreamURL attaches octoBeats=1 only when played, non-scout, and supported")
    func streamUrlMarking() {
        let base = URL(string: "https://music.example/rest/stream?id=ext-1&f=json")!
        let played = markStreamURL(base, play: "L1-q:1.0", purpose: nil, reportsPlayback: true)
        let playedItems = URLComponents(url: played, resolvingAgainstBaseURL: false)?.queryItems ?? []
        #expect(playedItems.first(where: { $0.name == PLAY_TOKEN_PARAM })?.value == "L1-q:1.0")
        #expect(playedItems.first(where: { $0.name == OCTO_BEATS_PARAM })?.value == "1")

        let scout = markStreamURL(base, play: "L1-q:1.0", purpose: StreamPlays.scoutPurpose, reportsPlayback: true)
        let scoutItems = URLComponents(url: scout, resolvingAgainstBaseURL: false)?.queryItems ?? []
        #expect(scoutItems.first(where: { $0.name == PLAY_TOKEN_PARAM })?.value == "L1-q:1.0")
        #expect(scoutItems.first(where: { $0.name == OCTO_BEATS_PARAM }) == nil)

        let unsupported = markStreamURL(base, play: "L1-q:1.0", purpose: nil, reportsPlayback: false)
        let unsupportedItems = URLComponents(url: unsupported, resolvingAgainstBaseURL: false)?.queryItems ?? []
        #expect(unsupportedItems.first(where: { $0.name == PLAY_TOKEN_PARAM })?.value == "L1-q:1.0")
        #expect(unsupportedItems.first(where: { $0.name == OCTO_BEATS_PARAM }) == nil)

        let prefetch = markStreamURL(base, play: nil, purpose: nil, reportsPlayback: true)
        let prefetchItems = URLComponents(url: prefetch, resolvingAgainstBaseURL: false)?.queryItems ?? []
        #expect(prefetchItems.first(where: { $0.name == PLAY_TOKEN_PARAM }) == nil)
        #expect(prefetchItems.first(where: { $0.name == OCTO_BEATS_PARAM }) == nil)
    }

    @Test("playbackReportIdentity matches stream token across restarts and rejects foreign, local, and radio")
    func reportIdentityExtraction() {
        let ref0 = StreamRef(sourceId: "srv-1", serverId: "ext-42", mimeType: "audio/flac", bitrate: 1000)
        let item0 = QueueItem(trackId: "find:ext-42", uri: streamUri(ref0), title: "Song", entryId: "q:7")
        let id0 = playbackReportIdentity(of: item0, sourceId: "srv-1", launch: "run")
        #expect(id0 == ActivePlay(id: "ext-42", token: streamPlayToken(entryId: "q:7", restarts: 0, launch: "run")))

        let item1 = QueueItem(trackId: "find:ext-42", uri: streamUri(ref0.restarted()), title: "Song", entryId: "q:7")
        let id1 = playbackReportIdentity(of: item1, sourceId: "srv-1", launch: "run")
        #expect(id1 == ActivePlay(id: "ext-42", token: streamPlayToken(entryId: "q:7", restarts: 1, launch: "run")))
        #expect(PlaybackReports.isRestartToken(previous: id0!.token, next: id1!.token))

        // Foreign server, local file, and live radio are rejected.
        #expect(playbackReportIdentity(of: item0, sourceId: "srv-other", launch: "run") == nil)
        let local = QueueItem(trackId: "file:1", uri: "file:///var/mobile/song.flac", title: "Local", entryId: "q:8")
        #expect(playbackReportIdentity(of: local, sourceId: "srv-1", launch: "run") == nil)
        let radio = QueueItem(trackId: radioId("https://fm.example/live", "FM"), uri: "https://fm.example/live", title: "FM", entryId: "q:9")
        #expect(playbackReportIdentity(of: radio, sourceId: "srv-1", launch: "run") == nil)
    }

    @Test("rate formatting and wire constants match server contract")
    func rateFormattingAndConstants() {
        #expect(OCTO_PLAYBACK_REPORT == "octoPlaybackReport")
        #expect(OCTO_BEATS_PARAM == "octoBeats")
        #expect(formatPlaybackRate(1.0) == "1")
        #expect(formatPlaybackRate(1.25) == "1.25")
        #expect(formatPlaybackRate(0.75) == "0.75")
        #expect(formatPlaybackRate(2.0) == "2")
        #expect(formatPlaybackRate(.nan) == "1")
    }

    @Test("serial sender clears waiting beat on state change, caps FIFO at 16, drops stale, and survives errors")
    func serialSenderRules() async {
        final class Box: @unchecked Sendable {
            let lock = NSLock()
            var clock: Int64 = 0
            var sent: [(String, PlaybackReport)] = []
            var answers: [(String, Bool)] = []
            var gate: CheckedContinuation<Bool?, Never>?
            var done: CheckedContinuation<Void, Never>?
            var expectedCount = 0

            func now() -> Int64 { lock.withLock { clock } }
            func setClock(_ v: Int64) { lock.withLock { clock = v } }
            func record(_ client: String, _ report: PlaybackReport) -> Int {
                lock.withLock {
                    sent.append((client, report))
                    return sent.count
                }
            }
            func recordAnswer(_ token: String, _ listening: Bool) {
                lock.withLock {
                    answers.append((token, listening))
                }
            }
            func checkDone() {
                let cont: CheckedContinuation<Void, Never>? = lock.withLock {
                    if sent.count >= expectedCount, let c = done {
                        done = nil
                        return c
                    }
                    return nil
                }
                cont?.resume()
            }
        }

        // Part 1: state change clears waiting beat while first request is in flight.
        let box1 = Box()
        box1.expectedCount = 2
        let sender1 = PlaybackReportSender<String>(
            nowMs: { box1.now() },
            send: { client, report in
                let count = box1.record(client, report)
                if count == 1 {
                    return await withCheckedContinuation { cont in
                        box1.lock.withLock { box1.gate = cont }
                    }
                }
                box1.checkDone()
                return true
            },
            onAnswer: { report, listening in
                box1.recordAnswer(report.octoPlay, listening)
            }
        )
        let r0 = PlaybackReport(mediaId: "s1", octoPlay: "e1.0", state: "playing", positionMs: 0, rate: 1.0, mayStopBeats: true)
        let beat = PlaybackReport(mediaId: "s1", octoPlay: "e1.0", state: "playing", positionMs: 10_000, rate: 1.0, mayStopBeats: true, isBeat: true)
        let pause = PlaybackReport(mediaId: "s1", octoPlay: "e1.0", state: "paused", positionMs: 12_000, rate: 1.0, mayStopBeats: true)
        sender1.enqueue(client: "srv-A", report: r0)
        // Wait briefly until first request is parked on gate.
        while box1.lock.withLock({ box1.gate == nil }) {
            try? await Task.sleep(for: .milliseconds(5))
        }
        sender1.enqueue(client: "srv-A", report: beat)
        sender1.enqueue(client: "srv-A", report: pause)
        await withCheckedContinuation { cont in
            let release: CheckedContinuation<Bool?, Never>? = box1.lock.withLock {
                box1.done = cont
                let g = box1.gate
                box1.gate = nil
                return g
            }
            release?.resume(returning: true)
        }
        let sent1 = box1.lock.withLock { box1.sent }
        #expect(sent1.count == 2)
        #expect(sent1[0].1 == r0)
        #expect(sent1[1].1 == pause)

        // Part 2: FIFO cap 16 + client capture + error survival + beat after FIFO.
        struct Boom: Error {}
        let box2 = Box()
        box2.expectedCount = 18
        let sender2 = PlaybackReportSender<String>(
            nowMs: { box2.now() },
            send: { client, report in
                let count = box2.record(client, report)
                if count == 1 {
                    return await withCheckedContinuation { cont in
                        box2.lock.withLock { box2.gate = cont }
                    }
                }
                defer { box2.checkDone() }
                if count == 2 { throw Boom() }
                if count == 3 { return nil }
                return false
            },
            onAnswer: { report, listening in
                box2.recordAnswer(report.octoPlay, listening)
            }
        )
        sender2.enqueue(client: "srv-A", report: PlaybackReport(mediaId: "s1", octoPlay: "t0", state: "starting", positionMs: 0, rate: 1.0, mayStopBeats: false))
        while box2.lock.withLock({ box2.gate == nil }) {
            try? await Task.sleep(for: .milliseconds(5))
        }
        for i in 1...18 {
            let client = i <= 10 ? "srv-A" : "srv-B"
            sender2.enqueue(client: client, report: PlaybackReport(mediaId: "s1", octoPlay: "t\(i)", state: "playing", positionMs: Int64(i * 1000), rate: 1.0, mayStopBeats: true))
        }
        sender2.enqueue(client: "srv-B", report: PlaybackReport(mediaId: "s1", octoPlay: "t18", state: "playing", positionMs: 25_000, rate: 1.0, mayStopBeats: true, isBeat: true))
        await withCheckedContinuation { cont in
            let release: CheckedContinuation<Bool?, Never>? = box2.lock.withLock {
                box2.done = cont
                let g = box2.gate
                box2.gate = nil
                return g
            }
            release?.resume(returning: true)
        }
        let sent2 = box2.lock.withLock { box2.sent }
        #expect(sent2.count == 18)
        #expect(sent2[0].1.octoPlay == "t0")
        #expect(sent2[1].1.octoPlay == "t3")
        #expect(sent2[1].0 == "srv-A")
        #expect(sent2[9].1.octoPlay == "t11")
        #expect(sent2[9].0 == "srv-B")
        #expect(sent2[17].1.isBeat == true)

        // Part 3: >30s staleness drop.
        let box3 = Box()
        box3.expectedCount = 2
        let sender3 = PlaybackReportSender<String>(
            nowMs: { box3.now() },
            send: { client, report in
                let count = box3.record(client, report)
                if count == 1 {
                    return await withCheckedContinuation { cont in
                        box3.lock.withLock { box3.gate = cont }
                    }
                }
                box3.checkDone()
                return true
            },
            onAnswer: { _, _ in }
        )
        sender3.enqueue(client: "c", report: PlaybackReport(mediaId: "s", octoPlay: "first", state: "playing", positionMs: 0, rate: 1.0, mayStopBeats: true))
        while box3.lock.withLock({ box3.gate == nil }) {
            try? await Task.sleep(for: .milliseconds(5))
        }
        sender3.enqueue(client: "c", report: PlaybackReport(mediaId: "s", octoPlay: "old", state: "paused", positionMs: 100, rate: 1.0, mayStopBeats: true))
        box3.setClock(30_001)
        sender3.enqueue(client: "c", report: PlaybackReport(mediaId: "s", octoPlay: "fresh", state: "playing", positionMs: 200, rate: 1.0, mayStopBeats: true))
        await withCheckedContinuation { cont in
            let release: CheckedContinuation<Bool?, Never>? = box3.lock.withLock {
                box3.done = cont
                let g = box3.gate
                box3.gate = nil
                return g
            }
            release?.resume(returning: true)
        }
        let sent3 = box3.lock.withLock { box3.sent.map(\.1.octoPlay) }
        #expect(sent3 == ["first", "fresh"])
    }
}
