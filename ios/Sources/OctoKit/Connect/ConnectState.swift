// Octo Connect on this device, whole: the engine (stream, steering another device, reporting
// this one) built around the app's player and the signed-in server, and what this device does
// when another one asks. It runs while the app is in front or plays, signs off when it goes idle
// in the background, on sign-out and on an account switch, and is the one place every control
// asks whether it acts here or on the device being controlled. Platform-neutral, so the Linux
// tests drive it with a stand-in player.
import Foundation
import Observation

/// This device's own playback, as the player has it now.
public struct LocalNow: Sendable, Equatable {
    public var loaded = false
    public var playing = false
    public var buffering = false
    public var positionMs: Int64 = 0
    public var readAtMs: Int64 = 0
    public var speed: Double = 1
    public var shuffle = false
    public var repeatMode = ConnectRepeat.off
    public var current: ConnectNowPlaying?
    public var queue: [LocalQueueItem] = []
    public var index = -1
    public var radio = false
    public var radioSeedId: String?
    public var problem: String?
    public var sleep: SleepState = .off

    public init(loaded: Bool = false, playing: Bool = false, buffering: Bool = false, positionMs: Int64 = 0, readAtMs: Int64 = 0,
                current: ConnectNowPlaying? = nil, queue: [LocalQueueItem] = [], index: Int = -1) {
        self.loaded = loaded
        self.playing = playing
        self.buffering = buffering
        self.positionMs = positionMs
        self.readAtMs = readAtMs
        self.current = current
        self.queue = queue
        self.index = index
    }

    /// Where the song is now, carried on from when it was read while it plays.
    public func position(at nowMs: Int64) -> Int64 {
        guard playing, !buffering, !radio else { return positionMs }
        return positionMs + Int64(Double(max(0, nowMs - readAtMs)) * (speed > 0 ? speed : 1))
    }
}

/// A list of server songs to play here, as a move or a command carries it.
public struct ServerPlay: Sendable, Equatable {
    public var ids: [String]
    public var start = 0
    public var positionMs: Int64 = 0
    public var play = true
    public var shuffle: Bool?
    public var repeatMode: String?
    public var rows: [Int: ConnectQueueRow] = [:]
    public var current: ConnectNowPlaying?

    public init(ids: [String], start: Int = 0, positionMs: Int64 = 0, play: Bool = true, shuffle: Bool? = nil, repeatMode: String? = nil,
                rows: [Int: ConnectQueueRow] = [:], current: ConnectNowPlaying? = nil) {
        self.ids = ids
        self.start = start
        self.positionMs = positionMs
        self.play = play
        self.shuffle = shuffle
        self.repeatMode = repeatMode
        self.rows = rows
        self.current = current
    }
}

/// Whether this device makes sound, read cheaply many times a second while a start waits for it:
/// playing, waiting for data, the live position, a live station, and a song that cannot play.
public struct ConnectSound: Sendable, Equatable {
    public var playing: Bool
    public var waiting: Bool
    public var positionMs: Int64
    public var radio: Bool
    public var trackId: String?
    public var lengthMs: Int64
    public var problem: String?

    public init(playing: Bool = false, waiting: Bool = false, positionMs: Int64 = 0, radio: Bool = false, trackId: String? = nil,
                lengthMs: Int64 = 0, problem: String? = nil) {
        self.playing = playing
        self.waiting = waiting
        self.positionMs = positionMs
        self.radio = radio
        self.trackId = trackId
        self.lengthMs = lengthMs
        self.problem = problem
    }
}

/// A start that waits for sound: a song counts once its position moved 100 ms past where it
/// first played without waiting (and by no more than the time passed and half a second, so a
/// seek landing is not sound); a live station once it played without waiting for 300 ms.
public struct SoundWatch: Sendable {
    public static let pollMs: Int64 = 50
    public static let advanceMs: Int64 = 100
    public static let slackMs: Int64 = 500
    public static let radioHoldMs: Int64 = 300

    private var baseline: (positionMs: Int64, atMs: Int64)?
    private var radioSince: Int64?

    public init() {}

    /// Takes one reading at `nowMs`; true once it counts as sound.
    public mutating func heard(_ sound: ConnectSound, nowMs: Int64) -> Bool {
        guard sound.playing, !sound.waiting else {
            baseline = nil
            radioSince = nil
            return false
        }
        if sound.radio {
            guard let since = radioSince else {
                radioSince = nowMs
                return false
            }
            return nowMs - since >= Self.radioHoldMs
        }
        guard let base = baseline else {
            baseline = (sound.positionMs, nowMs)
            return false
        }
        let advance = sound.positionMs - base.positionMs
        if advance < 0 || advance > nowMs - base.atMs + Self.slackMs {
            baseline = (sound.positionMs, nowMs)
            return false
        }
        return advance >= Self.advanceMs
    }
}

/// This device's own player as Octo Connect sees it: what it plays, in server song ids, and
/// what another device may ask of it.
@MainActor
public protocol ConnectPlayer: AnyObject {
    var now: LocalNow { get }
    /// What sounds now, without reading the queue: polled while a start waits for sound.
    var sounding: ConnectSound { get }
    func play()
    func pause()
    /// A pause the server asked for: it saves no queue (another device has the music now).
    func pauseQuietly()
    func next()
    func previous()
    func seek(toMs: Int64)
    func setShuffle(_ on: Bool)
    func setRepeat(_ wire: String)
    /// Plays the song at `index` of the order reported, if it is still `trackId`.
    func jumpTo(index: Int, trackId: String?) -> Bool
    /// Moves a song still to come, by the order reported.
    func moveUpcoming(from: Int, to: Int) -> Bool
    func remove(index: Int, trackId: String?) -> Bool
    func clearUpcoming()
    /// Plays server songs here; false when none of them can play, or when `stillWanted` says no
    /// after the songs were looked up (a newer start, or the start's time ran out): then nothing
    /// changes here.
    func playServerSongs(_ request: ServerPlay, stillWanted: @escaping @MainActor () -> Bool) async -> Bool
    /// Puts the rest of `request` in around its song at `start`, which plays alone now, and then
    /// its shuffle; nothing when another song plays by then or `stillWanted` says no.
    func fillServerSongs(_ request: ServerPlay, stillWanted: @escaping @MainActor () -> Bool) async
    /// A start this device gave up on: it stops, and the queue it was loading goes; nothing else changes.
    func stopStart()
    func addServerSongs(_ ids: [String], next: Bool) async -> Bool
    /// Plays a saved station here, as another device's start and never the person's; false when
    /// it is not saved, or when `stillWanted` says no once it is looked up.
    func playStation(id: String?, uuid: String?, stillWanted: @escaping @MainActor () -> Bool) async -> Bool
    /// Saves the queue on the server once, now, as this device's.
    func saveQueueNow()
    func cancelSleep()
    func startSleep(forMs: Int)
    func sleepAtEndOfSong()
    func sleepAfterSongs(_ count: Int)
}

/// This device's media volume, from 0 to 1, with mute kept apart.
@MainActor
public protocol ConnectVolume: AnyObject {
    var level: Double { get }
    var muted: Bool { get }
    var controllable: Bool { get }
    func set(_ level: Double)
    func setMuted(_ muted: Bool)
}

/// Settings > Playback > Remote control on this device.
public struct ConnectPrefs: Sendable, Equatable {
    public static let nameMax = 64

    public var enabled = true
    public var pauseWhenElsewhere = true
    public var deviceName = ""

    public init(enabled: Bool = true, pauseWhenElsewhere: Bool = true, deviceName: String = "") {
        self.enabled = enabled
        self.pauseWhenElsewhere = pauseWhenElsewhere
        self.deviceName = deviceName
    }
}

/// The signed-in server as Connect needs it: who, whether it speaks Connect (and keeps places,
/// octoConnect 2), how to reach it, and where its strip's cache and dismissals live.
@MainActor
public struct ConnectAccount {
    public var key: String
    public var supported: Bool
    public var hasPlaces: Bool
    public var transport: ConnectTransport
    public var offerStore: ConnectOfferStore?

    public init(key: String, supported: Bool, hasPlaces: Bool = false, transport: ConnectTransport, offerStore: ConnectOfferStore? = nil) {
        self.key = key
        self.supported = supported
        self.hasPlaces = hasPlaces
        self.transport = transport
        self.offerStore = offerStore
    }
}

/// The hooks the rest of the app gives Connect, each a plain function so tests stand in for them.
public struct ConnectHooks {
    public var say: @MainActor (_ line: String, _ action: String?, _ onAction: (@MainActor () -> Void)?) -> Void
    public var defaultName: @MainActor () -> String
    public var canPlayOutside: @MainActor () -> Bool
    /// A sign-off is on its way while the app is away: the app keeps itself awake to send it.
    public var leaving: @MainActor () -> Void
    /// Whether the strip is on screen now; where it is not (the full player), a lost device is told in a line.
    public var stripShown: @MainActor () -> Bool
    /// Loads the saved queue an offer names and plays it.
    public var takeSaved: @MainActor (SavedQueueOffer) async -> Void
    /// One `connect-timing` line, for reading real timings from a device's log.
    public var log: @MainActor (String) -> Void
    /// A start here began, for the move `commandId` or this device's own take-here (nil): the app
    /// keeps itself running until it ends.
    public var startBegan: @MainActor (String?) -> Void
    /// The start here ended, with its answer.
    public var startEnded: @MainActor (ConnectResult) -> Void

    public init(say: @escaping @MainActor (String, String?, (@MainActor () -> Void)?) -> Void = { _, _, _ in },
                defaultName: @escaping @MainActor () -> String = { "iPhone" },
                canPlayOutside: @escaping @MainActor () -> Bool = { true },
                leaving: @escaping @MainActor () -> Void = {},
                stripShown: @escaping @MainActor () -> Bool = { false },
                takeSaved: @escaping @MainActor (SavedQueueOffer) async -> Void = { _ in },
                log: @escaping @MainActor (String) -> Void = { _ in },
                startBegan: @escaping @MainActor (String?) -> Void = { _ in },
                startEnded: @escaping @MainActor (ConnectResult) -> Void = { _ in }) {
        self.say = say
        self.defaultName = defaultName
        self.canPlayOutside = canPlayOutside
        self.leaving = leaving
        self.stripShown = stripShown
        self.takeSaved = takeSaved
        self.log = log
        self.startBegan = startBegan
        self.startEnded = startEnded
    }
}

/// Where a start here comes from: a command another device or the server sent (answered, and
/// held to the server's time), or this device's own take-here (it claims the music).
public enum StartOrigin: Sendable {
    case command(ConnectCommand)
    case local
}

/// How a start that waits for sound ended.
enum StartEnd: Equatable {
    case sounding
    /// The player failed it, with its words, or sat idle with the song for 2 s (no words).
    case notPlayable(String?)
    case notFound
    /// The start's own time ran out; it stopped what it started.
    case targetSlow
    /// A newer play took over; nothing was stopped.
    case superseded
    /// The strip gave up on it, or the server ended the move; it was stopped.
    case abandoned
    /// The person pressed Cancel; it was stopped and answers as a newer play would.
    case cancelled
}

/// Where the app is: in front, briefly covered (Control Center, the app switcher), or away.
public enum ConnectScene: Sendable {
    case active, inactive, background
}

/// Why another device paused this one, for the one line that says so.
public enum PausedBecause: Sendable {
    case movedThere, playingThere
}

@MainActor
@Observable
public final class ConnectState {
    public static let platform = "ios"
    public static let tickMs: Int64 = 1_000
    public static let slowMoveMs: Int64 = 700
    public static let ownMoveQuietMs: Int64 = 5_000
    public static let startWaitMs: Int64 = 1_500
    /// The longest a move waits for sound here, inside the server's own wait.
    public static let startWaitLoadMs: Int64 = 6_000
    /// Kept back from a move's expiry and its give-up time, so the answer reaches the server in time.
    public static let expirySlackMs: Int64 = 300
    /// The longest this device's own take-here waits for sound while its start makes progress.
    public static let localStartGiveUpMs: Int64 = 30_000
    /// A start whose player sits idle with the song (not loading, not playing, no error) this long fails.
    public static let idleFailMs: Int64 = 2_000
    /// How often a move here that is still starting tells the server so.
    public static let progressEveryMs: Int64 = 2_000
    /// A place this far off after sound starts is set right with one seek.
    public static let leftoverSeekMs: Int64 = 750
    public static let reasonExpired = "transfer_expired"
    public static let reasonElsewhere = "playing_elsewhere"
    public static let reasonTransferred = "transferred"
    static let stale = "stale_revision"
    /// A move that ended for these said nothing: a newer play or a Cancel took over, or the music
    /// at the source changed by choice.
    static let quietMoveEnds: Set<String> = [ConnectErrorCode.superseded, ConnectErrorCode.changed]

    /// The controlled device as this one shows it, refreshed each second while controlling.
    public private(set) var remoteNow: RemotePlayback?
    /// The name of the device a move is on its way to, while it is.
    public private(set) var moving: String?
    /// Whether the server in use speaks Octo Connect.
    public private(set) var supported = false
    /// Whether this device's own player is playing now (updated at once, before any SSE echo).
    public private(set) var localPlaying = false

    @ObservationIgnored public let controller: ConnectController
    @ObservationIgnored public private(set) var remote: ConnectRemote!
    @ObservationIgnored public private(set) var publisher: ConnectPublisher!
    /// The strip: where the person's music is or was, and the tap that takes it here.
    @ObservationIgnored public private(set) var offers: ConnectOffers!
    @ObservationIgnored public var strings: @MainActor () -> OctoCatalog = { OctoStrings.shared.current }
    @ObservationIgnored private let player: ConnectPlayer
    @ObservationIgnored private let volume: ConnectVolume
    @ObservationIgnored private let prefs: @MainActor () -> ConnectPrefs
    @ObservationIgnored private let hooks: ConnectHooks
    @ObservationIgnored private let appVersion: String
    @ObservationIgnored private let leaveGraceMs: Int64
    @ObservationIgnored private var account: ConnectAccount?
    @ObservationIgnored private var chain: Task<Void, Never>?
    @ObservationIgnored private var inFront = true
    @ObservationIgnored private var leaveJob: Task<Void, Never>?
    @ObservationIgnored private var ticker: Task<Void, Never>?
    @ObservationIgnored private var remoteTicker: Task<Void, Never>?
    @ObservationIgnored private var viewMono: Int64 = 0
    @ObservationIgnored private var movedFromHereUntil: Int64 = 0
    @ObservationIgnored private var wasPlaying = false
    @ObservationIgnored private var localWaiters: [LocalWait] = []
    @ObservationIgnored private var lastEnabled: Bool
    @ObservationIgnored private var lastPauseWhenElsewhere: Bool
    @ObservationIgnored private var lastDeviceName: String
    @ObservationIgnored private var filling: Task<Void, Never>?
    @ObservationIgnored private var car = false
    /// Raised by every start here and every play the person starts, so a start only goes on while it is the latest.
    @ObservationIgnored private var startGen = 0
    /// Raised only by a new list here (the person's, a move's, a command that replaces the queue),
    /// so a Play on the same song never cuts short the rest of a move's queue coming in.
    @ObservationIgnored private var listGen = 0
    /// The generation of a start the strip or the server gave up on: it is stopped, not just left.
    @ObservationIgnored private var abandonedGen = -1
    /// The generation of a start the person cancelled: it is stopped and answers as superseded.
    @ObservationIgnored private var cancelledGen = -1
    /// The start in flight (-1 when none), the move command it came from, and whether this device
    /// asked for it (its own take-here, or a move here it requested).
    @ObservationIgnored private var startingGen = -1
    @ObservationIgnored private var startingCommandId: String?
    @ObservationIgnored private var startLoaded = false
    @ObservationIgnored private var startingOwn = false
    @ObservationIgnored private var startWait: (gen: Int, wait: StartWait)?
    /// The move that last sounded here, until the next start or the person's own play: a late
    /// word from the server that it expired pauses it.
    @ObservationIgnored private var lastSoundedCommandId: String?
    /// How each move here that ended is to be told to the app once its answer has gone to the server.
    @ObservationIgnored private var endedUnanswered: [String: ConnectResult] = [:]

    public init(player: ConnectPlayer, volume: ConnectVolume, prefs: @escaping @MainActor () -> ConnectPrefs, hooks: ConnectHooks = ConnectHooks(),
                appVersion: String, time: ConnectTime = SystemConnectTime(), leaveGraceMs: Int64 = 2_000,
                random: @escaping @MainActor () -> Double = { Double.random(in: 0..<1) }) {
        self.player = player
        self.volume = volume
        self.prefs = prefs
        self.hooks = hooks
        self.appVersion = appVersion
        self.leaveGraceMs = leaveGraceMs
        let initialPrefs = prefs()
        lastEnabled = initialPrefs.enabled
        lastPauseWhenElsewhere = initialPrefs.pauseWhenElsewhere
        lastDeviceName = initialPrefs.deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        let controller = ConnectController(transport: { nil }, onCommand: { _ in .failed("failed") }, time: time, random: random)
        self.controller = controller
        wasPlaying = player.now.playing
        localPlaying = wasPlaying
        remote = ConnectRemote(controller: controller, onChange: { [weak self] in self?.remoteChanged($0) },
                               onFailed: { [weak self] in self?.remoteFailed($0) })
        publisher = ConnectPublisher(
            controller: controller, snapshot: { [weak self] in self?.snapshot() ?? LocalPlayback() },
            about: { [weak self] in DeviceAbout(name: self?.deviceName() ?? "", platform: Self.platform, appVersion: self?.appVersion ?? "") },
            capabilities: { [weak self] in self?.capabilities() ?? ConnectCapabilities() },
            enabled: { [weak self] in self?.prefs().enabled ?? false },
            pauseWhenElsewhere: { [weak self] in self?.prefs().pauseWhenElsewhere ?? false },
            onPausedElsewhere: { [weak self] by in
                guard let self else { return }
                Task { _ = await self.pauseSystem(Self.reasonElsewhere, by: by) }
            })
        let offers = ConnectOffers(controller: controller, capabilities: { [weak self] in self?.capabilities() ?? ConnectCapabilities() })
        self.offers = offers
        offers.startLocal = { [weak self] load in
            guard let self else { return .failed("failed") }
            return self.answer(await self.startLoad(load, .local), load)
        }
        offers.takeSaved = { [weak self] saved in await self?.hooks.takeSaved(saved) }
        offers.abandonStart = { [weak self] in self?.abandonOwnStart() }
        offers.cancelStart = { [weak self] in self?.cancelStart() }
        controller.onCommand = { [weak self] command in await self?.run(command) ?? .failed("failed") }
        controller.onAnswered = { [weak self] command in self?.answered(command) }
        controller.transport = { [weak self] in self?.transportNow() }
        controller.addViewListener { [weak self] _ in self?.viewMono = time.monoMs() }
        controller.addStatusListener { [weak self] status in self?.statusChanged(status) }
    }

    public var status: ConnectStatus { controller.status }
    public var view: ConnectView { controller.view }
    public var target: String? { remote.target }
    public var stopReason: ConnectStopReason { controller.stopReason }
    private var time: ConnectTime { controller.time }

    /// While another device is being controlled, every control acts there and none plays here.
    public var routesControls: Bool { remote.target != nil }

    /// The Devices list's state now, one of the four the picker shows.
    public var listState: ConnectListState {
        ConnectChoice.listState(view, enabled: prefs().enabled, status: status, stopReason: stopReason)
    }

    public func choice(for device: ConnectDevice) -> ConnectRowChoice {
        let here = player.now
        return ConnectChoice.forRow(device, selfId: view.selfDeviceId, activeId: view.activeDeviceId, selfPlaying: here.playing,
                                    selfLoaded: here.loaded, targetId: target)
    }

    /// The signed-in server changed (or none is): a different account signs this device off its last one first.
    public func follow(_ next: ConnectAccount?) async {
        await serially { [self] in
            let switched = account?.key != next?.key
            if let before = account, next?.key != before.key {
                remote.release()
                await controller.switchAccount()
            }
            account = next
            supported = next?.supported == true
            if switched { offers.setAccount(next?.offerStore) }
            syncOffers()
            await syncLocked()
        }
    }

    /// The strip follows whether Connect is on for this account and whether its server keeps places.
    private func syncOffers() {
        offers.setConnect(account?.supported == true && prefs().enabled, hasPlaces: account?.hasPlaces == true)
    }

    /// A car is connected: Connect stays on while it is, in front or not.
    public func keepAlive(car on: Bool) {
        guard car != on else { return }
        car = on
        sync()
    }

    /// A play the person started here (a list, a song, a station, Play on a paused queue, from the
    /// screen, the lock screen or a key): a start for another device or the strip gives way, and
    /// a new list starts a new listening session.
    public func personPlayed(newList: Bool) {
        publisher.clearRemoteStart()
        lastSoundedCommandId = nil
        startGen += 1
        offers.personPlayed()
        if newList {
            listGen += 1
            publisher.listStarted()
        }
    }

    /// A pause the person made here (on screen, the lock screen, a key, Siri, the car): a start
    /// still in flight here ends as a newer play would, its queue going and nothing said; the
    /// music elsewhere stays where it is.
    public func personPaused() {
        publisher.clearRemoteStart()
        guard startingGen >= 0 else { return }
        cancelStart()
    }

    /// A start the system made on its own (a car connecting, earbuds coming back): it never takes
    /// the music from another device.
    public func systemStarted() {
        remoteStarting()
    }

    /// Whether an automatic start should hold: music plays on another install as far as this
    /// device knows (live places, or held or cached ones under a minute old), unless Play separately is on.
    public func systemStartHolds() -> Bool {
        prefs().pauseWhenElsewhere && offers.musicPlaysElsewhere()
    }

    /// A route the person chose without a strip, with nothing loaded here: takes a place that is
    /// not live through take-here once online. `.none` to fall back to resuming here.
    public func systemResume() async -> SystemResume {
        await offers.systemResume()
    }

    /// `systemResume` for a voice request, which cannot wait long: past `capMs` (10 s) it answers
    /// taken with the start still going on here.
    public func systemResume(waitingAtMost capMs: Int64) async -> SystemResume {
        await offers.systemResume(waitingAtMost: capMs)
    }

    /// Only the background is away: covered for a moment, the app is still here.
    public func scene(_ phase: ConnectScene) {
        switch phase {
        case .active: foreground(true)
        case .background: foreground(false)
        case .inactive: break
        }
    }

    /// The app came to the front, or left it.
    public func foreground(_ front: Bool) {
        inFront = front
        remote.setAway(!front)
        sync()
        if front && controller.status == .offline { controller.reconnect() }
    }

    /// The player's state changed: report it, keep the position checks, and stay reachable while it plays.
    public func localChanged() {
        let now = player.now
        if now.playing && !wasPlaying && remote.target != nil { release() }
        let changedPlaying = now.playing != wasPlaying
        if wasPlaying && !now.playing { log("sound-stop", trackId: now.current?.trackId, positionMs: now.positionMs) }
        wasPlaying = now.playing
        if localPlaying != now.playing { localPlaying = now.playing }
        offers.setSelfPlaying(now.playing)
        publisher.changed(snapshot())
        syncTicker()
        for waiter in localWaiters where waiter.wanted(now) { waiter.finish(now) }
        localWaiters.removeAll { $0.done }
        if changedPlaying { sync() }
    }

    /// The volume changed, by anyone.
    public func volumeChanged() {
        publisher.changed()
    }

    /// Remote control, Play separately, or the device name changed.
    public func settingsChanged() {
        let current = prefs()
        let on = current.enabled
        let pause = current.pauseWhenElsewhere
        let name = current.deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        if on != lastEnabled {
            lastEnabled = on
            lastPauseWhenElsewhere = pause
            lastDeviceName = name
            if !on { release() }
            syncOffers()
            sync()
            return
        }
        if pause != lastPauseWhenElsewhere {
            lastPauseWhenElsewhere = pause
            if !pause { release() }
        }
        if name != lastDeviceName {
            lastDeviceName = name
            if controller.isOnline { publisher.connected() }
        }
    }

    /// Signs this device off now (sign-out), so the others stop showing it at once.
    public func leave() async {
        release()
        await controller.leave()
    }

    /// The same account's sign-in changed (another address, a new password, signed in again): a
    /// live stream opens again through it, and a stop for a refused sign-in or a removed device
    /// starts over.
    public func signInChanged() {
        switch controller.status {
        case .online, .connecting, .offline: controller.reconnect()
        case .off, .stopped:
            controller.signedInAgain()
            sync()
        }
    }

    public func reconnect() {
        if account?.supported == true && prefs().enabled { controller.reconnect() }
    }

    public func deviceName() -> String {
        let named = prefs().deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        return named.isEmpty ? hooks.defaultName() : String(named.prefix(ConnectPrefs.nameMax))
    }

    /// Whether the transport the controller reads is the one in use.
    func transportNow() -> ConnectTransport? {
        guard let account, account.supported, prefs().enabled else { return nil }
        return account.transport
    }

    private func serially(_ work: @escaping @MainActor () async -> Void) async {
        let before = chain
        let next = Task { @MainActor in
            await before?.value
            await work()
        }
        chain = next
        await next.value
    }

    private func sync() {
        Task { [weak self] in
            await self?.serially { [weak self] in await self?.syncLocked() }
        }
    }

    /// A start in flight here keeps Connect on too, so its answer and its progress reach the server.
    private var alive: Bool { inFront || car || player.now.playing || startingGen >= 0 }

    private func syncLocked() async {
        let wanted = account?.supported == true && prefs().enabled
        leaveJob?.cancel()
        leaveJob = nil
        if wanted && alive {
            let s = controller.status
            let final = controller.stopReason == .signedOut || controller.stopReason == .revoked
            if s != .online && s != .connecting && s != .offline && !(s == .stopped && final) { controller.start() }
        } else if wanted {
            let s = controller.status
            guard s == .online || s == .connecting || s == .offline else { return }
            hooks.leaving()
            let clock = time
            let grace = leaveGraceMs
            leaveJob = Task { [weak self] in
                do { try await clock.sleep(ms: grace) } catch { return }
                await self?.serially { [weak self] in
                    guard let self, !self.alive else { return }
                    await self.controller.leave()
                }
            }
        } else if controller.status != .off {
            release()
            if let account, !prefs().enabled {
                await controller.leave(via: account.transport)
            } else {
                controller.stop(.turnedOff)
            }
        }
    }

    private func statusChanged(_ status: ConnectStatus) {
        if status == .online { publisher.connected() }
        syncTicker()
        refreshRemote()
    }

    /// Positions are checked each second only while this device plays and Connect is online to hear them.
    private func syncTicker() {
        let wanted = player.now.playing && controller.isOnline
        if wanted == (ticker != nil) { return }
        ticker?.cancel()
        ticker = nil
        guard wanted else { return }
        let clock = time
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                do { try await clock.sleep(ms: Self.tickMs) } catch { return }
                self?.publisher.ticked()
            }
        }
    }

    private func capabilities() -> ConnectCapabilities {
        ConnectCapabilities(canReceivePlayback: true, canControlVolume: volume.controllable, canPlayOutside: hooks.canPlayOutside(),
                            canPlayRadio: true, autoplayRestricted: false)
    }

    /// The server's clock now, read from the last view and this device's monotonic clock.
    public func serverNow() -> Int64 {
        let v = controller.view
        guard v.serverNowMs > 0 else { return time.wallMs() }
        return v.serverNowMs + (time.monoMs() - viewMono)
    }

    private func snapshot() -> LocalPlayback {
        let n = player.now
        var out = LocalPlayback()
        out.playing = n.playing
        out.buffering = n.buffering
        out.positionMs = n.position(at: time.monoMs())
        out.playbackRate = n.speed > 0 ? n.speed : 1
        out.volume = volume.level
        out.muted = volume.muted
        out.shuffle = n.shuffle
        out.repeatMode = n.repeatMode
        out.sleepTimer = Self.sleepOf(n.sleep) { [weak self] left in (self?.serverNow() ?? 0) + left }
        out.current = n.current
        out.queue = n.radio ? [] : n.queue
        out.index = n.radio ? -1 : n.index
        out.radioSeedId = n.radioSeedId
        out.radio = n.radio
        return out
    }

    /// The sleep timer as a report carries it.
    public static func sleepOf(_ state: SleepState, remainingToServer: (Int64) -> Int64) -> ConnectSleepTimer? {
        switch state {
        case .counting(let remainingMs): ConnectSleepTimer(kind: ConnectSleepTimer.time, endsAtServerMs: remainingToServer(Int64(remainingMs)))
        case .endOfSong, .afterSong: ConnectSleepTimer(kind: ConnectSleepTimer.endOfTrack)
        case .songs(let left): ConnectSleepTimer(kind: ConnectSleepTimer.afterSongs, remainingSongs: left)
        case .off: nil
        }
    }

    /// Whether another device plays now while this one is online to know it.
    public func anotherDevicePlays() -> Bool {
        guard controller.isOnline else { return false }
        let v = controller.view
        return v.activeDeviceId != nil && v.activeDeviceId != v.selfDeviceId && v.active?.playing == true
    }

    /// Whether headphones connecting leave the music here alone: this device steers another
    /// (even one that is paused), or Play separately is off while another device plays (as the
    /// live view or the places held or cached under a minute say).
    public func holdsHeadsetResume() -> Bool {
        routesControls || (prefs().pauseWhenElsewhere && (anotherDevicePlays() || systemStartHolds()))
    }

    func run(_ command: ConnectCommand) async -> ConnectResult {
        let action = command.action
        if case .pauseSystem(let reason, let by, let moveId) = action {
            return await pauseSystem(reason, by: by, toId: command.fromDeviceId, moveId: moveId)
        }
        await filling?.value
        guard prefs().enabled else { return .failed("remote_off", strings().get("connect.err_remote_off_this_device")) }
        switch action {
        case .setVolume, .stepVolume: return applyVolume(action)
        case .cancelSleepTimer:
            player.cancelSleep()
            return .done
        default: return await carryOut(command)
        }
    }

    private func carryOut(_ command: ConnectCommand) async -> ConnectResult {
        let p = player
        let now = p.now
        if command.action.replacesQueue {
            startGen += 1
            listGen += 1
        }
        switch command.action {
        case .loadTransfer(let load): return await takeOver(command, load)
        case .play: return now.playing ? .done : await starting { p.play() }
        case .togglePlay:
            if now.playing {
                p.pause()
                return .done
            }
            return await starting { p.play() }
        case .pause, .stop:
            p.pause()
            return .done
        case .next:
            p.next()
            return .done
        case .previous:
            p.previous()
            return .done
        case .seek(let positionMs):
            p.seek(toMs: max(0, positionMs))
            return .done
        case .setShuffle(let on):
            p.setShuffle(on)
            return .done
        case .setRepeat(let mode):
            p.setRepeat(mode)
            return .done
        case .jumpTo(let index, let trackId):
            remoteStarting()
            return p.jumpTo(index: index, trackId: trackId) ? await started() : .failed(Self.stale)
        case .playTracks(let trackIds, let startIndex, let positionMs, let shuffle, _):
            let ids = trackIds.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            guard !ids.isEmpty else { return notOnServer() }
            remoteStarting()
            let request = ServerPlay(ids: ids, start: min(max(startIndex, 0), ids.count - 1), positionMs: max(0, positionMs ?? 0), play: true,
                                     shuffle: shuffle)
            let gen = startGen
            let list = listGen
            guard await playHere(request, saving: false, stillWanted: { [weak self] in self?.startGen == gen },
                                 listWanted: { [weak self] in self?.listGen == list }) else {
                return notOnServer()
            }
            return await started()
        case .playNext(let ids): return added(await p.addServerSongs(ids.filter { !$0.isEmpty }, next: true))
        case .addToQueue(let ids): return added(await p.addServerSongs(ids.filter { !$0.isEmpty }, next: false))
        case .moveQueueItem(let from, let to, let revision):
            if revision != publisher.currentQueueRevision { return .failed(Self.stale) }
            return p.moveUpcoming(from: from, to: to) ? .done : .failed("unsupported", strings().get("connect.err_only_upcoming"))
        case .removeQueueItem(let index, let trackId, let revision):
            if revision != publisher.currentQueueRevision { return .failed(Self.stale) }
            return p.remove(index: index, trackId: trackId) ? .done : .failed(Self.stale)
        case .clearUpcoming:
            p.clearUpcoming()
            return .done
        case .playRadio(let stationId, let stationUuid):
            remoteStarting()
            let gen = startGen
            guard await p.playStation(id: stationId, uuid: stationUuid, stillWanted: { [weak self] in self?.startGen == gen }) else {
                return stationNotSaved()
            }
            return await started()
        case .unknown: return .failed("unsupported", strings().get("connect.err_unsupported_this_device"))
        case .setVolume, .stepVolume, .cancelSleepTimer, .pauseSystem: return .done
        }
    }

    /// The server stops this device: quietly for an expired move, with one line otherwise. Music
    /// moved away to `toId` is then controlled from here, as the device that starts a move does,
    /// so play here acts where the music is instead of resuming the copy left behind.
    func pauseSystem(_ reason: String, by name: String?, toId: String? = nil, moveId: String? = nil) async -> ConnectResult {
        let by = (name ?? "").trimmingCharacters(in: .whitespaces)
        let sounding = player.now.playing
        switch reason {
        case Self.reasonExpired:
            guard let moveId else {
                player.pauseQuietly()
                return .done
            }
            if expiredWhileStarting(moveId) { return .done }
            if moveId == lastSoundedCommandId {
                lastSoundedCommandId = nil
                player.pauseQuietly()
            }
        case Self.reasonElsewhere:
            if prefs().pauseWhenElsewhere && sounding {
                player.pauseQuietly()
                pausedBy(by, .playingThere)
            }
        default:
            if sounding {
                player.pauseQuietly()
                pausedBy(by, .movedThere)
            }
            if reason == Self.reasonTransferred { controlWhereItWent(toId) }
        }
        return .done
    }

    /// The server ended the move `moveId` while its start is still in flight here: it stops.
    private func expiredWhileStarting(_ moveId: String) -> Bool {
        guard moveId == startingCommandId && startingGen == startGen else { return false }
        abandonStart()
        return true
    }

    private func pausedBy(_ by: String, _ because: PausedBecause) {
        let ownMove = because == .movedThere && time.monoMs() < movedFromHereUntil
        if !ownMove { say(ConnectWords.pausedBy(strings(), device: by.isEmpty ? otherDevice() : by, moved: because == .movedThere)) }
    }

    private func controlWhereItWent(_ toId: String?) {
        guard let toId, toId != view.selfDeviceId, view.device(toId) != nil, prefs().enabled, remote.target != toId else { return }
        control(toId)
    }

    private func applyVolume(_ action: ConnectAction) -> ConnectResult {
        guard volume.controllable else { return .failed("unsupported", strings().get("connect.err_volume_fixed_this_device")) }
        let now = VolumeLevel(volume.level, muted: volume.muted)
        let next: VolumeLevel
        switch action {
        case .setVolume(let level, let muted):
            switch muted {
            case true?:
                var held = now
                held.muted = true
                next = held
            case false?: next = now.set(level > 0 ? level : VolumeLevel.unmuteFloor)
            case nil: next = now.set(level)
            }
        case .stepVolume(let delta): next = now.step(delta)
        default: next = now
        }
        if next.level != now.level && next.level > 0 { volume.set(next.level) }
        if next.muted != now.muted { volume.setMuted(next.muted) }
        return .done
    }

    private func added(_ ok: Bool) -> ConnectResult { ok ? .done : notOnServer() }

    private func notOnServer() -> ConnectResult { .failed("not_found", strings().get("connect.err_songs_not_on_server")) }

    private func stationNotSaved() -> ConnectResult { .failed("station_not_found", strings().get("connect.err_station_not_saved")) }

    private func starting(_ start: () -> Void) async -> ConnectResult {
        startGen += 1
        remoteStarting()
        start()
        return await started()
    }

    /// A start here another device or the system asked for: it is not the person's, and a late
    /// expiry of a move that sounded before no longer pauses what plays now.
    private func remoteStarting() {
        lastSoundedCommandId = nil
        publisher.markRemoteStart()
    }

    /// Answers once the music plays here, or after a short wait; a song that cannot play says so.
    private func started() async -> ConnectResult {
        guard let settled = await waitLocal(Self.startWaitMs, { ($0.playing && !$0.buffering) || $0.problem != nil }) else { return .done }
        if !settled.playing, let problem = settled.problem { return .failed("not_playable", problem) }
        return .done
    }

    private func waitLocal(_ ms: Int64, _ wanted: @escaping @MainActor (LocalNow) -> Bool) async -> LocalNow? {
        let now = player.now
        if wanted(now) { return now }
        let wait = LocalWait(wanted)
        localWaiters.append(wait)
        let clock = time
        let timer = Task { @MainActor in
            do {
                try await clock.sleep(ms: ms)
                wait.finish(nil)
            } catch {}
        }
        let got = await wait.result()
        timer.cancel()
        localWaiters.removeAll { $0 === wait }
        return got
    }

    private func takeOver(_ command: ConnectCommand, _ load: ConnectLoadTransfer) async -> ConnectResult {
        if let expires = load.expiresAtServerMs, max(command.serverNowMs, serverNow()) > expires { return .failed(Self.reasonExpired) }
        return answer(await startLoad(load, .command(command)), load)
    }

    /// The answer a start that ended as `end` gives.
    private func answer(_ end: StartEnd, _ load: ConnectLoadTransfer) -> ConnectResult {
        switch end {
        case .sounding: return .done
        case .notPlayable(let problem): return .failed("not_playable", problem)
        case .notFound:
            if load.current?.kind == ConnectTrackKind.radio { return stationNotSaved() }
            return load.queueTrackIds.contains(where: { !$0.trimmingCharacters(in: .whitespaces).isEmpty })
                ? notOnServer() : .failed("nothing_to_play")
        case .targetSlow, .abandoned: return .failed(ConnectErrorCode.targetSlow)
        case .superseded, .cancelled: return .failed(ConnectErrorCode.superseded)
        }
    }

    /// Starts a move's music here and, when it is to play, waits for sound. A move whose server
    /// gives a give-up time waits while the start makes progress until 300 ms before it, telling
    /// the server every 2 s that it is still starting; this device's own take-here waits the same
    /// way for 30 s; both fail when the player sits idle with the song for 2 s. A move from a
    /// server without one keeps the move's time (6 s at most, and 300 ms before it expires,
    /// counted from now, the song lookup included). A command is answered as a remote start;
    /// this device's own start claims the music. The place is carried on from when the source
    /// read it, and set right with one seek once sound starts if it is off by more than 750 ms.
    func startLoad(_ load: ConnectLoadTransfer, _ origin: StartOrigin) async -> StartEnd {
        let p = player
        var command: ConnectCommand?
        var waitMs = Self.startWaitLoadMs
        var progressing = true
        switch origin {
        case .command(let sent):
            command = sent
            let serverAt = max(sent.serverNowMs, serverNow())
            if let giveUpAt = load.giveUpAtServerMs {
                waitMs = giveUpAt - Self.expirySlackMs - serverAt
            } else {
                progressing = false
                if let expires = load.expiresAtServerMs { waitMs = min(waitMs, expires - serverAt - Self.expirySlackMs) }
            }
            startingCommandId = sent.commandId
            let me = controller.view.selfDeviceId
            startingOwn = !me.isEmpty && sent.fromDeviceId == me
        case .local:
            waitMs = Self.localStartGiveUpMs
            startingCommandId = nil
            startingOwn = true
        }
        startGen += 1
        listGen += 1
        lastSoundedCommandId = nil
        let gen = startGen
        let list = listGen
        startingGen = gen
        startLoaded = false
        let wanted: @MainActor () -> Bool = { [weak self] in self?.startGen == gen }
        let listWanted: @MainActor () -> Bool = { [weak self] in self?.listGen == list }
        if load.play && command != nil { publisher.markRemoteStart(windowMs: ConnectPublisher.remoteStartCapMs) }
        if load.play { began(command) }
        let ticker = progressing && load.play ? command.map { progressTicker($0) } : nil
        let ends = time.monoMs() + max(0, waitMs)
        let place = { [weak self] () -> Int64 in self?.carriedPlace(load) ?? max(0, load.positionMs) }
        var start: (@MainActor () async -> Bool)?
        if let current = load.current, current.kind == ConnectTrackKind.radio {
            start = { await p.playStation(id: current.stationId, uuid: current.stationUuid, stillWanted: wanted) }
        } else {
            let ids = load.queueTrackIds.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            if !ids.isEmpty {
                var rows: [Int: ConnectQueueRow] = [:]
                for row in load.queueTracks { rows[row.index] = row }
                let base = ServerPlay(ids: ids, start: min(max(load.startIndex, 0), ids.count - 1), positionMs: max(0, load.positionMs),
                                      play: load.play, shuffle: load.shuffle, repeatMode: load.repeatMode, rows: rows, current: load.current)
                start = { [weak self] in
                    guard let self else { return false }
                    var request = base
                    request.positionMs = place()
                    return await self.playHere(request, saving: true, stillWanted: wanted, listWanted: listWanted)
                }
            }
        }
        var end = StartEnd.notFound
        if let start { end = await startAndWait(gen: gen, play: load.play, endsAtMono: ends, failsWhenIdle: progressing, start: start) }
        ticker?.cancel()
        if case .notPlayable = end { p.pauseQuietly() }
        if end != .sounding && load.play && startingGen == gen { publisher.clearRemoteStart() }
        if end == .sounding {
            if !load.play, load.current?.kind == ConnectTrackKind.radio { p.pause() }
            if load.play {
                settlePlace(load)
                let heard = p.sounding
                log("sound-start", trackId: heard.trackId, positionMs: heard.positionMs)
            }
            if let command {
                if load.play { lastSoundedCommandId = command.commandId }
                carrySleep(load.sleepTimer)
                if load.skippedLocalCount > 0 {
                    let from = (load.fromDeviceName ?? "").isEmpty ? otherDevice() : load.fromDeviceName ?? ""
                    say(strings().plural("connect.songs_stayed", count: load.skippedLocalCount, ["device": from]))
                }
            } else {
                publisher.claimPlayback()
            }
        }
        ended(gen, answer(end, load), commandId: command?.commandId, told: load.play)
        return end
    }

    /// A start here began: the strip shows it, and the app keeps running until it ends.
    private func began(_ command: ConnectCommand?) {
        offers.startBegan(from: command?.fromDeviceId)
        hooks.startBegan(command?.commandId)
        sync()
    }

    /// The start `gen` ended; nothing when a newer start has taken its place. A start that was
    /// `told` (one that plays) tells the strip now and the app once the move's answer has gone to
    /// the server, so the app keeps running until then.
    private func ended(_ gen: Int, _ result: ConnectResult, commandId: String?, told: Bool) {
        guard startingGen == gen else { return }
        startingGen = -1
        startingCommandId = nil
        startLoaded = false
        startingOwn = false
        if told {
            offers.startEnded(result)
            if let commandId {
                endedUnanswered[commandId] = result
            } else {
                hooks.startEnded(result)
            }
        }
        sync()
    }

    /// The answer to `command` has gone to the server: a start it began here is over for the app too.
    private func answered(_ command: ConnectCommand) {
        guard let result = endedUnanswered.removeValue(forKey: command.commandId) else { return }
        hooks.startEnded(result)
    }

    /// Tells the server the move `command` is still starting here, at once and then every 2 s,
    /// outside the commands carried out one after another. A reply that the move is over stops
    /// the start while it is still in flight; any other reply, or one that comes after sound,
    /// changes nothing.
    private func progressTicker(_ command: ConnectCommand) -> Task<Void, Never> {
        let clock = time
        let controller = controller
        return Task { [weak self] in
            while !Task.isCancelled {
                let reply = await controller.progress(commandId: command.commandId, fromDeviceId: command.fromDeviceId)
                if reply?.errorCode == ConnectErrorCode.transferExpired, let self { _ = self.expiredWhileStarting(command.commandId) }
                do { try await clock.sleep(ms: Self.progressEveryMs) } catch { return }
            }
        }
    }

    /// Where the move's song is now: its place carried on from the server time it was read for
    /// (a paused source's place as it is).
    private func carriedPlace(_ load: ConnectLoadTransfer) -> Int64 {
        guard load.play, let at = load.positionAtServerMs else { return max(0, load.positionMs) }
        let place = max(0, load.positionMs + max(0, serverNow() - at))
        let length = load.current?.durationMs ?? 0
        return length > 0 ? min(place, length) : place
    }

    /// Once sound has started, a place more than 750 ms off where the source is now is set right with one seek.
    private func settlePlace(_ load: ConnectLoadTransfer) {
        guard load.positionAtServerMs != nil, load.current?.kind != ConnectTrackKind.radio else { return }
        let wanted = carriedPlace(load)
        if abs(player.sounding.positionMs - wanted) > Self.leftoverSeekMs { player.seek(toMs: wanted) }
    }

    /// Runs a start, then waits until it sounds (or not, when it is not to play), its time runs
    /// out, or a newer start takes over; with `failsWhenIdle`, a player that sits idle with the
    /// song for 2 s fails it. At the end of its time it stops what it started.
    private func startAndWait(gen: Int, play: Bool, endsAtMono: Int64, failsWhenIdle: Bool,
                              start: @escaping @MainActor () async -> Bool) async -> StartEnd {
        let wait = StartWait()
        startWait = (gen, wait)
        defer { if startWait?.gen == gen { startWait = nil } }
        let clock = time
        let timer = Task { @MainActor [weak self] in
            do { try await clock.sleep(ms: endsAtMono - clock.monoMs()) } catch { return }
            guard let self else { return }
            guard self.startGen == gen else { return wait.finish(self.stoppedEnd(gen)) }
            self.startGen += 1
            if self.startLoaded { self.stopLoadedStart() }
            wait.finish(.targetSlow)
        }
        let worker = Task { @MainActor [weak self] in
            guard let self else { return }
            let began = await start()
            guard !wait.done else { return }
            guard self.startGen == gen else { return wait.finish(self.stoppedEnd(gen)) }
            guard began else { return wait.finish(.notFound) }
            self.startLoaded = true
            guard play else { return wait.finish(.sounding) }
            var watch = SoundWatch()
            var idleSince: Int64?
            while !wait.done {
                guard self.startGen == gen else { return wait.finish(self.stoppedEnd(gen)) }
                let heard = self.player.sounding
                let now = clock.monoMs()
                if watch.heard(heard, nowMs: now) { return wait.finish(.sounding) }
                if !heard.playing, let problem = heard.problem { return wait.finish(.notPlayable(problem)) }
                if failsWhenIdle && !heard.playing && !heard.waiting {
                    let since = idleSince ?? now
                    idleSince = since
                    if now - since >= Self.idleFailMs { return wait.finish(.notPlayable(nil)) }
                } else {
                    idleSince = nil
                }
                do { try await clock.sleep(ms: SoundWatch.pollMs) } catch { return }
            }
        }
        let end = await wait.result()
        timer.cancel()
        worker.cancel()
        return end
    }

    /// How a start that a newer play, a give-up or a Cancel moved past ended.
    private func stoppedEnd(_ gen: Int) -> StartEnd {
        if cancelledGen == gen { return .cancelled }
        return abandonedGen == gen ? .abandoned : .superseded
    }

    /// The strip gave up on its own take-here: the start it began here stops; another device's
    /// move here is left to its own time.
    private func abandonOwnStart() {
        guard startingOwn else { return }
        abandonStart()
    }

    /// The strip gave up on a start here, or the server ended the move it came from: it stops,
    /// even while it buffers.
    private func abandonStart() {
        guard startingGen == startGen else { return }
        abandonedGen = startGen
        stopInFlight()
    }

    /// The person pressed Cancel on a start here, whoever asked for it: it stops, quietly.
    private func cancelStart() {
        guard startingGen == startGen else { return }
        cancelledGen = startGen
        stopInFlight()
    }

    /// Stops the start in flight and ends its wait at once, even with its lookup still out.
    private func stopInFlight() {
        let gen = startGen
        startGen += 1
        if startLoaded { stopLoadedStart() }
        publisher.clearRemoteStart()
        if let current = startWait, current.gen == gen { current.wait.finish(stoppedEnd(gen)) }
    }

    /// The queue a start was loading goes, and with it the rest of that list still to come in.
    private func stopLoadedStart() {
        listGen += 1
        player.stopStart()
    }

    /// Plays a list here within the server's wait for the answer, however long the list: the
    /// chosen song plays alone first and the rest goes in around it after the answer, before
    /// the next command runs. A chosen song that cannot play falls back to the whole list at once.
    /// Nothing is started or saved once `stillWanted` says no; the rest of the list and its save
    /// go on until a new list here (`listWanted`), whatever Play or Pause the person presses.
    private func playHere(_ request: ServerPlay, saving: Bool, stillWanted: @escaping @MainActor () -> Bool,
                          listWanted: @escaping @MainActor () -> Bool) async -> Bool {
        let p = player
        if request.ids.count > 1, request.ids.indices.contains(request.start) {
            var first = ServerPlay(ids: [request.ids[request.start]], start: 0, positionMs: request.positionMs, play: request.play,
                                   repeatMode: request.repeatMode, current: request.current)
            if let row = request.rows[request.start] { first.rows = [0: row] }
            if await p.playServerSongs(first, stillWanted: stillWanted) {
                filling = Task { @MainActor in
                    await p.fillServerSongs(request, stillWanted: listWanted)
                    if saving && listWanted() { p.saveQueueNow() }
                }
                return true
            }
            if !stillWanted() { return false }
        }
        guard await p.playServerSongs(request, stillWanted: stillWanted) else { return false }
        if saving && stillWanted() { p.saveQueueNow() }
        return true
    }

    /// One `connect-timing` line: the event, the server's clock, the song and its place.
    public func log(_ event: String, trackId: String?, positionMs: Int64) {
        hooks.log("connect-timing \(event) \(serverNow()) \(trackId ?? "-") \(positionMs)")
    }

    private func carrySleep(_ timer: ConnectSleepTimer?) {
        guard let timer else { return }
        switch timer.kind {
        case ConnectSleepTimer.time:
            if let ends = timer.endsAtServerMs {
                let left = ends - serverNow()
                if left > 0 { player.startSleep(forMs: Int(clamping: left)) }
            }
        case ConnectSleepTimer.endOfTrack: player.sleepAtEndOfSong()
        case ConnectSleepTimer.afterSongs:
            if let left = timer.remainingSongs, left > 0 { player.sleepAfterSongs(left) }
        default: break
        }
    }

    public func refreshRemote() {
        let next = remote.snapshot()
        if next != remoteNow { remoteNow = next }
    }

    private func remoteChanged(_ change: RemoteChange) {
        refreshRemote()
        syncRemoteTicker()
        offers.setControlling(remote.target != nil)
        switch change {
        case .lost(let lost):
            offers.lost(lost)
            log("lost", trackId: lost.trackId, positionMs: lost.positionMs ?? 0)
            if !hooks.stripShown() {
                say(strings().get("connect.went_offline", ["device": lost.name.isEmpty ? otherDevice() : lost.name]))
            }
        case .handedBack(_, let name): say(strings().get("connect.handed_back", ["device": name.isEmpty ? otherDevice() : name]))
        default: break
        }
    }

    private func syncRemoteTicker() {
        let wanted = remote.target != nil
        if wanted == (remoteTicker != nil) { return }
        remoteTicker?.cancel()
        remoteTicker = nil
        guard wanted else { return }
        let clock = time
        remoteTicker = Task { [weak self] in
            while !Task.isCancelled {
                do { try await clock.sleep(ms: Self.tickMs) } catch { return }
                self?.refreshRemote()
            }
        }
    }

    private func remoteFailed(_ failure: RemoteFailure) {
        if failure.result.errorCode == ConnectErrorCode.superseded { return }
        let words = ConnectWords.commandFailed(strings(), failure.result.errorCode, device: failure.device.name.isEmpty ? otherDevice() : failure.device.name)
        guard let retry = failure.retry else { return say(words) }
        say(words, strings().get("connect.retry")) { Task { _ = await retry() } }
    }

    private func otherDevice() -> String { strings().get("connect.devices") }

    private func say(_ line: String, _ actionLabel: String? = nil, _ action: (@MainActor () -> Void)? = nil) {
        hooks.say(line, actionLabel, action)
    }

    public func control(_ deviceId: String) {
        if player.now.playing || player.now.buffering { player.pauseQuietly() }
        remote.control(deviceId)
        refreshRemote()
    }

    public func stopControlling() { release() }

    private func release() {
        remote.release()
        refreshRemote()
    }

    /// Moves the music to `toId`, from the device it plays on now; on success, steers it there.
    public func moveTo(_ toId: String, from fromId: String? = nil) {
        guard moving == nil else { return }
        let v = controller.view
        let here = player.now
        let from = ConnectChoice.moveSource(v, targetId: remote.target, selfPlaying: here.playing, selfLoaded: here.loaded, explicitFrom: fromId)
        let to = nonEmpty(v.device(toId)?.name) ?? otherDevice()
        let fromName = nonEmpty(v.device(from)?.name) ?? otherDevice()
        moving = to
        let toHere = toId == v.selfDeviceId
        if !toHere { offers.movingTo(to) }
        let fromHere = from == v.selfDeviceId
        if fromHere { movedFromHereUntil = time.monoMs() + Self.ownMoveQuietMs }
        let clock = time
        Task { [weak self] in
            guard let self else { return }
            let slow = Task { [weak self] in
                do { try await clock.sleep(ms: Self.slowMoveMs) } catch { return }
                guard let self else { return }
                self.say(toHere ? self.strings().get("connect.moving_here") : self.strings().get("connect.moving_to", ["device": to]))
            }
            let result = await self.controller.transfer(to: toId, from: from)
            slow.cancel()
            self.moving = nil
            if !toHere { self.offers.movingTo(nil) }
            guard result.ok else {
                if Self.quietMoveEnds.contains(result.errorCode ?? "") { return }
                let words = self.moveFailedWords(result, toHere: toHere, to: to, from: fromName)
                if ConnectWords.moveRetries(result.errorCode) {
                    self.say(words, self.strings().get("connect.retry")) { [weak self] in self?.moveTo(toId, from: from) }
                } else {
                    self.say(words)
                }
                return
            }
            self.say(ConnectWords.moved(self.strings(), result, to: to, from: fromName, here: toId == v.selfDeviceId))
            if toId == v.selfDeviceId { self.release() } else { self.remote.control(toId) }
            self.refreshRemote()
        }
    }

    /// The words a failed move shows: a song the target could not play in its own words (generic
    /// ones when it gave none), and a start that took too long as this device's when it came here.
    private func moveFailedWords(_ result: ConnectTransferResult, toHere: Bool, to: String, from: String) -> String {
        if result.errorCode == "not_playable", let message = nonEmpty(result.message) { return message }
        if toHere && result.errorCode == ConnectErrorCode.targetSlow { return strings().get("connect.err_target_slow_here") }
        return ConnectWords.moveFailed(strings(), result.errorCode, to: to, from: from)
    }

    public func moveHere() {
        let v = controller.view
        let me = v.selfDeviceId
        guard !me.isEmpty else { return }
        let from = remote.target ?? (v.activeDeviceId != me ? v.activeDeviceId : nil) ?? v.others.first(where: { $0.online && $0.playing })?.deviceId
        guard let from else { return }
        moveTo(me, from: from)
    }

    private func send(_ block: @escaping @MainActor (ConnectRemote) async -> ConnectResult) {
        let remote = remote!
        Task { _ = await block(remote) }
    }

    public func togglePlay() { send { await $0.togglePlay() } }
    public func play() { send { await $0.play() } }
    public func pause() { send { await $0.pause() } }
    public func stopRemote() { send { await $0.stop() } }
    public func next() { send { await $0.next() } }
    public func previous() { send { await $0.previous() } }
    public func setShuffle(_ on: Bool) { send { await $0.setShuffle(on) } }
    public func cycleRepeat() { send { await $0.cycleRepeat() } }
    public func setRepeat(_ wire: String) { send { await $0.setRepeat(wire) } }
    public func jumpTo(row: Int) { send { await $0.jumpTo(row: row) } }
    public func removeRow(_ row: Int) { send { await $0.removeRow(row) } }
    public func moveRow(from: Int, to: Int) { send { await $0.moveRow(from: from, to: to) } }
    public func cancelRemoteSleep() { send { await $0.cancelSleepTimer() } }

    public func seek(toMs positionMs: Int64) {
        remote.seek(positionMs)
        refreshRemote()
    }

    public func remoteVolume(_ level: Double) {
        remote.setVolume(level)
        refreshRemote()
    }

    public func remoteMute(_ muted: Bool) {
        guard let d = remote.snapshot()?.device, d.muted != muted else { return }
        send { await $0.toggleMute() }
    }

    /// Songs picked here while steering another device play there (server ids), with a way to bring them back.
    public func playThere(_ serverIds: [String], start: Int, shuffle: Bool, skippedHere: Int = 0) {
        guard !serverIds.isEmpty else {
            return say(strings().get("connect.err_local_only", ["from": deviceName(), "device": remoteName()]))
        }
        Task { [weak self] in
            guard let self else { return }
            let result = await self.remote.playTracks(serverIds, start: min(max(start, 0), serverIds.count - 1), shuffle: shuffle ? true : nil)
            guard result.ok else { return }
            var line = self.strings().get("connect.playing_on", ["device": self.remoteName()])
            if skippedHere > 0 {
                line += " " + self.strings().plural("connect.songs_stayed", count: skippedHere, ["device": self.deviceName()])
            }
            self.say(line, self.strings().get("connect.move_here")) { [weak self] in self?.moveHere() }
        }
    }

    public func playStationThere(id stationId: String?, uuid stationUuid: String?) {
        if stationId == nil && (stationUuid ?? "").isEmpty { return say(strings().get("connect.err_radio", ["device": remoteName()])) }
        Task { [weak self] in
            guard let self else { return }
            let result = await self.remote.playRadio(stationId: stationId, stationUuid: stationUuid)
            if result.ok {
                self.say(self.strings().get("connect.playing_on", ["device": self.remoteName()]), self.strings().get("connect.move_here")) { [weak self] in
                    self?.moveHere()
                }
            }
        }
    }

    public func queueThere(_ serverIds: [String], next: Bool) {
        guard !serverIds.isEmpty else {
            return say(strings().get("connect.err_local_only", ["from": deviceName(), "device": remoteName()]))
        }
        Task { [weak self] in
            guard let self else { return }
            let result = next ? await self.remote.playNext(serverIds) : await self.remote.addToQueue(serverIds)
            if result.ok { self.say(self.strings().get(next ? "connect.playing_next_on" : "connect.added_on", ["device": self.remoteName()])) }
        }
    }

    public func remoteName() -> String { nonEmpty(remote.snapshot()?.device.name) ?? otherDevice() }

    private func nonEmpty(_ text: String?) -> String? {
        guard let text, !text.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        return text
    }
}

/// How one start ended: handed over once, to whichever asks first.
@MainActor
private final class StartWait {
    private(set) var done = false
    private var got: StartEnd = .superseded
    private var waiter: CheckedContinuation<StartEnd, Never>?

    func finish(_ end: StartEnd) {
        guard !done else { return }
        done = true
        got = end
        waiter?.resume(returning: end)
        waiter = nil
    }

    func result() async -> StartEnd {
        if done { return got }
        return await withCheckedContinuation { continuation in
            if done {
                continuation.resume(returning: got)
            } else {
                waiter = continuation
            }
        }
    }
}

/// One wait for the player to reach a state: handed over once, or nil when the time is up.
@MainActor
private final class LocalWait {
    let wanted: @MainActor (LocalNow) -> Bool
    private(set) var done = false
    private var got: LocalNow?
    private var waiter: CheckedContinuation<LocalNow?, Never>?

    init(_ wanted: @escaping @MainActor (LocalNow) -> Bool) {
        self.wanted = wanted
    }

    func finish(_ now: LocalNow?) {
        guard !done else { return }
        done = true
        got = now
        waiter?.resume(returning: now)
        waiter = nil
    }

    func result() async -> LocalNow? {
        if done { return got }
        return await withCheckedContinuation { continuation in
            if done {
                continuation.resume(returning: got)
            } else {
                waiter = continuation
            }
        }
    }
}
