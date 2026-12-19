import OctoKit
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

@main
struct OctoApp: App {
    @UIApplicationDelegateAdaptor(OctoAppDelegate.self) private var appDelegate
    /// The launch: the shell, and every part once the library has opened.
    @State private var launch: Launch

    init() {
        _launch = State(initialValue: Launch.shared)
    }

    var body: some Scene {
        WindowGroup {
            LaunchRoot(launch: launch)
        }
        .backgroundTask(.appRefresh(FamilyNotices.taskId)) {
            await Diagnostics.shared.note(.refresh)
            // A refresh that started the app waits for its parts, until the task's own end.
            guard await Launch.shared.parts() != nil else { return }
            await FamilyNotices.check()
            await FamilyNotices.scheduleNext()
        }
    }
}

/// The launch shell until the parts are made, then the library; the one link handler for both.
private struct LaunchRoot: View {
    let launch: Launch

    var body: some View {
        ZStack {
            if let parts = launch.built {
                PartsRoot(parts: parts)
                    .onAppear { launch.libraryShown() }
            } else {
                LaunchShell(line: launch.line)
            }
        }
        .onOpenURL { url in launch.open(url) }
    }
}

/// The library, with every part in the pages' environment.
private struct PartsRoot: View {
    let parts: AppParts
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        stores
            .background(HiddenVolumeView().frame(width: 1, height: 1).opacity(0.01).accessibilityHidden(true))
            .onChange(of: scenePhase, initial: true) { _, phase in parts.connect.scene(phase) }
            .environment(parts.connect)
            .environment(parts.overlays)
            .environment(parts.motion)
            .environment(parts.ambience)
            .environment(parts.pageArtworks)
            .environment(parts.artworkColors)
            .environment(parts.selectionBar)
            .environment(parts.selectionActions)
            .environment(parts.libraryActions)
            .environment(parts.libraryActions.state)
            .environment(parts.accounts)
            .task { parts.accounts.start() }
            .motionScaled(parts.motion)
            #if DEBUG
            .task { PlaybackDrive.install(player: parts.player, router: parts.router, overlays: parts.overlays)
                    SystemDrive.install(router: parts.router)
                    await Drive.run(session: parts.session, player: parts.player, router: parts.router, motion: parts.motion,
                                     overlays: parts.overlays, ambience: parts.ambience, selectionBar: parts.selectionBar) }
            #endif
    }

    private var stores: some View {
        RootView()
            .environment(parts.session)
            .environment(parts.player)
            .environment(parts.router)
            .environment(parts.lyrics)
            .environment(parts.sound)
            .environment(parts.downloads)
            .dataEnvironment(parts.data)
            .environment(parts.discovery)
            .environment(parts.serverDownloads)
            .environment(parts.liveLists)
            .environment(parts.liveLibrary)
            .environment(parts.artistExtras)
    }
}

/// Octo opens on its library whether or not a server is signed in; a server is an add-on. It is
/// drawn in the theme `ThemeState` resolves.
struct RootView: View {
    var body: some View {
        MainShell()
            .systemEntries()
            .keepsLanguage()
            .keepsTheme()
    }
}
