import Foundation
import Observation
import OctoKit

/// The live lists of the account signed in, kept as the shared lists value. Each account's are under
/// its own key, so signing in elsewhere shows that account's and keeps these for when it comes back.
@MainActor
@Observable
final class LiveListStore {
    /// The lists of the account in use, in the order they were made.
    private(set) var lists: [LiveList] = []

    @ObservationIgnored private let session: Session
    @ObservationIgnored private var account = ""

    /// The lists kept while no server is signed in.
    static let phoneAccount = "phone"

    /// The one in use, for steps run from outside the pages.
    static weak var current: LiveListStore?

    init(session: Session) {
        self.session = session
        accountChanged()
        Self.current = self
    }

    /// Whose lists these are: the signed-in account's, or the phone's own when no server is signed in.
    private var accountInUse: String {
        guard let client = session.client else { return Self.phoneAccount }
        if let id = session.activeId, !id.isEmpty { return id }
        return liveListAccountKey(username: client.credentials.username, address: client.baseURL.absoluteString)
    }

    private func key(_ account: String) -> String { Self.listsKey(account) }

    private static func listsKey(_ account: String) -> String { "live_lists.lists:\(account)" }

    /// Forgets the live lists of a server taken off the list.
    static func forget(_ account: String) {
        UserDefaults.standard.removeObject(forKey: listsKey(account))
    }

    /// Another account in use shows its own lists.
    func accountChanged() {
        account = accountInUse
        lists = decodeLiveLists(UserDefaults.standard.string(forKey: key(account)))
    }

    func byId(_ id: String) -> LiveList? { lists.first { $0.id == id } }

    /// Saves a new list or a changed one, stamped as changed now.
    @discardableResult
    func save(_ list: LiveList) -> LiveList {
        let now = msSince1970()
        var stamped = list
        stamped.name = list.name.trimmingCharacters(in: .whitespacesAndNewlines)
        stamped.changed = now
        if stamped.created == 0 { stamped.created = now }
        change { $0.saving(stamped) }
        return stamped
    }

    func remove(_ id: String) { change { $0.removing(id) } }

    /// Ignores a blank name or the same name.
    func rename(_ id: String, to name: String) {
        guard var list = byId(id) else { return }
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty || trimmed == list.name { return }
        list.name = trimmed
        save(list)
    }

    /// A copy just after the list, named "<name> (copy)".
    @discardableResult
    func duplicate(_ list: LiveList) -> LiveList {
        let (next, copy) = lists.duplicating(list, now: msSince1970())
        write(next)
        return copy
    }

    private func change(_ edit: ([LiveList]) -> [LiveList]) {
        write(edit(decodeLiveLists(UserDefaults.standard.string(forKey: key(account)))))
    }

    private func write(_ next: [LiveList]) {
        UserDefaults.standard.set(encodeLiveLists(next), forKey: key(account))
        lists = next
    }
}

/// The library as a live list reads it: every song, with its likes and its listening (the phone's
/// plays and the server's).
@MainActor
@Observable
final class LiveLibrary {
    private(set) var tracks: [LibraryTrack] = []
    private(set) var fields = LibraryTrackFields(liked: [], listening: [:])
    /// Goes up each time the library is read again.
    private(set) var version = 0
    /// Whether the library rows are currently held in memory.
    private(set) var loaded = false

    @ObservationIgnored private let library: Library
    @ObservationIgnored private var clearGeneration = 0
    @ObservationIgnored private var loading: Task<Void, Never>?

    init(library: Library) { self.library = library }

    /// Reads the library, likes and plays again, sharing any in-flight read with `ensureLoaded`.
    func read() async {
        let task = Task { @MainActor in
            await self.performRead()
        }
        loading = task
        await task.value
        if loading == task { loading = nil }
    }

    private func performRead() async {
        let gen = clearGeneration
        let tracks = await library.tracks()
        let liked = await library.likedIds()
        let played = await library.playedTracks()
        guard clearGeneration == gen else { return }
        self.tracks = tracks
        fields = LibraryTrackFields(liked: liked, listening: libraryListening(played))
        loaded = true
        version += 1
    }

    /// Loads the library once if currently unloaded, coalescing concurrent callers.
    func ensureLoaded() async {
        if loaded { return }
        if let loading {
            await loading.value
            return
        }
        await read()
    }

    /// The songs each query picked, for the library as last read.
    private(set) var picked = CappedMap<LibraryQuery, [LibraryTrack]>(capacity: 8)
    /// Up to four cover keys per query, kept lightweight for list rows.
    private(set) var coverKeys = CappedMap<LibraryQuery, [String]>(capacity: 64)
    @ObservationIgnored private var pickedFor = -1

    private func syncCacheVersion() {
        if pickedFor != version {
            picked.removeAll()
            coverKeys.removeAll()
            pickedFor = version
        }
    }

    /// The songs `query` picks, as last worked out; nil until it has been.
    func songs(_ query: LibraryQuery) -> [LibraryTrack]? { pickedFor == version ? picked[query] : nil }

    /// Up to four cover keys for `query`, as last worked out; nil until it has been.
    func coverKeys(for query: LibraryQuery) -> [String]? { pickedFor == version ? coverKeys[query] : nil }

    /// Works out the songs `query` picks, away from the main thread.
    func pick(_ query: LibraryQuery) async {
        await ensureLoaded()
        guard loaded else { return }
        syncCacheVersion()
        if picked[query] != nil { return }
        let tracks = tracks
        let fields = fields
        let readVersion = version
        let gen = clearGeneration
        let songs = await Task.detached(priority: .userInitiated) {
            query.select(tracks, now: msSince1970(), fields: fields)
        }.value
        guard clearGeneration == gen, readVersion == version, loaded else { return }
        syncCacheVersion()
        picked[query] = songs
        coverKeys[query] = mosaicCovers(songs.map { (album: $0.albumId, art: $0.artwork) })
    }

    /// Works out only up to four cover keys for `query` without storing its track list in `picked`.
    func pickCovers(_ query: LibraryQuery) async {
        await ensureLoaded()
        guard loaded else { return }
        syncCacheVersion()
        if coverKeys[query] != nil { return }
        if let cached = picked[query] {
            coverKeys[query] = mosaicCovers(cached.map { (album: $0.albumId, art: $0.artwork) })
            return
        }
        let tracks = tracks
        let fields = fields
        let readVersion = version
        let gen = clearGeneration
        let covers = await Task.detached(priority: .userInitiated) {
            let songs = query.select(tracks, now: msSince1970(), fields: fields)
            return mosaicCovers(songs.map { (album: $0.albumId, art: $0.artwork) })
        }.value
        guard clearGeneration == gen, readVersion == version, loaded else { return }
        syncCacheVersion()
        coverKeys[query] = covers
    }

    /// Works out the songs `query` picks for an editor preview without adding them to `picked`.
    func preview(_ query: LibraryQuery) async -> [LibraryTrack] {
        await ensureLoaded()
        guard loaded else { return [] }
        let tracks = tracks
        let fields = fields
        return await Task.detached(priority: .userInitiated) {
            query.select(tracks, now: msSince1970(), fields: fields)
        }.value
    }

    /// Releases cached tracks, picked queries and cover keys on a memory warning.
    func clearMemory() {
        clearGeneration += 1
        loading?.cancel()
        loading = nil
        picked.removeAll()
        coverKeys.removeAll()
        tracks = []
        fields = LibraryTrackFields(liked: [], listening: [:])
        loaded = false
    }
}
