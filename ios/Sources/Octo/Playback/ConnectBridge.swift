// Octo Connect in the iPhone app: the shared engine (OctoKit ConnectState) over this phone's
// player, its media volume, its Remote control settings and the signed-in server. It follows the
// server in use and the app's front and back, keeps the car and Siri on this phone, holds the
// car's own Play while music plays on another device, and is the one place every on-screen
// control and the lock screen ask whether they act here or on the device being controlled.
import MediaPlayer
import OctoKit
import SwiftUI
import UIKit

@MainActor
@Observable
final class ConnectBridge {
    private(set) static var shared: ConnectBridge?

    let state: ConnectState
    /// A car is connected: everything plays and acts on this phone.
    private(set) var carOn = false
    /// Bumps whenever Connect starts local playback here, so the bottom bar shows the mini-player.
    private(set) var localTakeSerial = 0
    /// The full player covers the strip: a lost device is told in a line instead.
    @ObservationIgnored var stripCovered = false
    @ObservationIgnored let volume: PhoneVolume
    @ObservationIgnored private let phone: PhonePlayer
    @ObservationIgnored private let player: Player
    @ObservationIgnored private let session: Session
    @ObservationIgnored private var followedKey: String?
    @ObservationIgnored private var followedClient: ObjectIdentifier?
    @ObservationIgnored private var followedPlaces: Bool?
    @ObservationIgnored private var backgroundTask: UIBackgroundTaskIdentifier = .invalid
    @ObservationIgnored private var backgroundEnd: Task<Void, Never>?
    @ObservationIgnored private var startTask: UIBackgroundTaskIdentifier = .invalid
    /// When the car last connected, on the monotonic clock, for the Play it sends right after.
    @ObservationIgnored private var carConnectedAt: Int64?
    @ObservationIgnored private let time: SystemConnectTime

    init(player: Player, session: Session, router: Router) {
        self.player = player
        self.session = session
        let time = SystemConnectTime()
        self.time = time
        let volume = PhoneVolume(system: SystemVolume.shared)
        self.volume = volume
        let phone = PhonePlayer(player: player, session: session, time: time)
        self.phone = phone
        state = ConnectState(
            player: phone, volume: volume, prefs: { Self.prefs() },
            hooks: ConnectHooks(say: { line, action, perform in router.show(line, action: action, icon: .castConnected, perform: perform) },
                                defaultName: { UIDevice.current.name },
                                leaving: { ConnectBridge.shared?.coverLeave() },
                                stripShown: { !(ConnectBridge.shared?.stripCovered ?? true) },
                                takeSaved: { saved in
                                    await player.takeSavedQueue(saved)
                                    if player.wantsToPlay || player.isPlaying { ConnectBridge.shared?.noteLocalTake() }
                                },
                                log: { line in playbackLog.info("\(line, privacy: .public)") },
                                startBegan: { _ in ConnectBridge.shared?.coverStart() },
                                startEnded: { _ in ConnectBridge.shared?.endStartTask() }),
            appVersion: Session.appVersion, time: time)
        volume.onChange = { [weak self] in self?.state.volumeChanged() }
        phone.onChange = { [weak self] in self?.state.localChanged() }
        phone.onLocalStart = { [weak self] in self?.noteLocalTake() }
        player.serverQueue.offers = state.offers
        player.serverQueue.connectOnline = { [weak self] in self?.state.status == .online }
        player.data?.serverSwitch.onForget("connect") { [weak self] account in self?.forgetOffers(account) }
        Self.shared = self
        watchPlayer()
        watchServer()
        watchSettings()
        watchRemote()
        if CarScreen.connected { Self.carConnected(true) }
    }

    static func prefs() -> ConnectPrefs {
        let settings = AppSettings.shared
        return ConnectPrefs(enabled: settings.player.remoteControl, pauseWhenElsewhere: settings.player.remotePauseElsewhere,
                            deviceName: settings.connectDeviceName)
    }

    /// Whether controls act on another device now: never while a car is connected.
    var routing: Bool { !carOn && state.routesControls }

    /// The controlled device as the bar, the player and the lock screen show it.
    var shown: RemotePlayback? { routing ? state.remoteNow : nil }

    private func noteLocalTake() {
        localTakeSerial += 1
    }

    /// A car connected or went: connecting ends control, so the car plays on this phone, and
    /// Connect stays on while it is connected, so the car's list can offer the music elsewhere.
    static func carConnected(_ on: Bool) {
        guard let bridge = shared else { return }
        bridge.carOn = on
        bridge.carConnectedAt = on ? bridge.time.monoMs() : nil
        if on { bridge.state.stopControlling() }
        bridge.state.keepAlive(car: on)
        bridge.player.publishNowPlaying()
    }

    /// What a Play from the lock screen, a key or the car is: within 5 s of a car connecting it is
    /// the car's own start, which waits while music plays on another device and otherwise plays
    /// without taking the music from anywhere; any other Play is the person's.
    enum PlayStart {
        case hold, car, person
    }

    static func carPlayStart() -> PlayStart {
        guard let bridge = shared, bridge.carOn, let at = bridge.carConnectedAt else { return .person }
        let since = bridge.time.monoMs() - at
        guard since <= carConnectPlayHoldMs else { return .person }
        if carConnectPlayHolds(msSinceCarConnected: since, musicPlaysElsewhere: bridge.state.systemStartHolds()) { return .hold }
        bridge.state.systemStarted()
        return .car
    }

    /// Siri, Shortcuts and widgets play here: they end control.
    static func localStart() {
        shared?.state.stopControlling()
    }

    /// A play the person started here (a list, a song, a station, Play on a paused queue): a start
    /// for another device or the strip gives way, and a new list starts a new listening session.
    static func personPlayed(newList: Bool) {
        shared?.state.personPlayed(newList: newList)
    }

    /// A pause the person made here (on screen, the lock screen, Siri, the car): a Connect start
    /// still loading here ends quietly, as Cancel would.
    static func personPaused() {
        shared?.state.personPaused()
    }

    /// A start the system made (earbuds coming back): it never takes the music from another device.
    static func systemStarted() {
        shared?.state.systemStarted()
    }

    /// Whether an automatic start (earbuds, a car) should hold because music plays elsewhere.
    static func systemStartHolds() -> Bool {
        shared?.state.holdsHeadsetResume() ?? false
    }

    /// With nothing loaded here, a route chosen without the strip (Resume from Siri or a widget)
    /// takes a place that is not playing anywhere through take-here; `.none` to resume here.
    /// Siri waits on it at most 10 s: past that it is taken, the start going on and the strip
    /// carrying any later failure.
    static func systemResume() async -> SystemResume {
        await shared?.state.systemResume(waitingAtMost: OfferRules.systemWaitCapMs) ?? SystemResume.none
    }

    /// The strip's cache and dismissals of a server taken off the list go with it.
    private func forgetOffers(_ account: String) {
        let defaults = UserDefaults.standard
        let key = Self.offerUserKey(account)
        let username = defaults.string(forKey: key) ?? ""
        state.offers.forget(ConnectOfferFiles(folder: Self.offerFolder, server: account, username: username))
        defaults.removeObject(forKey: key)
    }

    private static var offerFolder: URL { URL.applicationSupportDirectory.appending(path: "connect", directoryHint: .isDirectory) }

    private static func offerUserKey(_ account: String) -> String { "connect_offer_user@\(account)" }

    /// Songs picked in the app while another device is controlled play there; songs only on this
    /// phone stay and are counted. False when nothing is controlled, so they play here.
    static func playThere(_ songs: [Song], start: Int, shuffled: Bool) -> Bool {
        guard let remote = PlayControls.remote, let bridge = shared else { return false }
        Task {
            let ids = await bridge.player.serverIds(for: songs)
            let kept = ids.compactMap { $0 }
            remote.playThere(kept, start: chosenStart(ids, min(max(start, 0), max(0, ids.count - 1))), shuffle: shuffled,
                             skippedHere: ids.count - kept.count)
        }
        return true
    }

    /// Play next and Add to queue while another device is controlled go to its queue.
    static func queueThere(_ songs: [Song], next: Bool) -> Bool {
        guard let remote = PlayControls.remote, let bridge = shared else { return false }
        Task {
            let ids = await bridge.player.serverIds(for: songs)
            remote.queueThere(ids.compactMap { $0 }, next: next)
        }
        return true
    }

    /// A station picked while another device is controlled plays there when the server has it.
    static func stationThere(_ radioId: String) -> Bool {
        guard let remote = PlayControls.remote, let bridge = shared else { return false }
        Task {
            let saved = await bridge.phone.savedStation(radioId)
            remote.playStationThere(id: saved.id, uuid: saved.id == nil ? nil : saved.uuid)
        }
        return true
    }

    /// The app came to the front, was covered for a moment, or went to the background. Only the
    /// background is away for Connect; the hidden volume slider works only in front.
    func scene(_ phase: ScenePhase) {
        let front = phase == .active
        volume.inFront = front
        switch phase {
        case .active: state.scene(.active)
        case .background: state.scene(.background)
        default: state.scene(.inactive)
        }
        state.volumeChanged()
        if front { endBackgroundTask() }
    }

    /// A sign-off is due while the app is away: a short background task covers it, so the other
    /// devices stop showing this phone at once, also when the music stops in the background.
    func coverLeave() {
        guard backgroundTask == .invalid else { return }
        backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "octo-connect-leave") { [weak self] in
            MainActor.assumeIsolated { self?.endBackgroundTask() }
        }
        backgroundEnd = Task { [weak self] in
            try? await Task.sleep(for: .seconds(5))
            self?.endBackgroundTask()
        }
    }

    /// A start here is under way (a move to this phone, or its own take-here): a background task
    /// keeps the app running while the music loads, ended when the start ends.
    func coverStart() {
        guard startTask == .invalid else { return }
        startTask = UIApplication.shared.beginBackgroundTask(withName: "octo-connect-start") { [weak self] in
            MainActor.assumeIsolated { self?.endStartTask() }
        }
    }

    func endStartTask() {
        guard startTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(startTask)
        startTask = .invalid
    }

    private func endBackgroundTask() {
        backgroundEnd?.cancel()
        backgroundEnd = nil
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }

    private func watchPlayer() {
        observe({ [player] in PlayerMark(player) }) { [weak self] in self?.phone.changed() }
        observe({ [player] in player.duration > 0 }) { [weak self] in self?.phone.changed() }
    }

    private func watchServer() {
        observe({ [session] in
            session.inUse.map { "\($0.account)|\($0.username)|\($0.extensions.joined(separator: ","))|\(ObjectIdentifier($0.client).hashValue)" }
        }) { [weak self] in
            self?.followServer()
        }
        followServer()
    }

    private static func accountKey(_ server: ServerInUse) -> String { "\(server.account)|\(server.username)" }

    /// The session's client while it is still this account's, else the one the account began with,
    /// so a sign-off after a switch goes to the server being left.
    private static func client(of session: Session, key: String, or first: SubsonicClient) -> SubsonicClient {
        guard let now = session.inUse, accountKey(now) == key else { return first }
        return now.client
    }

    private func followServer() {
        let server = session.inUse
        let key = server.map(Self.accountKey)
        let clientId = server.map { ObjectIdentifier($0.client) }
        let supported = server?.extensions.contains { $0 == connectExtension || $0.hasPrefix(connectExtension + ":") } ?? false
        let places = server.map { listsConnect($0.extensions, version: connectPlacesVersion) } ?? false
        if key == followedKey, server != nil, supported == state.supported, places == followedPlaces {
            if clientId != followedClient {
                followedClient = clientId
                state.signInChanged()
            }
            return
        }
        let account = server.map { inUse in
            let accountKey = Self.accountKey(inUse)
            let first = inUse.client
            UserDefaults.standard.set(inUse.username, forKey: Self.offerUserKey(inUse.account))
            return ConnectAccount(key: accountKey, supported: supported, hasPlaces: places,
                                  transport: ConnectClient(client: { [weak session] in
                                                               session.map { Self.client(of: $0, key: accountKey, or: first) } ?? first
                                                           },
                                                           deviceName: { AppSettings.shared.connectDeviceName },
                                                           trust: { ServerTrust.shared.answer($0) }),
                                  offerStore: ConnectOfferFiles(folder: Self.offerFolder, server: inUse.account, username: inUse.username))
        }
        followedKey = key
        followedClient = clientId
        followedPlaces = places
        phone.serverChanged()
        Task { await state.follow(account) }
    }

    private func watchSettings() {
        observe({ Self.prefs() }) { [weak self] in self?.state.settingsChanged() }
    }

    private func watchRemote() {
        observe({ [weak self] in self?.shown }) { [weak self] in self?.player.publishNowPlaying() }
        observe({ [weak self] in self?.state.offers.offer.kind ?? "none" }) { [weak self] in self?.logStrip() }
    }

    /// The first frame of each strip state, for reading real timings from the log.
    private func logStrip() {
        let offer = state.offers.offer
        guard offer != .none else { return }
        state.log("strip-shown \(offer.kind)", trackId: offer.place?.trackId, positionMs: offer.place?.positionMs ?? 0)
    }

    private func observe<T: Equatable & Sendable>(_ read: @escaping @MainActor () -> T, _ changed: @escaping @MainActor () -> Void) {
        let before = read()
        withObservationTracking { _ = read() } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if read() != before { changed() }
                self.observe(read, changed)
            }
        }
    }
}

/// What of the player Connect reports, read together so one change is one report.
private struct PlayerMark: Equatable {
    var playing: Bool
    var waiting: Bool
    var index: Int
    var items: [String]
    var played: [QueueSlot]
    var upNext: [QueueSlot]
    var shuffled: Bool
    var repeatMode: RepeatMode
    var sleep: SleepState
    var seeks: Int
    var speed: Float

    @MainActor
    init(_ player: Player) {
        playing = player.isPlaying
        waiting = player.isWaiting
        index = player.index
        items = player.items.map { $0.entryId ?? $0.trackId }
        played = player.playedSlots
        upNext = player.upNextSlots
        shuffled = player.shuffled
        repeatMode = player.repeatMode
        sleep = player.sleepState
        seeks = player.timeEvents
        speed = player.speed
    }
}

/// This phone's player as Connect sees it: what it plays in server song ids, and what another device may ask of it.
@MainActor
final class PhonePlayer: ConnectPlayer {
    private unowned let player: Player
    private unowned let session: Session
    private let time: ConnectTime
    /// Server ids of the queue's songs, by their library ids, for the queue they were read for.
    private var serverIds: [String: String] = [:]
    private var idsFor: [String] = []
    private var resolving: Task<Void, Never>?
    private var stations: [RadioStation]?
    var onChange: (() -> Void)?
    var onLocalStart: (() -> Void)?

    init(player: Player, session: Session, time: ConnectTime) {
        self.player = player
        self.session = session
        self.time = time
    }

    /// The player changed: the queue's server ids are read again first when the songs changed.
    func changed() {
        let ids = player.items.map(\.trackId)
        guard ids != idsFor else {
            onChange?()
            return
        }
        idsFor = ids
        resolving?.cancel()
        guard let server = session.inUse else {
            serverIds = [:]
            onChange?()
            return
        }
        let items = player.items
        resolving = Task { [weak self] in
            guard let self else { return }
            let found = await self.player.serverQueue.serverIdsOf(server.sourceId, items)
            guard !Task.isCancelled else { return }
            self.serverIds = found
            self.onChange?()
        }
    }

    func serverChanged() {
        idsFor = []
        stations = nil
        changed()
    }

    var now: LocalNow {
        var n = LocalNow(loaded: !player.items.isEmpty, playing: player.isPlaying, buffering: player.isWaiting,
                         positionMs: Int64(player.livePosition * 1_000), readAtMs: time.monoMs())
        n.speed = Double(player.speed)
        n.shuffle = player.shuffled
        n.repeatMode = ConnectRepeat.of(player.repeatMode)
        n.sleep = player.sleepState
        if let item = player.currentItem {
            if item.isRadioStation {
                n.radio = true
                n.current = station(item)
            } else {
                let playingMs = heardLengthMs
                n.current = nowPlaying(item, playingMs: playingMs)
                let order = slots
                n.queue = order.compactMap { slot in
                    player.items.indices.contains(slot.index)
                        ? row(player.items[slot.index], playingMs: slot.index == player.index ? playingMs : nil) : nil
                }
                n.index = player.playedSlots.count
            }
        }
        n.radioSeedId = player.radioSeed.flatMap { serverIds[$0.id] }
        return n
    }

    /// Read many times a second while a start waits for sound: the deck's own state and live
    /// position, never the queue.
    var sounding: ConnectSound {
        let item = player.currentItem
        let lengthMs = Int64((player.duration * 1_000).rounded())
        return ConnectSound(playing: player.isPlaying, waiting: player.isWaiting, positionMs: Int64(player.livePosition * 1_000),
                            radio: item?.isRadioStation == true, trackId: item.map { serverId($0) ?? $0.trackId }, lengthMs: max(0, lengthMs),
                            problem: player.currentFailure)
    }

    private var slots: [QueueSlot] { player.playedSlots + player.upNextSlots }

    private func serverId(_ item: QueueItem) -> String? { serverIds[item.trackId] }

    private func kind(_ item: QueueItem) -> String {
        guard serverId(item) != nil else { return ConnectTrackKind.local }
        return item.isFind ? ConnectTrackKind.outside : ConnectTrackKind.library
    }

    private func coverId(_ item: QueueItem) -> String? {
        bareCoverId(item.artwork)
    }

    private var heardLengthMs: Int64? {
        let ms = Int64((player.duration * 1_000).rounded())
        return ms > 0 ? ms : nil
    }

    private func lengthMs(_ item: QueueItem, playingMs: Int64?) -> Int64 {
        playingMs ?? Int64(player.lengths.lengthMs(item.trackId, listedMs: item.durationMs))
    }

    private func nowPlaying(_ item: QueueItem, playingMs: Int64?) -> ConnectNowPlaying {
        let k = kind(item)
        return ConnectNowPlaying(trackId: serverId(item) ?? item.trackId, title: item.title, artist: item.artist, album: item.album,
                                 coverArtId: coverId(item), durationMs: lengthMs(item, playingMs: playingMs), kind: k,
                                 playableRemotely: k != ConnectTrackKind.local)
    }

    private func row(_ item: QueueItem, playingMs: Int64?) -> LocalQueueItem {
        LocalQueueItem(serverId(item) ?? item.trackId, title: item.title, artist: item.artist, album: item.album, coverArtId: coverId(item),
                       durationMs: lengthMs(item, playingMs: playingMs), kind: kind(item))
    }

    private func station(_ item: QueueItem) -> ConnectNowPlaying {
        let stream = radioOf(item.trackId)
        let saved = stations?.first { liveStreamKey($0.streamUrl ?? "") == liveStreamKey(stream?.stream ?? "") }
        let uuid = radioDetailsOf(item.trackId).uuid
        let name = saved?.name ?? stream?.name ?? item.title
        if stations == nil { loadStations() }
        return ConnectNowPlaying(trackId: nil, title: item.title, artist: item.artist, coverArtId: saved?.coverArt, kind: ConnectTrackKind.radio,
                                 playableRemotely: saved != nil, stationId: saved?.id, stationUuid: uuid.isEmpty ? nil : uuid,
                                 stationName: name.isEmpty ? nil : name)
    }

    private func loadStations() {
        guard let client = session.client else { return }
        stations = []
        Task { [weak self] in
            let found = (try? await client.stations()) ?? []
            self?.stations = found
            self?.onChange?()
        }
    }

    func play() { player.resume(byPerson: false) }
    func pause() { player.pause(byPerson: false) }
    func pauseQuietly() { player.pauseQuietly() }
    func next() { player.step(forward: true, byPerson: false) }
    func previous() { player.step(forward: false, byPerson: false) }
    func seek(toMs: Int64) { player.seek(to: Double(toMs) / 1_000) }
    func setShuffle(_ on: Bool) { player.setShuffle(on) }
    func setRepeat(_ wire: String) { player.setRepeat(ConnectRepeat.mode(wire)) }

    private func reportedId(_ slot: QueueSlot) -> String? {
        guard player.items.indices.contains(slot.index) else { return nil }
        let item = player.items[slot.index]
        return serverId(item) ?? item.trackId
    }

    func jumpTo(index: Int, trackId: String?) -> Bool {
        let order = slots
        guard order.indices.contains(index) else { return false }
        if let trackId, reportedId(order[index]) != trackId { return false }
        player.jump(toKey: order[index].key, byPerson: false)
        return true
    }

    func moveUpcoming(from: Int, to: Int) -> Bool {
        let current = player.playedSlots.count
        let order = slots
        guard from > current, to > current, order.indices.contains(from), order.indices.contains(to) else { return false }
        let start = from - current - 1
        let end = to - current - 1
        player.move(from: IndexSet(integer: start), to: end > start ? end + 1 : end)
        return true
    }

    func remove(index: Int, trackId: String?) -> Bool {
        let order = slots
        guard order.indices.contains(index), index != player.playedSlots.count else { return false }
        if let trackId, reportedId(order[index]) != trackId { return false }
        return player.removeEntry(order[index].key) != nil
    }

    func clearUpcoming() { player.clearUpcoming() }

    private func songs(_ ids: [String], rows: [Int: ConnectQueueRow] = [:], start: Int = -1, current: ConnectNowPlaying? = nil) -> [Song] {
        ids.enumerated().map { place, id in
            let row = rows[place].flatMap { $0.trackId == id ? $0 : nil }
            let now = (place == start ? current : nil).flatMap { $0.trackId == id ? $0 : nil }
            let title = row.flatMap { $0.title.isEmpty ? nil : $0.title } ?? now?.title ?? ""
            let artist = row.flatMap { $0.artist.isEmpty ? nil : $0.artist } ?? now.flatMap { $0.artist.isEmpty ? nil : $0.artist }
            let album = row.flatMap { $0.album.isEmpty ? nil : $0.album } ?? now.flatMap { $0.album.isEmpty ? nil : $0.album }
            let durationMs = max(0, (row?.durationMs ?? 0) > 0 ? (row?.durationMs ?? 0) : (now?.durationMs ?? 0))
            let cover = bareCoverId(row?.coverArtId) ?? bareCoverId(now?.coverArtId)
            return Song(id: id, title: title, artist: artist, album: album,
                        duration: Int((durationMs + 500) / 1_000), coverArt: cover)
        }
    }

    func playServerSongs(_ request: ServerPlay, stillWanted: @escaping @MainActor () -> Bool) async -> Bool {
        let count = await player.playFromConnect(songs(request.ids, rows: request.rows, start: request.start, current: request.current),
                                                 start: request.start, startMs: Int(request.positionMs),
                                                 play: request.play, shuffle: request.shuffle,
                                                 repeatMode: request.repeatMode.map(ConnectRepeat.mode), stillWanted: stillWanted)
        if count > 0, request.play { onLocalStart?() }
        return count > 0
    }

    func fillServerSongs(_ request: ServerPlay, stillWanted: @escaping @MainActor () -> Bool) async {
        await player.fillFromConnect(songs(request.ids, rows: request.rows, start: request.start, current: request.current), around: request.start,
                                     shuffle: request.shuffle, stillWanted: stillWanted)
    }

    func stopStart() { player.stopConnectStart() }

    func addServerSongs(_ ids: [String], next: Bool) async -> Bool {
        guard !ids.isEmpty else { return false }
        let added = next ? await player.playNextNow(songs(ids)) : await player.appendNow(songs(ids))
        return added > 0
    }

    func playStation(id: String?, uuid: String?, stillWanted: @escaping @MainActor () -> Bool) async -> Bool {
        guard let id, let client = session.client else { return false }
        if stations?.contains(where: { $0.id == id }) != true { stations = (try? await client.stations()) ?? stations }
        guard let saved = stations?.first(where: { $0.id == id }), let stream = saved.streamUrl, !stream.isEmpty else { return false }
        let before = player.currentItem?.entryId
        defer {
            if player.currentItem?.entryId != before, player.wantsToPlay || player.isPlaying { onLocalStart?() }
        }
        return await player.playStationFromConnect(radioId(stream, saved.name, details: RadioDetails(coverArt: saved.coverArt ?? "")),
                                                   stillWanted: stillWanted)
    }

    /// The server's own station for a station radio id, by its stream.
    func savedStation(_ radioId: String) async -> (id: String?, uuid: String?) {
        let uuid = radioDetailsOf(radioId).uuid
        guard let stream = radioOf(radioId)?.stream, let client = session.client else { return (nil, uuid.isEmpty ? nil : uuid) }
        if stations?.isEmpty != false { stations = (try? await client.stations()) ?? stations }
        let saved = stations?.first { liveStreamKey($0.streamUrl ?? "") == liveStreamKey(stream) }
        return (saved?.id, uuid.isEmpty ? nil : uuid)
    }

    func saveQueueNow() { player.saveQueueToServerNow() }
    func cancelSleep() { player.cancelSleep() }
    func startSleep(forMs ms: Int) { player.startSleep(forMs: ms) }
    func sleepAtEndOfSong() { player.sleepAtEndOfSong() }
    func sleepAfterSongs(_ count: Int) { player.sleepAfterSongs(count) }
}

/// The phone's media volume through the app-root hidden system slider. The phone has no mute of
/// its own, so mute is the volume at zero, coming back where it was.
@MainActor
final class PhoneVolume: ConnectVolume {
    let system: SystemVolume
    var inFront = true
    var onChange: (() -> Void)?
    private var beforeMute: Double?

    init(system: SystemVolume) {
        self.system = system
        system.onChange = { [weak self] in self?.onChange?() }
    }

    var level: Double { Double(system.level) }
    var muted: Bool { system.level <= 0 }
    /// The hidden slider sets the volume only while the app is in front.
    var controllable: Bool { inFront && system.slider != nil }

    func set(_ level: Double) {
        beforeMute = nil
        system.set(Float(min(max(level, 0), 1)))
    }

    func setMuted(_ muted: Bool) {
        if muted {
            if level > 0 { beforeMute = level }
            system.set(0)
        } else if level <= 0 {
            system.set(Float(min(beforeMute ?? VolumeLevel.unmuteFloor, VolumeLevel.unmuteFloor)))
            beforeMute = nil
        }
    }
}

/// Every on-screen transport control and the lock screen go through here: while another device
/// is controlled they act there, else on this phone.
@MainActor
enum PlayControls {
    static var remote: ConnectState? {
        guard let bridge = ConnectBridge.shared, bridge.routing else { return nil }
        return bridge.state
    }

    static func toggle(_ player: Player) {
        if let remote { remote.togglePlay() } else { player.toggle() }
    }

    static func next(_ player: Player) {
        if let remote { remote.next() } else { player.next() }
    }

    static func previous(_ player: Player) {
        if let remote { remote.previous() } else { player.previous() }
    }

    static func seek(_ player: Player, seconds: TimeInterval) {
        if let remote { remote.seek(toMs: Int64(max(0, seconds) * 1_000)) } else { player.seek(to: seconds) }
    }

    static func toggleShuffle(_ player: Player) {
        if let remote { remote.setShuffle(!(remote.remoteNow?.device.shuffle ?? false)) } else { player.toggleShuffle() }
    }

    static func cycleRepeat(_ player: Player) {
        if let remote { remote.cycleRepeat() } else { player.cycleRepeat() }
    }
}
