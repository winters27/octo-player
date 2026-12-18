// The strip that says where the person's music is or was, with one tap that takes it here. A
// pure deriveOffer() decides it from normalized inputs (shared case for case with the Android,
// desktop and web apps through fixtures/connect/offers.json); ConnectOffers owns the state behind
// it: the places held through a drop and cached on disk, the moves in flight, a lost controlled
// device, the dismissals, and the tap that takes the music, waiting for Connect when it is not
// online.
import Foundation
import Observation

/// Connect as the strip reads it: online, on its way, or not online for any reason.
public enum OfferStatus: Sendable, Equatable {
    case online, connecting, offline
}

public func offerStatus(_ status: ConnectStatus) -> OfferStatus {
    switch status {
    case .online: .online
    case .connecting: .connecting
    case .off, .offline, .stopped: .offline
    }
}

/// The last live places, kept through a drop; `atMs` is this device's clock when they were last live.
public struct HeldPlaces: Codable, Sendable, Equatable {
    public var rows: [ConnectPlace]
    public var atMs: Int64

    public init(rows: [ConnectPlace], atMs: Int64) {
        self.rows = rows
        self.atMs = atMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        rows = ConnectPlace.rows(c, "rows") ?? []
        atMs = c.whole("atMs") ?? 0
    }
}

/// The queue the server keeps (the Subsonic play queue), as the strip may offer it.
public struct SavedQueueOffer: Codable, Sendable, Equatable {
    public var trackId: String?
    public var changedMs: Int64
    public var changedBy: String?
    public var own = false
    public var title = ""
    public var artist = ""
    public var coverArtId: String?

    public init(trackId: String?, changedMs: Int64, changedBy: String? = nil, own: Bool = false, title: String = "", artist: String = "",
                coverArtId: String? = nil) {
        self.trackId = trackId
        self.changedMs = changedMs
        self.changedBy = changedBy
        self.own = own
        self.title = title
        self.artist = artist
        self.coverArtId = coverArtId
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        trackId = c.text("trackId")
        changedMs = c.whole("changedMs") ?? 0
        changedBy = c.text("changedBy")
        own = c.flag("own") ?? false
        title = c.text("title") ?? ""
        artist = c.text("artist") ?? ""
        coverArtId = c.text("coverArtId")
    }
}

/// A move in flight: to this device (`name` nil) or to the device `name`.
public struct MovingTo: Codable, Sendable, Equatable {
    public var name: String?

    public init(name: String? = nil) {
        self.name = name
    }
}

/// Everything the strip is decided from, the same on every app. Times are milliseconds.
public struct OfferInput: Sendable, Equatable {
    public var connect: Bool
    public var hasPlaces: Bool
    public var status: OfferStatus
    public var nowMs: Int64
    public var serverNowMs: Int64?
    public var notOnlineSinceMs: Int64?
    public var selfBase: String?
    public var live: [ConnectPlace]?
    public var held: HeldPlaces?
    public var cached: CachedPlaces?
    public var selfPlaying = false
    public var controlling = false
    public var moving: MovingTo?
    public var lost: RemoteLost?
    public var saved: SavedQueueOffer?
    public var dismissed: Set<String> = []

    public init(connect: Bool, hasPlaces: Bool, status: OfferStatus, nowMs: Int64, serverNowMs: Int64? = nil, notOnlineSinceMs: Int64? = nil,
                selfBase: String? = nil, live: [ConnectPlace]? = nil, held: HeldPlaces? = nil, cached: CachedPlaces? = nil,
                selfPlaying: Bool = false, controlling: Bool = false, moving: MovingTo? = nil, lost: RemoteLost? = nil,
                saved: SavedQueueOffer? = nil, dismissed: Set<String> = []) {
        self.connect = connect
        self.hasPlaces = hasPlaces
        self.status = status
        self.nowMs = nowMs
        self.serverNowMs = serverNowMs
        self.notOnlineSinceMs = notOnlineSinceMs
        self.selfBase = selfBase
        self.live = live
        self.held = held
        self.cached = cached
        self.selfPlaying = selfPlaying
        self.controlling = controlling
        self.moving = moving
        self.lost = lost
        self.saved = saved
        self.dismissed = dismissed
    }
}

/// What the strip shows.
public enum ConnectOffer: Sendable, Equatable {
    case none
    /// A move in flight: "Moving playback here..." when the name is nil, else to that device.
    case moving(String?)
    /// The controlled device went away; Play here only when it kept a place.
    case lost(RemoteLost)
    /// Another device plays now: Move here, Control, Not now.
    case playing(ConnectPlace)
    /// Another device's music to resume: paused there now (`live`), with its age only past ten
    /// minutes, or last played there with its age.
    case resume(ConnectPlace, live: Bool, ageMs: Int64?)
    /// The queue the server keeps, saved where no place stands for it.
    case saved(SavedQueueOffer)

    /// The kind of strip, for the timing log and for what a car keys its row on.
    public var kind: String {
        switch self {
        case .none: "none"
        case .moving: "moving"
        case .lost: "lost"
        case .playing: "playing"
        case .resume(_, let live, _): live ? "paused" : "last_played"
        case .saved: "saved"
        }
    }

    /// The place the strip offers, for Playing and Resume.
    public var place: ConnectPlace? {
        switch self {
        case .playing(let place), .resume(let place, _, _): place
        default: nil
        }
    }

    /// What identifies the offer for a list that shows it (a car's lead row): its kind and the
    /// listening session it names, so a new song in the same session changes nothing.
    public var key: String {
        switch self {
        case .playing(let place), .resume(let place, _, _): "\(kind)|\(placeKey(place))"
        case .saved(let saved): "saved|\(saved.changedMs)"
        case .lost(let lost): "lost|\(lost.base ?? lost.deviceId)"
        default: kind
        }
    }
}

/// Words the strip shows after a tap: a catalog key (`offerNoticeKey`) or the app's own words for `code`.
public struct OfferNotice: Sendable, Equatable {
    public var code: String
    public var device: String?
    /// The words the start here gave for a code the strip has none of its own for.
    public var message: String?

    public init(_ code: String, device: String?, message: String? = nil) {
        self.code = code
        self.device = device
        self.message = message
    }
}

public let offerCantReach = "cant_reach"

/// How a strip-less resume ended: the music was taken here, a newer play took over, or there
/// was nothing to take.
public enum SystemResume: Sendable, Equatable {
    case taken, superseded, none
}

/// The catalog key for the take-here notices the strip has words of its own for, else nil.
public func offerNoticeKey(_ code: String) -> String? {
    switch code {
    case ConnectErrorCode.noPlace: "connect.err_no_place"
    case ConnectErrorCode.targetSlow: "connect.err_target_slow_here"
    case ConnectErrorCode.unreachable, ConnectErrorCode.notConnected, offerCantReach: "connect.cant_reach"
    default: nil
    }
}

/// The dismissal key of one listening session of an install.
public func placeKey(_ place: ConnectPlace) -> String { "\(place.baseDeviceId)|\(place.session)" }

private let savedPrefix = "saved|"

/// The dismissal key of a saved queue.
public func savedKey(_ changedMs: Int64) -> String { "\(savedPrefix)\(changedMs)" }

public enum OfferRules {
    public static let pausedAgeShownMs: Int64 = 10 * 60 * 1_000
    public static let earlierMaxAgeMs: Int64 = 30 * 24 * 60 * 60 * 1_000
    public static let blipMs: Int64 = 5_000
    public static let heldOldMs: Int64 = 30_000
    public static let savedWaitMs: Int64 = 3_000
    public static let tapWaitMs: Int64 = 5_000
    public static let movingGiveUpMs: Int64 = 8_000
    public static let startingWordsMs: Int64 = 3_000
    /// The longest a voice request or a car's row waits on a take-here before it answers, the start going on.
    public static let systemWaitCapMs: Int64 = 10_000
    public static let lostClearMs: Int64 = 10 * 60 * 1_000
    public static let freshElsewhereMs: Int64 = 60_000
    public static let dismissalsKept = 32
}

/// The rows the strip reads, whether they still count as live, and the server's clock for their ages.
private struct PlaceSource {
    var rows: [ConnectPlace]
    var live: Bool
    var serverNowMs: Int64
}

private func sourceOf(_ input: OfferInput) -> PlaceSource? {
    guard input.connect, input.hasPlaces else { return nil }
    let serverNow = input.serverNowMs ?? input.nowMs
    if input.status == .online, let live = input.live { return PlaceSource(rows: live, live: true, serverNowMs: serverNow) }
    let notOnlineFor = input.notOnlineSinceMs.map { input.nowMs - $0 } ?? 0
    func stillLive(_ atMs: Int64) -> Bool { notOnlineFor < OfferRules.blipMs && input.nowMs - atMs <= OfferRules.heldOldMs }
    if let held = input.held { return PlaceSource(rows: held.rows, live: stillLive(held.atMs), serverNowMs: serverNow) }
    if let cached = input.cached {
        return PlaceSource(rows: cached.places, live: stillLive(cached.deviceWallMs), serverNowMs: cached.serverNow(at: input.nowMs))
    }
    return nil
}

private func selfBaseOf(_ input: OfferInput) -> String? {
    if let base = input.selfBase, !base.isEmpty { return base }
    if let base = input.cached?.selfBase, !base.isEmpty { return base }
    return nil
}

/// The strip's offer; the first rule that matches wins.
public func deriveOffer(_ input: OfferInput) -> ConnectOffer {
    if let moving = input.moving { return .moving(moving.name) }
    if let lost = input.lost { return .lost(lost) }
    if input.controlling { return .none }
    let source = sourceOf(input)
    let me = selfBaseOf(input)
    if let source, let latest = source.rows.first, latest.baseDeviceId != me, !input.selfPlaying, !input.dismissed.contains(placeKey(latest)) {
        let age = max(0, source.serverNowMs - latest.playedAtServerMs)
        let live = source.live && latest.live
        if live && latest.playing { return .playing(latest) }
        if age <= resumeOfferMaxAgeMs {
            return live ? .resume(latest, live: true, ageMs: age > OfferRules.pausedAgeShownMs ? age : nil)
                : .resume(latest, live: false, ageMs: age)
        }
    }
    return savedOffer(input, source, me) ?? .none
}

private func savedOffer(_ input: OfferInput, _ source: PlaceSource?, _ me: String?) -> ConnectOffer? {
    guard let saved = input.saved, !saved.own, !input.selfPlaying, !input.dismissed.contains(savedKey(saved.changedMs)) else { return nil }
    let serverNow = source?.serverNowMs ?? input.serverNowMs ?? input.nowMs
    if serverNow - saved.changedMs > resumeOfferMaxAgeMs { return nil }
    if input.connect && input.hasPlaces {
        let others = (source?.rows ?? []).filter { $0.baseDeviceId != me }
        if !savedQueueStandsAlone(trackId: saved.trackId, changedMs: saved.changedMs, others: others) { return nil }
        let waiting = input.status != .online && input.held == nil && input.cached == nil
            && input.nowMs - (input.notOnlineSinceMs ?? input.nowMs) < OfferRules.savedWaitMs
        if waiting { return nil }
    }
    return .saved(saved)
}

/// The Earlier group: every other install's place that is not live, at most 30 days old, newest first.
public func earlierPlaces(_ input: OfferInput) -> [ConnectPlace] {
    guard let source = sourceOf(input) else { return [] }
    let me = selfBaseOf(input)
    return source.rows.filter { row in
        row.baseDeviceId != me && !(source.live && row.live) && source.serverNowMs - row.playedAtServerMs <= OfferRules.earlierMaxAgeMs
    }
}

/// Whether another install plays now as far as this device knows: live places, or held or cached
/// ones under a minute old. An automatic start (a car connecting, earbuds resuming) holds then.
public func musicPlaysElsewhere(_ input: OfferInput) -> Bool {
    guard input.connect, input.hasPlaces else { return false }
    let me = selfBaseOf(input)
    func plays(_ rows: [ConnectPlace]) -> Bool { rows.contains { $0.baseDeviceId != me && $0.live && $0.playing } }
    if input.status == .online, let live = input.live { return plays(live) }
    if let held = input.held, input.nowMs - held.atMs < OfferRules.freshElsewhereMs { return plays(held.rows) }
    if let cached = input.cached, input.nowMs - cached.deviceWallMs < OfferRules.freshElsewhereMs { return plays(cached.places) }
    return false
}

/// The strip's state on one device. The app tells it whether Connect is on for this account
/// (`setConnect`), what plays here, the saved queue, each play the person starts here, and when
/// a start here begins and ends; it starts a stored place's plan with `startLocal`, stops a start
/// its own take-here began with `abandonStart`, and any start here on Cancel with `cancelStart`.
@MainActor
@Observable
public final class ConnectOffers {
    public static let tickMs: Int64 = 1_000
    public static let onlinePollMs: Int64 = 50
    private static let here = MovingTo(name: nil)

    public private(set) var offer: ConnectOffer = .none
    public private(set) var notice: OfferNotice?
    public private(set) var earlier: [ConnectPlace] = []
    /// A move shown on the strip has taken 3 s or more: it says it is still starting.
    public private(set) var starting = false

    @ObservationIgnored private let controller: ConnectController
    @ObservationIgnored private let capabilities: @MainActor () -> ConnectCapabilities
    @ObservationIgnored public var startLocal: @MainActor (ConnectLoadTransfer) async -> ConnectResult = { _ in .failed("failed") }
    @ObservationIgnored public var takeSaved: @MainActor (SavedQueueOffer) async -> Void = { _ in }
    @ObservationIgnored public var abandonStart: @MainActor () -> Void = {}
    @ObservationIgnored public var cancelStart: @MainActor () -> Void = {}
    @ObservationIgnored private var startInFlight = false
    /// A start for this strip's own take-here in flight has begun here.
    @ObservationIgnored private var takeStarted = false
    @ObservationIgnored private var startingWords: Task<Void, Never>?
    @ObservationIgnored private var connect = false
    @ObservationIgnored private var hasPlaces = false
    @ObservationIgnored private var status: OfferStatus = .offline
    @ObservationIgnored private var notOnlineSince: Int64?
    @ObservationIgnored private var serverOffsetMs: Int64?
    @ObservationIgnored private var selfBase: String?
    @ObservationIgnored private var live: [ConnectPlace]?
    @ObservationIgnored private var held: HeldPlaces?
    @ObservationIgnored private var cached: CachedPlaces?
    @ObservationIgnored private var selfPlaying = false
    @ObservationIgnored private var controlling = false
    @ObservationIgnored private var moving: MovingTo?
    @ObservationIgnored private var lost: RemoteLost?
    @ObservationIgnored private var saved: SavedQueueOffer?
    @ObservationIgnored private var dismissed: [String] = []
    @ObservationIgnored private var store: ConnectOfferStore?
    @ObservationIgnored private var cacheGeneration = 0
    @ObservationIgnored private var shownKey = ConnectOffer.none.key
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var pending: Task<Void, Never>?
    @ObservationIgnored private var giveUp: Task<Void, Never>?
    @ObservationIgnored private var lostClear: Task<Void, Never>?
    @ObservationIgnored private var ticker: Task<Void, Never>?

    public init(controller: ConnectController, capabilities: @escaping @MainActor () -> ConnectCapabilities) {
        self.controller = controller
        self.capabilities = capabilities
        notOnlineSince = controller.time.wallMs()
        controller.addViewListener { [weak self] in self?.viewed($0) }
        controller.addStatusListener { [weak self] in self?.statusChanged($0) }
        statusChanged(controller.status)
    }

    deinit {
        ticker?.cancel()
        startingWords?.cancel()
    }

    private var time: ConnectTime { controller.time }

    /// Whether the strip is ticking now: only while Connect is on and not online, so held and
    /// cached places turn not live on time.
    public var ticking: Bool { ticker != nil }

    private func syncTicker() {
        guard connect && status != .online else {
            ticker?.cancel()
            ticker = nil
            return
        }
        guard ticker == nil else { return }
        let clock = time
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                do { try await clock.sleep(ms: Self.tickMs) } catch { return }
                guard let self else { return }
                self.refresh()
            }
        }
    }

    /// The inputs as they are now.
    public func input() -> OfferInput {
        let now = time.wallMs()
        return OfferInput(connect: connect, hasPlaces: hasPlaces, status: status, nowMs: now, serverNowMs: serverOffsetMs.map { now + $0 },
                          notOnlineSinceMs: notOnlineSince, selfBase: selfBase, live: live, held: held, cached: cached,
                          selfPlaying: selfPlaying || startInFlight, controlling: controlling,
                          moving: moving ?? (startInFlight ? Self.here : nil), lost: lost, saved: saved, dismissed: Set(dismissed))
    }

    /// Connect is on for this account (the setting is on, the server lists octoConnect and the
    /// person is signed in), and whether the server keeps places (octoConnect 2). A server without
    /// places has its cache deleted.
    public func setConnect(_ on: Bool, hasPlaces: Bool) {
        connect = on
        self.hasPlaces = hasPlaces
        if !on { notice = nil }
        if on && !hasPlaces {
            cached = nil
            cacheGeneration += 1
            if let store { Task.detached { store.deleteCache() } }
        }
        syncTicker()
        refresh()
    }

    /// The signed-in account's files, or nil when no one is signed in. A switch forgets the lost
    /// device, the held places and a take-here in flight, and reads the account's cache and
    /// dismissals.
    public func setAccount(_ next: ConnectOfferStore?) {
        cancelPending()
        clearLost()
        moving = nil
        held = nil
        live = nil
        cached = nil
        selfBase = nil
        dismissed = []
        notice = nil
        store = next
        cacheGeneration += 1
        controller.cancelSelfMoves()
        refresh()
        guard let next else { return }
        let readGeneration = cacheGeneration
        Task { [weak self] in
            let (cache, keys) = await Task.detached { (next.readCache(), next.readDismissed()) }.value
            guard let self, self.store === next else { return }
            if readGeneration == self.cacheGeneration {
                let deleteNow = cache != nil && self.connect && !self.hasPlaces
                self.cached = self.hasPlaces || !self.connect ? cache : nil
                if deleteNow { Task.detached { next.deleteCache() } }
            }
            let since = self.dismissed
            self.dismissed = []
            for key in keys + since { self.remember(key) }
            self.refresh()
        }
    }

    /// Deletes the account's cache and dismissals, as when the account is removed.
    public func forget(_ account: ConnectOfferStore) {
        if store === account { setAccount(nil) }
        Task.detached { account.forget() }
    }

    public func setSelfPlaying(_ playing: Bool) {
        guard selfPlaying != playing else { return }
        selfPlaying = playing
        if playing { notice = nil }
        refresh()
    }

    public func setControlling(_ on: Bool) {
        guard controlling != on else { return }
        controlling = on
        if on { notice = nil }
        refresh()
    }

    public func setSaved(_ offer: SavedQueueOffer?) {
        saved = offer
        refresh()
    }

    /// The controlled device went away (from `ConnectRemote`).
    public func lost(_ change: RemoteLost) {
        lost = change
        lostClear?.cancel()
        let clock = time
        lostClear = Task { [weak self] in
            do { try await clock.sleep(ms: OfferRules.lostClearMs) } catch { return }
            self?.clearLost()
            self?.refresh()
        }
        refresh()
    }

    /// A move of this device's music to the device `name` began, or ended with nil.
    public func movingTo(_ name: String?) {
        moving = name.map { MovingTo(name: $0) }
        refresh()
    }

    /// A start here began (a move to this device sent by `fromDeviceId`, or a take-here's plan
    /// with nil): the strip shows it starting here and offers no Move here meanwhile. When it is
    /// this strip's own take-here (planned here, or a move this device asked for), the take-here
    /// no longer gives up for want of a start.
    public func startBegan(from fromDeviceId: String?) {
        let me = controller.view.selfDeviceId
        if moving == Self.here && (fromDeviceId == nil || (!me.isEmpty && fromDeviceId == me)) {
            takeStarted = true
            giveUp?.cancel()
            giveUp = nil
        }
        startInFlight = true
        refresh()
    }

    /// A start here ended: a take-here of this strip's in flight ends with it, and says why when
    /// it did not play (nothing for a newer play or a Cancel).
    public func startEnded(_ result: ConnectResult) {
        startInFlight = false
        if moving == Self.here {
            pending = nil
            ended(result)
        } else {
            refresh()
        }
    }

    /// Cancel on a start here: it stops, the music stays where it was, and nothing is said.
    public func cancel() {
        guard offer == .moving(nil) else { return }
        cancelPending()
        controller.cancelSelfMoves()
        cancelStart()
        startInFlight = false
        notice = nil
        refresh()
    }

    /// The person started a play here: a take-here in flight is dropped, and a lost device is let go.
    public func personPlayed() {
        cancelPending()
        controller.cancelSelfMoves()
        clearLost()
        notice = nil
        refresh()
    }

    /// Not now: hides this listening session (and the saved queue as it is now), or closes a lost device.
    public func notNow() {
        switch offer {
        case .playing(let place), .resume(let place, _, _): dismiss(placeKey(place))
        case .saved(let saved): dismiss(savedKey(saved.changedMs))
        case .lost: clearLost()
        default: break
        }
        notice = nil
        refresh()
    }

    public func clearNotice() {
        notice = nil
    }

    /// The strip's main tap: take that device's music here (or the saved queue, or a lost device's place).
    @discardableResult
    public func tap() -> Task<Void, Never>? {
        switch offer {
        case .playing(let place), .resume(let place, _, _):
            return launchTake(place.baseDeviceId, session: place.session, trackId: place.trackId, liveDeviceId: place.deviceId, name: place.name)
        case .lost(let lost):
            guard lost.canPlayHere else { return nil }
            clearLost()
            return launchTake(lost.base ?? "", session: nil, trackId: lost.trackId, liveDeviceId: nil, name: lost.name)
        case .saved(let saved):
            let take = takeSaved
            return Task { await take(saved) }
        default: return nil
        }
    }

    /// The strip's tap for a list that cannot wait long (a car's row): waits for it at most
    /// `capMs`, the take going on past that.
    public func tap(waitingAtMost capMs: Int64) async {
        guard let job = tap() else { return }
        await waitAtMost(capMs, on: time, whenLong: ()) { await job.value }
    }

    /// Takes an Earlier row's music here.
    @discardableResult
    public func takeEarlier(_ place: ConnectPlace) -> Task<Void, Never> {
        launchTake(place.baseDeviceId, session: nil, trackId: place.trackId, liveDeviceId: nil, name: place.name)
    }

    /// A route the person chose without a strip (a widget, a voice request) with nothing loaded
    /// here: once Connect is online, takes a place that is not live through take-here. `.none`
    /// when there is none or it did not start, so the caller falls back to resuming here;
    /// `.superseded` when a newer play or tap took over meanwhile, so the caller starts nothing.
    public func systemResume() async -> SystemResume {
        guard connect, hasPlaces else { return .none }
        cancelPending()
        let gen = generation
        if status != .online, !(await awaitOnline()) { return gen == generation ? .none : .superseded }
        guard gen == generation else { return .superseded }
        guard case .resume(let place, let live, _) = deriveOffer(input()), !live else { return .none }
        if await take(gen, base: place.baseDeviceId, session: nil, shownTrackId: place.trackId, liveDeviceId: nil, name: place.name) {
            return .taken
        }
        return gen == generation ? .none : .superseded
    }

    /// `systemResume` for a voice request: past `capMs` it answers taken, the start going on and
    /// the strip carrying any later failure.
    public func systemResume(waitingAtMost capMs: Int64) async -> SystemResume {
        await waitAtMost(capMs, on: time, whenLong: SystemResume.taken) { [weak self] in await self?.systemResume() ?? SystemResume.none }
    }

    /// Whether music plays on another install as far as this device knows.
    public func musicPlaysElsewhere() -> Bool { OctoKit.musicPlaysElsewhere(input()) }

    private func launchTake(_ base: String, session: Int64?, trackId: String?, liveDeviceId: String?, name: String) -> Task<Void, Never> {
        cancelPending()
        notice = nil
        let gen = generation
        let job = Task { [weak self] in
            _ = await self?.take(gen, base: base, session: session, shownTrackId: trackId, liveDeviceId: liveDeviceId, name: name)
        }
        pending = job
        return job
    }

    private func take(_ gen: Int, base: String, session: Int64?, shownTrackId: String?, liveDeviceId: String?, name: String) async -> Bool {
        var trackId = shownTrackId
        var deviceId = liveDeviceId
        if status != .online {
            guard connect else { return false }
            moving = Self.here
            refresh()
            let online = await awaitOnline()
            guard gen == generation else { return false }
            moving = nil
            guard online else {
                refresh()
                notice = OfferNotice(offerCantReach, device: name)
                return false
            }
            refresh()
            if let session {
                guard let fresh = offer.place, fresh.baseDeviceId == base, fresh.session == session else { return false }
                trackId = fresh.trackId
                deviceId = fresh.live ? fresh.deviceId : nil
            }
        }
        return await send(gen, base: base, trackId: trackId, liveDeviceId: deviceId, name: name)
    }

    private func send(_ gen: Int, base: String, trackId: String?, liveDeviceId: String?, name: String) async -> Bool {
        moving = Self.here
        refresh()
        giveUp?.cancel()
        let clock = time
        giveUp = Task { [weak self] in
            do { try await clock.sleep(ms: OfferRules.movingGiveUpMs) } catch { return }
            guard let self, gen == self.generation, self.moving == Self.here, !self.takeStarted else { return }
            self.giveUpMove()
        }
        if !hasPlaces {
            let me = controller.view.selfDeviceId
            guard let liveDeviceId, !me.isEmpty else {
                finishMove()
                return false
            }
            let moved = await controller.transfer(to: me, from: liveDeviceId, play: true)
            guard gen == generation else { return false }
            if moved.ok {
                finishMove()
                return true
            }
            refuse(moved.errorCode ?? "failed", name: name, message: moved.message)
            return false
        }
        let reply = await controller.takeHere(base, expectTrackId: trackId, capabilities: capabilities())
        guard gen == generation else { return false }
        if reply.ok && reply.mode == ConnectResumeReply.moved {
            finishMove()
            return true
        }
        if reply.ok && reply.mode == ConnectResumeReply.local, let plan = reply.action {
            giveUp?.cancel()
            giveUp = nil
            let result = await startLocal(plan)
            guard gen == generation else { return false }
            ended(result)
            return result.ok
        }
        if reply.errorCode == ConnectErrorCode.changed {
            finishMove()
            return false
        }
        refuse(reply.errorCode ?? "failed", name: name, message: reply.message)
        return false
    }

    /// The take-here was refused or failed: a start it began here stops, and the strip says why.
    private func refuse(_ code: String, name: String, message: String?) {
        let began = takeStarted
        finishMove()
        if began { abandonStart() }
        if code != ConnectErrorCode.superseded { notice = OfferNotice(code, device: name, message: message) }
    }

    /// This strip's take-here ended with the start it began here.
    private func ended(_ result: ConnectResult) {
        finishMove()
        guard !result.ok, let code = result.errorCode, code != ConnectErrorCode.superseded else { return }
        notice = OfferNotice(code, device: nil, message: result.message)
    }

    private func finishMove() {
        giveUp?.cancel()
        giveUp = nil
        takeStarted = false
        moving = nil
        refresh()
    }

    private func giveUpMove() {
        giveUp = nil
        cancelPending()
        controller.cancelSelfMoves()
        refresh()
        notice = OfferNotice(offerCantReach, device: nil)
    }

    private func cancelPending() {
        generation += 1
        pending?.cancel()
        pending = nil
        giveUp?.cancel()
        giveUp = nil
        takeStarted = false
        if moving == Self.here { moving = nil }
    }

    /// Asks Connect to come online now and waits up to 5 s for it; false at once when the attempt fails.
    private func awaitOnline() async -> Bool {
        let dropsBefore = controller.drops
        controller.reconnect()
        let started = time.monoMs()
        while time.monoMs() - started < OfferRules.tapWaitMs {
            if controller.status == .online { return true }
            if controller.drops > dropsBefore { return false }
            do { try await time.sleep(ms: Self.onlinePollMs) } catch { return false }
        }
        return controller.status == .online
    }

    private func dismiss(_ key: String) {
        remember(key)
        if !key.hasPrefix(savedPrefix), let saved { remember(savedKey(saved.changedMs)) }
        let keys = dismissed
        if let store { Task.detached { store.writeDismissed(keys) } }
    }

    private func remember(_ key: String) {
        dismissed.removeAll { $0 == key }
        dismissed.append(key)
        if dismissed.count > OfferRules.dismissalsKept { dismissed.removeFirst(dismissed.count - OfferRules.dismissalsKept) }
    }

    private func clearLost() {
        lost = nil
        lostClear?.cancel()
        lostClear = nil
    }

    private func viewed(_ view: ConnectView) {
        statusChanged(controller.status)
        guard controller.isOnline else { return }
        let now = time.wallMs()
        if view.serverNowMs > 0 { serverOffsetMs = view.serverNowMs - now }
        if !view.selfBaseDeviceId.isEmpty { selfBase = view.selfBaseDeviceId }
        if let places = view.places {
            live = places
            held = nil
            if let base = lost?.base, places.contains(where: { $0.baseDeviceId == base && $0.live }) { clearLost() }
            if hasPlaces, let store, !samePlaces(cached?.places, places) {
                let next = CachedPlaces(serverNowMs: view.serverNowMs, deviceWallMs: now, selfBase: selfBase ?? "", places: places)
                cached = next
                cacheGeneration += 1
                Task.detached { store.writeCache(next) }
            }
        }
        refresh()
    }

    private func statusChanged(_ next: ConnectStatus) {
        let mapped = offerStatus(next)
        guard mapped != status else { return }
        let now = time.wallMs()
        if status == .online {
            if let live { held = HeldPlaces(rows: live, atMs: now) }
            live = nil
            notOnlineSince = now
        }
        if mapped == .online {
            notOnlineSince = nil
            if notice != nil { notice = nil }
        }
        status = mapped
        syncTicker()
        refresh()
    }

    private func refresh() {
        let now = input()
        let next = deriveOffer(now)
        if notice != nil, controlling || !connect { notice = nil }
        if next.kind != "moving" && next.key != shownKey {
            shownKey = next.key
            if notice != nil, next != .none { notice = nil }
        }
        if next != offer { offer = next }
        syncStartingWords(moving: next.kind == "moving")
        let rows = earlierPlaces(now)
        if rows != earlier { earlier = rows }
    }

    /// A move on the strip says it is still starting once it has shown for 3 s.
    private func syncStartingWords(moving: Bool) {
        guard moving else {
            startingWords?.cancel()
            startingWords = nil
            if starting { starting = false }
            return
        }
        guard startingWords == nil, !starting else { return }
        let clock = time
        startingWords = Task { [weak self] in
            do { try await clock.sleep(ms: OfferRules.startingWordsMs) } catch { return }
            guard let self else { return }
            self.startingWords = nil
            self.starting = true
        }
    }
}
