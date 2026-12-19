// Steering another of the person's devices from this one: what it plays shown here with its
// progress on this clock, every control sent there with the change shown at once and undone if
// it fails, seeks and volume batched to one command per 80 ms, control kept through this
// device's own reconnect, handed back after a long pause or a long time away, and given up (with
// the place it stopped at, when the server kept one) when the device goes away while this one is
// online.
import Foundation
import Observation

/// The controlled device as this one shows it.
public struct RemotePlayback: Sendable, Equatable {
    public var device: ConnectDevice
    public var positionMs: Int64
    public var reconnecting: Bool
    public var rows: [ConnectQueueRow]
    public var rowIndex: Int
    public var queueTotal: Int
}

/// The controlled device's place in its song as the remote player shows it: with a known length
/// the bar seeks and shows the total; with an unknown one it shows only the time played, shows no
/// total and a scrub sends nothing, so the song there never starts over.
public struct RemoteProgress: Sendable, Equatable {
    public var lengthMs: Int64
    public var positionMs: Int64

    public init(lengthMs: Int64?, positionMs: Int64) {
        self.lengthMs = max(0, lengthMs ?? 0)
        self.positionMs = max(0, positionMs)
    }

    public var seekable: Bool { lengthMs > 0 }

    public var totalMs: Int64? { seekable ? lengthMs : nil }

    public var fraction: Double { seekable ? min(Double(positionMs) / Double(lengthMs), 1) : 0 }

    /// Where a scrub to `fraction` of the bar lands, or nil when the length is unknown.
    public func seekTarget(_ fraction: Double) -> Int64? {
        guard seekable else { return nil }
        return Int64((min(max(fraction, 0), 1) * Double(lengthMs)).rounded())
    }

    /// The time shown as played: where a scrub in progress would land, else where the song is.
    public func elapsedMs(scrubbing fraction: Double?) -> Int64 {
        fraction.flatMap(seekTarget) ?? positionMs
    }
}

/// A command to the controlled device that did not go through, and a way to send it again as meant.
public struct RemoteFailure {
    public var device: ConnectDevice
    public var action: ConnectAction
    public var result: ConnectResult
    public var retry: (@MainActor () async -> ConnectResult)?
}

/// The controlled device went away. `trackId`, `title` and `positionMs` are the place the server
/// kept for its install `base` (the place Play here starts from); nil when it kept none.
public struct RemoteLost: Sendable, Equatable {
    public var base: String?
    public var deviceId: String
    public var name: String
    public var trackId: String?
    public var title: String?
    public var positionMs: Int64?

    public init(base: String?, deviceId: String, name: String, trackId: String? = nil, title: String? = nil, positionMs: Int64? = nil) {
        self.base = base
        self.deviceId = deviceId
        self.name = name
        self.trackId = trackId
        self.title = title
        self.positionMs = positionMs
    }

    public var canPlayHere: Bool { base != nil && trackId != nil }
}

public enum RemoteChange: Sendable, Equatable {
    case updated
    case reconnecting
    case lost(RemoteLost)
    case handedBack(String, String)
}

@MainActor
@Observable
public final class ConnectRemote {
    public static let batchMs: Int64 = 80
    public static let unmuteFloor = 0.15
    public static let idleUnlatchMs: Int64 = 10 * 60 * 1_000
    public static let awayUnlatchMs: Int64 = 5 * 60 * 1_000
    public static let unlatchCheckMs: Int64 = 30_000
    /// How long the controlled device may be missing, counted while this one is online, before it is lost.
    public static let lostAfterMs: Int64 = 5_000

    public private(set) var target: String?

    @ObservationIgnored private let controller: ConnectController
    @ObservationIgnored private let onChange: @MainActor (RemoteChange) -> Void
    @ObservationIgnored private let onFailed: @MainActor (RemoteFailure) -> Void
    @ObservationIgnored private var optimistic: Optimistic?
    @ObservationIgnored private var seekHold: SeekHold?
    @ObservationIgnored private var held: Held?
    @ObservationIgnored private var seekJob: Task<Void, Never>?
    @ObservationIgnored private var seekNext: Int64 = 0
    @ObservationIgnored private var volumeJob: Task<Void, Never>?
    @ObservationIgnored private var volumeNext = 0.0
    @ObservationIgnored private var unlatchJob: Task<Void, Never>?
    @ObservationIgnored private var pausedSince: Int64 = 0
    @ObservationIgnored private var awaySince: Int64 = 0
    @ObservationIgnored private var absentSince: Int64 = 0
    @ObservationIgnored private var absentJob: Task<Void, Never>?

    private struct Optimistic {
        var revision: Int64
        var playing: Bool?
        var volume: Double?
        var muted: Bool?
        var shuffle: Bool?
        var repeatMode: String?
    }

    private struct Held {
        var device: ConnectDevice
        var anchor: ConnectAnchor?
    }

    public init(controller: ConnectController, onChange: @escaping @MainActor (RemoteChange) -> Void = { _ in },
                onFailed: @escaping @MainActor (RemoteFailure) -> Void = { _ in }) {
        self.controller = controller
        self.onChange = onChange
        self.onFailed = onFailed
        controller.addViewListener { [weak self] _ in self?.viewChanged() }
    }

    private var time: ConnectTime { controller.time }

    public func control(_ deviceId: String?) {
        target = deviceId
        optimistic = nil
        seekHold = nil
        held = nil
        pausedSince = 0
        stopAbsence()
        syncUnlatch()
        onChange(.updated)
    }

    public func release() { control(nil) }

    /// Whether this device is away (app in the background, screen off), for the hand-back timer.
    /// Back from a long time away, the hand-back is checked first, as the timer never ran while away.
    public func setAway(_ away: Bool) {
        if away {
            if awaySince == 0 { awaySince = time.monoMs() }
            return
        }
        if awaySince != 0 { checkUnlatch() }
        awaySince = 0
    }

    /// Reconnecting includes this device's own sign-off while away: control waits for its return.
    private var reconnecting: Bool { controller.status != .online || controller.stopReason == .left }

    /// The controlled device: as last heard, or held still while this device reconnects.
    public func device() -> ConnectDevice? {
        guard let id = target else { return nil }
        let view = controller.view
        if let found = view.device(id) {
            held = Held(device: found, anchor: view.anchors[id])
            return found
        }
        guard reconnecting || absentSince != 0, let last = held else { return nil }
        if last.device.online {
            let now = time.monoMs()
            var frozen = last.device
            frozen.online = false
            held = Held(device: frozen, anchor: ConnectAnchor(ConnectClock.position(last.device, last.anchor, monoMs: now), now))
        }
        return held?.device
    }

    public func snapshot() -> RemotePlayback? {
        guard var shown = device() else { return nil }
        let now = time.monoMs()
        if let o = optimistic {
            shown.playing = o.playing ?? shown.playing
            shown.volume = o.volume ?? shown.volume
            shown.muted = o.muted ?? shown.muted
            shown.shuffle = o.shuffle ?? shown.shuffle
            shown.repeatMode = o.repeatMode ?? shown.repeatMode
        }
        let hold = seekHold.flatMap { $0.settled(shown, monoMs: now) ? nil : $0 }
        if hold == nil { seekHold = nil }
        let anchor = controller.view.anchors[shown.deviceId] ?? (held?.device.deviceId == shown.deviceId ? held?.anchor : nil)
        let position = hold?.position(shown, monoMs: now) ?? ConnectClock.position(shown, anchor, monoMs: now)
        let rows = (shown.queueTracks ?? []).sorted { $0.index < $1.index }
        return RemotePlayback(device: shown, positionMs: position, reconnecting: reconnecting || !shown.online, rows: rows,
                              rowIndex: rows.firstIndex { $0.index == shown.queueIndex } ?? -1,
                              queueTotal: shown.queueCount > 0 ? shown.queueCount : rows.count)
    }

    private func viewChanged() {
        guard let id = target else { return }
        let view = controller.view
        let found = view.device(id)
        if reconnecting {
            stopAbsence()
            if found == nil {
                if controller.stopReason == .none || controller.stopReason == .left { onChange(.reconnecting) } else { release() }
                return
            }
        } else {
            let base = found?.baseDeviceId ?? held?.device.baseDeviceId
            if let base, let row = view.places?.first(where: { $0.baseDeviceId == base }), !row.live {
                lose(id, base: base, row: row)
                return
            }
            if found == nil {
                startAbsence(id)
                onChange(.updated)
                return
            }
            stopAbsence()
        }
        if let o = optimistic, found?.revision != o.revision { optimistic = nil }
        onChange(.updated)
    }

    private func startAbsence(_ id: String) {
        if absentSince != 0 { return }
        absentSince = time.monoMs()
        let clock = time
        absentJob = Task { [weak self] in
            do { try await clock.sleep(ms: Self.lostAfterMs) } catch { return }
            guard let self else { return }
            self.absentJob = nil
            let view = self.controller.view
            guard self.target == id, !self.reconnecting, view.device(id) == nil else { return }
            let base = self.held?.device.baseDeviceId
            self.lose(id, base: base, row: base.flatMap { b in view.places?.first { $0.baseDeviceId == b } })
        }
    }

    private func stopAbsence() {
        absentSince = 0
        absentJob?.cancel()
        absentJob = nil
    }

    private func lose(_ id: String, base: String?, row: ConnectPlace?) {
        let heldName = held?.device.name ?? ""
        let name = heldName.trimmingCharacters(in: .whitespaces).isEmpty ? row?.name ?? "" : heldName
        let place = row.flatMap { $0.live ? nil : $0 }
        target = nil
        optimistic = nil
        seekHold = nil
        held = nil
        stopAbsence()
        syncUnlatch()
        onChange(.lost(RemoteLost(base: base, deviceId: id, name: name, trackId: place?.trackId, title: place?.current?.title,
                                  positionMs: place?.positionMs)))
    }

    @discardableResult
    private func send(_ action: ConnectAction, commandId: String = "", guess: (@MainActor (inout Optimistic) -> Void)? = nil) async -> ConnectResult {
        guard let d = device() else { return .failed("target_offline") }
        if reconnecting {
            let result = ConnectResult.failed("not_connected")
            onFailed(RemoteFailure(device: d, action: action, result: result, retry: nil))
            return result
        }
        if let guess {
            var next = optimistic.flatMap { $0.revision == d.revision ? $0 : nil } ?? Optimistic(revision: d.revision)
            guess(&next)
            optimistic = next
            onChange(.updated)
        }
        let result = await controller.command(d.deviceId, action, commandId: commandId)
        if !result.ok {
            var meant = action
            if action == .togglePlay, let playing = optimistic?.playing { meant = playing ? .play : .pause }
            optimistic = nil
            seekHold = nil
            onChange(.updated)
            let sameId = meant == action ? result.commandId : ""
            onFailed(RemoteFailure(device: d, action: action, result: result) { [weak self] in
                await self?.send(meant, commandId: sameId, guess: guess) ?? .failed("target_offline")
            })
        }
        return result
    }

    @discardableResult public func play() async -> ConnectResult { await send(.play) { $0.playing = true } }

    @discardableResult public func pause() async -> ConnectResult { await send(.pause) { $0.playing = false } }

    @discardableResult
    public func togglePlay() async -> ConnectResult {
        guard let playing = snapshot()?.device.playing else { return .failed("target_offline") }
        return await send(.togglePlay) { $0.playing = !playing }
    }

    @discardableResult public func next() async -> ConnectResult { await send(.next) }

    @discardableResult public func previous() async -> ConnectResult { await send(.previous) }

    @discardableResult public func stop() async -> ConnectResult { await send(.stop) { $0.playing = false } }

    @discardableResult
    public func setShuffle(_ enabled: Bool) async -> ConnectResult { await send(.setShuffle(enabled)) { $0.shuffle = enabled } }

    @discardableResult
    public func cycleRepeat() async -> ConnectResult {
        guard let now = snapshot()?.device.repeatMode else { return .failed("target_offline") }
        let next = switch now {
        case ConnectRepeat.off: ConnectRepeat.all
        case ConnectRepeat.all: ConnectRepeat.one
        default: ConnectRepeat.off
        }
        return await send(.setRepeat(next)) { $0.repeatMode = next }
    }

    @discardableResult
    public func setRepeat(_ wire: String) async -> ConnectResult { await send(.setRepeat(wire)) { $0.repeatMode = wire } }

    /// Shows the new place at once and sends at most one seek per 80 ms, the last one always.
    public func seek(_ positionMs: Int64) {
        guard let d = device() else { return }
        let wanted = max(0, positionMs)
        seekHold = SeekHold(positionMs: wanted, atMonoMs: time.monoMs(), revision: d.revision)
        onChange(.updated)
        seekNext = wanted
        if seekJob != nil { return }
        Task { [weak self] in await self?.send(.seek(positionMs: wanted)) }
        let clock = time
        seekJob = Task { [weak self] in
            do { try await clock.sleep(ms: Self.batchMs) } catch { return }
            guard let self else { return }
            self.seekJob = nil
            if self.seekNext != wanted { await self.send(.seek(positionMs: self.seekNext)) }
        }
    }

    /// Shows the new volume at once and sends at most one change per 80 ms, the last one always.
    public func setVolume(_ volume: Double) {
        let value = min(max(volume, 0), 1)
        guard let d = device() else { return }
        var next = optimistic.flatMap { $0.revision == d.revision ? $0 : nil } ?? Optimistic(revision: d.revision)
        next.volume = value
        next.muted = value <= 0
        optimistic = next
        onChange(.updated)
        volumeNext = value
        if volumeJob != nil { return }
        let clock = time
        volumeJob = Task { [weak self] in
            do { try await clock.sleep(ms: Self.batchMs) } catch { return }
            guard let self else { return }
            self.volumeJob = nil
            let level = self.volumeNext
            await self.send(.setVolume(volume: level, muted: level <= 0))
        }
    }

    @discardableResult
    public func toggleMute() async -> ConnectResult {
        guard let d = snapshot()?.device else { return .failed("target_offline") }
        let unmuteTo = (d.volume ?? 0) > 0 ? (d.volume ?? 0) : Self.unmuteFloor
        if d.muted {
            return await send(.setVolume(volume: unmuteTo, muted: false)) {
                $0.muted = false
                $0.volume = unmuteTo
            }
        }
        return await send(.setVolume(volume: d.volume ?? 0, muted: true)) { $0.muted = true }
    }

    private func row(_ rowIndex: Int) -> ConnectQueueRow? {
        guard let rows = snapshot()?.rows, rows.indices.contains(rowIndex) else { return nil }
        return rows[rowIndex]
    }

    @discardableResult
    public func jumpTo(row rowIndex: Int) async -> ConnectResult {
        guard let row = row(rowIndex) else { return .failed("stale_revision") }
        return await send(.jumpTo(index: row.index, trackId: row.trackId))
    }

    @discardableResult
    public func moveRow(from: Int, to: Int) async -> ConnectResult {
        guard let d = device() else { return .failed("target_offline") }
        guard let a = row(from), let b = row(to) else { return .failed("stale_revision") }
        return await send(.moveQueueItem(fromIndex: a.index, toIndex: b.index, expectedQueueRevision: d.queueRevision))
    }

    @discardableResult
    public func removeRow(_ rowIndex: Int) async -> ConnectResult {
        guard let d = device() else { return .failed("target_offline") }
        guard let row = row(rowIndex) else { return .failed("stale_revision") }
        return await send(.removeQueueItem(index: row.index, trackId: row.trackId, expectedQueueRevision: d.queueRevision))
    }

    @discardableResult public func clearUpcoming() async -> ConnectResult { await send(.clearUpcoming) }

    /// The songs after the one playing there, as ids, to put back after a clear.
    public func upcomingIds() -> [String] {
        guard let d = device(), let ids = d.queueTrackIds else { return [] }
        let at = (d.queueIndex ?? -1) - d.queueWindowOffset
        return Array(ids.dropFirst(max(at + 1, 0)))
    }

    /// Plays `ids` there from `start`: at most 400 around the start, so the tapped song is the one that plays.
    @discardableResult
    public func playTracks(_ ids: [String], start: Int, shuffle: Bool? = nil, radioSeedId: String? = nil) async -> ConnectResult {
        let (slice, at) = QueueWindow.around(ids.filter { !$0.isEmpty }, start: start)
        guard !slice.isEmpty else { return .failed("not_found") }
        return await send(.playTracks(trackIds: slice, startIndex: at, positionMs: nil, shuffle: shuffle, radioSeedId: radioSeedId))
    }

    @discardableResult
    public func playNext(_ ids: [String]) async -> ConnectResult { await send(.playNext(Array(ids.prefix(QueueWindow.idsMax)))) }

    @discardableResult
    public func addToQueue(_ ids: [String]) async -> ConnectResult { await send(.addToQueue(Array(ids.prefix(QueueWindow.idsMax)))) }

    @discardableResult
    public func playRadio(stationId: String?, stationUuid: String?) async -> ConnectResult {
        let id = stationId.flatMap { !$0.trimmingCharacters(in: .whitespaces).isEmpty && !$0.contains("://") ? $0 : nil }
        if id == nil && (stationUuid ?? "").trimmingCharacters(in: .whitespaces).isEmpty { return .failed("radio_not_transferable") }
        return await send(.playRadio(stationId: id, stationUuid: stationUuid))
    }

    @discardableResult public func cancelSleepTimer() async -> ConnectResult { await send(.cancelSleepTimer) }

    private func syncUnlatch() {
        if target != nil, unlatchJob == nil {
            let clock = time
            unlatchJob = Task { [weak self] in
                while !Task.isCancelled {
                    do { try await clock.sleep(ms: Self.unlatchCheckMs) } catch { return }
                    self?.checkUnlatch()
                }
            }
        } else if target == nil {
            unlatchJob?.cancel()
            unlatchJob = nil
            pausedSince = 0
        }
    }

    /// Hands control back after 10 minutes paused there, or 5 minutes away while paused.
    public func checkUnlatch() {
        guard let d = device() else { return }
        if d.playing {
            pausedSince = 0
            return
        }
        let now = time.monoMs()
        if pausedSince == 0 { pausedSince = now }
        let awayLong = awaySince != 0 && now - awaySince >= Self.awayUnlatchMs
        if now - pausedSince >= Self.idleUnlatchMs || awayLong {
            let id = d.deviceId
            let name = d.name
            release()
            onChange(.handedBack(id, name))
        }
    }
}
