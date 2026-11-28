import Foundation
import Testing
@testable import OctoKit

/// The statement cache keeps the statements used last, never lets go of one running, never keeps
/// the long id lookups, and a column a query lacks reads as empty instead of stopping the app.
@Suite struct StatementCacheTests {
    /// A database in memory with one table of the numbers 1 to `count`.
    private func numbers(_ count: Int) throws -> SQLiteDatabase {
        let db = try SQLiteDatabase(path: ":memory:")
        try db.execute("CREATE TABLE n (x INTEGER NOT NULL)")
        let rows: [[any SQLBindable]] = (1...count).map { [$0] }
        try db.runEach("INSERT INTO n (x) VALUES (?)", rows)
        return db
    }

    // Fails without the limit because 300 short statements stay kept (revert: `trim()` never runs,
    // `if false && statements.count > Self.keptStatements`, and the call in `take` removed).
    @Test func theCacheKeepsAtMost128Statements() throws {
        let db = try numbers(300)
        for length in 1...300 {
            _ = try db.query("SELECT x FROM n WHERE x IN (\(marks(length)))", Array(1...length)) { $0.int("x") }
            #expect(db.cachedStatementCount <= 128, "after \(length) values")
        }
        for value in 1...300 {
            _ = try db.scalar("SELECT x + \(value) FROM n WHERE x = ?", [1])
        }
        #expect(db.cachedStatementCount == 128)
    }

    // Fails when a statement over 100 values is kept (revert: `let keep = statements[sql] == nil`).
    @Test func aStatementOver100ValuesIsUsedOnceAndLetGo() throws {
        let db = try numbers(200)
        _ = try db.scalar("SELECT COUNT(*) FROM n")
        let before = db.cachedStatementCount
        let ids = Array(1...150)
        for _ in 0..<2 {
            let found = try db.query("SELECT x FROM n WHERE x IN (\(marks(150))) ORDER BY x", ids) { $0.int("x") }
            #expect(found == ids)
            #expect(db.cachedStatementCount == before)
        }
        _ = try db.query("SELECT x FROM n WHERE x IN (\(marks(100)))", Array(1...100)) { $0.int("x") }
        #expect(db.cachedStatementCount == before + 1, "100 values is still kept")
    }

    // Fails without the move to newest because the hot statement is the oldest kept and goes
    // first (revert: drop `kept.lastUse = useClock` in `take`).
    @Test func aStatementUsedOftenStaysWhileOthersComeAndGo() throws {
        let db = try numbers(1)
        let hot = "SELECT x FROM n WHERE x = ?"
        _ = try db.scalar(hot, [1])
        let kept = try #require(db.keptStatement(hot))
        for value in 0..<400 {
            _ = try db.scalar("SELECT x + \(value) FROM n")
            if value % 10 == 0 { _ = try db.scalar(hot, [1]) }
        }
        #expect(db.keptStatement(hot) === kept)
    }

    // Fails without the in-use check because the outer statement, used longest ago, is let go
    // while its rows are read (revert: `where statement.lastUse < ...` without `statement.inUse == 0 &&`).
    @Test func aStatementRunningIsNeverLetGo() throws {
        let db = try numbers(50)
        var seen: [Int] = []
        var inner = 0
        let doubled = try db.query("SELECT x FROM n ORDER BY x") { row -> Int in
            let x = row.int("x")
            for _ in 0..<4 {
                inner += 1
                _ = try db.scalar("SELECT x + \(inner) FROM n WHERE x = ?", [x])
            }
            #expect(db.keptStatement("SELECT x FROM n ORDER BY x") != nil)
            seen.append(x)
            return x * 2
        }
        #expect(inner == 200)
        #expect(seen == Array(1...50))
        #expect(doubled == (1...50).map { $0 * 2 })
        #expect(db.cachedStatementCount <= 128)
    }

    // Pins that no row type's insert binds more values than the cache keeps.
    @Test func everyRowTypeBindsNoMoreThan100Values() {
        let columns: [(String, Int)] = [
            ("LibraryTrack", LibraryTrack.columns.count), ("LibraryAlbum", LibraryAlbum.columns.count),
            ("LibraryArtist", LibraryArtist.columns.count), ("SourceTrack", SourceTrack.columns.count),
            ("SourceAlbum", SourceAlbum.columns.count), ("SourceArtist", SourceArtist.columns.count),
            ("LikedTrack", LikedTrack.columns.count), ("TrackRating", TrackRating.columns.count),
            ("PlayEvent", PlayEvent.columns.count), ("PlaylistRow", PlaylistRow.columns.count),
            ("PlaylistItem", PlaylistItem.columns.count), ("QueueItemRow", QueueItemRow.columns.count),
            ("QueueStateRow", QueueStateRow.columns.count), ("OnlineSong", OnlineSong.columns.count),
            ("LikedAlbumRow", LikedAlbumRow.columns.count), ("LikedArtistRow", LikedArtistRow.columns.count),
            ("PinnedItem", PinnedItem.columns.count), ("KeptDownload", KeptDownload.columns.count),
            ("FileTagsRow", FileTagsRow.columns.count),
        ]
        for (name, count) in columns { #expect(count <= 100, "\(name) binds \(count) values") }
    }

    // Fails without the change because `SQLRow.index` stops the app (revert: `guard let index = statement.column(name)
    // else { preconditionFailure("no column \(name)") }`).
    @Test func aColumnTheQueryLacksReadsAsEmptyAndIsNoted() throws {
        let db = try SQLiteDatabase(path: ":memory:")
        let read = try db.query("SELECT 1 AS a") { row in
            (row.int("b"), row.string("b"), row.optionalString("b"), row.bool("b"), row.optionalInt64("b"), row.int("a"))
        }
        let first = try #require(read.first)
        #expect(first.0 == 0)
        #expect(first.1 == "")
        #expect(first.2 == nil)
        #expect(first.3 == false)
        #expect(first.4 == nil)
        #expect(first.5 == 1)
        #expect(db.missedColumns == ["b in: SELECT 1 AS a"])
    }

    // New readout: fails when the cache or a miss does not tell it.
    @Test func theReadoutFollowsTheCacheAndTheMisses() throws {
        let db = try numbers(1)
        let box = CatalogReadoutBox()
        db.readout = box
        for value in 0..<200 { _ = try db.scalar("SELECT x + \(value) FROM n") }
        _ = try db.query("SELECT 1 AS a") { $0.int("b") }
        let counts = try #require(box.read())
        #expect(counts.statements == db.cachedStatementCount)
        #expect(counts.missedColumns == 1)
    }
}
