import Foundation
import OctoKit
import Synchronization

/// Server songs played lately, kept on the phone so they play again without the network: a
/// rolling store that lets the least recently played go once it is full. Downloads are separate
/// and stay. Songs are kept under a stable name (the server, the song, its type, the request and
/// the size of its file on the server), never the signed address. Each song is one file on disk;
/// the list of them (`StreamCacheIndex`) is written beside them a moment after it changes, when a
/// song's fetch ends, and when the app goes to the background.
actor StreamCache {
    static let shared = StreamCache()

    private let folder: URL
    private let indexFile: URL
    private var index: StreamCacheIndex
    /// The room allowed, or nil until the setting is read: nothing is kept or let go before then.
    private var limit: Int64?
    private var dirty = false
    /// The write of the list that waits for changes to settle.
    private var saving: Task<Void, Never>?
    /// Each song's write generation: a write begun before its copies were dropped lands nowhere.
    private var writes = StreamWriteFence()
    /// Keys scheduled for asynchronous drop from non-actor callers, flushed before any cache read.
    private nonisolated let pendingDrops = Mutex<Set<String>>([])

    /// How long the list waits after a change before it is written.
    private static let saveAfter: Duration = .seconds(2)

    init() {
        folder = SettingsFeeds.cacheFolder
        indexFile = folder.appendingPathComponent("index.json")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var entries: [String: StreamCacheEntry] = [:]
        if let data = try? Data(contentsOf: indexFile), let saved = try? JSONDecoder().decode([String: StreamCacheEntry].self, from: data) {
            // A song described but never saved is not kept from one run to the next.
            entries = saved.filter { !$0.value.pieces.isEmpty }
        }
        index = StreamCacheIndex(entries: entries)
    }

    /// Whether songs are kept at all: off until the setting is read, and off at size Off.
    var enabled: Bool { index.enabled }

    /// Applies the chosen size: Off clears everything at once; a new size applies at once,
    /// letting the oldest go.
    func setSize(_ size: CacheSize) {
        limit = size.bytes
        index.enabled = streamCacheEnabled(size)
        if !index.enabled {
            for key in index.entries.keys { try? FileManager.default.removeItem(at: file(key)) }
            index.removeAll()
            dirty = true
            save()
            return
        }
        evict(incoming: 0)
    }

    /// Whether the whole song is saved.
    func isFullySaved(_ key: String) -> Bool {
        dropIfGone(key)
        return index.isFullySaved(key)
    }

    /// Whether any of the song is saved.
    func isPartlySaved(_ key: String) -> Bool {
        dropIfGone(key)
        return index.isPartlySaved(key)
    }

    /// The name a server song's saved copy is read and written under for this request: see
    /// `savedCopyKey`. An older copy of a file the server has since swapped is let go here.
    func savedKey(_ sourceId: String, _ ref: StreamRef, _ request: StreamRequest) -> String {
        dropAllGone()
        let key = savedCopyKey(sourceId, ref, request, &index)
        settleDropped()
        return key
    }

    /// The request a server song loads with, by what is saved of it, and the name its saved copy
    /// is under: see `pickSavedRequest`.
    func pick(_ sourceId: String, _ ref: StreamRef, _ quality: StreamQuality, _ format: DownloadFormat) -> (request: StreamRequest, key: String) {
        dropAllGone()
        let picked = pickSavedRequest(sourceId, ref, quality, &index, format: format)
        settleDropped()
        return picked
    }

    /// The songs saved whole, as "<server>|<song id there>", for the offline marks.
    func fullySavedSongs() -> Set<String> {
        dropAllGone()
        return Set(index.fullySavedKeys().map(savedSongOf))
    }

    /// How much the saved songs take: their saved pieces, not the list of them.
    func usedBytes() -> Int64 {
        dropAllGone()
        return index.usedBytes()
    }

    /// Lets every saved song go at once.
    func clear() {
        for key in index.entries.keys { try? FileManager.default.removeItem(at: file(key)) }
        index.removeAll()
        dirty = true
        save()
        // Anything else left in the folder, such as a file whose song was already forgotten.
        for item in (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        where item != indexFile {
            try? FileManager.default.removeItem(at: item)
        }
    }

    /// What is known of a saved song: its whole length, type and video.
    func info(_ key: String) -> (length: Int64?, mimeType: String?, video: String?)? {
        dropIfGone(key)
        return index.entries[key].map { ($0.contentLength, $0.mimeType, $0.video) }
    }

    /// How many bytes from `offset` on are saved without a gap.
    func savedRun(_ key: String, from offset: Int64) -> Int64 {
        dropIfGone(key)
        return index.savedRun(key, from: offset)
    }

    /// Saved bytes of a song, when that whole range is saved. Reading marks it played.
    func read(_ key: String, offset: Int64, length: Int) -> Data? {
        guard index.enabled, length > 0, savedRun(key, from: offset) >= Int64(length), let handle = try? FileHandle(forReadingFrom: file(key)) else { return nil }
        defer { try? handle.close() }
        try? handle.seek(toOffset: UInt64(offset))
        guard let data = try? handle.read(upToCount: length), data.count == length else { return nil }
        touch(key)
        return data
    }

    /// The whole song's file and type, when it is saved whole, for playing directly (open it with
    /// `AVURLAssetOverrideMIMETypeKey` set to the type, since the file has no extension).
    func savedFile(_ key: String) -> (url: URL, mimeType: String?)? {
        guard isFullySaved(key) else { return nil }
        touch(key)
        return (file(key), index.entries[key]?.mimeType)
    }

    /// Lets a saved song go, file and all, when what is saved of it starts like a web page: a
    /// sign-in page an older version kept in the song's place. True when it went.
    @discardableResult
    func dropPage(_ key: String) -> Bool {
        guard savedRun(key, from: 0) > 0, let handle = try? FileHandle(forReadingFrom: file(key)) else { return false }
        let head = (try? handle.read(upToCount: 64)) ?? Data()
        try? handle.close()
        guard looksLikeHtmlFile(head) else { return false }
        try? FileManager.default.removeItem(at: file(key))
        index.remove([key])
        dirty = true
        save()
        return true
    }

    /// Lets a saved song go, file and all: its server let go of the file it was saved from. The
    /// song's write generation moves on first, so nothing a play began before brings it back.
    func drop(_ key: String) {
        pendingDrops.withLock { _ = $0.remove(key) }
        let song = savedSongOf(key)
        let bar = song.firstIndex(of: "|") ?? song.endIndex
        let serverId = bar < song.endIndex ? String(song[song.index(after: bar)...]) : ""
        writes.bump(sourceId: String(song[..<bar]), serverId: serverId)
        try? FileManager.default.removeItem(at: file(key))
        index.remove([key])
        dirty = true
        save()
    }

    /// Drops `key` only if it is still marked pending (so a cache read or `generation` call that
    /// already flushed the pending drop is never followed by a second drop of the reopened song's
    /// newly cached bytes).
    private func dropIfPending(_ key: String) {
        guard pendingDrops.withLock({ $0.remove(key) != nil }) else { return }
        drop(key)
    }

    /// Schedules dropping a saved copy off the caller's thread (such as the shared URLSession
    /// delegate queue) while immediately fencing `key` so any subsequent cache read drops it
    /// before returning stale bytes.
    nonisolated func dropDetached(_ key: String) {
        pendingDrops.withLock { _ = $0.insert(key) }
        Task.detached(priority: .userInitiated) {
            await self.dropIfPending(key)
        }
    }

    /// The server answered for a saved song: a saved copy of another file (another type, whole
    /// length or video) goes, file and all, then the song is described as the server gave it. True
    /// when the saved copy went. An answer to a request begun under an older `generation` (the
    /// song's copies were dropped since) changes nothing.
    @discardableResult
    func answered(_ key: String, contentLength: Int64?, mimeType: String?, video: String? = nil, generation: Int) -> Bool {
        guard index.enabled, writes.admits(key, generation: generation) else { return false }
        let went = index.answered(key, StreamShape(type: mimeType, total: contentLength, video: video))
        if went { settleDropped() }
        describe(key, contentLength: contentLength, mimeType: mimeType, video: video, generation: generation)
        return went
    }

    /// Notes the whole length, type and video of a song as the server gave them, or the length a
    /// stream really had once it ended; not under an older `generation`.
    func describe(_ key: String, contentLength: Int64?, mimeType: String?, video: String? = nil, generation: Int) {
        guard index.enabled, writes.admits(key, generation: generation) else { return }
        index.describe(key, contentLength: contentLength, mimeType: mimeType, video: video, nowMs: epochMs())
        changed()
    }

    /// Saves bytes of a song at `offset`, letting the least recently played go to make room; not
    /// under an older `generation`.
    func write(_ key: String, offset: Int64, data: Data, generation: Int) {
        guard index.enabled, !data.isEmpty, writes.admits(key, generation: generation) else { return }
        evict(incoming: Int64(data.count), keeping: key)
        let url = file(key)
        let fresh = !FileManager.default.fileExists(atPath: url.path)
        if fresh {
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            FileManager.default.createFile(atPath: url.path, contents: nil)
        }
        guard let handle = try? FileHandle(forWritingTo: url) else { return }
        defer { try? handle.close() }
        do {
            try handle.seek(toOffset: UInt64(offset))
            try handle.write(contentsOf: data)
        } catch {
            return
        }
        index.wrote(key, offset: offset, count: Int64(data.count), freshFile: fresh, nowMs: epochMs())
        changed()
    }

    /// The generation writes for the song saved under `key` are made at now.
    func generation(_ key: String) -> Int {
        dropIfGone(key)
        return writes.generation(of: key)
    }

    /// Moves a song's write generation on, so nothing begun before lands; its copies stay for now
    /// (the song plays from them).
    func fence(sourceId: String, serverId: String) {
        writes.bump(sourceId: sourceId, serverId: serverId)
    }

    /// Drops every saved copy of a song (each request and size of it), its generation moved on
    /// first, so a write begun before never brings any of it back.
    func dropSong(sourceId: String, serverId: String) {
        writes.bump(sourceId: sourceId, serverId: serverId)
        index.dropSong(sourceId: sourceId, serverId: serverId)
        settleDropped()
    }

    /// Whether any of a song is saved, under any request.
    func holdsSong(_ sourceId: String, _ serverId: String) -> Bool {
        dropAllGone()
        let song = "\(sourceId)|\(serverId)"
        return index.entries.keys.contains { savedSongOf($0) == song }
    }

    /// The songs of a server whose saved copies were saved from a video (songs found online), by
    /// their id there.
    func videoSongs(sourceId: String) -> Set<String> {
        dropAllGone()
        return videoSavedSongs(index, sourceId: sourceId)
    }

    /// Marks a song as just played, so it is the last to go.
    func touch(_ key: String) {
        guard index.entries[key] != nil else { return }
        index.touch(key, nowMs: epochMs())
        changed()
    }

    /// Writes the list of saved songs now, when it changed.
    func save() {
        saving?.cancel()
        saving = nil
        guard dirty, let data = try? JSONEncoder().encode(index.entries) else { return }
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try? data.write(to: indexFile, options: .atomic)
        dirty = false
    }

    /// The list changed: it is written once changes settle.
    private func changed() {
        dirty = true
        guard saving == nil else { return }
        saving = Task { [weak self] in
            try? await Task.sleep(for: Self.saveAfter)
            guard !Task.isCancelled else { return }
            await self?.save()
        }
    }

    /// Lets the least recently played songs go until `incoming` more bytes fit. A song is let go
    /// whole, its file with it.
    private func evict(incoming: Int64, keeping: String? = nil) {
        let going = index.evictions(limitBytes: limit, incoming: incoming, keeping: keeping)
        guard !going.isEmpty else { return }
        for key in going { try? FileManager.default.removeItem(at: file(key)) }
        index.remove(going)
        dirty = true
        save()
    }

    /// Deletes the files of songs the list let go.
    private func settleDropped() {
        let dropped = index.takeDropped()
        guard !dropped.isEmpty else { return }
        for key in dropped { try? FileManager.default.removeItem(at: file(key)) }
        dirty = true
        save()
    }

    private func file(_ key: String) -> URL { folder.appendingPathComponent(Hashes.sha1Hex(key)) }

    /// Forgets a song whose file is no longer there, as after the system cleared the caches.
    private func dropIfGone(_ key: String) {
        if pendingDrops.withLock({ $0.remove(key) != nil }) {
            drop(key)
            return
        }
        guard index.entries[key] != nil, !FileManager.default.fileExists(atPath: file(key).path) else { return }
        index.fileGone(key)
        if index.entries[key] == nil { changed() }
    }

    private func flushPendingDrops() {
        let keys = pendingDrops.withLock { set -> [String] in
            guard !set.isEmpty else { return [] }
            let all = Array(set)
            set.removeAll()
            return all
        }
        for key in keys { drop(key) }
    }

    private func dropAllGone() {
        flushPendingDrops()
        for key in Array(index.entries.keys) { dropIfGone(key) }
    }

    private func epochMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}
