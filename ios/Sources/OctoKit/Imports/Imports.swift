import Foundation
import OctoWords
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// The octoImports extension: the signed-in user's Spotify sign-in, their imported lists with
// what the library has of each, the trickle that keeps copies of the rest, (version 2) the
// services to bring music from and file and text imports, and (version 3) playing every list from
// the web, keeping copies in bulk and the totals behind both. Field names are the server's. The
// server's sentences carry the language they are in, so a screen shows them only in its own.

public let octoImports = "octoImports"
/// The version that adds the services list and file and text imports.
public let octoImportsFiles = 2
/// The version that adds Play from the web for every list, keeping copies in bulk, the totals
/// and each song's id in the list's playlist.
public let octoImportsStreams = 3
/// The largest file importFile takes.
public let importFileMaxBytes: Int64 = 64 * 1024 * 1024

extension ServerWords {
    /// The words when they are in the language shown and say something, else nil.
    public func spoken() -> String? {
        !isBlank && speaks(OctoStrings.shared.currentLocale) ? text : nil
    }
}

/// The services a person can bring their music from, and whether the server can sign in to Spotify.
public struct ImportServices: Decodable, Sendable, Equatable {
    public var services: [ImportServiceLink] = []
    public var spotifyConnect = false

    public init(services: [ImportServiceLink] = [], spotifyConnect: Bool = false) {
        self.services = services
        self.spotifyConnect = spotifyConnect
    }

    enum CodingKeys: String, CodingKey { case services, spotifyConnect }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        services = c.list(.services)
        spotifyConnect = c.bool(.spotifyConnect) ?? false
    }
}

/// One service: its name, the page that exports its lists to a file, and the words on that
/// page's tile for it.
public struct ImportServiceLink: Decodable, Sendable, Equatable, Hashable, Identifiable {
    public var id = ""
    public var name = ""
    public var exportUrl = ""
    public var tile = ""

    public init(id: String, name: String, exportUrl: String, tile: String) {
        self.id = id
        self.name = name
        self.exportUrl = exportUrl
        self.tile = tile
    }

    enum CodingKeys: String, CodingKey { case id, name, exportUrl, tile }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.string(.id) ?? ""
        name = c.string(.name) ?? ""
        exportUrl = c.string(.exportUrl) ?? ""
        tile = c.string(.tile) ?? ""
    }

    /// The words on TuneMyMusic's tile, or the name when the server sends none.
    public var shownTile: String {
        let trimmed = tile.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? name : trimmed
    }
}

/// The service id the server gives Spotify.
public let spotifyService = "spotify"

/// Everything the import view shows for the signed-in user.
public struct ImportOverview: Decodable, Sendable, Equatable {
    public var spotify = SpotifyStatus()
    public var reading = ImportReading()
    public var lists: [ImportListSummary] = []
    public var trickle = TrickleStatus()
    /// Why the server cannot tell which songs the library has, when it cannot.
    public var libraryProblem: String?
    /// Set only for a family member whose missing songs wait for approval.
    public var approval: ImportApproval?
    /// Version 3: the person's songs counted once each across every list; nil on older servers.
    public var totals: ImportTotals?
    /// The language of the answer's words.
    public var language = "en"

    public init(lists: [ImportListSummary] = [], trickle: TrickleStatus = TrickleStatus(), approval: ImportApproval? = nil,
                totals: ImportTotals? = nil) {
        self.lists = lists
        self.trickle = trickle
        self.approval = approval
        self.totals = totals
    }

    enum CodingKeys: String, CodingKey { case spotify, reading, lists, trickle, libraryProblem, approval, totals }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        spotify = c.object(.spotify) ?? SpotifyStatus()
        reading = c.object(.reading) ?? ImportReading()
        lists = c.list(.lists)
        trickle = c.object(.trickle) ?? TrickleStatus()
        libraryProblem = c.string(.libraryProblem)
        approval = c.object(.approval)
        totals = c.object(.totals)
        language = decoder.serverLanguage
    }

    /// Whether anything is moving on the server, so the view asks again soon.
    public var moving: Bool { reading.busy || trickle.queued > 0 || trickle.downloading > 0 }

    /// Why the library cannot be read, in the language shown.
    public func libraryProblemLine() -> String? {
        guard let libraryProblem else { return nil }
        return ServerWords(libraryProblem, language: language).shown("imports.library_problem")
    }
}

/// Version 3's totals for the signed-in person: each song counted once however many lists hold it.
public struct ImportTotals: Decodable, Sendable, Equatable {
    public var onServer = 0
    public var playsFromWeb = 0
    /// Songs that cannot play yet: in no list that plays from the web, and not being kept.
    public var waiting = 0
    /// Songs being kept now: waiting their turn or downloading.
    public var saving = 0
    /// What Keep all would queue now.
    public var keepable = 0
    /// Of those songs, how many have no copy found lately.
    public var noCopy = 0
    public var etaHoursIfAll: Int?
    public var etaHoursLeft: Int?
    /// Where kept copies go: "own" or "shared".
    public var destination = "own"
    public var spaceUsedBytes: Int64 = 0
    /// 0 when the space has no limit.
    public var spaceLimitBytes: Int64 = 0
    /// How many more songs fit, nil with no limit.
    public var roomFor: Int?

    public init(onServer: Int = 0, playsFromWeb: Int = 0, waiting: Int = 0, saving: Int = 0, keepable: Int = 0, noCopy: Int = 0,
                etaHoursIfAll: Int? = nil, etaHoursLeft: Int? = nil, destination: String = "own", spaceUsedBytes: Int64 = 0,
                spaceLimitBytes: Int64 = 0, roomFor: Int? = nil) {
        self.onServer = onServer
        self.playsFromWeb = playsFromWeb
        self.waiting = waiting
        self.saving = saving
        self.keepable = keepable
        self.noCopy = noCopy
        self.etaHoursIfAll = etaHoursIfAll
        self.etaHoursLeft = etaHoursLeft
        self.destination = destination
        self.spaceUsedBytes = spaceUsedBytes
        self.spaceLimitBytes = spaceLimitBytes
        self.roomFor = roomFor
    }

    enum CodingKeys: String, CodingKey {
        case onServer, playsFromWeb, waiting, saving, keepable, noCopy, etaHoursIfAll, etaHoursLeft, destination
        case spaceUsedBytes, spaceLimitBytes, roomFor
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        onServer = c.int(.onServer) ?? 0
        playsFromWeb = c.int(.playsFromWeb) ?? 0
        waiting = c.int(.waiting) ?? 0
        saving = c.int(.saving) ?? 0
        keepable = c.int(.keepable) ?? 0
        noCopy = c.int(.noCopy) ?? 0
        etaHoursIfAll = c.int(.etaHoursIfAll)
        etaHoursLeft = c.int(.etaHoursLeft)
        destination = c.string(.destination) ?? "own"
        spaceUsedBytes = c.long(.spaceUsedBytes) ?? 0
        spaceLimitBytes = c.long(.spaceLimitBytes) ?? 0
        roomFor = c.int(.roomFor)
    }

    /// Kept copies go to the family library rather than the person's own space.
    public var shared: Bool { destination == "shared" }
    /// The person's own space has a limit and is full.
    public var spaceFull: Bool { !shared && spaceLimitBytes > 0 && spaceUsedBytes >= spaceLimitBytes }
}

/// Who approves a family member's copies before Octo keeps them, and when they were asked.
public struct ImportApproval: Decodable, Sendable, Equatable {
    public var needed = false
    public var by: String?
    /// While a request for every list waits: when it was made.
    public var askedUtc: String?

    public init(needed: Bool = false, by: String? = nil, askedUtc: String? = nil) {
        self.needed = needed
        self.by = by
        self.askedUtc = askedUtc
    }

    enum CodingKeys: String, CodingKey { case needed, by, askedUtc }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        needed = c.bool(.needed) ?? false
        by = c.string(.by)
        askedUtc = c.string(.askedUtc)
    }

    /// The approver's name, nil when the server names nobody.
    public var approver: String? {
        let name = by?.trimmingCharacters(in: .whitespacesAndNewlines)
        return name?.isEmpty == false ? name : nil
    }
}

public struct SpotifyStatus: Decodable, Sendable, Equatable {
    public var configured = false
    public var connected = false
    public var account: String?
    public var problem: String?
    public var redirectUri = ""
    public var redirectProblem: String?
    public var octoFinishes = false
    public var endsUtc: String?
    public var language = "en"

    public init(configured: Bool = false, connected: Bool = false, account: String? = nil, problem: String? = nil, redirectUri: String = "",
                redirectProblem: String? = nil, octoFinishes: Bool = false, endsUtc: String? = nil) {
        self.configured = configured
        self.connected = connected
        self.account = account
        self.problem = problem
        self.redirectUri = redirectUri
        self.redirectProblem = redirectProblem
        self.octoFinishes = octoFinishes
        self.endsUtc = endsUtc
    }

    enum CodingKeys: String, CodingKey { case configured, connected, account, problem, redirectUri, redirectProblem, octoFinishes, endsUtc }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        configured = c.bool(.configured) ?? false
        connected = c.bool(.connected) ?? false
        account = c.string(.account)
        problem = c.string(.problem)
        redirectUri = c.string(.redirectUri) ?? ""
        redirectProblem = c.string(.redirectProblem)
        octoFinishes = c.bool(.octoFinishes) ?? false
        endsUtc = c.string(.endsUtc)
        language = decoder.serverLanguage
    }
}

/// Reading lists from Spotify, which runs on the server after a sign-in.
public struct ImportReading: Decodable, Sendable, Equatable {
    public var busy = false
    public var step: String?
    public var error: String?
    public var finishedUtc: String?
    public var language = "en"

    public init() {}

    enum CodingKeys: String, CodingKey { case busy, step, error, finishedUtc }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        busy = c.bool(.busy) ?? false
        step = c.string(.step)
        error = c.string(.error)
        finishedUtc = c.string(.finishedUtc)
        language = decoder.serverLanguage
    }

    /// What the server is reading now, in the language shown; nil in another language.
    public func stepLine() -> String? {
        step.flatMap { ServerWords($0, language: language).spoken() }
    }

    /// Why the last reading failed, in the language shown, or the app's own words.
    public func errorLine() -> String? {
        guard let error, !error.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return ServerWords(error, language: language).shown("imports.spotify.read_failed")
    }
}

/// Where a list came from.
public enum ImportSource: String, Sendable {
    case spotifyLiked, spotifyPlaylist, link, file, unknown = ""

    public static func of(_ text: String?) -> ImportSource {
        guard let text, let found = ImportSource(rawValue: text), found != .unknown else { return .unknown }
        return found
    }
}

public struct ImportListSummary: Decodable, Sendable, Equatable, Identifiable {
    public var id = ""
    public var name = ""
    public var source = ""
    public var by: String?
    public var imageUrl: String?
    public var total = 0
    public var have = 0
    public var missing = 0
    public var queued = 0
    public var downloading = 0
    public var done = 0
    public var notFound = 0
    public var skipped = 0
    public var keepPlaylist = false
    public var playlistId: String?
    public var playlistNote: String?
    public var getMissing = false
    public var partial: String?
    public var gone = false
    public var canRefresh = false
    public var readUtc: String?
    public var matchedUtc: String?
    /// Songs not on this server play from the web.
    public var streamWithoutDownloading = false
    /// The id of the list's own playlist while it plays from the web (version 3).
    public var streamingPlaylistId: String?
    public var language = "en"

    public init(id: String = "", name: String = "", source: String = "", by: String? = nil, total: Int = 0, have: Int = 0, missing: Int = 0,
                queued: Int = 0, downloading: Int = 0, done: Int = 0, notFound: Int = 0, getMissing: Bool = false, playlistId: String? = nil,
                streamWithoutDownloading: Bool = false, streamingPlaylistId: String? = nil) {
        self.id = id
        self.name = name
        self.source = source
        self.by = by
        self.total = total
        self.have = have
        self.missing = missing
        self.queued = queued
        self.downloading = downloading
        self.done = done
        self.notFound = notFound
        self.getMissing = getMissing
        self.playlistId = playlistId
        self.streamWithoutDownloading = streamWithoutDownloading
        self.streamingPlaylistId = streamingPlaylistId
    }

    enum CodingKeys: String, CodingKey {
        case id, name, source, by, imageUrl, total, have, missing, queued, downloading, done, notFound, skipped, keepPlaylist
        case playlistId, playlistNote, getMissing, partial, gone, canRefresh, readUtc, matchedUtc, streamWithoutDownloading, streamingPlaylistId
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.string(.id) ?? ""
        name = c.string(.name) ?? ""
        source = c.string(.source) ?? ""
        by = c.string(.by)
        imageUrl = c.string(.imageUrl)
        total = c.int(.total) ?? 0
        have = c.int(.have) ?? 0
        missing = c.int(.missing) ?? 0
        queued = c.int(.queued) ?? 0
        downloading = c.int(.downloading) ?? 0
        done = c.int(.done) ?? 0
        notFound = c.int(.notFound) ?? 0
        skipped = c.int(.skipped) ?? 0
        keepPlaylist = c.bool(.keepPlaylist) ?? false
        playlistId = c.string(.playlistId)
        playlistNote = c.string(.playlistNote)
        getMissing = c.bool(.getMissing) ?? false
        partial = c.string(.partial)
        gone = c.bool(.gone) ?? false
        canRefresh = c.bool(.canRefresh) ?? false
        readUtc = c.string(.readUtc)
        matchedUtc = c.string(.matchedUtc)
        streamWithoutDownloading = c.bool(.streamWithoutDownloading) ?? false
        streamingPlaylistId = c.string(.streamingPlaylistId)
        language = decoder.serverLanguage
    }

    public var origin: ImportSource { .of(source) }
    /// How much of it the library has, 0 to 1.
    public var fraction: Double { total <= 0 ? 0 : min(1, max(0, Double(have + done) / Double(total))) }
    /// Songs being kept now: waiting their turn or downloading.
    public var coming: Int { queued + downloading }
    /// Songs on this server: there before, or kept since.
    public var onServer: Int { have + done }

    /// The server's note on why only part of the list came, in the language shown.
    public func partialLine() -> String? {
        partial.flatMap { ServerWords($0, language: language).spoken() }
    }

    /// The server's note on the list's playlist, in the language shown.
    public func playlistNoteLine() -> String? {
        playlistNote.flatMap { ServerWords($0, language: language).spoken() }
    }
}

/// Where one song of a list stands.
public enum ImportTrackState: String, Sendable, CaseIterable {
    case have, missing, queued, downloading, done, notFound, skipped, unknown = ""

    public static func of(_ text: String?) -> ImportTrackState {
        guard let text, let found = ImportTrackState(rawValue: text), found != .unknown else { return .unknown }
        return found
    }

    /// Can be asked for: it is not there and nothing is keeping it.
    public var askable: Bool { self == .missing || self == .notFound || self == .skipped }
}

public struct ImportTrack: Decodable, Sendable, Equatable {
    public var key = ""
    public var title = ""
    public var artist = ""
    public var album: String?
    public var seconds: Int?
    public var state = ""
    public var detail: String?
    public var libraryId: String?
    public var progress: Double?
    public var updatedUtc: String?
    /// The song's id in the list's playlist while the list plays from the web.
    public var songId: String?
    public var language = "en"

    public init(key: String = "", title: String = "", artist: String = "", state: String = "", detail: String? = nil, songId: String? = nil) {
        self.key = key
        self.title = title
        self.artist = artist
        self.state = state
        self.detail = detail
        self.songId = songId
    }

    enum CodingKeys: String, CodingKey { case key, title, artist, album, seconds, state, detail, libraryId, progress, updatedUtc, songId }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        key = c.string(.key) ?? ""
        title = c.string(.title) ?? ""
        artist = c.string(.artist) ?? ""
        album = c.string(.album)
        seconds = c.int(.seconds)
        state = c.string(.state) ?? ""
        detail = c.string(.detail)
        libraryId = c.string(.libraryId)
        progress = c.double(.progress)
        updatedUtc = c.string(.updatedUtc)
        songId = c.string(.songId)
        language = decoder.serverLanguage
    }

    public var stage: ImportTrackState { .of(state) }

    /// The server's detail, in the language shown; nil in another language.
    public func detailLine() -> String? {
        detail.flatMap { ServerWords($0, language: language).spoken() }
    }
}

public struct ImportListDetail: Decodable, Sendable, Equatable {
    public var list = ImportListSummary()
    public var tracks: [ImportTrack] = []

    public init(list: ImportListSummary = ImportListSummary(), tracks: [ImportTrack] = []) {
        self.list = list
        self.tracks = tracks
    }

    enum CodingKeys: String, CodingKey { case list, tracks }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        list = c.object(.list) ?? ImportListSummary()
        tracks = c.list(.tracks)
    }
}

/// What the trickle is doing for the signed-in user.
public enum TrickleState: String, Sendable, CaseIterable {
    case idle, running, paused, off, yielding, waitingForSoulseek, waitingForMusicDatabase, waitingForMornyeCheck, waitingForMornye
    case waitingForMusicFolder, savesOff
    case unknown = ""

    public static func of(_ text: String?) -> TrickleState {
        guard let text, let found = TrickleState(rawValue: text), found != .unknown else { return .unknown }
        return found
    }
}

public struct TrickleStatus: Decodable, Sendable, Equatable {
    public var state = ""
    /// The server's own words for its state, for a state this app does not know yet.
    public var label: String?
    public var nextUtc: String?
    public var perHour = 0
    public var queued = 0
    public var downloading = 0
    public var done = 0
    public var notFound = 0
    public var skipped = 0
    public var current: ImportTrack?
    public var recent: [ImportTrack] = []
    public var next: [ImportTrack] = []
    public var language = "en"

    public init(state: String = "", nextUtc: String? = nil, perHour: Int = 0, queued: Int = 0, done: Int = 0) {
        self.state = state
        self.nextUtc = nextUtc
        self.perHour = perHour
        self.queued = queued
        self.done = done
    }

    enum CodingKeys: String, CodingKey { case state, label, nextUtc, perHour, queued, downloading, done, notFound, skipped, current, recent, next }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        state = c.string(.state) ?? ""
        label = c.string(.label)
        nextUtc = c.string(.nextUtc)
        perHour = c.int(.perHour) ?? 0
        queued = c.int(.queued) ?? 0
        downloading = c.int(.downloading) ?? 0
        done = c.int(.done) ?? 0
        notFound = c.int(.notFound) ?? 0
        skipped = c.int(.skipped) ?? 0
        current = c.object(.current)
        recent = c.list(.recent)
        next = c.list(.next)
        language = decoder.serverLanguage
    }

    public var stage: TrickleState { .of(state) }
}

/// What one import action did, in the server's words and their language.
public struct ImportAnswer: Decodable, Sendable, Equatable {
    public var ok = false
    public var message = ""
    public var url: String?
    public var listId: String?
    public var count = 0
    /// The lists an import made or changed (version 3).
    public var listIds: [String] = []
    /// How many hours keeping what was asked takes, when the server can say.
    public var etaHours: Int?
    public var language = "en"

    public init(ok: Bool = false, message: String = "", url: String? = nil, listId: String? = nil, listIds: [String] = [],
                language: String = "en") {
        self.ok = ok
        self.message = message
        self.url = url
        self.listId = listId
        self.listIds = listIds
        self.language = language
    }

    enum CodingKeys: String, CodingKey { case ok, message, url, listId, count, listIds, etaHours }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = c.bool(.ok) ?? false
        message = c.string(.message) ?? ""
        url = c.string(.url)
        listId = c.string(.listId)
        count = c.int(.count) ?? 0
        listIds = c.list(.listIds)
        etaHours = c.int(.etaHours)
        language = decoder.serverLanguage
    }

    /// The answer's sentence with the language it is in.
    public var words: ServerWords { ServerWords(message, language: language) }

    /// An answer the app makes itself, in the language shown now.
    public static func app(ok: Bool, _ text: String, url: String? = nil) -> ImportAnswer {
        ImportAnswer(ok: ok, message: text, url: url, language: OctoStrings.shared.currentLocale.code)
    }
}

/// The actions importAction knows.
public enum ImportActions {
    public static let connect = "connect"
    public static let finish = "finish"
    public static let disconnect = "disconnect"
    public static let read = "read"
    public static let addLink = "addLink"
    public static let playlist = "playlist"
    public static let fetch = "fetch"
    public static let songs = "songs"
    public static let refresh = "refresh"
    public static let remove = "remove"
    public static let pause = "pause"
    public static let resume = "resume"
    public static let retry = "retry"
    public static let skip = "skip"
    public static let clear = "clear"
    /// One list plays from the web, or stops (`on`).
    public static let stream = "stream"
    /// Every matched list plays from the web (version 3).
    public static let streamAll = "streamAll"
    /// Keep copies of every matched list's songs not on this server, or stop (`on`, version 3).
    public static let fetchAll = "fetchAll"
}

/// The type a list file is sent as, by its name's ending.
public func importFileType(_ name: String) -> String {
    let ending = name.range(of: ".", options: .backwards).map { String(name[$0.upperBound...]).lowercased() } ?? ""
    switch ending {
    case "csv": return "text/csv"
    case "json": return "application/json"
    case "zip": return "application/zip"
    case "txt": return "text/plain"
    default: return "application/octet-stream"
    }
}

extension SubsonicClient {
    public func imports() async throws -> ImportOverview {
        try await heard("getImports", key: "imports", fallback: ImportOverview())
    }

    public func importList(_ id: String) async throws -> ImportListDetail {
        try await heard("getImport", [("id", id)], key: "import")
    }

    /// One import action, its parameters, and any song keys (the name repeats).
    public func importAction(_ action: String, _ params: [(String, String)] = [], keys: [String] = []) async throws -> ImportAnswer {
        try await heard("importAction", [("action", action)] + params + keys.map { ("key", $0) }, key: "importAction", fallback: ImportAnswer())
    }

    public func importServices() async throws -> ImportServices {
        try await heard("getImportServices", key: "importServices", fallback: ImportServices())
    }

    /// Sends a list file as a multipart form, its type by its name's ending.
    public func importFile(name: String, bytes: Data) async throws -> ImportAnswer {
        let boundary = "octo-" + UUID().uuidString
        var body = Data()
        let disposition = "Content-Disposition: form-data; name=\"file\"; filename=\"\(name.replacingOccurrences(of: "\"", with: "%22"))\""
        body.append(Data("--\(boundary)\r\n\(disposition)\r\nContent-Type: \(importFileType(name))\r\n\r\n".utf8))
        body.append(bytes)
        body.append(Data("\r\n--\(boundary)--\r\n".utf8))
        var request = request(url("importFile", [("name", name)]), timeout: 180)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        let (data, language) = try await exchangeHeard(request, endpoint: "importFile")
        return try Self.read(data, key: "importAction", fallback: ImportAnswer(), language: language)
    }

    /// Sends a typed or pasted list in a form body.
    public func importText(name: String, text: String) async throws -> ImportAnswer {
        let (data, language) = try await postFormHeard("importText", [("name", name), ("text", text)], timeout: 180)
        return try Self.read(data, key: "importAction", fallback: ImportAnswer(), language: language)
    }
}

// MARK: The loopback page that catches Spotify's answer

/// What a sign-in page sent the browser back with.
public struct LoopbackAnswer: Sendable, Equatable {
    public var code: String?
    public var state: String?
    public var error: String?

    public init(code: String?, state: String?, error: String?) {
        self.code = code
        self.state = state
        self.error = error
    }
}

/// The rules of the page on this device that catches a sign-in's answer.
public enum LoopbackRules {
    /// The host and path of a registered redirect a phone can catch: http, no port, a loopback
    /// address that is not called "localhost". Nil for any other.
    public static func usable(_ registered: String) -> (host: String, path: String)? {
        guard let parts = URLComponents(string: registered.trimmingCharacters(in: .whitespacesAndNewlines)),
              parts.scheme == "http", parts.port == nil, let host = parts.host, !host.isEmpty,
              host.lowercased() != "localhost"
        else { return nil }
        let bare = host.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        guard isLoopback(bare) else { return nil }
        return (host, parts.percentEncodedPath.isEmpty ? "/" : parts.percentEncodedPath)
    }

    static func isLoopback(_ host: String) -> Bool {
        if host == "::1" || host == "0:0:0:0:0:0:0:1" { return true }
        let parts = host.split(separator: ".")
        return parts.count == 4 && parts.allSatisfy { UInt8($0) != nil } && parts.first == "127"
    }

    /// The answer in a request target like /callback?code=a&state=b, or nil for any other address.
    public static func parse(_ target: String, path: String) -> LoopbackAnswer? {
        let at = target.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)
        guard String(at[0]) == path else { return nil }
        var values: [String: String] = [:]
        if at.count > 1 {
            for part in at[1].split(separator: "&") where !part.isEmpty {
                let pieces = part.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
                values[String(pieces[0])] = pieces.count > 1 ? decodeComponent(String(pieces[1])) : ""
            }
        }
        guard values["code"] != nil || values["error"] != nil else { return nil }
        return LoopbackAnswer(code: values["code"], state: values["state"], error: values["error"])
    }

    /// The whole HTTP answer for one browser request: the found answer, or nil for any other address.
    public static func respond(to requestLine: String, path: String) -> (answer: LoopbackAnswer?, response: Data) {
        let target = requestLine.split(separator: " ").dropFirst().first.map(String.init) ?? ""
        let found = parse(target, path: path)
        let body = Data((found == nil ? notHere : (found?.error != nil ? refused : done)).utf8)
        let status = found == nil ? "404 Not Found" : "200 OK"
        let head = "HTTP/1.1 \(status)\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        return (found, Data(head.utf8) + body)
    }

    static func page(_ title: String, _ text: String) -> String {
        let lang = OctoStrings.shared.currentLocale.code
        return "<!doctype html><html lang=\"\(lang)\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>\(title)</title><style>body{font:16px system-ui,sans-serif;background:#0d0f14;color:#e8e8ef;"
            + "display:grid;place-items:center;min-height:100vh;margin:0}main{max-width:26rem;padding:2rem}</style></head>"
            + "<body><main><h1>\(title)</h1><p>\(text)</p></main></body></html>"
    }

    static var done: String { page(OctoStrings.t("imports.loopback.done_title"), OctoStrings.t("imports.loopback.done_line")) }
    static var refused: String { page(OctoStrings.t("imports.loopback.refused_title"), OctoStrings.t("imports.loopback.refused_line")) }
    static var notHere: String { page(OctoStrings.t("imports.loopback.not_here_title"), OctoStrings.t("imports.loopback.not_here_line")) }
}

/// A page on this device catching a sign-in's answer, made by the app.
public protocol LoopbackCatcher: Sendable {
    /// The redirect to ask for: the registered one with this catcher's port added.
    var redirectUri: String { get }
    /// Waits for the browser to come back; nil when nothing came in time.
    func await(timeoutMs: Int) async -> LoopbackAnswer?
    func close()
}
