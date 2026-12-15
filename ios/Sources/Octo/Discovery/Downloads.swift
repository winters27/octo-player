import Foundation
import Observation
import OctoKit
import Synchronization

// When to look for downloads in the library after asking for one, on a server that does not say
// how its downloads are going: a little later, and once more for slow ones.
private let checkAfterMs: [Int64] = [2 * 60_000, 8 * 60_000]

// How often Octo's admin pages are read while downloads are on their way, for how long, and how
// many times the library is copied again for one finished song.
private let watchEveryMs: Int64 = 20_000
private let watchForMs: Int64 = 30 * 60_000
private let syncsPerSong = 3

/// Finds that have not come up for this long are let go.
private let forgetMs: Int64 = 30 * 24 * 60 * 60_000

/// How long a server that could not say how its downloads are going is believed, before it is
/// asked again (it may have been updated meanwhile).
private let recheckSupportMs: Int64 = 10 * 60_000

/// Outcome of asking the server to download a song or album found online. `refusal` says why the
/// app did not ask: this account's add does not download songs found online.
struct DownloadAskResult: Sendable {
    let asked: Bool
    let error: String?
    var refusal: String? = nil
}

/// Leave to ask the server to download a song found online. Only this file makes one, so every ask
/// goes through `Downloads.addOutside` or `Downloads.addOutsideAlbum`, which read first what this
/// account's add does.
struct OutsideDownloadOk {
    fileprivate init() {}
}

private let downloadServerUnreachable = "Could not reach the server"

/// Downloading songs found online into the library. On Octo, starring a find from an Octo app
/// makes the server download it; once the library has the song, the find is linked to it (not
/// liked). A server that says how its downloads are going is asked every few seconds while any
/// is on its way; others are looked at again on a timer. The finds are kept in the library
/// database, under their server's source.
@MainActor
@Observable
final class Downloads {
    /// Every find asked for, by its id on the server, and how its download is going.
    private(set) var phases: [String: DownloadPhase] = [:]
    /// Each find now in the library, by its id on the server, and the library song it became. Nil
    /// until first read, so a row can tell a song that was already in the library from one that
    /// arrives while it is shown.
    private(set) var adoptions: [String: String]?
    /// Songs asked for from this phone on the server in use that have not reached the library.
    private(set) var asked: [AskedSong] = []
    /// Goes up by one each time downloads join the library, so pages that hold what the server
    /// said can ask again.
    private(set) var arrived = 0
    /// Whether the server in use lists its downloads, as far as is known.
    private(set) var lists = true

    @ObservationIgnored private let session: Session
    @ObservationIgnored private let library: Library
    @ObservationIgnored private let sync: ServerSync
    @ObservationIgnored private let announce: @MainActor (String, Bool) -> Void
    /// What an add on a song found online does for the account in use. `AppParts` hands it the
    /// family's answer; until then it is the server's mode alone.
    @ObservationIgnored var outsideAdd: @MainActor () -> OutsideAdd
    /// Ensures the Family plan has been loaded before background callers read `outsideAdd()`.
    @ObservationIgnored var ensureFamilyPlan: @MainActor () async -> Void = {}
    /// Saves a song found online to Family's Saved, or takes it off.
    @ObservationIgnored var saveOutside: @MainActor (Song) -> Void = { _ in }
    /// Idempotently saves a song found online to Family's Saved and awaits server confirmation.
    @ObservationIgnored var saveOutsideAndWait: @MainActor (Song) async -> DownloadAskResult = { _ in
        DownloadAskResult(asked: false, error: downloadServerUnreachable)
    }
    /// Every find asked for, as the follower reads them, kept from the library database.
    @ObservationIgnored private var rows: [FindSong] = []
    /// Albums being asked for now: from the tap until the downloads list holds every song the add
    /// asked for, so the plus never shows between.
    private(set) var askingAlbums: Set<String> = []
    /// The finds each album's last add here asked for, by album: what its card counts as missing
    /// while the app runs. An empty set is an album whose songs were all owned already.
    private(set) var expectedAlbums: [String: Set<String>] = [:]
    /// Each album's finds asked for: `expectedAlbums`, joined by every find asked for that names
    /// the album. Nil until the finds have been read once.
    private(set) var albumFindIds: [String: Set<String>]?
    /// The songs of each album's last ask among the finds asked for, for a card after a relaunch,
    /// when `expectedAlbums` has nothing for it. Nil until the finds have been read once.
    private(set) var albumAsks: [String: Set<String>]?
    /// Finds already in the library when last read, to tell which arrived since.
    @ObservationIgnored private var known: Set<String>?
    @ObservationIgnored private lazy var tracker = ProgressWatch(host: DownloadsHost(self))
    @ObservationIgnored private let arrivals = Arrivals()
    @ObservationIgnored private var following = false
    /// Counts the follows started, so a canceled one never touches a newer one's state.
    @ObservationIgnored private var followRun = 0
    @ObservationIgnored private var checks: Task<Void, Never>?
    @ObservationIgnored private var recheck: Task<Void, Never>?
    @ObservationIgnored private var support: [String: (yes: Bool, at: Int64)] = [:]
    @ObservationIgnored private var failedBefore = Set<String>()
    @ObservationIgnored private var lastSource: String?
    @ObservationIgnored private var findsWatch: Watch<Int>?
    @ObservationIgnored private var appForeground = false
    @ObservationIgnored private var shortcutWatchers = 0

    /// A song Octo's admin pages list as downloaded.
    struct AdminDownload: Sendable {
        var title: String
        var artist: String
    }

    /// Octo's admin pages, once another part of the app can reach them: where they answer now for
    /// the server in use (nil when away from home or not on Octo), and the songs they list as
    /// downloaded there. A failed read throws.
    struct AdminPages {
        var locate: @MainActor () async -> URL?
        var downloaded: @MainActor (_ base: URL) async throws -> [AdminDownload]
    }

    @ObservationIgnored var adminPages: AdminPages?

    /// `announce` shows a line: the words, and whether it marks something done.
    init(session: Session, library: Library, sync: ServerSync, announce: @escaping @MainActor (String, Bool) -> Void) {
        self.session = session
        self.library = library
        self.sync = sync
        self.announce = announce
        outsideAdd = { [weak session] in outsideActions(nil, mode: session?.outsideMusic ?? .unreported).add }
        lastSource = sourceInUse
        tracker.foreground = false
        tracker.changed = { [weak self] in Task { @MainActor in self?.liveChanged() } }
        findsWatch = Watch({ [weak library] in library?.findsVersion ?? 0 }) { [weak self] _ in
            Task { await self?.reload() }
        }
        sync.afterSync("finds") { [weak self] in await self?.afterSync() }
        Task { await reload() }
    }

    /// The source of the server in use, while one is signed in.
    private var sourceInUse: String? { session.client == nil ? nil : session.active?.sourceId }

    func phase(_ songId: String) -> DownloadPhase { phases[findServerId(songId)] ?? .none }

    /// The library track id an online find became, normalizing with `findServerId` so callers
    /// passing either `"ext-123"` or `"find:ext-123"` match `adoptions`.
    func adoptedId(for songId: String) -> String? {
        let bare = findServerId(songId)
        if let adopted = adoptions?[bare], !adopted.isEmpty { return adopted }
        if let adopted = adoptions?[findId(bare)], !adopted.isEmpty { return adopted }
        return nil
    }

    /// Called after a song or an album was asked for, so the server downloads list looks now.
    @ObservationIgnored var onAsk: (@MainActor () -> Void)?

    /// The finds whose download has arrived in the library.
    var adopted: Set<String> { Set(phases.filter { $0.value == .done }.keys) }

    private static let maxLibraryCache = 256
    /// Library songs that finds became, as last read, so a find's row can turn into its song.
    private(set) var librarySongs: [String: Song] = [:]
    /// The same songs as library rows.
    private(set) var libraryTracks: [String: LibraryTrack] = [:]
    @ObservationIgnored private var librarySongOrder: [String] = []
    @ObservationIgnored private var lookingUp = Set<String>()
    @ObservationIgnored private var lookupGeneration = 0

    /// Drops cached library rows for adopted finds (on server switch or memory warning).
    func clearMemory() {
        lookupGeneration += 1
        librarySongs = [:]
        libraryTracks = [:]
        librarySongOrder = []
        lookingUp = []
    }

    /// The library song a find became, as last read; nil until it has been read.
    func librarySong(_ id: String) -> Song? { librarySongs[id] }

    /// The library row a find became, as last read; nil until it has been read.
    func libraryTrack(_ id: String) -> LibraryTrack? { libraryTracks[id] }

    /// The same, for the pages that resolve what the server sent.
    func lastSeenLibrarySong(_ id: String) -> Song? { librarySongs[id] }

    /// Reads a library song a find became, once, so its row can turn into it.
    func lookUpLibrarySong(_ id: String) {
        guard librarySongs[id] == nil, !lookingUp.contains(id) else { return }
        lookingUp.insert(id)
        let gen = lookupGeneration
        Task {
            defer {
                if self.lookupGeneration == gen { self.lookingUp.remove(id) }
            }
            if let track = await library.track(id) {
                guard self.lookupGeneration == gen else { return }
                libraryTracks[id] = track
                librarySongs[id] = track.asSong
                librarySongOrder.removeAll { $0 == id }
                librarySongOrder.append(id)
                while librarySongOrder.count > Self.maxLibraryCache {
                    let evicted = librarySongOrder.removeFirst()
                    librarySongs[evicted] = nil
                    libraryTracks[evicted] = nil
                }
            }
        }
    }

    func state(_ songId: String) -> DownloadState { phase(songId).state }

    /// Whether the server keeps a log of its downloads that the downloads sheet can show.
    var keepsLog: Bool { session.profile?.lists(octoAcquisitions, version: 2) ?? false }

    /// What the server in use does with songs found online.
    var outsideMusic: OutsideMusic { session.outsideMusic }

    /// A find's button is on screen until the answer is called, so its progress is asked for more
    /// often. A button on screen also means the app is in front.
    func showing(_ songId: String) -> @Sendable () -> Void {
        appForeground = true
        syncTrackerForeground()
        return tracker.show(findServerId(songId))
    }

    /// Temporarily raises polling cadence while a background Shortcut awaits download adoption,
    /// restoring `tracker.foreground` to the app's real foreground state when stopped.
    func watchingForShortcut(_ songId: String) -> @Sendable () -> Void {
        shortcutWatchers += 1
        syncTrackerForeground()
        let release = tracker.show(findServerId(songId))
        let stopped = Mutex(false)
        return { [weak self] in
            let first = stopped.withLock { flag -> Bool in
                if flag { return false }
                flag = true
                return true
            }
            guard first else { return }
            release()
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.shortcutWatchers = max(0, self.shortcutWatchers - 1)
                self.syncTrackerForeground()
            }
        }
    }

    /// Whether the app is in front. The server is asked less often while it is not.
    func setForeground(_ front: Bool) {
        appForeground = front
        syncTrackerForeground()
    }

    private func syncTrackerForeground() {
        tracker.foreground = appForeground || shortcutWatchers > 0
    }

    /// Adds a song found online for a background Shortcut: loads Family permissions first, then
    /// downloads, idempotently saves to Family Saved, or refuses honestly.
    func addOutsideForShortcut(_ song: Song) async -> DownloadAskResult {
        await ensureFamilyPlan()
        let add = outsideAdd()
        switch outsideRoute(add) {
        case .askDownload:
            return await requestResult(OutsideDownloadOk(), song)
        case .toggleSave:
            return await saveOutsideAndWait(song)
        case .refuse:
            return DownloadAskResult(asked: false, error: nil, refusal: refusalNote(outsideMusic, add))
        }
    }

    /// Adds a song found online the way this account adds one: asks the server to download it,
    /// saves it to Family's Saved, or asks nothing and says why. A download that failed is asked
    /// for again the same way.
    func addOutside(_ song: Song, announceError: Bool = true) async -> DownloadAskResult {
        let add = outsideAdd()
        switch outsideRoute(add) {
        case .askDownload:
            let result = await requestResult(OutsideDownloadOk(), song)
            if !result.asked, announceError, let error = result.error {
                announce("Could not add \"\(song.title)\": \(error)", false)
            }
            return result
        case .toggleSave:
            saveOutside(song)
            return DownloadAskResult(asked: true, error: nil)
        case .refuse:
            let note = refusalNote(outsideMusic, add)
            if announceError { announce(note, false) }
            return DownloadAskResult(asked: false, error: nil, refusal: note)
        }
    }

    /// Adds a whole album found online, only for an account whose add downloads; any other says
    /// why and asks nothing.
    @discardableResult
    func addOutsideAlbum(_ albumId: String, title: String, songs: () async throws -> [Song]) async -> Bool {
        let add = outsideAdd()
        guard albumAddShown(add) else {
            announce(refusalNote(outsideMusic, add), false)
            return false
        }
        return await addAlbum(OutsideDownloadOk(), albumId, title: title, songs: songs)
    }

    /// Adds a whole album found online for a background Shortcut without phone-only UI toasts.
    /// Loads Family permissions first, enforces `albumAddShown`, fetches tracks, and requests the album.
    func addOutsideAlbumForShortcut(_ albumId: String, title: String, songs: () async throws -> [Song]) async -> DownloadAskResult {
        await ensureFamilyPlan()
        let add = outsideAdd()
        guard albumAddShown(add) else {
            return DownloadAskResult(asked: false, error: nil, refusal: refusalNote(outsideMusic, add))
        }
        guard askingAlbums.insert(albumId).inserted else {
            return DownloadAskResult(asked: true, error: nil)
        }
        defer { askingAlbums.remove(albumId) }
        let all: [Song]
        do {
            all = try await songs()
        } catch {
            return DownloadAskResult(asked: false, error: userMessage(error))
        }
        guard let walked = albumWalk(all, arrived: { state($0) == .done }) else {
            return DownloadAskResult(asked: false, error: "Album \"\(title)\" has no downloadable songs.")
        }
        let outcome = await requestAlbumResult(OutsideDownloadOk(), albumId, songs: all, title: title)
        guard outcome.asked else { return outcome }
        expectedAlbums[albumId] = walked
        refreshAlbums()
        return outcome
    }

    /// Asks the server to download one find, returning whether it was asked and any plain error.
    /// An account whose add does not download is never asked for one: the answer says why.
    func requestResult(_ ok: OutsideDownloadOk, _ song: Song) async -> DownloadAskResult {
        guard song.isExternal else { return DownloadAskResult(asked: false, error: nil) }
        let add = outsideAdd()
        guard mayDownloadOutside(add) else {
            return DownloadAskResult(asked: false, error: nil, refusal: refusalNote(outsideMusic, add))
        }
        guard let client = session.client, let source = sourceInUse else {
            return DownloadAskResult(asked: false, error: downloadServerUnreachable)
        }
        var normalized = song
        normalized.id = findServerId(song.id)
        do {
            try await client.star(songId: normalized.id)
        } catch {
            return DownloadAskResult(asked: false, error: userMessage(error))
        }
        await keep([normalized], source: source, requestedAt: epochNowMs())
        SearchModel.hintAdded()
        arrivals.askedSong(normalized.id, title: normalized.title)
        onAsk?()
        tracker.retry(normalized.id)
        follow()
        return DownloadAskResult(asked: true, error: nil)
    }

    /// Asks the server to download a whole album found online, returning whether it was asked and
    /// any plain error; never for an account whose add does not download.
    func requestAlbumResult(_ ok: OutsideDownloadOk, _ albumId: String, songs: [Song], title: String = "") async -> DownloadAskResult {
        let add = outsideAdd()
        guard mayDownloadOutside(add) else {
            return DownloadAskResult(asked: false, error: nil, refusal: refusalNote(outsideMusic, add))
        }
        guard let client = session.client, let source = sourceInUse else {
            return DownloadAskResult(asked: false, error: downloadServerUnreachable)
        }
        do {
            try await client.star(albumId: albumId)
        } catch {
            return DownloadAskResult(asked: false, error: userMessage(error))
        }
        let finds = songs.filter(\.isExternal).map { song in
            var copy = song
            if copy.albumId?.isEmpty != false { copy.albumId = albumId }
            return copy
        }
        await keep(finds, source: source, requestedAt: epochNowMs())
        SearchModel.hintAdded()
        onAsk?()
        let coming = finds.filter { state($0.id) != .done }
        let named = title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? (coming.first?.album ?? "") : title
        arrivals.askedAlbum(named, findIds: coming.map(\.id))
        for song in coming { tracker.retry(song.id) }
        follow()
        return DownloadAskResult(asked: true, error: nil)
    }

    /// Asks for an album from its page or a card: `songs` reads its songs (the page hands its own),
    /// then the album is asked for as `requestAlbumResult` does. The album is marked as being asked
    /// for before anything starts, and a second ask while it is does nothing (answering true). An
    /// album whose songs cannot be read, or that lists none, is not asked for. A failure says so.
    @discardableResult
    func addAlbum(_ ok: OutsideDownloadOk, _ albumId: String, title: String, songs: () async throws -> [Song]) async -> Bool {
        guard askingAlbums.insert(albumId).inserted else { return true }
        defer { askingAlbums.remove(albumId) }
        let all: [Song]
        do {
            all = try await songs()
        } catch {
            announce("Could not add \"\(title)\": \(userMessage(error))", false)
            return false
        }
        // The finds this ask starts or carries on (albumWalk); nil for an album that lists none.
        guard let walked = albumWalk(all, arrived: { state($0) == .done }) else {
            announce("Could not add \"\(title)\"", false)
            return false
        }
        let outcome = await requestAlbumResult(ok, albumId, songs: all, title: title)
        guard outcome.asked else {
            let line = outcome.refusal ?? outcome.error.map { "Could not add \"\(title)\": \($0)" } ?? "Could not add \"\(title)\""
            announce(line, false)
            return false
        }
        // `requestAlbumResult` has kept the finds and worked the phases out again before it answers, so
        // `phases` lists every walked find by now and the album can stop being asked for.
        expectedAlbums[albumId] = walked
        refreshAlbums()
        return true
    }

    /// Works each album's finds and last ask out again from the finds asked for on the server in use.
    private func refreshAlbums() {
        let here = sourceInUse
        let mine = rows.filter { $0.sourceId == here }
        albumFindIds = albumFinds(mine, walked: expectedAlbums)
        albumAsks = albumLastAsks(mine)
    }

    /// A download taken off the server's list with Remove: the find it was asked for with (or the
    /// not yet arrived songs of the album, `removedAlbumIds`) is no longer asked for, so its add
    /// comes back.
    func forgetAsked(_ row: DownloadRow) async {
        guard let source = sourceInUse, let serverId = row.askedId else { return }
        try? await library.store.forgetAsked(sourceId: source, serverId: serverId, albumIds: removedAlbumIds(row))
        await reload()
    }

    /// A pull on a page: asks the server how its downloads are going now.
    func refreshProgress() async {
        if following {
            tracker.wake()
            return
        }
        if !watchedWaiting().isEmpty, await reportsProgress() { follow() }
    }

    /// At start and whenever another kept server comes into use: the last one's downloads are no
    /// longer asked about, and this one's own carry on being followed.
    func resume() async {
        if sourceInUse != lastSource {
            lastSource = sourceInUse
            checks?.cancel()
            checks = nil
            following = false
            followRun += 1
            expectedAlbums = [:]
            askingAlbums = []
            clearMemory()
            tracker.reset()
            refresh()
            refreshAlbums()
        }
        guard session.client != nil else { return }
        if !watchedWaiting().isEmpty, await reportsProgress() { follow() }
    }

    // MARK: Finds kept in the library database

    /// Keeps finds, or updates the ones kept with what the server says of them now, and marks them
    /// asked for.
    private func keep(_ songs: [Song], source: String, requestedAt: Int64) async {
        let now = epochNowMs()
        let finds = songs.map { song -> OnlineSong in
            var normalized = song
            normalized.id = findServerId(song.id)
            return normalized.toFind(sourceId: source, now: now)
        }
        let store = library.store
        _ = try? await store.keepFinds(finds)
        for find in finds { try? await store.setRequested(find.id, at: requestedAt) }
        await reload()
    }

    /// Reads the finds asked for again, and tells of any that reached the library since.
    private func reload() async {
        let found = (try? await library.store.requestedFinds()) ?? []
        rows = found.map(\.asFindSong)
        refreshAlbums()
        let adopted = Set(found.filter { !$0.adoptedId.isEmpty }.map(\.nativeId))
        if let before = known {
            let landed = adopted.subtracting(before)
            if !landed.isEmpty {
                arrived += 1
                for id in landed.sorted() { if let words = arrivals.landed(id) { announce(words, true) } }
            }
        }
        known = adopted
        refresh()
    }

    /// After each copy of the server's library: a download that has arrived is linked to its
    /// library song, and old finds are let go.
    private func afterSync() async {
        guard let source = sourceInUse else { return }
        let store = library.store
        let kept = session.servers.map(\.sourceId) + [source]
        // Finds in the saved queue stay, so the queue comes back whole.
        let queued = await QueueFile.standard.read()?.trackIds ?? []
        try? await store.pruneFinds(sourceId: source, kept: kept, before: epochNowMs() - forgetMs, queued: queued)
        await forgetDeleted(source)
        let waiting = (try? await store.waitingFinds()) ?? []
        guard !waiting.isEmpty else { return }
        let keys = Array(Set(waiting.flatMap { titleKeys($0.title) }))
        let candidates = ((try? await store.tracksWithKeys(keys)) ?? []).filter { !isFind($0.id) }
        let adopted = OctoKit.adoptions(waiting, candidates)
        for find in waiting {
            if let track = adopted[find.id] { try? await store.adopt(find.id, trackId: track.id) }
        }
    }

    /// A find whose library song this server's library no longer holds, as when it was deleted
    /// there, is neither asked for nor arrived: it offers its add again, not a check for a song
    /// that is gone. Not after a copy that found no songs at all, nor when the library can't be
    /// read.
    private func forgetDeleted(_ source: String) async {
        let store = library.store
        guard let adopted = try? await store.findsAdopted(sourceId: source), !adopted.isEmpty,
              let count = try? await store.trackCount(sourceId: source), count > 0,
              let present = try? await store.tracksByIdsUnordered(Array(Set(adopted.map(\.adoptedId))))
        else { return }
        try? await store.forgetFinds(goneFinds(adopted, present: Set(present.map(\.id))))
    }

    // MARK: Following

    /// The songs asked for lately on the server in use: another kept server's are followed once it
    /// is in use again.
    fileprivate func watchedWaiting() -> [FindSong] {
        guard let here = sourceInUse else { return [] }
        let now = epochNowMs()
        return rows.filter { $0.sourceId == here && $0.requestedAt > 0 && $0.adoptedId.isEmpty && now - $0.requestedAt < giveUpMs }
    }

    /// Follows the downloads asked for: by asking the server how they are going when it can say;
    /// otherwise by copying the library again once Octo's admin pages list one as finished, when
    /// they can be reached, or a little later, and once more after that for slow ones.
    private func follow() {
        if following {
            tracker.wake()
            return
        }
        checks?.cancel()
        followRun += 1
        let run = followRun
        checks = Task { [weak self] in
            guard let self else { return }
            if await self.reportsProgress() {
                guard !Task.isCancelled, run == self.followRun else { return }
                self.following = true
                let done = await self.tracker.run()
                // A newer run may have started meanwhile; only this run's own flag is cleared.
                if run == self.followRun { self.following = false }
                if done || Task.isCancelled { return }
            }
            guard !Task.isCancelled else { return }
            if let pages = self.adminPages, let base = await pages.locate() {
                await self.watch(base, pages)
            } else {
                await self.checkOnTimer()
            }
        }
    }

    /// Reads the admin pages until every download asked for has arrived, or for half an hour; a
    /// song listed there as finished has the library copied again, at most three times.
    private func watch(_ base: URL, _ pages: AdminPages) async {
        var syncs: [String: Int] = [:]
        let until = epochNowMs() + watchForMs
        while epochNowMs() < until {
            try? await Task.sleep(for: .milliseconds(watchEveryMs))
            if Task.isCancelled { return }
            let waiting = watchedWaiting()
            if waiting.isEmpty { return }
            guard let finished = try? await pages.downloaded(base) else { continue }
            let due = waiting.filter { find in finished.contains { sameRecording($0.title, $0.artist, find.title, find.artist) } }
                .filter { (syncs[$0.id] ?? 0) < syncsPerSong }
            if !due.isEmpty {
                for find in due { syncs[find.id, default: 0] += 1 }
                sync.syncNow()
            }
        }
    }

    private func checkOnTimer() async {
        var waited: Int64 = 0
        for at in checkAfterMs {
            try? await Task.sleep(for: .milliseconds(at - waited))
            if Task.isCancelled { return }
            waited = at
            sync.syncNow()
        }
    }

    /// Whether the server in use says how its downloads are going: from what it listed at sign-in,
    /// or by asking, since it may have been updated since.
    private func reportsProgress() async -> Bool {
        guard let source = sourceInUse, let client = session.client else { return false }
        if session.extensions.contains("\(octoAcquisitions):1") {
            lists = true
            return true
        }
        let now = epochNowMs()
        if let known = support[source], known.yes || now - known.at < recheckSupportMs { return known.yes }
        // Out of reach, busy or refusing the sign-in: not noted, asked again next time.
        guard let yes = await client.supportsIfKnown(octoAcquisitions, version: 1) else { return false }
        noteSupport(source, yes)
        return yes
    }

    fileprivate func noteSupport(_ source: String, _ yes: Bool) {
        support[source] = (yes, epochNowMs())
        lists = yes
        refresh()
    }

    fileprivate func acquisitions() async throws -> [Acquisition]? {
        guard let client = session.client, let source = sourceInUse else { return nil }
        do {
            return try await client.acquisitions()
        } catch is OctoError {
            // An older server without the call: back to the old ways.
            noteSupport(source, false)
            return nil
        }
    }

    /// Brings one finished song into the library by its server id: the library song it became,
    /// when the server has it in the library now.
    fileprivate func takeIn(_ libraryId: String) async -> String? {
        await sync.takeInSong(libraryId)
    }

    /// Links a find to the library song it became. Downloading is not liking, so the song is not
    /// hearted; that stays the listener's call.
    fileprivate func adopt(_ serverId: String, _ trackId: String) async {
        let store = library.store
        guard let find = try? await store.find(findId(serverId)), find.adoptedId.isEmpty,
              (try? await store.track(trackId)) != nil
        else { return }
        try? await store.adopt(find.id, trackId: trackId)
        await reload()
    }

    /// Copies the library again and waits for it; songs that arrived are adopted along the way.
    fileprivate func syncAndWait() async {
        _ = await sync.syncNowAndWait()
    }

    // MARK: Phases

    private func liveChanged() {
        let failedNow = Set(tracker.live.compactMap { id, phase -> String? in
            if case .failed = phase { return id }
            return nil
        })
        // An album whose last song failed is settled too.
        for id in failedNow.subtracting(failedBefore) {
            if let words = arrivals.failed(id) { announce(words, false) }
        }
        failedBefore = failedNow
        refresh()
    }

    /// Works the phases out again, and again when the first ask still taken as on its way runs out.
    private func refresh() {
        let here = sourceInUse
        let mine = rows.filter { $0.sourceId == here }
        let inputs = PhaseInputs(rows: mine.filter { $0.requestedAt > 0 || !$0.adoptedId.isEmpty }, live: tracker.live,
                                 listedSince: tracker.listedSince, lists: lists, sourceId: here)
        let now = epochNowMs()
        let next = phasesOf(inputs, now: now)
        if next != phases { phases = next }
        var adopted: [String: String] = [:]
        for row in mine where !row.adoptedId.isEmpty { adopted[row.id] = row.adoptedId }
        if adoptions != adopted { adoptions = adopted }
        let nowAsked = askedSongs(rows, sourceId: here)
        if nowAsked != asked { asked = nowAsked }
        recheck?.cancel()
        if let wait = recheckMs(inputs, now: now) {
            recheck = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(wait))
                if !Task.isCancelled { self?.refresh() }
            }
        }
    }
}

/// The downloads follower's line to the rest of the app.
private final class DownloadsHost: AcquisitionHost, @unchecked Sendable {
    weak var downloads: Downloads?

    @MainActor init(_ downloads: Downloads) { self.downloads = downloads }

    func waiting() async -> [FindSong] { await MainActor.run { downloads?.watchedWaiting() ?? [] } }

    func acquisitions() async throws -> [Acquisition]? {
        guard let downloads = await MainActor.run(body: { self.downloads }) else { return nil }
        return try await downloads.acquisitions()
    }

    func takeIn(_ libraryId: String) async throws -> String? {
        guard let downloads = await MainActor.run(body: { self.downloads }) else { return nil }
        return await downloads.takeIn(libraryId)
    }

    func adopt(_ findId: String, _ trackId: String) async {
        guard let downloads = await MainActor.run(body: { self.downloads }) else { return }
        await downloads.adopt(findId, trackId)
    }

    func syncAndWait() async throws {
        guard let downloads = await MainActor.run(body: { self.downloads }) else { return }
        await downloads.syncAndWait()
    }
}
