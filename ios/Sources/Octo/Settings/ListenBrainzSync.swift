import Foundation
import Network
import Observation
import OctoKit

/// Sends what is played on this phone to the listener's ListenBrainz profile, or to a listen server of
/// their own, with or without a music server. Each counted play waits in a queue on the phone until it
/// is there; sending never holds up playback or shows a message, and what fails is tried again later.
/// The settings say why plays wait for a server of the listener's own.
@MainActor
@Observable
final class ListenBrainzSync {
    static let shared = ListenBrainzSync()

    /// How many plays are waiting.
    private(set) var queued = 0
    /// Why plays wait for a server of the listener's own.
    private(set) var waiting: String?

    @ObservationIgnored private let settings = AppSettings.shared
    @ObservationIgnored private let listenBrainz: ListenBrainzApi
    @ObservationIgnored private var own: (base: String, api: ListenBrainzApi)?
    @ObservationIgnored private var queue: [Listen]?
    @ObservationIgnored private var started = false
    @ObservationIgnored private var sending = false
    @ObservationIgnored private var sendAgain = false
    /// Whether a send asked for while another ran was one that goes at once.
    @ObservationIgnored private var sendAgainNow = false
    /// Failures in a row, and when the next try is due after them.
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var nextTryAt = Date.distantPast
    @ObservationIgnored private var retry: Task<Void, Never>?
    @ObservationIgnored private let network = NWPathMonitor()

    /// The keychain entry the token is kept under, apart from the server password's, so
    /// signing out of the server keeps ListenBrainz connected.
    static let tokenAccount = "octo.listenbrainz.token"

    private static var version: String { Session.appVersion }

    private static var queueFile: URL {
        let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appendingPathComponent("listenbrainz_queue.json")
    }

    private init() {
        let transport = ListenBrainzTransport(userAgent: octoUserAgent(Session.appVersion))
        listenBrainz = ListenBrainzApi(send: { await transport.send($0) })
    }

    private func api(for base: String) -> ListenBrainzApi? {
        if base.isEmpty { return listenBrainz }
        if let own, own.base == base { return own.api }
        guard let url = ServerAddress.httpURL(base) else { return nil }
        let transport = ListenBrainzTransport(userAgent: octoUserAgent(Session.appVersion), allowed: url)
        let api = ListenBrainzApi(send: { await transport.send($0) }, base: url, ownServer: true)
        own = (base, api)
        return api
    }

    /// At app start: reads what waited from last time and sends it, and again whenever a
    /// connection comes back.
    func start() {
        guard !started else { return }
        started = true
        loadQueue()
        Task { await send(now: true) }
        network.pathUpdateHandler = { path in
            guard path.status == .satisfied else { return }
            Task { @MainActor in await ListenBrainzSync.shared.send(now: true) }
        }
        network.start(queue: DispatchQueue(label: "app.winters.octo.listenbrainz.network"))
    }

    // MARK: What the player tells it

    /// A play counted. It waits in the queue until ListenBrainz has it. Radio streams are left
    /// out by the caller; a song without a title or artist is not kept.
    func played(_ song: PlayedSong, startedAt: Date) {
        let prefs = settings.listenBrainz
        guard prefs.keepsPlays, shouldSend(prefs.sendPlays, reachesServer: song.reachesServer),
              let listen = song.listen(startedAtMs: Int64(startedAt.timeIntervalSince1970 * 1000))
        else { return }
        updateQueue { $0.plusListen(listen) }
        Task { await send(now: false) }
    }

    /// A song started. ListenBrainz shows it as playing now; a failure here does not matter, as
    /// the next song replaces it, except that a refused token needs pasting again.
    func nowPlaying(_ song: PlayedSong) {
        let prefs = settings.listenBrainz
        guard prefs.sends, prefs.nowPlaying, shouldSend(prefs.sendPlays, reachesServer: song.reachesServer),
              let listen = song.listen(startedAtMs: Int64(Date().timeIntervalSince1970 * 1000)),
              let token = token(), let api = api(for: prefs.server)
        else { return }
        Task {
            if await api.playingNow(token, listen, clientVersion: Self.version) == .unauthorized { refused(token, at: prefs.server) }
        }
    }

    // MARK: What the Scrobbling page does

    /// Finds where a typed address takes plays, before any key goes there.
    func find(_ server: OwnListenServer, session: Session) async -> ListenServerFound {
        let isTailscale = server.tries.first.map(ServerAddress.isTailscale) == true
        let looker = ListenLooker(version: Session.appVersion, waits: (server.home && session.onLocalNetwork) || isTailscale)
        let found = await server.find { await looker.look($0) }
        looker.finish()
        if case .missed = found, looker.heldBack {
            if isTailscale { return .missed(SignInWords.tailscaleUnreachable) }
            if server.home && session.onLocalNetwork { return .missed(SignInWords.localNetworkOff) }
        }
        return found
    }

    /// What the Octo server in use sends on by itself, or nil when it sends nothing, cannot say, or
    /// takes too long to.
    func serverListens(_ session: Session) async -> ServerListens? {
        guard session.runsOcto, let client = session.client else { return nil }
        return try? await client.scrobbleLinks().listens
    }

    /// Checks a pasted token with the server it is for (`base`, or blank for ListenBrainz) and, when it
    /// is accepted, keeps both and sends what is waiting. Where the music server already sends its plays
    /// to the same account, a first connection starts with only this phone's songs. The old token is
    /// gone before the new server is written, so neither is ever used with the other's.
    func connect(_ typed: String, base: String = "", session: Session) async -> TokenCheck {
        let clean = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let api = api(for: base) else { return .unreachable }
        let first = !settings.listenBrainz.connected
        async let listens = first ? serverListens(session) : nil
        let check = await api.validate(clean)
        guard case .valid(let user) = check else { return check }
        let same = listenOverlap(await listens, server: listenServerName(base), account: user) == .same
        let store = settings.listenBrainzStore
        let sameServer = (store.string(forKey: AppSettings.Keys.server) ?? "") == base
        let otherUser = sameServer && (store.string(forKey: AppSettings.Keys.user).map { $0 != user } ?? false)
        store.removeObject(forKey: AppSettings.Keys.tokenSealed)
        Keychain.delete(for: Self.tokenAccount)
        store.set(base, forKey: AppSettings.Keys.server)
        Keychain.save(clean, for: Self.tokenAccount)
        store.set(true, forKey: AppSettings.Keys.tokenSealed)
        store.set(user, forKey: AppSettings.Keys.user)
        if same { store.set(SendPlays.phoneOnly.storedName, forKey: AppSettings.Keys.sendPlays) }
        store.set(false, forKey: AppSettings.Keys.needsAttention)
        store.set(true, forKey: AppSettings.Keys.enabled)
        settings.refreshListenBrainz()
        if otherUser { updateQueue { _ in [] } }
        failures = 0
        nextTryAt = .distantPast
        waiting = nil
        Task { await send(now: true) }
        return check
    }

    /// Forgets the token, the user and every waiting play, and switches ListenBrainz off, once a
    /// send in progress has finished.
    func disconnect() async {
        while sending { try? await Task.sleep(for: .milliseconds(100)) }
        let store = settings.listenBrainzStore
        for key in [AppSettings.Keys.tokenSealed, AppSettings.Keys.user, AppSettings.Keys.server, AppSettings.Keys.needsAttention] {
            store.removeObject(forKey: key)
        }
        store.set(false, forKey: AppSettings.Keys.enabled)
        Keychain.delete(for: Self.tokenAccount)
        settings.refreshListenBrainz()
        updateQueue { _ in [] }
        waiting = nil
    }

    func setEnabled(_ on: Bool) {
        settings.listenBrainzStore.set(on, forKey: AppSettings.Keys.enabled)
        settings.refreshListenBrainz()
        if on { Task { await send(now: true) } }
    }

    func setSendPlays(_ mode: SendPlays) {
        settings.listenBrainzStore.set(mode.storedName, forKey: AppSettings.Keys.sendPlays)
        settings.refreshListenBrainz()
    }

    func setNowPlaying(_ on: Bool) {
        settings.listenBrainzStore.set(on, forKey: AppSettings.Keys.nowPlaying)
        settings.refreshListenBrainz()
    }

    /// Puts back the choices from a backup in one go. Who is connected is left as it is, so a saved
    /// token never goes to the backup's server.
    func restoreChoices(enabled: Bool, sendPlays: SendPlays, nowPlaying: Bool, server: String) {
        let store = settings.listenBrainzStore
        if !settings.listenBrainz.connected {
            store.set(server.trimmingCharacters(in: .whitespacesAndNewlines), forKey: AppSettings.Keys.server)
        }
        store.set(enabled, forKey: AppSettings.Keys.enabled)
        store.set(sendPlays.storedName, forKey: AppSettings.Keys.sendPlays)
        store.set(nowPlaying, forKey: AppSettings.Keys.nowPlaying)
        settings.refreshListenBrainz()
    }

    // MARK: Sending

    private func setNeedsAttention() {
        settings.listenBrainzStore.set(true, forKey: AppSettings.Keys.needsAttention)
        settings.refreshListenBrainz()
    }

    /// A token was refused, unless another has been saved since.
    private func refused(_ token: String, at server: String) {
        if server == settings.listenBrainz.server, token == self.token() { setNeedsAttention() }
    }

    private func whyWaiting(_ result: SubmitResult, _ name: String) -> String? {
        switch result {
        case .failed: ListenWords.notAnswering(name)
        case .notListening: ListenWords.answersOtherwise(name)
        default: nil
        }
    }

    /// The token, opened only for the call that needs it. Nil when none is saved, or when its
    /// keychain entry is gone (a backup restored on another phone).
    private func token() -> String? {
        guard settings.listenBrainz.connected else { return nil }
        return Keychain.read(for: Self.tokenAccount)
    }

    /// Sends the waiting plays, oldest first, in batches. `now` tries even while waiting after
    /// failures; a new play waits its turn.
    private func send(now: Bool) async {
        if !now, Date() < nextTryAt { return }
        guard !sending else {
            sendAgain = true
            sendAgainNow = sendAgainNow || now
            return
        }
        guard settings.listenBrainz.sends else { return }
        let server = settings.listenBrainz.server
        guard let token = token(), let api = api(for: server) else {
            // The saved token can no longer be opened, so it needs pasting again.
            if settings.listenBrainz.connected { setNeedsAttention() }
            return
        }
        sending = true
        defer {
            sending = false
            if sendAgain {
                // The send asked for meanwhile runs next, as it was asked: at once when it was.
                let now = sendAgainNow
                sendAgain = false
                sendAgainNow = false
                Task { await send(now: now) }
            }
        }
        let most = server.isEmpty ? maxListensPerRequest : maxListensToOwnServer
        while true {
            let batch = nextBatch(loadQueue(), most: most)
            if batch.isEmpty { break }
            let result = await deliver(api, token, batch)
            if !server.isEmpty, server == settings.listenBrainz.server { waiting = whyWaiting(result, listenServerName(server)) }
            switch result {
            case .sent:
                failures = 0
                nextTryAt = .distantPast
            case .unauthorized:
                refused(token, at: server)
                return
            case .rateLimited(let ms):
                retryIn(ms)
                return
            case .failed, .notListening, .rejected:
                failures += 1
                retryIn(retryDelayMs(failures))
                return
            }
        }
    }

    /// Sends one batch. When ListenBrainz refuses a batch, its halves go on their own, so one bad
    /// play does not hold back the rest; a single play refused is let go.
    private func deliver(_ api: ListenBrainzApi, _ token: String, _ batch: [Listen]) async -> SubmitResult {
        let result = await api.submit(token, batch, clientVersion: Self.version)
        if result == .sent || (result == .rejected && batch.count == 1) {
            let done = Set(batch)
            updateQueue { $0.filter { !done.contains($0) } }
            return .sent
        }
        if result == .rejected {
            let half = batch.count / 2
            let first = await deliver(api, token, Array(batch[..<half]))
            return first != .sent ? first : await deliver(api, token, Array(batch[half...]))
        }
        return result
    }

    private func retryIn(_ ms: Int64) {
        nextTryAt = Date().addingTimeInterval(Double(ms) / 1000)
        retry?.cancel()
        retry = Task {
            try? await Task.sleep(for: .milliseconds(ms))
            guard !Task.isCancelled else { return }
            await send(now: true)
        }
    }

    // MARK: The queue file

    @discardableResult
    private func loadQueue() -> [Listen] {
        if let queue { return queue }
        let read = (try? Data(contentsOf: Self.queueFile)).flatMap { try? JSONDecoder().decode([Listen].self, from: $0) } ?? []
        queue = read
        queued = read.count
        return read
    }

    /// Changes the queue and writes it whole, safely, so it survives restarts.
    private func updateQueue(_ change: ([Listen]) -> [Listen]) {
        let next = change(loadQueue())
        if let data = try? JSONEncoder().encode(next) { try? data.write(to: Self.queueFile, options: .atomic) }
        queue = next
        queued = next.count
    }
}

extension PlayedSong {
    /// A song from the server as ListenBrainz hears it. A server song always reaches the server.
    init(_ song: Song, playedMs: Int64? = nil) {
        self.init(song.title, song.displayArtist ?? song.artist ?? "", song.album ?? "",
                  durationMs: playedMs ?? Int64(song.duration) * 1000, trackNumber: song.track, reachesServer: true)
    }
}
