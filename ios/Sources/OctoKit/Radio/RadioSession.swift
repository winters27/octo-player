import Foundation

/// How the active radio session began.
public enum RadioSessionKind: Sendable, Equatable {
    /// Started explicitly via Start radio, Discovery radio, artist/album radio, or Siri.
    case explicitRadio
    /// Started automatically when Autoplay filled the end of a queue.
    case autoplayRadio
}

/// Session-scoped pool of owned library candidates, server-suggested library matches, and unowned
/// outside candidates for the active radio seed(s). Keeping all buckets separate makes live
/// retuning across 0...100 instant and lossless in both directions without losing outside songs
/// after sliding to 0% or losing server-ranked library similarity after starting at 100%.
public struct DualBucketCache: Sendable, Equatable {
    public var libraryPool: [RadioSong]
    public var suggestedLibraryPool: [RadioSong]
    public var outsidePool: [RadioSong]
    /// Whether the server has already returned library-matched suggestions for this seed.
    public var librarySuggestionsFetched: Bool
    /// Highest discovery percentage (`1...100`) already fetched from the server for outside
    /// candidates, or `nil` when no outside fetch has completed yet.
    public var fetchedOutsideAtPercent: Int?

    public init(libraryPool: [RadioSong] = [], suggestedLibraryPool: [RadioSong] = [], outsidePool: [RadioSong] = [],
                librarySuggestionsFetched: Bool = false, fetchedOutsideAtPercent: Int? = nil) {
        self.libraryPool = libraryPool
        self.suggestedLibraryPool = suggestedLibraryPool
        self.outsidePool = outsidePool
        self.librarySuggestionsFetched = librarySuggestionsFetched
        self.fetchedOutsideAtPercent = fetchedOutsideAtPercent.map(clampDiscoveryPercent)
    }

    public func needsOutsideFetch(for targetPercent: Int, libraryOnly: Bool = false) -> Bool {
        if libraryOnly { return false }
        let target = clampDiscoveryPercent(targetPercent)
        guard target > 0 else { return false }
        guard let fetchedAt = fetchedOutsideAtPercent else { return true }
        return target > fetchedAt
    }

    public func needsLibrarySuggestionsFetch(for targetPercent: Int) -> Bool {
        clampDiscoveryPercent(targetPercent) < 100 && !librarySuggestionsFetched
    }

    public static func == (lhs: DualBucketCache, rhs: DualBucketCache) -> Bool {
        lhs.librarySuggestionsFetched == rhs.librarySuggestionsFetched
            && lhs.fetchedOutsideAtPercent == rhs.fetchedOutsideAtPercent
            && lhs.libraryPool.map(\.id) == rhs.libraryPool.map(\.id)
            && lhs.suggestedLibraryPool.map(\.id) == rhs.suggestedLibraryPool.map(\.id)
            && lhs.outsidePool.map(\.id) == rhs.outsidePool.map(\.id)
    }
}

/// Active radio session state owned by the player. `overridePercent == nil` means the session
/// tracks the global default; a non-nil value is a session-only override that never silently
/// overwrites Settings.
public struct ActiveRadioSession: Sendable, Equatable {
    public var id: UInt64
    public var kind: RadioSessionKind
    public var sourceName: String
    public var seedTrackIds: [String]
    public var excludeTrackIds: Set<String>
    public var overridePercent: Int?
    public var appliedPercent: Int
    public var notice: String?
    public var retuneNotice: String?
    public var cache: DualBucketCache

    public var shownNotice: String? { retuneNotice ?? notice }

    public init(id: UInt64, kind: RadioSessionKind, sourceName: String, seedTrackIds: [String],
                excludeTrackIds: Set<String> = [], overridePercent: Int? = nil,
                appliedPercent: Int = defaultRadioDiscoveryPercent, notice: String? = nil,
                cache: DualBucketCache = DualBucketCache()) {
        self.id = id
        self.kind = kind
        self.sourceName = sourceName
        self.seedTrackIds = seedTrackIds
        self.excludeTrackIds = excludeTrackIds
        self.overridePercent = overridePercent.map(clampDiscoveryPercent)
        self.appliedPercent = clampDiscoveryPercent(appliedPercent)
        self.notice = notice
        self.cache = cache
    }

    /// True when the session needs a queue retune to match `targetPercent`, or when an in-flight
    /// retune must be superseded. Compares against `appliedPercent` so `libraryOnly` ON/OFF
    /// transitions never no-op while saving as default or re-tapping an active preset short-circuits.
    public func needsRetune(to targetPercent: Int, isRetuning: Bool) -> Bool {
        isRetuning || clampDiscoveryPercent(targetPercent) != clampDiscoveryPercent(appliedPercent)
    }

    /// A change that failed leaves the radio at the share its songs were picked with, and says so.
    public mutating func keepAfterFailedRetune(previousOverride: Int?, globalDefaultPercent: Int, cache: DualBucketCache) {
        overridePercent = overrideAfterFailedRetune(
            previousOverride: previousOverride, globalDefaultPercent: globalDefaultPercent, appliedPercent: appliedPercent)
        retuneNotice = retuneFailedNotice(appliedPercent)
        self.cache = cache
    }
}

/// Whether a change that could not fetch what it needed leaves the queue as it is: without its
/// outside songs it can't be the share that was asked for. The library alone still fills a change
/// that only lacks the server's library suggestions, and Library songs only always takes effect.
public func retuneKeepsQueue(outsideFailed: Bool, libraryFailed: Bool, picked: Int, libraryOnly: Bool) -> Bool {
    !libraryOnly && (outsideFailed || (libraryFailed && picked == 0))
}

public func overrideAfterFailedRetune(previousOverride: Int?, globalDefaultPercent: Int, appliedPercent: Int) -> Int? {
    let applied = clampDiscoveryPercent(appliedPercent)
    let before = effectiveDiscoveryPercent(
        globalDefaultPercent: globalDefaultPercent, sessionOverridePercent: previousOverride, libraryOnly: false)
    return before == applied ? previousOverride : applied
}

public func retuneFailedNotice(_ appliedPercent: Int) -> String {
    "Couldn't update this radio, so it stays at \(clampDiscoveryPercent(appliedPercent))%"
}

/// A resolved server radio suggestion paired with the server's original `Song.isExternal` flag so
/// unsynced server-owned library tracks resolved to `"find:<id>"` are never mistaken for unowned
/// outside songs.
public struct ResolvedRadioCandidate: Sendable, Equatable {
    public var track: LibraryTrack
    public var isExternal: Bool

    public init(track: LibraryTrack, isExternal: Bool) {
        self.track = track
        self.isExternal = isExternal
    }
}

/// Pairs raw server `Song` hits with their in-place resolved `LibraryTrack?` entries, excluding
/// the seed and deduplicating by resolved track id. If any server hit for the same resolved track
/// id is non-external, the candidate stays non-external.
public func resolveRadioCandidates(
    seedId: String,
    rawSongs: [Song],
    resolvedInPlace: [LibraryTrack?]
) -> [ResolvedRadioCandidate] {
    var order: [String] = []
    var byId: [String: ResolvedRadioCandidate] = [:]
    for (song, resolved) in zip(rawSongs, resolvedInPlace) {
        guard let track = resolved, track.id != seedId else { continue }
        if var existing = byId[track.id] {
            if !song.isExternal { existing.isExternal = false }
            byId[track.id] = existing
        } else {
            order.append(track.id)
            byId[track.id] = ResolvedRadioCandidate(track: track, isExternal: song.isExternal)
        }
    }
    return order.compactMap { byId[$0] }
}

/// Server radio candidates partitioned into locally owned library suggestions and verified
/// external unowned suggestions.
public struct PartitionedRadioCandidates: Sendable, Equatable {
    public var suggestedLibrary: [LibraryTrack]
    public var outside: [LibraryTrack]

    public init(suggestedLibrary: [LibraryTrack] = [], outside: [LibraryTrack] = []) {
        self.suggestedLibrary = suggestedLibrary
        self.outside = outside
    }
}

/// Separates resolved server radio candidates into locally owned `suggestedLibrary` tracks and
/// true external `outside` tracks. Non-external tracks are never placed in `outside` even when
/// unsynced locally.
public func partitionRadioCandidates(
    _ candidates: [ResolvedRadioCandidate],
    libraryIds: Set<String>,
    libraryOnly: Bool
) -> PartitionedRadioCandidates {
    var suggestedLibrary: [LibraryTrack] = []
    var outside: [LibraryTrack] = []
    var seenLibrary = Set<String>()
    var seenOutside = Set<String>()
    for candidate in candidates {
        let track = candidate.track
        if libraryIds.contains(track.id) {
            if seenLibrary.insert(track.id).inserted {
                suggestedLibrary.append(track)
            }
        } else if candidate.isExternal && !libraryOnly {
            if seenOutside.insert(track.id).inserted {
                outside.append(track)
            }
        }
    }
    return PartitionedRadioCandidates(suggestedLibrary: suggestedLibrary, outside: outside)
}

/// Single precedence rule across every screen:
/// 1. `libraryOnly` always wins -> 0%.
/// 2. Otherwise `sessionOverridePercent` if present.
/// 3. Otherwise `globalDefaultPercent`.
public func effectiveDiscoveryPercent(globalDefaultPercent: Int, sessionOverridePercent: Int?, libraryOnly: Bool) -> Int {
    if libraryOnly { return 0 }
    if let override = sessionOverridePercent { return clampDiscoveryPercent(override) }
    return clampDiscoveryPercent(globalDefaultPercent)
}

/// Honest inline conflict banner shown in Settings > Radio > Discovery when an active radio
/// session is running at a different effective percentage than the global default.
public struct SettingsDiscoveryConflict: Sendable, Equatable {
    public var sessionPercent: Int
    public var defaultPercent: Int
    public var message: String

    public init(sessionPercent: Int, defaultPercent: Int, message: String) {
        self.sessionPercent = sessionPercent
        self.defaultPercent = defaultPercent
        self.message = message
    }
}

public func settingsDiscoveryConflict(
    globalDefaultPercent: Int,
    activeSession: ActiveRadioSession?,
    libraryOnly: Bool
) -> SettingsDiscoveryConflict? {
    guard !libraryOnly, let session = activeSession else { return nil }
    let def = clampDiscoveryPercent(globalDefaultPercent)
    let active = effectiveDiscoveryPercent(globalDefaultPercent: def, sessionOverridePercent: session.overridePercent, libraryOnly: false)
    guard active != def else { return nil }
    return SettingsDiscoveryConflict(
        sessionPercent: active,
        defaultPercent: def,
        message: "This radio is at \(active)%. Default changes apply to future radios.")
}

/// Partition of upcoming queue entries around the replaceable radio block:
/// - `leadingPinned`: entries before the first replaceable radio track (e.g., Play Next).
/// - `replaceable`: replaceable radio tracks from the first radio track onward.
/// - `trailingPinned`: non-radio entries after the first radio track (e.g., Add to Queue).
public struct RetunePartition<T> {
    public var leadingPinned: [T]
    public var replaceable: [T]
    public var trailingPinned: [T]

    public init(leadingPinned: [T], replaceable: [T], trailingPinned: [T]) {
        self.leadingPinned = leadingPinned
        self.replaceable = replaceable
        self.trailingPinned = trailingPinned
    }
}

public func partitionUpcomingForRetune<T>(_ upcoming: [T], isReplaceable: (T) -> Bool) -> RetunePartition<T> {
    guard let firstRadio = upcoming.firstIndex(where: isReplaceable) else {
        return RetunePartition(leadingPinned: upcoming, replaceable: [], trailingPinned: [])
    }
    let leading = Array(upcoming[..<firstRadio])
    var replaceable: [T] = []
    var trailing: [T] = []
    for item in upcoming[firstRadio...] {
        if isReplaceable(item) {
            replaceable.append(item)
        } else {
            trailing.append(item)
        }
    }
    return RetunePartition(leadingPinned: leading, replaceable: replaceable, trailingPinned: trailing)
}

/// Queue-derived exclusion and spacing history inputs for a radio retune: pinned upcoming tracks
/// are excluded so the retuned mix never duplicates Play Next or Add to Queue entries, and
/// leading pinned tracks extend `beforeTrackIds` so spacing and outside-run cadence carry across
/// them.
public struct RetuneMixContext: Sendable, Equatable {
    public var excludeTrackIds: Set<String>
    public var beforeTrackIds: [String]

    public init(excludeTrackIds: Set<String>, beforeTrackIds: [String]) {
        self.excludeTrackIds = excludeTrackIds
        self.beforeTrackIds = beforeTrackIds
    }
}

public func retuneMixContext(
    queue: PlayQueue,
    sessionExcludeTrackIds: Set<String>,
    radioSource: QueueSource,
    beforeLimit: Int = 30
) -> RetuneMixContext {
    let playedAndCurrent = queue.played().map { queue.items[$0.index].trackId }
        + (queue.currentItem.map { [$0.trackId] } ?? [])
    let partition = partitionUpcomingForRetune(queue.upcoming()) { queue.items[$0].source == radioSource }
    let leadingPinnedIds = partition.leadingPinned.map { queue.items[$0].trackId }
    let trailingPinnedIds = partition.trailingPinned.map { queue.items[$0].trackId }
    let exclude = sessionExcludeTrackIds
        .union(playedAndCurrent)
        .union(leadingPinnedIds)
        .union(trailingPinnedIds)
    let beforeIds = Array((playedAndCurrent + leadingPinnedIds).suffix(max(0, beforeLimit)))
    return RetuneMixContext(excludeTrackIds: exclude, beforeTrackIds: beforeIds)
}

/// Honest plain-English shortfall and empty notices for pure 100% and 0% radio sessions.
public let allNewEmptyNotice = "No unowned similar songs found for this radio"
public let allNewShortfallNotice = "Showing all available unowned similar songs"
public let libraryOnlyEmptyNotice = "No similar songs found in your library"

/// Returns the honest notice for a radio mix result, or nil when no notice is warranted.
public func radioShortfallNotice(effectivePercent: Int, pickedCount: Int, requestedCount: Int) -> String? {
    let pct = clampDiscoveryPercent(effectivePercent)
    if pct == 100 {
        if pickedCount == 0 { return allNewEmptyNotice }
        if pickedCount < requestedCount { return allNewShortfallNotice }
        return nil
    }
    if pct == 0 && pickedCount == 0 {
        return libraryOnlyEmptyNotice
    }
    return nil
}

/// Filters raw server tracks for the no-local-library fallback path so `libraryOnly` and `100%`
/// All New never leak forbidden tracks even when `DataServices` is absent.
public func filterFallbackRadioSongs(_ songs: [Song], seedId: String, effectivePercent: Int, libraryOnly: Bool) -> [Song] {
    let withoutSeed = songs.filter { $0.id != seedId }
    if libraryOnly || clampDiscoveryPercent(effectivePercent) == 0 {
        return withoutSeed.filter { !$0.isExternal }
    }
    if clampDiscoveryPercent(effectivePercent) == 100 {
        return withoutSeed.filter { $0.isExternal }
    }
    return withoutSeed
}

/// Pure, testable queue that runs user-initiated radio retune writes immediately when no audible
/// blend is handed over, or defers them until `finishFade` drains the queue. Teardown (`clear`)
/// discards pending writes so stale mutations never run after engine release.
public final class BlendDeferral: @unchecked Sendable {
    private var pending: [@MainActor () -> Void] = []

    public init() {}

    public var isEmpty: Bool { pending.isEmpty }
    public var count: Int { pending.count }

    /// Runs `write` right away when `isBlending` is false, or appends it to wait until the active
    /// blend finishes.
    @MainActor
    public func runOrDefer(isBlending: Bool, _ write: @escaping @MainActor () -> Void) {
        if !isBlending {
            write()
        } else {
            pending.append(write)
        }
    }

    /// Drains and executes all deferred writes in FIFO order when `isBlending` is false.
    @MainActor
    public func drainIfIdle(isBlending: Bool) {
        guard !isBlending, !pending.isEmpty else { return }
        let writes = pending
        pending.removeAll()
        for write in writes { write() }
    }

    /// Drops all pending writes on teardown without running them.
    @MainActor
    public func clear() {
        pending.removeAll()
    }
}

/// True when Autoplay must stand down because a radio start, live retune, blend-deferred retune,
/// or empty 100% All New radio session currently owns the queue.
public func radioAutoplayBlocked(
    hasTask: Bool,
    retuning: Bool,
    pendingBlendRetune: Bool,
    activeSession: ActiveRadioSession?
) -> Bool {
    hasTask
        || retuning
        || pendingBlendRetune
        || (activeSession?.appliedPercent == 100 && activeSession?.notice == allNewEmptyNotice)
}
