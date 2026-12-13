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
        #expect(code.contains("private struct TabTray: View {"))
        #expect(code.contains("private struct NowPlayingGlass: View {"))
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
        let shell = try Self.part(code, from: "struct MainShell: View", to: "final class BarMode")
        let reads = shell.components(separatedBy: "bar.player").dropFirst().filter { !$0.hasPrefix(" = ") }
        #expect(reads.isEmpty)
        #expect(!shell.contains("BarFilm.color("))
        #expect(shell.contains("ShellTab(item: item"))
        #expect(code.contains("private struct ShellTab: View, Equatable"))
    }

    /// Red when a change of tab is a view's animation again, which lays the page out and draws its
    /// words for every frame; the system fades and scales the finished page instead.
    @Test func aChangeOfTabIsRunByTheSystem() throws {
        let shell = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        let tab = try Self.part(shell, from: "private struct ShellTab", to: "struct AboveBarTrailing")
        #expect(tab.contains("TabChange(front: front, leaves: leaves)"))
        #expect(tab.contains(".opacity(front || leaves ? 1 : 0)"))
        #expect(!tab.contains(".scaleEffect("))
        #expect(!tab.contains(".animation("))
        let motion = try MemorySourceTests.code("Octo/Shell/PageMotion.swift")
        #expect(motion.contains("from: Float(motion.scale(0.97)), to: 1, motion.ms(260), OctoEasing.spring)"))
        #expect(motion.contains("motion.ms(220), OctoEasing.standard, delay: motion.ms(40))"))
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
}
