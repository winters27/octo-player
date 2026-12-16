import Foundation
import Testing

/// The launch gate's wiring in the app, which no unit test reaches: nothing that reads or writes
/// the app's stores is made before `Launch` builds the parts, every way in reaches the parts only
/// through `Launch`, the catalog opens only there and off the main thread, a button pressed
/// before the player exists is held and answered once, and the car gets its own scene. These read
/// the app's and the intents' sources (ios/Sources/Octo and ios/Sources/OctoIntents).
@Suite struct LaunchSourceTests {
    struct SourcesMissing: Error {}

    /// Every source by its path under Sources ("Octo/OctoApp.swift"), CRLF folded to LF.
    static func sources() throws -> [String: String] {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        var root: URL?
        while dir.path != "/" && !dir.path.isEmpty {
            if FileManager.default.fileExists(atPath: dir.appendingPathComponent("Sources/OctoKit").path) {
                root = dir.appendingPathComponent("Sources")
                break
            }
            dir = dir.deletingLastPathComponent()
        }
        guard let root else { throw SourcesMissing() }
        var found: [String: String] = [:]
        for folder in ["Octo", "OctoIntents"] {
            let base = root.appendingPathComponent(folder).standardizedFileURL
            guard let walk = FileManager.default.enumerator(at: base, includingPropertiesForKeys: nil) else { continue }
            for case let file as URL in walk where file.pathExtension == "swift" {
                let text = try String(contentsOf: file, encoding: .utf8).replacingOccurrences(of: "\r\n", with: "\n")
                found[folder + "/" + String(file.standardizedFileURL.path.dropFirst(base.path.count + 1))] = text
            }
        }
        return found
    }

    /// A source without its comment lines.
    static func code(_ text: String) -> String {
        text.components(separatedBy: "\n").filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("//") }.joined(separator: "\n")
    }

    /// The code of the source at `path`, or a recorded issue naming it.
    static func code(at path: String, in sources: [String: String]) throws -> String {
        try code(#require(sources[path], "\(path) is missing"))
    }

    static func count(_ pattern: String, in text: String) -> Int {
        guard let expression = try? NSRegularExpression(pattern: pattern) else { return 0 }
        return expression.numberOfMatches(in: text, range: NSRange(text.startIndex..., in: text))
    }

    /// The first capture of every match of `pattern`.
    static func captures(_ pattern: String, in text: String) -> [String] {
        guard let expression = try? NSRegularExpression(pattern: pattern) else { return [] }
        return expression.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap { match in
            Range(match.range(at: 1), in: text).map { String(text[$0]) }
        }
    }

    /// The text from the first `opener` to the brace that closes the first `{` at or after it.
    static func block(_ opener: String, in text: String) -> String? {
        guard let start = text.range(of: opener), let brace = text[start.lowerBound...].firstIndex(of: "{") else { return nil }
        var depth = 0
        var index = brace
        while index < text.endIndex {
            if text[index] == "{" {
                depth += 1
            } else if text[index] == "}" {
                depth -= 1
                if depth == 0 { return String(text[start.lowerBound...index]) }
            }
            index = text.index(after: index)
        }
        return nil
    }

    /// Each call of `name`, from its name to its closing parenthesis.
    static func calls(of name: String, in text: String) -> [String] {
        var out: [String] = []
        var from = text.startIndex
        while let found = text.range(of: name, range: from..<text.endIndex) {
            var depth = 1
            var index = found.upperBound
            while index < text.endIndex && depth > 0 {
                if text[index] == "(" { depth += 1 } else if text[index] == ")" { depth -= 1 }
                index = text.index(after: index)
            }
            out.append(String(text[found.lowerBound..<index]))
            from = found.upperBound
        }
        return out
    }

    /// The lines of a block between its opening and closing lines, trimmed, blank ones left out.
    static func inside(_ block: String) -> [String] {
        Array(block.components(separatedBy: "\n").dropFirst().dropLast())
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
    }

    /// What nothing made before the parts may name: a store, a reader of one, or the class A
    /// protection signal, which turns false at every lock.
    static let barred: [(name: String, pattern: String)] = [
        ("Session(", #"\bSession\("#),
        ("AppSettings.shared", #"\bAppSettings\.shared\b"#),
        ("MotionSettings(", #"\bMotionSettings\("#),
        ("AmbientSettings(", #"\bAmbientSettings\("#),
        ("PageArtworks(", #"\bPageArtworks\("#),
        ("ThemeState", #"\bThemeState\b"#),
        ("UserDefaults", #"\bUserDefaults\b"#),
        ("Keychain", #"\bKeychain\b"#),
        ("CatalogStore(", #"\bCatalogStore\("#),
        ("StreamCache.shared", #"\bStreamCache\.shared\b"#),
        ("Covers.shared", #"\bCovers\.shared\b"#),
        ("isProtectedDataAvailable", #"\bisProtectedDataAvailable\b"#),
    ]

    /// Every part the build makes, by its type.
    static let partTypes = [
        "Session", "Player", "Router", "LyricsStore", "SoundStore", "DataServices", "Discovery", "ServerDownloads",
        "LiveListStore", "LiveLibrary", "ArtistExtrasSource", "Overlays", "MotionSettings", "AmbientSettings",
        "PageArtworks", "SelectionBarState", "SelectionActions", "LibraryActions", "LibraryState", "ArtworkColorStore",
        "Accounts", "SystemEntries",
    ]

    /// The code that runs before the parts exist: the launch, the app, its three delegates and
    /// the refresh task (inside the app's file), by name.
    static func beforeTheParts(_ sources: [String: String]) throws -> [(name: String, code: String)] {
        let entries = try code(at: "Octo/System/SystemEntries.swift", in: sources)
        let car = try code(at: "Octo/Playback/CarPlay.swift", in: sources)
        return [
            ("Launch.swift", try code(at: "Octo/App/Launch.swift", in: sources)),
            ("OctoApp.swift", try code(at: "Octo/OctoApp.swift", in: sources)),
            ("OctoAppDelegate", try #require(block("final class OctoAppDelegate", in: entries))),
            ("OctoSceneDelegate", try #require(block("final class OctoSceneDelegate", in: entries))),
            ("CarPlaySceneDelegate", try #require(block("final class CarPlaySceneDelegate", in: car))),
        ]
    }

    @Test func theCatalogOpensOnlyInTheLaunchGateOffTheMainThread() throws {
        let sources = try Self.sources()
        for (path, text) in sources where path.hasPrefix("Octo/") {
            let code = Self.code(text)
            #expect(Self.count(#"\bCatalogStore\(path:"#, in: code) == 0, "\(path) opens a catalog of its own")
            #expect(!code.contains("Library.open"), "\(path) opens the library")
            if path != "Octo/App/Launch.swift" {
                #expect(!code.contains("CatalogStore.open("), "\(path) opens the catalog")
            }
        }
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: sources)
        #expect(Self.count(#"CatalogStore\.open\("#, in: launch) == 1)
        let detached = try #require(Self.block("Task.detached(priority: .utility)", in: launch))
        #expect(detached.contains("try CatalogStore.open(path: path, legacy: legacy)"))
    }

    @Test func theAppMakesOnlyTheLaunchAndHoldsNothingElse() throws {
        let app = try Self.code(at: "Octo/OctoApp.swift", in: Self.sources())
        let body = try #require(Self.block("struct OctoApp: App", in: app))
        let declaration = #"^\s*(@\w+(\([^)]*\))?\s+)*((private|fileprivate|internal|public)(\(set\))?\s+)*(var|let)\s"#
        let stored = body.components(separatedBy: "\n").filter { line in
            line.hasPrefix("    ") && !line.hasPrefix("     ") && Self.count(declaration, in: line) == 1 && !line.contains("var body")
        }
        #expect(stored.map { $0.trimmingCharacters(in: .whitespaces) } == [
            "@UIApplicationDelegateAdaptor(OctoAppDelegate.self) private var appDelegate",
            "@State private var launch: Launch",
        ])
        let initializer = try #require(Self.block("    init() {", in: body))
        #expect(Self.inside(initializer) == ["_launch = State(initialValue: Launch.shared)"])
    }

    @Test func everyPartIsMadeOnlyByTheBuild() throws {
        let sources = try Self.sources()
        let parts = try Self.code(at: "Octo/App/AppParts.swift", in: sources)
        for type in Self.partTypes {
            let made = #"\b\#(type)\("#
            #expect(Self.count(made, in: parts) == 1, "AppParts.swift makes \(type) once")
            for (path, text) in sources where path.hasPrefix("Octo/") && path != "Octo/App/AppParts.swift" {
                #expect(Self.count(made, in: Self.code(text)) == 0, "\(path) makes a \(type)")
            }
        }
    }

    @Test func nothingThatRunsBeforeThePartsNamesAStore() throws {
        for place in try Self.beforeTheParts(Self.sources()) {
            for barred in Self.barred {
                #expect(Self.count(barred.pattern, in: place.code) == 0, "\(place.name) names \(barred.name)")
            }
        }
    }

    @Test func theDelegatesReachThePartsOnlyThroughTheLaunch() throws {
        let places = try Self.beforeTheParts(Self.sources())
        for place in places where place.name.hasSuffix("Delegate") {
            #expect(!place.code.contains("SystemEntries.shared"), "\(place.name) reaches the entries itself")
        }
        let app = try #require(places.first { $0.name == "OctoAppDelegate" }).code
        let lines = app.components(separatedBy: "\n")
        #expect(lines.contains { $0.contains("SystemActions.shared") })
        for line in lines where line.contains("SystemActions.shared") {
            #expect(line.contains("guard await Launch.shared.parts(within: 5) != nil, let actions = SystemActions.shared"), "\(line)")
        }
        #expect(app.contains("Launch.shared.quickAction(shortcut)"))
        #expect(app.contains("Launch.shared.downloadEvents(completionHandler)"))
        let scene = try #require(places.first { $0.name == "OctoSceneDelegate" }).code
        #expect(scene.contains("let parts = await Launch.shared.parts() else { return false }"))
        #expect(scene.contains("Launch.shared.sceneWillEnterForeground()"))
    }

    @Test func theProbeTouchesUserDefaultsOnlyForItsCanaryInsideTheClosuresItHandsOver() throws {
        let probe = try Self.code(at: "Octo/App/UnlockProbe.swift", in: Self.sources())
        #expect(probe.components(separatedBy: "\"launch.unlock-canary\"").count == 2)
        #expect(Self.count(#"\bUserDefaults\b"#, in: probe) == 2)
        let canary = Self.calls(of: "UnlockCanary(", in: probe)
        #expect(canary.count == 1)
        #expect(Self.count(#"\bUserDefaults\.standard\.(bool|set)\([^)]*forKey: canaryKey\)"#, in: canary.first ?? "") == 2)
    }

    @Test func theOldMarksAreReadOnlyOnceTheProbeSaysUnlocked() throws {
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: Self.sources())
        let open = try #require(Self.block("private func startOpen()", in: launch))
        let build = try #require(Self.block("private func build(", in: launch))
        #expect(Self.count(#"\bLegacyMarksReader\."#, in: launch) == 2)
        #expect(open.contains("let legacy = LegacyMarksReader.read()"))
        #expect(build.contains("LegacyMarksReader.settle(after: opened.catalog, read: opened.legacy)"))
        // The gate calls the open only after the probe answered unlocked, and the build only
        // after the open answered opened: these are their only callers.
        #expect(Self.count(#"\bstartOpen\(\)"#, in: launch) == 2)
        #expect(launch.contains("open: { [unowned self] in self.startOpen() },"))
        #expect(Self.count(#"\bself\.build\("#, in: launch) == 1)
        #expect(launch.contains("build: { [unowned self] opened, held in self.build(opened, held: held) },"))
    }

    @Test func theLaunchStartsItsDiagnosticsFirstAndHoldsTheWaysIn() throws {
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: Self.sources())
        let initializer = try #require(Self.block("private init()", in: launch))
        #expect(Array(Self.inside(initializer).prefix(3)) == [
            "Diagnostics.shared.start()",
            "MemoryRelief.shared.startSampling()",
            "Diagnostics.shared.phase(.`init`)",
        ])
        let shell = try #require(initializer.range(of: "if let shell {"))
        for step in ["listenToDoors()", "holdRemoteCommands()", "OctoIntentHost.waitForApp = {", "gate.start()"] {
            let found = try #require(initializer.range(of: step), "\(step)")
            #expect(shell.lowerBound < found.lowerBound, "\(step) runs in a debug shell state")
        }
    }

    /// Red when the shell's line lies over the picture again, cannot be scrolled to its end, or its
    /// way to the details is cut, or too small to tap.
    @Test func theShellsLineSitsUnderThePictureAndScrolls() throws {
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: Self.sources())
        let shell = SourceText.squashed(try #require(Self.block("struct LaunchShell: View", in: launch)))
        #expect(shell.contains("ZStack(alignment: .top) { LaunchPage() if let line { lineArea(line, bottom: safe.safeAreaInsets.bottom) .padding(.top, LaunchPage.pictureEnd(on: proxy.size.height))"))
        #expect(shell.contains("ScrollView { words(line) .frame(maxWidth: .infinity) .padding(.horizontal, 16) .padding(.top, pictureGap) .padding(.bottom, endFade) }"))
        #expect(shell.contains(".fadedEnds(top: pictureGap, bottom: endFade)"))
        #expect(!shell.contains(".overlay(") && !shell.contains(".alignmentGuide("))
        #expect(shell.contains("Text(line.words.withoutLoneWord)"))
        let button = try SourceText.slice(shell, from: "Button { showsDetails = true } label: {", to: ".buttonStyle(.glass)")
        for part in ["Text(BugDetailsWords.rowTitle)", ".fixedSize(horizontal: false, vertical: true)", ".frame(minHeight: 44)"] {
            #expect(button.contains(part), "\(part)")
        }
    }

    /// Red when the shell's words stay drawn while its sheet is up, where they showed through the
    /// sheet's glass as gray bars behind its paragraph, or the picture goes with them.
    @Test func theShellsWordsGoWhileItsSheetIsUp() throws {
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: Self.sources())
        let shell = SourceText.squashed(try #require(Self.block("struct LaunchShell: View", in: launch)))
        #expect(shell.contains("lineArea(line, bottom: safe.safeAreaInsets.bottom) .padding(.top, LaunchPage.pictureEnd(on: proxy.size.height)) .opacity(showsDetails ? 0 : 1) .animation(.easeOut(duration: 0.2), value: showsDetails)"))
        #expect(SourceText.count("showsDetails ? 0 : 1", in: shell) == 1)
        #expect(shell.contains("ZStack(alignment: .top) { LaunchPage() if let line {"))
    }

    /// Red when the way to the details is a line of accent words again, the color of the words above
    /// it, instead of a quiet glass button in the words' primary color, or its glass follows a light
    /// phone and draws light under the shell's light words.
    @Test func theShellsButtonIsAQuietGlassButton() throws {
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: Self.sources())
        let shell = SourceText.squashed(try #require(Self.block("struct LaunchShell: View", in: launch)))
        let button = try SourceText.slice(shell, from: "private var detailsButton: some View {", to: ".buttonStyle(.glass) }")
        #expect(button.contains(".foregroundStyle(OctoColor.textPrimary)"))
        #expect(!shell.contains(".buttonStyle(.plain)") && !shell.contains("OctoColor.accent"))
        #expect(shell.contains(".ignoresSafeArea() } .environment(\\.colorScheme, .dark) .sheet(isPresented: $showsDetails)"))
    }

    /// Red when, with words too tall for the room under the picture, the button scrolls with them
    /// below the fold, or the words and button no longer sit together when they fit.
    @Test func theShellsButtonStaysInReachWhenTheWordsScroll() throws {
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: Self.sources())
        let shell = SourceText.squashed(try #require(Self.block("struct LaunchShell: View", in: launch)))
        #expect(shell.contains("ViewThatFits(in: .vertical) { VStack(spacing: lineGap) { words(line) detailsButton }"))
        #expect(shell.contains(".fadedEnds(top: pictureGap, bottom: endFade) .safeAreaInset(edge: .bottom, spacing: 0) { detailsButton .padding(.horizontal, 16) .padding(.bottom, CGFloat(launchButtonBottom(safeBottom: Double(bottom)))) }"))
        #expect(SourceText.count("detailsButton", in: shell) == 3)
        // The bottom inset comes from a reader that keeps the safe area; one that ignores it reads 0.
        #expect(shell.contains("var body: some View { GeometryReader { safe in GeometryReader { proxy in ZStack(alignment: .top) {"))
        #expect(shell.contains("lineArea(line, bottom: safe.safeAreaInsets.bottom)"))
        #expect(shell.contains("} .ignoresSafeArea() } .environment("))
    }

    /// Red when the app reads the launch picture's pixels as sRGB again: the system's launch screen
    /// reads them as Display P3, and the octopus changed shade at the hand-over.
    @Test func theLaunchPictureIsReadAsTheLaunchScreenReadsIt() throws {
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: Self.sources())
        let page = SourceText.squashed(try #require(Self.block("struct LaunchPage: View", in: launch)))
        #expect(page.contains("private static let picture = displayP3(UIImage(named: \"LaunchOctopus\") ?? UIImage())"))
        #expect(page.contains("guard let pixels = image.cgImage, let space = CGColorSpace(name: CGColorSpace.displayP3), let tagged = pixels.copy(colorSpace: space) else { return image }"))
        #expect(page.contains("return UIImage(cgImage: tagged, scale: image.scale, orientation: image.imageOrientation)"))
    }

    /// Red when the launch screen is drawn anywhere but in its one page, its picture is read again at
    /// every layout, or the fade into the library leaves the picture out.
    @Test func theLaunchScreenIsDrawnByOnePage() throws {
        let sources = try Self.sources()
        for (path, text) in sources where path.hasPrefix("Octo/") {
            let expected = path == "Octo/App/Launch.swift" ? 1 : 0
            #expect(Self.count(#""LaunchOctopus""#, in: Self.code(text)) == expected, "\(path)")
            #expect(Self.count(#""LaunchBackground""#, in: Self.code(text)) == expected, "\(path)")
        }
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: sources)
        let page = try #require(Self.block("struct LaunchPage: View", in: launch))
        #expect(page.contains("private static let picture = displayP3(UIImage(named: \"LaunchOctopus\") ?? UIImage())"))
        #expect(page.contains("private static let color = UIColor(named: \"LaunchBackground\")"))
        #expect(page.contains(".overlay { Image(uiImage: Self.picture) }"))
        #expect(SourceText.squashed(page).contains("CGFloat(launchPictureEnd(screen: Double(height), picture: Double(picture.size.height)))"))
        let theme = try Self.code(at: "Octo/Design/ThemeState.swift", in: sources)
        let take = try #require(Self.block("func takeLaunchCover()", in: theme))
        #expect(Self.inside(take) == ["guard !launchCovered else { return false }", "launchCovered = true", "return true"])
        let fade = try #require(Self.block("private struct LaunchFade: View", in: theme))
        #expect(fade.contains("if covers { LaunchPage().transition(.opacity) }"))
        #expect(fade.contains("withAnimation(.linear(duration: 0.25)) { covers = false }"))
    }

    /// Red when the launch picture is not whole points wide and tall, or an odd number of pixels: the
    /// launch screen then stretches it or starts it between two pixels, where the app's own does not.
    @Test func theLaunchPictureFillsWholePointsAndEvenPixels() throws {
        var root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while root.path != "/" && !FileManager.default.fileExists(atPath: root.appendingPathComponent("Launch.xcassets").path) {
            root = root.deletingLastPathComponent()
        }
        for (scale, width, height) in [(2, 336, 308), (3, 504, 462)] {
            let file = root.appendingPathComponent("Launch.xcassets/LaunchOctopus.imageset/LaunchOctopus@\(scale)x.png")
            let bytes = try Data(contentsOf: file)
            func side(at offset: Int) -> Int { bytes[offset..<offset + 4].reduce(0) { $0 << 8 | Int($1) } }
            #expect(side(at: 16) == width && side(at: 20) == height, "\(file.lastPathComponent)")
            for side in [width, height] { #expect(side % scale == 0 && side % 2 == 0) }
        }
    }

    @Test func anIntentWaitsThroughTheAppsHookAndSaysWhyWhenNothingCanPlay() throws {
        let sources = try Self.sources()
        let host = try Self.code(at: "OctoIntents/IntentHost.swift", in: sources)
        let ready = try #require(Self.block("static func ready()", in: host))
        let hook = try #require(ready.range(of: "if let waitForApp = Self.waitForApp {"))
        let poll = try #require(ready.range(of: "while handler == nil"))
        #expect(hook.lowerBound < poll.lowerBound)
        let reach = try #require(Self.block("private static func reach()", in: host))
        #expect(reach.contains("let readiness = await waitForApp()"))
        #expect(reach.contains("if let handler = Self.handler { return .handler(handler) }"))
        #expect(reach.contains("return .words(words(for: readiness))"))
        for name in ["run(_ command: WidgetCommand)", "playMusic(_ text: String?)", "play(_ item: MusicItemRef)",
                     "startRadio(_ item: MusicItemRef)"] {
            let body = try #require(Self.block("static func \(name)", in: host), "\(name)")
            #expect(body.contains("switch await reach()"), "\(name)")
            #expect(body.contains("case .words(let words): return words"), "\(name)")
        }
        for name in ["find(_ text: String)", "suggestions()", "items(_ ids: [String])"] {
            let line = try #require(host.components(separatedBy: "\n").first { $0.contains("static func \(name)") }, "\(name)")
            #expect(line.contains("await ready()?.") && line.hasSuffix("?? [] }"), "\(name)")
        }
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: sources)
        let initializer = try #require(Self.block("private init()", in: launch))
        let wait = try #require(Self.block("OctoIntentHost.waitForApp = {", in: initializer))
        #expect(wait.contains("Diagnostics.shared.note(.intent)"))
        #expect(wait.contains("if await self.parts(within: 5) != nil { return .ready }"))
    }

    @Test func oneLinkHandlerSitsOnTheLaunchRoot() throws {
        let sources = try Self.sources()
        var places: [String] = []
        for (path, text) in sources where path.hasPrefix("Octo/") {
            places += Array(repeating: path, count: Self.count(#"\.onOpenURL\b"#, in: Self.code(text)))
        }
        #expect(places == ["Octo/OctoApp.swift"])
        let app = try Self.code(at: "Octo/OctoApp.swift", in: sources)
        let root = try #require(Self.block("private struct LaunchRoot: View", in: app))
        #expect(root.contains(".onOpenURL { url in launch.open(url) }"))
    }

    @Test func theRefreshTaskWaitsForTheParts() throws {
        let app = try Self.code(at: "Octo/OctoApp.swift", in: Self.sources())
        let task = try #require(Self.block(".backgroundTask(.appRefresh(FamilyNotices.taskId))", in: app))
        #expect(task.contains("await Diagnostics.shared.note(.refresh)"))
        let wait = try #require(task.range(of: "guard await Launch.shared.parts() != nil else { return }"))
        let check = try #require(task.range(of: "await FamilyNotices.check()"))
        #expect(wait.lowerBound < check.lowerBound)
    }

    @Test func aButtonPressedBeforeThePlayerIsHeldAndAnsweredOnce() throws {
        let sources = try Self.sources()
        let launch = try Self.code(at: "Octo/App/Launch.swift", in: sources)
        #expect(Set(Self.captures(#"commands\.(\w+Command)\b"#, in: launch)) == [
            "playCommand", "pauseCommand", "togglePlayPauseCommand", "nextTrackCommand", "previousTrackCommand",
        ])
        let hold = try #require(Self.block("private func holdRemoteCommands()", in: launch))
        #expect(Self.count(#"\bhold\(commands\."#, in: hold) == 5)
        #expect(Self.count(#"\.addTarget\b"#, in: launch) == 1)
        let initializer = try #require(Self.block("private init()", in: launch))
        #expect(initializer.contains("holdRemoteCommands()"))
        let center = try Self.code(at: "Octo/Playback/NowPlayingCenter.swift", in: sources)
        let setUp = try #require(Self.block("private func setUpCommands()", in: center))
        let release = try #require(setUp.range(of: "Launch.shared.releaseRemoteCommands()"))
        let firstTarget = try #require(setUp.range(of: ".addTarget"))
        #expect(release.lowerBound < firstTarget.lowerBound)
        let parts = try Self.code(at: "Octo/App/AppParts.swift", in: sources)
        let handOver = try #require(Self.block("switch held", in: parts))
        #expect(Self.inside(handOver) == [
            "case .resume?:",
            "switch ConnectBridge.carPlayStart() {",
            "case .hold: break",
            "case .car: player.resume(byPerson: false)",
            "case .person: player.resume()",
            "}",
            "case .pause?: player.pause()",
            "case .next?: player.next()",
            "case .previous?: player.previous()",
            "case nil: break",
        ])
        #expect(!parts.contains("toggle("))
    }

    @Test func theCarGetsItsOwnSceneAndOpensTheFirstActiveDoorFirst() throws {
        let sources = try Self.sources()
        let entries = try Self.code(at: "Octo/System/SystemEntries.swift", in: sources)
        let configure = try #require(Self.block("configurationForConnecting session: UISceneSession", in: entries))
        let car = try #require(Self.block("if session.role == .carTemplateApplication", in: configure))
        #expect(Self.inside(car) == ["return UISceneConfiguration(name: \"CarPlay\", sessionRole: session.role)"])
        #expect(Self.count(#"delegateClass"#, in: configure) == 1)
        let carPlay = try Self.code(at: "Octo/Playback/CarPlay.swift", in: sources)
        let connect = try #require(Self.block("didConnect interfaceController: CPInterfaceController)", in: carPlay))
        let door = try #require(connect.range(of: "Launch.shared.carPlayConnected()"))
        let player = try #require(connect.range(of: "guard let player = await Launch.shared.parts()?.player"))
        #expect(door.lowerBound < player.lowerBound)
        #expect(!connect.contains("CarLink."))
        // Every connect has a root before anything is waited for: the empty list, its words first.
        let connected = SourceText.squashed(connect)
        let root = "let list = CPListTemplate(title: \"Octo\", sections: []) waiting = list showLaunchLine() interfaceController.setRootTemplate(list, animated: false, completion: nil)"
        let words = try #require(connected.range(of: root))
        let wait = try #require(connected.range(of: "waitForParts = Task"))
        #expect(words.upperBound < wait.lowerBound)
        // Until the parts come, the car says why in the car's own words, none included.
        let line = try #require(Self.block("private func showLaunchLine()", in: carPlay))
        #expect(line.contains("guard library == nil, let waiting else { return }"))
        #expect(line.contains("Launch.shared.carLine"))
        #expect(line.contains("waiting.emptyViewTitleVariants = line?.carWords ?? []"))
        #expect(!carPlay.contains("line.words"))
        #expect(!line.contains("setRootTemplate"))
        // The words are followed for one connection: an earlier one's chain ends at its next change.
        #expect(line.contains("guard let self, self.generation == generation else { return }"))
        #expect(connect.contains("generation += 1"))
        let disconnect = try #require(Self.block("didDisconnectInterfaceController interfaceController: CPInterfaceController)", in: carPlay))
        #expect(disconnect.contains("generation += 1"))
        #expect(disconnect.contains("waitForParts?.cancel()"))
        #expect(disconnect.contains("Launch.shared.carPlayDisconnected()"))
        #expect(carPlay.contains("let rowImage = CPListItem.maximumImageSize"))
        #expect(carPlay.contains("interface.carTraitCollection.displayScale"))
        let cover = try #require(Self.block("private func loadCover(", in: carPlay))
        #expect(cover.contains("let px = rowCoverPx"))
        #expect(cover.contains("px: px,"))
        #expect(!carPlay.contains("px: 320"))
    }
}
