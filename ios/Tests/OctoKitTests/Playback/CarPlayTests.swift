import Foundation
import Testing
@testable import OctoKit
@testable import OctoSystem

@Suite struct CarPlayTests {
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
        #expect(carPlay.contains("player.onExternalPlayStarted"))
        #expect(carPlay.contains("OctoStrings.p(\"count.albums\""))
        #expect(carPlay.contains("OctoStrings.p(\"count.artists\""))
        #expect(carPlay.contains("OctoStrings.t(\"carplay.resume_queue\")"))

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
}
