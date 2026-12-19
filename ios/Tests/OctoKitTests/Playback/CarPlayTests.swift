import Foundation
import Testing
@testable import OctoKit
@testable import OctoSystem

@Suite struct CarPlayTests {
    // MARK: The strip's offer in the car

    @Test func connectOfferLeadsQuickPlay() {
        let en = OctoStrings.shared.forLocale(.en)
        let pc = ConnectPlace(baseDeviceId: "x_pc", deviceId: "c_pc", name: "Home PC", live: true, playing: true, session: 7,
                              current: ConnectNowPlaying(trackId: "s1", title: "Nightcall", coverArtId: "al-1"))
        let row = CarPlayConnectRow.of(.playing(pc), words: en)
        #expect(row?.title == "Nightcall")
        #expect(row?.detail == "Continue from Home PC")
        #expect(row?.coverArtId == "al-1")
        var nextSong = pc
        nextSong.current = ConnectNowPlaying(trackId: "s2", title: "Genesis")
        #expect(CarPlayConnectRow.of(.playing(nextSong), words: en)?.key == row?.key)
        var newSession = pc
        newSession.session = 8
        #expect(CarPlayConnectRow.of(.playing(newSession), words: en)?.key != row?.key)
        #expect(CarPlayConnectRow.of(.resume(pc, live: false, ageMs: 60_000), words: en)?.key != row?.key)
        #expect(CarPlayConnectRow.of(.none, words: en) == nil)
        #expect(CarPlayConnectRow.of(.moving(nil), words: en) == nil)
        let saved = CarPlayConnectRow.of(.saved(SavedQueueOffer(trackId: "s9", changedMs: 5, changedBy: "Octo", title: "Midnight City")), words: en)
        #expect(saved?.detail == "Last played on another device")
        let ru = OctoStrings.shared.forLocale(.ru)
        #expect(CarPlayConnectRow.of(.playing(pc), words: ru)?.detail == "Продолжить: Home PC")
    }

    @Test func playCommandRightAfterCarConnectIsHeldWhileMusicPlaysElsewhere() {
        #expect(carConnectPlayHolds(msSinceCarConnected: 1_000, musicPlaysElsewhere: true))
        #expect(carConnectPlayHolds(msSinceCarConnected: carConnectPlayHoldMs, musicPlaysElsewhere: true))
        #expect(!carConnectPlayHolds(msSinceCarConnected: carConnectPlayHoldMs + 1, musicPlaysElsewhere: true))
        #expect(!carConnectPlayHolds(msSinceCarConnected: 1_000, musicPlaysElsewhere: false))
        #expect(!carConnectPlayHolds(msSinceCarConnected: nil, musicPlaysElsewhere: true))
    }

    // MARK: CarPlayNowPlayingState

    @Test func idleStateDisablesAllNowPlayingActions() {
        #expect(CarPlayNowPlayingState.evaluate(trackId: nil, queueCount: 0) == .idle)
        #expect(CarPlayNowPlayingState.evaluate(trackId: "", queueCount: 5) == .idle)
        #expect(!CarPlayNowPlayingState.idle.isUpNextEnabled)
        #expect(!CarPlayNowPlayingState.idle.isAlbumArtistEnabled)
        #expect(!CarPlayNowPlayingState.idle.canStartRadio)
        #expect(!CarPlayNowPlayingState.idle.showsPlaybackModes)
        #expect(CarPlayNowPlayingState.idle.primaryAction == .none)
    }

    @Test func libraryTrackEnablesHeartModesRadioAndNavigation() {
        let liked = CarPlayNowPlayingState.evaluate(
            trackId: "s:1|t-1",
            albumId: "s:1|al-1",
            artistId: "s:1|ar-1",
            queueCount: 5,
            liked: ["s:1|t-1"])
        #expect(liked.isUpNextEnabled)
        #expect(liked.isAlbumArtistEnabled)
        #expect(liked.canStartRadio)
        #expect(liked.showsPlaybackModes)
        #expect(liked.primaryAction == .like(liked: true))

        let singleUnliked = CarPlayNowPlayingState.evaluate(
            trackId: "s:1|t-2",
            albumId: "   ",
            artistId: "s:1|ar-2",
            queueCount: 1,
            liked: ["s:1|t-1"])
        #expect(!singleUnliked.isUpNextEnabled)
        #expect(singleUnliked.isAlbumArtistEnabled)
        #expect(singleUnliked.canStartRadio)
        #expect(singleUnliked.primaryAction == .like(liked: false))

        let noIds = CarPlayNowPlayingState.evaluate(
            trackId: "s:1|t-3",
            albumId: nil,
            artistId: "",
            queueCount: 2)
        #expect(!noIds.isAlbumArtistEnabled)

        let noLibrary = CarPlayNowPlayingState.evaluate(
            trackId: "s:1|t-1",
            albumId: "s:1|al-1",
            artistId: "s:1|ar-1",
            queueCount: 5,
            hasLibrary: false)
        #expect(!noLibrary.isAlbumArtistEnabled)
    }

    @Test func outsideTrackHonorsDownloadStabilityAndDisablesAlbumArtist() {
        let canDownload = CarPlayNowPlayingState.evaluate(
            trackId: "find:ext-1",
            isFind: true,
            albumId: "ignored",
            artistId: "ignored",
            queueCount: 3,
            downloads: [:],
            outsideAdd: .download)
        #expect(canDownload.isUpNextEnabled)
        #expect(!canDownload.isAlbumArtistEnabled)
        #expect(canDownload.canStartRadio)
        #expect(canDownload.showsPlaybackModes)
        #expect(canDownload.primaryAction == .download)

        let inFlight = CarPlayNowPlayingState.evaluate(
            trackId: "find:ext-1",
            isFind: true,
            queueCount: 3,
            downloads: [:],
            askingDownload: true,
            outsideAdd: .download)
        #expect(inFlight.primaryAction == .downloadPending)

        let alreadyRequested = CarPlayNowPlayingState.evaluate(
            trackId: "find:ext-1",
            isFind: true,
            queueCount: 3,
            downloads: ["find:ext-1": .requested],
            outsideAdd: .download)
        #expect(alreadyRequested.primaryAction == .downloadPending)

        let alreadyDone = CarPlayNowPlayingState.evaluate(
            trackId: "find:ext-1",
            isFind: true,
            queueCount: 3,
            downloads: ["find:ext-1": .done],
            outsideAdd: .download)
        #expect(alreadyDone.primaryAction == .downloadPending)

        let addForbidden = CarPlayNowPlayingState.evaluate(
            trackId: "find:ext-2",
            isFind: true,
            queueCount: 3,
            outsideAdd: .none)
        #expect(addForbidden.primaryAction == .none)
    }

    @Test func liveRadioDisablesHeartModesRadioAndAlbumArtist() {
        let singleStation = CarPlayNowPlayingState.evaluate(
            trackId: radioId("https://stream.example.com/live", "Jazz FM"),
            albumId: "al-1",
            artistId: "ar-1",
            queueCount: 1,
            liked: [],
            outsideAdd: .download)
        #expect(!singleStation.isUpNextEnabled)
        #expect(!singleStation.isAlbumArtistEnabled)
        #expect(!singleStation.canStartRadio)
        #expect(!singleStation.showsPlaybackModes)
        #expect(singleStation.primaryAction == .none)

        let lineup = CarPlayNowPlayingState.evaluate(
            trackId: radioId("https://stream.example.com/live", "Jazz FM"),
            queueCount: 4)
        #expect(lineup.isUpNextEnabled)
        #expect(!lineup.showsPlaybackModes)
        #expect(!lineup.canStartRadio)
    }

    @Test func openedFileDisablesHeartRadioAndAlbumArtist() {
        let file = CarPlayNowPlayingState.evaluate(
            trackId: openedFileId("file:///tmp/demo.flac", "Demo", "Artist"),
            albumId: "al-1",
            artistId: "ar-1",
            queueCount: 2,
            liked: [openedFileId("file:///tmp/demo.flac", "Demo", "Artist")],
            outsideAdd: .download)
        #expect(file.isUpNextEnabled)
        #expect(!file.isAlbumArtistEnabled)
        #expect(!file.canStartRadio)
        #expect(file.showsPlaybackModes)
        #expect(file.primaryAction == .none)
    }

    // MARK: CarPlayUpNextWindow

    @Test func upNextWindowSlicesHugeQueuesSafely() {
        #expect(CarPlayUpNextWindow.slice(total: 0, currentIndex: 0, limit: 20).isEmpty)
        #expect(CarPlayUpNextWindow.slice(total: 10, currentIndex: 0, limit: 0).isEmpty)
        #expect(CarPlayUpNextWindow.slice(total: 10, currentIndex: 0, limit: -5).isEmpty)

        #expect(CarPlayUpNextWindow.slice(total: 5, currentIndex: 2, limit: 10) == [2, 3, 4])
        #expect(CarPlayUpNextWindow.slice(total: 10_000, currentIndex: 500, limit: 50) == Array(500..<550))
        #expect(CarPlayUpNextWindow.slice(total: 100, currentIndex: 98, limit: 20) == [98, 99])
        #expect(CarPlayUpNextWindow.slice(total: 10, currentIndex: -3, limit: 4) == [0, 1, 2, 3])
        #expect(CarPlayUpNextWindow.slice(total: 10, currentIndex: 99, limit: 4) == [9])
    }

    @Test func upNextOrderedSlotsWrapsOnRepeatAllAndLiveLineup() {
        let upNext = [QueueSlot(3, "q:3"), QueueSlot(4, "q:4")]
        let played = [QueueSlot(0, "q:0"), QueueSlot(1, "q:1"), QueueSlot(2, "q:2")]

        #expect(CarPlayUpNextWindow.orderedSlots(upNext: upNext, played: played, repeatMode: .off, limit: 10) == upNext)
        #expect(CarPlayUpNextWindow.orderedSlots(upNext: upNext, played: played, repeatMode: .one, limit: 10) == upNext)
        #expect(CarPlayUpNextWindow.orderedSlots(upNext: upNext, played: played, repeatMode: .all, limit: 10) == upNext + played)
        #expect(CarPlayUpNextWindow.orderedSlots(upNext: upNext, played: played, repeatMode: .all, limit: 4) == [
            QueueSlot(3, "q:3"), QueueSlot(4, "q:4"), QueueSlot(0, "q:0"), QueueSlot(1, "q:1"),
        ])
        #expect(CarPlayUpNextWindow.orderedSlots(upNext: upNext, played: played, repeatMode: .off, isLiveLineup: true, limit: 10) == upNext + played)
        #expect(CarPlayUpNextWindow.orderedSlots(upNext: upNext, played: played, repeatMode: .all, limit: 0).isEmpty)
    }

    // MARK: Repeat & Shuffle Mapping

    @Test func repeatAndShuffleMappingsRoundTrip() {
        for mode in RepeatMode.allCases {
            let remote = CarPlayRepeatMapping.toRemote(mode)
            #expect(CarPlayRepeatMapping.fromRemote(remote) == mode)
        }
        #expect(CarPlayRepeatMapping.toRemote(.off) == .off)
        #expect(CarPlayRepeatMapping.toRemote(.one) == .one)
        #expect(CarPlayRepeatMapping.toRemote(.all) == .all)

        #expect(CarPlayShuffleMapping.toRemote(false) == .off)
        #expect(CarPlayShuffleMapping.toRemote(true) == .items)
        #expect(!CarPlayShuffleMapping.fromRemote(.off))
        #expect(CarPlayShuffleMapping.fromRemote(.items))
        #expect(CarPlayShuffleMapping.fromRemote(.collections))
    }

    // MARK: CarPlayLimits

    @Test func limitsClampItemsAndSections() {
        #expect(CarPlayLimits.clamp([1, 2, 3, 4], limit: 2) == [1, 2])
        #expect(CarPlayLimits.clamp([1, 2], limit: 5) == [1, 2])
        #expect(CarPlayLimits.clamp([1, 2], limit: 0).isEmpty)
        #expect(CarPlayLimits.clamp([1, 2], limit: -1).isEmpty)

        let sections = [[1, 2, 3], [], [4, 5, 6], [7, 8, 9], [10]]
        #expect(CarPlayLimits.clampSections(sections, maxSections: 3, maxItems: 5) == [[1, 2, 3], [4, 5]])
        #expect(CarPlayLimits.clampSections(sections, maxSections: 2, maxItems: 20) == [[1, 2, 3], [4, 5, 6]])
        #expect(CarPlayLimits.clampSections(sections, maxSections: 0, maxItems: 10).isEmpty)
        #expect(CarPlayLimits.clampSections(sections, maxSections: 5, maxItems: 0).isEmpty)
    }

    // MARK: CarPlayTemplateStack

    private final class DummyTemplate {}

    @Test func templateStackPreventsDoublePushAndEnforcesDepth() {
        #expect(CarPlayTemplateStack.action(templates: [], nowPlaying: "np") == .push)
        #expect(CarPlayTemplateStack.action(templates: ["tabs", "album"], nowPlaying: "np") == .push)
        #expect(CarPlayTemplateStack.action(templates: ["tabs", "np"], nowPlaying: "np") == .alreadyTop)
        #expect(CarPlayTemplateStack.action(templates: ["tabs", "np", "album"], nowPlaying: "np") == .popToExisting)

        let root = DummyTemplate()
        let np = DummyTemplate()
        let detail = DummyTemplate()
        #expect(CarPlayTemplateStack.action(templates: [root], nowPlaying: np) == .push)
        #expect(CarPlayTemplateStack.action(templates: [root, np], nowPlaying: np) == .alreadyTop)
        #expect(CarPlayTemplateStack.action(templates: [root, np, detail], nowPlaying: np) == .popToExisting)

        #expect(CarPlayTemplateStack.pushAction(depth: 1) == .push)
        #expect(CarPlayTemplateStack.pushAction(depth: 4) == .push)
        #expect(CarPlayTemplateStack.pushAction(depth: 5) == .popToRootThenPush)
        #expect(CarPlayTemplateStack.pushAction(depth: 6) == .popToRootThenPush)
    }

    // MARK: Provisioning & Source Guardrails

    @Test func provisioningHasCarPlayChecksEntitlement() {
        let withCarPlay = Data("""
            <?xml version="1.0" encoding="UTF-8"?>
            <plist version="1.0"><dict><key>Entitlements</key><dict>
            <key>com.apple.developer.carplay-audio</key><true/>
            </dict></dict></plist>
            """.utf8)
        let withoutCarPlay = Data("""
            <?xml version="1.0" encoding="UTF-8"?>
            <plist version="1.0"><dict><key>Entitlements</key><dict>
            <key>com.apple.developer.siri</key><true/>
            </dict></dict></plist>
            """.utf8)
        #expect(ProvisioningProfile.hasCarPlay(withCarPlay))
        #expect(!ProvisioningProfile.hasCarPlay(withoutCarPlay))
        #expect(!ProvisioningProfile.hasCarPlay)
    }

    @Test func carPlayWordsComeFromTheCatalogInEveryLanguage() throws {
        let carPlay = try SourceText.read("Octo/Playback/CarPlay.swift")
        let english = ["\"Play\"", "\"Shuffle\"", "\"Play all\"", "\"Songs\"", "\"Albums\"", "\"Downloaded\"", "\"Unknown album\"",
                       "\"No songs\"", "\"No albums yet\"", "\"No albums\"", "\"No downloaded music\"", "\"Download albums or songs",
                       "\"No songs to play\"", "\"Nothing to play\"", "\"Up Next\"", "\"Up Next is empty\"", "\"OK\"",
                       "\"Could not add song\"", "\"Cannot add song", "\"Radio needs", "\"Could not start", "\"Cannot start",
                       "\"Nothing is playing"]
        for literal in english {
            #expect(!carPlay.contains(literal), "CarPlay shows \(literal) in English whatever the language")
        }
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        let keys = ["carplay.downloaded", "carplay.empty_downloaded", "carplay.empty_downloaded_help", "carplay.no_songs_to_play",
                    "carplay.nothing_to_play", "carplay.add_failed", "carplay.add_offline", "carplay.radio_offline",
                    "carplay.up_next", "carplay.songs", "carplay.albums", "carplay.empty_albums", "carplay.empty_queue",
                    "action.play", "action.play_all", "action.shuffle", "common.unknown_album", "library.empty_songs", "common.ok"]
        for key in keys {
            #expect(carPlay.contains("OctoStrings.t(\"\(key)\""), "CarPlay uses \(key)")
            #expect(en.rawString(key) != nil, "\(key) is in the English catalog")
            #expect(ru.rawString(key) != nil, "\(key) is in the Russian catalog")
        }
        for key in ["carplay.downloaded", "carplay.empty_downloaded", "carplay.empty_downloaded_help", "carplay.nothing_to_play"] {
            #expect(ru.get(key) != en.get(key), "\(key) is said in Russian")
        }
        #expect(en.get("carplay.station_failed", ["name": "Radio Paradise"]) == "Could not start Radio Paradise")
        #expect(ru.get("carplay.station_failed", ["name": "Radio Paradise"]) == "Не удалось запустить «Radio Paradise»")
        #expect(en.get("carplay.radio_failed", ["title": "Song"]) == "Could not start radio for Song")
    }

    @Test func carPlaySourcesObeySafetyAndProvisioningGuardrails() throws {
        let sources = try LaunchSourceTests.sources()
        let carPlay = try LaunchSourceTests.code(at: "Octo/Playback/CarPlay.swift", in: sources)
        #expect(carPlay.contains("CPNowPlayingTemplate.shared.add(self)"))
        #expect(carPlay.contains("CPNowPlayingTemplate.shared.remove(self)"))
        #expect(carPlay.contains("CarPlayTemplateStack.action("))
        #expect(carPlay.contains("CarPlayTemplateStack.pushAction("))
        #expect(carPlay.contains("player.jump(toKey:"))
        #expect(carPlay.contains("player.playNow(ids:"))
        #expect(!carPlay.contains("CPSearchTemplate"))
        for call in LaunchSourceTests.calls(of: "presentTemplate(", in: carPlay) {
            #expect(!call.contains("completion: nil"), "CarPlay presentTemplate throws on nil completion: \(call)")
        }
        for call in LaunchSourceTests.calls(of: "dismissTemplate(", in: carPlay) {
            #expect(!call.contains("completion: nil"), "CarPlay dismissTemplate should pass a completion handler: \(call)")
        }

        let buttonKey = try #require(LaunchSourceTests.block("private struct NowPlayingButtonKey", in: carPlay))
        #expect(!buttonKey.contains("shuffled"))
        #expect(!buttonKey.contains("repeatMode"))

        let center = try LaunchSourceTests.code(at: "Octo/Playback/NowPlayingCenter.swift", in: sources)
        let publish = try #require(LaunchSourceTests.block("func publish()", in: center))
        #expect(publish.contains("changeRepeatModeCommand.currentRepeatType"))
        #expect(publish.contains("changeShuffleModeCommand.currentShuffleType"))

        let ios = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
        let entitlements = try String(contentsOf: ios.appendingPathComponent("Octo.entitlements"), encoding: .utf8)
        #expect(!entitlements.contains("com.apple.developer.carplay-audio"))

        #expect(carPlay.contains("CarPlayAlphabetBuckets.partition("))
        #expect(carPlay.contains("CarPlayResumeRow.evaluate("))
        #expect(carPlay.contains("CarPlayRecentBudget.plan("))
        #expect(carPlay.contains("CarPlayOfflinePlaylists.filter("))
        #expect(carPlay.contains("player.onExternalPlayStarted"))
        #expect(carPlay.contains("OctoStrings.p(\"count.albums\""))
        #expect(carPlay.contains("OctoStrings.p(\"count.artists\""))
        #expect(carPlay.contains("OctoStrings.t(\"carplay.resume_queue\")"))
        let playbackStamp = try #require(LaunchSourceTests.block("private struct PlaybackStamp", in: carPlay))
        #expect(playbackStamp.contains("var restoring: Bool"))

        let playerSrc = try LaunchSourceTests.code(at: "Octo/Player/Player.swift", in: sources)
        let playFromSearch = try #require(LaunchSourceTests.block("func playFromSearch(", in: playerSrc))
        #expect(!playFromSearch.contains("engine.clear()"), "playFromSearch must never destroy an active queue on miss")
        #expect(playFromSearch.contains("await saveQueueAndWait()"))

        let actionsSrc = try LaunchSourceTests.code(at: "Octo/System/SystemActions.swift", in: sources)
        #expect(!actionsSrc.contains("player.play(ids:"), "SystemActions must await player.playNow(ids:), not fire-and-forget player.play(ids:)")
    }

    // MARK: CarPlayAlphabetBuckets

    @Test func alphabetBucketsFlatWhenWithinLimit() {
        let empty = CarPlayAlphabetBuckets.partition([String](), sortKey: { $0 }, maxItems: 12, maxSubLevels: 1)
        #expect(empty == .flat([]))

        let one = CarPlayAlphabetBuckets.partition(["Adele"], sortKey: { $0 }, maxItems: 12, maxSubLevels: 1)
        #expect(one == .flat(["Adele"]))

        let twelve = (1...12).map { "Album \($0)" }
        let layout12 = CarPlayAlphabetBuckets.partition(twelve, sortKey: { $0 }, maxItems: 12, maxSubLevels: 1)
        #expect(layout12 == .flat(twelve))

        let twentyFour = (1...24).map { "Artist \($0)" }
        let layout24 = CarPlayAlphabetBuckets.partition(twentyFour, sortKey: { $0 }, maxItems: 50, maxSubLevels: 0)
        #expect(layout24 == .flat(twentyFour))
    }

    @Test func alphabetBucketsNormalizeArticlesDiacriticsCyrillicAndHashOrder() {
        #expect(CarPlayAlphabetBuckets.letter(for: "The Beatles") == "B")
        #expect(CarPlayAlphabetBuckets.letter(for: "A Tribe Called Quest") == "T")
        #expect(CarPlayAlphabetBuckets.letter(for: "An Honest Mistake") == "H")
        #expect(CarPlayAlphabetBuckets.letter(for: "Édith Piaf") == "E")
        #expect(CarPlayAlphabetBuckets.letter(for: "Ёлка") == "Е")
        #expect(CarPlayAlphabetBuckets.letter(for: "21 Savage") == "#")
        #expect(CarPlayAlphabetBuckets.letter(for: "!!! (Chk Chk Chk)") == "#")

        let mixed = [
            "21 Savage",
            "Ёлка",
            "Аквариум",
            "Édith Piaf",
            "The Beatles",
            "Adele",
            "Zedd",
            "Янка",
            "100 gecs",
            "Björk",
            "Coldplay",
            "Drake",
            "Eminem",
        ]
        let layout = CarPlayAlphabetBuckets.partition(mixed, sortKey: { $0 }, maxItems: 12, maxSubLevels: 1)
        guard case .buckets(let buckets) = layout else {
            Issue.record("Expected buckets for 13 items with maxItems 12")
            return
        }
        #expect(buckets.count <= 12)
        #expect(buckets.last?.title == "#")
        #expect(buckets.last?.items.count == 2)

        // Latin comes before Cyrillic, which comes before "#".
        let flattened = buckets.flatMap(\.items)
        #expect(Set(flattened) == Set(mixed))
        let zeddIdx = flattened.firstIndex(of: "Zedd")!
        let akvariumIdx = flattened.firstIndex(of: "Аквариум")!
        let yolkaIdx = flattened.firstIndex(of: "Ёлка")!
        let savageIdx = flattened.firstIndex(of: "21 Savage")!
        #expect(zeddIdx < akvariumIdx)
        #expect(akvariumIdx < yolkaIdx)
        #expect(yolkaIdx < savageIdx)
    }

    @Test func alphabetBucketsCover25To2500AlbumsUnderDrivingAndParkedLimits() {
        let letters = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
        func makeItems(count: Int) -> [String] {
            (0..<count).map { idx in
                let ch = letters[idx % letters.count]
                let sub = letters[(idx / letters.count) % letters.count]
                let third = letters[(idx / (letters.count * letters.count)) % letters.count]
                return idx % 50 == 49 ? "\(idx) Numeric Album" : "\(ch)\(sub)\(third) Album \(idx)"
            }
        }

        for size in [24, 25, 200, 2_500] {
            let items = makeItems(count: size)
            for maxItems in [12, 50] {
                let layout = CarPlayAlphabetBuckets.partition(items, sortKey: { $0 }, maxItems: maxItems, maxSubLevels: 1)
                if size <= maxItems {
                    guard case .flat(let flat) = layout else {
                        Issue.record("Expected flat for size \(size) <= \(maxItems)")
                        return
                    }
                    #expect(flat.count == size)
                    continue
                }
                guard case .buckets(let buckets) = layout else {
                    Issue.record("Expected buckets for size \(size) > \(maxItems)")
                    return
                }
                #expect(buckets.count <= maxItems)
                // Every input item is partitioned into exactly one bucket.
                let allBucketed = buckets.flatMap(\.items)
                #expect(allBucketed.count == size)
                #expect(Set(allBucketed) == Set(items))
                // Distinct deterministic ids.
                #expect(Set(buckets.map(\.id)).count == buckets.count)

                var reachable = 0
                for bucket in buckets {
                    if bucket.subBuckets.isEmpty {
                        reachable += min(bucket.items.count, maxItems)
                    } else {
                        #expect(bucket.subBuckets.count <= maxItems)
                        #expect(bucket.subBuckets.flatMap(\.items).count == bucket.items.count)
                        for sub in bucket.subBuckets {
                            // Albums depth <= 5: sub-buckets never nest another sub-bucket level.
                            #expect(sub.subBuckets.isEmpty)
                            reachable += min(sub.items.count, maxItems)
                        }
                    }
                }
                if maxItems == 50 || size <= 200 {
                    #expect(reachable == size, "Expected 100% reachability for size=\(size) maxItems=\(maxItems), got \(reachable)")
                } else {
                    #expect(reachable > maxItems * maxItems, "Driving mode should reach far beyond flat limit")
                }
            }
        }
    }

    @Test func alphabetBucketsArtistsNeverExceedDepthFiveAndSplitHotLettersAtLevelOne() {
        // 18 letters used, maxItems = 24, "S" has 30 artists: spare slots must split "S" directly at Level 1.
        var artists: [String] = []
        let usedLetters = Array("ABCDEFGHIJKLMNOPQR")
        for ch in usedLetters {
            artists.append("\(ch) Artist")
        }
        let sPrefixes = Array("abcdefghijklmnopqrstuvwxyz")
        for i in 0..<30 {
            let second = sPrefixes[i % sPrefixes.count]
            let third = sPrefixes[(i * 7) % sPrefixes.count]
            artists.append("S\(second)\(third) Artist \(i)")
        }

        let layout = CarPlayAlphabetBuckets.partition(artists, sortKey: { $0 }, maxItems: 24, maxSubLevels: 0)
        guard case .buckets(let buckets) = layout else {
            Issue.record("Expected buckets")
            return
        }
        #expect(buckets.count <= 24)
        for bucket in buckets {
            #expect(bucket.subBuckets.isEmpty, "Artists (maxSubLevels = 0) must never create Level-3 sub-buckets")
            #expect(bucket.items.count <= 24, "Hot letter S should split so every bucket fits <= 24 (got \(bucket.title): \(bucket.items.count))")
        }
        let sBuckets = buckets.filter { $0.title.hasPrefix("S") }
        #expect(sBuckets.count >= 2, "Expected hot letter S to split into prefix ranges at Level 1")
        #expect(Set(buckets.flatMap(\.items)) == Set(artists))

        // Stress test: 2,500 artists parked (maxItems = 50) and 200 "S" artists driving (maxItems = 12).
        let letters = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
        let parkedArtists = (0..<2_500).map { i in
            "\(letters[i % 26])\(letters[(i / 26) % 26])\(letters[(i / 676) % 26]) Band \(i)"
        }
        let parkedLayout = CarPlayAlphabetBuckets.partition(parkedArtists, sortKey: { $0 }, maxItems: 50, maxSubLevels: 0)
        guard case .buckets(let parkedBuckets) = parkedLayout else {
            Issue.record("Expected buckets for 2,500 parked artists")
            return
        }
        #expect(parkedBuckets.count <= 50)
        #expect(parkedBuckets.allSatisfy { $0.subBuckets.isEmpty })
        #expect(Set(parkedBuckets.flatMap(\.items)).count == 2_500)

        let drivingHotS = (0..<200).map { i in "SameName \(i)" }
        let drivingLayout = CarPlayAlphabetBuckets.partition(drivingHotS, sortKey: { $0 }, maxItems: 12, maxSubLevels: 0)
        guard case .buckets(let drivingBuckets) = drivingLayout else {
            Issue.record("Expected buckets for 200 S artists driving")
            return
        }
        #expect(drivingBuckets.count <= 12)
        #expect(drivingBuckets.allSatisfy { $0.subBuckets.isEmpty })
        #expect(drivingBuckets.flatMap(\.items).count == 200)
    }

    // MARK: CarPlayResumeRow & CarPlayResumeKey

    @Test func resumeRowEvaluatesPausedPlayingRestoringOfflineAndRadioStates() {
        // Hidden while playing, restoring, or empty queue.
        #expect(CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: "t-1", trackTitle: "Track", artist: "Artist",
            index: 0, count: 5, isPlaying: true, restoring: false, online: true, isPlayableOffline: true
        ) == nil)
        #expect(CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: "t-1", trackTitle: "Track", artist: "Artist",
            index: 0, count: 5, isPlaying: false, restoring: true, online: true, isPlayableOffline: true
        ) == nil)
        #expect(CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: "t-1", trackTitle: "Track", artist: "Artist",
            index: 0, count: 0, isPlaying: false, restoring: false, online: true, isPlayableOffline: true
        ) == nil)

        // Hidden offline when current track is not locally playable.
        #expect(CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: "t-1", trackTitle: "Track", artist: "Artist",
            index: 2, count: 10, isPlaying: false, restoring: false, online: false, isPlayableOffline: false
        ) == nil)

        // Shown offline when current track is downloaded / on phone.
        let offlineOk = CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: "t-1", trackTitle: "Midnight", artist: "Coldplay",
            index: 2, count: 10, isPlaying: false, restoring: false, online: false, isPlayableOffline: true
        )
        #expect(offlineOk?.title == "Resume queue")
        #expect(offlineOk?.detail == "Midnight \u{00B7} Coldplay (3/10)")

        // Omits empty artist cleanly.
        let noArtist = CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: "t-2", trackTitle: "Intro", artist: "  ",
            index: 0, count: 1, isPlaying: false, restoring: false, online: true, isPlayableOffline: false
        )
        #expect(noArtist?.detail == "Intro (1/1)")

        // Live radio shows station name and hides offline.
        let rId = radioId("https://stream.example.com/live", "Jazz FM")
        let onlineRadio = CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: rId, trackTitle: "Song", artist: "Artist",
            stationName: "Jazz FM", index: 0, count: 1, isPlaying: false, restoring: false, online: true, isPlayableOffline: false
        )
        #expect(onlineRadio?.detail == "Jazz FM")
        #expect(CarPlayResumeRow.evaluate(
            titleLabel: "Resume queue", trackId: rId, trackTitle: "Song", artist: "Artist",
            stationName: "Jazz FM", index: 0, count: 1, isPlaying: false, restoring: false, online: false, isPlayableOffline: false
        ) == nil)

        // CarPlayResumeKey equality detects play/pause & index changes.
        let k1 = CarPlayResumeKey(hasQueue: true, isPlaying: false, trackId: "t-1", index: 2, count: 10)
        let k2 = CarPlayResumeKey(hasQueue: true, isPlaying: true, trackId: "t-1", index: 2, count: 10)
        #expect(k1 != k2)
    }

    // MARK: Round 2 Hardening (No Cross-Script Buckets, Prefix Boundaries, 1000 Artists, Recent Budget, Offline Playlists)

    @Test func alphabetBucketsNeverMergeAcrossLatinAndCyrillicScripts() {
        let latinLetters = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
        let cyrillicLetters = Array("АБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ").prefix(30)
        var items: [String] = []
        for ch in latinLetters {
            items.append("\(ch)alpha")
            items.append("\(ch)omega")
        }
        for ch in cyrillicLetters {
            items.append("\(ch)альфа")
            items.append("\(ch)омега")
        }
        items.append("404 Band")

        for maxItems in [12, 50] {
            let layout = CarPlayAlphabetBuckets.partition(items, sortKey: { $0 }, maxItems: maxItems, maxSubLevels: 1)
            guard case .buckets(let buckets) = layout else {
                Issue.record("Expected buckets for 113 mixed-script items")
                return
            }
            #expect(buckets.count <= maxItems)
            #expect(buckets.last?.title == "#")
            for bucket in buckets {
                let letters = Set(bucket.items.map { CarPlayAlphabetBuckets.letter(for: $0) })
                let hasLatin = letters.contains { letter in
                    guard let scalar = letter.unicodeScalars.first else { return false }
                    return scalar.value >= 0x41 && scalar.value <= 0x5A
                }
                let hasCyrillic = letters.contains { letter in
                    guard let scalar = letter.unicodeScalars.first else { return false }
                    return scalar.value >= 0x0400 && scalar.value <= 0x04FF
                }
                let hasHash = letters.contains("#")
                let scriptsPresent = (hasLatin ? 1 : 0) + (hasCyrillic ? 1 : 0) + (hasHash ? 1 : 0)
                #expect(scriptsPresent == 1, "Bucket \(bucket.title) mixed scripts: \(letters)")
            }
            #expect(Set(buckets.flatMap(\.items)) == Set(items))
        }
    }

    @Test func alphabetBucketsKeepAlphabeticalLabelsWhenLiveAtRunExists() {
        var albums: [String] = [
            "Labyrinth", "Lady Stardust", "Lagos", "Lament", "Landmark",
            "Landscape", "Laser", "Last Dance", "Late Night", "Latitude",
            "Lavender", "Legacy", "Legend", "Lemonade", "Liftoff",
            "Lightyear", "Limbo", "Limitless",
        ]
        for i in 1...10 {
            albums.append("Live at Venue \(i)")
        }
        albums += [
            "Loading", "Locket", "Locomotion", "Logic", "Lonely",
            "Longing", "Loop", "Lotus", "Lounge", "Love Story",
            "Lullaby", "Luminous", "Lunar", "Lyric",
        ]

        let layout = CarPlayAlphabetBuckets.partition(albums, sortKey: { $0 }, maxItems: 12, maxSubLevels: 1)
        guard case .buckets(let buckets) = layout, let lBucket = buckets.first else {
            Issue.record("Expected L bucket")
            return
        }
        #expect(!lBucket.subBuckets.isEmpty)
        #expect(lBucket.subBuckets.count <= 12)
        // None of the slices should collapse to bare numbered "L (1-...)" fallback!
        for sub in lBucket.subBuckets {
            #expect(!sub.title.hasPrefix("L ("), "Slice collapsed to bare numbered label: \(sub.title)")
        }
        #expect(Set(lBucket.subBuckets.flatMap(\.items)) == Set(albums))
    }

    @Test func alphabetBucketsDriving1000ArtistsReachTaylorSwiftAndZAndFormatClampedCountsHonestly() {
        let letters = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
        var artists: [String] = []
        for i in 0..<998 {
            let a = letters[i % 26]
            let b = letters[(i / 26) % 26]
            let c = letters[(i / 676) % 26]
            artists.append("\(a)\(b)\(c) Artist \(i)")
        }
        artists.append("Taylor Swift")
        artists.append("Zedd")

        // Driving mode uses maxSubLevels = 1 when maxItems <= 16.
        let layout = CarPlayAlphabetBuckets.partition(artists, sortKey: { $0 }, maxItems: 12, maxSubLevels: 1)
        guard case .buckets(let buckets) = layout else {
            Issue.record("Expected buckets for 1,000 artists")
            return
        }
        #expect(buckets.count <= 12)

        var visibleSet = Set<String>()
        for bucket in buckets {
            if bucket.subBuckets.isEmpty {
                for item in CarPlayLimits.clamp(bucket.items, limit: 12) { visibleSet.insert(item) }
            } else {
                #expect(bucket.subBuckets.count <= 12)
                for sub in bucket.subBuckets {
                    #expect(sub.subBuckets.isEmpty)
                    for item in CarPlayLimits.clamp(sub.items, limit: 12) { visibleSet.insert(item) }
                }
            }
        }
        #expect(visibleSet.contains("Taylor Swift"), "Taylor Swift must be reachable while driving in a 1,000-artist library")
        #expect(visibleSet.contains("Zedd"), "Zedd must be reachable while driving in a 1,000-artist library")
        #expect(visibleSet.count == 1_000)

        // Verify localized clamped count string formats cleanly in EN and RU.
        let en = OctoStrings.shared.forLocale(.en)
        let enText = en.get("carplay.clamped_count", ["shown": "12", "total": en.plural("count.artists", count: 83)])
        #expect(enText == "12 of 83 artists")
        let ru = OctoStrings.shared.forLocale(.ru)
        let ruText = ru.get("carplay.clamped_count", ["shown": "12", "total": ru.plural("count.artists", count: 83)])
        #expect(ruText == "12 из 83 исполнителя")
    }

    @Test func recentBudgetProtectsRecentlyPlayedSongsWhileDrivingAndParked() {
        // Driving: maxItems = 12, maxSections = 4, paused queue + likes + 4 quick (6 total), 2 shelves, 10 stations, 10 recent songs.
        let driving = CarPlayRecentBudget.plan(
            hasCopyStatus: false,
            quickPlayCount: 6,
            shelfCount: 2,
            stationCount: 10,
            recentSongCount: 10,
            mostPlayedCount: 10,
            maxItems: 12,
            maxSections: 4
        )
        #expect(driving.totalItems <= 12)
        #expect(driving.totalSections <= 4)
        #expect(driving.collapseStationsIntoSingleRow)
        #expect(driving.inlineStationLimit == 0)
        #expect(driving.recentSongLimit >= 3, "Recently played songs must never starve while driving (got \(driving.recentSongLimit))")
        #expect(driving.quickPlayLimit == 6)
        #expect(driving.shelfLimit == 2)

        // Parked: maxItems = 50, maxSections = 5.
        let parked = CarPlayRecentBudget.plan(
            hasCopyStatus: false,
            quickPlayCount: 6,
            shelfCount: 2,
            stationCount: 10,
            recentSongCount: 10,
            mostPlayedCount: 10,
            maxItems: 50,
            maxSections: 5
        )
        #expect(parked.totalItems <= 50)
        #expect(parked.totalSections <= 5)
        #expect(!parked.collapseStationsIntoSingleRow)
        #expect(parked.inlineStationLimit == 6)
        #expect(parked.recentSongLimit == 10)
        #expect(parked.quickPlayLimit == 6)
        #expect(parked.shelfLimit == 2)
    }

    @Test func offlinePlaylistsFilterDropsEmptyAndReportsExactPlayableCounts() {
        let p1 = PlaylistSummary(id: "p1", name: "Roadtrip", songCount: 25, durationMs: 0, covers: [])
        let p2 = PlaylistSummary(id: "p2", name: "Cloud Only", songCount: 18, durationMs: 0, covers: [])
        let p3 = PlaylistSummary(id: "p3", name: "Workout", songCount: 10, durationMs: 0, covers: [])
        let members: [PlaylistMember] = [
            PlaylistMember(playlistId: "p1", trackId: "t1"),
            PlaylistMember(playlistId: "p1", trackId: "t2"),
            PlaylistMember(playlistId: "p1", trackId: "t3"),
            PlaylistMember(playlistId: "p2", trackId: "t99"),
            PlaylistMember(playlistId: "p3", trackId: "t2"),
        ]
        let filtered = CarPlayOfflinePlaylists.filter(
            playlists: [p1, p2, p3],
            members: members,
            localTrackIds: ["t1", "t2"]
        )
        #expect(filtered.count == 2)
        #expect(filtered[0].playlist.id == "p1")
        #expect(filtered[0].playableCount == 2)
        #expect(filtered[1].playlist.id == "p3")
        #expect(filtered[1].playableCount == 1)
    }
}
