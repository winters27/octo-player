import MediaPlayer
import Observation
import OctoIntents
import OctoKit
import OctoSystem
import os
import SwiftUI
import UIKit

/// What an open of the catalog hands the launch: the opened catalog and the old marks read for it.
struct LaunchOpened: Sendable {
    let catalog: OpenedCatalog
    let legacy: LegacyMarks
}

/// One open's answer, with what its log line says.
private struct OpenOutcome: Sendable {
    let answer: LaunchOpenAnswer<LaunchOpened>
    let result: CatalogOpenResult
    let code: Int32
}

/// The app until its parts exist, and the one way to them. It holds the diagnostics, the
/// first-active gate and the launch gate: nothing that reads or writes the app's stores is made
/// until the phone has been unlocked since it started and the catalog has opened off the main
/// thread; then every part is made once. Every way in that comes earlier (a link, a quick
/// action, Siri, an App Intent, a button on the lock screen or the headphones, a tapped notice,
/// the background refresh, the downloads' events, the car) waits here or is held here.
@Observable
@MainActor
final class Launch {
    static let shared = Launch()

    /// Opens at the app's first active, for the work that waits for the listener.
    let activity = AppActivityGate()
    /// Every part, once made.
    private(set) var built: AppParts? = nil
    /// The words the launch shell shows under its picture, if any.
    private(set) var line: LaunchLine? = nil
    /// The words the car's screen shows while the parts are not made, if any.
    private(set) var carLine: LaunchLine? = nil

    private typealias Gate = LaunchGate<LaunchOpened, AppParts>
    @ObservationIgnored private var gate: Gate! = nil
    /// A quick action the app was opened with before its parts existed.
    @ObservationIgnored private var pendingShortcut: LauncherShortcut? = nil
    /// Links opened before the library was on screen, in order.
    @ObservationIgnored private var inbox: [URL] = []
    /// Notices tapped before the library was on screen, in order.
    @ObservationIgnored private var noticesTapped: [NoticeDestination] = []
    /// The system's handlers for the downloads' background events, called once they are handled.
    @ObservationIgnored private var downloadHandlers: [() -> Void] = []
    /// The buttons held until the player takes them, by the token each target was given.
    @ObservationIgnored private var remoteTargets: [(command: MPRemoteCommand, target: Any)] = []
    @ObservationIgnored private var observers: [any NSObjectProtocol] = []
    @ObservationIgnored private var opens = 0
    @ObservationIgnored private var activeSeen = false
    @ObservationIgnored private var libraryOnScreen = false
    @ObservationIgnored private var activeNoted = false
    @ObservationIgnored private var safeStartPending = false
    private let started = ContinuousClock.now

    private static let log = Logger(subsystem: "app.winters.octo", category: "drive")

    private init() {
        Diagnostics.shared.start()
        MemoryRelief.shared.startSampling()
        Diagnostics.shared.phase(.`init`)
        safeStartPending = LaunchRecord.needsSafeStart(LaunchRecord.read(DiagnosticsFiles.launch) ?? [],
                                                       excludingPid: ProcessInfo.processInfo.processIdentifier)
        let shell = Self.driveShell()
        gate = Gate(shell: shell, effects: Gate.Effects(
            probe: { [unowned self] startedLocked in self.probe(startedLocked: startedLocked) },
            open: { [unowned self] in self.startOpen() },
            build: { [unowned self] opened, held in self.build(opened, held: held) },
            after: { seconds, run in Self.after(seconds, run) },
            now: { [unowned self] in self.seconds() },
            changed: { [unowned self] in self.mirror() }))
        line = gate.line
        carLine = gate.carLine
        if let shell {
            // A debug walk's shell state: its words and nothing else, no probe, open or part.
            Self.log.info("drive shell \(shell.rawValue, privacy: .public)")
            return
        }
        listenToDoors()
        holdRemoteCommands()
        OctoIntentHost.waitForApp = { [unowned self] in
            Diagnostics.shared.note(.intent)
            if await self.parts(within: 5) != nil { return .ready }
            return Self.readiness(self.gate.readiness)
        }
        gate.start()
    }

    // MARK: The parts

    /// The parts, waiting for them when they are not made yet: a door that probes and opens the
    /// library when nothing is open. Nil after a newer library, and for a waiter whose task is
    /// canceled.
    func parts() async -> AppParts? {
        await gate.parts()
    }

    /// The parts, waiting at most `seconds` for them.
    func parts(within seconds: Double) async -> AppParts? {
        if let built { return built }
        return await withTaskGroup(of: AppParts?.self) { group in
            group.addTask { await self.parts() }
            group.addTask {
                try? await Task.sleep(for: .seconds(seconds))
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    private func probe(startedLocked: Bool) -> UnlockAnswer {
        let answer = UnlockProbe.probe(startedLocked: startedLocked)
        Diagnostics.shared.unlock(answer)
        return answer
    }

    /// Reads the old marks, which the probe has just said can be read, and opens the catalog on
    /// a utility task, off the main thread.
    private func startOpen() {
        let legacy = LegacyMarksReader.read()
        opens += 1
        let tries = opens
        Task.detached(priority: .utility) {
            let path = CatalogStore.defaultPath()
            let walKB = CatalogStore.walKB(path: path)
            let clock = ContinuousClock()
            let start = clock.now
            let outcome: OpenOutcome
            do {
                let opened = try CatalogStore.open(path: path, legacy: legacy)
                outcome = OpenOutcome(answer: .opened(LaunchOpened(catalog: opened, legacy: legacy)), result: opened.result,
                                      code: opened.code)
            } catch let unavailable as CatalogUnavailable {
                outcome = OpenOutcome(answer: .unavailable(code: unavailable.code), result: .unavailable, code: unavailable.code)
            } catch {
                outcome = CatalogOpenPolicy.classify(error) == .newer
                    ? OpenOutcome(answer: .newer, result: .newer, code: 0)
                    : OpenOutcome(answer: .unavailable(code: 0), result: .unavailable, code: 0)
            }
            let ms = Self.milliseconds(clock.now - start)
            await self.answered(outcome, ms: ms, walKB: walKB, tries: tries)
        }
    }

    private func answered(_ outcome: OpenOutcome, ms: Int, walKB: Int?, tries: Int) {
        Diagnostics.shared.catalogOpen(result: outcome.result, ms: ms, code: outcome.code, walKB: walKB, tries: tries)
        if case .opened(let opened) = outcome.answer {
            if let kb = opened.catalog.setAsideKB { Diagnostics.shared.catalogSetAside(kb: kb) }
            Diagnostics.shared.phase(.opened)
        }
        gate.openAnswered(outcome.answer)
        // A newer library makes no part, so no download session takes the system's events.
        if gate.newer { finishDownloadEvents() }
    }

    /// The old marks' keys go once the catalog took them; then every part is made.
    private func build(_ opened: LaunchOpened, held: HeldCommand.Kept?) -> AppParts {
        LegacyMarksReader.settle(after: opened.catalog, read: opened.legacy)
        let parts = AppParts.build(opened: opened.catalog, held: held)
        parts.entries.pendingShortcut = pendingShortcut
        pendingShortcut = nil
        return parts
    }

    private func mirror() {
        if built !== gate.built { built = gate.built }
        if line != gate.line {
            line = gate.line
            if let shown = gate.line { Diagnostics.shared.launchScreen(shown.rawValue) }
        }
        if carLine != gate.carLine { carLine = gate.carLine }
    }

    // MARK: Doors

    private func listenToDoors() {
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil,
                                            queue: .main) { [unowned self] _ in
            MainActor.assumeIsolated { self.gate.door() }
        })
        observers.append(center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil,
                                            queue: .main) { [unowned self] _ in
            MainActor.assumeIsolated { self.becameActive() }
        })
        observers.append(center.addObserver(forName: UIApplication.willResignActiveNotification, object: nil,
                                            queue: .main) { [unowned self] _ in
            MainActor.assumeIsolated { self.gate.resignedActive() }
        })
    }

    private func becameActive() {
        Diagnostics.shared.note(.foreground)
        activeSeen = true
        noteActive()
        activity.becameActive()
        gate.becameActive()
    }

    /// The window scene came to the front.
    func sceneWillEnterForeground() {
        Diagnostics.shared.note(.foreground)
        gate.door()
    }

    /// The car's screen connected: the first-active door, and a door for the launch gate (a car
    /// can connect with the phone locked, so it says nothing of the unlock), which probes again
    /// on its timer while the car stays connected.
    func carPlayConnected() {
        Diagnostics.shared.note(.carplay)
        activity.carPlayConnected()
        gate.carConnected()
    }

    /// The car's screen went away.
    func carPlayDisconnected() {
        gate.carDisconnected()
    }

    /// The `active` phase marks the library on screen in an active app, whichever came first.
    private func noteActive() {
        guard activeSeen, libraryOnScreen, !activeNoted else { return }
        activeNoted = true
        Diagnostics.shared.phase(.active)
    }

    // MARK: Ways in before the parts

    /// A link the app was opened with: held until the library is on screen.
    func open(_ url: URL) {
        if let built, libraryOnScreen {
            built.entries.open(url)
        } else {
            inbox.append(url)
        }
    }

    /// A notice tapped: held until the library is on screen, so the page it opens is never lost
    /// to a screen that is not up yet.
    func noticeTapped(_ to: NoticeDestination) {
        if let built, libraryOnScreen {
            built.entries.openNotice(to)
        } else {
            noticesTapped.append(to)
        }
    }

    /// Consumes the safe-start flag once after two or more consecutive instant exits, so the shell
    /// opens cleanly on Home instead of restoring scene state that may be triggering a launch loop.
    func consumeSafeStart() -> Bool {
        guard safeStartPending else { return false }
        safeStartPending = false
        return true
    }

    /// The library's first frame: the links and tapped notices that came before it, in order.
    func libraryShown() {
        guard let built, !libraryOnScreen else { return }
        libraryOnScreen = true
        Diagnostics.shared.phase(.firstFrame)
        noteActive()
        let waiting = inbox
        inbox = []
        for url in waiting { built.entries.open(url) }
        let tapped = noticesTapped
        noticesTapped = []
        for to in tapped { built.entries.openNotice(to) }
    }

    /// A quick action the app was opened with.
    func quickAction(_ shortcut: LauncherShortcut) {
        if let built {
            built.entries.pendingShortcut = shortcut
        } else {
            pendingShortcut = shortcut
        }
    }

    /// The downloads' background session has events for the app: the system's handler is kept
    /// until the session has handed over what it delivered.
    func downloadEvents(_ handler: @escaping () -> Void) {
        Diagnostics.shared.note(.downloads)
        downloadHandlers.append(handler)
        if gate.newer || gate.shell != nil {
            finishDownloadEvents()
            return
        }
        gate.door()
    }

    /// The delivered downloads are in place: the system's handlers are told.
    func finishDownloadEvents() {
        let handlers = downloadHandlers
        downloadHandlers = []
        for handler in handlers { handler() }
    }

    /// The buttons pressed before the player exists are held: the latest press is kept for the
    /// player while the library opens, and refused while it cannot.
    private func holdRemoteCommands() {
        let commands = MPRemoteCommandCenter.shared()
        hold(commands.playCommand, as: .play)
        hold(commands.pauseCommand, as: .pause)
        hold(commands.togglePlayPauseCommand, as: .togglePlayPause)
        hold(commands.nextTrackCommand, as: .next)
        hold(commands.previousTrackCommand, as: .previous)
    }

    private func hold(_ command: MPRemoteCommand, as kind: RemoteCommand) {
        let target = command.addTarget { [unowned self] _ in
            MainActor.assumeIsolated {
                Diagnostics.shared.note(.remote)
                switch self.gate.remote(kind) {
                case .success: return .success
                case .noActionableNowPlayingItem: return .noActionableNowPlayingItem
                }
            }
        }
        remoteTargets.append((command: command, target: target))
    }

    /// Takes the holding targets off, for the player's own buttons.
    func releaseRemoteCommands() {
        for held in remoteTargets { held.command.removeTarget(held.target) }
        remoteTargets = []
    }

    // MARK: Clock

    /// Runs `run` on main after `seconds`, unless called off first.
    private static func after(_ seconds: Double, _ run: @escaping @MainActor () -> Void) -> LaunchTimer {
        let task = Task { @MainActor in
            try? await Task.sleep(for: .seconds(seconds))
            if !Task.isCancelled { run() }
        }
        return LaunchTimer { task.cancel() }
    }

    /// Seconds since the launch, on a clock that keeps counting while the phone sleeps.
    private func seconds() -> Double {
        let elapsed = ContinuousClock.now - started
        return Double(elapsed.components.seconds) + Double(elapsed.components.attoseconds) / 1e18
    }

    nonisolated private static func milliseconds(_ elapsed: Duration) -> Int {
        Int(elapsed.components.seconds) * 1000 + Int(elapsed.components.attoseconds / 1_000_000_000_000_000)
    }

    private static func readiness(_ state: LaunchReadiness) -> AppReadiness {
        switch state {
        case .ready: .ready
        case .newer: .newer
        case .notReady: .notReady
        case .waiting: .waiting
        }
    }

    /// The launch shell state a debug build's `shell:` drive step asks for.
    private static func driveShell() -> LaunchLine? {
        #if DEBUG
        return ProcessInfo.processInfo.environment["OCTO_DRIVE"].flatMap(LaunchLine.driveShell)
        #else
        return nil
        #endif
    }
}

/// The launch screen as the system draws it: its color, and its picture centered on the whole
/// screen, on the same pixels and in the same shades.
struct LaunchPage: View {
    /// The picture and the color, read from the asset catalog once; the color's own value when the
    /// catalog does not hold it.
    private static let picture = displayP3(UIImage(named: "LaunchOctopus") ?? UIImage())
    private static let color = UIColor(named: "LaunchBackground") ?? UIColor(red: 12 / 255, green: 12 / 255, blue: 13 / 255, alpha: 1)

    var body: some View {
        Color(uiColor: Self.color)
            .overlay { Image(uiImage: Self.picture) }
            .ignoresSafeArea()
            .accessibilityHidden(true)
    }

    /// Where the picture ends on a screen `height` points tall.
    static func pictureEnd(on height: CGFloat) -> CGFloat {
        CGFloat(launchPictureEnd(screen: Double(height), picture: Double(picture.size.height)))
    }

    /// The picture with its pixels read as Display P3, as the system's launch screen reads them, so
    /// the app's picture and the launch screen's are the same shades.
    private static func displayP3(_ image: UIImage) -> UIImage {
        guard let pixels = image.cgImage, let space = CGColorSpace(name: CGColorSpace.displayP3),
              let tagged = pixels.copy(colorSpace: space) else { return image }
        return UIImage(cgImage: tagged, scale: image.scale, orientation: image.imageOrientation)
    }
}

/// The launch screen, drawn until the parts are made, so the first frame is the launch screen and
/// nothing moves when the library takes its place. When the library cannot be shown, one line
/// under the picture says why, with a way to the details for a bug report.
struct LaunchShell: View {
    let line: LaunchLine?
    @State private var showsDetails = false
    /// One line of the words' own height between the words and the button.
    @ScaledMetric(relativeTo: .body) private var lineGap: CGFloat = 20
    /// The space between the picture and the words, where words scrolled up fade out.
    private let pictureGap: CGFloat = 24
    /// The screen's last part, where words that go on past it fade out.
    private let endFade: CGFloat = 48

    var body: some View {
        // The outer reader keeps the safe area and knows its insets; the inner one spans the screen.
        GeometryReader { safe in
            GeometryReader { proxy in
                ZStack(alignment: .top) {
                    LaunchPage()
                    if let line {
                        // From the picture to the screen's end.
                        lineArea(line, bottom: safe.safeAreaInsets.bottom)
                            .padding(.top, LaunchPage.pictureEnd(on: proxy.size.height))
                            // The sheet's glass shows what lies under it, so the words go while it is
                            // up; the picture stays, as on the launch screen.
                            .opacity(showsDetails ? 0 : 1)
                            .animation(.easeOut(duration: 0.2), value: showsDetails)
                    }
                }
            }
            .ignoresSafeArea()
        }
        // Octo's dark colors whatever the phone's look, so the button's glass is the dark glass too.
        .environment(\.colorScheme, .dark)
        .sheet(isPresented: $showsDetails) { BugDetailsShellSheet() }
    }

    /// The words and, one line under them, the button, when both fit under the picture. Else the
    /// words scroll with soft ends and the button stays under them, in reach without a scroll, above
    /// the screen's `bottom` inset.
    private func lineArea(_ line: LaunchLine, bottom: CGFloat) -> some View {
        ViewThatFits(in: .vertical) {
            VStack(spacing: lineGap) {
                words(line)
                detailsButton
            }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 16)
            .padding(.top, pictureGap)
            .padding(.bottom, endFade)
            ScrollView {
                words(line)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 16)
                    .padding(.top, pictureGap)
                    .padding(.bottom, endFade)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollIndicators(.hidden)
            .fadedEnds(top: pictureGap, bottom: endFade)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                detailsButton
                    .padding(.horizontal, 16)
                    .padding(.bottom, CGFloat(launchButtonBottom(safeBottom: Double(bottom))))
            }
        }
    }

    private func words(_ line: LaunchLine) -> some View {
        Text(line.words.withoutLoneWord)
            .font(.octoBody)
            .foregroundStyle(OctoColor.textSecondary)
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
    }

    /// A quiet glass button, as the sheet's Cancel, so it reads as a button and never as a line of
    /// the words above it.
    private var detailsButton: some View {
        Button { showsDetails = true } label: {
            Text(BugDetailsWords.rowTitle)
                .font(.octo(16, .semibold))
                .foregroundStyle(OctoColor.textPrimary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .frame(minHeight: 44)
        }
        .buttonStyle(.glass)
    }
}
