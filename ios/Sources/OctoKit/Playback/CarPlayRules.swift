import Foundation

/// What CarPlay's Now Playing screen enables and shows for the current track: Up Next,
/// Album/Artist navigation, Start Radio, shuffle/repeat modes, and the primary heart/download
/// button.
public struct CarPlayNowPlayingState: Sendable, Equatable {
    public var isUpNextEnabled: Bool
    public var isAlbumArtistEnabled: Bool
    public var canStartRadio: Bool
    public var showsPlaybackModes: Bool
    public var primaryAction: NotificationHeart

    public init(isUpNextEnabled: Bool, isAlbumArtistEnabled: Bool, canStartRadio: Bool,
                showsPlaybackModes: Bool, primaryAction: NotificationHeart) {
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
    /// - outside find (`isFind` or `find:...`): Up Next, playback modes, Start Radio, and Download when allowed by `outsideAdd`
    /// - library track: Up Next, Album/Artist when an id exists, Start Radio, playback modes, and Like
    public static func evaluate(
        trackId: String?,
        isFind: Bool = false,
        albumId: String? = nil,
        artistId: String? = nil,
        queueCount: Int,
        liked: Set<String> = [],
        downloads: [String: DownloadState] = [:],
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
        let heart = notificationHeart(trackId, isFind: find, liked: liked, downloads: downloads, add: outsideAdd)
        return CarPlayNowPlayingState(
            isUpNextEnabled: upNext,
            isAlbumArtistEnabled: !find && (hasAlbum || hasArtist),
            canStartRadio: true,
            showsPlaybackModes: true,
            primaryAction: heart)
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
