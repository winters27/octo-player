import Foundation

/// What a record in the catalog's `sync_mark` table is about: what the catalog and a server last
/// agreed on, what the catalog's copy holds, and the steps a library that started over has left.
/// Each is a set of texts kept per owner: an account (a kept server's id), a server source
/// (`copy_of`), or "" (`library_server`, `started_over`). One value is a set of one text.
public enum MarkKind: String, Sendable, CaseIterable {
    /// When an account's library was last copied, how much came, by which rules, from which source.
    case syncedAt = "synced_at", songs, albums, rowsVersion = "rows_version", sourceId = "source_id"
    /// Which account a server source's whole copy was taken in for, and whose library is merged now.
    case copyOf = "copy_of", libraryServer = "library_server"
    /// The server songs both sides last agreed were starred, their ratings, and the plays Octo sent.
    case syncedStars = "synced_stars", syncedRatings = "synced_ratings", sentPlays = "sent_plays"
    /// The server albums and artists both sides last agreed were starred.
    case syncedAlbums = "synced_albums", syncedArtists = "synced_artists"
    /// The steps a library that started over still has to take.
    case startedOver = "started_over"
}

/// One mark: its kind and its owner ("" for `library_server` and `started_over`).
public struct MarkKey: Hashable, Sendable {
    public let kind: MarkKind
    public let owner: String

    public init(kind: MarkKind, owner: String) {
        self.kind = kind
        self.owner = owner
    }
}

/// The marks an older build kept in UserDefaults, handed to `CatalogStore.open` to take in once.
/// A value that was one number or text is a set of one text.
public struct LegacyMarks: Sendable, Equatable {
    public var sets: [MarkKey: Set<String>]

    public init(sets: [MarkKey: Set<String>] = [:]) { self.sets = sets }

    public static let none = LegacyMarks()
}

/// The items of a `started_over` mark: `files` until the downloads folder went aside, `told`
/// until the notice was shown, and what that folder held.
enum StartedOverStep {
    static let files = "files"
    static let told = "told"
    static let heldDownloads = "held_downloads"
    static let noDownloads = "no_downloads"
}

/// One mark's items.
func readMarks(_ db: SQLiteDatabase, _ kind: MarkKind, _ owner: String) throws -> Set<String> {
    Set(try db.strings("SELECT item FROM sync_mark WHERE kind = ? AND owner = ?", [kind.rawValue, owner]))
}

/// Replaces one mark's items. Callers run it inside a transaction.
func writeMarks(_ db: SQLiteDatabase, _ kind: MarkKind, _ owner: String, _ items: Set<String>) throws {
    try db.run("DELETE FROM sync_mark WHERE kind = ? AND owner = ?", [kind.rawValue, owner])
    let rows: [[any SQLBindable]] = items.sorted().map { [kind.rawValue, owner, $0] }
    try db.runEach("INSERT INTO sync_mark (kind, owner, item) VALUES (?, ?, ?)", rows)
}

/// Two sets of sent plays as one: each song's start times from both and the larger folded count,
/// so taking in the same plays twice gives the same rows.
func mergedSentPlays(_ a: Set<String>, _ b: Set<String>) -> Set<String> {
    var merged = decodeSent(a)
    for (id, plays) in decodeSent(b) {
        let before = merged[id] ?? SentPlays()
        merged[id] = SentPlays(folded: max(before.folded, plays.folded), recent: Array(Set(before.recent + plays.recent)).sorted())
    }
    return encodeSent(merged)
}

extension CatalogStore {
    /// One mark's items; empty when there are none.
    public func syncMarks(_ kind: MarkKind, owner: String) throws -> Set<String> {
        try readMarks(db, kind, owner)
    }

    /// Changes one mark: reads it, applies `change` and writes the answer in one transaction, so
    /// two changes can never read the same items and lose one. Answers the items written.
    @discardableResult
    public func updateMark(kind: MarkKind, owner: String, _ change: @escaping @Sendable (Set<String>) -> Set<String>) throws -> Set<String> {
        try db.transaction {
            let before = try readMarks(db, kind, owner)
            let after = change(before)
            if after != before { try writeMarks(db, kind, owner, after) }
            return after
        }
    }

    /// A play the server took: added to the plays sent, only when the catalog holds the play's
    /// own row (a play with the same start), since a sent mark only keeps that row and the
    /// server's count from counting one play twice.
    public func addSentPlay(owner: String, serverId: String, startedAt: Int64) throws {
        try db.transaction {
            guard try db.scalar("SELECT EXISTS(SELECT 1 FROM play_event WHERE startedAt = ?)", [startedAt]) != 0 else { return }
            let before = try readMarks(db, .sentPlays, owner)
            try writeMarks(db, .sentPlays, owner, encodeSent(decodeSent(before).plusSent(serverId, startedAt)))
        }
    }

    /// The plays Octo sent `owner`'s server, by server song.
    public func sentPlays(owner: String) throws -> [String: SentPlays] {
        decodeSent(try readMarks(db, .sentPlays, owner))
    }

    /// Forgets an owner's marks of these kinds, every kind unless told.
    public func forgetMarks(owner: String, kinds: Set<MarkKind> = Set(MarkKind.allCases)) throws {
        guard !kinds.isEmpty else { return }
        let names = kinds.map(\.rawValue).sorted()
        try db.run("DELETE FROM sync_mark WHERE owner = ? AND kind IN (\(marks(names.count)))", [owner] + names)
    }

    /// The started-over notice was shown: the library's start-over is behind it.
    public func toldStartedOver() throws {
        try db.run("DELETE FROM sync_mark WHERE kind = ? AND owner = ''", [MarkKind.startedOver.rawValue])
    }
}

// MARK: Files a start-over set aside

/// A downloads folder a library that started over set aside: "Octo-lost-" and the time, digits only.
public func isLostDownloadFolder(_ name: String) -> Bool {
    let prefix = "\(downloadFolderName)-lost-"
    guard name.hasPrefix(prefix) else { return false }
    let stamp = name.dropFirst(prefix.count)
    return !stamp.isEmpty && stamp.allSatisfy { $0.isASCII && $0.isNumber }
}

/// Whether a downloads folder's top level holds a finished download: any file but a piece.
/// The `.removed` and `loops` folders hold none of the person's.
public func holdsFinishedDownloads(_ entries: [(name: String, isFile: Bool)]) -> Bool {
    entries.contains { $0.isFile && !$0.name.hasSuffix(".part") }
}

/// How long the catalog's set-aside files are kept, for a bug report that needs them.
let asideKeptSeconds: Double = 30 * 24 * 60 * 60

/// Whether the set-aside catalog, dated when it was moved, is old enough to delete.
public func asideSetExpired(modified: Date, now: Date) -> Bool {
    now.timeIntervalSince(modified) >= asideKeptSeconds
}

/// Deletes the downloads folders a start-over set aside beside the catalog at `catalogPath`, and
/// the catalog's own set-aside files once they are 30 days old. What fails is tried at the next start.
public func sweepSetAside(catalogPath: String, now: Date) {
    let manager = FileManager.default
    let files = CatalogFiles(catalogPath)
    let folder = URL(fileURLWithPath: catalogPath).deletingLastPathComponent()
    for name in (try? manager.contentsOfDirectory(atPath: folder.path)) ?? [] where isLostDownloadFolder(name) {
        try? manager.removeItem(at: folder.appendingPathComponent(name))
    }
    guard let modified = (try? manager.attributesOfItem(atPath: files.asideMain))?[.modificationDate] as? Date,
          asideSetExpired(modified: modified, now: now) else { return }
    for path in [files.asideWal, files.asideShm, files.asideMain] { try? manager.removeItem(atPath: path) }
}

// MARK: The records older builds kept in UserDefaults

/// Where an older build kept each moved record, by store and name. The keys are
/// "<store>.<name>@<owner>", and "server_sync.library_server" alone.
private let legacyKinds: [String: [String: MarkKind]] = [
    "server_sync": ["synced_at": .syncedAt, "songs": .songs, "albums": .albums, "rows_version": .rowsVersion,
                    "source_id": .sourceId, "copy_of": .copyOf, "library_server": .libraryServer],
    "listening": ["synced_stars": .syncedStars, "synced_ratings": .syncedRatings, "sent_plays": .sentPlays],
    "favourite_stars": ["synced_albums": .syncedAlbums, "synced_artists": .syncedArtists],
]

/// The mark a UserDefaults key held in an older build, or nil for any other key (the music
/// folder, the waiting plays and the ratings mirror's companion stay where they are).
public func legacyMarkKey(_ key: String) -> MarkKey? {
    guard let dot = key.firstIndex(of: ".") else { return nil }
    let store = String(key[..<dot])
    let rest = key[key.index(after: dot)...]
    let name: String
    let owner: String?
    if let at = rest.firstIndex(of: "@") {
        name = String(rest[..<at])
        owner = String(rest[rest.index(after: at)...])
    } else {
        name = String(rest)
        owner = nil
    }
    guard let kind = legacyKinds[store]?[name] else { return nil }
    if kind == .libraryServer { return owner == nil ? MarkKey(kind: kind, owner: "") : nil }
    guard let owner, !owner.isEmpty else { return nil }
    return MarkKey(kind: kind, owner: owner)
}

/// The name beside "synced_ratings" that holds the same value whenever this build wrote it, so a
/// differing "synced_ratings" is one an older build wrote since.
public let ratingsMirrorCompanion = "synced_ratings_mirror"

/// The synced ratings to hand in: nil when they equal their companion (this build wrote them, so
/// the catalog's own are as new), else the older build's.
public func ratingsHandedIn(_ value: Set<String>, companion: Set<String>?) -> Set<String>? {
    companion == value ? nil : value
}

/// The UserDefaults keys to delete after an open that answered: every moved record but the
/// synced ratings, which an older build still reads; after a start-over those and their
/// companion too, since the new library agrees on no rating.
public func legacyKeysToRemove(_ keys: [String], startedOver: Bool) -> [String] {
    let companion = "listening.\(ratingsMirrorCompanion)@"
    return keys.filter { key in
        if let mark = legacyMarkKey(key) { return mark.kind != .syncedRatings || startedOver }
        return startedOver && key.hasPrefix(companion)
    }.sorted()
}
