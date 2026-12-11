import Foundation
import Observation
import OctoKit
import UIKit

/// When a server's library was last copied, and how much came.
struct LastSync: Equatable {
    /// The kept server the copy was made for.
    var accountId: String
    var sourceId: String
    var at: Int64
    var songs: Int
    var albums: Int
}

/// A copy older than this is made again when the app starts.
private let staleMs: Int64 = 6 * 60 * 60 * 1000

/// Raised whenever a copy learns to keep something new from the server, so the next start copies
/// the library again whatever its age.
private let rowsVersion = 6

/// The account in use, as far as copying its library goes.
struct SyncAccount: Equatable {
    var id: String
    var sourceId: String
}

/// The few seconds iOS gives an app that leaves while a copy runs. It ends when the copy ends or
/// when the time is up, whichever comes first: a hand-over still open when the time runs out gets
/// the app ended by the system.
@MainActor
private final class HandOver {
    private var id = UIBackgroundTaskIdentifier.invalid

    init() {
        id = UIApplication.shared.beginBackgroundTask(withName: "Library copy") { [weak self] in
            MainActor.assumeIsolated { self?.end() }
        }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}

/// What started a copy. Only one the listener asked for (signing in, Sync now, a switch of
/// server) asks the system to keep it going in the background; an automatic one waits for the app.
enum SyncOrigin {
    case signIn, asked, switched, auto

    var keepsGoing: Bool { self != .auto }
}

/// Keeps a copy of each kept server's library beside the phone's music: copied after signing in,
/// at app start when the last copy is old, and when asked. Only the server in use joins the
/// library; the others' copies wait for a switch, which then needs no new copy unless it is old.
/// Removing a server takes its copy away. Two accounts on one address share one copy, made again
/// when the other one is in use.
@MainActor
@Observable
final class ServerSync {
    private(set) var syncing = false
    /// Why the last copy failed, in words; nil once one works.
    private(set) var problem: String?
    /// The last copy of the server in use.
    private(set) var last: LastSync?
    /// How far the copy running is, and how the last first copy ended. Changed only by a copy
    /// starting (`sync`) and through `note`.
    private(set) var ledger = CopyLedger()
    /// Whether the server in use's music is still to come: no whole copy of its address was ever
    /// taken in. Nil until read; false signed out.
    private(set) var awaiting: Bool?

    var copyRun: CopyRunState? { ledger.run }
    var copyOutcome: CopyOutcome? { ledger.outcome }

    @ObservationIgnored private let session: Session
    @ObservationIgnored private let library: Library
    /// The music folder chosen per account. What was copied, and for whom, is the catalog's own.
    @ObservationIgnored private let prefs = Prefs("server_sync")
    /// When the app is first in front: an automatic copy waits for it.
    @ObservationIgnored private let activity: AppActivityGate
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var arriving: Task<Void, Never>?
    @ObservationIgnored private var watch: Watch<SyncAccount?>?
    @ObservationIgnored private var started = false
    /// What runs after each copy, in order: likes and plays, favorites, finds that arrived,
    /// playlists, downloads. Each part adds its own step when it starts.
    @ObservationIgnored private var steps: [(name: String, run: @MainActor () async -> Void)] = []

    init(session: Session, library: Library, activity: AppActivityGate) {
        self.session = session
        self.library = library
        self.activity = activity
    }

    /// The server in use, when one is signed in.
    var account: SyncAccount? {
        guard session.client != nil, let server = session.active, !server.signedOut else { return nil }
        return SyncAccount(id: server.id, sourceId: server.sourceId)
    }

    /// Adds a step that runs after every copy. Steps run in the order they were added.
    func afterSync(_ name: String, _ run: @escaping @MainActor () async -> Void) {
        steps.removeAll { $0.name == name }
        steps.append((name, run))
        steps.sort { Self.order($0.name) < Self.order($1.name) }
    }

    private static func order(_ name: String) -> Int {
        ["listening", "favorites", "finds", "playlists", "downloads"].firstIndex(of: name) ?? 99
    }

    func start() {
        guard !started else { return }
        started = true
        // A server signed in to or switched to after launch is one the listener chose.
        watch = Watch({ [weak self] in self?.account }) { [weak self] account in self?.arrive(account, origin: .switched) }
        arrive(account, origin: .auto)
    }

    private func arrive(_ account: SyncAccount?, origin: SyncOrigin) {
        let previous = arriving
        arriving = Task { [weak self] in
            await previous?.value
            await self?.arrived(account, origin: origin)
        }
    }

    /// Another server (or none) is in use: a copy of the last one stops, the library becomes the
    /// new one's, and its copy is made again when old. An automatic copy waits until the app is
    /// first in front, so a launch in the background never copies.
    private func arrived(_ account: SyncAccount?, origin: SyncOrigin) async {
        job?.cancel()
        await job?.value
        problem = nil
        // How the last server's first copy ended is not this one's.
        note { $0.clearOutcome() }
        if let account { awaiting = await mark(.copyOf, account.sourceId) == nil } else { awaiting = false }
        await dropUnkept()
        let want = account?.sourceId ?? ""
        library.serverInUse = account?.sourceId
        if await mark(.libraryServer, "") != want {
            _ = try? await library.store.rebuild(serverInUse: account?.sourceId)
            await setMark(.libraryServer, "", want)
        }
        library.ready = account?.id ?? phoneLibrary
        await refreshLast()
        guard let account, await stale(account) else { return }
        if origin != .auto {
            syncNow(origin: origin)
            return
        }
        activity.whenFirstActive { [weak self] in
            Task { [weak self] in
                // Another server may be in use by now, or its copy made, while the app waited.
                guard let self, self.account == account, await self.stale(account) else { return }
                self.syncNow(origin: .auto)
            }
        }
    }

    /// Whether the server's copy should be made again: never made, made by an older version, old,
    /// or made for another account on the same address.
    private func stale(_ account: SyncAccount) async -> Bool {
        guard let at = await mark(.syncedAt, account.id).flatMap({ Int64($0) }) else { return true }
        let version = await mark(.rowsVersion, account.id)
        let copyOf = await mark(.copyOf, account.sourceId)
        return version != String(rowsVersion) || copyOf != account.id || epochNowMs() - at > staleMs
    }

    /// One copy record of `owner`, or nil when there is none or the catalog cannot answer.
    private func mark(_ kind: MarkKind, _ owner: String) async -> String? {
        (try? await library.store.syncMarks(kind, owner: owner))?.first
    }

    /// Sets one copy record of `owner` to `value`, in one catalog write.
    private func setMark(_ kind: MarkKind, _ owner: String, _ value: String) async {
        _ = try? await library.store.updateMark(kind: kind, owner: owner) { _ in [value] }
    }

    /// Starts a copy unless one is already running. `origin` says who asked: only the listener's
    /// own asks keep going in the background.
    func syncNow(origin: SyncOrigin = .auto) {
        guard job == nil else { return }
        job = Task { [weak self] in
            await self?.sync(origin: origin)
            self?.job = nil
        }
    }

    /// Try again on a first copy that failed: its card goes and a copy starts.
    func tryAgain() {
        note { $0.clearOutcome() }
        syncNow(origin: .asked)
    }

    /// The done card of the copy `token` was put away, or seen and left.
    func dismissCopy(_ token: Int) { note { $0.dismiss(token) } }

    /// The system's time for the copy `token` in the background ran out: a first copy says it
    /// stopped, and the copy stops.
    func cutOff(_ token: Int) {
        note { $0.failed(token, CopyWords.cutOff) }
        job?.cancel()
    }

    /// Every change to the copy's state goes through here, and on to the system's own progress.
    private func note(_ change: (inout CopyLedger) -> Void) {
        change(&ledger)
        CopyNotices.progressed(ledger.run)
    }

    /// Starts a copy unless one is already running, and waits for it to end. Answers why it
    /// failed, in words, or nil when it worked.
    func syncNowAndWait(origin: SyncOrigin = .auto) async -> String? {
        syncNow(origin: origin)
        await job?.value
        return problem
    }

    /// Copies the library afresh, stopping a copy already running: for when what the copy should
    /// hold has changed, like the chosen music folder.
    func syncAgain() {
        Task { [weak self] in
            guard let self else { return }
            self.job?.cancel()
            await self.job?.value
            self.syncNow(origin: .asked)
        }
    }

    /// The music folder the library is limited to on this account, if one was chosen.
    func musicFolder(_ accountId: String) -> String? { prefs.string("music_folder", accountId) }

    /// Limits the library to one music folder (nil for all), and copies it again.
    func chooseMusicFolder(_ folderId: String?, for accountId: String) {
        prefs.set(folderId, "music_folder", accountId)
        if accountId == account?.id { syncAgain() }
    }

    /// Stops a copy of the server being signed out of. Its copy stays for signing in again.
    func stopCopy() async {
        job?.cancel()
        await job?.value
    }

    /// After a kept server is taken off the list: its copy goes (unless another kept account
    /// shares the address), and its record with it.
    func forget(_ accountId: String) async {
        try? await library.store.forgetMarks(owner: accountId, kinds: [.syncedAt, .songs, .albums, .rowsVersion, .sourceId])
        prefs.remove("music_folder", accountId)
        await dropUnkept()
        await refreshLast()
    }

    /// Puts one song from the server into the library at once, with the rest of its album as the
    /// server has it now, ahead of the next full copy: for a download that just finished. Answers
    /// the library song it became, or nil when the server could not give it.
    func takeInSong(_ serverId: String) async -> String? {
        guard let account, let client = session.client else { return nil }
        let sourceId = account.sourceId
        guard let song = try? await client.fullSong(serverId) else { return nil }
        var album: ServerAlbum?
        if let albumId = song.albumId, !albumId.isEmpty { album = try? await client.fullAlbum(albumId) }
        var seen = Set<String>()
        let songs = ((album?.song ?? []) + [song]).filter { seen.insert($0.id).inserted }
        let rows = buildServerCatalog(sourceId, ServerLibrary(songs, album.map { [$0] } ?? [], []))
        let store = library.store
        do {
            // Only what the library does not have yet goes in; the next full copy puts everything right.
            let have = Set(try await store.libraryLinks(sourceId, songs.map(\.id)).map(\.serverId))
            let tracks = rows.tracks.filter { !have.contains($0.nativeId) }
            if !tracks.isEmpty {
                let albums = Set(try await store.knownAlbums(sourceId, rows.albums.map(\.nativeId)))
                let artists = Set(try await store.knownArtists(rows.artists.map(\.id)))
                try await store.insertSourceRows(tracks: tracks, albums: rows.albums.filter { !albums.contains($0.nativeId) },
                                                 artists: rows.artists.filter { !artists.contains($0.id) })
                try await store.rebuild(serverInUse: sourceId)
            }
            return try await store.libraryLinks(sourceId, [serverId]).first?.trackId
        } catch {
            return nil
        }
    }

    @discardableResult
    func refreshSongMetadata(_ serverId: String, sourceId: String? = nil) async -> Bool {
        guard let account, let client = session.client else { return false }
        let source = sourceId ?? account.sourceId
        guard source == account.sourceId else { return false }
        guard let song = try? await client.fullSong(serverId) else { return false }
        let store = library.store
        guard var existing = try? await store.serverCopy(source, serverId) else { return false }
        existing.sizeBytes = song.size
        if let mime = mimeFor(song.suffix) ?? song.contentType {
            existing.mimeType = mime
        }
        if song.duration > 0 {
            existing.durationMs = Int64(song.duration) * 1_000
        }
        existing.bitrate = song.bitRate.flatMap { $0 > 0 ? $0 * 1_000 : nil }
        existing.sampleRate = song.samplingRate.flatMap { $0 > 0 ? $0 : nil }
        existing.bitDepth = song.bitDepth.flatMap { $0 > 0 ? $0 : nil }
        do {
            try await store.insertSourceRows(tracks: [existing])
            return true
        } catch {
            return false
        }
    }

    private func sync(origin: SyncOrigin) async {
        guard let account, let client = session.client else { return }
        let sourceId = account.sourceId
        let folder = musicFolder(account.id)
        let server = session.active.map { serverName(label: $0.label ?? "", address: $0.address.absoluteString) } ?? ""
        let firstCopy = await mark(.copyOf, sourceId) == nil
        syncing = true
        Diagnostics.shared.copyStart(origin: String(describing: origin))
        let token = ledger.begin(account: account.id, server: server, arriving: firstCopy)
        CopyNotices.progressed(ledger.run)
        CopyNotices.cancelClosing()
        // A few seconds to hand over to the system's own task, or to finish, if the app leaves.
        let handOver = HandOver()
        if origin.keepsGoing, UIApplication.shared.applicationState == .active { CopyNotices.keepGoing(token, sync: self) }
        defer {
            syncing = false
            CopyNotices.ended(token, outcome: ledger.outcome)
            note { $0.end(token) }
            handOver.end()
            Diagnostics.shared.copyEnd()
        }
        // Building and saving report from the store's own executor.
        let built: @Sendable (Double) -> Void = { part in Task { @MainActor [weak self] in self?.note { $0.built(token, part) } } }
        do {
            let counts = try await stageSource(sourceId: sourceId, folder: folder, client: client, token: token, built: built)
            try await library.store.rebuild(serverInUse: sourceId) { part in built(0.5 + 0.5 * part) }
            // The address's music is in the library: a whole copy of it was taken in, whatever
            // the steps after it do.
            await setMark(.copyOf, sourceId, account.id)
            awaiting = false
            note { $0.swapped(token) }
            for (index, step) in steps.enumerated() {
                if Task.isCancelled { break }
                note { $0.settling(token, Double(index + 1) / Double(steps.count + 1)) }
                await step.run()
            }
            // A copy cut short saves nothing of itself, so it is made again.
            try Task.checkCancellation()
            await setMark(.sourceId, account.id, sourceId)
            await setMark(.syncedAt, account.id, String(epochNowMs()))
            await setMark(.songs, account.id, String(counts.songs))
            await setMark(.albums, account.id, String(counts.albums))
            await setMark(.rowsVersion, account.id, String(rowsVersion))
            problem = nil
            await refreshLast()
            note { $0.done(token) }
        } catch let error where isCancellation(error) {
            // A copy stopped says nothing.
        } catch {
            let words = userMessage(error)
            problem = words
            note { $0.failed(token, words) }
        }
    }

    /// Reads the server library and stages its source rows in scoped steps so raw responses are
    /// released before `replaceSource` and staged rows are released before `rebuild`.
    private func stageSource(sourceId: String, folder: String?, client: SubsonicClient, token: Int,
                             built: @escaping @Sendable (Double) -> Void) async throws -> (songs: Int, albums: Int) {
        let catalog = try await fetchAndBuildCatalog(sourceId: sourceId, folder: folder, client: client, token: token, built: built)
        let songs = catalog.tracks.count
        let albums = catalog.albums.count
        note {
            $0.staged(token, songs: songs, albums: albums)
            $0.built(token, 0.15)
        }
        try Task.checkCancellation()
        try await library.store.replaceSource(sourceId, tracks: catalog.tracks, albums: catalog.albums, artists: catalog.artists) { part in
            built(0.15 + 0.35 * part)
        }
        return (songs, albums)
    }

    private func fetchAndBuildCatalog(sourceId: String, folder: String?, client: SubsonicClient, token: Int,
                                      built: @escaping @Sendable (Double) -> Void) async throws -> ServerCatalog {
        let read = try await client.readLibrary(folder: folder) { progress in
            Task { @MainActor [weak self] in self?.note { $0.read(token, progress) } }
        }
        try Task.checkCancellation()
        note { $0.building(token) }
        return await Task.detached(priority: .utility) { buildServerCatalog(sourceId, read) { part in built(0.15 * part) } }.value
    }

    /// Removes the music of every server no longer kept. A signed-out server is still kept, so
    /// signing in again needs no new copy.
    private func dropUnkept() async {
        let kept = Set(session.servers.map(\.sourceId))
        let store = library.store
        let gone = ((try? await store.sourceIds()) ?? []).filter { isServerSource($0) && !kept.contains($0) }
        // Each source's copy record goes with its rows.
        for source in gone { try? await store.deleteSource(source) }
        // Playlists kept with a server that is gone stay, only on the phone.
        try? await store.unlinkServersExcept(Array(kept))
    }

    private func refreshLast() async {
        guard let account else {
            last = nil
            return
        }
        let id = account.id
        let sourceId = await mark(.sourceId, id)
        let at = await mark(.syncedAt, id).flatMap { Int64($0) }
        let songs = await mark(.songs, id).flatMap { Int($0) } ?? 0
        let albums = await mark(.albums, id).flatMap { Int($0) } ?? 0
        // Another account came into use while these were read: its own arrival reads them again.
        guard self.account?.id == id else { return }
        guard let sourceId, let at else {
            last = nil
            return
        }
        last = LastSync(accountId: id, sourceId: sourceId, at: at, songs: songs, albums: albums)
    }
}
