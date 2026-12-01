import Foundation

/// The releases a server lists for an artist that are outside the library, on shelves by kind, newest first on
/// each. A server that is not Octo marks none, so has none.
public func outsideAlbumShelves(_ albums: [Album], sourceId: String) -> [(group: ReleaseGroup, items: [OnlineAlbum])] {
    let outside = newestFirst(albums.filter(\.isExternal), year: \.year, name: \.name)
    return groupReleases(outside, types: \.releaseTypes, compilation: \.isCompilation)
        .map { ($0.group, $0.items.map { OnlineAlbum($0, sourceId: sourceId) }) }
}

/// An outside shelf's title: its kind, then that it is not in the library ("Albums not in your library").
public func outsideShelfTitle(_ group: ReleaseGroup) -> String { "\(group.title) \(notInLibraryText.lowercased())" }

/// An artist's outside shelves and the server (`user@address`) they came from.
public typealias OutsideShelves = (server: String, shelves: [(group: ReleaseGroup, items: [OnlineAlbum])])

/// The outside shelves an artist page shows after an answer: a real answer from the server signed in now replaces
/// them; a missing one (the server could not be reached), or one from a server left while it was asked, keeps what
/// was shown, but only from the server signed in now.
public func outsideShown(current: OutsideShelves?, answer: OutsideShelves?, server: String?) -> OutsideShelves? {
    if let answer, answer.server == server { return answer }
    guard let current, current.server == server else { return nil }
    return current
}
