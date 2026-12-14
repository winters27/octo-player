import Foundation
import Testing
@testable import OctoKit

@Suite struct AlbumAddTests {
    @Test func untilEverySongIsAskedForItWaitsOnlyWhileAsking() {
        #expect(albumAddPhase(missing: 3, asked: [.waiting], asking: false) == DownloadPhase.none)
        #expect(albumAddPhase(missing: 3, asked: [.waiting], asking: true) == .waiting)
    }

    @Test func theSlowestStepShows() {
        #expect(albumAddPhase(missing: 2, asked: [.waiting, .searching], asking: false) == .searching)
        #expect(albumAddPhase(missing: 2, asked: [.downloading(0.5), .waiting], asking: false) == .downloading(0.25))
        #expect(albumAddPhase(missing: 2, asked: [.checking, .adding], asking: false) == .checking)
        #expect(albumAddPhase(missing: 2, asked: [.adding, .done], asking: false) == .adding)
        #expect(albumAddPhase(missing: 2, asked: [.done, .done], asking: false) == .done)
        #expect(albumAddPhase(missing: 2, asked: [.downloading(nil), .searching], asking: false) == .downloading(nil))
    }

    /// A failed song fails the album only once nothing else is on its way.
    @Test func aFailureWaitsForTheRest() {
        #expect(albumAddPhase(missing: 2, asked: [.done, .failed("gone")], asking: false) == .failed("gone"))
        #expect(albumAddPhase(missing: 2, asked: [.searching, .failed("gone")], asking: false) == .searching)
        #expect(albumAddPhase(missing: 3, asked: [.adding, .done, .failed("gone")], asking: false) == .adding)
    }

    /// What the card waits for: this run's ask, else the last ask in the rows, else the songs the
    /// library lacks. An empty ask reads Done.
    @Test func theMissingCountIsWhatWasAsked() {
        #expect(albumMissing(expected: ["a", "b"], lastAsk: ["a", "b", "c"], songCount: 10, ownedCount: nil) == 2)
        #expect(albumMissing(expected: nil, lastAsk: ["a", "b", "c"], songCount: 10, ownedCount: nil) == 3)
        #expect(albumMissing(expected: nil, lastAsk: nil, songCount: 10, ownedCount: 4) == 6)
        #expect(albumMissing(expected: nil, lastAsk: nil, songCount: 3, ownedCount: 3) == 1)
        let none = albumMissing(expected: [], lastAsk: nil, songCount: 10, ownedCount: nil)
        #expect(none == 0)
        #expect(albumAddPhase(missing: none, asked: [], asking: false) == .done)
    }

    /// The server leaves `ownedCount` out when it is slow: a card that counted songs less owned
    /// would wait for all 10 and never leave the plus; counting the ask ends.
    @Test func aPartlyOwnedAlbumWithNoCountStillFinishes() {
        let missing = albumMissing(expected: ["a", "b"], lastAsk: nil, songCount: 10, ownedCount: nil)
        #expect(albumAddPhase(missing: missing, asked: [.done, .done], asking: false) == .done)
    }

    @Test func theLastAskIsTheNewestGroupOfTwoOrMore() {
        let rows = [FindSong(id: "1", sourceId: "s", title: "A", artist: "B", albumId: "al", requestedAt: 5),
                    FindSong(id: "2", sourceId: "s", title: "C", artist: "B", albumId: "al", requestedAt: 5),
                    FindSong(id: "3", sourceId: "s", title: "D", artist: "B", albumId: "al", requestedAt: 2),
                    FindSong(id: "4", sourceId: "s", title: "E", artist: "B", albumId: "solo", requestedAt: 9),
                    FindSong(id: "5", sourceId: "s", title: "F", artist: "B", albumId: "al", requestedAt: 0),
                    FindSong(id: "6", sourceId: "s", title: "G", artist: "B", albumId: "pair", requestedAt: 4),
                    FindSong(id: "7", sourceId: "s", title: "H", artist: "B", albumId: "pair", requestedAt: 4),
                    FindSong(id: "8", sourceId: "s", title: "I", artist: "B", albumId: "pair", requestedAt: 8)]
        let asks = albumLastAsks(rows)
        #expect(asks["al"] == ["1", "2"])
        // One song asked alone is that song's ask, not its album's, even when it came later.
        #expect(asks["solo"] == nil)
        #expect(asks["pair"] == ["6", "7"])
    }

    /// An album's add asks for its songs found online that have not arrived; an album that lists
    /// no songs is not asked for at all.
    @Test func theWalkIsTheOutsideSongsNotArrivedAndNothingForAnEmptyAlbum() {
        let songs = [Song(id: "e1", title: "A", isExternal: true), Song(id: "e2", title: "B", isExternal: true),
                     Song(id: "l3", title: "C"), Song(id: "e4", title: "D", isExternal: true)]
        #expect(albumWalk(songs, arrived: { $0 == "e2" }) == ["e1", "e4"])
        #expect(albumWalk([], arrived: { _ in false }) == nil)
        #expect(albumWalk([Song(id: "l1", title: "A")], arrived: { _ in false }) == [])
    }

    @Test func theButtonShowsUntilTheCheckHasHadItsMoment() {
        #expect(albumButtonShows(done: false, doneAtFirst: false, held: false))
        #expect(albumButtonShows(done: true, doneAtFirst: false, held: false))
        #expect(!albumButtonShows(done: true, doneAtFirst: false, held: true))
        #expect(!albumButtonShows(done: true, doneAtFirst: true, held: false))
    }

    @Test func anAlbumsFindsAreItsAddAndItsRows() {
        let rows = [FindSong(id: "find:1", sourceId: "s", title: "A", artist: "B", albumId: "al", requestedAt: 1),
                    FindSong(id: "find:2", sourceId: "s", title: "C", artist: "B", albumId: "al", requestedAt: 0)]
        #expect(albumFinds(rows, walked: ["al": ["find:0"]])["al"] == ["find:0", "find:1"])
    }

    /// Updating a find from a UI projection with a missing `albumId` keeps the album id it was
    /// asked under, so relaunch album state and `albumLastAsks` stay intact.
    @Test func keptFindPreservesExistingAlbumIdWhenIncomingIsMissing() {
        let before = OnlineSong(id: "find:1", sourceId: "s", nativeId: "1", title: "A", artist: "B",
                                album: "Al", albumId: "al-1", durationMs: 180_000, seenAt: 10, requestedAt: 10, adoptedId: "")
        let incomingNil = OnlineSong(id: "find:1", sourceId: "s", nativeId: "1", title: "A", artist: "B",
                                     album: "Al", albumId: nil, durationMs: 0, seenAt: 20, requestedAt: 0, adoptedId: "")
        let incomingEmpty = OnlineSong(id: "find:1", sourceId: "s", nativeId: "1", title: "A", artist: "B",
                                       album: "Al", albumId: "", durationMs: 0, seenAt: 20, requestedAt: 0, adoptedId: "")
        let mergedNil = keptFind(incomingNil, before)
        let mergedEmpty = keptFind(incomingEmpty, before)
        #expect(mergedNil.albumId == "al-1")
        #expect(mergedEmpty.albumId == "al-1")
        #expect(mergedNil.requestedAt == 10)
        #expect(mergedNil.durationMs == 180_000)
    }

    /// The full player's add button waits the check's whole moment before it turns, and the heart
    /// it turns into is the library song's, not the find's.
    @Test func thePlayerHoldsTheCheckThenShowsTheLibraryHeart() throws {
        let sources = try LaunchSourceTests.sources()
        let player = try LaunchSourceTests.code(at: "Octo/Player/NowPlayingView.swift", in: sources)
        #expect(player.contains("FindSlot(serverId: findServerId(song.id), holdMs: checkMomentMs)"))
        #expect(player.contains("PlayerHeart(liked: likes.isLiked(libraryId), ink: ink)"))
        let swap = try LaunchSourceTests.code(at: "Octo/Discovery/FindSwap.swift", in: sources)
        #expect(swap.contains("Task.sleep(for: .milliseconds(holdMs))"))
        #expect(swap.contains("struct FindSlot<Add: View, Heart: View>"))
        #expect(checkMomentMs == 1_500)
    }

    /// A song in the library has the cloud; the check only shows as the add button's own moment,
    /// and never stays. Every row that has the mark turns through that moment.
    @Test func aLibrarySongInAMixedListHasTheCloud() throws {
        let sources = try LaunchSourceTests.sources()
        let swap = try LaunchSourceTests.code(at: "Octo/Discovery/FindSwap.swift", in: sources)
        let mark = try #require(swap.components(separatedBy: "struct OwnershipMark").last?.components(separatedBy: "struct FindSlot").first)
        #expect(!mark.contains("check"))
        #expect(mark.contains("IconView(.cloud"))
        #expect(mark.contains("FindSlot(serverId: findServerId(song.id))"))
        let rows = try LaunchSourceTests.code(at: "Octo/Screens/Components.swift", in: sources)
        #expect(rows.components(separatedBy: "offersAdd: offersAdd || ownership)").count - 1 == 2)
    }
}
