import Foundation
import OctoKit
import Testing

/// Automated UX & craft guardrails for iOS (Check #23, octo#200, octo#175, C1/C2/M3).
@Suite struct UxCraftGuardrailsTests {
    @Test func shellUsesCentralizedOctoLayerWithNoRawZIndexLiterals() throws {
        let rawZIndex = try NSRegularExpression(pattern: #"\.zIndex\(\s*[0-9]"#)
        for source in try ServerCallSourceTests.sources() where source.path.hasPrefix("Octo/Shell/") {
            let code = ServerCallSourceTests.code(source)
            let range = NSRange(code.startIndex..<code.endIndex, in: code)
            #expect(rawZIndex.firstMatch(in: code, range: range) == nil, "\(source.path) contains raw numeric .zIndex(...)")
        }
        let mainShell = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        #expect(mainShell.contains("enum OctoLayer"))
        #expect(mainShell.contains("OctoLayer.selectionBar.rawValue"))
        let selectionIdx = try #require(mainShell.range(of: "SelectionBarHost()")?.lowerBound)
        let playerIdx = try #require(mainShell.range(of: "PlayerHost(")?.lowerBound)
        #expect(selectionIdx < playerIdx, "SelectionBarHost must mount below PlayerHost")
    }

    @Test func downloadsPillBlocksHitTestingWhilePlayerIsOpen() throws {
        let mainShell = try MemorySourceTests.code("Octo/Shell/MainShell.swift")
        let pillStart = try #require(mainShell.range(of: "AboveBarTrailing(")?.lowerBound)
        let pillEnd = try #require(mainShell.range(of: "SelectionBarHost()", range: pillStart..<mainShell.endIndex)?.lowerBound)
        let pill = String(mainShell[pillStart..<pillEnd])
        #expect(pill.contains("DownloadsPill()"))
        #expect(pill.contains(".allowsHitTesting(!(playerOpen && hasTrack))"))
    }

    @Test func playerStatusBarSitsBelowToastWindowAndDefersToPresentedSheets() throws {
        let screen = try MemorySourceTests.code("Octo/Player/PlayerScreen.swift")
        #expect(!screen.contains("overlay.windowLevel = .normal + 1"))
        #expect(screen.contains("normal.rawValue + 0.25"))
        #expect(screen.contains("childForStatusBarStyle"))
    }

    @Test func pageFrameDoesNotGloballyOverrideUINavigationController() throws {
        let pageFrame = try MemorySourceTests.code("Octo/Shell/PageFrame.swift")
        #expect(!pageFrame.contains("extension UINavigationController"))
    }

    @Test func byteSourceSerializesDelegateQueueAndCancelsOrphans() throws {
        let bytes = try MemorySourceTests.code("Octo/Playback/ByteSource.swift")
        #expect(bytes.contains("queue.maxConcurrentOperationCount = 1"))
        #expect(!bytes.contains("queue.maxConcurrentOperationCount = 4"))
        #expect(bytes.contains("dataTask.cancel()"))
    }

    @Test func lyricsPaneRespectsInkEliminatesJSONEncoderAndShowsLoadingState() throws {
        let lyrics = try MemorySourceTests.code("Octo/Lyrics/LyricsPane.swift")
        let hardcodedWhite = try NSRegularExpression(pattern: #"\.white(?![A-Za-z0-9_])"#)
        let range = NSRange(lyrics.startIndex..<lyrics.endIndex, in: lyrics)
        #expect(hardcodedWhite.firstMatch(in: lyrics, range: range) == nil, "LyricsPane.swift must use ink instead of hardcoded .white")
        #expect(!lyrics.contains("UIColor.white"))
        #expect(!lyrics.contains("JSONEncoder"))
        #expect(!lyrics.contains("case .loading, .hidden:"))
        #expect(lyrics.contains("case .loading:"))
        #expect(lyrics.contains("holdTask?.cancel()"))
    }

    @Test func downloadsSheetHeaderNeverShrinksBelowAccessibleMinimumScale() throws {
        let sheet = try MemorySourceTests.code("Octo/Discovery/DownloadsSheet.swift")
        let scalePattern = try NSRegularExpression(pattern: #"\.minimumScaleFactor\(\s*([0-9]*\.?[0-9]+)\s*\)"#)
        let range = NSRange(sheet.startIndex..<sheet.endIndex, in: sheet)
        for match in scalePattern.matches(in: sheet, range: range) {
            if let numRange = Range(match.range(at: 1), in: sheet), let value = Double(sheet[numRange]) {
                #expect(value >= 0.7, "minimumScaleFactor(\(value)) shrinks text below readable floor")
            }
        }
    }

    @Test func searchModelCallsTakeInAfterServerSearch() throws {
        let search = try MemorySourceTests.code("Octo/Discovery/SearchModel.swift")
        #expect(search.contains("discovery.takeIn("))
    }

    @Test func queuePlaylistFilterKeepsOnlyLibrarySongsInOrder() {
        let items = [
            QueueItem(trackId: "lib-1", uri: "octo-stream://1", title: "A", artist: "X", source: .none, isFind: false),
            QueueItem(trackId: "lib-auto", uri: "octo-stream://2", title: "B", artist: "X", source: .autoplay, isFind: false),
            QueueItem(trackId: "find:srv-3", uri: "octo-stream://3", title: "C", artist: "X", source: .none, isFind: true),
            QueueItem(trackId: "radio:http://r", uri: "http://r", title: "R", artist: "Radio", source: .none, isFind: false),
            QueueItem(trackId: "file:/tmp/a.mp3", uri: "file:///tmp/a.mp3", title: "F", artist: "X", source: .none, isFind: false),
            QueueItem(trackId: "lib-2", uri: "octo-stream://6", title: "D", artist: "X", source: .you, isFind: false),
        ]
        let slots = [
            QueueSlot(0, "k0"),
            QueueSlot(1, "k1"),
            QueueSlot(2, "k2"),
            QueueSlot(3, "k3"),
            QueueSlot(4, "k4"),
            QueueSlot(5, "k5"),
            QueueSlot(99, "k99"),
        ]
        #expect(QueuePlaylistFilter.libraryIds(slots: slots, items: items) == ["lib-1", "lib-2"])
    }

    @Test func progressiveStreamMimeAllowsOnlyPacketStreams() {
        #expect(isProgressiveStreamMime("audio/mpeg"))
        #expect(isProgressiveStreamMime("audio/mp3"))
        #expect(isProgressiveStreamMime("audio/aac"))
        #expect(isProgressiveStreamMime("audio/aacp"))
        #expect(isProgressiveStreamMime("audio/x-aac; charset=binary"))
        #expect(!isProgressiveStreamMime("audio/flac"))
        #expect(!isProgressiveStreamMime("audio/ogg"))
        #expect(!isProgressiveStreamMime("audio/mp4"))
        #expect(!isProgressiveStreamMime("audio/wav"))
        #expect(!isProgressiveStreamMime(nil))
        #expect(!isProgressiveStreamMime(""))
    }

    @Test func findServerIdStripsPrefixesAndQueueSongOfNeverDoublePrefixes() {
        #expect(findServerId("yt:abc") == "yt:abc")
        #expect(findServerId("find:yt:abc") == "yt:abc")
        #expect(findServerId("find:find:yt:abc") == "yt:abc")
        #expect(findId("find:yt:abc") == "find:yt:abc")

        let itemNoSong = QueueItem(
            trackId: "find:yt:xyz", uri: "octo-stream://x", title: "Found", artist: "Art",
            durationMs: 185_000, isFind: true, song: nil
        )
        let resolvedNoSong = songOf(itemNoSong)
        #expect(resolvedNoSong.id == "yt:xyz")
        #expect(resolvedNoSong.isExternal)

        let badPrefixedSong = Song(id: "find:yt:xyz", title: "Found", artist: "Art", duration: 185, isExternal: true)
        let itemWithBadSong = QueueItem(
            trackId: "find:yt:xyz", uri: "octo-stream://x", title: "Found", artist: "Art",
            durationMs: 185_000, isFind: true, song: badPrefixedSong
        )
        let resolvedWithSong = songOf(itemWithBadSong)
        #expect(resolvedWithSong.id == "yt:xyz")
        #expect(resolvedWithSong.isExternal)
    }

    @Test func radioSongPreservesGenuineThreeMinuteLibrarySongs() {
        let librarySong = Song(id: "lib-3m", title: "Three Minutes", artist: "Band", duration: 180, isExternal: false)
        #expect(radioSong(librarySong).durationMs == 180_000)

        let externalSong = Song(id: "ext-3m", title: "Guessed", artist: "Band", duration: 180, isExternal: true)
        #expect(radioSong(externalSong).durationMs == 0)
    }

    @Test func songFixUsesSingleLibraryPresenterHostWithConditionalOverArtAndInfoHandoff() throws {
        let actions = try MemorySourceTests.code("Octo/Library/LibraryActions.swift")
        #expect(actions.contains("struct FixRequest: Identifiable"))
        #expect(actions.contains("var overArt: Bool = false"))
        #expect(actions.contains(".sheet(item: $actions.info, onDismiss: { actions.promotePendingSongFix() })"))
        #expect(actions.contains(".sheet(item: $actions.songFix"))
        #expect(actions.contains("if request.overArt {"))
        #expect(actions.contains(".preferredColorScheme(.dark)"))
        #expect(actions.contains(".octoOverArt()"))

        let playerView = try MemorySourceTests.code("Octo/Player/NowPlayingView.swift")
        #expect(playerView.contains("libraryActions.songFix == nil"))
        #expect(playerView.contains("overArt: true"))
        #expect(!playerView.contains("SongFixSheet("))
        let topLine = try SourceText.slice(playerView, from: "    private var topLine: some View {", to: "\n    }\n")
        #expect(!topLine.contains("wrench"))
        #expect(!topLine.contains("chevron.down"))
        #expect(!topLine.contains("xmark"))
        #expect(!topLine.contains("Fix"))

        let infoSheet = try MemorySourceTests.code("Octo/Library/SongInfoSheet.swift")
        #expect(infoSheet.contains("var overArt: Bool = false"))
        #expect(infoSheet.contains("requestSongFixFromInfo("))
        #expect(infoSheet.contains("SongFixWords.menuRow"))

        let menus = try MemorySourceTests.code("Octo/Library/LibraryMenus.swift")
        #expect(menus.contains("case .fixSong:"))
        #expect(menus.contains("SongFixWords.menuRow"))
        #expect(menus.contains("fixSong: actions.canOfferSongFix("))
    }

    @Test func songFixSheetUsesSafeAreaBarAndSemanticColors() throws {
        let sheet = try MemorySourceTests.code("Octo/Player/SongFixSheet.swift")
        let hardcodedWhite = try NSRegularExpression(pattern: #"\.white(?![A-Za-z0-9_])"#)
        let range = NSRange(sheet.startIndex..<sheet.endIndex, in: sheet)
        #expect(hardcodedWhite.firstMatch(in: sheet, range: range) == nil)
        #expect(sheet.contains(".safeAreaBar(edge: .bottom"))
        #expect(sheet.contains("SongFixSheetState"))
        #expect(sheet.contains("SongFixWords"))
        #expect(sheet.contains("OctoColor.textPrimary"))
        #expect(sheet.contains("SongFixWords.requestFix"))
        #expect(sheet.contains("state.canPutBack"))
        #expect(sheet.contains("WrongVersionKind.allCases"))
        #expect(sheet.contains("actions.songFix?.id == request.id"))
        let actions = try MemorySourceTests.code("Octo/Library/LibraryActions.swift")
        #expect(actions.contains("Task.sleep(for: .milliseconds(1_200))"))
        #expect(!sheet.contains("\u{2014}"))
        #expect(!sheet.contains("\u{2013}"))
    }

    @Test func lyricsChooserAcceptsExplicitLyricsSongAndEliminatesHardcodedWhite() throws {
        let chooser = try MemorySourceTests.code("Octo/Lyrics/LyricsChooser.swift")
        let hardcodedWhite = try NSRegularExpression(pattern: #"\.white(?![A-Za-z0-9_])"#)
        let range = NSRange(chooser.startIndex..<chooser.endIndex, in: chooser)
        #expect(hardcodedWhite.firstMatch(in: chooser, range: range) == nil)
        #expect(chooser.contains("let target: LyricsSong"))
        #expect(chooser.contains("init(target: LyricsSong"))
        #expect(chooser.contains("OctoColor.textPrimary"))
    }

    @Test func playbackReloadAndOfflineInvalidationWireSpareDeckAndWasPlaying() throws {
        let engine = try MemorySourceTests.code("Octo/Playback/PlaybackEngine.swift")
        #expect(engine.contains("func rewriteQueueItems("))
        #expect(engine.contains("func reloadCurrent(entryId: String, preservePosition: Bool)"))
        #expect(engine.contains("crossfader.forgetReads(of:"))
        #expect(engine.contains("crossfader.edited(currentBefore:"))
        #expect(engine.contains("refreshFollowing()"))
        #expect(engine.contains("let wasPlaying = playWhenReady && !ended"))

        let crossfader = try MemorySourceTests.code("Octo/Playback/Crossfader.swift")
        #expect(crossfader.contains("var loadedEntry: String? { loadedFor }"))

        let offline = try MemorySourceTests.code("Octo/Data/OfflineDownloads.swift")
        #expect(offline.contains("func invalidateAndRefetch(serverId: String"))

        let player = try MemorySourceTests.code("Octo/Player/Player.swift")
        #expect(player.contains("func songFixed("))
        #expect(player.contains("func reloadCurrent(entryId: String, preservePosition: Bool)"))
        #expect(player.contains("engine.rewriteQueueItems("))
        #expect(player.contains("invalidateAndRefetch("))

        let serverDownloads = try MemorySourceTests.code("Octo/Discovery/ServerDownloads.swift")
        #expect(serverDownloads.contains("func follow(songId: String, title: String, searchId: String"))
        #expect(serverDownloads.contains("onSongReplaced"))
    }

    @MainActor
    @Test func findSongsWatchFollowAttachesWithoutDuplicateStart() async {
        let source = FollowOnlyFindSource()
        let watch = FindSongsWatch(source: source, sleep: { _ in await Task.yield() })
        watch.follow(songId: "tr-42", title: "Wick Man", searchId: "srch-42")
        await watch.settle()
        #expect(source.starts == 0)
        #expect(source.gets == ["srch-42", "srch-42"])
        #expect(watch.found?.id == "srch-42")
        #expect(watch.found?.state == "done")
    }
}

private final class FollowOnlyFindSource: FindSource, @unchecked Sendable {
    private let lock = NSLock()
    private var _starts = 0
    private var _gets: [String] = []

    var starts: Int { lock.withLock { _starts } }
    var gets: [String] { lock.withLock { _gets } }

    func start(_ id: String) async throws -> FoundSongs {
        lock.withLock { _starts += 1 }
        return FoundSongs(id: "unexpected", state: "done")
    }

    func get(_ search: String) async throws -> FoundSongs {
        let count = lock.withLock {
            _gets.append(search)
            return _gets.count
        }
        return FoundSongs(id: search, state: count < 2 ? "searching" : "done")
    }

    func pick(_ search: String, _ copy: FoundCandidate, anyway: Bool?) async throws -> PickResult {
        PickResult(pickQueued, nil, nil)
    }
}
