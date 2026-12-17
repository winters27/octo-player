import Foundation
import OctoWords
import Observation

/// The outside songs and albums the account saved: hearted songs found online, kept as links
/// that play from the source.
public struct SavedOutside: Sendable, Equatable {
    public var songs: [Song] = []
    public var albums: [Album] = []

    public init(songs: [Song] = [], albums: [Album] = []) {
        self.songs = songs
        self.albums = albums
    }

    public var isEmpty: Bool { songs.isEmpty && albums.isEmpty }
}

/// The parts of the Family view, in the order every app shows them: a manager's requests waiting
/// and members first, then a member's Getting started, plan, requests, saved songs, devices, the
/// login for other apps, and leaving.
public enum FamilySection: CaseIterable, Sendable {
    case inbox, members, start, plan, requests, saved, devices, login, leave

    public var title: String {
        switch self {
        case .inbox: FamilyText.requestsWaiting
        case .members: FamilyText.members
        case .start: FamilyText.gettingStarted
        case .plan: FamilyText.myPlan
        case .requests: FamilyText.requests
        case .saved: FamilyText.saved
        case .devices: FamilyText.devices
        case .login: FamilyText.useInAnotherApp
        case .leave: FamilyText.leaveTheFamily
        }
    }
}

/// Taking a member out of the family: who, what becomes of their songs and their account, the
/// name typed to confirm, and how the call goes. While it runs the sheet stays.
public struct RemoveSheet: Sendable, Equatable {
    public var member: FamilyMember
    public var files: MemberFiles = .keep
    public var keepAccount = false
    public var typed = ""
    public var working = false
    public var error: Said?
    /// The refusal was one a second try may get past (the server busy or out of reach).
    public var retry = false

    public init(member: FamilyMember) { self.member = member }

    public var name: String { shownName(displayName: member.displayName, username: member.username) }
    public var confirmed: Bool { confirmsName(typed, member.username) }
}

/// Leaving the family: the username typed to confirm, and how the call goes.
public struct LeaveSheet: Sendable, Equatable {
    public var typed = ""
    public var working = false
    public var error: Said?
    public var retry = false

    public init() {}
}

/// This account left the family on a server: which one, captured when leaving started, and its
/// address as people read it.
public struct LeftFamily: Sendable, Equatable {
    public let serverId: String
    public let host: String

    public init(serverId: String, host: String) {
        self.serverId = serverId
        self.host = host
    }
}

@MainActor
private final class ModelBox {
    weak var model: FamilyModel?
}

/// How often the open view reads the server again.
public let familyPollMs = 30_000

/// How often the open view reads again while a member is being removed.
public let familyRemovingPollMs = 5_000

/// The Family view's state for the server in use. It is there only while the server lists
/// octoFamily (`supported`); everything else waits on the server, which decides.
@MainActor
@Observable
public final class FamilyModel {
    /// "Sign in on another device": the QR code and the device asking.
    public let handOver: HandOverSource

    /// The member's one login, for the Use Octo in another app card; nil until read, and for
    /// accounts the family does not manage.
    public private(set) var login: FamilyLogin?
    public private(set) var info: FamilyInfo?
    /// Why the server could not be read, kept to be worded in the language of the moment.
    public private(set) var problemWords: Said?
    /// The account's own requests, newest first as the server lists them.
    public private(set) var requests: [FamilyRequest] = []
    /// Every member's waiting requests, for a manager who approves.
    public private(set) var inbox: [FamilyRequest] = []
    public private(set) var devices: [FamilyDevice] = []
    public private(set) var saved = SavedOutside()
    /// What the server said about the last thing asked, kept to be worded when shown.
    public private(set) var saidWords: Said?
    public private(set) var working = false
    /// A new member's invite, shown as a QR code with a way to copy it, until closed.
    public private(set) var invite: InviteSheet?
    /// The Remove sheet, while it is open.
    public private(set) var removal: RemoveSheet?
    /// The Leave sheet, while it is open.
    public private(set) var leaving: LeaveSheet?
    /// Set once this account left the family; the app then takes the server off this device.
    public private(set) var left: LeftFamily?

    @ObservationIgnored private let client: @MainActor () -> SubsonicClient?
    @ObservationIgnored private let supported: @MainActor () -> Bool
    @ObservationIgnored private let answered: @MainActor (FamilyRequest) -> Void
    @ObservationIgnored private let account: @MainActor () -> String?
    @ObservationIgnored private let mainAddress: @MainActor () -> URL?
    @ObservationIgnored private let pollMs: Int
    @ObservationIgnored private var watching: Task<Void, Never>?
    /// Members added here who may not listen away from home: their sheets offer only the home link.
    @ObservationIgnored private var keptHome: Set<String> = []

    public init(client: @escaping @MainActor () -> SubsonicClient?, supported: @escaping @MainActor () -> Bool,
                mainAddress: @escaping @MainActor () -> URL? = { nil }, account: @escaping @MainActor () -> String? = { nil },
                answered: @escaping @MainActor (FamilyRequest) -> Void = { _ in }, pollMs: Int = familyPollMs,
                clock: @escaping @MainActor () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1_000) }, tickMs: Int = 250,
                askEveryMs: Int = 2_000, newKey: @escaping () -> String = HandOverBox.newKey) {
        self.client = client
        self.supported = supported
        self.answered = answered
        self.account = account
        self.mainAddress = mainAddress
        self.pollMs = pollMs
        let box = ModelBox()
        handOver = HandOverSource(client: client, displayName: { box.model?.info?.me.displayName ?? "" }, mainAddress: mainAddress,
                                  clock: clock, tickMs: tickMs, askEveryMs: askEveryMs, newKey: newKey)
        box.model = self
    }

    public var available: Bool { supported() }
    public var me: FamilyMe? { info?.me }
    public var manages: Bool { info?.manager != nil }
    public var approves: Bool { info?.me.abilities.approveRequests == true }
    /// This device, as the server lists it, once read.
    public var thisDevice: FamilyDevice? { devices.first { $0.current } }
    /// Who picks this device's audio quality; nil until read.
    public var deviceMode: QualityFollows? { thisDevice?.quality }
    /// What the server said about the last thing asked, in the language of the moment.
    public var said: String? { saidWords?.text() }
    /// Why the server could not be read, in the language of the moment.
    public var problem: String? { problemWords?.text() }
    /// Whether this account may leave from here.
    public var mayLeave: Bool { me?.mayLeave == true }

    /// The Getting started checklist for this account, or nil when it shows none.
    public func gettingStarted(hidden: Bool, surface: StartSurface = .app) -> GettingStarted? {
        guard let me else { return nil }
        return OctoKit.gettingStarted(me: me, devices: devices, hidden: hidden, surface: surface)
    }

    /// The sections this account sees, in the shared order.
    public func sections(_ start: GettingStarted? = nil) -> [FamilySection] {
        FamilySection.allCases.filter { section in
            switch section {
            case .inbox: approves
            case .members: manages
            case .start: start != nil
            case .login: login != nil
            case .leave: mayLeave
            default: true
            }
        }
    }

    /// Whether this account may take `member` out of the family.
    public func mayRemove(_ member: FamilyMember) -> Bool { OctoKit.mayRemove(me: me, member: member) }

    /// While the view shows: read now, then again now and then.
    public func watch() {
        if let watching, !watching.isCancelled { return }
        let every = pollMs
        watching = Task { [weak self] in
            while !Task.isCancelled {
                await self?.refresh()
                let removing = self?.info?.manager?.members.contains { $0.removing } == true
                try? await Task.sleep(nanoseconds: UInt64(removing ? min(every, familyRemovingPollMs) : every) * 1_000_000)
            }
        }
    }

    public func stop() {
        watching?.cancel()
        watching = nil
    }

    /// Another server or account: nothing of this one's stays.
    public func forget() {
        stop()
        info = nil
        problemWords = nil
        requests = []
        inbox = []
        devices = []
        saved = SavedOutside()
        login = nil
        handOver.close()
        saidWords = nil
        invite = nil
        removal = nil
        leaving = nil
    }

    /// Reads the account's abilities only, for the parts of the app that follow it. Nil without
    /// a family.
    public func plan() async -> FamilyMe? {
        guard supported() else { return nil }
        if let info { return info.me }
        guard let client = client(), let read = try? await client.family() else { return nil }
        info = read
        if let found = try? await client.familyDevices() { devices = found }
        return read.me
    }

    public func refresh() async {
        guard let client = client() else { return }
        guard supported() else {
            forget()
            return
        }
        do {
            let read = try await client.family()
            info = read
            problemWords = nil
            let approves = read.me.abilities.approveRequests
            async let mine = client.familyRequests()
            async let mineDevices = client.familyDevices()
            async let waiting = Self.waiting(client, approves)
            async let starred = try? client.starred()
            async let own = try? client.familyLogin()
            requests = try await mine
            devices = try await mineDevices
            inbox = try await waiting
            if let found = await starred {
                saved = SavedOutside(songs: found.song.filter(\.isExternal), albums: found.album.filter(\.isExternal))
            }
            login = await own
        } catch is CancellationError {
            return
        } catch {
            problemWords = Self.readProblemWords(error)
        }
    }

    private static func waiting(_ client: SubsonicClient, _ approves: Bool) async throws -> [FamilyRequest] {
        approves ? try await client.familyRequests(all: true, state: .pending) : []
    }

    /// Words the app made just now, kept with their language so they give way to the fallback
    /// once the language changes.
    static func appWords(_ text: String, fallback: String) -> Said {
        .server(ServerWords(text, language: OctoStrings.shared.currentLocale.code), fallback: fallback)
    }

    static func readProblem(_ error: Error) -> String { readProblemWords(error).text() }

    static func readProblemWords(_ error: Error) -> Said {
        if let words = GatewayWords.failureFor(error) { return appWords(words, fallback: "family.not_read") }
        if SubsonicError(error).isUnreachable { return .key("family.unreachable") }
        return Said.failure(error, fallback: "family.not_read")
    }

    /// Asks for a copy and answers what became of it, or nil when it could not be asked (the
    /// reason is in `said`).
    @discardableResult
    public func request(_ id: String, quality: RequestQuality) async -> FamilyRequest? {
        guard let client = client() else { return nil }
        working = true
        defer {
            working = false
            Task { await self.refresh() }
        }
        do {
            let made = try await client.requestCopy(id, quality: quality)
            saidWords = requestAnswerSaid(made)
            answered(made)
            requests = [made] + requests.filter { $0.id != made.id }
            return made
        } catch {
            if let words = GatewayWords.failureFor(error) {
                saidWords = Self.appWords(words, fallback: "family.request.not_sent")
            } else if SubsonicError(error).isUnreachable {
                saidWords = .key("family.unreachable")
            } else {
                saidWords = Said.failure(error, fallback: "family.request.not_sent")
            }
            return nil
        }
    }

    public func requestCopy(_ id: String, quality: RequestQuality) {
        Task { await request(id, quality: quality) }
    }

    public func cancel(_ id: String) {
        act { client in _ = try await client.cancelFamilyRequest(id); return .key("family.request.cancelled_said") }
    }

    public func approve(_ id: String, note: String? = nil) {
        act { client in .key("family.inbox.approved", ["title": requestTitle(try await client.decideFamilyRequest(id, approve: true, note: note))]) }
    }

    public func decline(_ id: String, note: String? = nil) {
        act { client in .key("family.inbox.declined", ["title": requestTitle(try await client.decideFamilyRequest(id, approve: false, note: note))]) }
    }

    /// Takes a device off the list. It comes back if it signs in again.
    public func forget(device: FamilyDevice) {
        act { client in
            try await client.forgetFamilyDevice(device.id)
            let name = device.name.trimmingCharacters(in: .whitespacesAndNewlines)
            return name.isEmpty ? .key("family.devices.off_list_unnamed") : .key("family.ios.devices.off_list", ["name": name])
        }
    }

    /// Takes a song out of this member's own library.
    public func removeFromMyLibrary(_ id: String, title: String) {
        act { client in
            try await client.removeFromMyLibrary(id)
            return .key("family.library.removed", ["title": title])
        }
    }

    /// Takes an outside song or album off the saved list.
    public func unsave(_ id: String, album: Bool) {
        act { client in
            if album { try await client.unstar(albumId: id) } else { try await client.unstar(songId: id) }
            return .key("family.saved.removed")
        }
    }

    /// A manager adds a member, who may listen away from home or not; their invite shows as a
    /// QR code to scan or a link to send.
    public func addMember(username: String, displayName: String, preset: FamilyPreset, away: Bool = true, onAdded: @escaping @MainActor () -> Void = {}) {
        manage { web in
            let added = try await web.addMember(username: username, displayName: displayName, preset: preset, away: away)
            let name = [added.member.displayName, displayName, username].first { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } ?? username
            let member = added.member.username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? username.trimmingCharacters(in: .whitespacesAndNewlines) : added.member.username
            if away { self.keptHome.remove(member) } else { self.keptHome.insert(member) }
            self.invite = InviteSheet(name: name, username: member, url: added.inviteLink, links: added.links,
                                      anywhereAvailable: added.anywhereAvailable, homeOnly: added.homeOnly,
                                      awayAllowed: away && added.awayAllowed)
            onAdded()
            return .key("family.add.added", ["name": name])
        }
    }

    /// A manager resets a member's password: it stops working at once, and a new sign-up link
    /// shows in the invite sheet for them to choose another.
    public func resetPassword(_ member: FamilyMember) {
        manage { web in
            let fresh = try await web.resetMember(username: member.username)
            let name = shownName(displayName: member.displayName, username: member.username)
            self.invite = InviteSheet(name: name, username: member.username, url: fresh.inviteLink, links: fresh.links,
                                      anywhereAvailable: fresh.anywhereAvailable, homeOnly: fresh.homeOnly,
                                      awayAllowed: fresh.awayAllowed && !self.keptHome.contains(member.username), reset: true)
            return .key("family.member.password_reset", ["name": name])
        }
    }

    /// A new link for the invite that is open, in place of the last one.
    public func sendNewLink() {
        guard let client = client(), let asked = invite else { return }
        invite?.loading = true
        invite?.error = nil
        Task {
            let web = client.familyWeb()
            let got: Result<FamilyNewInvite, Error>
            do {
                got = .success(asked.reset ? try await web.resetMember(username: asked.username) : try await web.newInvite(username: asked.username))
            } catch {
                got = .failure(error)
            }
            guard var now = invite, now.username == asked.username else { return }
            switch got {
            case .success(let fresh):
                now.url = fresh.inviteLink
                now.links = fresh.links
                now.anywhereAvailable = fresh.anywhereAvailable
                now.homeOnly = fresh.homeOnly
                now.awayAllowed = now.awayAllowed && fresh.awayAllowed
                now.loading = false
            case .failure:
                now.loading = false
                now.error = FamilySheetText.linkFailed
            }
            invite = now
        }
    }

    public func closeInvite() { invite = nil }

    public func clearSaid() { saidWords = nil }

    /// Opens the Remove sheet for a member this account may remove.
    public func openRemove(_ member: FamilyMember) {
        guard mayRemove(member) else { return }
        removal = RemoveSheet(member: member)
    }

    /// Closes the Remove sheet, unless its call is on its way.
    public func closeRemove() {
        guard removal?.working != true else { return }
        removal = nil
    }

    public func setRemoveFiles(_ files: MemberFiles) {
        guard removal?.working == false else { return }
        removal?.files = files
    }

    public func setRemoveKeepAccount(_ on: Bool) {
        guard removal?.working == false else { return }
        removal?.keepAccount = on
    }

    public func setRemoveTyped(_ text: String) {
        guard removal?.working == false else { return }
        removal?.typed = text
        removal?.error = nil
        removal?.retry = false
    }

    /// Sends the removal once the name is typed. Done or still running, the sheet closes and
    /// the page says so; a refusal stays in the sheet.
    public func confirmRemove() {
        guard let sheet = removal, sheet.confirmed, !sheet.working, let client = client() else { return }
        removal?.working = true
        removal?.error = nil
        removal?.retry = false
        let name = sheet.name
        Task {
            do {
                let answer = try await client.familyWeb().removeMember(username: sheet.member.username, confirm: sheet.typed,
                                                                      files: sheet.files, keepAccount: sheet.keepAccount)
                if removal?.member.username == sheet.member.username { removal = nil }
                switch answer {
                case .removed, .gone: saidWords = .key("family.remove.gone", ["name": name])
                case .working: saidWords = .key("family.remove.working", ["name": name])
                }
            } catch is CancellationError {
                removal?.working = false
                return
            } catch {
                guard removal?.member.username == sheet.member.username else { return }
                removal?.working = false
                removal?.error = Self.sheetProblem(error)
                removal?.retry = Self.mayTryAgain(error)
            }
            await refresh()
        }
    }

    /// Opens the Leave sheet, for an account the server says may leave.
    public func openLeave() {
        guard mayLeave else { return }
        leaving = LeaveSheet()
    }

    /// Closes the Leave sheet, unless its call is on its way.
    public func closeLeave() {
        guard leaving?.working != true else { return }
        leaving = nil
    }

    public func setLeaveTyped(_ text: String) {
        guard leaving?.working == false else { return }
        leaving?.typed = text
        leaving?.error = nil
        leaving?.retry = false
    }

    /// Whether the typed name is this account's.
    public var leaveConfirmed: Bool { confirmsName(leaving?.typed ?? "", me?.username ?? "") }

    /// Leaves once the username is typed. The server named at the start is the one left, even if
    /// another is in use by the time the server answers. Done, still running or already done
    /// before, the page stops reading and `left` says which server to take off this device.
    public func confirmLeave() {
        guard let sheet = leaving, leaveConfirmed, !sheet.working, let client = client(), let serverId = account() else { return }
        let host = shownServer(ServerAddress.shown(mainAddress() ?? client.baseURL))
        let wasWatching = watching != nil
        stop()
        leaving?.working = true
        leaving?.error = nil
        leaving?.retry = false
        Task {
            do {
                _ = try await client.familyWeb().leave(confirm: sheet.typed)
                leaving = nil
                left = LeftFamily(serverId: serverId, host: host)
            } catch is CancellationError {
                leaving?.working = false
                if wasWatching { watch() }
            } catch {
                leaving?.working = false
                leaving?.error = Self.sheetProblem(error)
                leaving?.retry = Self.mayTryAgain(error)
                if wasWatching { watch() }
            }
        }
    }

    /// The app has taken the left server off this device.
    public func leftHandled() { left = nil }

    /// A refusal in a Remove or Leave sheet: the "nothing is lost" words when the server stopped
    /// part way, the server's own words when it gave them in the language of the moment, else
    /// plain ones.
    static func sheetProblem(_ error: Error) -> Said {
        if let words = GatewayWords.failureFor(error) { return appWords(words, fallback: "family.remove.failed") }
        let failure = SubsonicError(error)
        if failure.isUnreachable { return .key("family.unreachable") }
        if let status = failedStatus(failure), status >= 500 { return .key("family.remove.unfinished") }
        if let said = error as? ServerSaid { return .server(said.words, fallback: "family.remove.failed") }
        return .key("family.remove.failed")
    }

    /// Whether trying the same call again may work: the server out of reach or stopped part way.
    static func mayTryAgain(_ error: Error) -> Bool {
        let failure = SubsonicError(error)
        if failure.gateway != nil { return false }
        if failure.isUnreachable { return true }
        return (failedStatus(failure) ?? 0) >= 500
    }

    private static func failedStatus(_ failure: SubsonicError) -> Int? {
        switch failure {
        case .server(let code, _): code
        case .notSubsonic(_, let status, _, _): status
        default: nil
        }
    }

    /// A change on the family page, signed as every call this app makes.
    private func manage(_ change: @escaping @MainActor (FamilyWeb) async throws -> Said?) {
        guard let client = client() else { return }
        Task {
            working = true
            do {
                if let words = try await change(client.familyWeb()) { saidWords = words }
            } catch {
                saidWords = Self.actionProblemWords(error)
            }
            working = false
            await refresh()
        }
    }

    private func act(_ call: @escaping @MainActor (SubsonicClient) async throws -> Said?) {
        guard let client = client() else { return }
        Task {
            working = true
            do {
                if let words = try await call(client) { saidWords = words }
            } catch {
                saidWords = Self.actionProblemWords(error)
            }
            working = false
            await refresh()
        }
    }

    static func actionProblem(_ error: Error) -> String { actionProblemWords(error).text() }

    static func actionProblemWords(_ error: Error) -> Said {
        if let words = GatewayWords.failureFor(error) { return appWords(words, fallback: "family.problem.said_no") }
        if SubsonicError(error).isUnreachable { return .key("family.unreachable") }
        return Said.failure(error, fallback: "family.problem.said_no")
    }
}

/// What the request sheet's answer says, kept to be worded when shown.
public func requestAnswerSaid(_ request: FamilyRequest) -> Said {
    switch request.state {
    case .done: outcomeSaid(request.outcome)
    case .approved: .key("family.request.approved_now")
    case .pending: .key("family.request.requested")
    case .declined: .key("family.request.declined")
    case .cancelled: .key("family.request.state.cancelled")
    case .failed: request.failureWords.map { .server($0, fallback: "family.request.failed") } ?? .key("family.request.failed")
    }
}

/// Where a request that is done put the song, kept to be worded when shown.
public func outcomeSaid(_ outcome: FamilyRequestOutcome?) -> Said {
    switch outcome {
    case .alreadyShared: .key("family.request.already_shared")
    case .addedFromFamily: .key("family.request.added_from_family")
    case .downloaded: .key("family.request.downloaded")
    case nil: .key("family.request.in_library")
    }
}
