import Foundation
import OctoKit
import OctoSystem
import Synchronization
import Testing

struct ShortcutIntentsTests {
    // MARK: - ShortcutSongMatcher

    @Test func buildQueryHandlesShazamFeaturedArtistVersionMarkersAndWhitespace() {
        #expect(
            ShortcutSongMatcher.buildQuery(
                title: "  SICKO MODE (feat. Drake)  ",
                artist: "  Travis Scott  "
            ) == "SICKO MODE Travis Scott"
        )
        #expect(
            ShortcutSongMatcher.buildQuery(
                title: "Blinding Lights - Single",
                artist: "The Weeknd & Rosalía"
            ) == "Blinding Lights The Weeknd"
        )
        #expect(
            ShortcutSongMatcher.buildQuery(
                title: "Drake - Hotline Bling",
                artist: nil
            ) == "Hotline Bling Drake"
        )
        #expect(
            ShortcutSongMatcher.buildQuery(
                title: "Hotel California (Live)",
                artist: "Eagles"
            ) == "Hotel California live Eagles"
        )
        #expect(
            ShortcutSongMatcher.buildQuery(
                title: "Too Good (Club Remix)",
                artist: "Drake"
            ) == "Too Good remix Drake"
        )
        #expect(
            ShortcutSongMatcher.buildQuery(
                title: "Too Good (Daft Punk Remix)",
                artist: "Drake"
            ) == "Too Good daftpunk remix Drake"
        )
        #expect(
            ShortcutSongMatcher.buildQuery(
                title: "Creep (Acoustic)",
                artist: "Radiohead"
            ) == "Creep acoustic Radiohead"
        )
        #expect(ShortcutSongMatcher.buildQuery(title: "   ", artist: "   ").isEmpty)
        #expect(ShortcutSongMatcher.buildQuery(title: "", artist: "Daft Punk") == "Daft Punk")
    }

    @Test func libraryQueriesSplitCleanTitleForLocalIndex() {
        let queries = ShortcutSongMatcher.libraryQueries(
            title: "Too Good (feat. Rihanna)",
            artist: "Drake"
        )
        #expect(queries.first == "Too Good")
        #expect(queries.contains("Too Good (feat. Rihanna)"))

        let artistOnly = ShortcutSongMatcher.libraryQueries(title: "   ", artist: "Daft Punk")
        #expect(artistOnly == ["Daft Punk"])
    }

    @Test func rankPrefersExactTitleAndArtistMatchAndLibraryOverDuplicateOnline() {
        let candidates: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(
                id: "find:online-dup",
                title: "Too Good (feat. Rihanna)",
                artist: "Drake",
                album: "Views",
                inLibrary: false,
                isOnline: true,
                serverId: "online-dup"
            ),
            ShortcutSongCandidate(
                id: "lib:wrong-artist",
                title: "Too Good",
                artist: "Someone Else",
                album: "Other",
                inLibrary: true
            ),
            ShortcutSongCandidate(
                id: "lib:exact",
                title: "Too Good",
                artist: "Drake feat. Rihanna",
                album: "Views",
                inLibrary: true
            ),
            ShortcutSongCandidate(
                id: "find:remix",
                title: "Too Good (Club Remix)",
                artist: "Drake",
                album: "Remixes",
                inLibrary: false,
                isOnline: true,
                serverId: "remix"
            ),
        ]

        let ranked = ShortcutSongMatcher.rank(
            candidates: candidates,
            title: "Too Good (feat. Rihanna)",
            artist: "Drake",
            limit: 10
        )

        #expect(ranked.first?.id == "lib:exact")
        #expect(!ranked.contains(where: { $0.id == "find:online-dup" }), "online duplicate of library recording must be deduplicated")
        #expect(ranked.contains(where: { $0.id == "find:remix" }), "distinct version such as a remix should stay available")
    }

    @Test func rankPreservesVersionedRemixLiveAndAcousticAboveStudioOriginal() {
        let remixCandidates: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(id: "lib:studio", title: "Too Good", artist: "Drake", inLibrary: true),
            ShortcutSongCandidate(id: "find:remix", title: "Too Good (Club Remix)", artist: "Drake", inLibrary: false, isOnline: true, serverId: "remix"),
        ]
        #expect(
            ShortcutSongMatcher.rank(candidates: remixCandidates, title: "Too Good (Club Remix)", artist: "Drake").first?.id == "find:remix"
        )
        #expect(
            ShortcutSongMatcher.bestMatch(candidates: remixCandidates, title: "Too Good (Club Remix)", artist: "Drake")?.id == "find:remix"
        )

        let liveCandidates: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(id: "lib:studio", title: "Hotel California", artist: "Eagles", inLibrary: true),
            ShortcutSongCandidate(id: "find:live", title: "Hotel California (Live)", artist: "Eagles", inLibrary: false, isOnline: true, serverId: "live"),
        ]
        #expect(
            ShortcutSongMatcher.rank(candidates: liveCandidates, title: "Hotel California (Live)", artist: "Eagles").first?.id == "find:live"
        )
        #expect(
            ShortcutSongMatcher.rank(candidates: liveCandidates, title: "Hotel California (Live)", artist: nil).first?.id == "find:live"
        )

        let acousticCandidates: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(id: "lib:studio", title: "Creep", artist: "Radiohead", inLibrary: true),
            ShortcutSongCandidate(id: "find:acoustic", title: "Creep (Acoustic)", artist: "Radiohead", inLibrary: false, isOnline: true, serverId: "ac"),
        ]
        #expect(
            ShortcutSongMatcher.bestMatch(candidates: acousticCandidates, title: "Creep (Acoustic)", artist: "Radiohead")?.id == "find:acoustic"
        )
    }

    @Test func rankExcludesZeroScoreNonMatchesEvenWhenInLibrary() {
        let candidates: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(id: "lib:unrelated", title: "Bohemian Rhapsody", artist: "Queen", inLibrary: true),
            ShortcutSongCandidate(id: "find:unrelated", title: "Smells Like Teen Spirit", artist: "Nirvana", inLibrary: false, isOnline: true, serverId: "u2"),
        ]

        #expect(ShortcutSongMatcher.rank(candidates: candidates, title: "Blinding Lights", artist: "The Weeknd").isEmpty)
        #expect(ShortcutSongMatcher.rank(candidates: candidates, title: "Blinding Lights", artist: nil).isEmpty)
        #expect(ShortcutSongMatcher.bestMatch(candidates: candidates, title: "Blinding Lights", artist: "The Weeknd") == nil)
    }

    @Test func bestMatchEnforcesConfidenceFloorAgainstWrongArtistAndUnrelatedSongs() {
        let wrongArtistOnly: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(id: "lib:wrong", title: "Hello", artist: "Lionel Richie", inLibrary: true),
        ]
        #expect(
            ShortcutSongMatcher.bestMatch(candidates: wrongArtistOnly, title: "Hello", artist: "Adele") == nil,
            "wrong artist must not pass the confidence floor when artist is supplied"
        )

        let artistOnlyMatch: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(id: "lib:other-song", title: "Rolling in the Deep", artist: "Adele", inLibrary: true),
        ]
        #expect(
            ShortcutSongMatcher.bestMatch(candidates: artistOnlyMatch, title: "Hello", artist: "Adele") == nil,
            "artist-only match must not pass the confidence floor for a different song"
        )

        let rightMatch: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(id: "lib:wrong", title: "Hello", artist: "Lionel Richie", inLibrary: true),
            ShortcutSongCandidate(id: "find:right", title: "Hello", artist: "Adele", inLibrary: false, isOnline: true, serverId: "adele-hello"),
        ]
        #expect(ShortcutSongMatcher.bestMatch(candidates: rightMatch, title: "Hello", artist: "Adele")?.id == "find:right")
    }

    @Test func rankAllowsExactOnlineMatchToBeatWeakLibraryMatch() {
        let candidates: [ShortcutSongCandidate] = [
            ShortcutSongCandidate(
                id: "lib:partial",
                title: "Blinding Lights Interlude",
                artist: "Cover Band",
                inLibrary: true
            ),
            ShortcutSongCandidate(
                id: "find:exact",
                title: "Blinding Lights",
                artist: "The Weeknd",
                inLibrary: false,
                isOnline: true,
                serverId: "exact"
            ),
        ]

        let ranked = ShortcutSongMatcher.rank(
            candidates: candidates,
            title: "Blinding Lights",
            artist: "The Weeknd",
            limit: 5
        )
        #expect(ranked.first?.id == "find:exact")
    }

    @Test func rankClampsLimitAndRejectsEmptyQuery() {
        let candidates = (1...30).map { index in
            ShortcutSongCandidate(
                id: "lib:\(index)",
                title: "Midnight \(index)",
                artist: "Artist",
                inLibrary: true
            )
        }

        #expect(ShortcutSongMatcher.rank(candidates: candidates, title: "   ", artist: nil, limit: 10).isEmpty)
        #expect(ShortcutSongMatcher.rank(candidates: candidates, title: "Midnight", artist: nil, limit: 0).count == 1)
        #expect(ShortcutSongMatcher.rank(candidates: candidates, title: "Midnight", artist: nil, limit: 100).count == 25)
    }

    // MARK: - waitForShortcutAdoption

    @Test func waitForAdoptionReturnsImmediatelyWhenAlreadyAdopted() async {
        let calls = Mutex(0)
        let result = await waitForShortcutAdoption(timeout: .seconds(2), pollInterval: .milliseconds(20)) {
            calls.withLock { $0 += 1 }
            return .adopted("lib:track-1")
        }
        #expect(result == .adopted("lib:track-1"))
        #expect(calls.withLock { $0 } == 1)
    }

    @Test func waitForAdoptionSucceedsAfterDelayedPolls() async {
        let calls = Mutex(0)
        let virtualElapsed = Mutex(Duration.zero)
        let result = await waitForShortcutAdoption(
            timeout: .seconds(5),
            pollInterval: .milliseconds(500),
            elapsed: { virtualElapsed.withLock { $0 } },
            sleep: { step in virtualElapsed.withLock { $0 += step } }
        ) {
            let count = calls.withLock { c -> Int in
                c += 1
                return c
            }
            return count >= 3 ? .adopted("lib:track-delayed") : .pending
        }
        #expect(result == .adopted("lib:track-delayed"))
        #expect(calls.withLock { $0 } == 3)
        #expect(virtualElapsed.withLock { $0 } == .seconds(1))
    }

    @Test func waitForAdoptionPropagatesFailure() async {
        let result = await waitForShortcutAdoption(timeout: .seconds(2), pollInterval: .milliseconds(15)) {
            .failed("No source found")
        }
        #expect(result == .failed("No source found"))
    }

    @Test func waitForAdoptionTimesOutCleanly() async {
        let calls = Mutex(0)
        let virtualElapsed = Mutex(Duration.zero)
        let result = await waitForShortcutAdoption(
            timeout: .seconds(2),
            pollInterval: .milliseconds(500),
            elapsed: { virtualElapsed.withLock { $0 } },
            sleep: { step in virtualElapsed.withLock { $0 += step } }
        ) {
            calls.withLock { $0 += 1 }
            return .pending
        }
        #expect(result == .timedOut)
        #expect(calls.withLock { $0 } == 5)
        #expect(virtualElapsed.withLock { $0 } == .seconds(2))
    }

    @Test func waitForAdoptionRespectsCancellation() async {
        let task = Task {
            await waitForShortcutAdoption(timeout: .seconds(10), pollInterval: .milliseconds(200)) {
                .pending
            }
        }
        try? await Task.sleep(for: .milliseconds(30))
        task.cancel()
        let result = await task.value
        #expect(result == .cancelled)
    }

    // MARK: - OctoSystem Shortcut Models

    @Test func shortcutSongRefAndPlaylistRefSubtitlesAndCodableRoundTrip() throws {
        let song = ShortcutSongRef(
            id: "find:srv-1",
            title: "Starboy",
            artist: "The Weeknd",
            album: "Starboy",
            inLibrary: false,
            isOnline: true,
            serverId: "srv-1"
        )
        #expect(song.subtitle == "The Weeknd")
        let noArtist = ShortcutSongRef(id: "lib:2", title: "Intro", artist: "  ", album: "Discovery", inLibrary: true)
        #expect(noArtist.subtitle == "Discovery")
        let bare = ShortcutSongRef(id: "lib:3", title: "Untitled", artist: "", album: "", inLibrary: true)
        #expect(bare.subtitle == "Song")

        let encodedSong = try JSONEncoder().encode(song)
        let decodedSong = try JSONDecoder().decode(ShortcutSongRef.self, from: encodedSong)
        #expect(decodedSong == song)

        let one = PlaylistRef(id: "pl-1", name: "Roadtrip", songCount: 1)
        let many = PlaylistRef(id: "pl-2", name: "Favorites", songCount: 12)
        #expect(one.subtitle == "1 song")
        #expect(many.subtitle == "12 songs")
        let encodedPlaylist = try JSONEncoder().encode(many)
        let decodedPlaylist = try JSONDecoder().decode(PlaylistRef.self, from: encodedPlaylist)
        #expect(decodedPlaylist == many)
    }

    @Test func addOutcomeDistinguishesHardPlaylistErrorDeferredWaitIdempotencyAndOfflineSave() {
        #expect(ShortcutSearchScope.all.includesLibrary && ShortcutSearchScope.all.includesOnline)
        #expect(ShortcutSearchScope.library.includesLibrary && !ShortcutSearchScope.library.includesOnline)
        #expect(!ShortcutSearchScope.online.includesLibrary && ShortcutSearchScope.online.includesOnline)
        #expect(ShortcutRepeatChoice.allCases == [.off, .all, .one])

        let song = ShortcutSongRef(id: "lib:1", title: "One More Time", artist: "Daft Punk", inLibrary: true)

        let already = ShortcutAddOutcome(status: .alreadyInLibrary, song: song, playlistAdded: true, playlistNote: "Party")
        #expect(already.errorMessage == nil)
        #expect(already.dialog.contains("One More Time"))
        #expect(already.dialog.contains("Party"))

        let idempotent = ShortcutAddOutcome(
            status: .alreadyInLibrary,
            song: song,
            playlistAlreadyPresent: true,
            playlistNote: "Party"
        )
        #expect(idempotent.errorMessage == nil)
        #expect(idempotent.dialog.contains("already in \"Party\""))

        let offlineLocal = ShortcutAddOutcome(
            status: .alreadyInLibrary,
            song: song,
            playlistAdded: true,
            playlistLocalOnly: true,
            playlistNote: "Party"
        )
        #expect(offlineLocal.errorMessage == nil)
        #expect(offlineLocal.dialog.contains("on this device. It will sync when online."))

        let hardPlaylistError = ShortcutAddOutcome(
            status: .alreadyInLibrary,
            song: song,
            playlistError: "The server skipped \"One More Time\" and could not add it to \"Party\"."
        )
        #expect(hardPlaylistError.errorMessage == "The server skipped \"One More Time\" and could not add it to \"Party\".")

        let deferred = ShortcutAddOutcome(
            status: .downloadRequested,
            song: song,
            playlistNote: "It can be added to \"Gym\" once it finishes downloading."
        )
        #expect(deferred.errorMessage == nil)
        #expect(deferred.dialog.contains("Requested"))
        #expect(deferred.dialog.contains("once it finishes downloading"))

        let refused = ShortcutAddOutcome(status: .refused("Downloads are disabled for this account."), song: song)
        #expect(refused.errorMessage == "Downloads are disabled for this account.")
        #expect(refused.dialog == "Downloads are disabled for this account.")

        let createdSkipped = ShortcutCreatePlaylistResult(
            playlist: PlaylistRef(id: "pl-9", name: "Mix", songCount: 2),
            skippedCount: 1,
            skippedNote: "1 song was skipped (online songs are not in your library yet).",
            localOnly: true
        )
        #expect(createdSkipped.dialog.contains("on this device. It will sync when online."))
        #expect(createdSkipped.dialog.contains("1 song was skipped"))
    }

    // MARK: - Source-Level Static Guardrails

    private static func iosSourcesRoot() throws -> URL {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while dir.path != "/" && !dir.path.isEmpty {
            let candidate = dir.appendingPathComponent("Sources")
            if FileManager.default.fileExists(atPath: candidate.appendingPathComponent("OctoIntents").path) {
                return candidate
            }
            dir = dir.deletingLastPathComponent()
        }
        throw NSError(domain: "ShortcutIntentsTests", code: 1, userInfo: [NSLocalizedDescriptionKey: "ios/Sources not found"])
    }

    @Test func noAppIntentsMacrosExistAnywhereInSources() throws {
        let root = try Self.iosSourcesRoot()
        let macroPattern = try Regex(#"@App(?:Intent|Entity|Enum)\s*\("#)
        let enumerator = FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil)
        while let url = enumerator?.nextObject() as? URL {
            guard url.pathExtension == "swift" else { continue }
            let text = try String(contentsOf: url, encoding: .utf8)
            #expect(text.firstMatch(of: macroPattern) == nil, "Forbidden AppIntents macro in \(url.lastPathComponent)")
        }
    }

    @Test func shortcutIntentsRouteThroughIntentHostAndRespectHardeningInvariants() throws {
        let root = try Self.iosSourcesRoot()
        let shortcuts = try String(contentsOf: root.appendingPathComponent("Octo/System/ShortcutIntents.swift"), encoding: .utf8)
        #expect(shortcuts.contains("OctoIntentHost."))
        #expect(!shortcuts.contains("SystemActions.shared"), "Shortcut intents must route through OctoIntentHost, not SystemActions.shared directly")
        #expect(shortcuts.contains("inputConnectionBehavior: .connectToPreviousIntentResult"))
        #expect(shortcuts.contains("$title.requestValue("))
        #expect(shortcuts.contains("struct WritablePlaylistOptionsProvider: DynamicOptionsProvider"))
        #expect(shortcuts.contains("enum ShortcutToggleEnum: String, AppEnum"))
        #expect(!shortcuts.contains("by entity"), "Intent descriptions must use plain user words")

        let expectedIntents = [
            "SearchSongsIntent",
            "AddSongToLibraryIntent",
            "AddSongToPlaylistIntent",
            "CreatePlaylistIntent",
            "GetPlaylistsIntent",
            "TogglePlayPauseIntent",
            "PlaySongIntent",
            "PlayNextIntent",
            "AddToQueueIntent",
            "SetShuffleIntent",
            "SetRepeatIntent",
            "LikeCurrentSongIntent",
            "GetCurrentSongIntent",
        ]
        for intentName in expectedIntents {
            #expect(shortcuts.contains("struct \(intentName):"), "Missing \(intentName)")
        }

        let playback = try String(contentsOf: root.appendingPathComponent("OctoIntents/PlaybackIntents.swift"), encoding: .utf8)
        #expect(playback.contains("struct PlayIntent: AudioPlaybackIntent"))
        #expect(playback.contains("struct ResumeIntent: AudioPlaybackIntent"))
        #expect(playback.components(separatedBy: "isDiscoverable: Bool { true }").count - 1 == 4)
        #expect(playback.components(separatedBy: "isDiscoverable: Bool { false }").count - 1 == 1)

        let provider = try String(contentsOf: root.appendingPathComponent("Octo/System/OctoShortcuts.swift"), encoding: .utf8)
        let shortcutCount = provider.components(separatedBy: "AppShortcut(").count - 1
        #expect(shortcutCount >= 1 && shortcutCount <= 10, "Apple caps AppShortcutsProvider at 10 shortcuts (found \(shortcutCount))")

        let stores = try String(contentsOf: root.appendingPathComponent("Octo/Data/Stores.swift"), encoding: .utf8)
        #expect(stores.contains("func addAndWait("))
        #expect(stores.contains("await sync.flush("))
        #expect(stores.contains("store.playlistItems(id)"))

        let downloads = try String(contentsOf: root.appendingPathComponent("Octo/Discovery/Downloads.swift"), encoding: .utf8)
        #expect(downloads.contains("func adoptedId(for songId: String) -> String?"))
        #expect(downloads.contains("func watchingForShortcut(_ songId: String)"))
        #expect(downloads.contains("func addOutsideForShortcut(_ song: Song)"))

        let actions = try String(contentsOf: root.appendingPathComponent("Octo/System/SystemActions.swift"), encoding: .utf8)
        #expect(actions.contains("data.downloads.adoptedId(for:"))
        #expect(!actions.contains("data.downloads.adoptions?["), "Must use Downloads.adoptedId(for:) rather than indexing adoptions directly")
        #expect(actions.contains("await data.downloads.ensureFamilyPlan()"))
        #expect(actions.contains("data.downloads.watchingForShortcut("))
        #expect(!actions.contains("data.downloads.showing("), "Background Shortcuts must use watchingForShortcut, not showing")
        #expect(actions.contains("ShortcutSongMatcher.bestMatch("))
        #expect(actions.contains("titleKeys(title)"))
        #expect(actions.contains("async let libTask"))
        #expect(actions.contains("OUTSIDE_OFF_NOTE"))
        #expect(actions.contains("keepsInQueue(isFind: true"))
    }

    @Test func shortcutSourceFilesArePureLfWithNoEmOrEnDashes() throws {
        let root = try Self.iosSourcesRoot()
        let paths = [
            "OctoSystem/ShortcutModels.swift",
            "OctoKit/System/ShortcutSongMatcher.swift",
            "OctoIntents/IntentHost.swift",
            "OctoIntents/PlaybackIntents.swift",
            "Octo/System/ShortcutIntents.swift",
            "Octo/System/SystemActions.swift",
            "Octo/System/OctoShortcuts.swift",
            "Octo/Data/Stores.swift",
            "Octo/Data/PlaylistSync.swift",
            "Octo/Data/ListeningSync.swift",
            "Octo/Discovery/Downloads.swift",
            "Octo/Family/FamilyHub.swift",
            "Octo/App/AppParts.swift",
            "Octo/Player/Player.swift",
        ]
        for rel in paths {
            let data = try Data(contentsOf: root.appendingPathComponent(rel))
            #expect(!data.contains(0x0D), "CR byte found in \(rel)")
            let text = String(decoding: data, as: UTF8.self)
            #expect(!text.contains("\u{2014}"), "Em dash found in \(rel)")
            #expect(!text.contains("\u{2013}"), "En dash found in \(rel)")
        }
    }
}
