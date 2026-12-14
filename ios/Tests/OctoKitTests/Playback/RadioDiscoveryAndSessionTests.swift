import Foundation
import Testing
@testable import OctoKit

@MainActor
private final class BlendLog {
    var entries: [String] = []
}

@MainActor
private final class DeferredRetuneState {
    var generation: UInt64 = 1
    var retuning = true
    var pendingBlend = true
    var active: ActiveRadioSession?
}

@Suite struct RadioDiscoveryAndSessionTests {
    private func queueItem(_ id: String, source: QueueSource = .played("Seed radio"), isFind: Bool = false) -> QueueItem {
        QueueItem(trackId: id, uri: "octo-stream://song/\(id)", title: id, source: source, isFind: isFind)
    }

    private func radioSong(_ id: String, artist: String, genre: String = "Rock") -> RadioSong {
        RadioSong(id: id, title: id, artists: [artist], album: "al-\(id)", genres: [genre], year: 2000, durationMs: 200_000)
    }

    private func libraryTrack(_ id: String, title: String? = nil, artist: String = "Artist") -> LibraryTrack {
        LibraryTrack(
            id: id,
            sourceId: id.hasPrefix(findPrefix) ? "find" : "server:1",
            nativeId: id,
            title: title ?? id,
            searchKey: id,
            sortKey: id,
            artist: artist,
            artistId: "ar-\(id)",
            album: "al-\(id)",
            albumId: "al-\(id)",
            year: 2000,
            durationMs: 200_000,
            addedAt: 0,
            genre: "Rock")
    }

    @Test func legacyMappingAndDefaultUpgrade() {
        #expect(defaultRadioDiscoveryPercent == 50)
        #expect(resolveRadioDiscoveryPercent(rawPercent: nil, rawLegacy: nil) == 50)
        #expect(resolveRadioDiscoveryPercent(rawPercent: nil, rawLegacy: RadioDiscovery.balanced.storedName) == 50)
        #expect(resolveRadioDiscoveryPercent(rawPercent: nil, rawLegacy: RadioDiscovery.libraryOnly.storedName) == 0)
        #expect(resolveRadioDiscoveryPercent(rawPercent: nil, rawLegacy: RadioDiscovery.aLittle.storedName) == 15)
        #expect(resolveRadioDiscoveryPercent(rawPercent: nil, rawLegacy: RadioDiscovery.lots.storedName) == 60)
        #expect(resolveRadioDiscoveryPercent(rawPercent: nil, rawLegacy: RadioDiscovery.mostlyNew.storedName) == 85)
    }

    @Test func rawPresenceAndDowngradeReconciliation() {
        #expect(!needsDiscoveryReconcile(rawPercent: 80, rawLegacy: nil))
        #expect(resolveRadioDiscoveryPercent(rawPercent: 80, rawLegacy: nil) == 80)
        #expect(resolveRadioDiscoveryPercent(rawPercent: 0, rawLegacy: nil) == 0)

        #expect(!needsDiscoveryReconcile(rawPercent: 75, rawLegacy: RadioDiscovery.mostlyNew.storedName))
        #expect(resolveRadioDiscoveryPercent(rawPercent: 75, rawLegacy: RadioDiscovery.mostlyNew.storedName) == 75)
        #expect(!needsDiscoveryReconcile(rawPercent: 37, rawLegacy: RadioDiscovery.balanced.storedName))
        #expect(resolveRadioDiscoveryPercent(rawPercent: 37, rawLegacy: RadioDiscovery.balanced.storedName) == 37)

        #expect(needsDiscoveryReconcile(rawPercent: 80, rawLegacy: RadioDiscovery.aLittle.storedName))
        #expect(resolveRadioDiscoveryPercent(rawPercent: 80, rawLegacy: RadioDiscovery.aLittle.storedName) == 15)

        #expect(resolveRadioDiscoveryPercent(rawPercent: 140, rawLegacy: nil) == 100)
        #expect(resolveRadioDiscoveryPercent(rawPercent: -10, rawLegacy: nil) == 0)
    }

    @Test func backupRawPresenceDecodePreservesPercentOnlyAndReconcilesMismatch() {
        guard case .read(let pctOnly) = BackupFile.decode(
            #"{"kind": "octo-settings", "version": 1, "player": {"radioDiscoveryPercent": 80}}"#
        ) else { Issue.record("percent-only backup not read"); return }
        #expect(pctOnly.player?.prefs.radioDiscoveryPercent == 80)
        #expect(pctOnly.player?.prefs.radioDiscovery == .mostlyNew)

        guard case .read(let legacyBal) = BackupFile.decode(
            #"{"kind": "octo-settings", "version": 1, "player": {"radioDiscovery": "Balanced"}}"#
        ), case .read(let legacyLittle) = BackupFile.decode(
            #"{"kind": "octo-settings", "version": 1, "player": {"radioDiscovery": "ALittle"}}"#
        ) else { Issue.record("legacy backup not read"); return }
        #expect(legacyBal.player?.prefs.radioDiscoveryPercent == 50)
        #expect(legacyLittle.player?.prefs.radioDiscoveryPercent == 15)

        guard case .read(let mismatch) = BackupFile.decode(
            #"{"kind": "octo-settings", "version": 1, "player": {"radioDiscoveryPercent": 80, "radioDiscovery": "LibraryOnly"}}"#
        ) else { Issue.record("mismatch backup not read"); return }
        #expect(mismatch.player?.prefs.radioDiscoveryPercent == 0)
        #expect(mismatch.player?.prefs.radioDiscovery == .libraryOnly)
    }

    @Test func quickStartAndSummariesAndRatioCopyContainNoEmDashes() {
        #expect(discoveryQuickStartPercent(globalDefaultPercent: 0) == 75)
        #expect(discoveryQuickStartPercent(globalDefaultPercent: 50) == 75)
        #expect(discoveryQuickStartPercent(globalDefaultPercent: 70) == 75)
        #expect(discoveryQuickStartPercent(globalDefaultPercent: 75) == 100)
        #expect(discoveryQuickStartPercent(globalDefaultPercent: 100) == 100)

        #expect(radioDiscoverySummary(0, libraryOnly: false) == "Song radio from your library")
        #expect(radioDiscoverySummary(50, libraryOnly: false) == "Song radio balanced (50%)")
        #expect(radioDiscoverySummary(75, libraryOnly: false) == "Song radio discovery (75%)")
        #expect(radioDiscoverySummary(100, libraryOnly: false) == "Song radio all new (100%)")
        #expect(radioDiscoverySummary(65, libraryOnly: false) == "Song radio 65% new")
        #expect(radioDiscoverySummary(100, libraryOnly: true) == "Song radio from your library")

        for pct in stride(from: 0, through: 100, by: 5) {
            let userText = discoveryRatioCopy(pct)
            let adminText = discoveryRatioCopy(pct, adminCopy: true)
            #expect(!userText.isEmpty && !userText.contains("\u{2014}") && !userText.contains("\u{2013}"))
            #expect(!adminText.isEmpty && !adminText.contains("\u{2014}") && !adminText.contains("\u{2013}"))
        }
        #expect(discoveryRatioCopy(0) == "Only songs already in your library")
        #expect(discoveryRatioCopy(50) == "About 1 of every 2 songs will be new to you")
        #expect(discoveryRatioCopy(75) == "About 3 of every 4 songs will be new to you")
        #expect(discoveryRatioCopy(100) == "Only songs you do not own yet")
    }

    @Test func subsonicRadioQueryParamsSendOctoDiscoveryAndOutsideOnlyAt100() {
        let plain = SubsonicClient.radioQueryParams(songId: "s1", count: 50)
        #expect(plain.contains { $0.0 == "octoMix" && $0.1 == "client" })
        #expect(!plain.contains { $0.0 == "octoDiscovery" })
        #expect(!plain.contains { $0.0 == "octoOutsideOnly" })

        let mid = SubsonicClient.radioQueryParams(songId: "s1", count: 100, discoveryPercent: 75)
        #expect(mid.contains { $0.0 == "octoDiscovery" && $0.1 == "75" })
        #expect(!mid.contains { $0.0 == "octoOutsideOnly" })

        let allNew = SubsonicClient.radioQueryParams(songId: "s1", count: 100, discoveryPercent: 100)
        #expect(allNew.contains { $0.0 == "octoDiscovery" && $0.1 == "100" })
        #expect(allNew.contains { $0.0 == "octoOutsideOnly" && $0.1 == "true" })

        let clamped = SubsonicClient.radioQueryParams(songId: "s1", count: 50, discoveryPercent: -5)
        #expect(clamped.contains { $0.0 == "octoDiscovery" && $0.1 == "0" })
    }

    /// `PlayQueue.replaceUpcomingMatching` preserves played history, current song, leading
    /// Play-Next tracks, and trailing Add-to-Queue tracks in both sequential and shuffled modes,
    /// while producing a valid permutation of `order`.
    @Test func playQueueReplaceUpcomingMatchingPreservesPinnedAndShuffleOrder() {
        let radioSource: QueueSource = .played("Seed radio")
        let userSource: QueueSource = .played(nil)

        var seq = PlayQueue()
        seq.setItems([
            queueItem("played", source: userSource),
            queueItem("seed", source: radioSource),
            queueItem("pin-next", source: userSource),
            queueItem("r1", source: radioSource),
            queueItem("r2", source: radioSource),
            queueItem("pin-tail", source: userSource),
        ], startIndex: 1)
        seq.replaceUpcomingMatching({ $0.source == radioSource }, replacement: [
            queueItem("new1", source: radioSource, isFind: true),
            queueItem("new2", source: radioSource, isFind: true),
            queueItem("new3", source: radioSource, isFind: true),
        ])
        #expect(seq.current == 1)
        #expect(seq.currentItem?.trackId == "seed")
        #expect(seq.trackIds == ["played", "seed", "pin-next", "new1", "new2", "new3", "pin-tail"])
        #expect(seq.order.sorted() == Array(0..<seq.count))

        var shuf = PlayQueue()
        shuf.setItems([
            queueItem("played", source: userSource),
            queueItem("seed", source: radioSource),
            queueItem("pin-next", source: userSource),
            queueItem("r1", source: radioSource),
            queueItem("r2", source: radioSource),
            queueItem("pin-tail", source: userSource),
        ], startIndex: 1)
        shuf.shuffle = true
        shuf.setPlayOrder([0, 1, 2, 3, 4, 5])
        shuf.replaceUpcomingMatching({ $0.source == radioSource }, replacement: [
            queueItem("n1", source: radioSource, isFind: true),
        ])
        #expect(shuf.currentItem?.trackId == "seed")
        #expect(shuf.upNext().map { shuf.items[$0.index].trackId } == ["seed", "pin-next", "n1", "pin-tail"])
        #expect(shuf.played().map { shuf.items[$0.index].trackId } == ["played"])
        #expect(shuf.order.sorted() == Array(0..<shuf.count))

        var emptyUpcoming = PlayQueue()
        emptyUpcoming.setItems([queueItem("seed", source: radioSource)], startIndex: 0)
        emptyUpcoming.replaceUpcomingMatching({ $0.source == radioSource }, replacement: [
            queueItem("lib1", source: radioSource),
            queueItem("lib2", source: radioSource),
        ])
        #expect(emptyUpcoming.trackIds == ["seed", "lib1", "lib2"])
        #expect(emptyUpcoming.order.sorted() == Array(0..<emptyUpcoming.count))
    }

    /// `BlendDeferral` runs immediately when idle, defers while an active blend is handed over,
    /// drains in FIFO order once `finishFade` clears the blend, and discards pending writes on
    /// engine release.
    @Test @MainActor func blendDeferralRunsIdleDefersDuringBlendAndDropsOnClear() {
        let deferral = BlendDeferral()
        let log = BlendLog()

        deferral.runOrDefer(isBlending: false) { log.entries.append("immediate") }
        #expect(log.entries == ["immediate"])
        #expect(deferral.isEmpty)

        deferral.runOrDefer(isBlending: true) { log.entries.append("first-deferred") }
        deferral.runOrDefer(isBlending: true) { log.entries.append("second-deferred") }
        #expect(log.entries == ["immediate"])
        #expect(deferral.count == 2)

        deferral.drainIfIdle(isBlending: true)
        #expect(log.entries == ["immediate"])
        #expect(deferral.count == 2)

        deferral.drainIfIdle(isBlending: false)
        #expect(log.entries == ["immediate", "first-deferred", "second-deferred"])
        #expect(deferral.isEmpty)

        deferral.runOrDefer(isBlending: true) { log.entries.append("never") }
        deferral.clear()
        deferral.drainIfIdle(isBlending: false)
        #expect(log.entries == ["immediate", "first-deferred", "second-deferred"])
    }

    @Test func precedenceConflictBannerAndFallbackFiltering() {
        #expect(effectiveDiscoveryPercent(globalDefaultPercent: 50, sessionOverridePercent: 75, libraryOnly: false) == 75)
        #expect(effectiveDiscoveryPercent(globalDefaultPercent: 50, sessionOverridePercent: 75, libraryOnly: true) == 0)
        #expect(effectiveDiscoveryPercent(globalDefaultPercent: 60, sessionOverridePercent: nil, libraryOnly: false) == 60)

        let session = ActiveRadioSession(id: 1, kind: .explicitRadio, sourceName: "Seed radio", seedTrackIds: ["s1"], overridePercent: 75)
        let conflict = settingsDiscoveryConflict(globalDefaultPercent: 50, activeSession: session, libraryOnly: false)
        #expect(conflict?.sessionPercent == 75)
        #expect(conflict?.defaultPercent == 50)
        #expect(settingsDiscoveryConflict(globalDefaultPercent: 75, activeSession: session, libraryOnly: false) == nil)
        #expect(settingsDiscoveryConflict(globalDefaultPercent: 50, activeSession: session, libraryOnly: true) == nil)

        #expect(radioShortfallNotice(effectivePercent: 100, pickedCount: 0, requestedCount: 50) == allNewEmptyNotice)
        #expect(radioShortfallNotice(effectivePercent: 100, pickedCount: 6, requestedCount: 50) == allNewShortfallNotice)
        #expect(radioShortfallNotice(effectivePercent: 100, pickedCount: 50, requestedCount: 50) == nil)
        #expect(radioShortfallNotice(effectivePercent: 0, pickedCount: 0, requestedCount: 50) == libraryOnlyEmptyNotice)

        let owned = Song(id: "own1", title: "Own", isExternal: false)
        let ext = Song(id: "ext1", title: "Ext", isExternal: true)
        #expect(filterFallbackRadioSongs([owned, ext], seedId: "seed", effectivePercent: 100, libraryOnly: false).map(\.id) == ["ext1"])
        #expect(filterFallbackRadioSongs([owned, ext], seedId: "seed", effectivePercent: 0, libraryOnly: false).map(\.id) == ["own1"])
        #expect(filterFallbackRadioSongs([owned, ext], seedId: "seed", effectivePercent: 100, libraryOnly: true).map(\.id) == ["own1"])
    }

    @Test func legacyMirrorRoundTripsEveryPresetAndMatchesBoundaries() {
        for preset in RadioDiscovery.allCases {
            #expect(legacyRadioDiscoveryMirror(legacyRadioDiscoveryPercent(preset.rawValue)) == preset, "\(preset)")
        }
        #expect(legacyRadioDiscoveryMirror(0) == .libraryOnly)
        #expect(legacyRadioDiscoveryMirror(1) == .aLittle)
        #expect(legacyRadioDiscoveryMirror(25) == .aLittle)
        #expect(legacyRadioDiscoveryMirror(26) == .balanced)
        #expect(legacyRadioDiscoveryMirror(50) == .balanced)
        #expect(legacyRadioDiscoveryMirror(54) == .balanced)
        #expect(legacyRadioDiscoveryMirror(55) == .lots)
        #expect(legacyRadioDiscoveryMirror(74) == .lots)
        #expect(legacyRadioDiscoveryMirror(75) == .mostlyNew)
        #expect(legacyRadioDiscoveryMirror(100) == .mostlyNew)
        #expect(!needsDiscoveryReconcile(rawPercent: 50, rawLegacy: RadioDiscovery.balanced.storedName))
    }

    @Test func dualBucketCacheAllowsLosslessRetuneZeroTo100AndBack() {
        let seed = radioSong("seed", artist: "A")
        let lib = (1...20).map { radioSong("lib\($0)", artist: "L\($0)") }
        let ext = (1...20).map { radioSong("new\($0)", artist: "E\($0)", genre: "") }
        let cache = DualBucketCache(libraryPool: [seed] + lib, outsidePool: ext, fetchedOutsideAtPercent: 100)

        var r0 = OctoRandom(seed: 1)
        let at0 = radioMix(RadioInput(seeds: [seed], library: cache.libraryPool, suggested: cache.outsidePool, now: 1_800_000_000_000,
                                      tuning: RadioTuning(discoveryPercent: 0)), count: 10, random: &r0)
        #expect(at0.allSatisfy { $0.id.hasPrefix("lib") })

        var r100 = OctoRandom(seed: 1)
        let at100 = radioMix(RadioInput(seeds: [seed], library: cache.libraryPool, suggested: cache.outsidePool, now: 1_800_000_000_000,
                                        tuning: RadioTuning(discoveryPercent: 100)), count: 10, random: &r100)
        #expect(at100.count == 10 && at100.allSatisfy { $0.id.hasPrefix("new") })
    }

    @Test func dualBucketCacheUpwardRetunesFetchOutsideAndEqualityTracksWatermarks() {
        let empty = DualBucketCache()
        #expect(!empty.needsOutsideFetch(for: 0))
        #expect(empty.needsOutsideFetch(for: 50))
        #expect(!empty.needsOutsideFetch(for: 50, libraryOnly: true))
        #expect(empty.needsLibrarySuggestionsFetch(for: 50))
        #expect(!empty.needsLibrarySuggestionsFetch(for: 100))

        let at50 = DualBucketCache(librarySuggestionsFetched: true, fetchedOutsideAtPercent: 50)
        #expect(!at50.needsOutsideFetch(for: 0))
        #expect(!at50.needsOutsideFetch(for: 25))
        #expect(!at50.needsOutsideFetch(for: 50))
        #expect(at50.needsOutsideFetch(for: 75))
        #expect(at50.needsOutsideFetch(for: 95))
        #expect(at50.needsOutsideFetch(for: 100))
        #expect(!at50.needsLibrarySuggestionsFetch(for: 50))

        let at95 = DualBucketCache(librarySuggestionsFetched: true, fetchedOutsideAtPercent: 95)
        #expect(!at95.needsOutsideFetch(for: 60))
        #expect(!at95.needsOutsideFetch(for: 95))
        #expect(at95.needsOutsideFetch(for: 100))
        #expect(at50 != at95)

        let fromPure = DualBucketCache(librarySuggestionsFetched: false, fetchedOutsideAtPercent: 100)
        #expect(!fromPure.needsOutsideFetch(for: 100))
        #expect(fromPure.needsLibrarySuggestionsFetch(for: 50))
    }

    @Test func activeRadioSessionNeedsRetuneShortCircuitsMatchingAppliedPercent() {
        let at75 = ActiveRadioSession(
            id: 1,
            kind: .explicitRadio,
            sourceName: "Seed radio",
            seedTrackIds: ["s1"],
            overridePercent: 75,
            appliedPercent: 75)
        #expect(!at75.needsRetune(to: 75, isRetuning: false))
        #expect(at75.needsRetune(to: 75, isRetuning: true))
        #expect(at75.needsRetune(to: 50, isRetuning: false))
        #expect(at75.needsRetune(to: 0, isRetuning: false))

        let libraryOnlyApplied = ActiveRadioSession(
            id: 2,
            kind: .explicitRadio,
            sourceName: "Seed radio",
            seedTrackIds: ["s1"],
            overridePercent: 75,
            appliedPercent: 0)
        #expect(libraryOnlyApplied.needsRetune(to: 75, isRetuning: false))
        #expect(!libraryOnlyApplied.needsRetune(to: 0, isRetuning: false))
    }

    @Test func aChangeThatCannotFetchItsSongsKeepsTheQueueAndTheShareItHad() {
        #expect(retuneKeepsQueue(outsideFailed: true, libraryFailed: false, picked: 0, libraryOnly: false))
        #expect(retuneKeepsQueue(outsideFailed: true, libraryFailed: true, picked: 40, libraryOnly: false))
        #expect(retuneKeepsQueue(outsideFailed: false, libraryFailed: true, picked: 0, libraryOnly: false))
        #expect(!retuneKeepsQueue(outsideFailed: false, libraryFailed: true, picked: 40, libraryOnly: false))
        #expect(!retuneKeepsQueue(outsideFailed: false, libraryFailed: false, picked: 0, libraryOnly: false))
        #expect(!retuneKeepsQueue(outsideFailed: false, libraryFailed: true, picked: 0, libraryOnly: true))

        #expect(overrideAfterFailedRetune(previousOverride: nil, globalDefaultPercent: 50, appliedPercent: 50) == nil)
        #expect(overrideAfterFailedRetune(previousOverride: 80, globalDefaultPercent: 50, appliedPercent: 80) == 80)
        #expect(overrideAfterFailedRetune(previousOverride: nil, globalDefaultPercent: 75, appliedPercent: 50) == 50)

        var session = ActiveRadioSession(
            id: 1, kind: .explicitRadio, sourceName: "Seed radio", seedTrackIds: ["s1"],
            overridePercent: 100, appliedPercent: 50, notice: allNewShortfallNotice)
        session.keepAfterFailedRetune(
            previousOverride: nil, globalDefaultPercent: 50, cache: DualBucketCache(librarySuggestionsFetched: true))
        #expect(session.overridePercent == nil)
        #expect(session.shownNotice == "Couldn't update this radio, so it stays at 50%")
        #expect(session.notice == allNewShortfallNotice)
        #expect(session.cache.librarySuggestionsFetched)
        #expect(session.needsRetune(to: 100, isRetuning: false))
    }

    @Test func serverOwnedUnsyncedTracksNeverLeakIntoOutsidePoolOrAllNew() {
        let raw = [
            Song(id: "seed", title: "Seed", isExternal: false),
            Song(id: "synced-own", title: "Synced Owned", isExternal: false),
            Song(id: "unsynced-own", title: "Unsynced Owned", isExternal: false),
            Song(id: "ext-new", title: "True External", isExternal: true),
            Song(id: "ext-adopted", title: "Adopted External", isExternal: true),
            Song(id: "dup-id", title: "Dup External Hit", isExternal: true),
            Song(id: "dup-id-owned", title: "Dup Owned Hit", isExternal: false),
        ]
        let resolved: [LibraryTrack?] = [
            libraryTrack("server:1:seed"),
            libraryTrack("server:1:synced-own"),
            libraryTrack("find:unsynced-own"),
            libraryTrack("find:ext-new"),
            libraryTrack("server:1:ext-adopted"),
            libraryTrack("find:dup-shared"),
            libraryTrack("find:dup-shared"),
        ]
        let candidates = resolveRadioCandidates(seedId: "server:1:seed", rawSongs: raw, resolvedInPlace: resolved)
        #expect(candidates.map(\.track.id) == [
            "server:1:synced-own",
            "find:unsynced-own",
            "find:ext-new",
            "server:1:ext-adopted",
            "find:dup-shared",
        ])
        #expect(candidates.first { $0.track.id == "find:unsynced-own" }?.isExternal == false)
        #expect(candidates.first { $0.track.id == "find:dup-shared" }?.isExternal == false)
        #expect(candidates.first { $0.track.id == "find:ext-new" }?.isExternal == true)

        let libraryIds: Set<String> = ["server:1:seed", "server:1:synced-own", "server:1:ext-adopted"]
        let partitioned = partitionRadioCandidates(candidates, libraryIds: libraryIds, libraryOnly: false)
        #expect(partitioned.suggestedLibrary.map(\.id) == ["server:1:synced-own", "server:1:ext-adopted"])
        #expect(partitioned.outside.map(\.id) == ["find:ext-new"])

        let libraryOnlyPartitioned = partitionRadioCandidates(candidates, libraryIds: libraryIds, libraryOnly: true)
        #expect(libraryOnlyPartitioned.outside.isEmpty)

        let navidromeRaw = [
            Song(id: "nav-1", title: "Nav 1", isExternal: false),
            Song(id: "nav-2", title: "Nav 2", isExternal: false),
        ]
        let navidromeResolved: [LibraryTrack?] = [
            libraryTrack("find:nav-1"),
            libraryTrack("server:1:nav-2"),
        ]
        let navCandidates = resolveRadioCandidates(seedId: "server:1:seed", rawSongs: navidromeRaw, resolvedInPlace: navidromeResolved)
        let navPartitioned = partitionRadioCandidates(navCandidates, libraryIds: ["server:1:seed", "server:1:nav-2"], libraryOnly: false)
        #expect(navPartitioned.outside.isEmpty)
        var random = OctoRandom(seed: 1)
        let pureMix = radioMix(
            RadioInput(
                seeds: [radioSong("server:1:seed", artist: "A")],
                library: [radioSong("server:1:seed", artist: "A"), radioSong("server:1:nav-2", artist: "B")],
                suggested: navPartitioned.outside.map { OctoKit.radioSong($0, liked: [], played: nil) },
                now: 1_800_000_000_000,
                tuning: RadioTuning(discoveryPercent: 100)),
            count: 10,
            random: &random)
        #expect(pureMix.isEmpty)
    }

    @Test func retuneMixContextExcludesPinnedTracksAndExtendsBeforeHistory() {
        let radioSource: QueueSource = .played("Seed radio")
        let userSource: QueueSource = .you

        var seq = PlayQueue()
        seq.setItems([
            queueItem("played-1", source: userSource),
            queueItem("seed", source: radioSource),
            queueItem("pin-next-1", source: userSource),
            queueItem("pin-next-2", source: userSource),
            queueItem("old-radio-1", source: radioSource),
            queueItem("old-radio-2", source: radioSource),
            queueItem("pin-tail-1", source: userSource),
        ], startIndex: 1)
        let seqContext = retuneMixContext(queue: seq, sessionExcludeTrackIds: ["extra-excluded"], radioSource: radioSource)
        #expect(seqContext.excludeTrackIds == [
            "extra-excluded", "played-1", "seed", "pin-next-1", "pin-next-2", "pin-tail-1",
        ])
        #expect(!seqContext.excludeTrackIds.contains("old-radio-1"))
        #expect(!seqContext.excludeTrackIds.contains("old-radio-2"))
        #expect(seqContext.beforeTrackIds == ["played-1", "seed", "pin-next-1", "pin-next-2"])

        var shuf = PlayQueue()
        shuf.setItems([
            queueItem("played-a", source: userSource),
            queueItem("seed", source: radioSource),
            queueItem("pin-lead", source: userSource),
            queueItem("radio-a", source: radioSource),
            queueItem("pin-tail", source: userSource),
        ], startIndex: 1)
        shuf.shuffle = true
        shuf.setPlayOrder([0, 1, 2, 3, 4])
        let shufContext = retuneMixContext(queue: shuf, sessionExcludeTrackIds: [], radioSource: radioSource)
        #expect(shufContext.excludeTrackIds == ["played-a", "seed", "pin-lead", "pin-tail"])
        #expect(shufContext.beforeTrackIds == ["played-a", "seed", "pin-lead"])

        var longQueue = PlayQueue()
        let longItems = (1...35).map { queueItem("h\($0)", source: userSource) }
            + [queueItem("seed", source: radioSource), queueItem("lead", source: userSource), queueItem("r1", source: radioSource)]
        longQueue.setItems(longItems, startIndex: 35)
        let longContext = retuneMixContext(queue: longQueue, sessionExcludeTrackIds: [], radioSource: radioSource)
        #expect(longContext.beforeTrackIds.count == 30)
        #expect(longContext.beforeTrackIds.last == "lead")
        #expect(longContext.beforeTrackIds.first == "h8")
    }

    @Test @MainActor func radioAutoplayBlockedAndBlendDeferredRetuneGuard() {
        #expect(!radioAutoplayBlocked(hasTask: false, retuning: false, pendingBlendRetune: false, activeSession: nil))
        #expect(radioAutoplayBlocked(hasTask: true, retuning: false, pendingBlendRetune: false, activeSession: nil))
        #expect(radioAutoplayBlocked(hasTask: false, retuning: true, pendingBlendRetune: false, activeSession: nil))
        #expect(radioAutoplayBlocked(hasTask: false, retuning: false, pendingBlendRetune: true, activeSession: nil))

        let emptyExplicit = ActiveRadioSession(
            id: 1, kind: .explicitRadio, sourceName: "Seed radio", seedTrackIds: ["s1"],
            appliedPercent: 100, notice: allNewEmptyNotice)
        let emptyAutoplay = ActiveRadioSession(
            id: 2, kind: .autoplayRadio, sourceName: "Autoplay", seedTrackIds: ["s1"],
            appliedPercent: 100, notice: allNewEmptyNotice)
        let shortfallExplicit = ActiveRadioSession(
            id: 3, kind: .explicitRadio, sourceName: "Seed radio", seedTrackIds: ["s1"],
            appliedPercent: 100, notice: allNewShortfallNotice)
        let balanced = ActiveRadioSession(
            id: 4, kind: .explicitRadio, sourceName: "Seed radio", seedTrackIds: ["s1"],
            appliedPercent: 50, notice: nil)
        let emptyLibrary = ActiveRadioSession(
            id: 5, kind: .explicitRadio, sourceName: "Seed radio", seedTrackIds: ["s1"],
            appliedPercent: 0, notice: libraryOnlyEmptyNotice)

        #expect(radioAutoplayBlocked(hasTask: false, retuning: false, pendingBlendRetune: false, activeSession: emptyExplicit))
        #expect(radioAutoplayBlocked(hasTask: false, retuning: false, pendingBlendRetune: false, activeSession: emptyAutoplay))
        #expect(!radioAutoplayBlocked(hasTask: false, retuning: false, pendingBlendRetune: false, activeSession: shortfallExplicit))
        #expect(!radioAutoplayBlocked(hasTask: false, retuning: false, pendingBlendRetune: false, activeSession: balanced))
        #expect(!radioAutoplayBlocked(hasTask: false, retuning: false, pendingBlendRetune: false, activeSession: emptyLibrary))

        let deferral = BlendDeferral()
        let state = DeferredRetuneState()
        state.active = balanced
        let gen1 = state.generation
        deferral.runOrDefer(isBlending: true) {
            guard state.generation == gen1 else { return }
            state.active?.appliedPercent = 80
            state.retuning = false
            state.pendingBlend = false
        }
        #expect(radioAutoplayBlocked(hasTask: false, retuning: state.retuning, pendingBlendRetune: state.pendingBlend, activeSession: state.active))

        state.generation &+= 1
        let gen2 = state.generation
        state.pendingBlend = true
        deferral.runOrDefer(isBlending: true) {
            guard state.generation == gen2 else { return }
            state.active?.appliedPercent = 100
            state.active?.notice = allNewEmptyNotice
            state.retuning = false
            state.pendingBlend = false
        }

        deferral.drainIfIdle(isBlending: false)
        #expect(state.active?.appliedPercent == 100)
        #expect(!state.retuning)
        #expect(!state.pendingBlend)
        #expect(radioAutoplayBlocked(hasTask: false, retuning: state.retuning, pendingBlendRetune: state.pendingBlend, activeSession: state.active))
    }
}
