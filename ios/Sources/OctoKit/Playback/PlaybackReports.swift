import Foundation

/// The OpenSubsonic extension an Octo server lists when it counts real playing
/// time from `reportPlayback` calls marked with `octoBeats=1`.
public let OCTO_PLAYBACK_REPORT = "octoPlaybackReport"

/// The query parameter carried on stream requests and `reportPlayback` calls
/// when the app will keep the server told of real playing time for that play.
public let OCTO_BEATS_PARAM = "octoBeats"

/// Formats a playback rate as a plain decimal without locale separators (e.g.
/// 1.0 -> "1", 1.25 -> "1.25", 2.0 -> "2").
public func formatPlaybackRate(_ rate: Double) -> String {
    let clean = (rate.isFinite && rate > 0) ? rate : 1.0
    let thousandths = Int64((clean * 1000.0).rounded())
    let whole = thousandths / 1000
    let frac = Int(thousandths % 1000)
    if frac == 0 { return "\(whole)" }
    var padded = String(frac)
    while padded.count < 3 { padded = "0" + padded }
    while padded.hasSuffix("0") { padded.removeLast() }
    return "\(whole).\(padded)"
}

/// Appends `octoPlay` (and `octoBeats=1` only when `play != nil && purpose == nil && reportsPlayback`)
/// directly to the stream URL's percent-encoded query so existing signature
/// parameters are never re-encoded.
public func markStreamURL(_ url: URL, play: String?, purpose: String?, reportsPlayback: Bool) -> URL {
    guard let play,
          var parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
          let token = play.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-._~")))
    else { return url }
    var pair = "\(PLAY_TOKEN_PARAM)=\(token)"
    if purpose == nil && reportsPlayback {
        pair += "&\(OCTO_BEATS_PARAM)=1"
    }
    parts.percentEncodedQuery = parts.percentEncodedQuery.map { "\($0)&\(pair)" } ?? pair
    return parts.url ?? url
}

/// The song and play token `PlaybackReports` is currently tracking.
public struct ActivePlay: Sendable, Equatable {
    public var id: String
    public var token: String

    public init(id: String, token: String) {
        self.id = id
        self.token = token
    }
}

/// Extracts the reportable `(mediaId, octoPlay)` identity for `item` on the
/// signed-in server `sourceId`, returning `nil` for radio stations, local or
/// kept files, items from another server, or items without an entry id.
public func playbackReportIdentity(of item: QueueItem, sourceId: String, launch: String = StreamPlays.launch) -> ActivePlay? {
    guard !item.isRadioStation,
          let entryId = item.entryId,
          let mediaId = serverSongOf(item.uri, sourceId: sourceId),
          let ref = parseStreamUri(item.uri)
    else { return nil }
    let token = streamPlayToken(entryId: entryId, restarts: ref.restarts, launch: launch)
    return ActivePlay(id: mediaId, token: token)
}

/// A single playback report ready to send to an Octo server's `reportPlayback`
/// endpoint (marked with `octoBeats=1`).
public struct PlaybackReport: Sendable, Equatable {
    public var mediaId: String
    public var octoPlay: String
    public var state: String
    public var positionMs: Int64
    public var rate: Double
    public var mayStopBeats: Bool
    public var isBeat: Bool

    public init(
        mediaId: String,
        octoPlay: String,
        state: String,
        positionMs: Int64,
        rate: Double,
        mayStopBeats: Bool,
        isBeat: Bool = false
    ) {
        self.mediaId = mediaId
        self.octoPlay = octoPlay
        self.state = state
        self.positionMs = positionMs
        self.rate = rate
        self.mayStopBeats = mayStopBeats
        self.isBeat = isBeat
    }
}

/// Pure 3-state playback reporting machine mirrored with Kotlin `:shared:core`
/// and verified against `fixtures/playback-reports.json`.
public struct PlaybackReports: Sendable {
    public static let beatIntervalMs: Int64 = 10_000

    public enum PlayState: String, Sendable, Equatable {
        case starting
        case playing
        case paused
    }

    public private(set) var current: ActivePlay?
    private var playState: PlayState = .starting
    private var listening: Bool = false
    private var playingSent: Bool = false
    private var lastSentAtMs: Int64 = 0
    private var lastPositionMs: Int64 = 0
    private var lastRate: Double = 1.0

    public init() {}

    /// Monotonic timestamp (ms) when the next 10-second `tick` beat is due, or
    /// `nil` when no beat should be scheduled.
    public func nextBeatAtMs() -> Int64? {
        guard current != nil, playState == .playing, listening else { return nil }
        return lastSentAtMs + Self.beatIntervalMs
    }

    public mutating func track(
        nowMs: Int64,
        id: String,
        token: String,
        positionMs: Int64,
        soundPlaying: Bool,
        rate: Double = 1.0,
        previousPositionMs: Int64? = nil
    ) -> [PlaybackReport] {
        if let active = current, active.id == id, active.token == token {
            // Same play (Repeat One loop, handoff, metadata refresh): never emit
            // `stopped` or `starting`, and keep `listening` unchanged.
            if soundPlaying {
                playState = .playing
                playingSent = true
                return [emit(nowMs: nowMs, id: id, token: token, state: PlayState.playing.rawValue, positionMs: positionMs, rate: rate, mayStopBeats: true)]
            } else if playState == .playing {
                playState = .paused
                return [emit(nowMs: nowMs, id: id, token: token, state: PlayState.paused.rawValue, positionMs: positionMs, rate: rate, mayStopBeats: playingSent)]
            } else {
                return [emit(nowMs: nowMs, id: id, token: token, state: playState.rawValue, positionMs: positionMs, rate: rate, mayStopBeats: playingSent)]
            }
        }

        var out: [PlaybackReport] = []
        if let active = current {
            out.append(emit(
                nowMs: nowMs,
                id: active.id,
                token: active.token,
                state: "stopped",
                positionMs: previousPositionMs ?? lastPositionMs,
                rate: lastRate,
                mayStopBeats: playingSent
            ))
        }
        current = ActivePlay(id: id, token: token)
        playState = soundPlaying ? .playing : .starting
        listening = true
        playingSent = soundPlaying
        out.append(emit(
            nowMs: nowMs,
            id: id,
            token: token,
            state: PlayState.starting.rawValue,
            positionMs: positionMs,
            rate: rate,
            mayStopBeats: false
        ))
        if soundPlaying {
            out.append(emit(
                nowMs: nowMs,
                id: id,
                token: token,
                state: PlayState.playing.rawValue,
                positionMs: positionMs,
                rate: rate,
                mayStopBeats: true
            ))
        }
        return out
    }

    /// Same song restarted in place (e.g. picking another stream version):
    /// switches to the new token without emitting `stopped` for the old token,
    /// resets to `starting` so no beats fire while buffering, and emits `starting`.
    public mutating func restart(
        nowMs: Int64,
        id: String,
        newToken: String,
        positionMs: Int64,
        rate: Double = 1.0
    ) -> [PlaybackReport] {
        current = ActivePlay(id: id, token: newToken)
        playState = .starting
        listening = true
        playingSent = false
        return [emit(
            nowMs: nowMs,
            id: id,
            token: newToken,
            state: PlayState.starting.rawValue,
            positionMs: positionMs,
            rate: rate,
            mayStopBeats: false
        )]
    }

    public mutating func sound(nowMs: Int64, positionMs: Int64, rate: Double = 1.0) -> [PlaybackReport] {
        guard let active = current, playState != .playing else { return [] }
        playState = .playing
        playingSent = true
        return [emit(nowMs: nowMs, id: active.id, token: active.token, state: PlayState.playing.rawValue, positionMs: positionMs, rate: rate, mayStopBeats: true)]
    }

    public mutating func pause(nowMs: Int64, positionMs: Int64, rate: Double = 1.0) -> [PlaybackReport] {
        guard let active = current, playState == .playing else { return [] }
        playState = .paused
        return [emit(nowMs: nowMs, id: active.id, token: active.token, state: PlayState.paused.rawValue, positionMs: positionMs, rate: rate, mayStopBeats: playingSent)]
    }

    public mutating func seek(nowMs: Int64, positionMs: Int64, rate: Double = 1.0) -> [PlaybackReport] {
        guard let active = current else { return [] }
        return [emit(nowMs: nowMs, id: active.id, token: active.token, state: playState.rawValue, positionMs: positionMs, rate: rate, mayStopBeats: playingSent)]
    }

    public mutating func rate(nowMs: Int64, positionMs: Int64, rate: Double) -> [PlaybackReport] {
        guard let active = current else { return [] }
        let clean = Self.sanitizeRate(rate)
        guard playState == .playing, clean != lastRate else { return [] }
        return [emit(nowMs: nowMs, id: active.id, token: active.token, state: PlayState.playing.rawValue, positionMs: positionMs, rate: clean, mayStopBeats: true)]
    }

    public mutating func tick(nowMs: Int64, positionMs: Int64, rate: Double = 1.0) -> [PlaybackReport] {
        guard let active = current, playState == .playing, listening else { return [] }
        guard nowMs - lastSentAtMs >= Self.beatIntervalMs else { return [] }
        return [emit(
            nowMs: nowMs,
            id: active.id,
            token: active.token,
            state: PlayState.playing.rawValue,
            positionMs: positionMs,
            rate: rate,
            mayStopBeats: true,
            isBeat: true
        )]
    }

    public mutating func stop(nowMs: Int64, positionMs: Int64, rate: Double = 1.0) -> [PlaybackReport] {
        guard let active = current else { return [] }
        let report = emit(nowMs: nowMs, id: active.id, token: active.token, state: "stopped", positionMs: positionMs, rate: rate, mayStopBeats: playingSent)
        current = nil
        playState = .starting
        playingSent = false
        listening = false
        return [report]
    }

    public mutating func answer(id: String, token: String, mayStopBeats: Bool, listening: Bool) {
        guard let active = current else { return }
        if active.id == id && active.token == token && mayStopBeats && !listening {
            self.listening = false
        }
    }

    /// True when `nextToken` is a version-pick restart of `previousToken`
    /// (same prefix before the last `.` and higher integer restart count).
    public static func isRestartToken(previous previousToken: String, next nextToken: String) -> Bool {
        guard let prevDot = previousToken.lastIndex(of: "."),
              let nextDot = nextToken.lastIndex(of: "."),
              prevDot > previousToken.startIndex,
              nextDot > nextToken.startIndex
        else { return false }
        if previousToken[..<prevDot] != nextToken[..<nextDot] { return false }
        guard let prevCount = Int(previousToken[previousToken.index(after: prevDot)...]),
              let nextCount = Int(nextToken[nextToken.index(after: nextDot)...])
        else { return false }
        return nextCount > prevCount
    }

    private mutating func emit(
        nowMs: Int64,
        id: String,
        token: String,
        state: String,
        positionMs: Int64,
        rate: Double,
        mayStopBeats: Bool,
        isBeat: Bool = false
    ) -> PlaybackReport {
        let pos = max(0, positionMs)
        let clean = Self.sanitizeRate(rate)
        lastSentAtMs = nowMs
        lastPositionMs = pos
        lastRate = clean
        return PlaybackReport(
            mediaId: id,
            octoPlay: token,
            state: state,
            positionMs: pos,
            rate: clean,
            mayStopBeats: mayStopBeats,
            isBeat: isBeat
        )
    }

    private static func sanitizeRate(_ rate: Double) -> Double {
        (rate.isFinite && rate > 0) ? rate : 1.0
    }
}

/// Sends playback reports one HTTP request at a time in strict FIFO order.
/// Synchronous `enqueue` (protected by a lock) guarantees strict submission
/// order from `@MainActor` callers without racing unstructured `Task`s.
public final class PlaybackReportSender<Client: Sendable>: @unchecked Sendable {
    public static var maxQueuedChanges: Int { 16 }
    public static var maxStaleMs: Int64 { 30_000 }

    private struct Queued {
        let client: Client
        let report: PlaybackReport
        let queuedAtMs: Int64
    }

    private let lock = NSLock()
    private var changes: [Queued] = []
    private var waitingBeat: Queued?
    private var running = false
    private let nowMs: @Sendable () -> Int64
    private let send: @Sendable (Client, PlaybackReport) async throws -> Bool?
    private let onAnswer: @Sendable (PlaybackReport, Bool) -> Void

    public init(
        nowMs: @escaping @Sendable () -> Int64,
        send: @escaping @Sendable (Client, PlaybackReport) async throws -> Bool?,
        onAnswer: @escaping @Sendable (PlaybackReport, Bool) -> Void
    ) {
        self.nowMs = nowMs
        self.send = send
        self.onAnswer = onAnswer
    }

    public func enqueue(client: Client, report: PlaybackReport) {
        let shouldStart: Bool = lock.withLock {
            let item = Queued(client: client, report: report, queuedAtMs: nowMs())
            if report.isBeat {
                waitingBeat = item
            } else {
                waitingBeat = nil
                if changes.count >= Self.maxQueuedChanges {
                    changes.removeFirst()
                }
                changes.append(item)
            }
            if running { return false }
            running = true
            return true
        }
        if shouldStart {
            Task { [weak self] in
                await self?.drain()
            }
        }
    }

    public func enqueue(client: Client, reports: [PlaybackReport]) {
        for report in reports {
            enqueue(client: client, report: report)
        }
    }

    private func drain() async {
        while let next = popNext() {
            let listening: Bool?
            do {
                listening = try await send(next.client, next.report)
            } catch is CancellationError {
                lock.withLock { running = false }
                return
            } catch {
                listening = nil
            }
            if let listening {
                onAnswer(next.report, listening)
            }
        }
    }

    private func popNext() -> Queued? {
        lock.withLock {
            let now = nowMs()
            while !changes.isEmpty {
                let head = changes.removeFirst()
                if now - head.queuedAtMs <= Self.maxStaleMs {
                    return head
                }
            }
            if let beat = waitingBeat {
                waitingBeat = nil
                if now - beat.queuedAtMs <= Self.maxStaleMs {
                    return beat
                }
            }
            running = false
            return nil
        }
    }
}

public extension PlaybackReportSender where Client == SubsonicClient {
    static func forSubsonic(
        nowMs: @escaping @Sendable () -> Int64,
        onAnswer: @escaping @Sendable (PlaybackReport, Bool) -> Void
    ) -> PlaybackReportSender<SubsonicClient> {
        PlaybackReportSender(
            nowMs: nowMs,
            send: { client, report in
                try await client.reportPlayback(
                    mediaId: report.mediaId,
                    octoPlay: report.octoPlay,
                    state: report.state,
                    positionMs: report.positionMs,
                    playbackRate: report.rate
                )
            },
            onAnswer: onAnswer
        )
    }
}
