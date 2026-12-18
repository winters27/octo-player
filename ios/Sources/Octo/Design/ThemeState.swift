import Observation
import OctoKit
import SwiftUI
import UIKit

/// The theme showing and every color it draws, read wherever the app draws. Its palette is
/// computed from `AppSettings.shared`, the phone's light or dark mode and the playing cover's
/// color, never copied, so a change anywhere redraws what shows it. It is also the one writer of
/// the windows' light or dark style.
@MainActor
@Observable
final class ThemeState {
    static let shared = ThemeState()

    /// Whether the phone is in dark mode, as its window scene says.
    private(set) var deviceDark: Bool
    /// The playing cover's most vivid color, or nil while nothing with a cover plays.
    private(set) var artSeed: UInt32?
    /// Whether the full player is open; the message window then stays over the art.
    private(set) var playerOpen = false

    @ObservationIgnored private var cached: (key: PaletteKey, palette: ResolvedPalette)?
    @ObservationIgnored private var scenes: [ObjectIdentifier: SceneEntry] = [:]
    @ObservationIgnored private var disconnectObserver: NSObjectProtocol?
    @ObservationIgnored private var launchCovered = false

    private struct SceneEntry {
        weak var scene: UIWindowScene?
        weak var toastWindow: UIWindow?
        var traitRegistration: (any UITraitChangeRegistration)?
    }

    private init() {
        deviceDark = UITraitCollection.current.userInterfaceStyle != .light
        disconnectObserver = NotificationCenter.default.addObserver(
            forName: UIScene.didDisconnectNotification, object: nil, queue: .main
        ) { [weak self] note in
            guard let scene = note.object as? UIWindowScene else { return }
            MainActor.assumeIsolated {
                _ = self?.scenes.removeValue(forKey: ObjectIdentifier(scene))
            }
        }
    }

    /// The four stored theme fields.
    var themes: ThemeSettings { AppSettings.shared.player.themes }

    /// The theme showing: with Match the system on, the slot for the phone's mode.
    var active: ThemeChoice { activeTheme(themes, deviceDark: deviceDark) }

    /// Every color the theme showing draws with the accent chosen.
    var resolved: ResolvedPalette {
        let prefs = AppSettings.shared.player
        let key = PaletteKey(theme: active, choice: prefs.accent, art: prefs.accent == .fromArt ? artSeed : nil, glass: prefs.glassTint)
        if let cached, cached.key == key { return cached.palette }
        let palette = resolvePalette(key.theme, key.choice, key.art, key.glass)
        cached = (key, palette)
        return palette
    }

    /// The palette for the message window: over the art while the full player is open.
    var toastPalette: ResolvedPalette { playerOpen ? overArtPalette(resolved) : resolved }

    /// The playing cover's color changed.
    func see(art: UInt32?) {
        guard art != artSeed else { return }
        artSeed = art
    }

    /// The full player opened or closed.
    func setPlayerOpen(_ open: Bool) {
        guard open != playerOpen else { return }
        playerOpen = open
        styleWindows()
    }

    /// Follows the device's light or dark mode through each attached `scene`, and styles its windows.
    func attach(_ scene: UIWindowScene) {
        let key = ObjectIdentifier(scene)
        if scenes[key]?.traitRegistration == nil {
            deviceChanged(scene.traitCollection.userInterfaceStyle != .light)
            let reg = scene.registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (scene: UIWindowScene, _: UITraitCollection) in
                MainActor.assumeIsolated {
                    ThemeState.shared.deviceChanged(scene.traitCollection.userInterfaceStyle != .light)
                }
            }
            var entry = scenes[key] ?? SceneEntry()
            entry.scene = scene
            entry.traitRegistration = reg
            scenes[key] = entry
        }
        styleWindows()
    }

    /// The message window for a scene, which goes dark while the full player is open.
    func adoptToast(_ window: UIWindow) {
        guard let scene = window.windowScene else { return }
        let key = ObjectIdentifier(scene)
        var entry = scenes[key] ?? SceneEntry(scene: scene)
        entry.scene = scene
        entry.toastWindow = window
        scenes[key] = entry
        styleWindows()
    }

    private func deviceChanged(_ dark: Bool) {
        guard dark != deviceDark else { return }
        deviceDark = dark
        styleWindows()
    }

    /// Sets each window of every attached scene light or dark: the theme's kind, or the device's own
    /// while Match the system is on; the message window dark while the full player is open.
    func styleWindows() {
        let settings = themes
        let style: UIUserInterfaceStyle = settings.match ? .unspecified : (active.light ? .light : .dark)
        let page = UIColor(resolved.color(.background))
        scenes = scenes.filter { $0.value.scene != nil }
        for entry in scenes.values {
            guard let scene = entry.scene else { continue }
            let toastWindow = entry.toastWindow
            for window in scene.windows {
                let wanted: UIUserInterfaceStyle = window === toastWindow && playerOpen ? .dark : style
                if window.overrideUserInterfaceStyle != wanted { window.overrideUserInterfaceStyle = wanted }
                // The page's own color behind the app view, so no part of the main window shows
                // black. Overlay windows (the status bar over the player, the message window) stay
                // clear, or they would cover the whole screen with this color.
                if window !== toastWindow, window.windowLevel == .normal, window.backgroundColor != page {
                    window.backgroundColor = page
                }
            }
        }
    }

    /// Whether the launch screen still has to fade into the theme's page: true once, on the first
    /// look.
    func takeLaunchCover() -> Bool {
        guard !launchCovered else { return false }
        launchCovered = true
        return true
    }

    private struct PaletteKey: Equatable {
        let theme: ThemeChoice
        let choice: AccentChoice
        let art: UInt32?
        let glass: Bool
    }
}

/// Keeps the app drawn in the theme and accent Appearance chose: hands `ThemeState` the playing
/// cover's brightest color while the accent follows it, provides the palette, tints the system's
/// own controls, keeps the windows' style and fades the launch screen into the theme's page.
/// Placed once, at the root.
struct KeepTheme: ViewModifier {
    @Environment(Player.self) private var player
    @Environment(ArtworkColorStore.self) private var colorStore
    @State private var settings = AppSettings.shared
    @State private var theme = ThemeState.shared

    func body(content: Content) -> some View {
        let prefs = settings.player
        // The cover's colors are only asked for while the accent follows them.
        let art: UInt32? = prefs.accent == .fromArt ? coverSeed(player.current?.coverArt) : nil
        let palette = theme.resolved
        content
            .environment(\.octoPalette, palette)
            .tint(palette.color(.accent))
            .overlay { LaunchFade() }
            .background { ThemeWindowProbe() }
            .onChange(of: art, initial: true) { _, seed in theme.see(art: seed) }
            .onChange(of: WindowStyleAsk(themes: prefs.themes, active: theme.active, page: palette.page), initial: true) { _, _ in theme.styleWindows() }
    }

    /// The cover's most vivid color, or none for music without artwork or before it is read.
    private func coverSeed(_ coverId: String?) -> UInt32? {
        guard let coverId, let colors = colorStore.colors(for: coverId), colors != .quiet, colors.mesh.count > 1 else { return nil }
        return 0xFF00_0000 | colors.mesh[1]
    }

    private struct WindowStyleAsk: Equatable {
        let themes: ThemeSettings
        let active: ThemeChoice
        let page: UInt32
    }
}

/// The launch screen laid over the first frame, its picture with it, fading into the theme's page
/// in 0.25 s. Drawn only on a cold launch.
private struct LaunchFade: View {
    @State private var covers = ThemeState.shared.takeLaunchCover()

    var body: some View {
        ZStack {
            if covers { LaunchPage().transition(.opacity) }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .task {
            guard covers else { return }
            withAnimation(.linear(duration: 0.25)) { covers = false }
        }
    }
}

/// Hands `ThemeState` the window scene once the root is in a window.
private struct ThemeWindowProbe: UIViewRepresentable {
    func makeUIView(context: Context) -> ProbeView {
        let view = ProbeView()
        view.isUserInteractionEnabled = false
        return view
    }

    func updateUIView(_ view: ProbeView, context: Context) {}

    final class ProbeView: UIView {
        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard let scene = window?.windowScene else { return }
            ThemeState.shared.attach(scene)
        }
    }
}

extension View {
    /// Draws the app in the chosen theme and accent. Placed once, at the root.
    func keepsTheme() -> some View { modifier(KeepTheme()) }
}
