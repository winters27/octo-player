import Foundation
import Testing
@testable import OctoKit

/// An album's songs filling in while its page is open: decoding `octoFillInPending`, asking again on
/// the widening schedule without wiping already-loaded songs on error or cancellation, the line the
/// page shows, the places it holds and the queue's top-up. The same cases as AlbumFillInTest.kt.
@Suite(.serialized) struct AlbumFillInTests {
    private struct Listing {
        let songs: [String]
        let pending: Bool
    }

    private struct Track {
        let id: String
        let disc: Int?
        let track: Int?
    }

    private func decodeAlbum(_ body: String) throws -> Album {
        try SubsonicClient.decode(Data(FakeServer.okBody(#""album":\#(body)"#).utf8), key: "album")
    }

    private func slotsOf(_ songs: [Track], listed: Int? = nil) -> [String] {
        albumSlots(songs, listed: listed ?? songs.count, disc: \.disc, track: \.track).map { slot in
            switch slot {
            case .held(let song): song.id
            case .waiting(let disc, let track): "?\(disc).\(track)"
            }
        }
    }

    private let expectedWaits: [Duration] = [.milliseconds(1_500), .milliseconds(2_000), .milliseconds(3_000),
                                             .milliseconds(4_000), .milliseconds(5_000)]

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

    @Test func waitsWidenToAboutFifteenSeconds() {
        #expect(albumFillInWaits == expectedWaits)
        #expect(albumFillInWaits.reduce(Duration.zero, +) == .milliseconds(15_500))
    }

    @Test func pollStopsImmediatelyWhenNotPending() async {
        var waits: [Duration] = []
        var shown: [[String]] = []
        var phases: [AlbumFillInPhase] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { waits.append($0) },
            ask: { Listing(songs: ["s1", "s2"], pending: false) },
            show: { shown.append($0.songs) },
            phase: { phases.append($0) }
        )
        #expect(waits.isEmpty)
        #expect(shown == [["s1", "s2"]])
        #expect(phases == [.settled])
    }

    @Test func pollBacksOffAndGivesUpWhenAlwaysPending() async {
        var waits: [Duration] = []
        var asks = 0
        var phases: [AlbumFillInPhase] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { waits.append($0) },
            ask: {
                asks += 1
                return Listing(songs: ["s1"], pending: true)
            },
            show: { _ in },
            phase: { phases.append($0) }
        )
        #expect(asks == 6)
        #expect(waits == expectedWaits)
        #expect(phases == [.finding, .gaveUp])
    }

    @Test func pollStopsEarlyOnceFilledInSongsArriveAndSettles() async {
        var answers: [Listing] = [
            Listing(songs: ["lib1"], pending: true),
            Listing(songs: ["lib1", "find2", "find3"], pending: false),
            Listing(songs: ["never"], pending: false),
        ]
        var waits: [Duration] = []
        var latest: [String] = []
        var phases: [AlbumFillInPhase] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { waits.append($0) },
            ask: { answers.removeFirst() },
            show: { latest = $0.songs },
            phase: { phases.append($0) }
        )
        #expect(waits == [.milliseconds(1_500)])
        #expect(latest == ["lib1", "find2", "find3"])
        #expect(answers.count == 1)
        #expect(phases == [.finding, .settled])
    }

    @Test func pollGivesUpOnNilWithoutWipingExistingSongs() async {
        var answers: [Listing?] = [
            Listing(songs: ["lib1"], pending: true),
            nil,
            Listing(songs: ["never"], pending: false),
        ]
        var asks = 0
        var latest = ["existing"]
        var phases: [AlbumFillInPhase] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { _ in },
            ask: {
                asks += 1
                return answers.removeFirst()
            },
            show: { latest = $0.songs },
            phase: { phases.append($0) }
        )
        #expect(asks == 2)
        #expect(latest == ["lib1"])
        #expect(phases == [.finding, .gaveUp])
    }

    @Test func pollWhoseFirstAskFailsSaysNothing() async {
        var phases: [AlbumFillInPhase] = []
        var shown = 0
        await pollAlbumFillIn(
            pending: { (_: Listing) in true },
            wait: { _ in },
            ask: { nil },
            show: { _ in shown += 1 },
            phase: { phases.append($0) }
        )
        #expect(shown == 0)
        #expect(phases.isEmpty)
    }

    @Test func pollTakesItsOwnSchedule() async {
        var waits: [Duration] = []
        await pollAlbumFillIn(
            waits: [.milliseconds(10), .milliseconds(20)],
            pending: \.pending,
            wait: { waits.append($0) },
            ask: { Listing(songs: ["lib1"], pending: true) },
            show: { _ in }
        )
        #expect(waits == [.milliseconds(10), .milliseconds(20)])
    }

    @Test func pollStopsImmediatelyWhenCancelledDuringWait() async {
        var asks = 0
        var latest: [String] = []
        var phases: [AlbumFillInPhase] = []
        await pollAlbumFillIn(
            pending: \.pending,
            wait: { _ in throw CancellationError() },
            ask: {
                asks += 1
                return Listing(songs: ["lib1"], pending: true)
            },
            show: { latest = $0.songs },
            phase: { phases.append($0) }
        )
        #expect(asks == 1)
        #expect(latest == ["lib1"])
        #expect(phases == [.finding])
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

    @Test func theLineSaysFindingThenGaveUpAndNothingOnceSettled() {
        OctoStrings.$taskLocale.withValue(.en) {
            #expect(albumFillInLine(.finding) == "Finding the rest of this album")
            #expect(albumFillInLine(.gaveUp) == "Couldn't find the rest right now")
            #expect(albumFillInLine(.settled) == nil)
            #expect(albumFillInSlotSpoken(3) == "Track 3, still being found")
        }
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(albumFillInLine(.finding) == "Ищем остальные треки альбома")
            #expect(albumFillInLine(.gaveUp) == "Пока не удалось найти остальные треки")
            #expect(albumFillInSlotSpoken(3) == "Трек 3, ещё ищем")
        }
    }

    @Test func everyAlbumAsksForItsFillInEvenWithNoLibrarySongs() {
        #expect(asksAlbumFillIn(librarySongs: 0))
        #expect(asksAlbumFillIn(librarySongs: 0, most: 500))
        #expect(asksAlbumFillIn(librarySongs: 12, most: 500))
        #expect(asksAlbumFillIn(librarySongs: 500, most: 500))
        #expect(!asksAlbumFillIn(librarySongs: 501, most: 500))
    }

    @Test func slotsHoldTheMissingTrackNumbersInPlace() {
        let songs = [Track(id: "a", disc: 1, track: 1), Track(id: "b", disc: 1, track: 2),
                     Track(id: "e", disc: 1, track: 5), Track(id: "g", disc: 1, track: 7)]
        #expect(slotsOf(songs) == ["a", "b", "?1.3", "?1.4", "e", "?1.6", "g"])
    }

    @Test func slotsHoldLeadingTracksAndTheListingsTail() {
        let songs = [Track(id: "c", disc: nil, track: 3), Track(id: "d", disc: nil, track: 4)]
        #expect(slotsOf(songs, listed: 6) == ["?1.1", "?1.2", "c", "d", "?1.5", "?1.6"])
    }

    @Test func slotsStartEachDiscAtTrackOne() {
        let songs = [Track(id: "a", disc: 1, track: 1), Track(id: "c", disc: 1, track: 3), Track(id: "x", disc: 2, track: 2)]
        #expect(slotsOf(songs) == ["a", "?1.2", "c", "?2.1", "x"])
    }

    @Test func slotsLeaveWideJumpsAndUnnumberedAlbumsAlone() {
        #expect(slotsOf([Track(id: "a", disc: 1, track: 1), Track(id: "b", disc: 1, track: 101)]) == ["a", "b"])
        let unnumbered = [Track(id: "a", disc: nil, track: nil), Track(id: "b", disc: nil, track: nil), Track(id: "c", disc: nil, track: 4)]
        #expect(slotsOf(unnumbered, listed: 4) == ["a", "b", "c", "?1.4"])
    }

    @Test func slotsNeverHoldMoreThanTheCap() {
        #expect(slotsOf([Track(id: "a", disc: 1, track: 1)], listed: 500).count == 1 + albumFillInMostWaiting)
    }

    @Test func aCompleteAlbumHoldsNoPlaces() {
        let songs = [Track(id: "a", disc: 1, track: 1), Track(id: "b", disc: 1, track: 2), Track(id: "c", disc: 1, track: 3)]
        #expect(slotsOf(songs, listed: 3) == ["a", "b", "c"])
        #expect(slotsOf([], listed: 0).isEmpty)
    }

    @Test func placesSitAfterTheSongBeforeThemAndBeforeADiscsFirstSong() {
        let songs = [Track(id: "b", disc: 1, track: 2), Track(id: "d", disc: 1, track: 4), Track(id: "y", disc: 2, track: 3)]
        let places = slotPlaces(albumSlots(songs, listed: 8, disc: \.disc, track: \.track), disc: \.disc)
        #expect(places.before == [0: [1], 2: [1, 2]])
        #expect(places.after == [0: [3], 2: [4]])
        #expect(!places.isEmpty)
    }

    @Test func aCompleteAlbumHasNoPlaces() {
        let songs = [Track(id: "a", disc: 1, track: 1), Track(id: "b", disc: 1, track: 2)]
        #expect(slotPlaces(albumSlots(songs, listed: 2, disc: \.disc, track: \.track), disc: \.disc).isEmpty)
    }

    @Test func stillPlayingNeedsTheSongOnNowAndEveryShownSongQueued() {
        let shown = ["a", "b", "e"]
        #expect(stillPlayingFromAlbum(shown: shown, queued: ["a", "b", "e", "auto1"], current: "b"))
        #expect(!stillPlayingFromAlbum(shown: shown, queued: ["a", "b", "e"], current: "z"))
        #expect(!stillPlayingFromAlbum(shown: shown, queued: ["a", "b"], current: "a"))
        #expect(!stillPlayingFromAlbum(shown: shown, queued: ["a", "b", "e"], current: nil))
        #expect(!stillPlayingFromAlbum(shown: [], queued: ["a"], current: "a"))
    }

    @Test func topUpInOrderGoesAfterTheAlbumSongBeforeEach() {
        let album = ["a", "b", "c", "d", "e", "f", "g", "h"]
        let runs = albumQueueTopUp(album, id: { $0 }, queued: ["a", "b", "e", "g"], current: "a",
                                   upcoming: ["b", "e", "g", "auto1"], shuffled: false)
        #expect(runs == [QueueTopUp(after: "b", songs: ["c", "d"]), QueueTopUp(after: "e", songs: ["f"]),
                         QueueTopUp(after: "g", songs: ["h"])])
    }

    @Test func topUpInOrderLeavesOutThePartAlreadyHeard() {
        let album = ["new1", "a", "b", "c", "d", "e"]
        let runs = albumQueueTopUp(album, id: { $0 }, queued: ["a", "b", "d"], current: "b", upcoming: ["d"], shuffled: false)
        #expect(runs == [QueueTopUp(after: "b", songs: ["c"]), QueueTopUp(after: "d", songs: ["e"])])
    }

    @Test func topUpInOrderPlaysTheAlbumsOpeningSongsNextWhenNoneOfItWasHeard() {
        let album = ["t1", "t2", "t7", "t8", "t9", "t10"]
        let runs = albumQueueTopUp(album, id: { $0 }, queued: ["t7", "t9"], current: "t7", upcoming: ["t9"], shuffled: false)
        #expect(runs == [QueueTopUp(after: "t7", songs: ["t1", "t2", "t8"]), QueueTopUp(after: "t9", songs: ["t10"])])
    }

    @Test func topUpInOrderPlaysOpeningSongsNextWithNoOtherSongPlacedAfterTheOneOnNow() {
        let album = ["t1", "t2", "t7", "t9", "t10"]
        let runs = albumQueueTopUp(album, id: { $0 }, queued: ["t7", "t9"], current: "t7", upcoming: ["t9"], shuffled: false)
        #expect(runs == [QueueTopUp(after: "t7", songs: ["t1", "t2"]), QueueTopUp(after: "t9", songs: ["t10"])])
    }

    @Test func topUpInOrderAddsNothingWhenNothingIsNew() {
        #expect(albumQueueTopUp(["a", "b"], id: { $0 }, queued: ["a", "b"], current: "a", upcoming: ["b"], shuffled: false).isEmpty)
    }

    @Test func albumViewWiresFillInLinePlacesAndTopUp() throws {
        let view = try SourceText.read("Octo/Screens/AlbumView.swift")
        #expect(view.contains("pollAlbumFillIn("))
        #expect(view.contains("askOnline()"))
        #expect(view.contains("currentServerKey"))
        #expect(view.contains("ForEach(discs, id: \\.number)"))
        #expect(view.contains("ForEach(disc.items)"))
        #expect(view.contains("ForEach(indexedSongs)"))
        #expect(!view.contains("ForEach(disc.positions, id: \\.self)"))
        #expect(view.contains("asksAlbumFillIn(librarySongs:"))
        #expect(view.contains("FillInLineView(line:"))
        #expect(view.contains("FillInSlotRow(track:"))
        #expect(view.contains("topUpQueue(shown:"))
        let player = try SourceText.read("Octo/Player/Player.swift")
        #expect(player.contains("func insertFromList("))
        let discovery = try SourceText.read("Octo/Data/ServerDiscovery.swift")
        #expect(discovery.contains("album.octoFillInPending"))
    }

    @Test func topUpShuffledPutsEachNewSongAfterAPickedSongStillToCome() {
        var picks = [2, 0]
        var sizes: [Int] = []
        let runs = albumQueueTopUp(["a", "b", "c", "d"], id: { $0 }, queued: ["a", "c"], current: "c",
                                   upcoming: ["x", "a"], shuffled: true) { n in
            sizes.append(n)
            return picks.removeFirst()
        }
        #expect(runs == [QueueTopUp(after: "a", songs: ["b"]), QueueTopUp(after: "c", songs: ["d"])])
        #expect(sizes == [3, 3])
    }
}
