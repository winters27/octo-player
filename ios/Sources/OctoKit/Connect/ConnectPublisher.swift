// What this device tells the server about its own playback: a report when play starts or stops
// (saying when a person pressed play here, or that a start here claims the music), a short wait
// to gather other changes, a jump in position at once, a heartbeat while playing and a slower one
// while paused, when the person started the list, music played while not connected, and the
// queue only when it changed. After a drop it also settles which device plays, so two never keep
// playing.
import Foundation

/// One song in this device's queue, as a report describes it.
public struct LocalQueueItem: Sendable, Equatable {
    public var id: String
    public var title = ""
    public var artist = ""
    public var album = ""
    public var coverArtId: String?
    public var durationMs: Int64 = 0
    public var kind = ConnectTrackKind.library

    public init(_ id: String, title: String = "", artist: String = "", album: String = "", coverArtId: String? = nil,
                durationMs: Int64 = 0, kind: String = ConnectTrackKind.library) {
        self.id = id
        self.title = title
        self.artist = artist
        self.album = album
        self.coverArtId = coverArtId
        self.durationMs = durationMs
        self.kind = kind
    }

    public var local: Bool { kind == ConnectTrackKind.local }
}

/// This device's playback, as the app's player has it now.
public struct LocalPlayback: Sendable, Equatable {
    public var playing = false
    public var buffering = false
    public var positionMs: Int64 = 0
    public var playbackRate: Double = 1
    public var volume: Double?
    public var muted = false
    public var shuffle = false
    public var repeatMode = ConnectRepeat.off
    public var sleepTimer: ConnectSleepTimer?
    public var current: ConnectNowPlaying?
    public var queue: [LocalQueueItem] = []
    public var index = -1
    public var radioSeedId: String?
    public var radio = false

    public init(playing: Bool = false, queue: [LocalQueueItem] = [], index: Int = -1) {
        self.playing = playing
        self.queue = queue
        self.index = index
    }
}

public struct DeviceAbout: Sendable, Equatable {
    public var name: String
    public var platform: String
    public var appVersion: String

    public init(name: String, platform: String, appVersion: String) {
        self.name = name
        self.platform = platform
        self.appVersion = appVersion
    }
}

@MainActor
public final class ConnectPublisher {
    public static let debounceMs: Int64 = 250
    /// The heartbeat while playing on a phone, slower than a computer's so a song from storage
    /// does not keep the radio awake.
    public static let heartbeatPhoneMs: Int64 = 20_000
    public static let pausedHeartbeatMs: Int64 = 60_000
    public static let seekJumpMs: Int64 = 2_500
    public static let remoteStartWindowMs: Int64 = 8_000
    /// The longest a move's start here stays another device's start: it is cleared when the start ends.
    public static let remoteStartCapMs: Int64 = 32_000

    private let controller: ConnectController
    private let heartbeatMs: Int64
    private let snapshot: @MainActor () -> LocalPlayback
    private let about: @MainActor () -> DeviceAbout
    private let capabilities: @MainActor () -> ConnectCapabilities
    private let enabled: @MainActor () -> Bool
    private let pauseWhenElsewhere: @MainActor () -> Bool
    private let onPausedElsewhere: @MainActor (String) -> Void
    private var lastPlaying: Bool
    private var lastKey = ""
    private var queueSig = ""
    private var queueIdsSig = ""
    private var queueRevision: Int64 = 0
    private var carryQueue = true
    private var remoteStart = false
    private var remoteStartJob: Task<Void, Never>?
    private var pendingExplicit = false
    private var claim = false
    private var listSerial: Int64?
    private var playedOffline = false
    private var playedOfflineAtWall: Int64 = 0
    private var serverOffsetMs: Int64 = 0
    private var selfActiveRevision: Int64 = 0
    private var debounce: Task<Void, Never>?
    private var heartbeat: Task<Void, Never>?
    private var heartbeatPlaying: Bool?
    private var lastPositionMs: Int64 = 0
    private var lastPositionAt: Int64 = 0

    public init(controller: ConnectController, snapshot: @escaping @MainActor () -> LocalPlayback, about: @escaping @MainActor () -> DeviceAbout,
                capabilities: @escaping @MainActor () -> ConnectCapabilities, enabled: @escaping @MainActor () -> Bool,
                pauseWhenElsewhere: @escaping @MainActor () -> Bool, onPausedElsewhere: @escaping @MainActor (String) -> Void,
                heartbeatMs: Int64 = ConnectPublisher.heartbeatPhoneMs) {
        self.controller = controller
        self.snapshot = snapshot
        self.about = about
        self.capabilities = capabilities
        self.enabled = enabled
        self.pauseWhenElsewhere = pauseWhenElsewhere
        self.onPausedElsewhere = onPausedElsewhere
        self.heartbeatMs = heartbeatMs
        lastPlaying = snapshot().playing
        controller.addViewListener { [weak self] view in self?.viewed(view) }
        controller.addUnknownTransferListener { [weak self] in self?.claimPlayback() }
    }

    private var time: ConnectTime { controller.time }

    /// A start here that is not a press of play: a command from another device, or a start the
    /// system made (a car connecting, earbuds coming back). It never takes the music from another device.
    /// It holds for `windowMs` at most.
    public func markRemoteStart(windowMs: Int64 = ConnectPublisher.remoteStartWindowMs) {
        remoteStart = true
        remoteStartJob?.cancel()
        let clock = time
        remoteStartJob = Task { [weak self] in
            do { try await clock.sleep(ms: windowMs) } catch { return }
            self?.remoteStart = false
        }
    }

    /// A start another device asked for ended without sound: a later start here is the person's again.
    public func clearRemoteStart() {
        remoteStart = false
        remoteStartJob?.cancel()
        remoteStartJob = nil
    }

    /// A start here takes the music for this device (a take-here planned here, or a move whose
    /// answer the server no longer knew): reports say so until one saying playing is accepted.
    public func claimPlayback() {
        guard pauseWhenElsewhere() else {
            claim = false
            return
        }
        claim = true
        let snap = snapshot()
        if snap.playing { send(snap, explicit: false) }
    }

    /// The person started a new list here (an album, a playlist, a station, a queue replaced by hand).
    public func listStarted() {
        listSerial = max(time.wallMs(), (listSerial ?? 0) + 1)
    }

    public func changed() { changed(snapshot()) }

    public func changed(_ snap: LocalPlayback) {
        notePlayedOffline(snap)
        if snap.playing != lastPlaying {
            let explicit = snap.playing && !remoteStart && pauseWhenElsewhere()
            lastPlaying = snap.playing
            if snap.playing {
                remoteStart = false
                remoteStartJob?.cancel()
            }
            pendingExplicit = explicit ? !controller.isOnline : snap.playing && pendingExplicit
            lastKey = key(snap)
            send(snap, explicit: explicit)
            syncHeartbeat(snap.playing)
            return
        }
        let next = key(snap)
        if next == lastKey { return }
        lastKey = next
        debounce?.cancel()
        let clock = time
        debounce = Task { [weak self] in
            do { try await clock.sleep(ms: Self.debounceMs) } catch { return }
            guard let self else { return }
            self.send(self.snapshot(), explicit: false)
        }
    }

    /// Called with each progress tick: a jump in position (a seek, a skip back) goes out at once.
    public func ticked() { ticked(snapshot()) }

    public func ticked(_ snap: LocalPlayback) {
        notePlayedOffline(snap)
        guard controller.isOnline, enabled() else { return }
        let rate = snap.playbackRate.isFinite && snap.playbackRate > 0 ? snap.playbackRate : 1
        let expected = lastPositionMs + (snap.playing ? Int64(Double(time.wallMs() - lastPositionAt) * rate) : 0)
        if abs(snap.positionMs - expected) > Self.seekJumpMs { send(snap, explicit: false) }
    }

    /// The stream is online again: report everything, the queue too, a press of play made offline,
    /// and music played while not connected with when it last played.
    public func connected() {
        carryQueue = true
        lastKey = ""
        let snap = snapshot()
        let explicit = pendingExplicit && snap.playing && pauseWhenElsewhere()
        pendingExplicit = false
        send(snap, explicit: explicit)
        syncHeartbeat(snap.playing)
    }

    /// Whether this device played while not connected, and when it last did, in its own clock.
    private func notePlayedOffline(_ snap: LocalPlayback) {
        if controller.isOnline || !enabled() { return }
        if !snap.playing && !lastPlaying { return }
        playedOffline = true
        playedOfflineAtWall = time.wallMs()
    }

    private func viewed(_ view: ConnectView) {
        if view.serverNowMs > 0 { serverOffsetMs = view.serverNowMs - time.wallMs() }
        if view.selfDeviceId.isEmpty { return }
        if view.activeDeviceId == view.selfDeviceId {
            selfActiveRevision = max(selfActiveRevision, view.activeRevision)
            return
        }
        if !pauseWhenElsewhere() {
            if view.activeDeviceId != nil { selfActiveRevision = max(selfActiveRevision, view.activeRevision) }
            return
        }
        guard view.full, selfActiveRevision != 0, view.activeDeviceId != nil, !pendingExplicit else { return }
        guard view.activeRevision > selfActiveRevision else { return }
        selfActiveRevision = view.activeRevision
        guard snapshot().playing, pauseWhenElsewhere() else { return }
        onPausedElsewhere(view.active?.name ?? "")
    }

    private func send(_ snap: LocalPlayback, explicit: Bool) {
        debounce?.cancel()
        debounce = nil
        guard enabled(), controller.isOnline else { return }
        lastPositionMs = snap.positionMs
        lastPositionAt = time.wallMs()
        let allowTakeover = pauseWhenElsewhere()
        if !allowTakeover { claim = false }
        let claimed = claim && allowTakeover
        let offline = playedOffline
        let offlineWall = playedOfflineAtWall
        var report = report(snap, explicit: (explicit && allowTakeover) || claimed)
        if offline {
            report.playedOffline = true
            report.playedOfflineAtServerMs = offlineWall + serverOffsetMs
        }
        let carried = report.queueTrackIds != nil
        let playing = report.playing
        let controller = controller
        Task { [weak self] in
            let reply = await controller.publish(report)
            guard let self else { return }
            let accepted = reply?.ok == true
            if !accepted, carried { self.carryQueue = true }
            if accepted, claimed, playing { self.claim = false }
            if accepted, offline, self.playedOfflineAtWall == offlineWall { self.playedOffline = false }
        }
    }

    private func syncHeartbeat(_ playing: Bool) {
        if heartbeat != nil, heartbeatPlaying == playing { return }
        heartbeat?.cancel()
        heartbeatPlaying = playing
        let every = playing ? heartbeatMs : Self.pausedHeartbeatMs
        let clock = time
        heartbeat = Task { [weak self] in
            while !Task.isCancelled {
                do { try await clock.sleep(ms: every) } catch { return }
                guard let self else { return }
                self.send(self.snapshot(), explicit: false)
            }
        }
    }

    public func stop() {
        debounce?.cancel()
        heartbeat?.cancel()
        heartbeat = nil
        heartbeatPlaying = nil
        remoteStartJob?.cancel()
    }

    public func report(_ snap: LocalPlayback, explicit: Bool) -> ConnectReport {
        let queue = snap.radio ? [] : snap.queue
        let index = snap.radio ? -1 : snap.index
        let window = QueueWindow.of(queue.map(\.id), index: index)
        let idsSig = "\(window.offset)\n\(window.ids.joined(separator: "\n"))\n\(window.count)"
        let sig = "\(idsSig)\n\(window.rowsFirst)"
        let me = about()
        var report = ConnectReport()
        report.name = me.name
        report.platform = me.platform
        report.appVersion = me.appVersion
        report.playing = snap.playing
        report.buffering = snap.buffering
        report.positionMs = max(0, snap.positionMs)
        report.playbackRate = snap.playbackRate
        report.volume = snap.volume
        report.muted = snap.muted
        report.shuffle = snap.shuffle
        report.repeatMode = snap.repeatMode
        report.sleepTimer = snap.sleepTimer
        report.current = snap.current
        report.queueIndex = index >= 0 ? index : nil
        report.radioSeedId = snap.radioSeedId
        report.capabilities = capabilities()
        report.explicitPlay = explicit
        report.heartbeatMs = Int(snap.playing ? heartbeatMs : Self.pausedHeartbeatMs)
        report.listSerial = listSerial
        if sig != queueSig || carryQueue {
            if idsSig != queueIdsSig { queueRevision = max(queueRevision + 1, time.wallMs()) }
            queueSig = sig
            queueIdsSig = idsSig
            carryQueue = false
            report.queueCount = window.count
            report.queueRevision = queueRevision
            report.queueWindowOffset = window.offset
            report.queueTrackIds = window.ids
            report.localTrackOffsets = window.ids.indices.filter { queue[window.offset + $0].local }
            report.queueTracks = (window.rowsFirst..<window.rowsFirst + window.rowsCount).map { Self.row(queue[$0], $0) }
        }
        return report
    }

    /// The revision of the queue as last reported, which commands that edit it must name.
    public var currentQueueRevision: Int64 { queueRevision }

    private func key(_ snap: LocalPlayback) -> String {
        [
            snap.current?.trackId ?? snap.current?.stationName ?? "",
            String((snap.current?.durationMs ?? 0) > 0),
            String(snap.index),
            String(snap.buffering),
            String(snap.shuffle),
            snap.repeatMode,
            snap.volume.map { String($0) } ?? "nil",
            String(snap.muted),
            snap.sleepTimer?.kind ?? "nil",
            snap.queue.map(\.id).joined(separator: ","),
            String(describing: capabilities()),
        ].joined(separator: "|")
    }

    private static func row(_ item: LocalQueueItem, _ index: Int) -> ConnectQueueRow {
        ConnectQueueRow(index, item.id, title: item.title, artist: item.artist, album: item.album, coverArtId: item.coverArtId,
                        durationMs: item.durationMs, kind: item.kind, playableRemotely: !item.local)
    }
}
