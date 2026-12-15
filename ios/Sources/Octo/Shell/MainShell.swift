import OctoKit
import SwiftUI
import UIKit

enum AppTab: String, CaseIterable, Hashable {
    case home, search, library, settings

    var title: String {
        switch self {
        case .home: "Home"
        case .search: "Search"
        case .library: "Library"
        case .settings: "Settings"
        }
    }

    /// The page at the bottom of the tab's stack, as the glow sees it.
    var rootPage: AmbientPage {
        switch self {
        case .home: .home
        case .search: .search
        case .library: .library
        case .settings: .settings
        }
    }
}

/// Where a tap goes inside a tab. Routes are plain values, so every tab's stack can be kept
/// when the system ends the app in the background and brought back as it was.
enum Route: Hashable, Codable {
    case album(Album)
    case artist(id: String, name: String)
    case playlist(Playlist)
    case artists, albums, playlists, favorites
    /// The library pages beyond these: songs, genres, folders, history, downloads and the rest.
    case library(LibraryPage)
    /// An album or artist the server found online, and the Charts page.
    case onlineAlbum(id: String, name: String)
    case onlineArtist(id: String, name: String)
    case charts
    /// A live list, and its editor (a new one when `id` is nil).
    case liveList(id: String)
    case liveListEditor(id: String?)
    /// A new live list's editor, started from a page's filters (a saved query).
    case liveListFrom(query: String)
    /// The Sound page: equalizer, loudness, balance and headphone correction.
    case sound
    /// The order of Home's shelves, and which ones show.
    case homeSections
    /// Live radio stations near a place, from the Radio Browser catalog.
    case liveRadioNear
}

extension Route {
    /// What kind of page this is, as the glow sees it. A page not listed gets no glow.
    var ambientPage: AmbientPage? {
        switch self {
        case .album: .album
        case .artist: .artist
        case .playlist: .playlist
        case .artists: .artists
        case .albums: .albums
        case .playlists: .playlists
        case .favorites: .favorites
        case .library(let page): page.ambientPage
        case .sound: .sound
        case .homeSections: .settingsPage
        case .liveRadioNear: .liveRadio
        case .onlineAlbum: .onlineAlbum
        case .onlineArtist: .onlineArtist
        case .charts: .charts
        case .liveList: .liveList
        case .liveListEditor, .liveListFrom: .liveListEdit
        }
    }
}

/// The measures the shell's floating pieces share.
enum ShellMeasures {
    static let barHeight: CGFloat = 56
    static let barGap: CGFloat = 10
    /// The bar's side margins, and the widest it gets inside them.
    static let sideMargin: CGFloat = 20
    static let maxWidth: CGFloat = 520
    /// How far the bar sits from the screen's bottom edge: the same as from its sides, so the
    /// bar's round ends follow the phone's rounded corners.
    static let barEdgeGap: CGFloat = sideMargin
    /// Messages and the downloads pill sit this far above the screen's bottom edge: above the
    /// native tab bar and its bottom accessory.
    static let aboveBar: CGFloat = 160
    /// The same for the floating bar, just above its glass.
    static let floatingAboveBar: CGFloat = 86
    /// Room pages leave under their content beyond the tab bar's own safe area.
    static let clearance: CGFloat = 24
    /// Extra bottom safe area under pages for the floating glass bar, beyond the phone's own
    /// bottom safe area.
    static let floatingBarInset: CGFloat = 42
}

/// Centralized z-index scale for shell overlays so concurrent surfaces never collide or invert.
enum OctoLayer: Double {
    case selectionBar = 0.8
    case player = 1.0
    case coverFlight = 1.2
    case trustSheet = 2.0
}

/// Whether pages under a tab are in front and uncovered, observed only by the tiny views that pause
/// background work instead of invalidating the full `NavigationStack` tree.
@MainActor
@Observable
final class TabWake {
    var awake: Bool

    init(_ awake: Bool = true) {
        self.awake = awake
    }
}

/// Whether Octo's floating bar shows the small player instead of the tabs. Only the bar reads
/// it, so opening and closing the small player never lays the pages out again.
@MainActor
@Observable
final class BarMode {
    /// Nil until something in this launch sets it: the bar then shows what the scene last showed.
    var player: Bool?
}

/// A tap on the tab already in use at its first page: the page scrolls back to its top, as it
/// does on iOS. The count changes so the page's scroll view hears each tap.
struct TabReselect: Equatable {
    var tab: AppTab
    var count: Int
}

extension EnvironmentValues {
    /// Shared by the bar's small player and the full player's artwork card, so the cover flies
    /// between them. The id is the same whatever song is on.
    @Entry var nowPlayingArt: Namespace.ID? = nil
    /// Whether the pages here are in front and uncovered, so their glow may drift.
    @Entry var shellAwake = true
    /// Whether the bottom bar is faded behind the full player so its rings rest immediately.
    @Entry var barCovered = false
    @Entry var tabWake: TabWake? = nil
    /// The tab whose first page was tapped again, and how many times.
    @Entry var tabReselect: TabReselect? = nil
    /// The tab this stack belongs to.
    @Entry var tabID: AppTab = .home
    @Entry var tabStackBox: TabStackBox? = nil
}

/// The id the bar's cover and the player's card share in `nowPlayingArt`.
let nowPlayingArtID = "now-playing-art"

/// The app's frame: every tab's pages, kept alive while another tab is in front, the artwork's
/// glow behind them, the tab bar (the system's, or Octo's floating glass), the full player over
/// them, and the selection bar. Sheets, popovers, menus and questions are the system's own, and
/// the message line floats over all of them in its own window.
struct MainShell: View {
    @Environment(Player.self) private var player
    @Environment(Router.self) private var router
    @Environment(Session.self) private var session
    @Environment(Downloads.self) private var downloads
    @Environment(ServerDownloads.self) private var serverDownloads
    @Environment(LiveListStore.self) private var liveLists
    @Environment(AmbientSettings.self) private var ambience
    @Environment(Overlays.self) private var overlays
    @Environment(Accounts.self) private var accounts
    @Environment(SelectionBarState.self) private var selectionBar
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.motionScale) private var motion
    @SceneStorage("tab") private var tab: AppTab = .home
    @State private var bar = BarMode()
    @SceneStorage("player.open") private var playerOpen = false
    /// Every tab's stack. A stack can hold any page value, so the other parts of the app can
    /// open pages of their own kinds.
    @State private var paths: [AppTab: NavigationPath] = [:]
    /// Every tab's stack, kept with the scene.
    @SceneStorage("paths") private var savedPaths: Data?
    /// The tab that was in front before the last change, still drawn full size while it fades.
    @State private var leaving: AppTab?
    @State private var drift = AmbientDrift()
    /// The player stays in place, faded out, until its cover has flown home, and only then is
    /// taken down; the pages under it wake at the same moment. Both are heavy, so neither lands
    /// in the middle of the closing animation.
    @State private var playerMounted = false
    @State private var pagesCovered = false
    /// Counts taps on the tab already in use, so its first page can scroll back to the top.
    @State private var reselects = 0
    /// A new player for each opening, so one opened again while the last still lingers starts
    /// fresh.
    @State private var playerOpening = 0
    @State private var takeDown: Task<Void, Never>?
    /// The player opening a frame after its cover took off.
    @State private var openingSoon: Task<Void, Never>?
    @State private var serverUpdates = ServerUpdates.shared
    @State private var settings = AppSettings.shared
    @Namespace private var art

    private var hasTrack: Bool { player.current != nil }

    /// The glow drifts only while music plays, the app is in view, the player does not cover
    /// the pages, the glow shows and nothing asks for less motion.
    private var drifting: Bool {
        player.isPlaying && scenePhase == .active && !pagesCovered && !motion.still
            && ambience.prefs.strength != .off
    }

    var body: some View {
        ZStack {
            Rectangle().fill(OctoColor.background).ignoresSafeArea()
            tabs
                .environment(\.tabReselect, TabReselect(tab: tab, count: reselects))

            if settings.tabBarStyle == .floatingGlass {
                BarHost(mode: bar, tab: tab, select: { select($0) },
                        dragSelect: { select($0) },
                        roundButton: roundButton, openPlayer: openPlayer)
                    .padding(.bottom, ShellMeasures.barEdgeGap)
                    .frame(maxHeight: .infinity, alignment: .bottom)
                    .ignoresSafeArea(.container, edges: .bottom)
                    .opacity(selectionBar.selecting != nil || (playerOpen && hasTrack) ? 0 : 1)
                    .allowsHitTesting(selectionBar.selecting == nil && !(playerOpen && hasTrack))
                    .animation(.octoTween(fixed: 300), value: playerOpen && hasTrack)
                    .environment(\.barCovered, playerOpen && hasTrack)
                    .ignoresSafeArea(.keyboard)
            }

            AboveBarTrailing(lift: settings.tabBarStyle == .floatingGlass ? ShellMeasures.floatingAboveBar : ShellMeasures.aboveBar) {
                DownloadsPill()
            }
            .opacity(playerOpen && hasTrack ? 0 : 1)
            .allowsHitTesting(!(playerOpen && hasTrack))
            .animation(.octoTween(fixed: 300), value: playerOpen && hasTrack)

            // Over the tab bar, beneath the full player so it never floats above Now Playing.
            SelectionBarHost()
                .opacity(playerOpen && hasTrack ? 0 : 1)
                .allowsHitTesting(!(playerOpen && hasTrack))
                .zIndex(OctoLayer.selectionBar.rawValue)

            if playerMounted && hasTrack {
                PlayerHost(dismiss: closePlayer)
                    .equatable()
                    .id(playerOpening)
                    .opacity(playerOpen ? 1 : 0)
                    .animation(.octoTween(fixed: 300), value: playerOpen)
                    .allowsHitTesting(playerOpen)
                    .transition(.asymmetric(insertion: .opacity.animation(.octoTween(fixed: 400)), removal: .identity))
                    .zIndex(OctoLayer.player.rawValue)
            }
            // The cover flying between the bar and the player, above both.
            CoverFlightLayer()
                .ignoresSafeArea()
                .allowsHitTesting(false)
                .accessibilityHidden(true)
                .zIndex(OctoLayer.coverFlight.rawValue)

            // A host of the server in use showing another certificate than the one trusted
            // there, asked about again over everything.
            if let changed = session.certificateChange {
                TrustSheet(question: changed, changed: true) {
                    session.answerCertificateChange(trusted: true)
                } cancel: {
                    session.answerCertificateChange(trusted: false)
                }
                .transition(.opacity)
                .zIndex(OctoLayer.trustSheet.rawValue)
            }
        }
        .animation(.easeOut(duration: 0.2), value: session.certificateChange)
        .background(ToastWindowProbe(router: router))
        .environment(\.nowPlayingArt, art)
        .environment(drift)
        .task(id: drifting) { if drifting { await drift.run() } }
        .environment(\.nowMark, NowMark(songId: player.current?.id, isPlaying: player.isPlaying))
        .onChange(of: router.route) { _, route in
            guard let route else { return }
            leavePlayer()
            paths[tab, default: NavigationPath()].append(route)
            router.routeTaken()
        }
        .onChange(of: router.accountRoute) { _, route in
            guard let route else { return }
            leavePlayer()
            let switching = tab != .settings
            if switching { select(.settings) }
            // A list shared in while Import is already on top stays on that page.
            if !(route == .imports && accounts.imports.showing) {
                // A page that comes with a change of tab arrives with the tab's motion, not a slide.
                var quiet = Transaction()
                quiet.disablesAnimations = switching
                withTransaction(quiet) { paths[.settings, default: NavigationPath()].append(route) }
            }
            router.accountRouteTaken()
        }
        .onChange(of: hasTrack) { _, has in
            if !has {
                bar.player = false
                playerOpen = false
            }
        }
        .onChange(of: settings.tabBarStyle) { _, _ in leaving = nil }
        .onChange(of: router.drive) { _, request in
            guard let request else { return }
            router.drive = nil
            switch request {
            case .tab(let item): select(item)
            case .openPlayer, .lyrics: openPlayer()
            case .closePlayer: leavePlayer()
            case .reselect: select(tab)
            case .back: back()
            }
            if request == .lyrics { router.lyricsRequested = true }
        }
        .modifier(LibraryPresenter())
        .onAppear(perform: restorePaths)
        .onChange(of: paths) { _, now in
            // A stack holding a page that cannot be kept starts afresh next time.
            let byName = Dictionary(uniqueKeysWithValues: now.compactMap { entry in
                entry.value.codable.map { (entry.key.rawValue, $0) }
            })
            savedPaths = try? JSONEncoder().encode(byName)
        }
        .task(id: session.activeId) { await downloads.resume() }
        // The server's own updates are followed from the start, for the Settings tab's badge.
        .task { serverUpdates.start(session) }
        .task { ListenBrainzSync.shared.start() }
        .onChange(of: session.client == nil) { _, _ in Task { await downloads.resume() } }
        .onChange(of: scenePhase, initial: true) { _, phase in
            downloads.setForeground(phase == .active)
            serverDownloads.setForeground(phase == .active)
            if phase == .active { Task { await session.readServerOnReturn() } }
        }
        .onChange(of: serverDownloadsKey, initial: true) {
            serverDownloads.sessionChanged()
            liveLists.accountChanged()
        }
        .onChange(of: router.serverDownloads) { _, page in
            guard let page else { return }
            router.serverDownloads = nil
            serverDownloads.show(page)
        }
        .sheet(isPresented: Binding(get: { serverDownloads.view != nil }, set: { if !$0 { serverDownloads.close() } })) {
            ServerDownloadsSheet()
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .modifier(CodeSheetHost())
        // Each form is a page with a model of its own: a link or an ask that replaces the form showing
        // draws the new form, never the last one's page.
        .fullScreenCover(item: Bindable(router).signIn) { form in
            SignInView(form: form, session: session) { notice in
                if let notice { router.done(notice) }
            }
            .id(form.id)
            .environment(drift)
        }
        // A server app start did not sign in to again asks for its sign-in form with why, the same
        // ask a switch to it makes: behind an open sign-in or a link's form it waits as a message.
        .task {
            if case .needsPassword(let server, let note)? = session.takeStartAsk() { router.askSignIn(serverId: server.id, note: note) }
        }
    }

    /// The server in use as the downloads sheet follows it: which, signed in or not, and what it
    /// lists.
    private var serverDownloadsKey: String {
        "\(session.activeId ?? "")|\(session.client != nil)|\(session.profile?.extensions.joined(separator: ",") ?? "-")"
    }

    /// Every tab's stack, each keeping its pages while another tab is in front. The system style
    /// keeps the system `TabView` and its own transition. The floating glass style keeps a plain
    /// stack and Octo's original bar in `BarHost`, with the system's fade and scale run on the
    /// navigation layers so no tab bar sits behind it and a tap answers at once.
    @ViewBuilder
    private var tabs: some View {
        if settings.tabBarStyle == .floatingGlass {
            ZStack {
                ForEach(AppTab.allCases, id: \.self) { item in
                    floatingTab(item)
                }
            }
            .environment(\.barCovered, playerOpen && hasTrack)
            .onChange(of: playerOpen && hasTrack, initial: true) { _, open in playerShown(open) }
        } else {
            TabView(selection: tabSelection) {
                Tab("Home", systemImage: SettingsIcon.home, value: AppTab.home) {
                    tabContent(.home)
                }
                Tab("Search", systemImage: SettingsIcon.search, value: AppTab.search) {
                    tabContent(.search)
                }
                Tab("Library", systemImage: SettingsIcon.library, value: AppTab.library) {
                    tabContent(.library)
                }
                Tab("Settings", systemImage: "gearshape", value: AppTab.settings) {
                    tabContent(.settings)
                }
                .badge(serverUpdates.showsDot ? 1 : 0)
            }
            .tint(OctoColor.accent)
            .tabBarMinimizeBehavior(.onScrollDown)
            .octoBottomAccessory(isEnabled: player.current != nil && selectionBar.selecting == nil) {
                MiniPlayerAccessory(open: openPlayer)
            }
            .toolbar(selectionBar.selecting != nil ? .hidden : .visible, for: .tabBar)
            .environment(\.barCovered, playerOpen && hasTrack)
            .onChange(of: playerOpen && hasTrack, initial: true) { _, open in playerShown(open) }
        }
    }

    /// One tab's stack for the system tab view.
    private func tabContent(_ item: AppTab) -> some View {
        TabContent(item: item, path: paths[item] ?? NavigationPath(),
                   setPath: { paths[item] = $0 },
                   front: tab == item, covered: pagesCovered, bottomExtra: 0)
    }

    /// One tab's stack for the floating glass bar.
    private func floatingTab(_ item: AppTab) -> some View {
        let front = tab == item
        let leaves = leaving == item
        return FloatingTab(item: item, front: front, leaves: leaves, covered: pagesCovered,
                           path: paths[item] ?? NavigationPath(), setPath: { paths[item] = $0 },
                           bottomExtra: selectionBar.selecting == nil ? ShellMeasures.floatingBarInset : 0,
                           showsBackdrop: !(leaving != nil && (front || leaves)),
                           onLeaveEnd: { finishLeaving(item) })
            .equatable()
    }

    /// The leaving tab's fade finished: restore the front tab's outer backdrop and let the old tab
    /// wrapper hide, unless a newer switch has already taken over the leaving slot.
    private func finishLeaving(_ item: AppTab) {
        guard leaving == item else { return }
        leaving = nil
    }

    /// Brings every tab's stack back as it was when the scene was last kept, unless recent instant
    /// exits asked for a clean Home start.
    private func restorePaths() {
        if Launch.shared.consumeSafeStart() {
            tab = .home
            bar.player = false
            playerOpen = false
            savedPaths = nil
            paths = [:]
            return
        }
        guard paths.isEmpty, let savedPaths,
              let byName = try? JSONDecoder().decode([String: NavigationPath.CodableRepresentation].self, from: savedPaths)
        else { return }
        var restored: [AppTab: NavigationPath] = [:]
        for (name, stack) in byName {
            if let item = AppTab(rawValue: name) { restored[item] = NavigationPath(stack) }
        }
        paths = restored
    }

    /// The tab view's selection. Choosing the tab already in use asks for its first page again,
    /// as a tap on the active tab does on iOS; a different tab switches to it.
    private var tabSelection: Binding<AppTab> {
        Binding(get: { tab }, set: { chosen in
            if chosen == tab { select(chosen) } else { tab = chosen }
        })
    }

    /// A tab asked for from code: its first page, or the tab itself. Taps on the system bar go
    /// through `tabSelection`; the floating bar calls this directly. Either folds the floating
    /// bar's small player back into the round button.
    private func select(_ item: AppTab) {
        bar.player = false
        if item == tab {
            if paths[item]?.isEmpty == false {
                paths[item] = NavigationPath()
            } else if settings.tabBarStyle == .floatingGlass {
                reselects += 1
            }
        } else {
            if settings.tabBarStyle == .floatingGlass { leaving = tab }
            tab = item
        }
    }

    /// With a song loaded the round button grows into the small player; with nothing loaded it
    /// shuffles the whole library.
    private func roundButton() {
        if hasTrack {
            bar.player = true
        } else {
            Task { await player.shuffleLibrary() }
        }
    }

    /// Asked for, the player opens; with nothing loaded it waits and opens when a song loads.
    private func openPlayer() {
        guard !playerOpen else { return }
        // From the small player the cover takes off first, and the player is built a frame
        // later under it, so its building never holds the cover still.
        guard hasTrack, CoverFlight.shared.launch(flightKey(player.current)) else {
            playerOpen = true
            return
        }
        openingSoon?.cancel()
        openingSoon = Task {
            try? await Task.sleep(for: .milliseconds(playerBuildDelayMs))
            guard !Task.isCancelled else { return }
            playerOpen = true
        }
    }

    /// The player opened or closed: mounted at once on opening (a fresh one when the last still
    /// lingers), and on closing taken down and the pages woken 0.7 s later, once the cover is home.
    private func playerShown(_ open: Bool) {
        takeDown?.cancel()
        ThemeState.shared.setPlayerOpen(open)
        guard open || playerMounted else {
            pagesCovered = false
            return
        }
        FullRate.hold(ms: 700)
        PlayerMotion.shared.moved(for: open ? PlayerMotionClock.openSeconds : PlayerMotionClock.closeSeconds)
        if open {
            playerOpening += 1
            playerMounted = true
            pagesCovered = true
            return
        }
        guard playerMounted else {
            pagesCovered = false
            return
        }
        takeDown = Task {
            try? await Task.sleep(for: .milliseconds(700))
            guard !Task.isCancelled else { return }
            playerMounted = false
            pagesCovered = false
        }
    }

    private func closePlayer() { playerOpen = false }

    /// Closes the player the way it closes itself, the cover flying home and the background
    /// drawing back, whatever asks.
    private func leavePlayer() {
        if playerOpen && hasTrack {
            PlayerDrive.shared.ask("close")
        } else {
            closePlayer()
        }
    }

    /// Back: a sheet opened from code first, then the player, then the page on top; at the first
    /// page of another tab, Home.
    private func back() {
        if overlays.back() { return }
        if playerOpen && hasTrack {
            leavePlayer()
        } else if paths[tab]?.isEmpty == false {
            paths[tab]?.removeLast()
        } else if tab != .home {
            select(.home)
        }
    }
}

/// The floating bar with what only it watches: whether the small player shows, kept through a
/// relaunch of the scene, and the film the song tints its glass with.
private struct BarHost: View {
    let mode: BarMode
    let tab: AppTab
    let select: (AppTab) -> Void
    let dragSelect: (AppTab) -> Void
    let roundButton: () -> Void
    let openPlayer: () -> Void
    @SceneStorage("bar.player") private var saved = false
    @Environment(Player.self) private var player
    @Environment(AmbientSettings.self) private var ambience
    @Environment(ArtworkColorStore.self) private var colorStore
    @Environment(\.octoPalette) private var palette

    var body: some View {
        let film = BarFilm.color(settings: ambience, store: colorStore, player: player, palette: palette)
        OctoBar(tab: tab, playerMode: mode.player ?? saved, select: select, dragSelect: dragSelect,
                roundButton: roundButton, showTabs: { mode.player = false }, openPlayer: openPlayer, film: film)
            .animation(.octoTween(fixed: AmbientTiming.crossMs), value: film)
            .onChange(of: mode.player) { _, now in if let now { saved = now } }
            .task(id: player.current != nil) { if player.current != nil { await WashGPU.prepare() } }
    }
}

/// One tab's stack in the system tab view. The stack is drawn again only for a change of its own
/// pages; the small wake view follows whether this tab is in front and uncovered.
private struct TabContent: View {
    let item: AppTab
    let path: NavigationPath
    let setPath: (NavigationPath) -> Void
    let front: Bool
    let covered: Bool
    let bottomExtra: CGFloat
    @State private var wake = TabWake()

    var body: some View {
        TabStack(item: item, path: path, setPath: setPath, wake: wake, bottomExtra: bottomExtra, stackBox: nil)
            .equatable()
            .background { PageBackdrop(page: item.rootPage, route: nil) }
            .background { WakeSetter(active: front && !covered, wake: wake) }
    }
}

/// One tab in the floating glass bar's plain stack. It is drawn again only for its own pages or
/// when it is coming or going; the navigation layer runs the fade and scale as a finished picture.
private struct FloatingTab: View, Equatable {
    let item: AppTab
    let front: Bool
    /// It was in front before the last change: coming straight back, it is already full size.
    let leaves: Bool
    let covered: Bool
    let path: NavigationPath
    let setPath: (NavigationPath) -> Void
    let bottomExtra: CGFloat
    /// The backdrop behind the whole stack stays out of a tab cross-fade, so the incoming tab's
    /// backdrop does not cover the outgoing tab while both fade. The stack's own page backdrops
    /// still cross-fade with their layers.
    let showsBackdrop: Bool
    let onLeaveEnd: () -> Void
    @State private var stackBox = TabStackBox()
    @State private var wake = TabWake()

    nonisolated static func == (a: FloatingTab, b: FloatingTab) -> Bool {
        a.item == b.item && a.front == b.front && a.leaves == b.leaves && a.path == b.path
            && a.bottomExtra == b.bottomExtra && a.showsBackdrop == b.showsBackdrop
            && (a.front && !a.covered) == (b.front && !b.covered)
    }

    var body: some View {
        TabStack(item: item, path: path, setPath: setPath, wake: wake, bottomExtra: bottomExtra, stackBox: stackBox)
            .equatable()
            .background {
                if showsBackdrop { PageBackdrop(page: item.rootPage, route: nil) }
            }
            .background { WakeSetter(active: front && !covered, wake: wake) }
            .background {
                TabChange(front: front, leaves: leaves, onLeaveEnd: onLeaveEnd)
                    .environment(\.tabStackBox, stackBox)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
            .opacity(front || leaves ? 1 : 0)
            .allowsHitTesting(front)
            .accessibilityHidden(!front)
    }
}

private struct TabStack: View, Equatable {
    let item: AppTab
    let path: NavigationPath
    let setPath: (NavigationPath) -> Void
    let wake: TabWake
    let bottomExtra: CGFloat
    let stackBox: TabStackBox?

    nonisolated static func == (a: TabStack, b: TabStack) -> Bool {
        a.item == b.item && a.path == b.path && a.bottomExtra == b.bottomExtra
    }

    var body: some View {
        NavigationStack(path: Binding(get: { path }, set: { newPath in setPath(newPath) })) {
            TabRoot(item: item).equatable().rootPage(showsBar: item != .search)
                .background { NavigationBackdrop() }
                // The root's scroll view needs its own backdrop to show the glow through; the
                // backdrop behind the stack keeps the glow during a push or pop. Both use the
                // same page, so they match.
                .background { PageBackdrop(page: item.rootPage, route: nil) }
                .routes()
                .background {
                    if let stackBox {
                        TabStackProbe(box: stackBox).allowsHitTesting(false).accessibilityHidden(true)
                    }
                }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if bottomExtra > 0 {
                Color.clear.frame(height: bottomExtra).allowsHitTesting(false).accessibilityHidden(true)
            }
        }
        .environment(\.tabWake, wake)
        .environment(\.tabID, item)
    }
}

/// Per-tab reference to its `UINavigationController`'s root layer so `TabChange` animates the
/// finished page without drawing the stack again.
@MainActor
final class TabStackBox {
    weak var navigationLayer: CALayer?
}

/// Captures the owning `UINavigationController.view.layer` inside `TabStack` once when mounted.
struct TabStackProbe: UIViewRepresentable {
    let box: TabStackBox

    func makeUIView(context: Context) -> Probe {
        let view = Probe()
        view.isUserInteractionEnabled = false
        view.box = box
        return view
    }

    func updateUIView(_ view: Probe, context: Context) {
        view.box = box
        view.record()
    }

    final class Probe: UIView {
        weak var box: TabStackBox?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            record()
        }

        func record() {
            guard window != nil else { return }
            var responder: UIResponder? = self
            while let current = responder, !(current is UINavigationController) { responder = current.next }
            if let layer = (responder as? UINavigationController)?.view.layer {
                box?.navigationLayer = layer
            }
        }
    }
}

/// A change of tab in the floating glass bar: the stack coming to the front fades in and grows
/// from just under full size, and the one leaving fades out. The system moves both as finished
/// pictures; run as a view's animation, every page would be laid out again for each frame. There
/// is no delay, so a tap answers at once.
struct TabChange: UIViewRepresentable {
    let front: Bool
    /// It was in front before the last change: coming straight back, it is already full size.
    let leaves: Bool
    /// Called when the leaving layer's fade finishes, so the shell can clear `leaving` on the
    /// animation's own clock, including Reduce Motion's shorter fade.
    let onLeaveEnd: () -> Void
    @Environment(\.motionScale) private var motion
    @Environment(\.tabStackBox) private var stackBox

    func makeUIView(context: Context) -> Probe {
        let probe = Probe()
        probe.isUserInteractionEnabled = false
        probe.front = front
        probe.stackBox = stackBox
        probe.onLeaveEnd = onLeaveEnd
        return probe
    }

    func updateUIView(_ probe: Probe, context: Context) {
        probe.stackBox = stackBox
        probe.onLeaveEnd = onLeaveEnd
        if front != probe.front {
            if let layer = probe.targetLayer {
                let from = layer.presentation()?.opacity ?? layer.opacity
                if front {
                    Self.run(on: layer, "opacity", from: probe.leaves ? from : 0, to: 1, motion.ms(200), OctoEasing.standard)
                    if !probe.leaves {
                        Self.run(on: layer, "transform.scale", from: Float(motion.scale(0.97)), to: 1, motion.ms(240), OctoEasing.spring)
                    }
                } else if leaves {
                    Self.run(on: layer, "opacity", from: from, to: 0, motion.ms(200), OctoEasing.standard,
                             completion: probe.onLeaveEnd)
                }
            } else if !front, leaves {
                DispatchQueue.main.async(execute: probe.onLeaveEnd)
            }
        }
        probe.front = front
        probe.leaves = leaves
    }

    private static func run(on layer: CALayer, _ path: String, from: Float, to: Float, _ ms: Int, _ curve: EasingCurve,
                            completion: (() -> Void)? = nil) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer.setValue(to, forKeyPath: path)
        CATransaction.commit()
        guard ms > 0, from != to else {
            layer.removeAnimation(forKey: "octo.\(path)")
            if let completion { DispatchQueue.main.async(execute: completion) }
            return
        }
        let change = CABasicAnimation(keyPath: path)
        change.fromValue = from
        change.toValue = to
        change.duration = Double(ms) / 1_000
        change.timingFunction = CAMediaTimingFunction(controlPoints: Float(curve.x1), Float(curve.y1), Float(curve.x2), Float(curve.y2))
        CATransaction.begin()
        if let completion { CATransaction.setCompletionBlock(completion) }
        layer.add(change, forKey: "octo.\(path)")
        CATransaction.commit()
    }

    final class Probe: UIView {
        var front = false
        var leaves = false
        var onLeaveEnd: () -> Void = {}
        weak var stackBox: TabStackBox?

        var targetLayer: CALayer? { stackBox?.navigationLayer ?? stack?.layer }

        var stack: UIView? {
            var responder: UIResponder? = self
            while let current = responder, !(current is UINavigationController) { responder = current.next }
            return (responder as? UINavigationController)?.view
        }
    }
}

/// Keeps a tab's background work awake only while the tab is in front and the player is not
/// covering it, without drawing the tab's stack again.
private struct WakeSetter: View {
    let active: Bool
    let wake: TabWake

    var body: some View {
        Color.clear
            .onChange(of: active, initial: true) { _, now in wake.awake = now }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

/// The small player above the tab bar while a song is loaded.
private struct MiniPlayerAccessory: View {
    let open: () -> Void

    var body: some View {
        MiniPlayerPill(shown: true, open: open)
            .frame(height: ShellMeasures.barHeight)
            .barSwipes(enabled: true, openPlayer: open)
    }
}

private extension View {
    /// The system's bottom accessory, hidden when no song is loaded or the selection bar takes the
    /// bottom of the screen. The enabled form arrives in iOS 26.1; earlier systems draw nothing
    /// when it is off.
    @ViewBuilder
    func octoBottomAccessory<Content: View>(isEnabled: Bool, @ViewBuilder content: () -> Content) -> some View {
        if #available(iOS 26.1, *) {
            tabViewBottomAccessory(isEnabled: isEnabled, content: content)
        } else {
            tabViewBottomAccessory {
                if isEnabled { content() }
            }
        }
    }
}

/// A place at the bottom right just above the bar, 20 points in, for a small pill.
struct AboveBarTrailing<Content: View>: View {
    var lift: CGFloat = ShellMeasures.aboveBar
    @ViewBuilder var content: Content

    var body: some View {
        content
            .padding(.trailing, ShellMeasures.sideMargin)
            .padding(.bottom, lift)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            .ignoresSafeArea(.container, edges: .bottom)
            .ignoresSafeArea(.keyboard)
    }
}

extension View {
    /// Every page a tab can open, each under the system bar with its glass back button.
    func routes() -> some View {
        navigationDestination(for: Route.self) { route in
            Group {
                switch route {
                case .album(let album): AlbumView(album: album)
                case .artist(let id, let name): ArtistView(id: id, name: name)
                case .playlist(let playlist): PlaylistView(playlist: playlist)
                case .artists: ArtistsView()
                case .albums: AlbumsView()
                case .playlists: PlaylistsView()
                case .favorites: FavoritesView()
                case .library(let page): LibraryPageView(page: page)
                case .onlineAlbum(let id, let name): OnlineAlbumView(id: id, name: name)
                case .onlineArtist(let id, let name): OnlineArtistView(id: id, name: name)
                case .charts: ChartsView()
                case .liveList(let id): LiveListView(id: id)
                case .liveListEditor(let id): LiveListEditView(id: id)
                case .liveListFrom(let query): LiveListEditView(id: nil, start: LibraryQuery.fromJSON(query))
                case .sound: SoundPage()
                case .homeSections: HomeSectionsPage()
                case .liveRadioNear: LiveRadioPage()
                }
            }
            // Pages without artwork at the top have their title on the back button's line.
            .detailPage(ownBack: route.ownsBack)
            .background { PageBackdrop(page: route.ambientPage, route: route) }
        }
    }
}

/// What every page sits on: the plain background, and over it the artwork's glow for the page.
struct PageBackdrop: View {
    let page: AmbientPage?
    let route: Route?
    @Environment(\.tabWake) private var tabWake
    @Environment(\.shellAwake) private var fallbackAwake

    var body: some View {
        ZStack {
            Rectangle().fill(OctoColor.background)
            AmbientBackdrop(page: page, route: route, awake: tabWake?.awake ?? fallbackAwake)
        }
        .ignoresSafeArea()
    }
}

/// The full player as the shell holds it. The shell is drawn again whenever anything it watches
/// changes; the player is not drawn again with it, only when something the player itself watches
/// changes, since laying the whole player out takes several frames.
private struct PlayerHost: View, Equatable {
    let dismiss: () -> Void

    nonisolated static func == (lhs: PlayerHost, rhs: PlayerHost) -> Bool { true }

    var body: some View { NowPlayingView(dismiss: dismiss) }
}

/// Calls `action` when the page wakes (the player stops covering it, or its tab comes back), and
/// with `alsoOnActive` when the app comes back while the page is awake. Only this small view
/// watches, so waking never lays the whole page out again.
struct WakeWatch: View {
    var alsoOnActive = false
    let action: () -> Void
    @Environment(\.tabWake) private var tabWake
    @Environment(\.shellAwake) private var fallbackAwake
    @Environment(\.scenePhase) private var scenePhase

    private var awake: Bool { tabWake?.awake ?? fallbackAwake }

    var body: some View {
        Color.clear
            .onChange(of: awake) { _, now in if now { action() } }
            .onChange(of: scenePhase) { _, phase in if alsoOnActive && phase == .active && awake { action() } }
    }
}

/// A tab's first page. It takes nothing from the shell but which tab it is, so the shell being
/// drawn again (the player opening or closing, a song changing) never lays the page out again;
/// the page still redraws for everything it watches itself.
private struct TabRoot: View, Equatable {
    let item: AppTab

    var body: some View {
        switch item {
        case .home: HomeView()
        case .search: SearchView()
        case .library: LibraryView()
        case .settings: SettingsView()
        }
    }
}

extension Route {
    /// Whether the page's title sits on the back button's line. Pages under artwork (an album, an
    /// artist, a playlist, a live list) start under the status bar instead.
    var ownsBack: Bool {
        switch self {
        case .album, .artist, .playlist, .onlineAlbum, .onlineArtist, .liveList: false
        case .library(let page): page.ownsBack
        case .artists, .albums, .playlists, .favorites, .charts, .liveListEditor, .liveListFrom, .sound, .homeSections,
             .liveRadioNear: true
        }
    }
}
