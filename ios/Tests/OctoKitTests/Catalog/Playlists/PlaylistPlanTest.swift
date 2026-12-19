import Foundation
import Testing
@testable import OctoKit

@Suite struct PlaylistPlanTest {
    func server(_ id: String, name: String? = nil, stamp: String = "t1|3") -> ServerPlaylist { ServerPlaylist(id, name ?? id, stamp) }

    func linked(_ serverId: String, name: String? = nil, edited: Bool = false, syncedName: String? = nil,
                syncedStamp: String = "t1|3", family: Bool = false) -> LinkedPlaylist {
        LinkedPlaylist("local-\(serverId)", serverId, name ?? serverId, edited, syncedName ?? name ?? serverId, syncedStamp, family: family)
    }

    func plan(_ server: [ServerPlaylist] = [], _ linked: [LinkedPlaylist] = [], others: Set<String> = [], waiting: [String] = [],
              deleted: Set<String> = []) -> [PlaylistStep] {
        planPlaylists(server: server, others: others, linked: linked, waiting: waiting, deleted: deleted)
    }

    @Test func agreeingSidesNeedNothing() {
        #expect(plan([server("a")], [linked("a")]) == [])
    }

    @Test func aNewServerPlaylistIsImported() {
        #expect(plan([server("a")]) == [.importing(serverId: "a", stamp: "t1|3")])
    }

    @Test func aServerChangeIsTakenWithItsName() {
        #expect(plan([server("a", name: "Renamed", stamp: "t2|4")], [linked("a")])
            == [.pull(localId: "local-a", serverId: "a", stamp: "t2|4", keepName: false)])
    }

    @Test func aPhoneChangeIsSent() {
        #expect(plan([server("a")], [linked("a", edited: true)]) == [.push(localId: "local-a", serverId: "a")])
    }

    @Test func whenBothChangedTheServerWinsForSongs() {
        #expect(plan([server("a", name: "Server name", stamp: "t2|5")], [linked("a", edited: true)])
            == [.pull(localId: "local-a", serverId: "a", stamp: "t2|5", keepName: false)])
    }

    @Test func whenBothChangedANameChangedHereWins() {
        let here = linked("a", name: "Phone name", edited: true, syncedName: "a")
        #expect(plan([server("a", name: "Server name", stamp: "t2|5")], [here])
            == [.pull(localId: "local-a", serverId: "a", stamp: "t2|5", keepName: true)])
    }

    @Test func theSameNewNameOnBothSidesNeedsNoRename() {
        let here = linked("a", name: "Same", edited: true, syncedName: "a")
        #expect(plan([server("a", name: "Same", stamp: "t2|5")], [here])
            == [.pull(localId: "local-a", serverId: "a", stamp: "t2|5", keepName: false)])
    }

    @Test func aSongCountChangeAloneCountsAsAChange() {
        #expect(plan([server("a", stamp: "t1|4")], [linked("a")]) == [.pull(localId: "local-a", serverId: "a", stamp: "t1|4", keepName: false)])
    }

    @Test func deletedOnTheServerGoesFromThePhone() {
        #expect(plan([], [linked("a")]) == [.remove(localId: "local-a")])
    }

    @Test func deletedOnTheServerButEditedHereStaysOnThePhone() {
        #expect(plan([], [linked("a", edited: true)]) == [.unlink(localId: "local-a")])
    }

    @Test func aPlaylistNoLongerKeptInStepStaysOnThePhone() {
        #expect(plan([], [linked("a")], others: ["a"]) == [.unlink(localId: "local-a")])
    }

    @Test func deletedHereIsDeletedThereAndNotImportedBack() {
        let steps = plan([server("a"), server("b")], deleted: ["a", "gone"])
        #expect(Set(steps) == [.deleteOnServer(serverId: "a"), .forgetDeletion(serverId: "gone"), .importing(serverId: "b", stamp: "t1|3")])
    }

    @Test func playlistsWaitingForTheServerAreMade() {
        #expect(plan(waiting: ["p1"]) == [.create(localId: "p1")])
    }

    @Test func aPushThatFindsTheServerChangedSettlesLikeASync() {
        let here = linked("a", edited: true)
        #expect(planLinked(server("a"), here) == .push(localId: "local-a", serverId: "a"))
        #expect(planLinked(server("a", stamp: "t9|1"), here) == .pull(localId: "local-a", serverId: "a", stamp: "t9|1", keepName: false))
        #expect(planLinked(nil, here) == .unlink(localId: "local-a"))
        #expect(planLinked(server("a"), linked("a")) == nil)
    }

    func listed(_ id: String, owner: String? = "winters", readonly: Bool = false, isPublic: Bool = false,
                octoGroup: String? = nil, octoList: String? = nil, octoSmart: Bool = false, duration: Int = 0) -> ServerPlaylistInfo {
        ServerPlaylistInfo(id: id, name: id, owner: owner, isPublic: isPublic, duration: duration, readonly: readonly,
                           octoList: octoList, octoGroup: octoGroup, octoSmart: octoSmart)
    }

    @Test func smartAndPublicPlaylistsAreImportedWhileOctoListsStationsAndOthersPrivateAreSkipped() {
        let all = [
            listed("mine"),
            listed("or7", readonly: true),
            listed("orStation"),
            listed("or00000000000000000001", readonly: true),
            listed("og00000000000000000002", readonly: true),
            listed("smart", readonly: true),
            listed("nsp-file", owner: nil, readonly: true),
            listed("octo-smart", readonly: true, octoSmart: true),
            listed("theirs-private", owner: "someone"),
            listed("theirs-public", owner: "someone", isPublic: true),
            listed("noOwner", owner: nil),
            listed("orchestra"),
            listed("og1", readonly: true, octoList: "newReleases"),
            listed("liked-list", readonly: true, octoList: "liked"),
        ]
        #expect(importable(all, stationIds: ["orStation", "or7"], username: "Winters").map(\.id)
            == ["mine", "smart", "nsp-file", "octo-smart", "theirs-public", "noOwner", "orchestra"])
    }

    @Test func octoGroupMarkedListsAreNeverImportedAndDisableIdGuessing() {
        let all = [
            listed("mine"),
            listed("smart-nav", readonly: true),
            listed("octo-smart", readonly: true, octoSmart: true),
            listed("og00000000000000000001", readonly: true, octoGroup: "genre"),
            listed("og00000000000000000002", readonly: true, octoGroup: "liked"),
            listed("or00000000000000000003", readonly: true, octoGroup: "station"),
            listed("og00000000000000000004", readonly: true),
        ]
        #expect(importable(all, stationIds: [], username: "winters").map(\.id) == ["mine", "smart-nav", "octo-smart", "og00000000000000000004"])
        #expect(stationSuspects(all).isEmpty)
    }

    @Test func onlyUnmarkedPlaylistsThatLookLikeStationsAreSuspects() {
        let all = [
            listed("or1", readonly: true),
            listed("or2"),
            listed("or00000000000000000001", readonly: true),
            listed("orSmart", readonly: true, octoSmart: true),
            listed("abc"),
        ]
        #expect(stationSuspects(all).map(\.id) == ["or1", "or2"])
    }

    @Test func isServerReadOnlyDistinguishesSmartPublicImportedAndFamilyLists() {
        #expect(!isServerReadOnly(listed("mine"), username: "winters"))
        #expect(isServerReadOnly(listed("smart", readonly: true), username: "winters"))
        #expect(isServerReadOnly(listed("octoSmart", readonly: false, octoSmart: true), username: "winters"))
        #expect(isServerReadOnly(listed("theirsPublic", owner: "alex", isPublic: true), username: "winters"))
        #expect(isServerReadOnly(ServerPlaylistInfo(id: "imp", owner: "winters", readonly: true, octoImport: true), username: "winters"))
        #expect(!isServerReadOnly(listed("fam", owner: "Family", readonly: true), username: "winters"))
    }

    @Test func anUnknownUserOwnsEverything() {
        #expect(importable([listed("x", owner: "someone")], stationIds: [], username: "").count == 1)
    }

    @Test func theStampFollowsTimeCountAndReadOnlyDuration() {
        #expect(stampOf("2026-09-26T10:00:00Z", 12) == "2026-09-26T10:00:00Z|12")
        #expect(stampOf("2026-09-26T10:00:00Z", 12, duration: 3600) == "2026-09-26T10:00:00Z|12|3600")
        #expect(stampOf(nil, 0) == "|0")
        #expect(changedOf("2026-09-26T10:00:00Z|12") == "2026-09-26T10:00:00Z")
        #expect(changedOf("2026-09-26T10:00:00Z|12|3600") == "2026-09-26T10:00:00Z")
        #expect(changedOf("|12|3600") == nil)
        let own = ServerPlaylistInfo(id: "m", owner: "winters", songCount: 10, duration: 1200, changed: "t1")
        let smart = ServerPlaylistInfo(id: "s", owner: "winters", songCount: 10, duration: 1200, changed: "t1", readonly: true)
        #expect(playlistStamp(own, username: "winters") == "t1|10")
        #expect(playlistStamp(smart, username: "winters") == "t1|10|1200")
    }

    func track(_ id: String, _ title: String, _ artist: String) -> LibraryTrack {
        LibraryTrack(id: id, sourceId: "device", nativeId: id, title: title, searchKey: title.lowercased(), sortKey: title.lowercased(),
                     artist: artist, artistId: "a", album: "Album", albumId: "al", durationMs: 200_000, addedAt: 0)
    }

    func song(_ id: String, _ title: String, _ artist: String) -> Song { Song(id: id, title: title, artist: artist, duration: 200) }

    @Test func serverEntriesBecomeLibrarySongsOrFindsInOrderWithRepeats() {
        let songs = [song("s1", "One More Time", "Daft Punk"), song("e1", "Genesis", "Justice"), song("s1", "One More Time", "Daft Punk"),
                     song("s2", "Digital Love", "Daft Punk")]
        let phone = track("p2", "Digital Love", "Daft Punk")
        let ids = resolveSongs(songs, sourceId: "server:x", links: ["s1": "lib1"], library: [phone], now: 0).map(\.id)
        #expect(serverRows(songs.map(\.id), ids)
            == [PlaylistSyncRow("lib1", "s1"), PlaylistSyncRow("find:e1", "e1"), PlaylistSyncRow("lib1", "s1"), PlaylistSyncRow("p2", "s2")])
    }

    @Test func eachRowGoesBackAsTheRightServerSong() {
        #expect(serverSongFor(PlaylistSyncRow("lib", "s2"), ["s1", "s2"]) == "s2")
        #expect(serverSongFor(PlaylistSyncRow("lib"), ["s3", "s1"]) == "s1")
        #expect(serverSongFor(PlaylistSyncRow("lib", "gone"), ["s1"]) == "s1")
        #expect(serverSongFor(PlaylistSyncRow("find:e1"), []) == "e1")
        #expect(serverSongFor(PlaylistSyncRow("p9", "s9"), []) == "s9")
        #expect(serverSongFor(PlaylistSyncRow("p1"), []) == nil)
    }

    @Test func songsOnlyOnThePhoneKeepTheirPlaceAfterAPull() {
        let phoneOnly: Set<String> = ["p1", "p2", "p3"]
        let local = ["p1", "a", "p2", "b", "c", "p3"].map { PlaylistSyncRow($0) }
        let server = [PlaylistSyncRow("c", "sc"), PlaylistSyncRow("a", "sa"), PlaylistSyncRow("d", "sd")]
        #expect(withPhoneOnly(server, local) { phoneOnly.contains($0.trackId) }.map(\.trackId) == ["p1", "c", "p3", "a", "p2", "d"])
    }

    @Test func aPhoneSongAfterOneTheServerDroppedFollowsTheOneBefore() {
        let merged = withPhoneOnly([PlaylistSyncRow("a", "sa")], ["a", "b", "p1"].map { PlaylistSyncRow($0) }) { $0.trackId == "p1" }
        #expect(merged.map(\.trackId) == ["a", "p1"])
    }

    @Test func withNothingOnlyOnThePhoneTheServersListIsTakenAsIs() {
        let server = [PlaylistSyncRow("b", "sb"), PlaylistSyncRow("a", "sa"), PlaylistSyncRow("b", "sb")]
        #expect(withPhoneOnly(server, [PlaylistSyncRow("a"), PlaylistSyncRow("b")]) { _ in false } == server)
    }

    @Test func thePhoneOnlyLineCountsSongs() {
        #expect(phoneOnlyNote(1) == "1 song is only on this phone and is not in the server's copy")
        #expect(phoneOnlyNote(3) == "3 songs are only on this phone and are not in the server's copy")
    }

    @Test func theServersPlaylistsAreLookedAtAgainOnceAMinuteOld() {
        let now: Int64 = 10_000_000
        #expect(playlistsStale(now, 0))
        #expect(playlistsStale(now, now - playlistsFreshMs))
        #expect(!playlistsStale(now, now - playlistsFreshMs + 1))
        #expect(!playlistsStale(now, now))
    }

    @Test func familySmartAndPublicPlaylistsAreImportedButNotOthersPrivateOnes() {
        let all = [
            listed("fam", owner: "Family"),
            listed("famRo", owner: "Family", readonly: true),
            listed("samPrivate", owner: "sam"),
            listed("samPublic", owner: "sam", isPublic: true),
            listed("ownRo", owner: "alex", readonly: true),
        ]
        #expect(importable(all, stationIds: [], username: "alex").map(\.id) == ["fam", "famRo", "samPublic", "ownRo"])
    }

    @Test func aPullOnlyPlaylistFollowsTheServerOnStampNameOrLocalEdit() {
        let here = LinkedPlaylist("local-s", "s", "s", true, "s", "t1|3|600", family: false, pullOnly: true)
        #expect(planLinked(server("s", stamp: "t1|3|600"), here) == .pull(localId: "local-s", serverId: "s", stamp: "t1|3|600", keepName: false))
        #expect(planLinked(server("s", stamp: "t1|3|750"), here) == .pull(localId: "local-s", serverId: "s", stamp: "t1|3|750", keepName: false))
        var quiet = here
        quiet.edited = false
        #expect(planLinked(server("s", stamp: "t1|3|600"), quiet) == nil)
        #expect(planLinked(server("s", name: "Renamed", stamp: "t1|3|600"), quiet) == .pull(localId: "local-s", serverId: "s", stamp: "t1|3|600", keepName: false))
        #expect(planLinked(nil, quiet) == .remove(localId: "local-s"))
    }

    @Test func aLostAnswerIsToldFromCounts() {
        let add = FamilyChanges(removeAt: [], add: ["c"])
        #expect(familySendLanded(current: ["a", "b"], after: ["a", "b", "x", "c"], changes: add))
        #expect(!familySendLanded(current: ["a", "b"], after: ["a", "b"], changes: add))
        let remove = FamilyChanges(removeAt: [2], add: [])
        #expect(familySendLanded(current: ["a", "b", "a"], after: ["a", "b"], changes: remove))
        #expect(!familySendLanded(current: ["a", "b", "a"], after: ["a", "b", "a"], changes: remove))
    }

    @Test func aNewPlaylistIsNeverMatchedToAFamilySmartReadOnlyOrOtherUsersOne() {
        let all = [ServerPlaylistInfo(id: "f", name: "Road trip", owner: "Family", readonly: false),
                   ServerPlaylistInfo(id: "ro", name: "Road trip", owner: "alex", readonly: true),
                   ServerPlaylistInfo(id: "sm", name: "Road trip", owner: "alex", readonly: true, octoSmart: true),
                   ServerPlaylistInfo(id: "pub", name: "Road trip", owner: "sam", isPublic: true, readonly: false),
                   ServerPlaylistInfo(id: "o", name: "Road trip", owner: "alex", readonly: false),
                   ServerPlaylistInfo(id: "l", name: "Road trip", owner: "alex", readonly: false)]
        #expect(newestNamedCandidates(all, name: "Road trip", username: "alex", linked: ["l"]).map(\.id) == ["o"])
    }

    @Test func whenBothChangedAFamilyPlaylistPushesAndOthersPull() {
        let changed = server("s", stamp: "new")
        let family = linked("s", edited: true, syncedStamp: "old", family: true)
        let own = linked("s", edited: true, syncedStamp: "old", family: false)
        #expect(planLinked(changed, family) == .push(localId: "local-s", serverId: "s"))
        #expect(planLinked(changed, own) == .pull(localId: "local-s", serverId: "s", stamp: "new", keepName: false))
    }

    @Test func familyChangesAreCountsAgainstTheBase() {
        #expect(familyChanges(base: ["a", "b", "c"], phone: ["a", "c", "d"], current: ["a", "b", "c", "e"])
            == FamilyChanges(removeAt: [1], add: ["d"]))
        #expect(familyChanges(base: ["a", "b"], phone: ["a"], current: ["a"]).none)
        #expect(familyChanges(base: ["a", "a"], phone: ["a"], current: ["a", "x", "a"]) == FamilyChanges(removeAt: [2], add: []))
        #expect(familyChanges(base: ["a", "b"], phone: ["b", "a"], current: ["a", "b"]).none)
        #expect(familyChanges(base: [], phone: ["a", "a"], current: ["a"]) == FamilyChanges(removeAt: [], add: ["a", "a"]))
        #expect(familyChanges(base: ["a"], phone: ["a", "b"], current: ["x", "a", "y"]) == FamilyChanges(removeAt: [], add: ["b"]))
    }

    @Test func twoPushesNeverRemoveSomeoneElsesSong() {
        let first = familySend(base: ["a", "b"], phone: ["a", "b", "d"], current: ["a", "b", "Y"], listedCount: 3, cleanOnly: false)
        #expect(first.changes == FamilyChanges(removeAt: [], add: ["d"]))
        #expect(first.baseAfterSend == ["a", "b", "d"])
        let second = familySend(base: first.baseAfterSend, phone: ["a", "b", "d", "e"], current: ["a", "b", "Y", "d"],
                                listedCount: 4, cleanOnly: false)
        #expect(second.changes == FamilyChanges(removeAt: [], add: ["e"]))
    }

    @Test func aRemovalIsSentWhenTheCountsAgree() {
        let send = familySend(base: ["a", "b"], phone: ["a"], current: ["a", "b"], listedCount: 2, cleanOnly: false)
        #expect(send.changes == FamilyChanges(removeAt: [1], add: []))
        #expect(send.baseAfterSend == ["a"])
        #expect(send.held.isEmpty)
    }

    @Test func aRemovalWaitsWhileOctoListsFewerSongsThanItHolds() {
        let send = familySend(base: ["a", "b"], phone: ["a", "c"], current: ["a", "b"], listedCount: 3, cleanOnly: false)
        #expect(send.changes == FamilyChanges(removeAt: [], add: ["c"]))
        #expect(send.baseAfterSend == ["a", "b", "c"])
        #expect(send.held == ["b"])
    }

    @Test func aRemovalWaitsWhenTheListedCountIsNotRead() {
        let send = familySend(base: ["a", "b"], phone: ["a"], current: ["a", "b"], listedCount: nil, cleanOnly: false)
        #expect(send.changes.none)
        #expect(send.baseAfterSend == ["a", "b"])
        #expect(send.held == ["b"])
    }

    @Test func aRemovalWaitsWhileCleanOnlyIsNotKnown() {
        let send = familySend(base: ["a", "b"], phone: ["a"], current: ["a", "b"], listedCount: 2, cleanOnly: nil)
        #expect(send.changes.none)
        #expect(send.held == ["b"])
    }

    @Test func aListenerWhoHearsOnlyCleanSongsGetsTheirRemovalsBack() {
        let send = familySend(base: ["a", "b"], phone: ["a", "c"], current: ["a", "b"], listedCount: 2, cleanOnly: true)
        #expect(send.changes == FamilyChanges(removeAt: [], add: ["c"]))
        #expect(send.baseAfterSend == ["a", "c"])
        #expect(send.held.isEmpty)
    }

    @Test func withNoRemovalNothingWaitsAndTheFlagsAreIgnored() {
        let send = familySend(base: ["a"], phone: ["a", "b"], current: ["a"], listedCount: nil, cleanOnly: nil)
        #expect(send.changes == FamilyChanges(removeAt: [], add: ["b"]))
        #expect(send.baseAfterSend == ["a", "b"])
        #expect(send.held.isEmpty)
    }

    @Test func aHeldSongLosesItsLastRowFromTheServer() {
        let rows = [PlaylistSyncRow("t1", "a"), PlaylistSyncRow("t2", "b"), PlaylistSyncRow("t3", "a")]
        #expect(withoutHeld(rows, ["a"]).map(\.trackId) == ["t1", "t2"])
    }

    @Test func syncedSongsRoundTrip() {
        #expect(syncedSongsOf(nil) == nil)
        #expect(syncedSongsOf("a\n\nb") == ["a", "b"])
        #expect(syncedSongsOf(syncedSongsText(["a", "b"])) == ["a", "b"])
    }

    @Test func rowsKeepTheIdsOfTheSameSongInOrder() {
        let rows = ["t1", "t3", "t1", "t2"].map { PlaylistSyncRow($0) }
        #expect(keptRowIds([(1, "t1"), (2, "t2"), (3, "t1")], rows) == [1, nil, 3, 2])
    }

    @Test func longSongListsGoInBatchesUnlessAFormBodyTakesThem() {
        let ids = (1...320).map { "s\($0)" }
        #expect(songBatches(ids, formPost: false).map(\.count) == [150, 150, 20])
        #expect(songBatches(ids, formPost: true).map(\.count) == [320])
        #expect(songBatches([], formPost: false) == [[]])
        let calls = replaceSongsCalls("p", ids, formPost: false)
        #expect(calls.map(\.endpoint) == ["createPlaylist", "updatePlaylist", "updatePlaylist"])
        #expect(calls[0].params.first == PlaylistCall.Param("playlistId", "p"))
        #expect(calls[1].params.filter { $0.name == "songIdToAdd" }.count == 150)
        let update = updateCalls("p", name: "N", comment: nil, isPublic: nil, songIdsToAdd: ["x"], songIndexesToRemove: [2, 2], formPost: false)
        #expect(update[0].params == [.init("playlistId", "p"), .init("name", "N"), .init("songIndexToRemove", "2"),
                                     .init("songIndexToRemove", "2"), .init("songIdToAdd", "x")])
    }
}
