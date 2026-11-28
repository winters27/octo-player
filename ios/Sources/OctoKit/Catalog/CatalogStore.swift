import Foundation

/// What changed in the library database, so pages reading it can read again.
public struct CatalogChange: OptionSet, Sendable, Hashable {
    public let rawValue: Int
    public init(rawValue: Int) { self.rawValue = rawValue }

    /// The merged library: songs, albums, artists, and what follows them.
    public static let library = CatalogChange(rawValue: 1 << 0)
    public static let likes = CatalogChange(rawValue: 1 << 1)
    public static let ratings = CatalogChange(rawValue: 1 << 2)
    public static let plays = CatalogChange(rawValue: 1 << 3)
    public static let playlists = CatalogChange(rawValue: 1 << 4)
    /// Songs found online and their downloads.
    public static let finds = CatalogChange(rawValue: 1 << 5)
    /// Favorite albums and artists.
    public static let favorites = CatalogChange(rawValue: 1 << 6)
    public static let pins = CatalogChange(rawValue: 1 << 7)
    /// Songs kept on the phone as files.
    public static let downloads = CatalogChange(rawValue: 1 << 8)
    public static let queue = CatalogChange(rawValue: 1 << 9)
    /// What each source has (the copies behind the library).
    public static let sources = CatalogChange(rawValue: 1 << 10)

    public static let all = CatalogChange(rawValue: (1 << 11) - 1)
}

/// The library database: what each source has, the library merged from them, and everything the
/// listener made. One actor owns the connection, so every read and write runs one at a time.
public actor CatalogStore {
    let db: SQLiteDatabase
    private var listeners: [UUID: @Sendable (CatalogChange) -> Void] = [:]
    private var pending: CatalogChange = []
    private var batching = 0

    /// Opens (or makes) the database at `path`; ":memory:" keeps it in memory, for tests.
    public init(path: String) throws {
        db = try SQLiteDatabase(path: path)
        try Schema.open(db)
    }

    /// Takes over a database `open` has set up.
    init(opened db: sending SQLiteDatabase) {
        self.db = db
    }

    /// Lets go of the file, for tests that open it again.
    func closeFile() { db.close() }

    /// Columns reads asked for that their queries do not answer, for tests to find none.
    var missedColumns: Set<String> { db.missedColumns }

    /// The database file in the app's support folder.
    public static func defaultPath() -> String {
        let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appendingPathComponent("catalog.sqlite").path
    }

    /// Calls `listener` (on any thread) after each change. Answers a token for `stopListening`.
    @discardableResult
    public func listen(_ listener: @escaping @Sendable (CatalogChange) -> Void) -> UUID {
        let id = UUID()
        listeners[id] = listener
        return id
    }

    public func stopListening(_ id: UUID) { listeners[id] = nil }

    /// Tells the listeners, or keeps it until the batch running ends.
    func changed(_ change: CatalogChange) {
        guard !change.isEmpty else { return }
        if batching > 0 {
            pending.formUnion(change)
            return
        }
        for listener in listeners.values { listener(change) }
    }

    /// Runs `body` in one transaction and tells the listeners once, at the end.
    func batch<T>(_ body: () throws -> T) throws -> T {
        batching += 1
        defer {
            batching -= 1
            if batching == 0 {
                let change = pending
                pending = []
                changed(change)
            }
        }
        return try db.transaction(body)
    }

    // MARK: Raw reads

    /// Library songs from any query that answers the song table's columns, with an extra text
    /// column `heading` read when the query has one. For list orders built as SQL.
    public func tracks(sql: String, args: [String] = []) throws -> [(track: LibraryTrack, heading: String?)] {
        try db.query(sql, args) { row in (LibraryTrack(row: row), row.has("heading") ? row.optionalString("heading") : nil) }
    }

    /// Library albums from any query that answers the album table's columns, with `heading` as
    /// for `tracks(sql:args:)`.
    public func albums(sql: String, args: [String] = []) throws -> [(album: LibraryAlbum, heading: String?)] {
        try db.query(sql, args) { row in (LibraryAlbum(row: row), row.has("heading") ? row.optionalString("heading") : nil) }
    }

    /// Library artists from any query that answers the artist table's columns, with `heading` as
    /// for `tracks(sql:args:)`.
    public func artists(sql: String, args: [String] = []) throws -> [(artist: LibraryArtist, heading: String?)] {
        try db.query(sql, args) { row in (LibraryArtist(row: row), row.has("heading") ? row.optionalString("heading") : nil) }
    }

    /// Text from a query's first column, such as ids.
    public func strings(sql: String, args: [String] = []) throws -> [String] {
        try db.strings(sql, args)
    }

    /// One number a query answers, such as a count.
    public func count(sql: String, args: [String] = []) throws -> Int {
        Int(try db.scalar(sql, args))
    }
}

/// How many ids go in one lookup, well under what one query can take.
let lookupChunk = 900

/// `?, ?, ?` for a list of values.
func marks(_ count: Int) -> String { Array(repeating: "?", count: count).joined(separator: ", ") }

extension Array {
    /// The list cut into runs of at most `size`.
    func catalogChunks(_ size: Int) -> [ArraySlice<Element>] {
        stride(from: 0, to: count, by: size).map { self[$0..<Swift.min($0 + size, count)] }
    }
}

// MARK: Opening the app's catalog

/// The library database opened for the app, and what the open found.
public struct OpenedCatalog: Sendable {
    public let store: CatalogStore
    /// The started-over notice is still to be shown.
    public let told: Bool
    /// The downloads folder set aside with a library that started over held finished downloads.
    public let heldDownloads: Bool
    /// `ok`, or `unreadable` or `empty` when this open set the file aside.
    public let result: CatalogOpenResult
    /// The set-aside files together, in KB, when this open set them aside.
    public let setAsideKB: Int?
    /// SQLite's primary code for why this open set the file aside; 0 otherwise.
    public let code: Int32

    public init(store: CatalogStore, told: Bool = false, heldDownloads: Bool = false, result: CatalogOpenResult = .ok,
                setAsideKB: Int? = nil, code: Int32 = 0) {
        self.store = store
        self.told = told
        self.heldDownloads = heldDownloads
        self.result = result
        self.setAsideKB = setAsideKB
        self.code = code
    }
}

/// Why an open set the file aside, and how much it moved.
struct CatalogAside {
    let result: CatalogOpenResult
    let code: Int32
    let kb: Int
}

/// The stop a test asks for right after the downloads folder's rename.
struct StoppedForTest: Error {}

extension CatalogStore {
    /// Opens the app's library database at `path`, before anything reads it:
    /// - a file a newer Octo saved throws `NewerCatalogFile` and stays exactly as it was;
    /// - a file SQLite cannot read, or an empty one, is set aside with its `-wal` and `-shm` (dated
    ///   now, for the sweep), and a fresh one opened in its place knows it started over; its
    ///   downloads folder goes aside too, before this answers;
    /// - anything else that stops it throws `CatalogUnavailable`, to be tried again.
    /// Nothing else is thrown. The records an older build kept outside the catalog (`legacy`) are
    /// taken in once, only into a file that held a library before and did not start over.
    public static func open(path: String, legacy: LegacyMarks,
                            nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) throws -> OpenedCatalog {
        try open(path: path, legacy: legacy, nowMs: nowMs, stopAfterRename: false) { _ in }
    }

    /// The `-wal` beside `path`, in KB, or nil when there is none.
    public static func walKB(path: String) -> Int? {
        CatalogFiles(path).size(path + "-wal").map { Int(($0 + 1023) / 1024) }
    }

    /// `open`, with `note` hearing each step (the version look, the set-up), and a stop right after
    /// the downloads folder's rename, for tests.
    static func open(path: String, legacy: LegacyMarks, nowMs: Int64, stopAfterRename: Bool,
                     note: (String) -> Void) throws -> OpenedCatalog {
        let files = CatalogFiles(path)
        var aside: CatalogAside?
        if let size = files.size(files.main) {
            if size == 0 {
                // A finished open never leaves the file empty, so an empty one lost its rows.
                aside = CatalogAside(result: .empty, code: 0, kb: try files.setAside(nowMs: nowMs))
            } else {
                do {
                    return try openFile(files, legacy: legacy, aside: nil, nowMs: nowMs, stopAfterRename: stopAfterRename, note: note)
                } catch {
                    switch CatalogOpenPolicy.classify(error) {
                    case .newer: throw error
                    case .unavailable: throw CatalogUnavailable(code: CatalogOpenPolicy.code(of: error))
                    case .unreadable:
                        let code = CatalogOpenPolicy.code(of: error)
                        aside = CatalogAside(result: .unreadable, code: code, kb: try files.setAside(nowMs: nowMs))
                    }
                }
            }
        }
        do {
            return try openFile(files, legacy: legacy, aside: aside, nowMs: nowMs, stopAfterRename: stopAfterRename, note: note)
        } catch {
            // No main file is left here, so nothing can be newer or set aside again.
            throw CatalogUnavailable(code: CatalogOpenPolicy.code(of: error))
        }
    }

    private static func openFile(_ files: CatalogFiles, legacy: LegacyMarks, aside: CatalogAside?, nowMs: Int64,
                                 stopAfterRename: Bool, note: (String) -> Void) throws -> OpenedCatalog {
        if let size = files.size(files.main), size > 0 { try lookAtVersion(files, note: note) }
        // A fresh file beside a set-aside one is a library that started over, also one whose fresh
        // file was never made (a crash or a full disk between the move and an open).
        let startedOver = files.exists(files.asideMain)
        note("init")
        let db = try SQLiteDatabase(path: files.main)
        let steps: Set<String>
        do {
            try Schema.open(db) { found in
                if found == 0 {
                    if startedOver { try writeMarks(db, .startedOver, "", [StartedOverStep.files, StartedOverStep.told]) }
                } else if try readMarks(db, .startedOver, "").isEmpty {
                    try adopt(legacy, into: db)
                }
            }
            try setDownloadsAside(db, files: files, nowMs: nowMs, stopAfterRename: stopAfterRename)
            steps = try readMarks(db, .startedOver, "")
        } catch {
            db.close()
            throw error
        }
        db.readout = CatalogReadouts.shared
        db.tellReadout()
        return OpenedCatalog(store: CatalogStore(opened: db), told: steps.contains(StartedOverStep.told),
                             heldDownloads: steps.contains(StartedOverStep.heldDownloads), result: aside?.result ?? .ok,
                             setAsideKB: aside?.kb, code: aside?.code ?? 0)
    }

    /// Reads the file's version before anything could write to it: from the header when the
    /// `-wal` is missing or empty (so no newer version can be in it), else on a connection that
    /// opens the file read-only. A version above this build's throws `NewerCatalogFile`. A file
    /// that does not start like a SQLite database skips the look and is left to the open.
    private static func lookAtVersion(_ files: CatalogFiles, note: (String) -> Void) throws {
        let found: Int
        if (files.size(files.wal) ?? 0) == 0 {
            guard let version = files.headerVersion() else {
                note("look:none")
                return
            }
            note("look:header")
            found = version
        } else {
            note("look:readonly")
            found = try SQLiteDatabase.readOnlyUserVersion(path: files.main)
        }
        if found > Schema.version { throw NewerCatalogFile(found: found, known: Schema.version) }
    }

    /// Takes in what an older build kept outside the catalog: what both sides agreed on replaces
    /// the catalog's own of the same kind and owner (only older builds write those keys); the plays
    /// already sent are merged, since a sent mark lost counts a play twice.
    private static func adopt(_ legacy: LegacyMarks, into db: SQLiteDatabase) throws {
        for (key, items) in legacy.sets {
            switch key.kind {
            case .startedOver: continue
            case .sentPlays: try writeMarks(db, .sentPlays, key.owner, mergedSentPlays(try readMarks(db, .sentPlays, key.owner), items))
            default: try writeMarks(db, key.kind, key.owner, items)
            }
        }
    }

    /// The downloads folder of a library that started over goes aside whole, renamed beside the
    /// catalog, before anything can use it. Whether it held finished downloads is written first,
    /// and the step clears only once the folder has moved, so a crash at any point leaves the
    /// step to finish at the next open.
    private static func setDownloadsAside(_ db: SQLiteDatabase, files: CatalogFiles, nowMs: Int64, stopAfterRename: Bool) throws {
        let steps = try readMarks(db, .startedOver, "")
        guard steps.contains(StartedOverStep.files) else { return }
        if !steps.contains(StartedOverStep.heldDownloads) && !steps.contains(StartedOverStep.noDownloads) {
            let held = holdsFinishedDownloads(files.downloadEntries())
            try db.transaction {
                try db.run("INSERT OR IGNORE INTO sync_mark (kind, owner, item) VALUES (?, '', ?)",
                           [MarkKind.startedOver.rawValue, held ? StartedOverStep.heldDownloads : StartedOverStep.noDownloads])
            }
        }
        if files.exists(files.downloads.path) {
            let lost = files.downloads.deletingLastPathComponent().appendingPathComponent("\(downloadFolderName)-lost-\(nowMs)")
            do {
                try FileManager.default.moveItem(at: files.downloads, to: lost)
            } catch {
                throw CatalogUnavailable(code: CatalogOpenPolicy.fileError)
            }
        }
        if stopAfterRename { throw StoppedForTest() }
        try db.transaction {
            try db.run("DELETE FROM sync_mark WHERE kind = ? AND owner = '' AND item = ?",
                       [MarkKind.startedOver.rawValue, StartedOverStep.files])
        }
    }
}

/// The catalog file, its two side files, the set kept aside when it could not be read, and the
/// downloads folder beside it.
struct CatalogFiles {
    let main: String
    let asideMain: String

    init(_ path: String) {
        main = path
        let url = URL(fileURLWithPath: path)
        let stem = url.deletingPathExtension().lastPathComponent
        let name = url.pathExtension.isEmpty ? "\(stem)-unreadable" : "\(stem)-unreadable.\(url.pathExtension)"
        asideMain = url.deletingLastPathComponent().appendingPathComponent(name).path
    }

    var wal: String { main + "-wal" }
    var shm: String { main + "-shm" }
    var asideWal: String { asideMain + "-wal" }
    var asideShm: String { asideMain + "-shm" }
    var downloads: URL { URL(fileURLWithPath: main).deletingLastPathComponent().appendingPathComponent(downloadFolderName) }

    func exists(_ path: String) -> Bool { FileManager.default.fileExists(atPath: path) }

    /// A file's size in bytes, nil when it is missing.
    func size(_ path: String) -> Int64? {
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: path) else { return nil }
        return (attributes[.size] as? NSNumber)?.int64Value ?? 0
    }

    /// The `user_version` in the main file's header (bytes 60 to 63, big-endian), or nil when the
    /// file does not start like a SQLite database: fewer than 100 bytes, or no "SQLite format 3".
    func headerVersion() -> Int? {
        guard let handle = FileHandle(forReadingAtPath: main) else { return nil }
        defer { try? handle.close() }
        let bytes = [UInt8]((try? handle.read(upToCount: 100)) ?? Data())
        guard bytes.count == 100, Array(bytes[0..<16]) == sqliteMagic else { return nil }
        let raw = UInt32(bytes[60]) << 24 | UInt32(bytes[61]) << 16 | UInt32(bytes[62]) << 8 | UInt32(bytes[63])
        return Int(Int32(bitPattern: raw))
    }

    /// Moves the main file and its side files aside, each replacing the one an older set left,
    /// the main file dated `nowMs` first so the sweep can tell its age. A missing side file is
    /// skipped. Answers their size together, in KB.
    func setAside(nowMs: Int64) throws -> Int {
        let manager = FileManager.default
        var bytes: Int64 = 0
        do {
            if exists(main) {
                try manager.setAttributes([.modificationDate: Date(timeIntervalSince1970: Double(nowMs) / 1000)], ofItemAtPath: main)
            }
            for (from, to) in [(wal, asideWal), (shm, asideShm), (main, asideMain)] where exists(from) {
                bytes += size(from) ?? 0
                if exists(to) { try manager.removeItem(atPath: to) }
                try manager.moveItem(atPath: from, toPath: to)
            }
        } catch {
            throw CatalogUnavailable(code: CatalogOpenPolicy.fileError)
        }
        return Int((bytes + 1023) / 1024)
    }

    /// The top level of the downloads folder, in the shape `leftoverDownloadParts` takes; empty
    /// when there is no folder.
    func downloadEntries() -> [(name: String, isFile: Bool)] {
        let listed = (try? FileManager.default.contentsOfDirectory(at: downloads, includingPropertiesForKeys: [.isRegularFileKey])) ?? []
        return listed.map { (name: $0.lastPathComponent, isFile: (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true) }
    }
}

/// The first 16 bytes of every SQLite database file.
private let sqliteMagic: [UInt8] = Array("SQLite format 3".utf8) + [0]
