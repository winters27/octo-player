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

/// This device's own player as Octo Connect sees it: what it plays, in server song ids, and
/// what another device may ask of it.
@MainActor
public protocol ConnectPlayer: AnyObject {
    var now: LocalNow { get }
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
    /// Plays server songs here; false when none of them can play.
    func playServerSongs(_ request: ServerPlay) async -> Bool
    /// Puts the rest of `request` in around its song at `start`, which plays alone now, and then
    /// its shuffle; nothing when another song plays by then.
    func fillServerSongs(_ request: ServerPlay) async
    func addServerSongs(_ ids: [String], next: Bool) async -> Bool
    func playStation(id: String?, uuid: String?) async -> Bool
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

/// The signed-in server as Connect needs it: who, whether it speaks Connect, and how to reach it.
@MainActor
public struct ConnectAccount {
    public var key: String
    public var supported: Bool
    public var transport: ConnectTransport

    public init(key: String, supported: Bool, transport: ConnectTransport) {
        self.key = key
        self.supported = supported
        self.transport = transport
    }
}

/// The hooks the rest of the app gives Connect, each a plain function so tests stand in for them.
public struct ConnectHooks {
    public var say: @MainActor (_ line: String, _ action: String?, _ onAction: (@MainActor () -> Void)?) -> Void
    public var defaultName: @MainActor () -> String
    public var canPlayOutside: @MainActor () -> Bool
    /// A sign-off is on its way while the app is away: the app keeps itself awake to send it.
    public var leaving: @MainActor () -> Void

    public init(say: @escaping @MainActor (String, String?, (@MainActor () -> Void)?) -> Void = { _, _, _ in },
                defaultName: @escaping @MainActor () -> String = { "iPhone" },
                canPlayOutside: @escaping @MainActor () -> Bool = { true },
                leaving: @escaping @MainActor () -> Void = {}) {
        self.say = say
        self.defaultName = defaultName
        self.canPlayOutside = canPlayOutside
        self.leaving = leaving
    }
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
    public static let reasonExpired = "transfer_expired"
    public static let reasonElsewhere = "playing_elsewhere"
    public static let reasonTransferred = "transferred"
    static let stale = "stale_revision"

    /// The controlled device as this one shows it, refreshed each second while controlling.
    public private(set) var remoteNow: RemotePlayback?
    /// The name of the device a move is on its way to, while it is.
    public private(set) var moving: String?
    /// Whether the server in use speaks Octo Connect.
    public private(set) var supported = false

    @ObservationIgnored public let controller: ConnectController
    @ObservationIgnored public private(set) var remote: ConnectRemote!
    @ObservationIgnored public private(set) var publisher: ConnectPublisher!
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
    @ObservationIgnored private var filling: Task<Void, Never>?

    public init(player: ConnectPlayer, volume: ConnectVolume, prefs: @escaping @MainActor () -> ConnectPrefs, hooks: ConnectHooks = ConnectHooks(),
                appVersion: String, time: ConnectTime = SystemConnectTime(), leaveGraceMs: Int64 = 2_000,
                random: @escaping @MainActor () -> Double = { Double.random(in: 0..<1) }) {
        self.player = player
        self.volume = volume
        self.prefs = prefs
        self.hooks = hooks
        self.appVersion = appVersion
        self.leaveGraceMs = leaveGraceMs
        lastEnabled = prefs().enabled
        let controller = ConnectController(transport: { nil }, onCommand: { _ in .failed("failed") }, time: time, random: random)
        self.controller = controller
        wasPlaying = player.now.playing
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
        controller.onCommand = { [weak self] command in await self?.run(command) ?? .failed("failed") }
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
            if let before = account, next?.key != before.key {
                remote.release()
                await controller.switchAccount()
            }
            account = next
            supported = next?.supported == true
            await syncLocked()
        }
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
        wasPlaying = now.playing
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

    /// Remote control was turned on or off, or the device renamed.
    public func settingsChanged() {
        let on = prefs().enabled
        if on != lastEnabled {
            lastEnabled = on
            if !on { release() }
            sync()
        } else if controller.isOnline {
            publisher.connected()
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

    private var alive: Bool { inFront || player.now.playing }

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

    /// Whether headphones connecting leave the music here alone: another device plays, or this
    /// one steers another, even one that is paused.
    public func holdsHeadsetResume() -> Bool {
        routesControls || anotherDevicePlays()
    }

    func run(_ command: ConnectCommand) async -> ConnectResult {
        let action = command.action
        if case .pauseSystem(let reason, let by) = action { return await pauseSystem(reason, by: by, toId: command.fromDeviceId) }
        await filling?.value
        guard prefs().enabled else { return .failed("remote_off", "Remote control is off on this device.") }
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
            publisher.markRemoteStart()
            return p.jumpTo(index: index, trackId: trackId) ? await started() : .failed(Self.stale)
        case .playTracks(let trackIds, let startIndex, let positionMs, let shuffle, _):
            let ids = trackIds.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            guard !ids.isEmpty else { return .failed("not_found", "Those songs aren't on this server.") }
            publisher.markRemoteStart()
            let request = ServerPlay(ids: ids, start: min(max(startIndex, 0), ids.count - 1), positionMs: max(0, positionMs ?? 0), play: true,
                                     shuffle: shuffle)
            guard await playHere(request, saving: false) else { return .failed("not_found", "Those songs aren't on this server.") }
            return await started()
        case .playNext(let ids): return added(await p.addServerSongs(ids.filter { !$0.isEmpty }, next: true))
        case .addToQueue(let ids): return added(await p.addServerSongs(ids.filter { !$0.isEmpty }, next: false))
        case .moveQueueItem(let from, let to, let revision):
            if revision != publisher.currentQueueRevision { return .failed(Self.stale) }
            return p.moveUpcoming(from: from, to: to) ? .done : .failed("unsupported", "Only songs still to come can move.")
        case .removeQueueItem(let index, let trackId, let revision):
            if revision != publisher.currentQueueRevision { return .failed(Self.stale) }
            return p.remove(index: index, trackId: trackId) ? .done : .failed(Self.stale)
        case .clearUpcoming:
            p.clearUpcoming()
            return .done
        case .playRadio(let stationId, let stationUuid):
            publisher.markRemoteStart()
            guard await p.playStation(id: stationId, uuid: stationUuid) else {
                return .failed("station_not_found", "This station isn't saved on the server.")
            }
            return await started()
        case .unknown: return .failed("unsupported", "This device can't do that yet.")
        case .setVolume, .stepVolume, .cancelSleepTimer, .pauseSystem: return .done
        }
    }

    /// The server stops this device: quietly for an expired move, with one line otherwise. Music
    /// moved away to `toId` is then controlled from here, as the device that starts a move does,
    /// so play here acts where the music is instead of resuming the copy left behind.
    func pauseSystem(_ reason: String, by name: String?, toId: String? = nil) async -> ConnectResult {
        let by = (name ?? "").trimmingCharacters(in: .whitespaces)
        let sounding = player.now.playing
        switch reason {
        case Self.reasonExpired:
            player.pauseQuietly()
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

    private func pausedBy(_ by: String, _ because: PausedBecause) {
        let ownMove = because == .movedThere && time.monoMs() < movedFromHereUntil
        if !ownMove { say(ConnectWords.pausedBy(strings(), device: by.isEmpty ? otherDevice() : by, moved: because == .movedThere)) }
    }

    private func controlWhereItWent(_ toId: String?) {
        guard let toId, toId != view.selfDeviceId, view.device(toId) != nil, prefs().enabled, remote.target != toId else { return }
        control(toId)
    }

    private func applyVolume(_ action: ConnectAction) -> ConnectResult {
        guard volume.controllable else { return .failed("unsupported", "This device's volume is fixed.") }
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

    private func added(_ ok: Bool) -> ConnectResult { ok ? .done : .failed("not_found", "Those songs aren't on this server.") }

    private func starting(_ start: () -> Void) async -> ConnectResult {
        publisher.markRemoteStart()
        start()
        return await started()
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
        let p = player
        if let current = load.current, current.kind == ConnectTrackKind.radio {
            if load.play { publisher.markRemoteStart() }
            guard await p.playStation(id: current.stationId, uuid: current.stationUuid) else {
                return .failed("station_not_found", "This station isn't saved on the server.")
            }
            if !load.play { p.pause() }
            return load.play ? await started() : .done
        }
        let ids = load.queueTrackIds.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
        guard !ids.isEmpty else { return .failed("nothing_to_play") }
        if load.play { publisher.markRemoteStart() }
        var rows: [Int: ConnectQueueRow] = [:]
        for row in load.queueTracks { rows[row.index] = row }
        let request = ServerPlay(ids: ids, start: min(max(load.startIndex, 0), ids.count - 1), positionMs: max(0, load.positionMs), play: load.play,
                                 shuffle: load.shuffle, repeatMode: load.repeatMode, rows: rows, current: load.current)
        guard await playHere(request, saving: true) else { return .failed("not_found", "Those songs aren't on this server.") }
        let result = load.play ? await started() : .done
        carrySleep(load.sleepTimer)
        if load.skippedLocalCount > 0 {
            let from = (load.fromDeviceName ?? "").isEmpty ? otherDevice() : load.fromDeviceName ?? ""
            say(strings().plural("connect.songs_stayed", count: load.skippedLocalCount, ["device": from]))
        }
        return result
    }

    /// Plays a list here within the server's wait for the answer, however long the list: the
    /// chosen song plays alone first and the rest goes in around it after the answer, before
    /// the next command runs. A chosen song that cannot play falls back to the whole list at once.
    private func playHere(_ request: ServerPlay, saving: Bool) async -> Bool {
        let p = player
        if request.ids.count > 1, request.ids.indices.contains(request.start) {
            var first = ServerPlay(ids: [request.ids[request.start]], start: 0, positionMs: request.positionMs, play: request.play,
                                   repeatMode: request.repeatMode, current: request.current)
            if let row = request.rows[request.start] { first.rows = [0: row] }
            if await p.playServerSongs(first) {
                filling = Task { @MainActor in
                    await p.fillServerSongs(request)
                    if saving { p.saveQueueNow() }
                }
                return true
            }
        }
        guard await p.playServerSongs(request) else { return false }
        if saving { p.saveQueueNow() }
        return true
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
        switch change {
        case .lost(let name): say(strings().get("connect.went_offline", ["device": name.isEmpty ? otherDevice() : name]))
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
        let words = ConnectWords.commandFailed(strings(), failure.result.errorCode, device: failure.device.name.isEmpty ? otherDevice() : failure.device.name)
        guard let retry = failure.retry else { return say(words) }
        say(words, strings().get("connect.retry")) { Task { _ = await retry() } }
    }

    private func otherDevice() -> String { strings().get("connect.devices") }

    private func say(_ line: String, _ actionLabel: String? = nil, _ action: (@MainActor () -> Void)? = nil) {
        hooks.say(line, actionLabel, action)
    }

    public func control(_ deviceId: String) {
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
        let fromHere = from == v.selfDeviceId
        if fromHere { movedFromHereUntil = time.monoMs() + Self.ownMoveQuietMs }
        let clock = time
        Task { [weak self] in
            guard let self else { return }
            let slow = Task { [weak self] in
                do { try await clock.sleep(ms: Self.slowMoveMs) } catch { return }
                guard let self else { return }
                self.say(self.strings().get("connect.moving_to", ["device": to]))
            }
            let result = await self.controller.transfer(to: toId, from: from)
            slow.cancel()
            self.moving = nil
            guard result.ok else {
                let words = ConnectWords.moveFailed(self.strings(), result.errorCode, to: to, from: fromName)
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

    public func moveHere() {
        let me = controller.view.selfDeviceId
        guard !me.isEmpty else { return }
        moveTo(me)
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
