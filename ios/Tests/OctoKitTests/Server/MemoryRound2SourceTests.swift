import Foundation
import Testing

/// Source pins for app-target memory and resource lifecycle invariants that cannot instantiate
/// UIKit/AVFoundation/Network types on Linux.
@Suite struct MemoryRound2SourceTests {
    private static func code(_ path: String) throws -> String {
        try MemorySourceTests.code(path)
    }

    @Test func qrScannerBreaksRetainCycleDisablesIntermediateCacheAndSerializesSession() throws {
        let code = try Self.code("Octo/Family/QrScanner.swift")
        #expect(code.contains("reader.found = { [weak reader] link in"))
        #expect(code.contains("CIContext(options: [.cacheIntermediates: false])"))
        #expect(code.contains("defer { invert.setValue(nil, forKey: kCIInputImageKey) }"))
        #expect(code.contains("private let lock = NSLock()"))
        #expect(code.contains(#"DispatchQueue(label: "app.winters.octo.qr.session")"#))
        #expect(code.contains("!frames.isStopped, !Task.isCancelled"))
        let stop = try SourceText.slice(code, from: "    func stop() {", to: "\n    }\n")
        #expect(stop.contains("found = nil"))
        #expect(stop.contains("frames.stop()"))
        #expect(try SourceText.at("session.stopRunning()", in: stop) < SourceText.at("setSampleBufferDelegate(nil, queue: nil)", in: stop))
        #expect(try SourceText.at("setSampleBufferDelegate(nil, queue: nil)", in: stop) < SourceText.at("session.removeInput(", in: stop))
    }

    @Test func liveStreamDecoderAllocatesBuffersOnlyAfterAllThrowingStepsAndClosesPacketParserOnDeinit() throws {
        let code = try Self.code("Octo/Playback/LiveStream.swift")
        #expect(!code.contains("private var packet = UnsafeMutableRawPointer.allocate"))
        #expect(!code.contains("private let packetDescription = UnsafeMutablePointer<AudioStreamPacketDescription>.allocate"))
        let initBody = try SourceText.slice(code, from: "    init(bytes: any LiveByteSource, mimeType: String?, outputRate: Double) throws {", to: "\n    }\n")
        let converterGuard = try SourceText.at("guard status == noErr, let made else {", in: initBody)
        #expect(initBody.contains("if let made { AudioConverterDispose(made) }"))
        #expect(converterGuard < (try SourceText.at("AudioBufferList.allocate(", in: initBody)))
        #expect(converterGuard < (try SourceText.at("UnsafeMutableRawPointer.allocate(", in: initBody)))
        #expect(converterGuard < (try SourceText.at("UnsafeMutablePointer<AudioStreamPacketDescription>.allocate(", in: initBody)))
        let parser = try SourceText.slice(code, from: "private final class PacketParser {", to: "\n    var isEmpty:")
        #expect(parser.contains("deinit {"))
        #expect(parser.contains("close()"))
    }

    @Test func librarySelectionDoesNotRetainSongsGloballyAndMemoryReliefClearsAppCaches() throws {
        let libraryState = try Self.code("Octo/Library/LibraryState.swift")
        #expect(!libraryState.contains("bySongId"))

        let selectionBar = try Self.code("Octo/Shell/SelectionBar.swift")
        #expect(!selectionBar.contains("private var last: SelectionTarget?"))
        #expect(selectionBar.contains("var tracks: [LibraryTrack] = []"))
        #expect(selectionBar.contains("func track(for songId: String) -> LibraryTrack?"))
        let onDisappear = try SourceText.slice(selectionBar, from: ".onDisappear {", to: "\n            }")
        #expect(onDisappear.contains("target.source = PickList()"))
        #expect(selectionBar.contains("didSet { made = nil }"))
        #expect(onDisappear.contains("target.tracks = []"))

        let relief = try Self.code("Octo/App/MemoryRelief.swift")
        #expect(relief.contains("if attached { await clearPictureCaches() }"))
        #expect(relief.contains("if attached { await clearAppCaches() }"))

        let appParts = try Self.code("Octo/App/AppParts.swift")
        #expect(appParts.contains("MemoryRelief.shared.onMemoryWarning"))
        #expect(appParts.contains("liveLibrary?.clearMemory()"))
        #expect(appParts.contains("downloads?.clearMemory()"))
        #expect(appParts.contains("await LoopSource.shared.clearMemory()"))
    }

    @Test func serverSyncScopesCatalogBeforeRebuild() throws {
        let sync = try Self.code("Octo/Data/ServerSync.swift")
        let syncBody = try SourceText.slice(sync, from: "    private func sync(origin: SyncOrigin) async {", to: "\n    }\n")
        #expect(try SourceText.at("stageSource(", in: syncBody) < SourceText.at("library.store.rebuild(", in: syncBody))
        #expect(!syncBody.contains("let read ="))
        #expect(!syncBody.contains("let catalog ="))
    }

    @Test func loopbackListenerUsesSingleQueueAndCancellationHandlersWithoutLockDeadlock() throws {
        let code = try Self.code("Octo/Import/ImportSupport.swift")
        #expect(!code.contains("app.winters.octo.loopback.start"))
        #expect(code.contains(#"DispatchQueue(label: "app.winters.octo.loopback")"#))
        #expect(SourceText.count("withTaskCancellationHandler", in: code) >= 2)
        #expect(code.contains("listener.stateUpdateHandler = { [weak listener]"))
        let closeBody = try SourceText.slice(code, from: "    func close() {", to: "\n    }\n")
        #expect(closeBody.contains("listener.stateUpdateHandler = nil"))
        #expect(closeBody.contains("listener.newConnectionHandler = nil"))
        #expect(closeBody.contains("listener.cancel()"))
    }

    @Test func liveLibraryBoundsPickedCachesCoverKeysAndProtectsVisibleScreens() throws {
        let store = try Self.code("Octo/Discovery/LiveListStore.swift")
        #expect(store.contains("CappedMap<LibraryQuery, [LibraryTrack]>(capacity: 8)"))
        #expect(store.contains("CappedMap<LibraryQuery, [String]>(capacity: 64)"))
        #expect(store.contains("private func performRead() async"))
        #expect(store.contains("func ensureLoaded() async"))
        #expect(store.contains("func pickCovers(_ query: LibraryQuery) async"))
        #expect(store.contains("func preview(_ query: LibraryQuery) async -> [LibraryTrack]"))
        #expect(store.contains("func clearMemory()"))

        let albumView = try Self.code("Octo/Screens/AlbumView.swift")
        #expect(albumView.contains("await liveLibrary.pickCovers(list.query)"))
        #expect(albumView.contains("liveLibrary.coverKeys(for: list.query) ?? shownCovers[list.id] ?? []"))

        let liveViews = try Self.code("Octo/Discovery/LiveListViews.swift")
        #expect(liveViews.contains("@State private var shown: [LibraryTrack]?"))
        #expect(liveViews.contains("@State private var previewTracks: [LibraryTrack]?"))
        #expect(liveViews.contains("await liveLibrary.preview(query)"))

        let menus = try Self.code("Octo/Library/LibraryMenus.swift")
        #expect(menus.contains("if !liveLibrary.loaded"))
    }

    @Test func lineLayerCapsBlurredBitmapsAndClearsMakingBeforeNilGuard() throws {
        let code = try Self.code("Octo/Lyrics/FlowingLayers.swift")
        let show = try SourceText.slice(code, from: "    @MainActor func show(blur: Int, scale: CGFloat) {", to: "\n    }\n")
        #expect(try SourceText.at("self.making.remove(blur)", in: show) < SourceText.at("guard let image else { return }", in: show))
        #expect(show.contains("self.blurred.count > 2"))
        #expect(show.contains("$0 != self.shownBlur"))
        #expect(code.contains("private var blurOrder: [Int] = []"))
    }

    @Test func deckOutputAndPlaybackEngineDrainRetiredDecksAndReleaseStaleHeld() throws {
        let output = try Self.code("Octo/Playback/DeckOutput.swift")
        let stopNow = try SourceText.slice(output, from: "    func stopNow() {", to: "\n    }\n")
        #expect(try SourceText.at("engine.pause()", in: stopNow) < SourceText.at("releaseStaleHeldWhileStopped()", in: stopNow))

        let engine = try Self.code("Octo/Playback/PlaybackEngine.swift")
        #expect(engine.contains("each.onRetire = { [weak self] in self?.ensureTicking() }"))
        let tick = try SourceText.slice(engine, from: "    private func tick() {", to: "\n    }\n")
        #expect(try SourceText.at("releaseStaleHeldWhileStopped()", in: tick) < SourceText.at("deck.poll()", in: tick))
        #expect(tick.contains("!decks.contains(where: \\.hasRetired)"))
    }

    @Test func downloadsBoundsLibraryCachesAndResetsTrackerOnServerSwitch() throws {
        let downloads = try Self.code("Octo/Discovery/Downloads.swift")
        #expect(downloads.contains("private static let maxLibraryCache = 256"))
        #expect(downloads.contains("private var lookupGeneration = 0"))
        #expect(downloads.contains("func clearMemory()"))
        let resume = try SourceText.slice(downloads, from: "    func resume() async {", to: "\n    }\n")
        #expect(resume.contains("clearMemory()"))
        #expect(resume.contains("tracker.reset()"))
    }

    @Test func washArtworkClearsLastTaskInBothOverloadsAndHooksIntoPictureRelief() throws {
        let look = try Self.code("Octo/Player/PlayerLook.swift")
        #expect(SourceText.count("if self.last == task { self.last = nil }", in: look) == 2)
        #expect(look.contains("func clearMemory()"))
        let upkeep = try Self.code("Octo/App/CacheUpkeep.swift")
        let clear = try SourceText.slice(upkeep, from: "func clearPictureCaches() async {", to: "\n}\n")
        #expect(clear.contains("WashArtwork.shared.clearMemory()"))
    }

    @Test func loopSourceBoundsLocatedMapDeduplicatesPostersAndTrimsShelf() throws {
        let loopSource = try Self.code("Octo/Animated/LoopSource.swift")
        #expect(loopSource.contains("CappedMap<String, LoopFile>(capacity: 512)"))
        #expect(loopSource.contains("fetchingPosters: [String: Task<URL?, Never>]"))
        #expect(loopSource.contains("func clearMemory()"))
        let poster = try SourceText.slice(loopSource, from: "    func poster(", to: "\n    }\n")
        #expect(poster.contains("shelf.posterURL(key:"))
        #expect(poster.contains("shelf.touch("))
        #expect(poster.contains("shelf.trim(keep:"))
    }

    @Test func openedFileAccessBalancesSecurityScopedResourcesAcrossPlayHandoff() throws {
        let entries = try Self.code("Octo/System/SystemEntries.swift")
        #expect(entries.contains("ScopedAccessTracker<URL>()"))
        let playOpened = try SourceText.slice(entries, from: "    func playOpened(_ url: URL) async {", to: "\n    }\n")
        #expect(playOpened.contains("url.startAccessingSecurityScopedResource()"))
        #expect(playOpened.contains("if started && !adopted { url.stopAccessingSecurityScopedResource() }"))
        #expect(playOpened.contains("OpenedFileAccess.adopt(url, started: started)"))
        #expect(playOpened.contains("OpenedFileAccess.beginPending(uri)"))
        #expect(playOpened.contains("OpenedFileAccess.endPending(uri)"))
        #expect(playOpened.contains("await player.playNow([song], from: 0)"))

        let player = try Self.code("Octo/Player/Player.swift")
        #expect(player.contains("func syncOpenedFileAccess()"))
        let queueChanged = try SourceText.slice(player, from: "    private func queueChanged() {", to: "\n    }\n")
        #expect(queueChanged.contains("syncOpenedFileAccess()"))
    }
}
