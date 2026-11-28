import Foundation
import Testing
@testable import OctoKit

/// A temp folder for one catalog, removed after its test.
private struct MarkFolder {
    let url: URL

    init() throws {
        url = FileManager.default.temporaryDirectory.appendingPathComponent("sync-marks-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    }

    var catalog: String { url.appendingPathComponent("catalog.sqlite").path }
    var aside: String { url.appendingPathComponent("catalog-unreadable.sqlite").path }

    func remove() { try? FileManager.default.removeItem(at: url) }
    func names() -> Set<String> { Set((try? FileManager.default.contentsOfDirectory(atPath: url.path)) ?? []) }

    /// 8 KB that is no database, at the catalog's path.
    func writeGarbage() throws {
        try Data((0..<8_192).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ 7) }).write(to: URL(fileURLWithPath: catalog))
    }
}

extension CatalogStore {
    /// Runs SQL on the catalog's own connection, for a failure a test forces.
    func runMarkTestSQL(_ sql: String) throws { try db.execute(sql) }
}

/// What the catalog and a server agreed on lives in the catalog: a new catalog holds none, an
/// older build's records are taken in once, and every change lands whole.
@Suite struct SyncMarksTests {
    static let nowMs: Int64 = 1_732_700_000_000

    private static func addStars(_ store: CatalogStore, _ prefix: String, _ count: Int) async throws {
        for index in 0..<count {
            try await store.updateMark(kind: .syncedStars, owner: "acc") { $0.union(["\(prefix)\(index)"]) }
        }
    }

    // Red when a fresh catalog answers any mark.
    @Test func aFreshCatalogHoldsNoMark() async throws {
        let store = try CatalogStore(path: ":memory:")
        for kind in MarkKind.allCases {
            #expect(try await store.syncMarks(kind, owner: "acc").isEmpty, "\(kind)")
            #expect(try await store.syncMarks(kind, owner: "").isEmpty, "\(kind)")
        }
        #expect(try await store.count(sql: "SELECT COUNT(*) FROM sync_mark") == 0)
    }

    // Red when the old synced stars outlive a damaged catalog, so the first sync of the fresh one
    // unstars every server star.
    @Test func aStartOverDropsTheOldRecordsSoTheFirstSyncOnlyAdds() async throws {
        let folder = try MarkFolder()
        defer { folder.remove() }
        try folder.writeGarbage()
        let legacy = LegacyMarks(sets: [MarkKey(kind: .syncedStars, owner: "acc"): ["sa", "sb", "sc"],
                                        MarkKey(kind: .syncedRatings, owner: "acc"): ["4 sa"]])
        let opened = try CatalogStore.open(path: folder.catalog, legacy: legacy, nowMs: Self.nowMs)
        #expect(opened.result == .unreadable)
        let synced = try await opened.store.syncMarks(.syncedStars, owner: "acc")
        #expect(synced.isEmpty)
        let copies = ["a", "b", "c"].map { ServerCopy(trackId: $0, serverId: "s\($0)") }
        let plan = reconcileStars(copies, liked: [], starred: ["sa", "sb", "sc"], synced: synced)
        #expect(plan.like == ["a", "b", "c"])
        #expect(plan.unstar.isEmpty && plan.unlike.isEmpty)
        let agreed = decodeRatings(try await opened.store.syncMarks(.syncedRatings, owner: "acc"))
        let rated = reconcileRatings([RatingCopy(trackId: "a", serverId: "sa", rating: 4)], local: [:], synced: agreed)
        #expect(rated.adopt == ["a": 4])
        #expect(rated.send.isEmpty)
    }

    // Red when an older build's records are not taken into a file that held a library, or taking
    // them in twice changes the rows.
    @Test func anOlderBuildsRecordsAreTakenInOnceAndTwiceGivesTheSameRows() async throws {
        let folder = try MarkFolder()
        defer { folder.remove() }
        let first = try CatalogStore.open(path: folder.catalog, legacy: .none, nowMs: Self.nowMs)
        try await first.store.updateMark(kind: .syncedStars, owner: "acc") { _ in ["old"] }
        try await first.store.updateMark(kind: .copyOf, owner: "server:x") { _ in ["acc-old"] }
        let catalogSent = encodeSent(["q": SentPlays(recent: [2]), "r": SentPlays(recent: [3])])
        try await first.store.updateMark(kind: .sentPlays, owner: "acc") { _ in catalogSent }
        await first.store.closeFile()
        let legacySent = encodeSent(["p": SentPlays(recent: [1]), "q": SentPlays(recent: [2])])
        let legacy = LegacyMarks(sets: [MarkKey(kind: .syncedStars, owner: "acc"): ["a", "b"],
                                        MarkKey(kind: .copyOf, owner: "server:x"): ["acc"],
                                        MarkKey(kind: .syncedAt, owner: "acc"): ["1700"],
                                        MarkKey(kind: .sentPlays, owner: "acc"): legacySent])
        for _ in 0..<2 {
            let again = try CatalogStore.open(path: folder.catalog, legacy: legacy, nowMs: Self.nowMs)
            let store = again.store
            #expect(try await store.syncMarks(.syncedStars, owner: "acc") == ["a", "b"])
            #expect(try await store.syncMarks(.copyOf, owner: "server:x") == ["acc"])
            #expect(try await store.syncMarks(.syncedAt, owner: "acc") == ["1700"])
            #expect(try await store.sentPlays(owner: "acc") == ["p": SentPlays(recent: [1]), "q": SentPlays(recent: [2]),
                                                               "r": SentPlays(recent: [3])])
            #expect(try await store.count(sql: "SELECT COUNT(*) FROM sync_mark") == 7)
            #expect(await store.missedColumns.isEmpty)
            await store.closeFile()
        }
    }

    // Red when a source's copy record outlives its rows, or goes in a step of its own.
    @Test func removingASourceTakesItsCopyRecordInTheSameStep() async throws {
        let store = try CatalogStore(path: ":memory:")
        let source = "server:music.example"
        try await store.insertSourceRows(tracks: [SourceTrack(id: "\(source):t1", sourceId: source, nativeId: "t1", title: "",
                                                              searchKey: "", sortKey: "", artist: "", artistId: "", album: "",
                                                              albumId: "", durationMs: 0, addedAt: 0)])
        try await store.updateMark(kind: .copyOf, owner: source) { _ in ["acc"] }
        try await store.updateMark(kind: .copyOf, owner: "server:other") { _ in ["acc2"] }
        try await store.runMarkTestSQL("CREATE TEMP TRIGGER stop_mark_delete BEFORE DELETE ON sync_mark BEGIN SELECT RAISE(ABORT, 'stopped'); END")
        await #expect(throws: (any Error).self) { try await store.deleteSource(source) }
        #expect(try await store.sourceIds() == [source], "a failure after the rows leaves the rows")
        #expect(try await store.syncMarks(.copyOf, owner: source) == ["acc"], "and the record")
        try await store.runMarkTestSQL("DROP TRIGGER stop_mark_delete")
        try await store.deleteSource(source)
        #expect(try await store.sourceIds().isEmpty)
        #expect(try await store.syncMarks(.copyOf, owner: source).isEmpty)
        #expect(try await store.syncMarks(.copyOf, owner: "server:other") == ["acc2"])
    }

    // Red when forgetting one account leaves its marks or takes another's.
    @Test func forgettingAnAccountForgetsItsMarksAndNothingElse() async throws {
        let store = try CatalogStore(path: ":memory:")
        try await store.updateMark(kind: .syncedStars, owner: "acc") { _ in ["a"] }
        try await store.updateMark(kind: .syncedRatings, owner: "acc") { _ in ["4 a"] }
        try await store.updateMark(kind: .syncedStars, owner: "other") { _ in ["b"] }
        try await store.updateMark(kind: .copyOf, owner: "server:x") { _ in ["acc"] }
        try await store.forgetMarks(owner: "acc")
        #expect(try await store.syncMarks(.syncedStars, owner: "acc").isEmpty)
        #expect(try await store.syncMarks(.syncedRatings, owner: "acc").isEmpty)
        #expect(try await store.syncMarks(.syncedStars, owner: "other") == ["b"])
        #expect(try await store.syncMarks(.copyOf, owner: "server:x") == ["acc"])
        try await store.updateMark(kind: .syncedAt, owner: "acc") { _ in ["1"] }
        try await store.updateMark(kind: .syncedStars, owner: "acc") { _ in ["a"] }
        try await store.forgetMarks(owner: "acc", kinds: [.syncedAt])
        #expect(try await store.syncMarks(.syncedAt, owner: "acc").isEmpty)
        #expect(try await store.syncMarks(.syncedStars, owner: "acc") == ["a"])
    }

    // Red when the started-over steps do not clear one at a time: the open clears `files`, the notice
    // clears the rest, and a later open knows no start-over.
    @Test func theStartedOverStepsClearOneAtATime() async throws {
        let folder = try MarkFolder()
        defer { folder.remove() }
        try folder.writeGarbage()
        let opened = try CatalogStore.open(path: folder.catalog, legacy: .none, nowMs: Self.nowMs)
        #expect(try await opened.store.syncMarks(.startedOver, owner: "") == ["told", "no_downloads"])
        try await opened.store.toldStartedOver()
        #expect(try await opened.store.syncMarks(.startedOver, owner: "").isEmpty)
        await opened.store.closeFile()
        let later = try CatalogStore.open(path: folder.catalog, legacy: .none, nowMs: Self.nowMs)
        #expect(!later.told && !later.heldDownloads)
    }

    // Red when a folder that is not a set-aside downloads folder is taken for one, or the reverse.
    @Test func lostDownloadFoldersAreKnownByName() {
        #expect(isLostDownloadFolder("Octo-lost-1732700000000"))
        for name in ["Octo", "Octo-lost-", "Octo-lost-12a", ".removed", "loops", "octo-lost-1", "Octo-lost-1 "] {
            #expect(!isLostDownloadFolder(name), "\(name)")
        }
    }

    // Red when a change reads in one call and writes in another: one of the two changes is lost.
    @Test func twoTasksChangingOneMarkLoseNothing() async throws {
        let store = try CatalogStore(path: ":memory:")
        let first = Task.detached { try await Self.addStars(store, "a", 100) }
        let second = Task.detached { try await Self.addStars(store, "b", 100) }
        try await first.value
        try await second.value
        #expect(try await store.syncMarks(.syncedStars, owner: "acc").count == 200)
    }

    @Test func aSendFinishedWhileTheCopyFoldsKeepsBoth() async throws {
        let store = try CatalogStore(path: ":memory:")
        let start = encodeSent(["q": SentPlays(recent: [5])])
        try await store.updateMark(kind: .sentPlays, owner: "acc") { _ in start }
        let sends = Task.detached {
            for index in 0..<50 {
                try await store.updateMark(kind: .sentPlays, owner: "acc") { encodeSent(decodeSent($0).plusSent("p", Int64(1_000_000 + index))) }
            }
        }
        let folds = Task.detached {
            for _ in 0..<50 {
                try await store.updateMark(kind: .sentPlays, owner: "acc") { encodeSent(decodeSent($0).foldedInto(["p": nil, "q": 10])) }
            }
        }
        try await sends.value
        try await folds.value
        let sent = try await store.sentPlays(owner: "acc")
        #expect(sent["p"]?.recent.count == 50)
        #expect(sent["q"] == SentPlays(folded: 1, recent: []))
    }

    // Red when a sent mark is added for a play the catalog holds no row of.
    @Test func aSentMarkNeedsThePlaysOwnRow() async throws {
        let store = try CatalogStore(path: ":memory:")
        try await store.addPlay(PlayEvent(trackId: "t", relinkKey: "", startedAt: 1_000, playedMs: 1, durationMs: 2))
        try await store.updateMark(kind: .syncedStars, owner: "acc") { _ in ["x"] }
        try await store.addSentPlay(owner: "acc", serverId: "s1", startedAt: 1_000)
        #expect(try await store.sentPlays(owner: "acc") == ["s1": SentPlays(recent: [1_000])])
        try await store.addSentPlay(owner: "acc", serverId: "s2", startedAt: 2_000)
        #expect(try await store.sentPlays(owner: "acc") == ["s1": SentPlays(recent: [1_000])])
        #expect(try await store.syncMarks(.syncedStars, owner: "acc") == ["x"])
    }

    // Red when the sent marks read beside the plays are not the ones committed before that read.
    @Test func theSentMarksReadBesideThePlaysAreTheOnesCommittedBefore() async throws {
        let store = try CatalogStore(path: ":memory:")
        try await store.addPlay(PlayEvent(trackId: "t", relinkKey: "", startedAt: 1_000, playedMs: 1, durationMs: 2))
        try await store.addSentPlay(owner: "acc", serverId: "s1", startedAt: 1_000)
        let read: @Sendable (CatalogStore) async throws -> ([String: SentPlays], Int) = { store in
            (try await store.sentPlays(owner: "acc"), try await store.count(sql: "SELECT COUNT(*) FROM play_event"))
        }
        let (sent, plays) = try await read(store)
        #expect(sent == ["s1": SentPlays(recent: [1_000])])
        #expect(plays == 1)
    }

    // Red when the old ratings key is handed in while it still equals its companion, or left out once
    // an older build changed it.
    @Test func theRatingsMirrorIsHandedInOnlyWhenAnOlderBuildChangedIt() {
        #expect(ratingsHandedIn(["4 a"], companion: ["4 a"]) == nil)
        #expect(ratingsHandedIn(["4 a"], companion: ["3 a"]) == ["4 a"])
        #expect(ratingsHandedIn(["4 a"], companion: nil) == ["4 a"])
        #expect(ratingsMirrorCompanion == "synced_ratings_mirror")
    }

    // Red when the set-aside files go before 30 days, or stay past them.
    @Test func theAsideSetIsKept30Days() {
        let moved = Date(timeIntervalSince1970: 1_732_700_000)
        #expect(asideSetExpired(modified: moved, now: moved.addingTimeInterval(30 * 86_400)))
        #expect(!asideSetExpired(modified: moved, now: moved.addingTimeInterval(30 * 86_400 - 1)))
    }

    // Red when a folder of pieces and inner folders counts as holding downloads, or one with a
    // finished file does not.
    @Test func aFolderHoldsDownloadsWhenAnyTopFileIsNotAPiece() {
        #expect(holdsFinishedDownloads([(name: "a.m4a", isFile: true)]))
        #expect(!holdsFinishedDownloads([(name: "a.m4a.part", isFile: true)]))
        #expect(!holdsFinishedDownloads([(name: ".removed", isFile: false), (name: "loops", isFile: false)]))
        #expect(!holdsFinishedDownloads([]))
    }

    // Red when a moved UserDefaults key is missing from the names or read under another one.
    @Test func theOlderBuildsKeysAreKnownByName() {
        let moved: [String: MarkKey] = [
            "server_sync.synced_at@acc": MarkKey(kind: .syncedAt, owner: "acc"),
            "server_sync.songs@acc": MarkKey(kind: .songs, owner: "acc"),
            "server_sync.albums@acc": MarkKey(kind: .albums, owner: "acc"),
            "server_sync.rows_version@acc": MarkKey(kind: .rowsVersion, owner: "acc"),
            "server_sync.source_id@acc": MarkKey(kind: .sourceId, owner: "acc"),
            "server_sync.copy_of@server:x": MarkKey(kind: .copyOf, owner: "server:x"),
            "server_sync.library_server": MarkKey(kind: .libraryServer, owner: ""),
            "listening.synced_stars@user@host": MarkKey(kind: .syncedStars, owner: "user@host"),
            "listening.synced_ratings@acc": MarkKey(kind: .syncedRatings, owner: "acc"),
            "listening.sent_plays@acc": MarkKey(kind: .sentPlays, owner: "acc"),
            "favourite_stars.synced_albums@acc": MarkKey(kind: .syncedAlbums, owner: "acc"),
            "favourite_stars.synced_artists@acc": MarkKey(kind: .syncedArtists, owner: "acc"),
        ]
        for (key, mark) in moved { #expect(legacyMarkKey(key) == mark, "\(key)") }
        for key in ["server_sync.music_folder@acc", "listening.pending_plays@acc", "listening.synced_ratings_mirror@acc",
                    "server_sync.library_server@acc", "server_sync.synced_at", "server_sync.synced_at@", "other.synced_stars@acc",
                    "synced_stars@acc", "playlist_sync.new_on_server"] {
            #expect(legacyMarkKey(key) == nil, "\(key)")
        }
    }

    @Test func theMirrorStaysUnlessTheLibraryStartedOver() {
        let keys = ["server_sync.synced_at@acc", "server_sync.songs@acc", "server_sync.albums@acc", "server_sync.rows_version@acc",
                    "server_sync.source_id@acc", "server_sync.copy_of@server:x", "server_sync.library_server",
                    "server_sync.music_folder@acc", "listening.synced_stars@acc", "listening.synced_ratings@acc",
                    "listening.synced_ratings_mirror@acc", "listening.sent_plays@acc", "listening.pending_plays@acc",
                    "favourite_stars.synced_albums@acc", "favourite_stars.synced_artists@acc", "playlist_sync.new_on_server"]
        let always: Set<String> = ["server_sync.synced_at@acc", "server_sync.songs@acc", "server_sync.albums@acc",
                                   "server_sync.rows_version@acc", "server_sync.source_id@acc", "server_sync.copy_of@server:x",
                                   "server_sync.library_server", "listening.synced_stars@acc", "listening.sent_plays@acc",
                                   "favourite_stars.synced_albums@acc", "favourite_stars.synced_artists@acc"]
        #expect(Set(legacyKeysToRemove(keys, startedOver: false)) == always)
        #expect(Set(legacyKeysToRemove(keys, startedOver: true)) == always.union(["listening.synced_ratings@acc",
                                                                                   "listening.synced_ratings_mirror@acc"]))
        #expect(legacyKeysToRemove(keys, startedOver: true) == legacyKeysToRemove(keys, startedOver: true).sorted())
    }

    @Test func theSweepDeletesLostFoldersAndAMonthOldAside() throws {
        let folder = try MarkFolder()
        defer { folder.remove() }
        let manager = FileManager.default
        for name in ["Octo", "Octo-lost-1732700000000", "Octo-lost-12a"] {
            try manager.createDirectory(at: folder.url.appendingPathComponent(name), withIntermediateDirectories: true)
        }
        try Data([1]).write(to: URL(fileURLWithPath: folder.catalog))
        for end in ["", "-wal", "-shm"] { try Data([1]).write(to: URL(fileURLWithPath: folder.aside + end)) }
        let now = Date(timeIntervalSince1970: 1_732_700_000)
        try manager.setAttributes([.modificationDate: now.addingTimeInterval(-29 * 86_400)], ofItemAtPath: folder.aside)
        sweepSetAside(catalogPath: folder.catalog, now: now)
        #expect(folder.names() == ["Octo", "Octo-lost-12a", "catalog.sqlite", "catalog-unreadable.sqlite",
                                   "catalog-unreadable.sqlite-wal", "catalog-unreadable.sqlite-shm"])
        try manager.setAttributes([.modificationDate: now.addingTimeInterval(-30 * 86_400)], ofItemAtPath: folder.aside)
        sweepSetAside(catalogPath: folder.catalog, now: now)
        #expect(folder.names() == ["Octo", "Octo-lost-12a", "catalog.sqlite"])
    }
}
