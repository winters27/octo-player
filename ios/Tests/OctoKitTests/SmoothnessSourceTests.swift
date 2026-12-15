import Foundation
import Testing

/// Keeps the bar, the tabs and the player from doing work nobody sees while they move.
@Suite struct SmoothnessSourceTests {
    private static func part(_ code: String, from start: String, to end: String) throws -> String {
        let first = try #require(code.range(of: start), "\(start)")
        let last = try #require(code.range(of: end, range: first.upperBound..<code.endIndex), "\(end)")
        return String(code[first.lowerBound..<last.lowerBound])
    }

    /// Red when the bar's whole body follows its spring again, so every frame rebuilds it all.
    @Test func theBarIsBuiltOncePerChange() throws {
        let code = try MemorySourceTests.code("Octo/Shell/OctoBar.swift")
        #expect(code.contains("private struct BarFrame: View {"))
        #expect(code.contains("private struct TabTray: View, Equatable {"))
        #expect(code.contains("private struct NowPlayingGlass: View, Equatable {"))
    }

    /// Red when a face of the bar is made as the bar opens, or the one out of sight keeps ticking.
    @Test func bothFacesOfTheBarStayBuiltAndTheHiddenOneRests() throws {
        let code = try MemorySourceTests.code("Octo/Shell/OctoBar.swift")
        let glass = try Self.part(code, from: "private struct NowPlayingGlass", to: "struct NowPlayingFace")
        #expect(glass.contains("NowPlayingFace(rests: shown, tap: roundButton)"))
        #expect(glass.contains("MiniPlayerPill(shown: shown, open: openPlayer)"))
        #expect(!glass.contains("if shown"))
        #expect(code.contains("ProgressRing(rests: rests)"))
        #expect(code.contains("ProgressRing(rests: !shown)"))
        #expect(code.contains("flight.barFrame = now ? place.frame : nil"))
    }

    /// Red when the small player, built but out of sight, widens the glass again and pushes the
    /// round button, its cover and its taps out of view.
    @Test func theHiddenPlayerLeavesTheRoundButtonItsPlace() throws {
        let code = try MemorySourceTests.code("Octo/Shell/OctoBar.swift")
        let glass = try Self.part(code, from: "private struct NowPlayingGlass", to: "struct NowPlayingFace")
        let pill = try Self.part(glass, from: "MiniPlayerPill(", to: ".clipShape(")
        #expect(pill.contains(".frame(minWidth: 0, maxWidth: .infinity, alignment: .trailing)"))
    }

    /// Red when the shell reads the bar's mode again, so opening the small player lays out every page.
    @Test func onlyTheBarReadsItsMode() throws {
        let code = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        let shell = try Self.part(code, from: "struct MainShell: View", to: "private struct BarHost")
        let reads = shell.components(separatedBy: "bar.player").dropFirst().filter { !$0.hasPrefix(" = ") }
        #expect(reads.isEmpty)
        #expect(!shell.contains("BarFilm.color("))
        let host = try Self.part(code, from: "private struct BarHost", to: "private struct TabContent")
        #expect(host.contains("mode.player ?? saved"))
        #expect(code.contains("private struct TabContent: View {"))
        #expect(code.contains("private struct FloatingTab: View, Equatable"))
        #expect(code.contains("private struct TabStack: View, Equatable"))
    }

    /// Red when the floating glass bar loses its native-like layer transition, or brings back a
    /// system `TabView` bar behind the custom glass, or animates pages as SwiftUI views.
    @Test func aChangeOfTabIsRunByTheSystem() throws {
        let shell = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        let tabs = try Self.part(shell, from: "private var tabs: some View", to: "private func tabContent")
        let split = try #require(tabs.range(of: "} else {"))
        let floatingBranch = String(tabs[..<split.lowerBound])
        let systemBranch = String(tabs[split.upperBound...])
        #expect(floatingBranch.contains("ZStack {"))
        #expect(floatingBranch.contains("floatingTab(item)"))
        #expect(!floatingBranch.contains("TabView"))
        #expect(!floatingBranch.contains(".toolbar("))
        #expect(systemBranch.contains("TabView(selection: tabSelection)"))
        #expect(systemBranch.contains(".octoBottomAccessory(isEnabled: player.current != nil && selectionBar.selecting == nil)"))
        #expect(!tabs.contains(".scaleEffect("))
        #expect(!tabs.contains(".animation("))
        let floating = try Self.part(shell, from: "private struct FloatingTab", to: "private struct TabStack")
        #expect(floating.contains(".equatable()"))
        #expect(floating.contains(".opacity(front || leaves ? 1 : 0)"))
        #expect(floating.contains("TabChange(front: front, leaves: leaves, onLeaveEnd: onLeaveEnd)"))
        #expect(!floating.contains(".animation("))
        let change = try Self.part(shell, from: "struct TabChange", to: "private struct WakeSetter")
        #expect(change.contains("layer.presentation()?.opacity ?? layer.opacity"))
        #expect(change.contains("CABasicAnimation(keyPath: path)"))
        #expect(change.contains("transform.scale"))
        #expect(change.contains("CATransaction.setCompletionBlock(completion)"))
        #expect(!change.contains("delay:"))
        #expect(!change.contains("beginTime"))
    }

    /// Red when a system list has to make every row of a library to count them again, which held the
    /// Songs page for three seconds with 20,000 songs.
    @Test func aListCountsItsSongsWithoutMakingThem() throws {
        let rows = try MemorySourceTests.code("Octo/Screens/Components.swift")
        let song = try Self.part(rows, from: "struct TrackRow: View", to: "private func turned(")
        #expect(song.contains("var body: some View {\n        VStack(spacing: 0) {\n            if turns && track.isFound {"))
        let lists = try MemorySourceTests.code("Octo/Screens/LibraryView.swift")
        let runs = try Self.part(lists, from: "struct LetterRuns<", to: "func railTargets(")
        #expect(runs.components(separatedBy: "row(entry.position, items[entry.position])\n").count == 3)
        #expect(!runs.contains(".id(entry.id)"))
    }

    /// Red when a page makes a song to pick out of every row each time it draws, picked or not.
    @Test func songsToPickAreMadeOncePickingStarts() throws {
        let state = try MemorySourceTests.code("Octo/Library/LibraryState.swift")
        #expect(state.contains("PickList(keys: tracks.map(key)) { tracks.map {"))
        let bar = try MemorySourceTests.code("Octo/Shell/SelectionBar.swift")
        #expect(bar.contains("let songs = source.songs()"))
        #expect(bar.contains(".onChange(of: songs.keys) { _, keys in"))
    }

    /// Red when the system puts its arrows beside the links in our lists again: with album cards in
    /// the rows the list measured itself without end and the genre page froze the app.
    @Test func aListLeavesLinksAlone() throws {
        let list = try MemorySourceTests.code("Octo/Library/LibraryList.swift")
        #expect(list.contains(".buttonStyle(.borderless)\n                .navigationLinkIndicatorVisibility(.hidden)\n        }"))
        let pages = try MemorySourceTests.code("Octo/Library/LibraryPages.swift")
        let grid = try Self.part(pages, from: "private var albumGrid", to: "struct HistoryPage")
        #expect(!grid.contains("VStack("))
    }

    /// Red when the list's borderless buttons reach the swipes' own again: the swipe never opens and
    /// swiping a song plays it.
    @Test func aSwipeKeepsTheSystemsButtons() throws {
        let list = try MemorySourceTests.code("Octo/Library/LibraryList.swift")
        let swipes = try Self.part(list, from: "private struct SongSwipes", to: "content.rowSwipe(swipe")
        let inner = try #require(swipes.range(of: ".buttonStyle(.borderless)"))
        let first = try #require(swipes.range(of: ".swipeActions(edge: .leading"))
        let last = try #require(swipes.range(of: ".swipeActions(edge: .trailing"))
        let outer = try #require(swipes.range(of: ".buttonStyle(.automatic)"))
        #expect(inner.lowerBound < first.lowerBound && last.lowerBound < outer.lowerBound)
    }

    /// Red when the limiter reads every frame in view for each sample again while nothing needs
    /// limiting, or keeps its tables in arrays: that was four fifths of what playing a song costs.
    @Test func theLimiterRestsWhileNothingIsLoud() throws {
        let code = try MemorySourceTests.code("OctoKit/Sound.swift")
        let limiter = try Self.part(code, from: "public final class Limiter", to: "public enum ParametricEqFile")
        #expect(limiter.contains("guard lastNeed >= outCount else { return 1 }"))
        let tables = try Self.part(limiter, from: "private let betweenTaps", to: "public init(")
        #expect(!tables.contains(": ["))
    }

    /// Red when a background draws while the player is out of sight, which runs the screen out of
    /// pictures and stops the app until it gives one back.
    @Test func noBackgroundDrawsOutOfSight() throws {
        let code = SourceText.squashed(try SourceText.read("Octo/Player/WashRenderer.swift"))
        let draws = code.components(separatedBy: "nextDrawable()").dropLast()
        #expect(draws.count == 2)
        for draw in draws { #expect(draw.hasSuffix("canvas.isSeen, let drawable = canvas.metal.")) }
    }

    /// Red when the player's background keeps drawing while its song is paused, or when waking it
    /// counts the time it rested, so a new cover or the motion jumps instead of easing in.
    @Test func theBackgroundRestsWhilePaused() throws {
        let player = try MemorySourceTests.code("Octo/Player/PlayerBackground.swift")
        #expect(player.contains("moving: live && !calm && !rests, playing: playing,"))
        let wash = try MemorySourceTests.code("Octo/Player/WashRenderer.swift")
        #expect(wash.contains("!clock.busy(inputs.moving, playing: inputs.playing)"))
        #expect(wash.contains("clock?.start(Int(CACurrentMediaTime() * 1e9), playing: inputs.playing)"))
    }

    /// Red when the player's first opening compiles its background's programs on the main thread.
    @Test func theBackgroundsProgramsAreReadyBeforeThePlayerOpens() throws {
        let wash = try MemorySourceTests.code("Octo/Player/WashRenderer.swift")
        #expect(wash.contains("Task.detached(priority: .utility) { _ = shared }"))
        let shell = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        #expect(shell.contains("if player.current != nil { await WashGPU.prepare() }"))
    }

    /// Red when the seek and volume lines are drawn again for every frame the player moves or fades.
    @Test func theGlowingLineMovesAsOnePicture() throws {
        let code = try MemorySourceTests.code("Octo/Design/Controls.swift")
        let line = try Self.part(code, from: "private struct GlowLine", to: "private struct JewelLine")
        #expect(line.contains("        }\n        .compositingGroup()\n    }"))
    }

    /// Red when the watch on the sound's way out outlives what it was made for.
    @Test func theRouteWatchEndsWithItsOwner() throws {
        let code = try MemorySourceTests.code("Octo/Player/PlayerParts.swift")
        let route = try Self.part(code, from: "final class AudioRoute", to: "struct RoutePicker")
        #expect(route.contains("NotificationCenter.default.removeObserver(watch)"))
    }

    /// Red when `ProgressRing` returns to a per-frame SwiftUI breath or keeps ticking while the full player covers the bar.
    @Test func progressRingBreathesOnCoreAnimationAndRestsBehindPlayer() throws {
        let bar = try MemorySourceTests.code("Octo/Shell/OctoBar.swift")
        #expect(!bar.contains("TimelineView(.animation"))
        #expect(bar.contains("private struct RingShape: UIViewRepresentable"))
        let ring = try Self.part(bar, from: "struct ProgressRing: View", to: "private struct RingShape")
        #expect(ring.contains("@Environment(\\.barCovered) private var covered"))
        #expect(ring.contains("private var hidden: Bool { rests || covered }"))
        let shapeView = try Self.part(bar, from: "private final class RingShapeView", to: "extension View")
        #expect(shapeView.contains("arcLayer.isHidden = clamped <= 0"))
        #expect(shapeView.contains("settleAnimation("))
        #expect(shapeView.contains("arcLayer.animation(forKey: \"breathFade\") == nil"))
        let shell = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        #expect(shell.contains(".environment(\\.barCovered, playerOpen && hasTrack)"))
    }

    /// Red when bar morphing brings back per-frame `Animatable` rebuilds or stops isolating the tray and glass faces.
    @Test func octoBarUsesLayerCrossfadesWithoutAnimatableRebuilds() throws {
        let bar = try MemorySourceTests.code("Octo/Shell/OctoBar.swift")
        #expect(!bar.contains(": View, Animatable"))
        #expect(!bar.contains(": ViewModifier, Animatable"))
        #expect(bar.contains("private struct TabTray: View, Equatable"))
        #expect(bar.contains("private struct NowPlayingGlass: View, Equatable"))
        #expect(bar.contains("@State private var unfolding = false"))
    }

    /// Red when tab switches or player overlays re-evaluate `NavigationStack` and its root pages.
    @Test func tabStacksIsolateNavigationFromTabSwitches() throws {
        let shell = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        #expect(shell.contains("private struct TabStack: View, Equatable"))
        #expect(shell.contains("@Observable\nfinal class TabWake"))
        let stack = try Self.part(shell, from: "private struct TabStack", to: "private struct WakeSetter")
        #expect(stack.contains("a.item == b.item && a.path == b.path && a.bottomExtra == b.bottomExtra"))
        #expect(stack.contains(".environment(\\.tabWake, wake)"))
        #expect(shell.contains("private struct WakeSetter: View"))
    }

    /// Red when typing in Search invalidates filter menus or results on every character.
    @Test func searchTypingStaysIsolatedToTheTextField() throws {
        let search = try MemorySourceTests.code("Octo/Screens/SearchView.swift")
        #expect(search.contains("private struct SearchField: View"))
        #expect(search.contains("private struct SearchFiltersLine: View"))
        #expect(search.contains("private struct SearchResultsBody: View"))
        let results = try Self.part(search, from: "private struct SearchResultsBody", to: "private extension DiscoverState")
        #expect(!results.contains("model.text"))
        let model = try MemorySourceTests.code("Octo/Discovery/SearchModel.swift")
        #expect(model.contains("private(set) var hasText = false"))
        #expect(model.contains("private(set) var showsLiveRadio = false"))
        let ask = try Self.part(model, from: "private func askServer()", to: "private func askTopSongs()")
        #expect(ask.contains("if discoverWhy != nil { discoverWhy = nil }"))
        #expect(ask.contains("if case .loading = discover {} else { discover = .loading }"))
        let lib = try Self.part(model, from: "private func searchLibrary(", to: "private func setResults(")
        #expect(lib.contains("if results != nil { setResults(nil) }"))
    }

    /// Red when opening the full player allocates a brand-new `UIWindow`, `AVRoutePickerView`, or copies wash pixels in a loop.
    @Test func playerOpenPoolsWindowsAndUploadsWashDirectly() throws {
        let screen = try MemorySourceTests.code("Octo/Player/PlayerScreen.swift")
        let host = try Self.part(screen, from: "final class StatusBarHost", to: "private final class PassThroughWindow")
        #expect(host.contains("private static var pool:"))
        #expect(host.contains("entry.owner === self"))
        let menu = try MemorySourceTests.code("Octo/Player/PlayerSongMenu.swift")
        #expect(menu.contains("@MainActor private static var pooledPicker: AVRoutePickerView?"))
        #expect(menu.contains("container?.window != nil ? container : nil"))
        let wash = try MemorySourceTests.code("Octo/Player/WashRenderer.swift")
        let upload = try Self.part(wash, from: "func texture(_ cover: WashCover)", to: "func square() -> MTLTexture?")
        #expect(upload.contains("pixelFormat: .bgra8Unorm"))
        #expect(upload.contains("cover.pixels.withUnsafeBytes"))
        #expect(!upload.contains("enumerated()"))
        let pass = try Self.part(wash, from: "private func pass(", to: "private final class WashTarget")
        #expect(pass.contains("defer { description.colorAttachments[0].texture = nil }"))
        let player = try MemorySourceTests.code("Octo/Player/NowPlayingView.swift")
        #expect(player.contains(".modifier(FlightHidesCard(flight: flight))"))
    }

    /// Red when `FullRate` leaks a 120Hz link or `SymbolReducer` compiles regexes per symbol at launch.
    @Test func launchSymbolReducerAndFullRateStayBounded() throws {
        let fullRate = try MemorySourceTests.code("Octo/Shell/FullRate.swift")
        #expect(fullRate.contains("sender.invalidate()"))
        let reducer = try MemorySourceTests.code("OctoKit/Diagnostics/SymbolReducer.swift")
        #expect(reducer.contains("private static let resumePattern = pattern("))
        let cuts = try MemorySourceTests.code("OctoKit/Diagnostics/Cuts.swift")
        #expect(cuts.contains("!isWhite(first.value), !isWhite(last.value)"))
    }
}
