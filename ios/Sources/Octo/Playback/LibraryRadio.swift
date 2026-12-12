import Foundation
import OctoKit

/// Octo's radio on the phone: fetches and partitions both owned library songs and server-suggested
/// outside songs into a `DualBucketCache`, then mixes them off the main actor using `radioMix`.
/// Supports instant retuning from the cached buckets and lazy outside refills when sliding upward
/// past the previously fetched discovery percentage.
@MainActor
struct LibraryRadio {
    let data: DataServices

    struct MixOutcome: Sendable {
        var ids: [String]
        var cache: DualBucketCache
        var effectivePercent: Int
        var keepsQueue = false
    }

    /// Fetches candidates and mixes up to `count` songs like `seeds`, returning both the picked
    /// track ids and the populated `DualBucketCache` for live retuning.
    func buildAndMix(
        _ seeds: [LibraryTrack],
        count: Int,
        exclude: Set<String> = [],
        before: [String] = [],
        overridePercent: Int? = nil
    ) async -> MixOutcome {
        guard let seed = seeds.first else {
            return MixOutcome(ids: [], cache: DualBucketCache(), effectivePercent: 0)
        }
        let (effective, tuning) = tuned(overridePercent)
        var candidates: [ResolvedRadioCandidate] = []
        var fetched = false
        do {
            candidates = try await data.discovery
                .radioCandidates(seed, count: tuning.suggestions, discoveryPercent: effective)
            fetched = true
        } catch {
            playbackLog.info("radio: server suggestions failed: \(String(describing: type(of: error)), privacy: .public)")
        }
        return await mixCandidates(seeds, candidates, fetched: fetched, count: count, exclude: exclude, before: before,
                                   effective: effective, tuning: tuning)
    }

    func buildAndMixInParts(
        _ seeds: [LibraryTrack],
        count: Int,
        exclude: Set<String> = [],
        before: [String] = [],
        overridePercent: Int? = nil,
        first: (MixOutcome) async -> Void
    ) async -> MixOutcome {
        guard let seed = seeds.first else {
            return MixOutcome(ids: [], cache: DualBucketCache(), effectivePercent: 0)
        }
        let (effective, tuning) = tuned(overridePercent)
        var firstPart: [ResolvedRadioCandidate]?
        var sent: [String] = []
        var rest: [ResolvedRadioCandidate] = []
        do {
            rest = try await data.discovery.radioCandidatesInParts(seed, count: tuning.suggestions, discoveryPercent: effective) { part, partial in
                firstPart = part
                guard partial else { return }
                let head = await mixCandidates(seeds, part, fetched: true, count: firstRadioPicks(count), exclude: exclude,
                                               before: before, effective: effective, tuning: tuning)
                sent = head.ids
                await first(head)
            }
        } catch {
            playbackLog.info("radio: server suggestions failed: \(String(describing: type(of: error)), privacy: .public)")
        }
        return await mixCandidates(seeds, (firstPart ?? []) + rest, fetched: firstPart != nil, count: count - sent.count,
                                   exclude: exclude.union(sent), before: before + sent, effective: effective, tuning: tuning)
    }

    private func tuned(_ overridePercent: Int?) -> (effective: Int, tuning: RadioTuning) {
        let prefs = AppSettings.shared.player
        let effective = effectiveDiscoveryPercent(
            globalDefaultPercent: prefs.radioDiscoveryPercent,
            sessionOverridePercent: overridePercent,
            libraryOnly: prefs.libraryOnly(data.session.outsideMusic))
        let tuning = RadioTuning(
            discoveryPercent: effective,
            adventure: prefs.radioAdventure,
            variety: prefs.radioVariety,
            favorites: prefs.radioFavorites)
        return (effective, tuning)
    }

    private func mixCandidates(
        _ seeds: [LibraryTrack],
        _ candidates: [ResolvedRadioCandidate],
        fetched: Bool,
        count: Int,
        exclude: Set<String>,
        before: [String],
        effective: Int,
        tuning: RadioTuning
    ) async -> MixOutcome {
        let libraryOnly = AppSettings.shared.player.libraryOnly(data.session.outsideMusic)
        let library = await data.library.tracks()
        let liked = await data.library.likedIds()
        var played: [String: PlayedTrack] = [:]
        for track in await data.library.playedTracks() { played[track.track.id] = track }

        let libraryIds = Set(library.map(\.id))
        let partitioned = partitionRadioCandidates(candidates, libraryIds: libraryIds, libraryOnly: libraryOnly)
        let toRadio: (LibraryTrack) -> RadioSong = { radioSong($0, liked: liked, played: played[$0.id]) }
        let libraryPool = library.map(toRadio)
        let suggestedLibraryPool = effective < 100 ? partitioned.suggestedLibrary.map(toRadio) : []
        let outsidePool = effective > 0 ? partitioned.outside.map(toRadio) : []
        let seedRadio = seeds.map(toRadio)

        let cache = DualBucketCache(
            libraryPool: libraryPool,
            suggestedLibraryPool: suggestedLibraryPool,
            outsidePool: outsidePool,
            librarySuggestionsFetched: fetched && effective < 100,
            fetchedOutsideAtPercent: fetched && !libraryOnly && effective > 0 ? effective : nil)

        let ids = await Self.mixFromBuckets(
            seeds: seedRadio,
            cache: cache,
            count: count,
            exclude: exclude,
            before: before,
            tuning: tuning)
        return MixOutcome(ids: ids, cache: cache, effectivePercent: effective)
    }

    /// Refreshes the outside bucket when sliding upward past the previously fetched discovery
    /// percentage, or fetches server library suggestions once when dialing down from a 100% start,
    /// merging new songs by id without dropping existing ones, and remixes off the main actor.
    func retuneMix(
        seedIds: [String],
        cache: DualBucketCache,
        targetPercent: Int,
        count: Int,
        exclude: Set<String>,
        before: [String]
    ) async -> MixOutcome {
        let prefs = AppSettings.shared.player
        let effective = effectiveDiscoveryPercent(
            globalDefaultPercent: prefs.radioDiscoveryPercent,
            sessionOverridePercent: targetPercent,
            libraryOnly: prefs.libraryOnly(data.session.outsideMusic))
        let tuning = RadioTuning(
            discoveryPercent: effective,
            adventure: prefs.radioAdventure,
            variety: prefs.radioVariety,
            favorites: prefs.radioFavorites)

        var nextCache = cache
        if nextCache.libraryPool.isEmpty {
            let library = await data.library.tracks()
            let liked = await data.library.likedIds()
            var played: [String: PlayedTrack] = [:]
            for track in await data.library.playedTracks() { played[track.track.id] = track }
            nextCache.libraryPool = library.map { radioSong($0, liked: liked, played: played[$0.id]) }
        }
        let needOutsideFetch = nextCache.needsOutsideFetch(for: effective, libraryOnly: prefs.libraryOnly(data.session.outsideMusic))
        let needLibraryFetch = nextCache.needsLibrarySuggestionsFetch(for: effective)
        var fetchFailed = false

        if (needOutsideFetch || needLibraryFetch), let firstSeedId = seedIds.first,
           let seedTrack = await data.library.songs(ids: [firstSeedId]).first {
            let fetchPercent = needOutsideFetch ? effective : 0
            let fetchCount = fetchPercent >= 50 ? 100 : 50
            do {
                let fetched = try await data.discovery
                    .radioCandidates(seedTrack, count: fetchCount, discoveryPercent: fetchPercent)
                let libraryIds = Set(nextCache.libraryPool.map(\.id))
                let partitioned = partitionRadioCandidates(fetched, libraryIds: libraryIds, libraryOnly: prefs.libraryOnly(data.session.outsideMusic))
                let liked = await data.library.likedIds()
                var played: [String: PlayedTrack] = [:]
                for track in await data.library.playedTracks() { played[track.track.id] = track }
                if fetchPercent < 100 {
                    var seenSuggested = Set<String>()
                    var mergedSuggested: [RadioSong] = []
                    for track in partitioned.suggestedLibrary where seenSuggested.insert(track.id).inserted {
                        mergedSuggested.append(radioSong(track, liked: liked, played: played[track.id]))
                    }
                    for song in nextCache.suggestedLibraryPool where seenSuggested.insert(song.id).inserted {
                        mergedSuggested.append(song)
                    }
                    nextCache.suggestedLibraryPool = mergedSuggested
                    nextCache.librarySuggestionsFetched = true
                }
                if !prefs.libraryOnly(data.session.outsideMusic) && fetchPercent > 0 {
                    var seenOutside = Set<String>()
                    var mergedOutside: [RadioSong] = []
                    for track in partitioned.outside where seenOutside.insert(track.id).inserted {
                        mergedOutside.append(radioSong(track, liked: liked, played: played[track.id]))
                    }
                    for song in nextCache.outsidePool where seenOutside.insert(song.id).inserted {
                        mergedOutside.append(song)
                    }
                    nextCache.outsidePool = mergedOutside
                    nextCache.fetchedOutsideAtPercent = max(nextCache.fetchedOutsideAtPercent ?? 0, fetchPercent)
                }
            } catch {
                fetchFailed = true
                playbackLog.info("radio retune: server suggestions failed: \(String(describing: type(of: error)), privacy: .public)")
            }
        }

        let libraryById = Dictionary(uniqueKeysWithValues: nextCache.libraryPool.map { ($0.id, $0) })
        let outsideById = Dictionary(uniqueKeysWithValues: nextCache.outsidePool.map { ($0.id, $0) })
        var seeds: [RadioSong] = seedIds.compactMap { libraryById[$0] ?? outsideById[$0] }
        if seeds.isEmpty, let first = seedIds.first, let track = await data.library.songs(ids: [first]).first {
            seeds = [radioSong(track, liked: [], played: nil)]
        }
        guard !seeds.isEmpty else {
            return MixOutcome(ids: [], cache: nextCache, effectivePercent: effective, keepsQueue: true)
        }

        let ids = await Self.mixFromBuckets(
            seeds: seeds,
            cache: nextCache,
            count: count,
            exclude: exclude,
            before: before,
            tuning: tuning)
        let keepsQueue = retuneKeepsQueue(
            outsideFailed: fetchFailed && needOutsideFetch,
            libraryFailed: fetchFailed && needLibraryFetch,
            picked: ids.count,
            libraryOnly: prefs.libraryOnly(data.session.outsideMusic))
        return MixOutcome(ids: ids, cache: nextCache, effectivePercent: effective, keepsQueue: keepsQueue)
    }

    /// Convenience wrapper kept for callers that only need track ids.
    func songsLike(_ seeds: [LibraryTrack], count: Int, exclude: Set<String> = [], before: [String] = [],
                   overridePercent: Int? = nil) async -> [String] {
        await buildAndMix(seeds, count: count, exclude: exclude, before: before, overridePercent: overridePercent).ids
    }

    private static func mixFromBuckets(
        seeds: [RadioSong],
        cache: DualBucketCache,
        count: Int,
        exclude: Set<String>,
        before: [String],
        tuning: RadioTuning
    ) async -> [String] {
        await Task.detached(priority: .userInitiated) {
            var byId: [String: RadioSong] = [:]
            for song in cache.libraryPool { byId[song.id] = song }
            for song in cache.outsidePool where byId[song.id] == nil { byId[song.id] = song }
            let suggested = tuning.clampedDiscoveryPercent == 100
                ? cache.outsidePool
                : cache.outsidePool + cache.suggestedLibraryPool
            let input = RadioInput(
                seeds: seeds,
                library: cache.libraryPool,
                suggested: suggested,
                before: before.compactMap { byId[$0] },
                exclude: exclude,
                now: Int(Date().timeIntervalSince1970 * 1000),
                tuning: tuning,
                beforeOutside: before.map(isFind))
            var random = OctoRandom()
            return radioMix(input, count: count, random: &random).map(\.id)
        }.value
    }
}
