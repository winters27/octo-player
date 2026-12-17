// Octo Connect on this device: the live event stream to the server (reconnecting with backoff,
// at once after the server forgets a quiet device, halting for good on a refused sign-in or a
// removed device), the view of every device and place of the person, commands sent to another
// device and their answers, take-here, and commands from other devices carried out here one
// after another and answered. The same rules as the other apps' engine.
import Foundation
import Observation

public enum ConnectStatus: Sendable, Equatable {
    case off, connecting, online, offline, stopped
}

public enum ConnectStopReason: Sendable, Equatable {
    case none, signedOut, revoked, turnedOff, left
}

/// Every device of the person as this device last heard, with each one's clock anchor, and every
/// install's place (`places` nil when the server sent none yet; kept from the last event when one
/// comes without them).
public struct ConnectView: Sendable, Equatable {
    public var selfDeviceId = ""
    public var activeDeviceId: String?
    public var activeRevision: Int64 = 0
    public var serverNowMs: Int64 = 0
    public var devices: [ConnectDevice] = []
    public var anchors: [String: ConnectAnchor] = [:]
    public var full = false
    public var selfBaseDeviceId = ""
    public var places: [ConnectPlace]?
    public var placesUnavailable = false

    public init(selfDeviceId: String = "", activeDeviceId: String? = nil, activeRevision: Int64 = 0, serverNowMs: Int64 = 0,
                devices: [ConnectDevice] = [], anchors: [String: ConnectAnchor] = [:], full: Bool = false, selfBaseDeviceId: String = "",
                places: [ConnectPlace]? = nil, placesUnavailable: Bool = false) {
        self.selfDeviceId = selfDeviceId
        self.activeDeviceId = activeDeviceId
        self.activeRevision = activeRevision
        self.serverNowMs = serverNowMs
        self.devices = devices
        self.anchors = anchors
        self.full = full
        self.selfBaseDeviceId = selfBaseDeviceId
        self.places = places
        self.placesUnavailable = placesUnavailable
    }

    public func device(_ id: String?) -> ConnectDevice? {
        guard let id else { return nil }
        return devices.first { $0.deviceId == id }
    }

    public var me: ConnectDevice? { device(selfDeviceId) }
    public var others: [ConnectDevice] { devices.filter { $0.deviceId != selfDeviceId } }
    public var active: ConnectDevice? { device(activeDeviceId) }
}

/// How a command, sent or carried out, went.
public struct ConnectResult: Sendable, Equatable {
    public var ok: Bool
    public var errorCode: String?
    public var message: String?
    public var commandId = ""

    public init(ok: Bool, errorCode: String? = nil, message: String? = nil, commandId: String = "") {
        self.ok = ok
        self.errorCode = errorCode
        self.message = message
        self.commandId = commandId
    }

    public static let done = ConnectResult(ok: true)

    public static func failed(_ code: String, _ message: String? = nil) -> ConnectResult {
        ConnectResult(ok: false, errorCode: code, message: message)
    }
}

@MainActor
@Observable
public final class ConnectController {
    public static let ackTimeoutMs: Int64 = 4_000
    public static let seenMax = 64
    public static let backoffMs: [Int64] = [1_000, 2_000, 4_000, 8_000, 15_000, 30_000]
    private static let finalStops: Set<ConnectStopReason> = [.signedOut, .revoked, .turnedOff]

    public private(set) var status: ConnectStatus = .off
    public private(set) var view = ConnectView()
    public private(set) var stopReason: ConnectStopReason = .none
    /// How many times the stream has ended or stopped; it rises when an attempt to connect fails.
    public private(set) var drops = 0

    @ObservationIgnored public let time: ConnectTime
    /// Where the controller reaches the server now; nil while signed out or turned off.
    @ObservationIgnored public var transport: @MainActor () -> ConnectTransport?
    /// What this device does with a command from another device or the server.
    @ObservationIgnored public var onCommand: @MainActor (ConnectCommand) async -> ConnectResult
    /// A command `onCommand` carried out has had its answer sent (or there was no server to send it to).
    @ObservationIgnored public var onAnswered: @MainActor (ConnectCommand) -> Void = { _ in }
    @ObservationIgnored private let random: @MainActor () -> Double
    @ObservationIgnored private var loop: Task<Void, Never>?
    @ObservationIgnored private var running = false
    @ObservationIgnored private var attempt = 0
    @ObservationIgnored private var waiting: [String: AckWait] = [:]
    @ObservationIgnored private var seen: [String] = []
    @ObservationIgnored private var inbox: AsyncStream<ConnectCommand>.Continuation?
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var commandCount = 0
    @ObservationIgnored private var viewListeners: [@MainActor (ConnectView) -> Void] = []
    @ObservationIgnored private var statusListeners: [@MainActor (ConnectStatus) -> Void] = []
    @ObservationIgnored private var unknownTransferListeners: [@MainActor () -> Void] = []
    @ObservationIgnored private var selfMoves: Set<Int> = []
    @ObservationIgnored private var selfMoveCount = 0

    public init(transport: @escaping @MainActor () -> ConnectTransport?, onCommand: @escaping @MainActor (ConnectCommand) async -> ConnectResult,
                time: ConnectTime = SystemConnectTime(), random: @escaping @MainActor () -> Double = { Double.random(in: 0..<1) }) {
        self.transport = transport
        self.onCommand = onCommand
        self.time = time
        self.random = random
    }

    public var isOnline: Bool { status == .online }

    public func addViewListener(_ listener: @escaping @MainActor (ConnectView) -> Void) {
        viewListeners.append(listener)
    }

    public func addStatusListener(_ listener: @escaping @MainActor (ConnectStatus) -> Void) {
        statusListeners.append(listener)
    }

    /// Hears when a move this device started sounding for was answered and the server no longer
    /// knew it (it restarted mid-move), so nothing paused the device the music came from.
    public func addUnknownTransferListener(_ listener: @escaping @MainActor () -> Void) {
        unknownTransferListeners.append(listener)
    }

    /// Whether a request that moves music to this device is waiting for its reply.
    public var selfMoveInFlight: Bool { !selfMoves.isEmpty }

    /// Forgets every move to this device still waiting for its reply (a play started here, another
    /// strip tap, an account switch): a move command for one of them that arrives later is refused.
    public func cancelSelfMoves() {
        selfMoves.removeAll()
    }

    private func beginSelfMove() -> Int {
        selfMoveCount += 1
        selfMoves.insert(selfMoveCount)
        return selfMoveCount
    }

    public func start() {
        if running { return }
        running = true
        stopReason = .none
        attempt = 0
        startWorker()
        open()
    }

    /// Opens the stream again at once, as after coming online or waking from sleep.
    public func reconnect() {
        guard running else {
            resume()
            return
        }
        attempt = 0
        open()
    }

    /// Starts again after a stop that was not final (a network drop or the app away).
    public func resume() {
        if running {
            if status != .online { reconnect() }
            return
        }
        if Self.finalStops.contains(stopReason) { return }
        start()
    }

    /// Stops the stream; a later `resume` starts it again unless the reason is final.
    public func stop(_ reason: ConnectStopReason = .turnedOff) {
        halt(reason == .turnedOff || reason == .left ? .off : .stopped, reason)
    }

    /// Signs this device off at once, so the others stop showing it. `via` is the server to sign
    /// off from when the transport already reads as off (Remote control just turned off).
    public func leave(via: ConnectTransport? = nil) async {
        let wasOn = running || status == .online
        let t = via ?? transport()
        halt(.off, .left)
        guard wasOn, let t else { return }
        try? await t.leave()
    }

    /// The same person signed in again (a new password, signed in once more): a stop for the old
    /// sign-in or a removed device no longer holds, so the next start goes ahead.
    public func signedInAgain() {
        guard !running, stopReason == .signedOut || stopReason == .revoked else { return }
        stopReason = .none
    }

    /// A different person signed in: forget this one's devices and commands, and sign off.
    public func switchAccount() async {
        await leave()
        seen.removeAll()
        cancelSelfMoves()
        stopReason = .none
    }

    public func command(_ target: String, _ action: ConnectAction, commandId: String = "") async -> ConnectResult {
        let id = commandId.isEmpty ? newCommandId() : commandId
        guard status == .online, let t = transport() else { return ConnectResult(ok: false, errorCode: "not_connected", commandId: id) }
        let wait = AckWait()
        waiting[id] = wait
        defer { if waiting[id] === wait { waiting[id] = nil } }
        do {
            let reply = try await t.command(target: target, commandId: id, action: action)
            guard reply.accepted else {
                return ConnectResult(ok: false, errorCode: reply.errorCode ?? "failed", message: reply.message, commandId: id)
            }
            let clock = time
            let timer = Task { @MainActor in
                do {
                    try await clock.sleep(ms: Self.ackTimeoutMs)
                    wait.finish(.failed("timeout"))
                } catch {}
            }
            var result = await wait.result()
            timer.cancel()
            result.commandId = id
            return result
        } catch {
            let stops = connectStops(error)
            if stops { halt(.stopped, .signedOut) }
            return ConnectResult(ok: false, errorCode: stops ? "signed_out" : "unreachable", commandId: id)
        }
    }

    public func transfer(to: String, from: String?, play: Bool = true) async -> ConnectTransferResult {
        guard let t = transport() else { return ConnectTransferResult(ok: false, errorCode: ConnectErrorCode.notConnected) }
        let token = !view.selfDeviceId.isEmpty && to == view.selfDeviceId ? beginSelfMove() : nil
        defer { if let token { selfMoves.remove(token) } }
        do {
            return try await t.transfer(to: to, from: from, play: play)
        } catch {
            if connectStops(error) { halt(.stopped, .signedOut) }
            return ConnectTransferResult(ok: false, errorCode: ConnectErrorCode.unreachable)
        }
    }

    /// Takes the music of the install `fromBaseDeviceId` here: moved as a move is, or a stored
    /// place answered as a plan to start here. `expectTrackId` is the song shown for it.
    public func takeHere(_ fromBaseDeviceId: String, expectTrackId: String?, capabilities: ConnectCapabilities) async -> ConnectResumeReply {
        guard let t = transport() else { return ConnectResumeReply(errorCode: ConnectErrorCode.notConnected) }
        let token = beginSelfMove()
        defer { selfMoves.remove(token) }
        do {
            return try await t.resume(fromBaseDeviceId: fromBaseDeviceId, expectTrackId: expectTrackId, capabilities: capabilities)
        } catch {
            if connectStops(error) { halt(.stopped, .signedOut) }
            return ConnectResumeReply(errorCode: ConnectErrorCode.unreachable)
        }
    }

    /// Tells the server the move `commandId` is still starting here, outside the commands carried
    /// out one after another; nil when it could not be sent.
    public func progress(commandId: String, fromDeviceId: String?) async -> ConnectAckReply? {
        guard let t = transport() else { return nil }
        return try? await t.progress(commandId: commandId, fromDeviceId: fromDeviceId)
    }

    /// Sends this device's report; nothing while the stream is not online.
    @discardableResult
    public func publish(_ report: ConnectReport) async -> ConnectStateReply? {
        guard status == .online, let t = transport() else { return nil }
        do {
            return try await t.report(report)
        } catch {
            if connectStops(error) { halt(.stopped, .signedOut) }
            return nil
        }
    }

    private func newCommandId() -> String {
        commandCount += 1
        let salt = String(0x1000 + Int(random() * Double(0xFFFF - 0x1000)), radix: 16)
        return "k\(String(time.wallMs(), radix: 36))-\(commandCount)-\(salt)"
    }

    private func open() {
        loop?.cancel()
        loop = Task { [weak self] in await self?.stream() }
    }

    private func stream() async {
        while running && !Task.isCancelled {
            guard let t = transport() else {
                halt(.stopped, .signedOut)
                return
            }
            if status != .online { setStatus(.connecting) }
            var forgotten = false
            do {
                for try await event in t.events() {
                    if Task.isCancelled { return }
                    try handle(event)
                }
            } catch is RevokedStream {
                halt(.stopped, .revoked)
                return
            } catch is ForgottenStream {
                forgotten = true
            } catch {
                if Task.isCancelled { return }
                if connectStops(error) {
                    halt(.stopped, .signedOut)
                    return
                }
            }
            if !running || Task.isCancelled { return }
            dropped()
            if forgotten {
                attempt = 0
                continue
            }
            let base = Self.backoffMs[min(attempt, Self.backoffMs.count - 1)]
            attempt += 1
            do {
                try await time.sleep(ms: Int64(Double(base) * (0.8 + random() * 0.4)))
            } catch {
                return
            }
        }
    }

    private func handle(_ event: ConnectEvent) throws {
        switch event {
        case .snapshot(let devices):
            attempt = 0
            setStatus(.online)
            apply(devices, full: true)
        case .devices(let devices):
            apply(devices, full: false)
        case .commandAck(let ack):
            waiting[ack.commandId]?.finish(ConnectResult(ok: ack.ok, errorCode: ack.errorCode, message: ack.message, commandId: ack.commandId))
        case .command(let command):
            received(command)
        case .revoked:
            throw RevokedStream()
        case .stale:
            throw ForgottenStream()
        }
    }

    private func apply(_ payload: ConnectDevices, full: Bool) {
        let before = view
        let devices = full ? payload.devices : Self.mergeDevices(before.devices, payload.devices)
        let now = time.monoMs()
        var anchors: [String: ConnectAnchor] = [:]
        for device in devices { anchors[device.deviceId] = ConnectClock.anchor(device, serverNowMs: payload.serverNowMs, monoMs: now) }
        publishView(ConnectView(selfDeviceId: payload.selfDeviceId ?? before.selfDeviceId, activeDeviceId: payload.activeDeviceId,
                                activeRevision: payload.activeRevision, serverNowMs: payload.serverNowMs, devices: devices, anchors: anchors,
                                full: full, selfBaseDeviceId: payload.selfBaseDeviceId ?? before.selfBaseDeviceId,
                                places: payload.places ?? before.places, placesUnavailable: payload.placesUnavailable))
    }

    private func publishView(_ next: ConnectView) {
        view = next
        for listener in viewListeners { listener(next) }
    }

    private func received(_ command: ConnectCommand) {
        if seen.contains(command.commandId) { return }
        seen.append(command.commandId)
        if seen.count > Self.seenMax { seen.removeFirst(seen.count - Self.seenMax) }
        if case .pauseSystem = command.action {
            let run = onCommand
            Task { @MainActor in _ = await run(command) }
            return
        }
        inbox?.yield(command)
    }

    private func startWorker() {
        if worker != nil { return }
        let (commands, continuation) = AsyncStream<ConnectCommand>.makeStream()
        inbox = continuation
        worker = Task { [weak self] in
            for await command in commands {
                guard let self else { return }
                let result = self.lateSelfMove(command) ? ConnectResult.failed(ConnectErrorCode.superseded) : await self.onCommand(command)
                defer { self.onAnswered(command) }
                guard !Task.isCancelled, let t = self.transport() else { continue }
                let reply = try? await t.ack(commandId: command.commandId, fromDeviceId: command.fromDeviceId, ok: result.ok,
                                             errorCode: result.errorCode, message: result.message)
                guard reply?.errorCode == ConnectErrorCode.unknownCommand, result.ok, case .loadTransfer = command.action else { continue }
                for listener in self.unknownTransferListeners { listener() }
            }
        }
    }

    /// A move to this device that names this device as its sender (the server names the device
    /// that asked for it) while no such request waits for its reply: a cancelled move come late.
    private func lateSelfMove(_ command: ConnectCommand) -> Bool {
        guard case .loadTransfer = command.action else { return false }
        let me = view.selfDeviceId
        return !me.isEmpty && command.fromDeviceId == me && selfMoves.isEmpty
    }

    /// The stream dropped: offline first, then the view empties, so nothing reads an empty list as everyone gone.
    private func dropped() {
        drops += 1
        setStatus(.offline)
        if !view.devices.isEmpty { publishView(ConnectView(selfDeviceId: view.selfDeviceId)) }
    }

    private func halt(_ next: ConnectStatus, _ reason: ConnectStopReason) {
        running = false
        stopReason = reason
        loop?.cancel()
        loop = nil
        worker?.cancel()
        worker = nil
        inbox?.finish()
        inbox = nil
        let pending = waiting.values
        waiting = [:]
        for wait in pending { wait.finish(.failed("not_connected")) }
        drops += 1
        setStatus(next)
        publishView(ConnectView())
    }

    private func setStatus(_ next: ConnectStatus) {
        guard status != next else { return }
        status = next
        for listener in statusListeners { listener(next) }
    }

    /// A devices update leaves a device's queue out when it did not change: keep the one already held.
    public static func mergeDevices(_ previous: [ConnectDevice], _ incoming: [ConnectDevice]) -> [ConnectDevice] {
        var before: [String: ConnectDevice] = [:]
        for device in previous { before[device.deviceId] = device }
        return incoming.map { device in
            guard let old = before[device.deviceId], device.queueTrackIds == nil, old.queueRevision == device.queueRevision else { return device }
            var kept = device
            kept.queueTrackIds = old.queueTrackIds
            kept.localTrackOffsets = old.localTrackOffsets
            kept.queueTracks = old.queueTracks
            return kept
        }
    }
}

private struct RevokedStream: Error {}

private struct ForgottenStream: Error {}

/// One sent command's answer: kept if it comes before anyone waits, handed over once.
@MainActor
private final class AckWait {
    private var answer: ConnectResult?
    private var waiter: CheckedContinuation<ConnectResult, Never>?

    func finish(_ result: ConnectResult) {
        guard answer == nil else { return }
        answer = result
        waiter?.resume(returning: result)
        waiter = nil
    }

    func result() async -> ConnectResult {
        if let answer { return answer }
        return await withCheckedContinuation { continuation in
            if let answer {
                continuation.resume(returning: answer)
            } else {
                waiter = continuation
            }
        }
    }
}
