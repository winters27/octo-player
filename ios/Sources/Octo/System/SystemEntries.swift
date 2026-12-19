import AVFoundation
import CarPlay
import Observation
import Intents
import OctoKit
import OctoSystem
import ShareInbox
import SwiftUI
import UIKit
import UniformTypeIdentifiers
import UserNotifications

/// The ways into the app from outside it: Home Screen quick actions, files opened with Octo,
/// octo:// links, lists shared in for Import, family notices, and a family link on the
/// clipboard.
@MainActor
final class SystemEntries {
    static weak var shared: SystemEntries?

    let session: Session
    let player: Player
    let router: Router
    let accounts: Accounts
    var family: FamilyHub { accounts.family }
    /// A quick action tapped before the screen was up, run once it is.
    var pendingShortcut: LauncherShortcut?
    /// The shell's sheets and popups, once the screen is up.
    weak var overlays: Overlays?
    private var lastPasteboard = -1

    init(session: Session, player: Player, router: Router, accounts: Accounts) {
        self.session = session
        self.player = player
        self.router = router
        self.accounts = accounts
    }

    // MARK: Opened addresses

    /// An address the app was opened with: a widget's link, a family link, a list file for Import,
    /// or an audio file.
    func open(_ url: URL) {
        if let link = OctoLink(url) {
            SystemActions.shared?.open(link)
        } else if url.isFileURL {
            openFile(url)
        } else if url.scheme?.lowercased() == "octo", url.host?.lowercased() == "import" {
            takeShared()
        } else if let link = parseFamilyLink(url.absoluteString) {
            family.open(.join(link))
        }
    }

    /// A tapped notice opens the page it is about, on the Settings tab.
    func openNotice(_ to: NoticeDestination) {
        switch to {
        case .family: family.open(.family)
        case .about: router.openInSettings(.about)
        }
    }

    /// A list "Share to Octo" left in the inbox goes to Import, once.
    func takeShared() {
        guard let inbox = OctoAppGroup.inbox(), inbox.waiting, let (drop, bytes) = inbox.take(),
              let share = Self.sharedImport(drop, bytes: bytes) else { return }
        accounts.imports.offer(share)
        router.openInSettings(.imports)
    }

    /// What Import takes from a share: a file read up to the limit, or the text itself named by
    /// the share's subject.
    static func sharedImport(_ drop: ShareDrop, bytes: Data?) -> SharedImport? {
        switch drop.kind {
        case .file:
            let read: ImportFileRead = drop.tooBig ? .tooBig : bytes.map(ImportFileRead.bytes) ?? .unreadable
            return .file(read, name: drop.name, type: drop.type)
        case .text:
            return sharedText(drop.text, subject: drop.name)
        }
    }

    private func openFile(_ url: URL) {
        let type = UTType(filenameExtension: url.pathExtension.lowercased())
        if let type, importFileTypes.contains(where: { type.conforms(to: $0) }) {
            accounts.imports.offer(.file(ImportFiles.read(url), name: url.lastPathComponent, type: type.preferredMIMEType))
            router.openInSettings(.imports)
            return
        }
        // An audio file plays as itself, read from where it is for as long as the app runs.
        Task { await playOpened(url) }
    }

    /// The list types Import takes from another app.
    private let importFileTypes: [UTType] = [.commaSeparatedText, .plainText, .json, .zip]

    /// Plays a file opened from another app: the library song it is, when it is one, else the
    /// file itself, its tags giving its title and artist. One that cannot be read says so.
    func playOpened(_ url: URL) async {
        let started = url.isFileURL && url.startAccessingSecurityScopedResource()
        var adopted = false
        defer {
            if started && !adopted { url.stopAccessingSecurityScopedResource() }
        }
        let named = player.data?.device.named ?? [:]
        let about = await Task.detached(priority: .userInitiated) { await OpenedFileAbout.read(url) }.value
        guard !Task.isCancelled else { return }
        if let trackId = await libraryTrack(url, about: about, named: named) {
            player.play(ids: [trackId])
            router.drive = .openPlayer
            return
        }
        let readable = await Task.detached(priority: .userInitiated) { OpenedFileAccess.canRead(url) }.value
        guard !Task.isCancelled else { return }
        let id = openedFileId(uri: url.absoluteString, title: about.title ?? titleFromName(about.name) ?? "", artist: about.artist ?? "")
        guard readable, let song = openedFileSong(id) else {
            router.show("Octo cannot open that file")
            return
        }
        let uri = url.absoluteString
        OpenedFileAccess.adopt(url, started: started)
        adopted = true
        OpenedFileAccess.beginPending(uri)
        defer {
            OpenedFileAccess.endPending(uri)
            player.syncOpenedFileAccess()
        }
        await player.playNow([song], from: 0)
        router.drive = .openPlayer
    }

    /// The library song an opened file is: a file in Octo's own folder by its place there, else
    /// the phone song with the same file name and length (or size). Nil when it is neither.
    private func libraryTrack(_ url: URL, about: OpenedFileAbout, named: [String: [NamedCandidate]]) async -> String? {
        guard let store = player.data?.library.store else { return nil }
        if let id = DeviceLibrary.ownFileId(url), let track = await Self.deviceTrack(id, store) { return track }
        guard let name = about.name, let candidates = named[name],
              let id = pickSameFile(candidates, durationMs: about.durationMs, sizeBytes: about.sizeBytes) else { return nil }
        return await Self.deviceTrack(id, store)
    }

    /// The library song a phone song is part of, when the library holds it.
    private static func deviceTrack(_ id: Int64, _ store: CatalogStore) async -> String? {
        try? await store.libraryLinks(deviceSource, [String(id)]).first?.trackId
    }

    // MARK: Quick actions

    /// Hands the quick actions to the Home Screen, each time the app opens, so their names
    /// follow the phone's language.
    func publishShortcuts() {
        UIApplication.shared.shortcutItems = LauncherShortcut.allCases.map { shortcut in
            UIApplicationShortcutItem(type: shortcut.rawValue, localizedTitle: shortcut.label, localizedSubtitle: nil,
                                      icon: UIApplicationShortcutIcon(systemImageName: shortcut.icon))
        }
    }

    /// Plays what a quick action asks for with the widgets' lists, then opens the player; with
    /// nothing to play it says so.
    func run(_ shortcut: LauncherShortcut) async {
        await SystemActions.shared?.run(shortcut)
    }

    // MARK: Clipboard

    /// When the app comes to the front, a family link newly on the clipboard is offered once.
    func checkClipboard() {
        let board = UIPasteboard.general
        guard board.changeCount != lastPasteboard else { return }
        lastPasteboard = board.changeCount
        guard board.hasStrings || board.hasURLs else { return }
        board.detectPatterns(for: [\.probableWebURL]) { @Sendable [weak self] result in
            guard case .success(let found) = result, !found.isEmpty else { return }
            Task { @MainActor in
                let general = UIPasteboard.general
                self?.family.offerClipboard(general.string ?? general.url?.absoluteString)
            }
        }
    }
}

/// The quick actions on Octo's Home Screen icon, in the order shown.
enum LauncherShortcut: String, CaseIterable {
    case shuffleAll = "shuffle_all"
    case liked
    case recentlyAdded = "recently_added"
    case resume

    var label: String {
        switch self {
        case .shuffleAll: "Shuffle all"
        case .liked: "Liked songs"
        case .recentlyAdded: "Recently added"
        case .resume: "Resume"
        }
    }

    var icon: String {
        switch self {
        case .shuffleAll: "shuffle"
        case .liked: "heart.fill"
        case .recentlyAdded: "square.stack"
        case .resume: "play.fill"
        }
    }
}

/// What an opened file says about itself: its name and size, and its title, artist and length
/// from its tags. Anything that cannot be read is nil.
struct OpenedFileAbout: Sendable {
    var name: String?
    var sizeBytes: Int64?
    var title: String?
    var artist: String?
    var durationMs: Int64?

    static func read(_ url: URL) async -> OpenedFileAbout {
        var about = OpenedFileAbout()
        if url.isFileURL {
            let last = url.lastPathComponent
            about.name = last.isEmpty || last == "/" ? nil : last
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
            about.sizeBytes = size > 0 ? Int64(size) : nil
        }
        let asset = AVURLAsset(url: url)
        if let metadata = try? await asset.load(.commonMetadata) {
            for item in metadata {
                guard let key = item.commonKey, let value = try? await item.load(.stringValue) else { continue }
                let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
                if key == .commonKeyTitle, !trimmed.isEmpty { about.title = trimmed }
                if key == .commonKeyArtist, !trimmed.isEmpty { about.artist = trimmed }
            }
        }
        if let time = try? await asset.load(.duration), time.seconds.isFinite, time.seconds > 0 {
            about.durationMs = Int64((time.seconds * 1000).rounded())
        }
        return about
    }
}

/// Reading files opened from another app.
enum OpenedFileAccess {
    @MainActor private static var tracker = ScopedAccessTracker<URL>()

    /// Adopts a security-scoped URL opened in place, balancing duplicate starts and capping held
    /// entries. Does nothing when `started` is false (such as an inbox copy).
    @MainActor static func adopt(_ url: URL, started: Bool) {
        for stopped in tracker.adopt(url.absoluteString, resource: url, started: started) {
            stopped.stopAccessingSecurityScopedResource()
        }
    }

    @MainActor static func beginPending(_ uri: String) {
        tracker.beginPending(uri)
    }

    @MainActor static func endPending(_ uri: String) {
        tracker.endPending(uri)
    }

    @MainActor static func sync(keepingActiveUris activeUris: Set<String>) {
        for stopped in tracker.sync(keepingActiveUris: activeUris) {
            stopped.stopAccessingSecurityScopedResource()
        }
    }

    /// Whether the file can be read right now, found out by opening it. Only files on the phone
    /// can.
    nonisolated static func canRead(_ url: URL) -> Bool {
        guard url.isFileURL, let handle = try? FileHandle(forReadingFrom: url) else { return false }
        try? handle.close()
        return true
    }
}

/// Where radio stations and opened files play from: their own address, never the server's.
enum QueueItemStreams {
    static func isOwn(_ song: Song) -> Bool { isRadio(song.id) || isOpenedFile(song.id) }

    static func address(of song: Song) -> URL? {
        if let station = radioOf(song.id) { return URL(string: station.stream) }
        if let file = openedFileOf(song.id) { return URL(string: file.uri) }
        return nil
    }
}

/// The app's delegate: quick actions, notices tapped, Siri, the downloads' background events,
/// and the scene that hands them on. Each reaches the app's parts only through `Launch`.
final class OctoAppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        MainActor.assumeIsolated { SigningNotice.schedule() }
        return true
    }

    func application(_ application: UIApplication, configurationForConnecting session: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        // The car's screen takes the configuration Info.plist names, with its own delegate.
        if session.role == .carTemplateApplication {
            return UISceneConfiguration(name: "CarPlay", sessionRole: session.role)
        }
        if let item = options.shortcutItem, let shortcut = LauncherShortcut(rawValue: item.type) {
            MainActor.assumeIsolated { Launch.shared.quickAction(shortcut) }
        }
        let configuration = UISceneConfiguration(name: nil, sessionRole: session.role)
        configuration.delegateClass = OctoSceneDelegate.self
        return configuration
    }

    /// "Play Drake in Octo" asked of Siri, in the car too, is answered by the app itself.
    func application(_ application: UIApplication, handlerFor intent: INIntent) -> Any? {
        intent is INPlayMediaIntent ? SiriMediaHandler() : nil
    }

    /// Siri hands the request over to play, with the app started in the background if need be.
    /// An app started for it answers once its parts exist, or fails after 5 seconds.
    func application(_ application: UIApplication, handle intent: INIntent, completionHandler: @escaping (INIntentResponse) -> Void) {
        Diagnostics.shared.note(.siri)
        guard let intent = intent as? INPlayMediaIntent else {
            completionHandler(INPlayMediaIntentResponse(code: .failure, userActivity: nil))
            return
        }
        let ask = voiceAsk(SiriMediaHandler.request(intent))
        let shuffle = intent.playShuffled == true
        let queueLocation = SiriMediaHandler.queueLocation(intent.playbackQueueLocation)
        let repeatMode = SiriMediaHandler.repeatMode(intent.playbackRepeatMode)
        Task {
            guard await Launch.shared.parts(within: 5) != nil, let actions = SystemActions.shared else {
                completionHandler(INPlayMediaIntentResponse(code: .failure, userActivity: nil))
                return
            }
            let words = await actions.voice(ask, queueLocation: queueLocation, shuffle: shuffle, repeatMode: repeatMode)
            completionHandler(INPlayMediaIntentResponse(code: words == nil ? .success : .failure, userActivity: nil))
        }
    }

    /// The downloads' background session has events while the app was away: the system's handler
    /// is kept until the session has handed over what it delivered.
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
                     completionHandler: @escaping () -> Void) {
        Launch.shared.downloadEvents(completionHandler)
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                            withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list, .sound])
    }

    /// A notice tapped opens the page it names once the library is on screen: a family notice the
    /// Family screen, the signing notice About. One that names nothing just brings Octo forward.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                            withCompletionHandler completionHandler: @escaping () -> Void) {
        let to = noticeDestination(response.notification.request.content.userInfo)
        completionHandler()
        guard let to else { return }
        Task { @MainActor in Launch.shared.noticeTapped(to) }
    }
}

final class OctoSceneDelegate: NSObject, UIWindowSceneDelegate {
    /// The window scene's connection starts the launch's own window: prewarming can run the app's
    /// code long before, and none of that counts toward the launch.
    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        Diagnostics.shared.note(.scene)
    }

    /// The window scene coming to the front: the launch's foreground event, and a door for the
    /// launch gate.
    func sceneWillEnterForeground(_ scene: UIScene) {
        Launch.shared.sceneWillEnterForeground()
    }

    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem) async -> Bool {
        guard let shortcut = LauncherShortcut(rawValue: shortcutItem.type), let parts = await Launch.shared.parts() else { return false }
        await parts.entries.run(shortcut)
        return true
    }
}

extension View {
    /// Everything the app answers from outside its screens once its parts exist: the clipboard,
    /// quick actions, the share card and the request sheet. Addresses opened with the app come in
    /// at the launch root, through `Launch`.
    func systemEntries() -> some View { modifier(SystemEntryHost()) }
}

private struct SystemEntryHost: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @Environment(Overlays.self) private var overlays

    func body(content: Content) -> some View {
        content
            .shareCardHost()
            .modifier(FamilyRequestSheetHost())
            .onAppear { SystemEntries.shared?.overlays = overlays }
            .onChange(of: scenePhase, initial: true) { _, phase in
                guard phase == .active, let entries = SystemEntries.shared else { return }
                entries.publishShortcuts()
                entries.takeShared()
                entries.checkClipboard()
                if let shortcut = entries.pendingShortcut {
                    entries.pendingShortcut = nil
                    Task { await entries.run(shortcut) }
                }
            }
    }
}
