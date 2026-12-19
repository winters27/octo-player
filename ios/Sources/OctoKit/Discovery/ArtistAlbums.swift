// An artist's albums filling in while their page is open. An Octo server answers at once with the
// albums it has ready and marks the answer while it is still finding more: `followAlbums` asks it
// again until the list is whole, and `joinShelves` takes the longer list in without moving
// anything on screen. The same rules as the Kotlin apps' ArtistAlbums.kt, with the same tests.
import Foundation

public struct AlbumFollowing: Sendable {
    public var tries: Int
    var gap: Duration
    var longestGaps: Int

    public init(tries: Int = 8, gap: Duration = .milliseconds(1_500), longestGaps: Int = 3) {
        self.tries = tries
        self.gap = gap
        self.longestGaps = longestGaps
    }

    public func gapBefore(_ ask: Int) -> Duration { gap * min(ask, longestGaps) }
}

public func followAlbums<Answer>(
    _ first: Answer, moreComing: (Answer) -> Bool, following: AlbumFollowing = AlbumFollowing(),
    isolation: isolated (any Actor)? = #isolation,
    wait: (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
    ask: () async -> Answer?, show: (Answer) -> Void
) async {
    var latest = first
    for asked in 1...following.tries {
        guard moreComing(latest) else { return }
        do { try await wait(following.gapBefore(asked)) } catch { return }
        guard !Task.isCancelled, let answer = await ask(), !Task.isCancelled else { return }
        latest = answer
        show(answer)
    }
}

public struct ShelvesSeen<Shelf: Hashable> {
    public var before: Bool
    public var cards: [Shelf: Range<Int>]
    public var after: Bool
    public var scrolls: Bool

    public init(before: Bool = true, cards: [Shelf: Range<Int>] = [:], after: Bool = false, scrolls: Bool = true) {
        self.before = before
        self.cards = cards
        self.after = after
        self.scrolls = scrolls
    }
}

/// Where a shelf's cards are against the screen, from its grid's frame. `titleRoom` is the height of
/// the title above the grid. Rows are counted at their average height, so a row more on each side counts as on
/// screen: a card with a line more than the others never throws the count off.
public enum ShelfSight: Hashable, Sendable {
    case below
    case seen(Range<Int>)
    case above

    public init(top: Double, bottom: Double, screen: ClosedRange<Double>, cards: Int, columns: Int, spacing: Double, titleRoom: Double) {
        if top - titleRoom >= screen.upperBound {
            self = .below
        } else if bottom <= screen.lowerBound {
            self = .above
        } else {
            let rows = max(1, (cards + columns - 1) / max(1, columns))
            let rowHeight = max(1, (bottom - top + spacing) / Double(rows))
            let rowsStarted = Int(((screen.upperBound - top) / rowHeight).rounded(.up))
            let rowsPassed = Int(((screen.lowerBound - top) / rowHeight).rounded(.down))
            let endRow = rowsStarted <= 0 ? 0 : min(rows, rowsStarted + 1)
            let firstRow = min(endRow, max(0, rowsPassed - 1))
            self = .seen(min(firstRow * max(1, columns), cards)..<min(endRow * max(1, columns), cards))
        }
    }
}

public func shelvesSeen<Shelf: Hashable>(_ sights: [Shelf: ShelfSight], order: [Shelf], after: Bool, scrolls: Bool) -> ShelvesSeen<Shelf> {
    var seen = ShelvesSeen<Shelf>(after: after, scrolls: scrolls)
    for shelf in order {
        if case .seen(let cards) = sights[shelf] { seen.cards[shelf] = cards }
    }
    return seen
}

/// `mayJoinAbove` is how many cards may join above what is on screen, for a list that keeps its place
/// when they do. SwiftUI's lists do not promise to, so here they wait until their shelf is reached.
public func joinShelves<Shelf: Hashable, Album>(
    shown: [(group: Shelf, items: [Album])], fresh: [(group: Shelf, items: [Album])], seen: ShelvesSeen<Shelf>,
    id: (Album) -> String, name: (Album) -> String, mayJoinAbove: Int = 0
) -> [(group: Shelf, items: [Album])] {
    let order = shelfOrder(shown: shown.map(\.group), fresh: fresh.map(\.group))
    let seenPlaces = order.indices.filter { seen.cards[order[$0]] != nil }
    var roomAbove = mayJoinAbove
    return order.enumerated().compactMap { at, shelf in
        let old = shown.first { $0.group == shelf }?.items ?? []
        let new = fresh.first { $0.group == shelf }?.items ?? []
        let earlierSeen = seen.before || seenPlaces.contains { $0 < at }
        let laterSeen = seen.after || seenPlaces.contains { $0 > at }
        func staysPut() -> [Album] { old.map { album in new.first { id($0) == id(album) } ?? album } }
        let items: [Album]
        if old.map(id) == new.map(id) {
            items = new
        } else if let onScreen = seen.cards[shelf] {
            let joined = joinAround(old, new, onScreen: onScreen, id: id, name: name)
            items = joined.flatMap { $0.count == old.count || !laterSeen || !seen.scrolls ? $0 : nil } ?? staysPut()
        } else if !laterSeen {
            items = new
        } else if earlierSeen {
            items = seen.scrolls ? staysPut() : new
        } else {
            let added = max(new.count - old.count, 0)
            if added <= roomAbove {
                roomAbove -= added
                items = new
            } else {
                items = staysPut()
            }
        }
        return items.isEmpty ? nil : (shelf, items)
    }
}

private func shelfOrder<Shelf: Hashable>(shown: [Shelf], fresh: [Shelf]) -> [Shelf] {
    var order = fresh
    for (at, shelf) in shown.enumerated() where !order.contains(shelf) {
        let place = at == 0 ? 0 : (order.firstIndex(of: shown[at - 1]) ?? -1) + 1
        order.insert(shelf, at: place)
    }
    return order
}

private func joinAround<Album>(_ old: [Album], _ new: [Album], onScreen: Range<Int>, id: (Album) -> String, name: (Album) -> String) -> [Album]? {
    let place = onScreen.clamped(to: 0..<old.count)
    guard !place.isEmpty else { return new }
    let newById = Dictionary(new.map { (id($0), $0) }, uniquingKeysWith: { first, _ in first })
    let oldIds = Set(old.map(id))
    var used = Set<String>()
    let kept = old[place].map { album in
        let now = newById[id(album)]
            ?? new.first { !oldIds.contains(id($0)) && !used.contains(id($0)) && name($0).lowercased() == name(album).lowercased() }
            ?? album
        used.insert(id(now))
        return now
    }
    let rest = new.filter { !used.contains(id($0)) }
    guard rest.count >= place.lowerBound else { return nil }
    return Array(rest.prefix(place.lowerBound)) + kept + Array(rest.dropFirst(place.lowerBound))
}

public func sameAlbums<Shelf: Hashable, Album>(
    _ a: [(group: Shelf, items: [Album])], _ b: [(group: Shelf, items: [Album])], id: (Album) -> String
) -> Bool {
    a.count == b.count && zip(a, b).allSatisfy { $0.group == $1.group && $0.items.map(id) == $1.items.map(id) }
}
