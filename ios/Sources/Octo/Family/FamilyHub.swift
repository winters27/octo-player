import Foundation
import Observation
import OctoKit
import UIKit

/// What the app was opened for from outside: the Family screen (a notice tapped), or a family
/// link (an invite, or a sign-in from another device).
enum FamilyOpen: Equatable {
    case family
    case join(FamilyLink)
}

/// A song or album found online to ask a copy of, for the request sheet.
struct CopyAsk: Identifiable, Equatable {
    let id: String
    let title: String
}

/// Family for the server in use: the shared model the Family screen shows, the account's
/// abilities that song menus and offline copies follow, the request sheet, and links into the
/// join form. Another account in use starts it over.
@MainActor
@Observable
final class FamilyHub {
    let model: FamilyModel
    /// The song the request sheet is open for, or nil while it is shut.
    private(set) var asking: CopyAsk?
    /// Outside songs saved here, shown before the server's lists catch up.
    private(set) var savedHere: Set<String> = []
    /// Getting started was closed for the account in use, on this phone.
    private(set) var startHidden = false
    /// Takes a server the account left off this phone; set where the data parts join.
    @ObservationIgnored weak var serverSwitch: ServerSwitch?

    @ObservationIgnored private let session: Session
    @ObservationIgnored private let router: Router
    @ObservationIgnored private var watch: Watch<String?>?
    @ObservationIgnored private var leftWatch: Watch<LeftFamily?>?
    @ObservationIgnored private let startPrefs = Prefs("family_start")
    /// The clipboard text last offered, so the same link is offered once.
    @ObservationIgnored private var offered: String?
    /// Counts each opening of a family link, so the same link opened again gets a cover of its own.
    @ObservationIgnored private var joinOpens = 0

    init(session: Session, router: Router) {
        self.session = session
        self.router = router
        let store = FamilyNoticeStore()
        model = FamilyModel(
            client: { [weak session] in session?.client },
            supported: { [weak session] in session?.family == true },
            mainAddress: { [weak session] in session?.active?.address },
            account: { [weak session] in session?.activeId },
            answered: { [weak session] request in
                guard let account = session?.activeId else { return }
                store.alreadyTold(account, request)
            })
    }

    func start() {
        guard watch == nil else { return }
        watch = Watch({ [weak self] in self.flatMap { $0.session.client == nil ? nil : $0.session.activeId } }) { [weak self] _ in
            self?.accountChanged()
        }
        leftWatch = Watch({ [weak self] in self?.model.left }) { [weak self] left in
            guard let left else { return }
            Task { await self?.leftFamily(left) }
        }
        accountChanged()
    }

    /// The account left the family: the page stops, the server goes off this phone with what it
    /// kept here, and the next kept server takes over, or the sign-in opens when none is left.
    private func leftFamily(_ left: LeftFamily) async {
        model.leftHandled()
        model.forget()
        let next = session.servers.first { $0.id != left.serverId && !$0.signedOut }
        await serverSwitch?.remove(left.serverId, forgetHere: true).value
        router.show(OctoStrings.t("family.leave.left", ["host": left.host]), done: true, long: true)
        guard let next, let serverSwitch else {
            router.signIn = .signIn
            return
        }
        switch await serverSwitch.switchTo(next.id) {
        case .done: break
        case .needsPassword(_, let note): router.askSignIn(serverId: next.id, note: note)
        case .failed: router.signIn = .signIn
        }
    }

    /// Whether leaving also deletes this phone's downloads of the server: no other kept account
    /// uses its address.
    var leaveDeletesDownloads: Bool {
        guard let active = session.active else { return false }
        return !session.servers.contains { $0.id != active.id && $0.sourceId == active.sourceId }
    }

    /// Shows Getting started again for the account in use, on this phone.
    func showStart() {
        guard let account = session.activeId else { return }
        startPrefs.remove("hidden", account)
        startHidden = false
    }

    /// Closes Getting started for the account in use, on this phone.
    func hideStart() {
        guard let account = session.activeId else { return }
        startPrefs.set(true, "hidden", account)
        startHidden = true
    }

    /// Another account in use: nothing of the last one's stays, background checks follow
    /// whether Family is on, and the plan is read at once.
    private func accountChanged() {
        model.forget()
        savedHere = []
        asking = nil
        startHidden = session.activeId.map { startPrefs.bool("hidden", $0) == true } ?? false
        if session.family { FamilyNotices.schedule() } else { FamilyNotices.cancel() }
        Task { _ = await model.plan() }
    }

    /// Opens what was asked from outside the app, on the Settings tab.
    func open(_ what: FamilyOpen) {
        switch what {
        case .family:
            router.openInSettings(.family)
        case .join(let link):
            // A sign-in that is open is never replaced: its form says so under its address, and the
            // message offers the link again.
            guard !router.hasOpenSignIn else {
                router.noteLink(SignInWords.linkWhileSignInOpen)
                router.show(SignInWords.linkWhileSignInOpen, action: OctoStrings.t("family.clipboard.use_it")) { [weak self] in self?.open(.join(link)) }
                return
            }
            joinOpens += 1
            router.setAside()
            router.signIn = .join(familyAppLink(link), opened: joinOpens)
        }
    }

    /// A family link on the clipboard when the app comes to the front is offered once, with a
    /// way to use it.
    func offerClipboard(_ text: String?) {
        guard let clip = text?.trimmingCharacters(in: .whitespacesAndNewlines), !clip.isEmpty, clip != offered,
              let link = parseFamilyLink(clip)
        else { return }
        offered = clip
        router.show(link.isInvite ? OctoStrings.t("family.clipboard.invite") : OctoStrings.t("family.clipboard.sign_in"),
                    action: OctoStrings.t("family.clipboard.use_it")) { [weak self] in self?.open(.join(link)) }
    }

    /// The address of the server in use, as people read it.
    var serverAddress: String { session.active.map { ServerAddress.shown($0.address) } ?? "" }

    var me: FamilyMe? { model.me }

    /// What a song found online offers this account on the server in use.
    var outside: OutsideActions { outsideActions(session.family ? model.me : nil, mode: session.outsideMusic) }

    var removesFromMine: Bool { session.family && offersRemoveFromMyLibrary(model.me) }

    func ask(_ id: String, title: String) {
        guard model.me != nil else { return }
        asking = CopyAsk(id: id.hasPrefix("find:") ? String(id.dropFirst(5)) : id, title: title)
    }

    func closeSheet() { asking = nil }

    func isSaved(_ id: String) -> Bool {
        let bare = id.hasPrefix("find:") ? String(id.dropFirst(5)) : id
        return savedHere.contains(id) || model.saved.songs.contains { $0.id == bare }
    }

    /// Saves a song found online, or takes it off Saved: it plays from the internet, and a copy
    /// can be asked for from Family.
    func toggleSaved(_ id: String, title: String) {
        guard id.hasPrefix("find:") || id.hasPrefix("ext-"), let client = session.client else { return }
        let bare = id.hasPrefix("find:") ? String(id.dropFirst(5)) : id
        let saving = !isSaved(id)
        Task {
            do {
                if saving { try await client.star(songId: bare) } else { try await client.unstar(songId: bare) }
                if saving { savedHere.insert(id) } else { savedHere.remove(id) }
                router.show(saving ? OctoStrings.t("family.saved.saved", ["title": title]) : OctoStrings.t("family.saved.unsaved", ["title": title]))
            } catch {
                router.show(Self.failure(error, fallback: "family.saved.not_saved"))
            }
            await model.refresh()
        }
    }

    /// Idempotently saves an outside song to Family's Saved and awaits server confirmation.
    /// Never unstars a song that is already saved, and returns real errors when offline or signed out.
    func saveAndWait(_ id: String, title: String) async -> DownloadAskResult {
        guard id.hasPrefix("find:") || id.hasPrefix("ext-") else {
            return DownloadAskResult(asked: false, error: OctoStrings.t("family.saved.could_not_save", ["title": title]))
        }
        guard let client = session.client else {
            return DownloadAskResult(asked: false, error: OctoStrings.t("family.unreachable"))
        }
        let fId = findId(id)
        let bare = findServerId(id)
        if isSaved(fId) || isSaved(bare) {
            savedHere.insert(fId)
            return DownloadAskResult(asked: true, error: nil)
        }
        do {
            try await client.star(songId: bare)
            savedHere.insert(fId)
            await model.refresh()
            return DownloadAskResult(asked: true, error: nil)
        } catch {
            return DownloadAskResult(asked: false, error: Self.failure(error, fallback: "family.saved.server_kept_out", ["title": title]))
        }
    }

    /// Sends the request from the sheet, and says what became of it.
    func request(_ ask: CopyAsk, quality: RequestQuality) {
        asking = nil
        Task {
            _ = await model.request(ask.id, quality: quality)
            if let said = model.said { router.show(said) }
        }
    }

    /// Takes a library song out of this member's own library.
    func removeFromMyLibrary(serverId: String?, title: String) {
        guard let serverId else {
            router.show(OctoStrings.t("family.outside.not_yours"))
            return
        }
        guard let client = session.client else { return }
        Task {
            do {
                try await client.removeFromMyLibrary(serverId)
                router.show(OctoStrings.t("family.library.removed", ["title": title]), done: true)
            } catch {
                router.show(Self.failure(error, fallback: "family.outside.server_kept", ["title": title]))
            }
        }
    }

    /// What a refusal says: a sign-in page's words, the server's own in the app's language, or the
    /// app's own.
    private static func failure(_ error: Error, fallback: String, _ args: [String: String] = [:]) -> String {
        if let words = GatewayWords.failureFor(error) { return words }
        if SubsonicError(error).isUnreachable { return OctoStrings.t("family.unreachable") }
        return Said.failure(error, fallback: fallback, args).text()
    }

    /// Changes the member's own password, which signs every other app and device out; this
    /// phone keeps the new one.
    func changePassword(current: String, new: String) async -> PasswordChange {
        await session.changePassword(current: current, new: new, family: model.me?.managed == true)
    }
}

/// What each account has been told about its family requests, so each decision is told once.
struct FamilyNoticeStore: Sendable {
    private let prefs = Prefs("family_notices")

    func read(_ account: String) -> NoticeMemory {
        guard let text = prefs.string("told", account), let data = text.data(using: .utf8),
              let memory = try? JSONDecoder().decode(NoticeMemory.self, from: data)
        else { return NoticeMemory() }
        return memory
    }

    func write(_ account: String, _ memory: NoticeMemory) {
        guard let data = try? JSONEncoder().encode(memory) else { return }
        prefs.set(String(decoding: data, as: UTF8.self), "told", account)
    }

    /// A request whose answer the request sheet already showed.
    func alreadyTold(_ account: String, _ request: FamilyRequest) {
        guard !account.isEmpty else { return }
        write(account, read(account).alreadyTold(request))
    }
}
