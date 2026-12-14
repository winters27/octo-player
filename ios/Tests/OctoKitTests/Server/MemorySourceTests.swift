import Foundation
import Testing

/// Source pins for the app's memory wiring, read from its sources (ios/Sources/Octo): each rule
/// is tested in OctoKit, and these check that the app goes through it.
@Suite struct MemorySourceTests {
    static let pictureFiles = ["Octo/Data/Artwork.swift", "Octo/App/Covers.swift", "Octo/Discovery/StationLogo.swift", "Octo/Library/PlaylistArt.swift"]

    /// An app file without its comment lines, its line breaks kept.
    static func code(_ path: String) throws -> String {
        try SourceText.read(path).components(separatedBy: "\n")
            .filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("//") }
            .joined(separator: "\n")
    }

    /// Red when a Security type is force cast again: an import answer of another type would crash
    /// a sign-in or a launch.
    @Test func noSecurityTypeIsForceCast() throws {
        for source in try ServerCallSourceTests.sources() where source.path.hasPrefix("Octo/") {
            #expect(!ServerCallSourceTests.code(source).contains("as! Sec"), "\(source.path)")
        }
        #expect(try Self.code("Octo/App/ServerTrust.swift").contains("guard CFGetTypeID(object) == SecIdentityGetTypeID() else { return nil }"))
        for path in ["Octo/App/ServerTrust.swift", "Octo/SignIn/CertificateCheck.swift"] {
            #expect(try Self.code(path).contains("let found = checkedIdentity(first[kSecImportItemIdentity as String])"), "\(path)")
        }
    }

    /// Red when a picture cache has no byte budget, puts a picture in without its cost, or decodes
    /// outside `decodePicture`.
    @Test func everyPictureCacheHasABudgetAndCostsEachPicture() throws {
        for path in Self.pictureFiles {
            var code = try Self.code(path)
            if path == "Octo/App/Covers.swift" {
                // The decoding helpers at the end of the file are checked on their own below.
                code = try #require(code.components(separatedBy: "extension PictureBudget {").first)
            }
            #expect(code.contains("totalCostLimit = PictureBudget."), "\(path): no byte budget")
            for line in code.components(separatedBy: "\n") where line.contains("setObject(") {
                #expect(line.contains("cost: PictureBudget.cost("), "\(path): \(line)")
            }
            for decode in ["byPreparingThumbnail", "preparingForDisplay", "UIImage(data:", "CGImageSourceCreateThumbnailAtIndex"] {
                #expect(!code.contains(decode), "\(path) decodes outside decodePicture: \(decode)")
            }
            #expect(code.contains("decodePicture("), "\(path)")
        }
        for path in ["Octo/App/Covers.swift", "Octo/Data/Artwork.swift"] {
            let code = try Self.code(path)
            #expect(!code.contains("setObject("), "\(path): an insert outside the evictions' keep")
            #expect(code.contains("PictureEvictions(cost: { ($0 as? UIImage).map { PictureBudget.cost($0) } ?? 0 })"), "\(path)")
            #expect(code.contains("memory.delegate = evictions"), "\(path)")
            #expect(code.contains("evictions.keep("), "\(path)")
        }
        let thumbnail = try SourceText.slice(try Self.code("Octo/App/Covers.swift"), from: "private func thumbnail(", to: "\n}\n")
        for option in ["kCGImageSourceThumbnailMaxPixelSize: max(1, maxSide)", "kCGImageSourceCreateThumbnailFromImageAlways: true",
                       "kCGImageSourceShouldCacheImmediately: true", "kCGImageSourceCreateThumbnailWithTransform: true"] {
            #expect(thumbnail.contains(option), "\(option)")
        }
    }

    /// Red when a saved-copy write goes back to a loose task, or the writer's flushes and close
    /// move.
    @Test func everySavedCopyCallGoesThroughItsWriter() throws {
        let code = try Self.code("Octo/Playback/ByteSource.swift")
        #expect(!code.contains("Task {"))
        #expect(!code.contains("Task.detached"))
        for call in ["StreamCache.shared.write(", "StreamCache.shared.describe(", "StreamCache.shared.answered("] {
            #expect(!code.contains(call), "\(call)")
        }
        #expect(code.contains("savedWriter = savedKey.map { SavedCopyWriter(key: $0, generation: made) }"))
        #expect(code.contains("savedWriter?.add(data, at: writeAt)"))
        let start = try SourceText.slice(code, from: "    private func start(from offset: Int64) throws {", to: "\n    }\n")
        #expect(start.contains("savedWriter?.flush()"))
        let ended = try SourceText.slice(code, from: "didCompleteWithError error: Error?) {", to: "\n    }\n")
        #expect(ended.contains("savedWriter?.flush()"))
        let cancel = try SourceText.slice(code, from: "    func cancel() {\n        condition.lock()", to: "\n    }\n")
        #expect(cancel.contains("savedWriter?.close()"))
        let gone = try SourceText.slice(code, from: "    deinit {\n        savedWriter?.close()", to: "\n    }\n")
        #expect(gone.contains("try? FileManager.default.removeItem(at: file)"))
        let writer = try Self.code("Octo/Data/SavedCopyWriter.swift")
        #expect(SourceText.count("for await item in stream", in: writer) == 1)
        #expect(SourceText.count("continuation.finish()", in: writer) == 1)
        #expect(try SourceText.slice(writer, from: "    func close() {", to: "\n    }\n").contains("continuation.finish()"))
    }

    /// Red when a reader of a cached file stops touching it, so the trims would let go of covers
    /// still in daily use.
    @Test func everyReaderOfACachedFileTouchesIt() throws {
        let covers = try SourceText.slice(try Self.code("Octo/App/Covers.swift"), from: "    private static func read(_ files: [URL], step: Int)",
                                          to: "\n    }\n")
        #expect(SourceText.squashed(covers).contains("guard let image = decodePicture(data, step: step) else { continue } touchIfOld(file) return (image, false)"))
        let artwork = try SourceText.slice(try Self.code("Octo/Data/Artwork.swift"), from: "    private func load(_ attempt: ServerCoverTry",
                                           to: "\n    }\n")
        #expect(SourceText.squashed(artwork).contains("if let image = decodePicture(data, step: attempt.px) { touchIfOld(file) return (image, false) }"))
        let art = try SourceText.slice(try Self.code("Octo/Library/PlaylistArt.swift"), from: "    func art(_ spec: CoverSpec, side: Int)",
                                       to: "\n    }\n")
        #expect(SourceText.squashed(art).contains(
            "if let data = try? Data(contentsOf: file), let stored = decodePicture(data, step: side) { touchIfOld(file) return stored }"))
    }

    /// Red when anything that reaches the output runs before the first start again.
    @Test func nothingReachesTheOutputBeforeTheFirstStart() throws {
        let code = try Self.code("Octo/Playback/DeckOutput.swift")
        let made = try SourceText.slice(code, from: "    init(decks: [Deck]) {", to: "\n    }\n")
        for name in ["outputNode", "mainMixerNode", "connectOutput(", "prepare(", ".connect("] {
            #expect(!made.contains(name), "init names \(name)")
        }
        let wire = try SourceText.slice(code, from: "    private func wire() {", to: "\n    }\n")
        #expect(SourceText.squashed(wire).contains(
            "guard !wired else { return } wired = true for deck in decks { connect(deck) } connectOutput() engine.prepare()"))
        let start = try SourceText.slice(code, from: "    func start() -> Start {", to: "\n    }\n")
        #expect(try SourceText.at("wire()", in: start) < SourceText.at("startEngine()", in: start))
        let delays = try SourceText.slice(code, from: "    func updateDelays() {", to: "\n    }\n")
        #expect(SourceText.squashed(delays).contains("func updateDelays() { guard wired else { return }"))
        let changed = try SourceText.slice(code, from: "forName: .AVAudioEngineConfigurationChange", to: "})")
        #expect(changed.contains("guard let self, self.wired, !self.engine.isRunning else { return }"))
        let rebuild = try SourceText.slice(code, from: "    private func rebuildEngine() {", to: "\n    }\n")
        for name in ["outputNode", "mainMixerNode", "connectOutput(", "prepare(", ".connect("] {
            #expect(!rebuild.contains(name), "rebuildEngine names \(name)")
        }
        let reset = try SourceText.slice(code, from: "forName: AVAudioSession.mediaServicesWereResetNotification", to: "})")
        #expect(reset.contains("self.rebuildEngine()"))
        #expect(reset.contains("if self.wanted { self.start() }"))
    }

    /// Red when the render could read the queue item for a song's start, or a station's deck could
    /// feed the live tap.
    @Test func aDeckSourceKeepsWhetherItsSongIsHeard() throws {
        let code = try Self.code("Octo/Playback/DeckSource.swift")
        #expect(code.contains("    let listens: Bool\n"))
        #expect(code.contains("listens = !item.isRadioStation"))
        #expect(!code.contains("var listens"))
    }

    /// Red when one of the small sets or maps goes back to growing for the whole run.
    @Test func theSmallSetsAndMapsAreCapped() throws {
        let pins: [(path: String, text: String)] = [
            ("Octo/App/Covers.swift", "private nonisolated let standIns = Mutex(CappedSet<String>(capacity: PictureBudget.standInsKept))"),
            ("Octo/Data/Artwork.swift", "private nonisolated let standIns = Mutex(CappedSet<String>(capacity: PictureBudget.standInsKept))"),
            ("Octo/Playback/PlayableItems.swift", "static var unplayableCopies = CappedSet<String>(capacity: 1_024)"),
            ("Octo/Animated/AnimatedArtStore.swift", "private var lookedUp = CappedMap<String, String?>(capacity: 2_048)"),
            ("Octo/Animated/AnimatedArtStore.swift", "lookedUp.removeAll()"),
            ("Octo/Library/PlaylistArt.swift", "private var palettes = CappedMap<String, CoverPalette>(capacity: PictureBudget.palettesKept)"),
            ("Octo/Discovery/ArtistExtras.swift", "private var cache = CappedMap<String, ArtistExtras>(capacity: 200)"),
            ("Octo/Discovery/ArtistExtras.swift", "private var outsideCache = CappedMap<String, OutsideAnswer>(capacity: 200)"),
            ("Octo/Discovery/Discovery.swift", "private var albumTops = CappedMap<String, [TopSongRef]>(capacity: 200)"),
            ("Octo/Discovery/StationLogo.swift", "failed = failed.filter { now.timeIntervalSince($0.value) < Self.retryAfter }"),
        ]
        for pin in pins {
            #expect(try Self.code(pin.path).contains(pin.text), "\(pin.path): \(pin.text)")
        }
        let report = try SourceText.slice(try Self.code("Octo/Playback/MixTap.swift"),
                                          from: "    private func report(_ generation: Int64, _ output: DeckOutput) {", to: "\n    }\n")
        #expect(try SourceText.at("plans.removeValue(forKey: generation)", in: report) < SourceText.at("ended with no start", in: report))
    }

    /// Red when an artist page's answer in flight can refill what a forget just dropped.
    @Test func anArtistPageAForgetOvertookIsNotKept() throws {
        let code = try Self.code("Octo/Discovery/ArtistExtras.swift")
        let forget = try SourceText.slice(code, from: "    func forget(_ artistId: String) {", to: "\n    }\n")
        #expect(forget.contains("forgets.forget(artistId)"))
        let ask = try SourceText.slice(code, from: "    func forArtist(_ artist: LibraryArtist) async -> ArtistExtras? {", to: "\n    }\n")
        #expect(try SourceText.at("let asked = forgets.count(artist.id)", in: ask) < SourceText.at("await serverArtistId(", in: ask))
        #expect(ask.contains(#"if forgets.stillCurrent(artist.id, since: asked) { cache["\(server)|\(artist.id)"] = extras }"#))
        #expect(SourceText.count(#"cache["\(server)|\(artist.id)"] = extras"#, in: ask) == 1)
        // The releases outside the library: forgotten with the rest, and kept only when no forget overtook them.
        #expect(forget.contains(#"for key in outsideCache.keys where key.hasSuffix("|\(artistId)") { outsideCache[key] = nil }"#))
        let outside = try SourceText.slice(code, from: "    func outsideFor(_ artist: LibraryArtist, after last: OutsideAnswer? = nil) async -> OutsideAnswer? {", to: "\n    }\n")
        #expect(try SourceText.at("let asked = forgets.count(artist.id)", in: outside) < SourceText.at("await serverArtistId(", in: outside))
        #expect(outside.contains(#"if forgets.stillCurrent(artist.id, since: asked) { outsideCache["\(server)|\(artist.id)"] = shelves }"#))
        #expect(SourceText.count(#"outsideCache["\(server)|\(artist.id)"] = shelves"#, in: outside) == 1)
    }

    /// Red when a picture cache is left out of the memory warning's clearing.
    @Test func aMemoryWarningEmptiesEveryPictureCache() throws {
        let clear = try SourceText.slice(try Self.code("Octo/App/CacheUpkeep.swift"), from: "func clearPictureCaches() async {", to: "\n}\n")
        for call in ["Covers.shared.clearMemory()", "await ArtworkCache.shared.clearMemory()", "await StationLogos.shared.clearMemory()",
                     "await PlaylistArt.shared.clearMemory()"] {
            #expect(clear.contains(call), "\(call)")
        }
        for path in Self.pictureFiles {
            let body = try SourceText.slice(try Self.code(path), from: "func clearMemory() {", to: "\n    }\n")
            #expect(body.contains("removeAllObjects()"), "\(path)")
        }
    }

    /// Red when a cover folder leaves the one trim, a cache trims itself at launch again, or the
    /// trim's order goes back to the access date.
    @Test func theCoverFoldersAreTrimmedByOneRule() throws {
        let upkeep = try Self.code("Octo/App/CacheUpkeep.swift")
        let folders: [(path: String, name: String, room: String)] = [
            ("Octo/App/Covers.swift", "covers", "coversDisk"),
            ("Octo/Data/Artwork.swift", "artwork", "artworkDisk"),
            ("Octo/Library/PlaylistArt.swift", "playlist-art", "playlistArtDisk"),
        ]
        for folder in folders {
            #expect(try Self.code(folder.path).contains("appendingPathComponent(\"\(folder.name)\")"), "\(folder.path)")
            #expect(upkeep.contains("(\"\(folder.name)\", PictureBudget.\(folder.room))"), "\(folder.name)")
        }
        #expect(upkeep.contains("CacheTrimPlan.deletions("))
        #expect(upkeep.contains(".contentModificationDateKey"))
        #expect(!upkeep.contains("contentAccessDate"))
        let artwork = try Self.code("Octo/Data/Artwork.swift")
        #expect(!artwork.contains("contentAccessDate"))
        #expect(!artwork.contains("func trim("))
        let start = try SourceText.slice(upkeep, from: "    static func start(activity: AppActivityGate) {", to: "\n    }\n")
        #expect(start.contains("activity.whenFirstActive {"))
        #expect(start.contains(".seconds(30)"))
        #expect(start.contains("PictureBudget.trimDue(lastMs:"))
    }

    /// Red when the dead player tap or the dead stream files come back.
    @Test func theDeadPlayerTapIsGone() throws {
        let sound = try Self.code("Octo/Sound/SoundProcessor.swift")
        for name in ["makeTap", "TapContext", "SoundHandOff", "MTAudioProcessingTap", "MediaToolbox", "songStarted"] {
            #expect(!sound.contains(name), "\(name)")
        }
        let paths = try ServerCallSourceTests.sources().map(\.path)
        #expect(!paths.contains("Octo/Player/TrustedStream.swift"))
        #expect(!paths.contains("Octo/Data/CachingStream.swift"))
    }
}
