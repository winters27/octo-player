import Foundation
import Testing
@testable import OctoKit

// Octo's two-part radio: the first part is handed over while the follow-up is still on its way,
// the rest never repeats it, a lost answer is claimed again, anything else falls back to one list,
// and the radio's cancel reaches the follow-up.

private actor Events {
    private(set) var all: [String] = []
    func add(_ event: String) { all.append(event) }
}

private final class Held: Sendable {
    private let stream: AsyncStream<Void>
    private let continuation: AsyncStream<Void>.Continuation

    init() { (stream, continuation) = AsyncStream.makeStream(of: Void.self) }

    func release() {
        continuation.yield()
        continuation.finish()
    }

    func wait() async throws {
        for await _ in stream { return }
        try Task.checkCancellation()
    }
}

private func song(_ id: String, _ title: String? = nil, artist: String = "Artist") -> Song {
    Song(id: id, title: title ?? id, artist: artist, duration: 200)
}

private func radioSong(_ id: String, _ artist: String) -> RadioSong {
    RadioSong(id: id, title: id, artists: [artist], album: "al-\(id)", genres: ["Rock"], year: 1995, durationMs: 200_000)
}

@Suite struct RadioPartsTests {
    @Test(.timeLimit(.minutes(1)))
    func theFirstPartIsHandedOverWhileTheFollowUpIsStillOnItsWay() async throws {
        let held = Held()
        let events = Events()
        let calls = RadioCalls(
            start: { RadioStart(songs: [song("h1"), song("h2")], followUp: "tok-1") },
            followUp: { token in
                await events.add("asked \(token)")
                try await held.wait()
                await events.add("answered")
                return [song("r1")]
            },
            whole: {
                await events.add("whole")
                return []
            })
        let rest = try await radioInParts(calls, seedId: "seed") { songs, partial in
            await events.add("first \(songs.map(\.id).joined(separator: ",")) \(partial)")
            held.release()
        }
        #expect(rest.map(\.id) == ["r1"])
        let all = await events.all
        let first = try #require(all.firstIndex(of: "first h1,h2 true"))
        let answered = try #require(all.firstIndex(of: "answered"))
        #expect(first < answered)
        #expect(!all.contains("whole"))
    }

    @Test func theRestLeavesOutTheFirstPartAndTheSeed() async throws {
        let calls = RadioCalls(
            start: { RadioStart(songs: [song("h1", "Halo", artist: "Beyonce")], followUp: "tok-1") },
            followUp: { _ in
                [song("seed"), song("h1", "Halo", artist: "Beyonce"), song("h1-copy", " halo ", artist: "BEYONCE"), song("r1"), song("r1")]
            },
            whole: { [] })
        let rest = try await radioInParts(calls, seedId: "seed") { _, _ in }
        #expect(rest.map(\.id) == ["r1"])
    }

    @Test func aDroppedFollowUpIsClaimedAgainWithTheSameToken() async throws {
        let events = Events()
        let calls = RadioCalls(
            start: { RadioStart(songs: [song("h1")], followUp: "tok-1") },
            followUp: { token in
                await events.add(token)
                if await events.all.count == 1 { throw URLError(.networkConnectionLost) }
                return [song("r1")]
            },
            whole: {
                await events.add("whole")
                return []
            })
        let rest = try await radioInParts(calls, seedId: "seed") { _, _ in }
        #expect(rest.map(\.id) == ["r1"])
        #expect(await events.all == ["tok-1", "tok-1"])
    }

    @Test func anExpiredFollowUpFallsBackToOneListWithoutTheFirstPart() async throws {
        let events = Events()
        let calls = RadioCalls(
            start: { RadioStart(songs: [song("h1")], followUp: "tok-1") },
            followUp: { _ in throw OctoError.notFound("No such radio") },
            whole: {
                await events.add("whole")
                return [song("h1"), song("r1")]
            })
        let rest = try await radioInParts(calls, seedId: "seed") { _, _ in }
        #expect(rest.map(\.id) == ["r1"])
        #expect(await events.all == ["whole"])
    }

    @Test func anEmptyFollowUpFallsBackToOneListToo() async throws {
        let calls = RadioCalls(
            start: { RadioStart(songs: [song("h1")], followUp: "tok-1") },
            followUp: { _ in [] },
            whole: { [song("r1")] })
        let rest = try await radioInParts(calls, seedId: "seed") { _, _ in }
        #expect(rest.map(\.id) == ["r1"])
    }

    @Test func anOldServerAnswersOneListAndIsNeverFollowedUp() async throws {
        let events = Events()
        let calls = RadioCalls(
            start: { RadioStart(songs: [song("w1"), song("w2")], followUp: nil) },
            followUp: { _ in
                await events.add("followUp")
                return []
            },
            whole: {
                await events.add("whole")
                return []
            })
        var handed: [String] = []
        var partial = true
        let rest = try await radioInParts(calls, seedId: "seed") { songs, isPartial in
            handed = songs.map(\.id)
            partial = isPartial
        }
        #expect(handed == ["w1", "w2"])
        #expect(!partial)
        #expect(rest.isEmpty)
        #expect(await events.all.isEmpty)
    }

    @Test(.timeLimit(.minutes(1)))
    func cancellingTheRadioStopsItsFollowUp() async throws {
        let held = Held()
        let handed = Held()
        let events = Events()
        let calls = RadioCalls(
            start: { RadioStart(songs: [song("h1")], followUp: "tok-1") },
            followUp: { _ in
                do {
                    try await held.wait()
                } catch {
                    await events.add("follow-up stopped")
                    throw error
                }
                await events.add("follow-up answered")
                return [song("r1")]
            },
            whole: {
                await events.add("whole")
                return []
            })
        let radio = Task { try await radioInParts(calls, seedId: "seed") { _, _ in handed.release() } }
        try await handed.wait()
        radio.cancel()
        await #expect(throws: CancellationError.self) { try await radio.value }
        #expect(await events.all == ["follow-up stopped"])
    }

    @Test func aRadioStartAsksForTwoPartsAndReadsTheToken() async throws {
        let server = FakeServer()
        server.ok(#""similarSongs2":{"octoFollowUp":"tok-1","song":[{"id":"h1","title":"Head","artist":"A","duration":200}]}"#)
        let start = try await server.client().radioStart(from: "seed", count: 100, discoveryPercent: 50)
        #expect(start.songs.map(\.id) == ["h1"])
        #expect(start.followUp == "tok-1")
        let asked = try #require(server.requests.first)
        #expect(asked.endpoint == "getSimilarSongs2")
        #expect(asked.query["octoProgressive"] == "true" && asked.query["octoMix"] == "client" && asked.query["id"] == "seed")
    }

    @Test func aFollowUpSendsOnlyItsTokenAndAnExpiredOneIsNotFound() async throws {
        let server = FakeServer()
        server.ok(#""similarSongs2":{"song":[{"id":"r1","title":"Rest","artist":"A","duration":200}]}"#)
        server.error(70, "No such radio")
        let client = server.client()
        #expect(try await client.radioFollowUp("tok-1").map(\.id) == ["r1"])
        await #expect(throws: OctoError.notFound("No such radio")) { try await client.radioFollowUp("tok-1") }
        let asked = server.requests[0]
        #expect(asked.query["octoFollowUp"] == "tok-1")
        #expect(asked.query["id"] == nil && asked.query["octoProgressive"] == nil)
    }

    @Test func anExpiredFollowUpOnTheWireFallsBackToOneList() async throws {
        let server = FakeServer()
        server.route { request in
            if request.query["octoFollowUp"] != nil {
                return FakeServer.Reply(status: 200, body: Data(#"{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"gone"}}}"#.utf8))
            }
            let songs = request.query["octoProgressive"] == "true"
                ? #""octoFollowUp":"tok-1","song":[{"id":"h1","title":"H","artist":"A","duration":200}]"#
                : #""song":[{"id":"h1","title":"H","artist":"A","duration":200},{"id":"r1","title":"R","artist":"A","duration":200}]"#
            return FakeServer.Reply(status: 200, body: Data(FakeServer.okBody(#""similarSongs2":{"# + songs + "}").utf8))
        }
        let calls = RadioCalls.on(server.client(), id: "seed", count: 100, discoveryPercent: 50, progressive: true)
        let rest = try await radioInParts(calls, seedId: "seed") { _, _ in }
        #expect(rest.map(\.id) == ["r1"])
        #expect(server.requests.map { $0.query["octoFollowUp"] != nil } == [false, true, false])
        #expect(server.requests.last?.query["octoProgressive"] == nil)
    }

    @Test func theDiscoveryShareHoldsAcrossBothPartsOfARadio() {
        let now = 1_800_000_000_000
        let seed = radioSong("seed", "Seed")
        let library = (0..<60).map { radioSong("lib\($0)", "L\($0)") }
        let outside = (0..<50).map { radioSong("out\($0)", "O\($0)") }
        let suggested = zip(library.prefix(50), outside).flatMap { [$1, $0] }
        let firstPart = Array(suggested.prefix(10))
        let tuning = RadioTuning(discoveryPercent: 50)
        for run in 0..<20 {
            var random = OctoRandom(seed: Int32(run))
            let head = radioMix(RadioInput(seeds: [seed], library: [seed] + library, suggested: firstPart, before: [seed],
                                           now: now, tuning: tuning), count: firstRadioPicks(50), random: &random)
            let rest = radioMix(RadioInput(seeds: [seed], library: [seed] + library, suggested: suggested, before: [seed] + head,
                                           exclude: Set(head.map(\.id)), now: now, tuning: tuning),
                                count: 50 - head.count, random: &random)
            let radio = head + rest
            let share = Double(radio.filter { $0.id.hasPrefix("out") }.count) / Double(radio.count)
            #expect(radio.count == 50)
            #expect(Set(radio.map(\.id)).count == radio.count)
            #expect((0.4...0.6).contains(share), "run \(run): \(share)")
        }
    }
}
