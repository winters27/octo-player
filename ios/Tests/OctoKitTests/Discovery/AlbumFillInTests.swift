import Foundation
import Testing
@testable import OctoKit

/// An album's songs filling in while its page is open: decoding `octoFillInPending` and polling up
/// to three more times, 1.5 s apart, without wiping already-loaded songs on error or cancellation.
@Suite struct AlbumFillInTests {
    private struct Listing {
        let songs: [String]
        let pending: Bool
    }

    private func decodeAlbum(_ body: String) throws -> Album {
        try SubsonicClient.decode(Data(FakeServer.okBody(#""album":\#(body)"#).utf8), key: "album")
    }

    @Test func octoFillInPendingDecodesTrueBeforeAndAfterSongsFalseAndAbsent() throws {
        let song = #"{"id":"s1","title":"Song 1"}"#
        let before = try decodeAlbum(#"{"id":"al1","name":"A","octoFillInPending":true,"song":[\#(song)]}"#)
        let after = try decodeAlbum(#"{"id":"al1","name":"A","song":[\#(song)],"octoFillInPending":true}"#)
        let explicitFalse = try decodeAlbum(#"{"id":"al1","name":"A","song":[\#(song)],"octoFillInPending":false}"#)
        let absent = try decodeAlbum(#"{"id":"al1","name":"A","song":[\#(song)]}"#)
        #expect(before.octoFillInPending)
        #expect(before.song.count == 1)
        #expect(after.octoFillInPending)
        #expect(after.song.count == 1)
        #expect(!explicitFalse.octoFillInPending)
        #expect(!absent.octoFillInPending)
        #expect(!Album(id: "al1", name: "A", artist: "B").octoFillInPending)
    }

    @Test func pollStopsImmediatelyWhenNotPending() async {
        var waits: [Duration] = []
        var shown: [[String]] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { waits.append($0) },
            ask: { Listing(songs: ["s1", "s2"], pending: false) },
            show: { shown.append($0.songs) }
        )
        #expect(waits.isEmpty)
        #expect(shown == [["s1", "s2"]])
    }

    @Test func pollRetriesUpToThreeTimesAtOnePointFiveSeconds() async {
        var waits: [Duration] = []
        var asks = 0
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { waits.append($0) },
            ask: {
                asks += 1
                return Listing(songs: ["s1"], pending: true)
            },
            show: { _ in }
        )
        #expect(asks == 4)
        #expect(waits == [.milliseconds(1_500), .milliseconds(1_500), .milliseconds(1_500)])
    }

    @Test func pollStopsEarlyOnceFilledInSongsArrive() async {
        var answers: [Listing] = [
            Listing(songs: ["lib1"], pending: true),
            Listing(songs: ["lib1", "find2", "find3"], pending: false),
            Listing(songs: ["never"], pending: false),
        ]
        var waits: [Duration] = []
        var latest: [String] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { waits.append($0) },
            ask: { answers.removeFirst() },
            show: { latest = $0.songs }
        )
        #expect(waits == [.milliseconds(1_500)])
        #expect(latest == ["lib1", "find2", "find3"])
        #expect(answers.count == 1)
    }

    @Test func pollStopsOnNilErrorWithoutWipingExistingSongs() async {
        var answers: [Listing?] = [
            Listing(songs: ["lib1"], pending: true),
            nil,
            Listing(songs: ["never"], pending: false),
        ]
        var asks = 0
        var latest = ["existing"]
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { _ in },
            ask: {
                asks += 1
                return answers.removeFirst()
            },
            show: { latest = $0.songs }
        )
        #expect(asks == 2)
        #expect(latest == ["lib1"])
    }

    @Test func pollStopsImmediatelyWhenCancelledDuringWait() async {
        var asks = 0
        var latest: [String] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { _ in throw CancellationError() },
            ask: {
                asks += 1
                return Listing(songs: ["lib1"], pending: true)
            },
            show: { latest = $0.songs }
        )
        #expect(asks == 1)
        #expect(latest == ["lib1"])
    }

    @Test func pollStopsWithoutShowingWhenTaskIsAlreadyCancelled() async {
        let task = Task { () -> (Int, Int) in
            var asks = 0
            var shown = 0
            withUnsafeCurrentTask { $0?.cancel() }
            await pollAlbumFillIn(
                pending: \.pending,
                wait: { _ in },
                ask: {
                    asks += 1
                    return Listing(songs: ["lib1"], pending: false)
                },
                show: { _ in shown += 1 }
            )
            return (asks, shown)
        }
        let (asks, shown) = await task.value
        #expect(asks == 0)
        #expect(shown == 0)
    }

    @Test func pollWithNegativeTriesDoesNotTrap() async {
        var asks = 0
        var shown = 0
        await pollAlbumFillIn(
            tries: -1,
            pending: \.pending,
            wait: { _ in },
            ask: {
                asks += 1
                return Listing(songs: ["lib1"], pending: true)
            },
            show: { _ in shown += 1 }
        )
        #expect(asks == 0)
        #expect(shown == 0)
    }

    @Test func albumViewWiresFillInPolling() throws {
        let view = try SourceText.read("Octo/Screens/AlbumView.swift")
        #expect(view.contains("pollAlbumFillIn("))
        #expect(view.contains("askOnline()"))
        #expect(view.contains("currentServerKey"))
        #expect(view.contains("ForEach(discs, id: \\.number)"))
        #expect(view.contains("ForEach(disc.items)"))
        #expect(view.contains("ForEach(indexedSongs)"))
        #expect(!view.contains("ForEach(disc.positions, id: \\.self)"))
        let discovery = try SourceText.read("Octo/Data/ServerDiscovery.swift")
        #expect(discovery.contains("album.octoFillInPending"))
    }
}
