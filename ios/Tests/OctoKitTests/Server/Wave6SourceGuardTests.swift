import Foundation
import Testing

@Suite struct Wave6SourceGuardTests {
    private static func code(_ path: String) throws -> String {
        try MemorySourceTests.code(path)
    }

    @Test func outsideAddsGoThroughTheDispatcher() throws {
        for source in try ServerCallSourceTests.sources() {
            let code = ServerCallSourceTests.code(source)
            if source.path != "OctoKit/Family/FamilyWords.swift" {
                #expect(!code.contains(".usual"), "\(source.path) names OutsideActions.usual")
            }
            if source.path != "Octo/Discovery/Downloads.swift" {
                #expect(!code.contains("OutsideDownloadOk("), "\(source.path) makes leave to download a song found online")
            }
        }
        let downloads = try Self.code("Octo/Discovery/Downloads.swift")
        #expect(downloads.contains("struct OutsideDownloadOk {\n    fileprivate init() {}\n}"))
        let menus = try Self.code("Octo/Library/LibraryMenus.swift")
        #expect(menus.contains("outsideAdd: family.outside.add,"))
        #expect(menus.contains("savesOutside: actions.session.outsideMusic.savesOutside)"))
        let rows = try Self.code("Octo/Screens/Components.swift")
        #expect(rows.components(separatedBy: "offersAdd: offersAdd, add: outsideAdd").count - 1 == 3)
        let swaps = try Self.code("Octo/Discovery/FindSwap.swift")
        #expect(ServerCallSourceTests.count("add: accounts\\.family\\.outside\\.add", in: swaps) == 2)
    }

    @Test func findsAreCachedOnlyWhileTheServerSavesThem() throws {
        let opener = try Self.code("Octo/Playback/SongOpener.swift")
        #expect(opener.components(separatedBy: "let savedKey = find && !context.cachesFinds ? nil : prepared.savedKey").count - 1 == 1)
        let prefetcher = try Self.code("Octo/Data/Prefetcher.swift")
        #expect(prefetcher.components(separatedBy: "maxExternal: context()?.cachesFinds == true ? 1 : 0").count - 1 == 1)
    }

    @Test func liveBytesInvalidatesSessionOnFailureAndDrainsTitleQueue() throws {
        let code = try Self.code("Octo/Playback/LiveStream.swift")
        let liveBytes = try SourceText.slice(code, from: "final class LiveBytes:", to: "final class LiveStreamDecoder:")
        #expect(liveBytes.contains("private var sessionInvalidated = false"))
        let failNow = try SourceText.slice(liveBytes, from: "    private func failNow(_ why: PlayError) -> Bool {", to: "\n    }\n")
        #expect(failNow.contains("sessionInvalidated = true"))
        #expect(!failNow.contains("invalidateAndCancel()"))
        let invAsync = try SourceText.slice(liveBytes, from: "    private func invalidateSessionAsync(_ shouldInvalidate: Bool) {", to: "\n    }\n")
        #expect(invAsync.contains("DispatchQueue.global(qos: .utility).async"))
        #expect(invAsync.contains("invalidateAndCancel()"))
        let didReceiveResponse = try SourceText.slice(liveBytes, from: "    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,", to: "    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data)")
        #expect(didReceiveResponse.contains("invalidateSessionAsync(outcome.shouldInvalidate)"))
        #expect(try SourceText.at("completionHandler(outcome.disposition)", in: didReceiveResponse) < SourceText.at("invalidateSessionAsync(outcome.shouldInvalidate)", in: didReceiveResponse))
        let didReceiveData = try SourceText.slice(liveBytes, from: "    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data)", to: "    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?)")
        let playlistBranch = try SourceText.slice(didReceiveData, from: "if !heardAny && startsLikePlaylist(data) {", to: "return\n        }")
        #expect(playlistBranch.contains("invalidateSessionAsync(shouldInvalidate)"))
        #expect(try SourceText.at("condition.unlock()", in: playlistBranch) < SourceText.at("invalidateSessionAsync(shouldInvalidate)", in: playlistBranch))
        let didComplete = try SourceText.slice(liveBytes, from: "    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?)", to: "\n}\n")
        #expect(didComplete.contains("condition.withLock"))
        #expect(didComplete.contains("invalidateSessionAsync(shouldInvalidate)"))
        let cancel = try SourceText.slice(liveBytes, from: "    func cancel() {", to: "\n    }\n")
        #expect(cancel.contains("session.invalidateAndCancel()"))
        #expect(cancel.contains("sessionInvalidated = true"))
        #expect(try SourceText.at("condition.unlock()", in: cancel) < SourceText.at("session.invalidateAndCancel()", in: cancel))
        let nextFn = try SourceText.slice(liveBytes, from: "    func next(_ count: Int) throws -> Data {", to: "\n    }\n")
        #expect(nextFn.contains("titleQueue.due(read: soundRead)"))
        #expect(try SourceText.at("titleQueue.due(read: soundRead)", in: nextFn) < SourceText.at("if let onTitle", in: nextFn))
    }

    @Test func hlsBytesInvalidatesSessionInDeinitAndAllTerminalPaths() throws {
        let code = try Self.code("Octo/Playback/HlsStream.swift")
        #expect(code.contains("private var sessionInvalidated = false"))
        let deinitBody = try SourceText.slice(code, from: "    deinit {", to: "\n    }\n")
        #expect(deinitBody.contains("reading?.cancel()"))
        #expect(deinitBody.contains("invalidateSession()"))
        let invBody = try SourceText.slice(code, from: "    private func invalidateSession() {", to: "\n    }\n")
        #expect(invBody.contains("session.invalidateAndCancel()"))
        let failBody = try SourceText.slice(code, from: "    private func fail(_ error: PlayError) {", to: "\n    }\n")
        #expect(failBody.contains("invalidateSession()"))
        let readBody = try SourceText.slice(code, from: "    private func read(from start: URL) async {", to: "    private func fetch(")
        #expect(readBody.contains("defer { invalidateSession() }"))
        let finishedCase = try SourceText.slice(readBody, from: "case .finished:", to: "case .stalled:")
        #expect(finishedCase.contains("invalidateSession()"))
    }

    @Test func deckSourceCancelsOpenTokenOnEveryRunExit() throws {
        let code = try Self.code("Octo/Playback/DeckSource.swift")
        let runBody = try SourceText.slice(code, from: "    private func run(startMs: Int) {", to: "    private static let remoteLoudnessHeadCap:")
        #expect(runBody.contains("defer { token.cancel() }"))
        #expect(try SourceText.at("defer { token.cancel() }", in: runBody) < SourceText.at("song = try open(token)", in: runBody))
        #expect(runBody.contains("if !decoder.supportsSeek { return }"))
    }

    @Test func lyricsStoreCapsServerPicksAndRevisionsAndClearsOnServerSwitch() throws {
        let code = try Self.code("Octo/Lyrics/LyricsStore.swift")
        #expect(code.contains("private var serverPicks = CappedMap<String, String>(capacity: 512)"))
        #expect(code.contains("private var revisions = CappedMap<String, Int>(capacity: 512)"))
        #expect(code.contains("serverPicks.removeAll()"))
        #expect(code.contains("revisions.removeAll()"))
    }

    @Test func discoveryCapsChoicesChartListsAndAlbumTops() throws {
        let code = try Self.code("Octo/Discovery/Discovery.swift")
        #expect(code.contains("private var choices = CappedMap<String, (at: Date, value: ChartChoices)>(capacity: 64)"))
        #expect(code.contains("private var chartLists = CappedMap<String, (at: Date, value: ChartList<Song>)>(capacity: 128)"))
        #expect(code.contains("private var albumTops = CappedMap<String, [TopSongRef]>(capacity: 200)"))
    }

    @Test func crossfaderCleansQuietStartsAndGatesMixTapReport() throws {
        let crossfader = try Self.code("Octo/Playback/Crossfader.swift")
        let clearReg = try SourceText.slice(crossfader, from: "    private func clearRegistration(_ generation: Int64) {", to: "\n    }\n")
        #expect(clearReg.contains("quietStarts.remove(generation)"))
        let canceled = try SourceText.slice(crossfader, from: "    private func canceled(_ g: Int64, _ cause: BlendCause) {", to: "\n    }\n")
        #expect(canceled.contains("quietStarts.remove(g)"))
        let release = try SourceText.slice(crossfader, from: "    func release() {", to: "\n    }\n")
        #expect(release.contains("quietStarts.removeAll()"))
        let arm = try SourceText.slice(crossfader, from: "    private func arm(", to: "\n    }\n")
        #expect(arm.contains("if player.output.tap.enabled.load(ordering: .acquiring)"))
        #expect(try SourceText.at("tap.enabled.load(ordering: .acquiring)", in: arm) < SourceText.at("MixTapReport.shared.planned(", in: arm))

        let mixTap = try Self.code("Octo/Playback/MixTap.swift")
        #expect(mixTap.contains("CappedMap<Int64, (startMs: Double, entryMs: Double, rate: Double, pace: Double, outgoing: Int)>(capacity: 64)"))
    }

    @Test func ambientGlowCapsAndPrunesFailedMap() throws {
        let code = try Self.code("Octo/Shell/AmbientGlow.swift")
        #expect(code.contains("private var failed = CappedMap<String, Date>(capacity: ArtworkColorStore.maxFailed)"))
        let loadBody = try SourceText.slice(code, from: "    private func load(_ coverId: String) {", to: "\n    }\n")
        #expect(loadBody.contains("now.timeIntervalSince(when) >= Self.retryAfter"))
        #expect(loadBody.contains("failed[key] = nil"))
    }

    @Test func serverControlsBoundsShareLookupsWithCappedMap() throws {
        let code = try Self.code("Octo/Data/ServerControls.swift")
        #expect(code.contains("private var shareLookups = CappedMap<String, ShareLookup>(capacity: 256)"))
        let drop = try SourceText.slice(code, from: "    private func dropShareLookups() {", to: "\n    }\n")
        #expect(drop.contains("shareLookups.removeAll()"))
    }
}
