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
