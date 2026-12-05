import Foundation

/// What the player's wash is made from: the loop's first frame while a tall loop plays full
/// screen (with the song's cover to fall back on), else the song's cover.
public enum WashSource: Sendable, Equatable {
    case cover(String?)
    case poster(String, cover: String?)

    /// The cover to use when there is no poster, or it cannot be had.
    public var fallback: String? {
        switch self {
        case .cover(let id): id
        case .poster(_, let cover): cover
        }
    }
}

public func washSource(coverId: String?, loopPoster: String?) -> WashSource {
    if let loopPoster, !loopPoster.trimmingCharacters(in: .whitespaces).isEmpty { return .poster(loopPoster, cover: coverId) }
    return .cover(coverId)
}
