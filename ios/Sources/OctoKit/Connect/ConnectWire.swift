// Octo Connect's wire contract (octoConnect v1): the models a device reports and reads, the
// actions one of a person's devices sends another, and the server's events. Every name the
// server reads or writes for it lives here, as the other apps' Connect.kt has them.
import Foundation

public let connectExtension = "octoConnect"
public let connectVersion = 1
public let connectQueueIdsMax = 400
public let connectQueueRowsMax = 40

/// Server error codes after which reconnecting cannot help: the sign-in is wrong or gone.
public let connectStopCodes: Set<Int> = [40, 41, 43, 44, 50]

/// HTTP answers after which reconnecting cannot help: a gateway in front of the server refused the sign-in.
public let connectStopStatuses: Set<Int> = [401, 403]

/// Whether this error means the sign-in is wrong or gone, so reconnecting cannot help.
public func connectStops(_ error: Error) -> Bool {
    switch error as? OctoError {
    case .wrongCredentials?, .authUnsupported?: true
    case .server(let code, _)?: connectStopCodes.contains(code)
    case .http(let status, _, _)?: connectStopStatuses.contains(status)
    default: false
    }
}

public enum ConnectTrackKind {
    public static let library = "library"
    public static let outside = "outside"
    public static let radio = "radio"
    public static let local = "local"
}

public enum ConnectRepeat {
    public static let off = "off"
    public static let all = "all"
    public static let one = "one"

    public static func of(_ mode: RepeatMode) -> String {
        switch mode {
        case .off: off
        case .all: all
        case .one: one
        }
    }

    public static func mode(_ wire: String) -> RepeatMode {
        switch wire {
        case all: .all
        case one: .one
        default: .off
        }
    }
}

public struct ConnectCapabilities: Codable, Sendable, Equatable {
    public var canReceivePlayback = false
    public var canControlVolume = false
    public var canPlayOutside = false
    public var canPlayRadio = false
    public var autoplayRestricted = false

    public init(canReceivePlayback: Bool = false, canControlVolume: Bool = false, canPlayOutside: Bool = false,
                canPlayRadio: Bool = false, autoplayRestricted: Bool = false) {
        self.canReceivePlayback = canReceivePlayback
        self.canControlVolume = canControlVolume
        self.canPlayOutside = canPlayOutside
        self.canPlayRadio = canPlayRadio
        self.autoplayRestricted = autoplayRestricted
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        canReceivePlayback = c.flag("canReceivePlayback") ?? false
        canControlVolume = c.flag("canControlVolume") ?? false
        canPlayOutside = c.flag("canPlayOutside") ?? false
        canPlayRadio = c.flag("canPlayRadio") ?? false
        autoplayRestricted = c.flag("autoplayRestricted") ?? false
    }
}

public struct ConnectSleepTimer: Codable, Sendable, Equatable {
    public static let time = "time"
    public static let endOfTrack = "end_of_track"
    public static let afterSongs = "after_songs"

    public var kind: String
    public var endsAtServerMs: Int64?
    public var remainingSongs: Int?

    public init(kind: String, endsAtServerMs: Int64? = nil, remainingSongs: Int? = nil) {
        self.kind = kind
        self.endsAtServerMs = endsAtServerMs
        self.remainingSongs = remainingSongs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        kind = c.text("kind") ?? ""
        endsAtServerMs = c.whole("endsAtServerMs")
        remainingSongs = c.whole("remainingSongs").map { Int(clamping: $0) }
    }
}

public struct ConnectNowPlaying: Codable, Sendable, Equatable {
    public var trackId: String?
    public var title = ""
    public var artist = ""
    public var album = ""
    public var coverArtId: String?
    public var durationMs: Int64 = 0
    public var kind = ConnectTrackKind.library
    public var playableRemotely = true
    public var stationId: String?
    public var stationUuid: String?
    public var stationName: String?

    public init(trackId: String? = nil, title: String = "", artist: String = "", album: String = "", coverArtId: String? = nil,
                durationMs: Int64 = 0, kind: String = ConnectTrackKind.library, playableRemotely: Bool = true,
                stationId: String? = nil, stationUuid: String? = nil, stationName: String? = nil) {
        self.trackId = trackId
        self.title = title
        self.artist = artist
        self.album = album
        self.coverArtId = coverArtId
        self.durationMs = durationMs
        self.kind = kind
        self.playableRemotely = playableRemotely
        self.stationId = stationId
        self.stationUuid = stationUuid
        self.stationName = stationName
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        trackId = c.text("trackId")
        title = c.text("title") ?? ""
        artist = c.text("artist") ?? ""
        album = c.text("album") ?? ""
        coverArtId = c.text("coverArtId")
        durationMs = c.whole("durationMs") ?? 0
        kind = c.text("kind") ?? ConnectTrackKind.library
        playableRemotely = c.flag("playableRemotely") ?? true
        stationId = c.text("stationId")
        stationUuid = c.text("stationUuid")
        stationName = c.text("stationName")
    }
}

public struct ConnectQueueRow: Codable, Sendable, Equatable {
    public var index: Int
    public var trackId: String?
    public var title = ""
    public var artist = ""
    public var album = ""
    public var coverArtId: String?
    public var durationMs: Int64 = 0
    public var kind = ConnectTrackKind.library
    public var playableRemotely = true

    public init(_ index: Int, _ trackId: String? = nil, title: String = "", artist: String = "", album: String = "",
                coverArtId: String? = nil, durationMs: Int64 = 0, kind: String = ConnectTrackKind.library, playableRemotely: Bool = true) {
        self.index = index
        self.trackId = trackId
        self.title = title
        self.artist = artist
        self.album = album
        self.coverArtId = coverArtId
        self.durationMs = durationMs
        self.kind = kind
        self.playableRemotely = playableRemotely
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        index = Int(clamping: c.whole("index") ?? 0)
        trackId = c.text("trackId")
        title = c.text("title") ?? ""
        artist = c.text("artist") ?? ""
        album = c.text("album") ?? ""
        coverArtId = c.text("coverArtId")
        durationMs = c.whole("durationMs") ?? 0
        kind = c.text("kind") ?? ConnectTrackKind.library
        playableRemotely = c.flag("playableRemotely") ?? true
    }
}

/// One of the person's devices as the server last heard it.
public struct ConnectDevice: Decodable, Sendable, Equatable, Identifiable {
    public var deviceId: String
    public var name = ""
    public var platform = ""
    public var appVersion = ""
    public var online = true
    public var isActive = false
    public var revision: Int64 = 0
    public var updatedAtServerMs: Int64 = 0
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
    public var queueIndex: Int?
    public var queueCount = 0
    public var queueRevision: Int64 = 0
    public var queueWindowOffset = 0
    public var queueTrackIds: [String]?
    public var localTrackOffsets: [Int]?
    public var queueTracks: [ConnectQueueRow]?
    public var radioSeedId: String?
    public var capabilities = ConnectCapabilities()

    public var id: String { deviceId }

    public init(_ deviceId: String, name: String = "", platform: String = "", online: Bool = true, revision: Int64 = 0,
                updatedAtServerMs: Int64 = 0, playing: Bool = false, buffering: Bool = false, positionMs: Int64 = 0,
                playbackRate: Double = 1, volume: Double? = nil, muted: Bool = false, shuffle: Bool = false,
                repeatMode: String = ConnectRepeat.off, current: ConnectNowPlaying? = nil, queueIndex: Int? = nil, queueCount: Int = 0,
                queueRevision: Int64 = 0, queueWindowOffset: Int = 0, queueTrackIds: [String]? = nil, localTrackOffsets: [Int]? = nil,
                queueTracks: [ConnectQueueRow]? = nil, capabilities: ConnectCapabilities = ConnectCapabilities()) {
        self.deviceId = deviceId
        self.name = name
        self.platform = platform
        self.online = online
        self.revision = revision
        self.updatedAtServerMs = updatedAtServerMs
        self.playing = playing
        self.buffering = buffering
        self.positionMs = positionMs
        self.playbackRate = playbackRate
        self.volume = volume
        self.muted = muted
        self.shuffle = shuffle
        self.repeatMode = repeatMode
        self.current = current
        self.queueIndex = queueIndex
        self.queueCount = queueCount
        self.queueRevision = queueRevision
        self.queueWindowOffset = queueWindowOffset
        self.queueTrackIds = queueTrackIds
        self.localTrackOffsets = localTrackOffsets
        self.queueTracks = queueTracks
        self.capabilities = capabilities
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        deviceId = c.text("deviceId") ?? ""
        name = c.text("name") ?? ""
        platform = c.text("platform") ?? ""
        appVersion = c.text("appVersion") ?? ""
        online = c.flag("online") ?? true
        isActive = c.flag("isActive") ?? false
        revision = c.whole("revision") ?? 0
        updatedAtServerMs = c.whole("updatedAtServerMs") ?? 0
        playing = c.flag("playing") ?? false
        buffering = c.flag("buffering") ?? false
        positionMs = c.whole("positionMs") ?? 0
        playbackRate = c.decimal("playbackRate") ?? 1
        volume = c.decimal("volume")
        muted = c.flag("muted") ?? false
        shuffle = c.flag("shuffle") ?? false
        repeatMode = c.text("repeat") ?? ConnectRepeat.off
        sleepTimer = c.object("sleepTimer")
        current = c.object("current")
        queueIndex = c.whole("queueIndex").map { Int(clamping: $0) }
        queueCount = Int(clamping: c.whole("queueCount") ?? 0)
        queueRevision = c.whole("queueRevision") ?? 0
        queueWindowOffset = Int(clamping: c.whole("queueWindowOffset") ?? 0)
        queueTrackIds = c.ids("queueTrackIds")
        localTrackOffsets = c.object("localTrackOffsets")
        queueTracks = c.object("queueTracks")
        radioSeedId = c.text("radioSeedId")
        capabilities = c.object("capabilities") ?? ConnectCapabilities()
    }
}

/// A snapshot or devices update: every device of the person, and which one plays.
public struct ConnectDevices: Decodable, Sendable, Equatable {
    public var serverNowMs: Int64 = 0
    public var selfDeviceId: String?
    public var activeDeviceId: String?
    public var activeRevision: Int64 = 0
    public var devices: [ConnectDevice] = []

    public init(serverNowMs: Int64 = 0, selfDeviceId: String? = nil, activeDeviceId: String? = nil, activeRevision: Int64 = 0,
                devices: [ConnectDevice] = []) {
        self.serverNowMs = serverNowMs
        self.selfDeviceId = selfDeviceId
        self.activeDeviceId = activeDeviceId
        self.activeRevision = activeRevision
        self.devices = devices
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        serverNowMs = c.whole("serverNowMs") ?? 0
        selfDeviceId = c.text("selfDeviceId")
        activeDeviceId = c.text("activeDeviceId")
        activeRevision = c.whole("activeRevision") ?? 0
        devices = c.object("devices") ?? []
    }
}

/// What this device reports about its playback. Queue fields left nil keep their last value.
public struct ConnectReport: Encodable, Sendable, Equatable {
    public var name: String?
    public var platform: String?
    public var appVersion: String?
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
    public var queueIndex: Int?
    public var queueCount: Int?
    public var queueRevision: Int64?
    public var queueWindowOffset: Int?
    public var queueTrackIds: [String]?
    public var localTrackOffsets: [Int]?
    public var queueTracks: [ConnectQueueRow]?
    public var radioSeedId: String?
    public var capabilities: ConnectCapabilities?
    public var explicitPlay = false

    public init(name: String? = nil, playing: Bool = false, queueRevision: Int64? = nil) {
        self.name = name
        self.playing = playing
        self.queueRevision = queueRevision
    }

    enum CodingKeys: String, CodingKey {
        case name, platform, appVersion, playing, buffering, positionMs, playbackRate, volume, muted, shuffle, sleepTimer, current,
             queueIndex, queueCount, queueRevision, queueWindowOffset, queueTrackIds, localTrackOffsets, queueTracks, radioSeedId,
             capabilities, explicitPlay
        case repeatMode = "repeat"
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encodeIfPresent(name, forKey: .name)
        try c.encodeIfPresent(platform, forKey: .platform)
        try c.encodeIfPresent(appVersion, forKey: .appVersion)
        try c.encode(playing, forKey: .playing)
        try c.encode(buffering, forKey: .buffering)
        try c.encode(positionMs, forKey: .positionMs)
        try c.encode(playbackRate, forKey: .playbackRate)
        try c.encodeIfPresent(volume, forKey: .volume)
        try c.encode(muted, forKey: .muted)
        try c.encode(shuffle, forKey: .shuffle)
        try c.encode(repeatMode, forKey: .repeatMode)
        try c.encodeIfPresent(sleepTimer, forKey: .sleepTimer)
        try c.encodeIfPresent(current, forKey: .current)
        try c.encodeIfPresent(queueIndex, forKey: .queueIndex)
        try c.encodeIfPresent(queueCount, forKey: .queueCount)
        try c.encodeIfPresent(queueRevision, forKey: .queueRevision)
        try c.encodeIfPresent(queueWindowOffset, forKey: .queueWindowOffset)
        try c.encodeIfPresent(queueTrackIds, forKey: .queueTrackIds)
        try c.encodeIfPresent(localTrackOffsets, forKey: .localTrackOffsets)
        try c.encodeIfPresent(queueTracks, forKey: .queueTracks)
        try c.encodeIfPresent(radioSeedId, forKey: .radioSeedId)
        try c.encodeIfPresent(capabilities, forKey: .capabilities)
        if explicitPlay { try c.encode(true, forKey: .explicitPlay) }
    }
}

public struct ConnectStateReply: Decodable, Sendable, Equatable {
    public var ok = false
    public var revision: Int64?
    public var errorCode: String?
    public var message: String?

    public init(ok: Bool = false, revision: Int64? = nil, errorCode: String? = nil) {
        self.ok = ok
        self.revision = revision
        self.errorCode = errorCode
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        ok = c.flag("ok") ?? false
        revision = c.whole("revision")
        errorCode = c.text("errorCode")
        message = c.text("message")
    }
}

public struct ConnectCommandReply: Decodable, Sendable, Equatable {
    public var accepted = false
    public var commandId = ""
    public var errorCode: String?
    public var message: String?

    public init(accepted: Bool = false, commandId: String = "", errorCode: String? = nil) {
        self.accepted = accepted
        self.commandId = commandId
        self.errorCode = errorCode
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        accepted = c.flag("accepted") ?? false
        commandId = c.text("commandId") ?? ""
        errorCode = c.text("errorCode")
        message = c.text("message")
    }
}

public struct ConnectTransferResult: Decodable, Sendable, Equatable {
    public var ok = false
    public var errorCode: String?
    public var message: String?
    public var skippedLocalCount = 0
    public var skippedCurrentTitle: String?
    public var sleepTimerDropped = false
    public var fromDevicePaused = false

    public init(ok: Bool = false, errorCode: String? = nil, skippedLocalCount: Int = 0, sleepTimerDropped: Bool = false) {
        self.ok = ok
        self.errorCode = errorCode
        self.skippedLocalCount = skippedLocalCount
        self.sleepTimerDropped = sleepTimerDropped
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        ok = c.flag("ok") ?? false
        errorCode = c.text("errorCode")
        message = c.text("message")
        skippedLocalCount = Int(clamping: c.whole("skippedLocalCount") ?? 0)
        skippedCurrentTitle = c.text("skippedCurrentTitle")
        sleepTimerDropped = c.flag("sleepTimerDropped") ?? false
        fromDevicePaused = c.flag("fromDevicePaused") ?? false
    }
}

/// What a move carries to the device that takes the music over.
public struct ConnectLoadTransfer: Codable, Sendable, Equatable {
    public var queueTrackIds: [String] = []
    public var queueTracks: [ConnectQueueRow] = []
    public var current: ConnectNowPlaying?
    public var startIndex = 0
    public var positionMs: Int64 = 0
    public var play = true
    public var shuffle = false
    public var repeatMode = ConnectRepeat.off
    public var sleepTimer: ConnectSleepTimer?
    public var radioSeedId: String?
    public var fromDeviceName: String?
    public var skippedLocalCount = 0
    public var skippedCurrentTitle: String?
    public var expiresAtServerMs: Int64?

    public init(queueTrackIds: [String] = [], queueTracks: [ConnectQueueRow] = [], current: ConnectNowPlaying? = nil, startIndex: Int = 0,
                positionMs: Int64 = 0, play: Bool = true, shuffle: Bool = false, repeatMode: String = ConnectRepeat.off,
                sleepTimer: ConnectSleepTimer? = nil, fromDeviceName: String? = nil, skippedLocalCount: Int = 0,
                expiresAtServerMs: Int64? = nil) {
        self.queueTrackIds = queueTrackIds
        self.queueTracks = queueTracks
        self.current = current
        self.startIndex = startIndex
        self.positionMs = positionMs
        self.play = play
        self.shuffle = shuffle
        self.repeatMode = repeatMode
        self.sleepTimer = sleepTimer
        self.fromDeviceName = fromDeviceName
        self.skippedLocalCount = skippedLocalCount
        self.expiresAtServerMs = expiresAtServerMs
    }

    enum CodingKeys: String, CodingKey {
        case queueTrackIds, queueTracks, current, startIndex, positionMs, play, shuffle, sleepTimer, radioSeedId, fromDeviceName,
             skippedLocalCount, skippedCurrentTitle, expiresAtServerMs
        case repeatMode = "repeat"
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        queueTrackIds = c.ids("queueTrackIds") ?? []
        queueTracks = c.object("queueTracks") ?? []
        current = c.object("current")
        startIndex = Int(clamping: c.whole("startIndex") ?? 0)
        positionMs = c.whole("positionMs") ?? 0
        play = c.flag("play") ?? true
        shuffle = c.flag("shuffle") ?? false
        repeatMode = c.text("repeat") ?? ConnectRepeat.off
        sleepTimer = c.object("sleepTimer")
        radioSeedId = c.text("radioSeedId")
        fromDeviceName = c.text("fromDeviceName")
        skippedLocalCount = Int(clamping: c.whole("skippedLocalCount") ?? 0)
        skippedCurrentTitle = c.text("skippedCurrentTitle")
        expiresAtServerMs = c.whole("expiresAtServerMs")
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(queueTrackIds, forKey: .queueTrackIds)
        try c.encode(queueTracks, forKey: .queueTracks)
        try c.encodeIfPresent(current, forKey: .current)
        try c.encode(startIndex, forKey: .startIndex)
        try c.encode(positionMs, forKey: .positionMs)
        try c.encode(play, forKey: .play)
        try c.encode(shuffle, forKey: .shuffle)
        try c.encode(repeatMode, forKey: .repeatMode)
        try c.encodeIfPresent(sleepTimer, forKey: .sleepTimer)
        try c.encodeIfPresent(radioSeedId, forKey: .radioSeedId)
        try c.encodeIfPresent(fromDeviceName, forKey: .fromDeviceName)
        try c.encode(skippedLocalCount, forKey: .skippedLocalCount)
        try c.encodeIfPresent(skippedCurrentTitle, forKey: .skippedCurrentTitle)
        try c.encodeIfPresent(expiresAtServerMs, forKey: .expiresAtServerMs)
    }
}

/// Every action a device can be asked to carry out: by another device, or by the server itself.
public enum ConnectAction: Codable, Sendable, Equatable {
    case play, pause, togglePlay, stop, next, previous
    case seek(positionMs: Int64)
    case setVolume(volume: Double, muted: Bool?)
    case stepVolume(delta: Double)
    case setShuffle(Bool)
    case setRepeat(String)
    case jumpTo(index: Int, trackId: String?)
    case playTracks(trackIds: [String], startIndex: Int, positionMs: Int64?, shuffle: Bool?, radioSeedId: String?)
    case playNext([String])
    case addToQueue([String])
    case moveQueueItem(fromIndex: Int, toIndex: Int, expectedQueueRevision: Int64)
    case removeQueueItem(index: Int, trackId: String?, expectedQueueRevision: Int64)
    case clearUpcoming
    case playRadio(stationId: String?, stationUuid: String?)
    case cancelSleepTimer
    /// The server's: stop playing here, because of `reason` ("transferred", "playing_elsewhere", "transfer_expired").
    case pauseSystem(reason: String, byDeviceName: String?)
    /// The server's: take the music over, as the load carries it.
    case loadTransfer(ConnectLoadTransfer)
    /// A type this app does not know yet; answered as unsupported.
    case unknown(String)

    public var type: String {
        switch self {
        case .play: "play"
        case .pause: "pause"
        case .togglePlay: "togglePlay"
        case .stop: "stop"
        case .next: "next"
        case .previous: "previous"
        case .seek: "seek"
        case .setVolume: "setVolume"
        case .stepVolume: "stepVolume"
        case .setShuffle: "setShuffle"
        case .setRepeat: "setRepeat"
        case .jumpTo: "jumpTo"
        case .playTracks: "playTracks"
        case .playNext: "playNext"
        case .addToQueue: "addToQueue"
        case .moveQueueItem: "moveQueueItem"
        case .removeQueueItem: "removeQueueItem"
        case .clearUpcoming: "clearUpcoming"
        case .playRadio: "playRadio"
        case .cancelSleepTimer: "cancelSleepTimer"
        case .pauseSystem: "pauseSystem"
        case .loadTransfer: "loadTransfer"
        case .unknown(let name): name
        }
    }

    /// Whether only the server may send it.
    public var fromServer: Bool {
        switch self {
        case .pauseSystem, .loadTransfer: true
        default: false
        }
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        let type = c.text("type") ?? ""
        func index(_ name: String) -> Int { Int(clamping: c.whole(name) ?? 0) }
        switch type {
        case "play": self = .play
        case "pause": self = .pause
        case "togglePlay": self = .togglePlay
        case "stop": self = .stop
        case "next": self = .next
        case "previous": self = .previous
        case "seek": self = .seek(positionMs: c.whole("positionMs") ?? 0)
        case "setVolume": self = .setVolume(volume: c.decimal("volume") ?? 0, muted: c.flag("muted"))
        case "stepVolume": self = .stepVolume(delta: c.decimal("delta") ?? 0)
        case "setShuffle": self = .setShuffle(c.flag("enabled") == true)
        case "setRepeat": self = .setRepeat(c.text("mode") ?? ConnectRepeat.off)
        case "jumpTo": self = .jumpTo(index: index("index"), trackId: c.text("trackId"))
        case "playTracks":
            self = .playTracks(trackIds: c.ids("trackIds") ?? [], startIndex: index("startIndex"), positionMs: c.whole("positionMs"),
                               shuffle: c.flag("shuffle"), radioSeedId: c.text("radioSeedId"))
        case "playNext": self = .playNext(c.ids("trackIds") ?? [])
        case "addToQueue": self = .addToQueue(c.ids("trackIds") ?? [])
        case "moveQueueItem":
            self = .moveQueueItem(fromIndex: index("fromIndex"), toIndex: index("toIndex"),
                                  expectedQueueRevision: c.whole("expectedQueueRevision") ?? 0)
        case "removeQueueItem":
            self = .removeQueueItem(index: index("index"), trackId: c.text("trackId"),
                                    expectedQueueRevision: c.whole("expectedQueueRevision") ?? 0)
        case "clearUpcoming": self = .clearUpcoming
        case "playRadio": self = .playRadio(stationId: c.text("stationId"), stationUuid: c.text("stationUuid"))
        case "cancelSleepTimer": self = .cancelSleepTimer
        case "pauseSystem": self = .pauseSystem(reason: c.text("reason") ?? "", byDeviceName: c.text("byDeviceName"))
        case "loadTransfer":
            guard let load = try? ConnectLoadTransfer(from: decoder) else {
                self = .unknown(type)
                return
            }
            self = .loadTransfer(load)
        default: self = .unknown(type)
        }
    }

    public func encode(to encoder: Encoder) throws {
        if case .loadTransfer(let load) = self { try load.encode(to: encoder) }
        var c = encoder.container(keyedBy: AnyKey.self)
        func put<T: Encodable>(_ name: String, _ value: T?) throws { try c.encodeIfPresent(value, forKey: AnyKey(name)) }
        try put("type", type)
        switch self {
        case .seek(let positionMs): try put("positionMs", positionMs)
        case .setVolume(let volume, let muted):
            try put("volume", volume)
            try put("muted", muted)
        case .stepVolume(let delta): try put("delta", delta)
        case .setShuffle(let enabled): try put("enabled", enabled)
        case .setRepeat(let mode): try put("mode", mode)
        case .jumpTo(let index, let trackId):
            try put("index", index)
            try put("trackId", trackId)
        case .playTracks(let trackIds, let startIndex, let positionMs, let shuffle, let radioSeedId):
            try put("trackIds", trackIds)
            try put("startIndex", startIndex)
            try put("positionMs", positionMs)
            try put("shuffle", shuffle)
            try put("radioSeedId", radioSeedId)
        case .playNext(let ids), .addToQueue(let ids): try put("trackIds", ids)
        case .moveQueueItem(let from, let to, let revision):
            try put("fromIndex", from)
            try put("toIndex", to)
            try put("expectedQueueRevision", revision)
        case .removeQueueItem(let index, let trackId, let revision):
            try put("index", index)
            try put("trackId", trackId)
            try put("expectedQueueRevision", revision)
        case .playRadio(let stationId, let stationUuid):
            try put("stationId", stationId)
            try put("stationUuid", stationUuid)
        case .pauseSystem(let reason, let by):
            try put("reason", reason)
            try put("byDeviceName", by)
        default: break
        }
    }
}

/// A command another device (or the server) sent this one.
public struct ConnectCommand: Sendable, Equatable {
    public var commandId: String
    public var fromDeviceId: String?
    public var fromDeviceName: String?
    public var serverNowMs: Int64
    public var action: ConnectAction

    public init(_ commandId: String, from: String?, name: String?, serverNowMs: Int64 = 0, _ action: ConnectAction) {
        self.commandId = commandId
        fromDeviceId = from
        fromDeviceName = name
        self.serverNowMs = serverNowMs
        self.action = action
    }
}

/// The answer to a command this device sent.
public struct ConnectCommandAck: Decodable, Sendable, Equatable {
    public var commandId: String
    public var targetDeviceId: String?
    public var ok = false
    public var errorCode: String?
    public var message: String?

    public init(_ commandId: String, target: String? = nil, ok: Bool, errorCode: String? = nil) {
        self.commandId = commandId
        targetDeviceId = target
        self.ok = ok
        self.errorCode = errorCode
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        guard let id = c.text("commandId") else {
            throw DecodingError.keyNotFound(AnyKey("commandId"), .init(codingPath: c.codingPath, debugDescription: "no commandId"))
        }
        commandId = id
        targetDeviceId = c.text("targetDeviceId")
        ok = c.flag("ok") ?? false
        errorCode = c.text("errorCode")
        message = c.text("message")
    }
}

public enum ConnectEvent: Sendable, Equatable {
    case snapshot(ConnectDevices)
    case devices(ConnectDevices)
    case command(ConnectCommand)
    case commandAck(ConnectCommandAck)
    case revoked(String)

    /// The event for one SSE frame, or nil for a frame this app does not read.
    public static func parse(name: String, data: String) -> ConnectEvent? {
        let bytes = Data(data.utf8)
        let decoder = JSONDecoder()
        switch name {
        case "snapshot": return (try? decoder.decode(ConnectDevices.self, from: bytes)).map(ConnectEvent.snapshot)
        case "devices": return (try? decoder.decode(ConnectDevices.self, from: bytes)).map(ConnectEvent.devices)
        case "commandAck": return (try? decoder.decode(ConnectCommandAck.self, from: bytes)).map(ConnectEvent.commandAck)
        case "revoked": return (try? decoder.decode(RevokedFrame.self, from: bytes)).map { .revoked($0.reason) }
        case "command": return (try? decoder.decode(CommandFrame.self, from: bytes))?.command.map(ConnectEvent.command)
        default: return nil
        }
    }
}

private struct RevokedFrame: Decodable {
    let reason: String

    init(from decoder: Decoder) throws {
        reason = try decoder.container(keyedBy: AnyKey.self).text("reason") ?? ""
    }
}

private struct CommandFrame: Decodable {
    let command: ConnectCommand?

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        guard let id = c.text("commandId"), let action = try? c.decodeIfPresent(ConnectAction.self, forKey: AnyKey("action")) else {
            command = nil
            return
        }
        command = ConnectCommand(id, from: c.text("fromDeviceId"), name: c.text("fromDeviceName"), serverNowMs: c.whole("serverNowMs") ?? 0,
                                 action)
    }
}

extension KeyedDecodingContainer where Key == AnyKey {
    func text(_ name: String) -> String? {
        (try? decodeIfPresent(String.self, forKey: AnyKey(name))) ?? nil
    }

    func flag(_ name: String) -> Bool? {
        (try? decodeIfPresent(Bool.self, forKey: AnyKey(name))) ?? nil
    }

    func decimal(_ name: String) -> Double? {
        let key = AnyKey(name)
        if let number = (try? decodeIfPresent(Double.self, forKey: key)) ?? nil, number.isFinite { return number }
        if let text = (try? decodeIfPresent(String.self, forKey: key)) ?? nil, let number = Double(text), number.isFinite { return number }
        return nil
    }

    func whole(_ name: String) -> Int64? {
        let key = AnyKey(name)
        if let number = (try? decodeIfPresent(Int64.self, forKey: key)) ?? nil { return number }
        guard let number = decimal(name), abs(number) < 9.0e18 else { return nil }
        return Int64(number)
    }

    func ids(_ name: String) -> [String]? {
        (try? decodeIfPresent([String].self, forKey: AnyKey(name))) ?? nil
    }

    func object<T: Decodable>(_ name: String) -> T? {
        (try? decodeIfPresent(T.self, forKey: AnyKey(name))) ?? nil
    }
}
