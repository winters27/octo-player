import Foundation
import OctoWords
import Observation

// Bring your music and imports as every Octo app shows them: a tile for each service, a
// heads-up sheet with TuneMyMusic's steps before its export page opens in the browser, then a
// wait for the file it saves, which comes back by a picker, a share or a paste; the Spotify
// sign-in; the lists, which play from the web; and keeping copies of what is not on this server.

public enum ImportText {
    public static var bringYourMusic: String { OctoStrings.t("action.import") }
    public static var bringMyMusic: String { OctoStrings.t("imports.bring_button") }
    public static var bringMore: String { OctoStrings.t("imports.bring_more") }
    public static var whereIsYourMusic: String { OctoStrings.t("imports.where_title") }
    public static var pickAnother: String { OctoStrings.t("imports.pick_another") }
    public static var chooseLine: String { OctoStrings.t("imports.choose_line") }
    public static var useDownloadedFile: String { OctoStrings.t("imports.use_downloaded_file") }
    public static var showStepsAgain: String { OctoStrings.t("imports.show_steps") }
    public static var openAgain: String { OctoStrings.t("imports.open_again") }
    public static var useAFile: String { OctoStrings.t("imports.use_a_file") }
    public static var pasteAList: String { OctoStrings.t("imports.paste_a_list") }
    public static var connectSpotifyKeepsUpdating: String { OctoStrings.t("imports.spotify.connect_keeps_updating") }
    public static var pastedListName: String { OctoStrings.t("imports.pasted_list") }
    public static var pasteLine: String { OctoStrings.t("imports.paste_line") }
    public static var waitingAnyLine: String { OctoStrings.t("imports.waiting_any_line") }
    public static var keepAsPlaylist: String { OctoStrings.t("imports.keep_as_playlist") }
    public static var removeList: String { OctoStrings.t("imports.remove_title") }
    /// How often to ask while something moves, and otherwise while the view is open.
    public static let busyPollMs = 3_000
    public static let idlePollMs = 20_000
}

/// The file types a list can come in, by name ending.
public let importFileEndings = ["txt", "csv", "zip", "json"]

/// Whether a file's name says it is a list Octo reads.
public func isImportFileName(_ name: String) -> Bool {
    guard let dot = name.range(of: ".", options: .backwards) else { return false }
    return importFileEndings.contains(String(name[dot.upperBound...]).lowercased())
}

/// What the server said once a file or text was read, and the lists it made.
public struct ImportSent: Sendable, Equatable {
    public var words: ServerWords
    public var listIds: [String]

    public init(words: ServerWords, listIds: [String] = []) {
        self.words = words
        self.listIds = listIds
    }
}

/// Where a Bring your music visit stands.
public indirect enum ImportStep: Sendable, Equatable {
    /// The grid of services.
    case choose
    /// Spotify on a server that can sign in to it: keep it updating, or use a file.
    case spotifyWays(ImportServiceLink)
    /// The steps on TuneMyMusic for a service, before its page opens; `from` is the step under
    /// the sheet and the one Not now goes back to. Never another heads-up.
    case headsUp(ImportServiceLink, from: ImportStep)
    /// The export page is open in the browser; the file comes back here.
    case waiting(ImportServiceLink?)
    /// A file or text on its way to the server.
    case sending(ImportServiceLink?, name: String)
    /// The server read it.
    case sent(ImportSent)

    /// The tile a step lights up, if any. Under the heads-up sheet it is the step below's.
    public var service: ImportServiceLink? {
        switch self {
        case .spotifyWays(let service): service
        case .headsUp(_, let from): from.service
        case .waiting(let service): service
        case .sending(let service, _): service
        default: nil
        }
    }

    /// The service whose steps the sheet shows, while it shows.
    public var headsUpService: ImportServiceLink? {
        if case .headsUp(let service, _) = self { return service }
        return nil
    }

    /// The step the page draws: under the heads-up sheet, the one it came from.
    public var under: ImportStep {
        if case .headsUp(_, let from) = self { return from }
        return self
    }
}

/// The only export pages Octo opens: https on tunemymusic.com or www.tunemymusic.com, with no
/// sign-in and the usual port. Answers the address as it will be opened, or nil.
public func tuneMyMusicUrl(_ url: String) -> String? {
    guard let parts = URLComponents(string: url.trimmingCharacters(in: .whitespacesAndNewlines)),
          parts.scheme?.lowercased() == "https", let host = parts.host?.lowercased(),
          host == "tunemymusic.com" || host == "www.tunemymusic.com",
          parts.user == nil, parts.password == nil, parts.port == nil || parts.port == 443
    else { return nil }
    var clean = parts
    clean.scheme = "https"
    clean.host = host
    clean.port = nil
    if clean.percentEncodedPath.isEmpty { clean.percentEncodedPath = "/" }
    return clean.url?.absoluteString
}

/// The waiting step's heading.
public func waitingTitle(_ service: ImportServiceLink?) -> String {
    guard let service else { return OctoStrings.t("imports.waiting_title_any") }
    return OctoStrings.t("imports.waiting_title", ["service": service.name])
}

/// What the person does on TuneMyMusic for this service, as the waiting card's line.
public func waitingLine(_ service: ImportServiceLink) -> String {
    OctoStrings.t("imports.ios.waiting_line", ["tile": service.shownTile])
}

/// Family facts the import view follows, for a family member; nil for anyone else.
public struct ImportFamily: Sendable, Equatable {
    /// Clean songs only: songs from the web never play for this account.
    public var cleanOnly: Bool
    /// The owner's name, when the server sends it.
    public var owner: String?
    public var addToLibrary: AddToLibrary
    /// A member the family manages, who asks the owner for what the server refuses.
    public var member: Bool

    public init(cleanOnly: Bool = false, owner: String? = nil, addToLibrary: AddToLibrary = .direct, member: Bool = true) {
        self.cleanOnly = cleanOnly
        self.owner = owner
        self.addToLibrary = addToLibrary
        self.member = member
    }

    /// The owner's name when it says something, else nil.
    public var ownerName: String? {
        let name = owner?.trimmingCharacters(in: .whitespacesAndNewlines)
        return name?.isEmpty == false ? name : nil
    }
}

extension ImportServiceLink {
    /// Whether a Spotify tile also offers the sign-in that keeps lists updating.
    public func offersSpotifySignIn(_ spotifyConnect: Bool) -> Bool { spotifyConnect && id == spotifyService }
}

/// One song's state, by whether its list plays from the web, in the words every surface uses.
public func trackStateLabel(_ state: ImportTrackState, streaming: Bool) -> String {
    switch (state, streaming) {
    case (.have, true): OctoStrings.t("imports.state.have.streaming")
    case (.have, false): OctoStrings.t("imports.state.have.not_streaming")
    case (.missing, true): OctoStrings.t("imports.state.missing.streaming")
    case (.missing, false): OctoStrings.t("imports.state.missing.not_streaming")
    case (.queued, true): OctoStrings.t("imports.state.queued.streaming")
    case (.queued, false): OctoStrings.t("imports.state.queued.not_streaming")
    case (.downloading, true): OctoStrings.t("imports.state.downloading.streaming")
    case (.downloading, false): OctoStrings.t("imports.state.downloading.not_streaming")
    case (.done, true): OctoStrings.t("imports.state.done.streaming")
    case (.done, false): OctoStrings.t("imports.state.done.not_streaming")
    case (.notFound, true): OctoStrings.t("imports.state.not_found.streaming")
    case (.notFound, false): OctoStrings.t("imports.state.not_found.not_streaming")
    case (.skipped, true): OctoStrings.t("imports.state.skipped.streaming")
    case (.skipped, false): OctoStrings.t("imports.state.skipped.not_streaming")
    case (.unknown, _): OctoStrings.t("imports.state.unknown")
    }
}

extension ImportListSummary {
    /// Whether this list's songs not on the server play from the web for this person.
    public func playsFromWeb(_ mode: OutsideMusic, cleanOnly: Bool) -> Bool {
        streamWithoutDownloading && mode.showsOutside && !cleanOnly
    }

    /// Where a list came from, and who made it when someone else did.
    public func originLine() -> String {
        let source: String? = switch origin {
        case .spotifyLiked, .spotifyPlaylist: "Spotify"
        case .link: OctoStrings.t("imports.origin_link")
        case .file: OctoStrings.t("imports.origin_file")
        case .unknown: nil
        }
        let maker = by.map { OctoStrings.t("imports.origin.by", ["name": $0]) }
        let gone = gone ? OctoStrings.t("imports.origin.gone") : nil
        return [source, maker, gone].compactMap { $0 }.joined(separator: OctoStrings.t("imports.count.separator"))
    }

    /// The list's counts: what is on this server, what plays from the web or is not here yet,
    /// what is being kept, and what has no copy, each count grouped for the language shown.
    public func countsLine(web: Bool) -> String {
        let n = { (value: Int) in formatCount(value) }
        let webCount = missing + notFound
        if total > 0 && onServer == total { return OctoStrings.t("imports.count.all", ["total": n(total)]) }
        var parts: [String]
        if web {
            parts = [OctoStrings.t("imports.count.streaming", ["onServer": n(onServer)])]
            if webCount > 0 { parts.append(OctoStrings.t("imports.count.web", ["web": n(webCount)])) }
            if coming > 0 { parts.append(OctoStrings.t("imports.count.keeping", ["keeping": n(coming)])) }
        } else {
            parts = [OctoStrings.t("imports.count.not_streaming", ["onServer": n(onServer), "total": n(total)])]
            if missing > 0 { parts.append(OctoStrings.t("imports.count.not_here", ["notHere": n(missing)])) }
            if coming > 0 { parts.append(OctoStrings.t("imports.count.keeping", ["keeping": n(coming)])) }
            if notFound > 0 { parts.append(OctoStrings.t("imports.count.no_copy", ["notFound": n(notFound)])) }
        }
        return parts.joined(separator: OctoStrings.t("imports.count.separator"))
    }

    /// What goes and what stays when the list is removed.
    public func removeLine() -> String {
        switch (getMissing, playlistId != nil) {
        case (false, false): OctoStrings.t("imports.remove_line", ["list": name])
        case (true, false): OctoStrings.t("imports.remove.line_keeping", ["list": name])
        case (false, true): OctoStrings.t("imports.remove_line_playlist", ["list": name])
        case (true, true): OctoStrings.t("imports.remove.line_keeping_playlist", ["list": name])
        }
    }
}

/// How long keeping takes, as words: hours under two days, else whole days rounded up.
public func etaWords(_ hours: Int) -> String {
    let shown = max(1, hours)
    if shown < 48 { return OctoStrings.pGrouped("imports.time.hours", count: shown) }
    return OctoStrings.pGrouped("imports.time.days", count: (shown + 23) / 24)
}

extension SpotifyStatus {
    /// The account's line: who is connected and until when, or what to do first.
    public func line(zone: TimeZone = .current) -> String {
        if !configured { return OctoStrings.t("imports.spotify.no_client_id") }
        if let redirectProblem {
            return ServerWords(redirectProblem, language: language).shown("imports.spotify.redirect_problem")
        }
        if let problem { return ServerWords(problem, language: language).shown("imports.spotify.problem") }
        if connected {
            if let endsUtc, let ms = epochMs(endsUtc) {
                let day = formatDay(Date(timeIntervalSince1970: Double(ms) / 1_000), zone: zone)
                return OctoStrings.t("imports.spotify.ends", ["date": day])
            }
            return OctoStrings.t("imports.spotify.connected_line")
        }
        return OctoStrings.t("imports.spotify.connect_line")
    }

    public func title() -> String {
        if connected {
            guard let account, !account.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                return OctoStrings.t("imports.spotify.connected_unnamed")
            }
            return OctoStrings.t("imports.spotify.connected_as", ["account": account])
        }
        if problem != nil { return OctoStrings.t("imports.spotify.sign_in_again") }
        return OctoStrings.t("imports.spotify.not_connected")
    }
}

extension TrickleStatus {
    /// What keeping copies is doing, as a heading. A state this app does not know yet reads as
    /// the server's own words when they are in the language shown, or as work while songs wait,
    /// never as nothing to keep.
    public func title() -> String {
        switch stage {
        case .idle: return OctoStrings.t("imports.ios.trickle.idle")
        case .unknown:
            if let words = label.flatMap({ ServerWords($0, language: language).spoken() }),
               !words.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return words
            }
            return queued > 0 || downloading > 0 ? OctoStrings.t("imports.trickle.working") : OctoStrings.t("imports.ios.trickle.idle")
        case .running: return downloading > 0 ? OctoStrings.t("imports.trickle.keeping") : OctoStrings.t("imports.trickle.next_turn")
        case .paused: return OctoStrings.t("imports.trickle.paused")
        case .off: return OctoStrings.t("imports.trickle.off")
        case .yielding: return OctoStrings.t("imports.trickle.yielding")
        case .waitingForSoulseek: return OctoStrings.t("imports.trickle.soulseek")
        case .waitingForMusicDatabase: return OctoStrings.t("imports.trickle.musicbrainz")
        case .waitingForMornyeCheck: return OctoStrings.t("imports.trickle.mornye_check")
        case .waitingForMornye: return OctoStrings.t("imports.trickle.mornye")
        case .waitingForMusicFolder: return OctoStrings.t("imports.trickle.music_folder")
        case .savesOff: return OctoStrings.t("imports.trickle.saves_off")
        }
    }

    /// The line under the heading: why it waits (when it does), the pace, when the next song
    /// starts, and the counts, each its own sentence.
    public func line(zone: TimeZone = .current) -> String {
        var parts: [String] = []
        switch stage {
        case .yielding: parts.append(OctoStrings.t("imports.trickle.yielding_line"))
        case .waitingForSoulseek: parts.append(OctoStrings.t("imports.trickle.soulseek_line"))
        case .waitingForMornyeCheck: parts.append(OctoStrings.t("imports.trickle.mornye_check_line"))
        case .waitingForMornye: parts.append(OctoStrings.t("imports.trickle.mornye_line"))
        case .waitingForMusicDatabase: parts.append(OctoStrings.t("imports.trickle.musicbrainz_line"))
        case .waitingForMusicFolder: parts.append(OctoStrings.t("imports.trickle.waiting_music_folder_line"))
        default: break
        }
        if stage == .off {
            parts.append(OctoStrings.t("imports.trickle.off_line"))
        } else if stage != .savesOff {
            parts.append(OctoStrings.pGrouped("imports.trickle.pace", count: perHour))
        }
        if stage == .running, downloading == 0, let nextUtc, let ms = epochMs(nextUtc) {
            parts.append(OctoStrings.t("imports.trickle.next_at", ["time": formatClock(Date(timeIntervalSince1970: Double(ms) / 1_000), zone: zone)]))
        }
        let n = { (value: Int) in formatCount(value) }
        var tally: [String] = []
        if queued > 0 { tally.append(OctoStrings.t("imports.tally.waiting", ["count": n(queued)])) }
        if downloading > 0 { tally.append(OctoStrings.t("imports.trickle.tally_keeping", ["count": n(downloading)])) }
        if done > 0 { tally.append(OctoStrings.t("imports.trickle.tally_kept", ["count": n(done)])) }
        if notFound > 0 { tally.append(OctoStrings.t("imports.trickle.tally_no_copy", ["count": n(notFound)])) }
        if skipped > 0 { tally.append(OctoStrings.t("imports.tally.skipped", ["count": n(skipped)])) }
        if !tally.isEmpty { parts.append(tally.joined(separator: ", ") + ".") }
        return parts.joined(separator: " ")
    }

    /// The next songs as shown: while every one waits for MusicBrainz the heading says so once,
    /// so their rows leave out the same words.
    public var shownNext: [ImportTrack] {
        guard stage == .waitingForMusicDatabase else { return next }
        return next.map { track in
            var shown = track
            shown.detail = nil
            return shown
        }
    }
}

/// The Spotify sign-in from an app. Spotify sends the browser back to a page on this device,
/// which catches its answer, and the server, which holds the PKCE secret, finishes it. A server
/// whose redirect is its own https address finishes it by itself, and the app only opens the page.
public func signInToSpotify(_ client: SubsonicClient, open: @Sendable (String) async -> Void,
                            catcher: @Sendable (_ host: String, _ path: String) async -> (any LoopbackCatcher)?,
                            timeoutMs: Int = 10 * 60_000) async throws -> ImportAnswer {
    let spotify = try await client.imports().spotify
    if !spotify.configured || spotify.redirectProblem != nil { return .app(ok: false, spotify.line()) }
    if spotify.octoFinishes {
        let start = try await client.importAction(ImportActions.connect)
        if let url = start.url { await open(url) }
        return start.ok ? .app(ok: true, OctoStrings.t("imports.spotify.allow_finishes_itself")) : start
    }
    guard let (host, path) = LoopbackRules.usable(spotify.redirectUri), let catcher = await catcher(host, path) else {
        return .app(ok: false, OctoStrings.t("imports.spotify.loopback_only"))
    }
    defer { catcher.close() }
    let start = try await client.importAction(ImportActions.connect, [("redirect", catcher.redirectUri)])
    guard start.ok, let url = start.url else { return start }
    await open(url)
    let back = await catcher.await(timeoutMs: timeoutMs)
    try Task.checkCancellation()
    guard let back else { return .app(ok: false, OctoStrings.t("imports.spotify.no_answer")) }
    if back.error == "access_denied" { return .app(ok: false, OctoStrings.t("imports.spotify.denied")) }
    if let error = back.error { return .app(ok: false, OctoStrings.t("imports.spotify.error", ["error": error])) }
    return try await client.importAction(ImportActions.finish, [("code", back.code ?? ""), ("state", back.state ?? "")])
}

/// A list another app shared to Octo: a file to read, or text that is the list itself.
public enum SharedImport: Sendable, Equatable {
    case file(ImportFileRead, name: String?, type: String?)
    case text(String, name: String?)
}

/// A file read for Bring your music: its bytes, or why it could not be.
public enum ImportFileRead: Sendable, Equatable {
    case bytes(Data)
    case tooBig
    case unreadable
}

/// The share types Bring your music takes, and the picker's.
public let importShareTypes: Set<String> = ["text/plain", "text/csv", "text/comma-separated-values"]
public let importPickTypes = ["text/plain", "text/csv", "text/comma-separated-values", "application/zip", "application/json"]

/// What shared text hands Bring your music, or nil when it is not a list: blank text is not, and
/// the subject (trimmed) names it.
public func sharedText(_ text: String?, subject: String?) -> SharedImport? {
    guard let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
    let name = subject?.trimmingCharacters(in: .whitespacesAndNewlines)
    return .text(text, name: name?.isEmpty == false ? name : nil)
}

/// A name for a picked or shared file that the server reads by its ending: its own name when
/// that has one Octo knows, else one from its type.
public func importFileName(_ shown: String?, type: String?) -> String {
    let name = shown?.trimmingCharacters(in: .whitespacesAndNewlines)
    if let name, !name.isEmpty, isImportFileName(name) { return name }
    let kind = type?.split(separator: ";").first?.trimmingCharacters(in: .whitespaces).lowercased()
    let ending = switch kind {
    case "text/csv", "text/comma-separated-values": "csv"
    case "application/zip": "zip"
    case "application/json": "json"
    default: "txt"
    }
    return "\((name?.isEmpty == false ? name : nil) ?? OctoStrings.t("imports.shared_list_name")).\(ending)"
}

/// The Bring your music view's state for the server in use: the overview, the services and
/// where a visit stands, the list opened, the last thing said, and the Spotify sign-in while it
/// waits for the browser. The server does the work; this asks it, every few seconds while the
/// view is open and something moves.
@MainActor
@Observable
public final class ImportModel {
    public private(set) var overview: ImportOverview?
    /// The services, on a server that lists them (octoImports version 2); nil on an older one.
    public private(set) var services: ImportServices?
    public private(set) var step: ImportStep = .choose
    public private(set) var problem: Said?
    public private(set) var openId: String?
    public private(set) var detail: ImportListDetail?
    /// The last thing said about what was asked, rendered when shown.
    public private(set) var said: Said?
    public private(set) var working = false
    public private(set) var signingIn = false
    /// Whether the server has version 3 (Play from the web for every list, keeping in bulk,
    /// totals); nil until asked.
    public private(set) var streamsKnown: Bool?

    @ObservationIgnored private let client: @MainActor () -> SubsonicClient?
    @ObservationIgnored private let openUrl: @MainActor (String) -> Void
    @ObservationIgnored private let catcher: @Sendable (String, String) async -> (any LoopbackCatcher)?
    @ObservationIgnored private let outside: @MainActor () -> OutsideMusic
    @ObservationIgnored private let family: @MainActor () -> ImportFamily?
    @ObservationIgnored private let busyPollMs: Int
    @ObservationIgnored private let idlePollMs: Int
    @ObservationIgnored private var filesKnown: Bool?
    @ObservationIgnored private var restoring: String?
    @ObservationIgnored private var watching: Task<Void, Never>?
    @ObservationIgnored private var signIn: Task<Void, Never>?
    @ObservationIgnored private var signInToken = 0

    public init(client: @escaping @MainActor () -> SubsonicClient?, openUrl: @escaping @MainActor (String) -> Void = { _ in },
                catcher: @escaping @Sendable (String, String) async -> (any LoopbackCatcher)? = { _, _ in nil },
                outside: @escaping @MainActor () -> OutsideMusic = { .unreported },
                family: @escaping @MainActor () -> ImportFamily? = { nil },
                busyPollMs: Int = ImportText.busyPollMs, idlePollMs: Int = ImportText.idlePollMs) {
        self.client = client
        self.openUrl = openUrl
        self.catcher = catcher
        self.outside = outside
        self.family = family
        self.busyPollMs = busyPollMs
        self.idlePollMs = idlePollMs
    }

    /// What songs found online may do on this server.
    public var mode: OutsideMusic { outside() }
    /// The family facts for this account, nil outside a family.
    public var familyFacts: ImportFamily? { family() }
    /// Songs from the web never play for this account.
    public var cleanOnly: Bool { family()?.cleanOnly == true }
    /// The version 3 cards and switches show.
    public var streams: Bool { streamsKnown == true }

    /// The Keep copies here card, when it shows.
    public var keepCard: KeepCard? {
        guard let overview else { return nil }
        return OctoKit.keepCard(overview, mode: mode, family: family(), streams: streams)
    }

    /// The Play them now card, when it shows.
    public var webCard: WebCard? {
        guard let overview else { return nil }
        return OctoKit.webCard(overview, mode: mode, family: family(), streams: streams)
    }

    /// The result card while the step is Sent.
    public var result: ImportResult? {
        guard case .sent(let sent) = step.under else { return nil }
        return importResult(sent, overview: overview, mode: mode, family: family(), streams: streams)
    }

    /// The steps for the service the heads-up sheet shows.
    public var guide: ImportGuide? { step.headsUpService.map { ImportGuide($0) } }

    /// The id of the service whose file the page waits for, kept by the view so a wait survives
    /// the app being closed in the background.
    public var waitingServiceId: String? {
        if case .waiting(let service?) = step.under { return service.id }
        return nil
    }

    /// While the page shows: read now, then again soon while anything moves.
    public func watch() {
        if let watching, !watching.isCancelled { return }
        watching = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                await self.refresh()
                let wait = self.overview?.moving == true || self.signingIn ? self.busyPollMs : self.idlePollMs
                try? await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000)
            }
        }
    }

    public func stop() {
        watching?.cancel()
        watching = nil
    }

    /// Another server: nothing of this one's stays.
    public func forget() {
        stop()
        signInToken += 1
        signIn?.cancel()
        signIn = nil
        signingIn = false
        overview = nil
        services = nil
        filesKnown = nil
        streamsKnown = nil
        restoring = nil
        step = .choose
        problem = nil
        openId = nil
        detail = nil
        said = nil
    }

    public func refresh() async {
        guard let client = client() else { return }
        do {
            overview = try await client.imports()
            problem = nil
            await readServices(client)
        } catch is CancellationError {
            return
        } catch {
            if SubsonicError(error).isUnreachable {
                problem = .key("imports.unreachable")
            } else if overview == nil {
                problem = .key("imports.no_imports_yet")
            } else {
                problem = .failure(error, fallback: "imports.read_failed")
            }
        }
        guard let id = openId else { return }
        if let read = try? await client.importList(id), openId == id { detail = read }
    }

    /// The services and version 3, once the server says it has them. Asked once a server; a
    /// server that could not say is asked again next time.
    private func readServices(_ client: SubsonicClient) async {
        if filesKnown == nil { filesKnown = await client.supportsIfKnown(octoImports, version: octoImportsFiles) }
        if streamsKnown == nil { streamsKnown = await client.supportsIfKnown(octoImports, version: octoImportsStreams) }
        guard filesKnown == true, services == nil else { return }
        services = try? await client.importServices()
        resumeWaiting()
    }

    /// A wait the view kept from before the app was closed: back to waiting for that service's
    /// file, once the services are read, if nothing else has started meanwhile.
    public func restoreWaiting(_ serviceId: String) {
        guard !serviceId.isEmpty else { return }
        restoring = serviceId
        resumeWaiting()
    }

    private func resumeWaiting() {
        guard let id = restoring, let found = services?.services.first(where: { $0.id == id }) else { return }
        restoring = nil
        if step == .choose { step = .waiting(found) }
    }

    /// A service's tile tapped. Spotify, when the server can sign in to it, first offers that;
    /// every other tap shows the steps first and opens nothing.
    public func choose(_ service: ImportServiceLink) {
        if case .sending = step { return }
        said = nil
        if service.offersSpotifySignIn(services?.spotifyConnect == true) {
            step = .spotifyWays(service)
            return
        }
        showSteps(service)
    }

    /// The heads-up sheet for a service, over the step the page shows. An export link that is not
    /// TuneMyMusic's is refused at the tap.
    public func showSteps(_ service: ImportServiceLink) {
        if case .sending = step { return }
        guard tuneMyMusicUrl(service.exportUrl) != nil else {
            said = .key("imports.not_tunemymusic")
            step = step.under
            return
        }
        said = nil
        step = .headsUp(service, from: step.under)
    }

    /// Open TuneMyMusic on the heads-up sheet: its export page opens, and the page waits for the file.
    public func confirmOpen() {
        guard case .headsUp(let service, _) = step else { return }
        openExport(service)
    }

    /// Not now, the scrim or Back on the heads-up sheet: the step under it again.
    public func dismissHeadsUp() {
        guard case .headsUp(_, let from) = step else { return }
        step = from
    }

    /// Opens the service's export page on TuneMyMusic and waits for the file. Any other address is refused.
    public func openExport(_ service: ImportServiceLink) {
        guard let url = tuneMyMusicUrl(service.exportUrl) else {
            said = .key("imports.not_tunemymusic")
            step = .choose
            return
        }
        openUrl(url)
        step = .waiting(service)
    }

    /// Waits for a file with no service picked: one saved earlier.
    public func useAFile() {
        if case .sending = step { return }
        said = nil
        step = .waiting(nil)
    }

    /// The Spotify sign-in from the Spotify tile; its lists keep updating.
    public func connectSpotify() {
        step = .choose
        connect()
    }

    public func backToServices() {
        if case .sending = step { return }
        step = .choose
    }

    /// Sends a list file to the server. A refused file leaves the wait open to try another.
    public func sendFile(name: String, bytes: Data) {
        let refused: Said? = if !isImportFileName(name) {
            .key("imports.not_a_list_file")
        } else if bytes.isEmpty {
            .key("imports.file_empty")
        } else if Int64(bytes.count) > importFileMaxBytes {
            .key("imports.file_too_big")
        } else {
            nil
        }
        if let refused {
            said = refused
            return
        }
        send(name) { try await $0.importFile(name: name, bytes: bytes) }
    }

    /// Sends a typed or pasted list to the server.
    public func sendText(_ text: String, name: String? = nil) {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        let given = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let called = given.isEmpty ? ImportText.pastedListName : given
        send(called) { try await $0.importText(name: called, text: text) }
    }

    /// Something that went wrong before a file could be sent.
    public func tell(_ words: Said) { said = words }

    private func send(_ name: String, _ call: @escaping (SubsonicClient) async throws -> ImportAnswer) {
        guard let client = client() else { return }
        if case .sending = step { return }
        let waiting = step.service
        step = .sending(waiting, name: name)
        said = nil
        Task {
            do {
                let answer = try await call(client)
                if answer.ok {
                    await refresh()
                    step = .sent(ImportSent(words: answer.words, listIds: answer.listIds))
                    return
                }
                said = .server(answer.words, fallback: "imports.not_read_file")
                step = .waiting(waiting)
            } catch {
                said = Self.failure(error, fallback: "imports.send_failed")
                step = .waiting(waiting)
            }
            await refresh()
        }
    }

    /// Opens Spotify in the browser and waits for its answer on this device.
    public func connect() {
        guard let client = client(), !signingIn else { return }
        signInToken += 1
        let token = signInToken
        signingIn = true
        said = .key("imports.spotify.allow_in_browser")
        let open = openUrl
        let catcher = catcher
        signIn = Task { [weak self] in
            let words: Said?
            do {
                let answer = try await signInToSpotify(client, open: { url in await MainActor.run { open(url) } }, catcher: catcher)
                words = .server(answer.words, fallback: answer.ok ? "imports.spotify.connected_line" : "imports.spotify.failed")
            } catch is CancellationError {
                words = nil
            } catch {
                words = Self.failure(error, fallback: "imports.spotify.failed")
            }
            guard let self, self.signInToken == token else { return }
            if let words { self.said = words }
            self.signingIn = false
            self.signIn = nil
            await self.refresh()
        }
    }

    public func cancelSignIn() {
        signInToken += 1
        signIn?.cancel()
        signIn = nil
        signingIn = false
        said = nil
    }

    public func disconnect() { act(ImportActions.disconnect) }
    public func readAgain() { act(ImportActions.read) }
    public func keepPlaylist(_ id: String, on: Bool) { act(ImportActions.playlist, [("id", id), ("on", on ? "true" : "false")]) }
    /// One list keeps copies of its songs not on this server, or stops.
    public func keepCopies(_ id: String, on: Bool) { act(ImportActions.fetch, [("id", id), ("on", on ? "true" : "false")]) }
    /// One list plays its songs not on this server from the web, or stops.
    public func playFromWeb(_ id: String, on: Bool) { act(ImportActions.stream, [("id", id), ("on", on ? "true" : "false")]) }
    /// Every matched list plays from the web: Play them now.
    public func playAllFromWeb() { act(ImportActions.streamAll) }
    /// Keep all, and Ask the approver: every matched list keeps copies (the server asks first when it must).
    public func keepAll() { act(ImportActions.fetchAll, [("on", "true")]) }
    /// Stop keeping: every list stops, waiting songs are taken back and a waiting ask is withdrawn.
    public func stopKeeping() { act(ImportActions.fetchAll, [("on", "false")]) }
    public func getSongs(_ id: String, keys: [String]) { act(ImportActions.songs, [("id", id)], keys: keys) }
    public func readList(_ id: String) { act(ImportActions.refresh, [("id", id)]) }
    public func pause() { act(ImportActions.pause) }
    public func resume() { act(ImportActions.resume) }
    public func retry(_ keys: [String] = []) { act(ImportActions.retry, keys: keys) }
    public func skip(_ key: String) { act(ImportActions.skip, keys: [key]) }
    public func clearFinished() { act(ImportActions.clear) }

    public func remove(_ id: String) {
        if openId == id { close() }
        act(ImportActions.remove, [("id", id)])
    }

    /// A public playlist or album by its link; the new list opens.
    public func addLink(_ url: String) {
        act(ImportActions.addLink, [("url", url.trimmingCharacters(in: .whitespacesAndNewlines))]) { [weak self] answer in
            if let id = answer.listId { self?.open(id) }
        }
    }

    public func open(_ id: String) {
        if openId != id { detail = nil }
        openId = id
        Task { await refresh() }
    }

    public func close() {
        openId = nil
        detail = nil
    }

    private func act(_ action: String, _ params: [(String, String)] = [], keys: [String] = [], then: (@MainActor (ImportAnswer) -> Void)? = nil) {
        guard let client = client() else { return }
        Task {
            working = true
            do {
                let answer = try await client.importAction(action, params, keys: keys)
                said = .server(answer.words, fallback: answer.ok ? "imports.done" : "imports.answer.failed")
                if answer.ok { then?(answer) }
            } catch {
                said = Self.failure(error, fallback: "imports.answer.failed")
            }
            working = false
            await refresh()
        }
    }

    /// An error in words: the app's own when the server cannot be reached, else the server's
    /// when they are in the language shown.
    static func failure(_ error: Error, fallback: String) -> Said {
        SubsonicError(error).isUnreachable ? .key("imports.unreachable") : .failure(error, fallback: fallback)
    }
}
