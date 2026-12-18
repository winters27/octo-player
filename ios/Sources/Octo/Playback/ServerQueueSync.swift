import Foundation
import Observation
import OctoKit
import UIKit

/// How long the queue has to stay put before it is saved on the server.
private let saveAfterMs = 10_000

/// Coming back to the front more often than this asks the server only once.
private let checkEveryMs = 30_000

/// How long the queue has to reach a server being left.
private let leaveSaveMs = 3_000

/// A queue ready to load: its songs, the current one, and where in it.
struct ResumeQueue {
    let trackIds: [String]
    let index: Int
    let positionMs: Int
}

/// Keeps the play queue on the server, so another device (or another app) can carry on from it,
/// and tells the Connect strip about a queue saved elsewhere. Saves a short while after the queue
/// or the song changes, at a pause, on leaving the app when this phone played or changed the
/// queue since its last save, and each minute while it plays with Octo Connect not online. A save
/// that fails stays owed and is sent again when the network comes back or the app returns, unless
/// a newer queue was saved meanwhile or an hour has passed.
@MainActor
@Observable
final class ServerQueueSync {
    /// "Sync play queue with the server", on unless switched off, as the Server page and backups
    /// keep it.
    var enabled: Bool { ServerSyncChoices().syncQueue }

    /// The Connect strip, told about the queue saved on the server.
    @ObservationIgnored weak var offers: ConnectOffers?
    /// Whether Octo Connect is online now; while it is not and music plays, saves come each minute.
    @ObservationIgnored var connectOnline: @MainActor () -> Bool = { false }
    /// The queue as the player has it now, for a save owed from before.
    @ObservationIgnored var current: @MainActor () -> (snapshot: QueueSnapshot, items: [QueueItem])? = { nil }
    /// Whether music plays here now: a save that reaches the server while it does is soon owed again.
    @ObservationIgnored var isPlaying: @MainActor () -> Bool = { false }

    @ObservationIgnored private let session: Session
    /// The choice as last seen, so turning it off is caught once.
    @ObservationIgnored private var wasEnabled = ServerSyncChoices().syncQueue
    @ObservationIgnored private var choiceWatch: NSObjectProtocol?
    @ObservationIgnored private let data: DataServices?
    @ObservationIgnored private let store = UserDefaults(suiteName: "server_queue") ?? .standard
    @ObservationIgnored private var pending: Task<Void, Never>?
    @ObservationIgnored private var saving: Task<Bool, Never>?
    /// What the server was last sent, by account, so the same queue is not sent twice.
    @ObservationIgnored private var lastSent: (account: String, queue: ServerQueue)?
    @ObservationIgnored private var lastCheck = 0
    /// The restored queue's songs and current place, until something changes.
    @ObservationIgnored private var baseline: (ids: [String], index: Int)?
    @ObservationIgnored private var skipPauseSave = false
    /// Since when this phone has played or changed the queue without a save reaching the server.
    @ObservationIgnored private var owedSince: Int?
    /// When the last save reached the server, on this phone's clock.
    @ObservationIgnored private var lastSaveAt = 0
    /// The saves running now and when the minute's floor last fired.
    @ObservationIgnored private var gate = QueueSaveGate()
    /// The queue the server keeps, as last read, for a strip's Resume and an owed save's check.
    @ObservationIgnored private var remoteRead: (account: String, queue: RemoteQueue)?
    @ObservationIgnored private var leaveTask: UIBackgroundTaskIdentifier = .invalid
    @ObservationIgnored private var onlineWatch: UUID?

    init(session: Session, data: DataServices?) {
        self.session = session
        self.data = data
        choiceWatch = NotificationCenter.default.addObserver(forName: UserDefaults.didChangeNotification, object: nil,
                                                             queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.choiceChanged() }
        }
        onlineWatch = OnlineWatch.shared.observe { [weak self] online in
            guard online else { return }
            Task { @MainActor [weak self] in await self?.sendOwed() }
        }
    }

    /// Switching syncing off cancels a save waiting to go and puts the offer away.
    private func choiceChanged() {
        let now = enabled
        guard now != wasEnabled else { return }
        wasEnabled = now
        if !now {
            pending?.cancel()
            pending = nil
            owedSince = nil
            offers?.setSaved(nil)
        }
    }

    func setEnabled(_ on: Bool) {
        ServerSyncChoices().setSyncQueue(on)
        choiceChanged()
    }

    /// The queue the phone brought back from last time. Bringing it back is not a change, so it
    /// is not saved over a newer queue from elsewhere, and it is known as this phone's own when
    /// the server keeps it, also on servers whose saves carry no time.
    func restored(_ snapshot: QueueSnapshot, items: [QueueItem]) {
        baseline = (snapshot.trackIds, snapshot.index)
        guard let server = session.inUse else { return }
        Task { [weak self] in
            guard let self else { return }
            let serverIds = await self.serverIdsOf(server.sourceId, items)
            guard self.baseline?.ids == snapshot.trackIds, self.baseline?.index == snapshot.index,
                  let queue = serverQueueOf(snapshot, serverIdOf: { serverIds[$0] })?.trimmed() else { return }
            self.lastSent = (server.account, queue)
        }
    }

    /// The queue or the current song changed: save once it has settled, on the server in use now.
    func changed(_ snapshot: QueueSnapshot, items: [QueueItem]) {
        let server = session.inUse
        if let baseline, baseline.ids == snapshot.trackIds, baseline.index == snapshot.index { return }
        baseline = nil
        owe()
        pending?.cancel()
        pending = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(saveAfterMs))
            guard !Task.isCancelled, let self, let server else { return }
            await self.save(server, snapshot, items, exact: false)
        }
    }

    /// Music started or stopped here: a phone that played owes the server its place.
    func played(_ playing: Bool) {
        if playing { owe() }
    }

    private func owe() {
        if owedSince == nil { owedSince = epochMs() }
    }

    /// The next pause is one the server asked for (another device has the music now): it saves no queue.
    func skipNextPauseSave() {
        skipPauseSave = true
    }

    /// Playback paused: save now, with the exact position, unless the server asked for the pause.
    func paused(_ snapshot: QueueSnapshot, items: [QueueItem]) {
        if skipPauseSave {
            skipPauseSave = false
            pending?.cancel()
            pending = nil
            owedSince = nil
            return
        }
        saveNow(snapshot, items: items)
    }

    /// Saves the queue now, exactly, as this phone's: a queue moved in from another device is saved once.
    func saveNow(_ snapshot: QueueSnapshot, items: [QueueItem]) {
        let server = session.inUse
        baseline = nil
        pending?.cancel()
        pending = Task { [weak self] in
            guard let self, let server else { return }
            await self.save(server, snapshot, items, exact: true)
        }
    }

    /// Whether a save is due now as the minute's floor: music plays with Octo Connect not online,
    /// the network is up, and no save runs.
    func floorDue(playing: Bool) -> Bool {
        enabled && gate.floorFires(playing: playing, connectOnline: connectOnline(), networkOnline: OnlineWatch.shared.online,
                                   nowMs: Int64(epochMs()))
    }

    /// The app went to the background, or is closing: a save this phone owes goes now, in a
    /// background task of its own; nothing is sent when nothing is owed.
    func leavingApp(_ snapshot: QueueSnapshot, items: [QueueItem]) {
        guard enabled, owedSince != nil, let server = session.inUse, leaveTask == .invalid else { return }
        leaveTask = UIApplication.shared.beginBackgroundTask(withName: "octo-queue-save") { [weak self] in
            MainActor.assumeIsolated { self?.endLeaveTask() }
        }
        pending?.cancel()
        pending = Task { [weak self] in
            guard let self else { return }
            await self.save(server, snapshot, items, exact: true)
            self.endLeaveTask()
        }
    }

    private func endLeaveTask() {
        guard leaveTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(leaveTask)
        leaveTask = .invalid
    }

    /// Leaving a server for another: its queue goes to it now, exactly, and is done before the
    /// next server is in use. A server out of reach does not hold the switch up for long.
    func leaving(_ snapshot: QueueSnapshot, items: [QueueItem]) async {
        guard let server = session.inUse else { return }
        pending?.cancel()
        pending = nil
        baseline = nil
        remoteRead = nil
        offers?.setSaved(nil)
        let work = Task { await self.save(server, snapshot, items, exact: true) }
        // Whichever comes first: the save done, or the time up. The save carries on unwatched.
        let once = Once()
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            Task {
                await work.value
                if once.take() { done.resume() }
            }
            Task {
                try? await Task.sleep(for: .milliseconds(leaveSaveMs))
                if once.take() { done.resume() }
            }
        }
        owedSince = nil
    }

    /// Forgets what was noted for a server taken off the list.
    func forget(_ account: String) {
        for key in [savedKey(account), answeredKey(account), stampKey(account)] { store.removeObject(forKey: key) }
    }

    /// Another server is in use: the queue it keeps is looked at at once.
    func arrived() {
        lastCheck = 0
        remoteRead = nil
        offers?.setSaved(nil)
        check()
    }

    /// The app came to the front: look at the queue the server keeps, and send a save still owed.
    func check() {
        let now = epochMs()
        if now - lastCheck < checkEveryMs { return }
        lastCheck = now
        Task {
            await lookForOffer()
            await sendOwed()
        }
    }

    /// The songs to load for the strip's Resume of the saved queue, which is then not offered again.
    func take(_ saved: SavedQueueOffer) async -> ResumeQueue? {
        guard let account = session.inUse?.account, let read = remoteRead, read.account == account,
              read.queue.changedAt.map(Int64.init) == saved.changedMs else { return nil }
        let remote = read.queue
        let resume: ResumeQueue?
        if let discovery = data?.discovery {
            let tracks = await discovery.resolveFromServer(remote.songs)
            if tracks.isEmpty {
                resume = nil
            } else {
                var index: Int?
                if let current = remote.current, let found = await discovery.resolveFromServer([current]).first {
                    index = tracks.firstIndex { $0.id == found.id }
                }
                resume = ResumeQueue(trackIds: tracks.map(\.id), index: index ?? 0, positionMs: index != nil ? remote.positionMs : 0)
            }
        } else {
            let ids = remote.songs.map(\.id)
            resume = ids.isEmpty ? nil : ResumeQueue(trackIds: ids, index: remote.index, positionMs: remote.positionMs)
        }
        guard let resume else { return nil }
        store.set(Int(saved.changedMs), forKey: answeredKey(account))
        offers?.setSaved(nil)
        return resume
    }

    private func lookForOffer() async {
        guard enabled, let server = session.inUse else {
            offers?.setSaved(nil)
            return
        }
        let indexBased = takesIndex(server)
        let remote: RemoteQueue?
        do {
            remote = indexBased ? try await server.client.playQueueByIndex().map(remoteQueueOf(byIndex:))
                : try await server.client.playQueue().map(remoteQueueOf(byId:))
        } catch {
            // Quietly nothing: the offer is a nicety.
            return
        }
        remoteRead = remote.map { (server.account, $0) }
        let answeredAt = number(answeredKey(server.account)) ?? number(oldAnsweredKey(server.sourceId)) ?? 0
        let ownStamp = number(stampKey(server.account)) ?? number(oldStampKey(server.sourceId))
        let serverNow = offers?.input().serverNowMs ?? Int64(epochMs())
        guard let remote, let current = remote.current, let changedAt = remote.changedAt,
              shouldOfferSavedQueue(remote, ownStamp: ownStamp, answeredUpTo: answeredAt, serverNowMs: serverNow) else {
            offers?.setSaved(nil)
            return
        }
        let sent = lastSent?.account == server.account ? lastSent?.queue : nil
        let own = sent.map { isOwnSaveByContent(remote, sentIds: $0.ids, sentIndex: $0.index) } ?? false
        let others = ConnectBridge.shared?.state.view.others ?? []
        offers?.setSaved(SavedQueueOffer(trackId: current.id, changedMs: Int64(changedAt),
                                         changedBy: resumeSourceName(songId: current.id, recorded: remote.changedBy, others: others),
                                         own: own, title: current.title, artist: current.displayArtist ?? current.artist ?? "",
                                         coverArtId: current.coverArt))
    }

    /// Sends a save still owed from before (one that failed, or one the app left before sending),
    /// unless a newer queue was saved on the server meanwhile or it is more than an hour old.
    private func sendOwed() async {
        guard enabled, let owed = owedSince, let server = session.inUse, gate.mayRetryOwed else { return }
        let ownStamp = number(stampKey(server.account)).map(Int64.init)
        let serverChanged = remoteRead?.account == server.account ? remoteRead?.queue.changedAt.map(Int64.init) : nil
        switch owedSaveStep(owedAtMs: Int64(owed), nowMs: Int64(epochMs()), serverChangedMs: serverChanged, ownStampMs: ownStamp) {
        case .drop, .skip:
            owedSince = nil
        case .send:
            guard let now = current() else { return }
            await save(server, now.snapshot, now.items, exact: true)
        }
    }

    /// A save after a change is skipped when only the position moved; a save at a pause is
    /// skipped only when nothing did. Saves run one at a time. The server's own time for the save
    /// comes with its answer from Octo; from other servers the save is known later by its songs.
    private func save(_ server: ServerInUse, _ snapshot: QueueSnapshot, _ items: [QueueItem], exact: Bool) async {
        let before = saving
        gate.began()
        let run = Task { [weak self] () -> Bool in
            _ = await before?.value
            guard let self, self.enabled else { return false }
            let serverIds = await self.serverIdsOf(server.sourceId, items)
            guard let queue = serverQueueOf(snapshot, serverIdOf: { serverIds[$0] })?.trimmed() else {
                self.owedSince = nil
                return false
            }
            let sent = self.lastSent?.account == server.account ? self.lastSent?.queue : nil
            if sent == queue || (!exact && sent?.ids == queue.ids && sent?.index == queue.index) {
                self.owedSince = nil
                return false
            }
            do {
                let changed = try await server.client.saveQueueReadingChanged(queue.ids, currentIndex: queue.index, positionMs: queue.positionMs,
                                                                              indexBased: self.takesIndex(server))
                self.lastSent = (server.account, queue)
                let now = self.epochMs()
                self.owedSince = self.isPlaying() ? now : nil
                self.lastSaveAt = now
                self.store.set(self.lastSaveAt, forKey: self.savedKey(server.account))
                if let stamp = serverTime(changed) { self.store.set(stamp, forKey: self.stampKey(server.account)) }
                return true
            } catch {
                self.owe()
                playbackLog.info("queue save failed, kept to send again: \(String(describing: type(of: error)), privacy: .public)")
                return false
            }
        }
        saving = run
        let reached = await run.value
        gate.ended(reachedServerAtMs: reached ? Int64(lastSaveAt) : nil)
    }

    /// The server's id for each song that has one: a song streaming from this server, a library
    /// song's copy on it (the lowest id when several), or a find's own id. Stations have none.
    func serverIdsOf(_ sourceId: String, _ items: [QueueItem]) async -> [String: String] {
        var ids: [String: String] = [:]
        for item in items where ids[item.trackId] == nil && !isRadio(item.trackId) {
            if isFind(item.trackId) {
                ids[item.trackId] = String(item.trackId.dropFirst(findPrefix.count))
            } else if let copies = await data?.library.copies(item.trackId), !copies.isEmpty {
                if let lowest = copies.filter({ $0.sourceId == sourceId }).map(\.nativeId).min() { ids[item.trackId] = lowest }
            } else if let streamed = serverSongOf(item.uri, sourceId: sourceId) {
                ids[item.trackId] = streamed
            }
        }
        return ids
    }

    /// Whether the server takes a queue by index: it lists the extension, at any version.
    private func takesIndex(_ server: ServerInUse) -> Bool { server.extensions.contains { $0.hasPrefix(indexBasedQueue + ":") } }

    private func number(_ key: String) -> Int? { store.object(forKey: key) as? Int }

    private func epochMs() -> Int { Int(Date().timeIntervalSince1970 * 1000) }

    // When this phone last saved its queue on a server, the last offer answered there, and the
    // server's own time for that save, for each kept server by its id.
    private func savedKey(_ account: String) -> String { "saved_at@\(account)" }
    private func answeredKey(_ account: String) -> String { "answered_at@\(account)" }
    private func stampKey(_ account: String) -> String { "own_stamp@\(account)" }
    private func oldAnsweredKey(_ sourceId: String) -> String { "answered_at:\(sourceId)" }
    private func oldStampKey(_ sourceId: String) -> String { "own_stamp:\(sourceId)" }
}

/// Says yes to the first that asks, whichever thread it is on, and no after.
private final class Once: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false

    func take() -> Bool {
        lock.withLock {
            defer { done = true }
            return !done
        }
    }
}
