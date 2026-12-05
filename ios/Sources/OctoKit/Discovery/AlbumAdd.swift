/// What stands inside the download ring at each step.
public enum RingGlyph: Sendable, Equatable { case plus, search, arrow, wave, library, check, alert }

public func ringGlyph(_ phase: DownloadPhase) -> RingGlyph {
    switch phase {
    case .none, .waiting: .plus
    case .searching: .search
    case .downloading: .arrow
    case .checking: .wave
    case .adding: .library
    case .done: .check
    case .failed: .alert
    }
}

/// The SF Symbol for a glyph; the plus and the check are drawn, the alert is its own view.
public func ringSymbol(_ glyph: RingGlyph) -> String? {
    switch glyph {
    case .search: "magnifyingglass"
    case .arrow: "arrow.down"
    case .wave: "waveform"
    case .library: "square.stack"
    default: nil
    }
}

/// How long the check's moment lasts from when it starts drawing: the draw, the glow's rise and
/// hold, and its fade. What takes the check's place waits this long.
public let checkMomentMs = 1_500

/// How many of an album's songs its card waits for: the finds this run's add asked for, else the
/// album's last ask in the rows, else its songs less those the library holds, at least one (a card
/// only stands for an album with some). An empty `expected` is an album whose songs were all owned
/// already, which reads Done.
public func albumMissing(expected: Set<String>?, lastAsk: Set<String>?, songCount: Int, ownedCount: Int?) -> Int {
    expected?.count ?? lastAsk?.count ?? albumMissing(songCount: songCount, ownedCount: ownedCount)
}

public func albumMissing(songCount: Int, ownedCount: Int?) -> Int { max(1, songCount - (ownedCount ?? 0)) }

/// The finds an album's add asks for, from the album's songs: those not in the library and not
/// already arrived (`arrived` answers by server id). Nil when the album lists no songs, so it is
/// not asked for at all.
public func albumWalk(_ songs: [Song], arrived: (String) -> Bool) -> Set<String>? {
    guard !songs.isEmpty else { return nil }
    return Set(songs.filter { $0.isExternal && !arrived($0.id) }.map(\.id))
}

/// Each album's last ask in the rows asked for: of the groups of its rows asked for at one moment,
/// the newest with two or more. One song asked alone (from search, say) is that song's ask, not
/// the album's, even when it came after the album's.
public func albumLastAsks(_ rows: [FindSong]) -> [String: Set<String>] {
    var byAlbum: [String: [Int64: Set<String>]] = [:]
    for row in rows where row.requestedAt > 0 {
        guard let album = row.albumId, !album.isEmpty else { continue }
        byAlbum[album, default: [:]][row.requestedAt, default: []].insert(row.id)
    }
    var out: [String: Set<String>] = [:]
    for (album, groups) in byAlbum {
        if let newest = groups.filter({ $0.value.count >= 2 }).max(by: { $0.key < $1.key }) { out[album] = newest.value }
    }
    return out
}

/// The one step an album's add is on, from the steps of the songs asked for from it: the slowest
/// step any song still on its way is on, with the fill the whole album's. Until as many songs are
/// asked for as it lacks, it waits while `asking`, else it is not asked. A failed song fails the
/// album only once no other is still on its way.
public func albumAddPhase(missing: Int, asked: [DownloadPhase], asking: Bool) -> DownloadPhase {
    let live = asked.filter { $0 != .none }
    if live.count < missing { return asking ? .waiting : .none }
    let open = live.filter { phase in
        if case .failed = phase { return false }
        return phase != .done
    }
    if open.isEmpty {
        return live.first(where: { if case .failed = $0 { true } else { false } }) ?? .done
    }
    if open.allSatisfy({ $0 == .adding }) { return .adding }
    if open.allSatisfy({ $0 == .checking || $0 == .adding }) { return .checking }
    let started = live.contains { phase in
        if case .downloading = phase { return true }
        return phase == .checking || phase == .adding || phase == .done
    }
    if started { return .downloading(albumFraction(live)) }
    if open.contains(.searching) { return .searching }
    return .waiting
}

/// How far a whole album has got: each song's share, a song past downloading whole, one waiting
/// or searching nothing. Nil while no song says how far.
public func albumFraction(_ phases: [DownloadPhase]) -> Double? {
    var known = false
    var sum = 0.0
    for phase in phases {
        switch phase {
        case .downloading(let progress?):
            known = true
            sum += min(1, max(0, progress))
        case .checking, .adding, .done:
            known = true
            sum += 1
        default:
            break
        }
    }
    return known && !phases.isEmpty ? sum / Double(phases.count) : nil
}

/// Whether an album card's button shows: until the album is in the library, then for the check's
/// moment when it arrives while shown (`held` once that is over). One already in when first
/// drawn shows none.
public func albumButtonShows(done: Bool, doneAtFirst: Bool, held: Bool) -> Bool { !done || (!doneAtFirst && !held) }

/// An album's songs asked for: those its add asked for here, joined by every find asked for that
/// names the album.
public func albumFinds(_ rows: [FindSong], walked: [String: Set<String>]) -> [String: Set<String>] {
    var out = walked
    for row in rows where row.requestedAt > 0 {
        guard let album = row.albumId, !album.isEmpty else { continue }
        out[album, default: []].insert(row.id)
    }
    return out
}
