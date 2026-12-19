import Foundation

/// What sits in slot 0 of CarPlay's Now Playing buttons:
/// - `like(liked:)`: heart for a library track
/// - `download`: add/download button (`+`) for an eligible outside track not yet requested
/// - `downloadPending`: disabled checkmark while an outside track download is in flight, requested, or done
/// - `none`: no primary action (idle, live radio, opened file, or outside track where downloading is forbidden)
public enum CarPlayPrimaryAction: Sendable, Equatable {
    case like(liked: Bool)
    case download
    case downloadPending
    case none
}

/// What CarPlay's Now Playing screen enables and shows for the current track: Up Next,
/// Album/Artist navigation, Start Radio, shuffle/repeat modes, and the primary heart/download
/// button.
public struct CarPlayNowPlayingState: Sendable, Equatable {
    public var isUpNextEnabled: Bool
    public var isAlbumArtistEnabled: Bool
    public var canStartRadio: Bool
    public var showsPlaybackModes: Bool
    public var primaryAction: CarPlayPrimaryAction

    public init(isUpNextEnabled: Bool, isAlbumArtistEnabled: Bool, canStartRadio: Bool,
                showsPlaybackModes: Bool, primaryAction: CarPlayPrimaryAction) {
        self.isUpNextEnabled = isUpNextEnabled
        self.isAlbumArtistEnabled = isAlbumArtistEnabled
        self.canStartRadio = canStartRadio
        self.showsPlaybackModes = showsPlaybackModes
        self.primaryAction = primaryAction
    }

    public static let idle = CarPlayNowPlayingState(
        isUpNextEnabled: false,
        isAlbumArtistEnabled: false,
        canStartRadio: false,
        showsPlaybackModes: false,
        primaryAction: .none)

    /// Evaluates Now Playing button and navigation eligibility for the active item:
    /// - idle (`trackId == nil`): everything disabled, no buttons
    /// - live radio (`radio:...`): Up Next only when multiple stations are lined up; no album/artist, radio, or modes
    /// - opened file (`file:...`): Up Next when multiple items are queued, playback modes enabled; no like, download, album/artist, or radio
    /// - outside find (`isFind` or `find:...`): Up Next, playback modes, Start Radio, and Download (`+`) or disabled checkmark when allowed by `outsideAdd`
    /// - library track: Up Next, Album/Artist when a library and id exist, Start Radio, playback modes, and Like
    public static func evaluate(
        trackId: String?,
        isFind: Bool = false,
        albumId: String? = nil,
        artistId: String? = nil,
        queueCount: Int,
        hasLibrary: Bool = true,
        liked: Set<String> = [],
        downloads: [String: DownloadState] = [:],
        askingDownload: Bool = false,
        outsideAdd: OutsideAdd = .none
    ) -> CarPlayNowPlayingState {
        guard let trackId, !trackId.isEmpty else { return .idle }
        let upNext = queueCount > 1
        if isRadio(trackId) {
            return CarPlayNowPlayingState(
                isUpNextEnabled: upNext,
                isAlbumArtistEnabled: false,
                canStartRadio: false,
                showsPlaybackModes: false,
                primaryAction: .none)
        }
        if isOpenedFile(trackId) {
            return CarPlayNowPlayingState(
                isUpNextEnabled: upNext,
                isAlbumArtistEnabled: false,
                canStartRadio: false,
                showsPlaybackModes: true,
                primaryAction: .none)
        }
        let find = isFind || OctoKit.isFind(trackId)
        let hasAlbum = !(albumId?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
        let hasArtist = !(artistId?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
        let action: CarPlayPrimaryAction
        if !find {
            action = .like(liked: liked.contains(trackId))
        } else if !mayDownloadOutside(outsideAdd) {
            action = .none
        } else if askingDownload || (downloads[trackId] ?? DownloadState.none) != DownloadState.none {
            action = .downloadPending
        } else {
            action = .download
        }
        return CarPlayNowPlayingState(
            isUpNextEnabled: upNext,
            isAlbumArtistEnabled: hasLibrary && !find && (hasAlbum || hasArtist),
            canStartRadio: true,
            showsPlaybackModes: true,
            primaryAction: action)
    }
}

/// Bounds CarPlay's Up Next queue list so large queues never exceed a head unit's item limit.
public enum CarPlayUpNextWindow {
    /// Returns a bounded slice of queue indices starting at `currentIndex` (clamped into
    /// `0..<total`), capped to `limit`.
    public static func slice(total: Int, currentIndex: Int, limit: Int) -> [Int] {
        guard total > 0, limit > 0 else { return [] }
        let start = min(max(currentIndex, 0), total - 1)
        let end = min(total, start + limit)
        return Array(start..<end)
    }

    /// Orders queue slots for CarPlay's Up Next list: upcoming slots starting at the current
    /// track, appending wrapped `played` slots when `repeatMode == .all` or for a live radio
    /// lineup so the driver sees the actual next items at the end of the queue.
    public static func orderedSlots(
        upNext: [QueueSlot],
        played: [QueueSlot],
        repeatMode: RepeatMode,
        isLiveLineup: Bool = false,
        limit: Int
    ) -> [QueueSlot] {
        guard limit > 0 else { return [] }
        let combined = (repeatMode == .all || isLiveLineup) ? (upNext + played) : upNext
        return CarPlayLimits.clamp(combined, limit: limit)
    }
}

/// Platform-neutral mirror of MediaPlayer's `MPRepeatType`.
public enum CarPlayRepeatType: Int, Sendable, Equatable, CaseIterable {
    case off = 0
    case one = 1
    case all = 2
}

/// Platform-neutral mirror of MediaPlayer's `MPShuffleType`.
public enum CarPlayShuffleType: Int, Sendable, Equatable, CaseIterable {
    case off = 0
    case items = 1
    case collections = 2
}

/// Maps Octo's `RepeatMode` to and from `MPRepeatType` (via `CarPlayRepeatType`).
public enum CarPlayRepeatMapping {
    public static func toRemote(_ mode: RepeatMode) -> CarPlayRepeatType {
        switch mode {
        case .off: .off
        case .one: .one
        case .all: .all
        }
    }

    public static func fromRemote(_ remote: CarPlayRepeatType) -> RepeatMode {
        switch remote {
        case .off: .off
        case .one: .one
        case .all: .all
        }
    }
}

/// Maps Octo's shuffle flag to and from `MPShuffleType` (via `CarPlayShuffleType`).
public enum CarPlayShuffleMapping {
    public static func toRemote(_ shuffled: Bool) -> CarPlayShuffleType {
        shuffled ? .items : .off
    }

    public static func fromRemote(_ remote: CarPlayShuffleType) -> Bool {
        remote != .off
    }
}

/// Safe list and stack bounds enforced by CarPlay head units.
public enum CarPlayLimits {
    /// CarPlay's maximum template stack depth for audio apps.
    public static let maxTemplateDepth = 5
    /// CarPlay's maximum tab count for audio apps.
    public static let maxTabCount = 4

    /// Clamps an array to at most `limit` items (empty when `limit <= 0`).
    public static func clamp<T>(_ items: [T], limit: Int) -> [T] {
        guard limit > 0 else { return [] }
        if items.count <= limit { return items }
        return Array(items.prefix(limit))
    }

    /// Clamps sectioned items so total non-empty sections never exceed `maxSections` and total
    /// items across all sections never exceed `maxItems`.
    public static func clampSections<T>(_ sections: [[T]], maxSections: Int, maxItems: Int) -> [[T]] {
        guard maxSections > 0, maxItems > 0 else { return [] }
        var remaining = maxItems
        var out: [[T]] = []
        for section in sections where !section.isEmpty {
            guard out.count < maxSections, remaining > 0 else { break }
            let taken = Array(section.prefix(remaining))
            out.append(taken)
            remaining -= taken.count
        }
        return out
    }
}

/// How to present `CPNowPlayingTemplate.shared` without double-pushing it.
public enum CarPlayStackAction: Sendable, Equatable {
    case alreadyTop
    case popToExisting
    case push
}

/// Whether pushing a new template fits inside CarPlay's maximum template stack depth.
public enum CarPlayPushAction: Sendable, Equatable {
    case push
    case popToRootThenPush
}

/// Pure template stack decisions for CarPlay navigation.
public enum CarPlayTemplateStack {
    /// Decides how to present `nowPlaying` given `templates` (bottom to top).
    public static func action<T: Equatable>(templates: [T], nowPlaying: T) -> CarPlayStackAction {
        if templates.last == nowPlaying { return .alreadyTop }
        if templates.contains(nowPlaying) { return .popToExisting }
        return .push
    }

    /// Object-identity overload for `CPTemplate` instances (`===`).
    public static func action<T: AnyObject>(templates: [T], nowPlaying: T) -> CarPlayStackAction {
        if let top = templates.last, top === nowPlaying { return .alreadyTop }
        if templates.contains(where: { $0 === nowPlaying }) { return .popToExisting }
        return .push
    }

    /// Decides whether pushing onto a stack of `depth` fits under `maxDepth` (default 5).
    public static func pushAction(depth: Int, maxDepth: Int = CarPlayLimits.maxTemplateDepth) -> CarPlayPushAction {
        depth < maxDepth ? .push : .popToRootThenPush
    }
}

/// Lightweight change key deciding whether CarPlay's Recent tab "Resume queue" row needs refresh.
/// Deliberately excludes elapsed playback time so progress ticks never rebuild the Recent tab.
public struct CarPlayResumeKey: Sendable, Equatable {
    public var hasQueue: Bool
    public var isPlaying: Bool
    public var restoring: Bool
    public var trackId: String?
    public var index: Int
    public var count: Int
    public var isPlayableOffline: Bool

    public init(
        hasQueue: Bool,
        isPlaying: Bool,
        restoring: Bool = false,
        trackId: String?,
        index: Int,
        count: Int,
        isPlayableOffline: Bool = true
    ) {
        self.hasQueue = hasQueue
        self.isPlaying = isPlaying
        self.restoring = restoring
        self.trackId = trackId
        self.index = index
        self.count = count
        self.isPlayableOffline = isPlayableOffline
    }
}

/// Pure view model for the CarPlay Recent tab's "Resume queue" row.
public struct CarPlayResumeRow: Sendable, Equatable {
    public var title: String
    public var detail: String
    public var trackId: String
    public var artwork: String?
    public var isPlayableOffline: Bool

    public init(
        title: String,
        detail: String,
        trackId: String,
        artwork: String? = nil,
        isPlayableOffline: Bool
    ) {
        self.title = title
        self.detail = detail
        self.trackId = trackId
        self.artwork = artwork
        self.isPlayableOffline = isPlayableOffline
    }

    /// Evaluates whether the "Resume queue" row should appear and formats its detail string.
    /// Returns nil when the queue is empty, currently playing, still restoring, or offline with an
    /// unplayable current item.
    public static func evaluate(
        titleLabel: String,
        trackId: String?,
        trackTitle: String,
        artist: String,
        stationName: String? = nil,
        artwork: String? = nil,
        index: Int,
        count: Int,
        isPlaying: Bool,
        restoring: Bool,
        online: Bool,
        isPlayableOffline: Bool
    ) -> CarPlayResumeRow? {
        guard count > 0, !isPlaying, !restoring, let trackId, !trackId.isEmpty else { return nil }
        if !online && !isPlayableOffline { return nil }
        let safeIndex = min(max(index, 0), count - 1)
        let detail: String
        if isRadio(trackId) {
            let station = (stationName ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let name = !station.isEmpty ? station : trackTitle.trimmingCharacters(in: .whitespacesAndNewlines)
            detail = count > 1 ? "\(name) (\(safeIndex + 1)/\(count))" : name
        } else {
            let cleanTitle = trackTitle.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanArtist = artist.trimmingCharacters(in: .whitespacesAndNewlines)
            let head = cleanArtist.isEmpty ? cleanTitle : "\(cleanTitle) \u{00B7} \(cleanArtist)"
            detail = "\(head) (\(safeIndex + 1)/\(count))"
        }
        return CarPlayResumeRow(
            title: titleLabel,
            detail: detail,
            trackId: trackId,
            artwork: artwork,
            isPlayableOffline: isPlayableOffline
        )
    }
}

/// Pure section/item budget plan for CarPlay's Recent tab so Live radio never starves Recently
/// played songs under strict driving limits (`maxItems = 12, maxSections = 4`).
public struct CarPlayRecentPlan: Sendable, Equatable {
    public var showCopyStatus: Bool
    public var quickPlayLimit: Int
    public var shelfLimit: Int
    public var inlineStationLimit: Int
    public var collapseStationsIntoSingleRow: Bool
    public var recentSongLimit: Int
    public var mostPlayedLimit: Int

    public var totalItems: Int {
        (showCopyStatus ? 1 : 0)
            + quickPlayLimit
            + shelfLimit
            + (collapseStationsIntoSingleRow ? 1 : inlineStationLimit)
            + recentSongLimit
            + mostPlayedLimit
    }

    public var totalSections: Int {
        (showCopyStatus ? 1 : 0)
            + (quickPlayLimit > 0 ? 1 : 0)
            + (shelfLimit > 0 ? 1 : 0)
            + ((collapseStationsIntoSingleRow || inlineStationLimit > 0) ? 1 : 0)
            + ((recentSongLimit > 0 || mostPlayedLimit > 0) ? 1 : 0)
    }
}

/// Computes a fair item & section allocation across CarPlay's Recent tab sections.
public enum CarPlayRecentBudget {
    public static func plan(
        hasCopyStatus: Bool,
        quickPlayCount: Int,
        shelfCount: Int,
        stationCount: Int,
        recentSongCount: Int,
        mostPlayedCount: Int,
        maxItems: Int,
        maxSections: Int
    ) -> CarPlayRecentPlan {
        var remainingItems = max(maxItems, 0)
        var remainingSections = max(maxSections, 0)
        let driving = maxItems <= 16

        let showCopy = hasCopyStatus && remainingItems > 0 && remainingSections > 0
        if showCopy {
            remainingItems -= 1
            remainingSections -= 1
        }

        let hasSongs = recentSongCount > 0 || mostPlayedCount > 0
        let songAvailable = recentSongCount > 0 ? recentSongCount : mostPlayedCount

        // Reserve guaranteed room for Recent/Most played songs so stations or quick actions never
        // starve the songs section to 0 when budget permits.
        let wantQuickSection = quickPlayCount > 0
        let wantShelfSection = shelfCount > 0
        let wantRadioSection = stationCount > 0
        let wantSongSection = hasSongs

        var sectionsAfterCopy = 0
        let includeQuick = wantQuickSection && sectionsAfterCopy < remainingSections
        if includeQuick { sectionsAfterCopy += 1 }
        let includeShelf = wantShelfSection && sectionsAfterCopy < remainingSections
        if includeShelf { sectionsAfterCopy += 1 }
        let includeSongs = wantSongSection && sectionsAfterCopy < remainingSections
        if includeSongs { sectionsAfterCopy += 1 }
        let includeRadio = wantRadioSection && sectionsAfterCopy < remainingSections
        if includeRadio { sectionsAfterCopy += 1 }

        // Minimum item reservations for lower sections.
        let minShelves = includeShelf ? min(shelfCount, 2) : 0
        let minRadio = includeRadio ? 1 : 0
        let minSongs = includeSongs ? min(songAvailable, driving ? 3 : 5) : 0

        let quickBudget = includeQuick
            ? min(quickPlayCount, max(min(quickPlayCount, 1), remainingItems - minShelves - minRadio - minSongs))
            : 0
        remainingItems -= quickBudget

        let shelfBudget = includeShelf
            ? min(shelfCount, max(0, min(2, remainingItems - minRadio - minSongs)))
            : 0
        remainingItems -= shelfBudget

        var inlineStations = 0
        var collapseRadio = false
        if includeRadio && remainingItems > 0 {
            let maxRadioItems = max(1, remainingItems - minSongs)
            if driving {
                if stationCount > 1 && (stationCount > 2 || maxRadioItems < stationCount) {
                    collapseRadio = true
                    remainingItems -= 1
                } else {
                    inlineStations = min(stationCount, min(2, maxRadioItems))
                    remainingItems -= inlineStations
                }
            } else {
                let parkedCap = min(6, maxRadioItems)
                if stationCount > parkedCap && parkedCap <= 1 {
                    collapseRadio = true
                    remainingItems -= 1
                } else {
                    inlineStations = min(stationCount, parkedCap)
                    remainingItems -= inlineStations
                }
            }
        }

        let songBudget = includeSongs ? min(songAvailable, max(0, remainingItems)) : 0
        let recentLimit = recentSongCount > 0 ? songBudget : 0
        let mostLimit = recentSongCount > 0 ? 0 : songBudget

        return CarPlayRecentPlan(
            showCopyStatus: showCopy,
            quickPlayLimit: quickBudget,
            shelfLimit: shelfBudget,
            inlineStationLimit: inlineStations,
            collapseStationsIntoSingleRow: collapseRadio,
            recentSongLimit: recentLimit,
            mostPlayedLimit: mostLimit
        )
    }
}

/// The car's lead Quick Play row for the strip's offer: another device's music to continue here,
/// its song as the title and "Continue from {device}" under it. `key` changes only with the
/// offer's kind and listening session, so a song change there never rebuilds the car's list.
public struct CarPlayConnectRow: Sendable, Equatable {
    public var key: String
    public var title: String
    public var detail: String
    public var coverArtId: String?
    public var isOnline: Bool
    public var isRadio: Bool

    public init(key: String, title: String, detail: String, coverArtId: String? = nil, isOnline: Bool = false, isRadio: Bool = false) {
        self.key = key
        self.title = title
        self.detail = detail
        self.coverArtId = coverArtId
        self.isOnline = isOnline
        self.isRadio = isRadio
    }

    /// The row for `offer`, or nil when the offer is not one a car continues from (nothing, a
    /// move in flight, a lost device).
    public static func of(_ offer: ConnectOffer, words: OctoCatalog) -> CarPlayConnectRow? {
        func continueFrom(_ device: String?) -> String {
            let name = (device ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return name.isEmpty ? words.get("connect.last_played_elsewhere") : words.get("connect.continue_from", ["device": name])
        }
        switch offer {
        case .playing(let place), .resume(let place, _, _):
            let detail = continueFrom(place.name)
            let song = (place.current?.title ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return CarPlayConnectRow(key: offer.key, title: song.isEmpty ? detail : song, detail: song.isEmpty ? "" : detail,
                                     coverArtId: place.current?.coverArtId, isOnline: place.current?.kind == ConnectTrackKind.outside,
                                     isRadio: place.current?.kind == ConnectTrackKind.radio)
        case .saved(let saved):
            let detail = continueFrom(resumeSourceName(songId: saved.trackId, recorded: saved.changedBy, others: []))
            let song = saved.title.trimmingCharacters(in: .whitespacesAndNewlines)
            return CarPlayConnectRow(key: offer.key, title: song.isEmpty ? detail : song, detail: song.isEmpty ? "" : detail,
                                     coverArtId: saved.coverArtId)
        case .none, .moving, .lost:
            return nil
        }
    }
}

/// How long after a car connects a Play from it counts as the car's own start, not the person's.
public let carConnectPlayHoldMs: Int64 = 5_000

/// Whether a Play the car sends right after it connects waits: within 5 s of the connection,
/// while music plays on another install, it starts nothing (the car's list offers to continue it).
public func carConnectPlayHolds(msSinceCarConnected: Int64?, musicPlaysElsewhere: Bool) -> Bool {
    guard let since = msSinceCarConnected, since >= 0, since <= carConnectPlayHoldMs else { return false }
    return musicPlaysElsewhere
}

/// Offline-playable playlist summary paired with its locally playable track count.
public struct CarPlayOfflinePlaylist: Sendable, Equatable {
    public var playlist: PlaylistSummary
    public var playableCount: Int

    public init(playlist: PlaylistSummary, playableCount: Int) {
        self.playlist = playlist
        self.playableCount = playableCount
    }
}

/// Filters user playlists for CarPlay offline mode using one batched playlist-members result.
public enum CarPlayOfflinePlaylists {
    public static func filter(
        playlists: [PlaylistSummary],
        members: [PlaylistMember],
        localTrackIds: Set<String>
    ) -> [CarPlayOfflinePlaylist] {
        var counts: [String: Int] = [:]
        for member in members where localTrackIds.contains(member.trackId) {
            counts[member.playlistId, default: 0] += 1
        }
        return playlists.compactMap { list in
            guard let playable = counts[list.id], playable > 0 else { return nil }
            return CarPlayOfflinePlaylist(playlist: list, playableCount: playable)
        }
    }
}
