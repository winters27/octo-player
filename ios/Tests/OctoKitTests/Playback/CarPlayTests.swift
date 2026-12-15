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
    }
}
