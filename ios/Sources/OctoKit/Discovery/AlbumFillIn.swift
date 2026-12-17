// An album's songs filling in while its page is open. An Octo server answers an album page at once
// with the library's songs and marks the answer octoFillInPending while it looks up the songs the
// library lacks. The page says so, holds the missing songs' places, asks again on a widening
// schedule, tops up a queue still playing the album when they come, and says so quietly when they
// did not come in time. The same rules as the Kotlin apps' AlbumFillIn.kt.
import Foundation
import OctoWords

/// The waits before each further ask while an album is still filling in: sooner at first, about
/// 15 s in all.
public let albumFillInWaits: [Duration] = [.milliseconds(1_500), .milliseconds(2_000), .milliseconds(3_000),
                                           .milliseconds(4_000), .milliseconds(5_000)]

/// At most this many places held for songs still to come on one album page.
public let albumFillInMostWaiting = 50

/// A jump in track numbers wider than this is a tagging quirk, not songs to wait for.
public let albumFillInWidestGap = 20

/// Where an album page's fill-in stands.
public enum AlbumFillInPhase: Sendable, Equatable {
    /// Nothing to say: the songs came, none were missing, or the server does not fill in.
    case settled
    /// Octo is still finding the songs the library lacks.
    case finding
    /// Still finding them when the asks ran out or one failed.
    case gaveUp
}

/// The quiet line under an album's details for `phase`, or nil for none.
public func albumFillInLine(_ phase: AlbumFillInPhase) -> String? {
    switch phase {
    case .settled: nil
    case .finding: OctoStrings.t("album.fill_in_finding")
    case .gaveUp: OctoStrings.t("album.fill_in_gave_up")
    }
}

/// What VoiceOver says for the place held for track `track` while it is found.
public func albumFillInSlotSpoken(_ track: Int) -> String {
    OctoStrings.t("album.fill_in_slot", ["number": String(track)])
}

/// Whether an album page asks its server for the songs the library lacks: always, an album with
/// none of its songs in the library included (one opened from search), unless the library holds
/// more of it than the page holds whole (`most`).
public func asksAlbumFillIn(librarySongs: Int, most: Int = .max) -> Bool {
    librarySongs >= 0 && librarySongs <= most
}

/// Asks for an album's listing and, while the server marks it still filling in, asks again after
/// each of `waits`. Each answer is handed to `show`; `phase` hears `.finding` while the answer shown
/// is still filling in, `.settled` once one is not, and `.gaveUp` when the waits run out or an ask
/// fails (nil) while still filling in. A first ask that fails shows nothing and says nothing.
/// Cancellation stops at once without replacing what was already shown.
public func pollAlbumFillIn<Answer>(
    waits: [Duration] = albumFillInWaits,
    isolation: isolated (any Actor)? = #isolation,
    pending: (Answer) -> Bool,
    wait: (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
    ask: () async -> Answer?,
    show: (Answer) -> Void,
    phase: (AlbumFillInPhase) -> Void = { _ in }
) async {
    guard !Task.isCancelled, let first = await ask(), !Task.isCancelled else { return }
    show(first)
    guard pending(first) else {
        phase(.settled)
        return
    }
    phase(.finding)
    for gap in waits {
        do { try await wait(gap) } catch { return }
        guard !Task.isCancelled else { return }
        guard let next = await ask() else { break }
        guard !Task.isCancelled else { return }
        show(next)
        if !pending(next) {
            phase(.settled)
            return
        }
    }
    phase(.gaveUp)
}

/// One row of an album page while it fills in: a song shown, or the place of one still to come.
public enum AlbumSlot<Item> {
    case held(Item)
    case waiting(disc: Int, track: Int)
}

extension AlbumSlot: Equatable where Item: Equatable {}

/// An album's rows while it fills in: its `songs` in album order, with a place held at each missing
/// track number (a jump wider than `albumFillInWidestGap` is left alone), and places at the end up
/// to `listed`, the song count its listing names. Places only go between numbered songs when at
/// least half the songs carry a number; at most `albumFillInMostWaiting` are held.
public func albumSlots<Item>(_ songs: [Item], listed: Int, disc: (Item) -> Int?, track: (Item) -> Int?) -> [AlbumSlot<Item>] {
    let numbered = !songs.isEmpty && songs.filter { (track($0) ?? 0) > 0 }.count * 2 >= songs.count
    var slots: [AlbumSlot<Item>] = []
    slots.reserveCapacity(max(songs.count, listed))
    var budget = albumFillInMostWaiting
    var onDisc: Int?
    var next = 1
    for song in songs {
        let d = disc(song) ?? 1
        if d != onDisc {
            onDisc = d
            next = 1
        }
        if numbered, let n = track(song), n > 0 {
            let gap = n - next
            if gap >= 1 && gap <= min(albumFillInWidestGap, budget) {
                for missing in next..<n { slots.append(.waiting(disc: d, track: missing)) }
                budget -= gap
            }
            next = max(next, n + 1)
        } else if !numbered {
            next += 1
        }
        slots.append(.held(song))
    }
    let tail = min(listed - slots.count, budget)
    if tail > 0 {
        for extra in 0..<tail { slots.append(.waiting(disc: onDisc ?? 1, track: next + extra)) }
    }
    return slots
}

/// The places in an album's slots by the song row they sit beside, each by track number: `after`
/// row i for places that follow a song on the same disc, `before` row i for places that open the
/// album or a disc. A place after a row keeps its spot when its song arrives as a row of its own,
/// so a list that draws them there moves nothing under the finger.
public struct SlotPlaces: Equatable, Sendable {
    public var before: [Int: [Int]] = [:]
    public var after: [Int: [Int]] = [:]

    public init(before: [Int: [Int]] = [:], after: [Int: [Int]] = [:]) {
        self.before = before
        self.after = after
    }

    public var isEmpty: Bool { before.isEmpty && after.isEmpty }
}

public func slotPlaces<Item>(_ slots: [AlbumSlot<Item>], disc: (Item) -> Int?) -> SlotPlaces {
    var places = SlotPlaces()
    var row = -1
    var onDisc: Int?
    var opening: [Int] = []
    for slot in slots {
        switch slot {
        case .held(let song):
            row += 1
            if !opening.isEmpty {
                places.before[row] = opening
                opening = []
            }
            onDisc = disc(song) ?? 1
        case .waiting(let slotDisc, let track):
            if row >= 0 && slotDisc == onDisc {
                places.after[row, default: []].append(track)
            } else {
                opening.append(track)
            }
        }
    }
    if !opening.isEmpty && row >= 0 { places.after[row, default: []].append(contentsOf: opening) }
    return places
}

/// Songs to put into the queue right after the entry playing song `after`.
public struct QueueTopUp<Item> {
    public let after: String
    public let songs: [Item]

    public init(after: String, songs: [Item]) {
        self.after = after
        self.songs = songs
    }
}

extension QueueTopUp: Equatable where Item: Equatable {}

/// Whether the queue still plays what an album page showed (`shown`, by id): the song on now
/// (`current`) is one of them and every one of them is still queued (`queued`).
public func stillPlayingFromAlbum(shown: [String], queued: [String], current: String?) -> Bool {
    guard let current, !shown.isEmpty, shown.contains(current) else { return false }
    let held = Set(queued)
    return shown.allSatisfy(held.contains)
}

/// Where the songs an album's fill-in brought go in a queue still playing it. `album` is the album
/// now, in album order; `queued` every song the queue holds; `current` the song on now and
/// `upcoming` those still to come, in the order they play. Songs already queued stay as they are.
///
/// In order, each new song goes right after the album song before it, in album order, as long as
/// that one is still to come or on now; songs whose place is in the part already heard are left
/// out. Songs that open the album, before any song the queue holds, were never heard while the song
/// on now is the first of the album the queue holds: then they go right after it, ahead of any
/// others placed there. Shuffled, each
/// new song goes right after the song on now or one still to come, picked by
/// `pick` (given how many there are to pick from).
public func albumQueueTopUp<Item>(
    _ album: [Item],
    id: (Item) -> String,
    queued: Set<String>,
    current: String,
    upcoming: [String],
    shuffled: Bool,
    pick: (Int) -> Int = { Int.random(in: 0..<$0) }
) -> [QueueTopUp<Item>] {
    let spots = [current] + upcoming
    if shuffled {
        return album.filter { !queued.contains(id($0)) }.map { song in
            QueueTopUp(after: spots[min(max(pick(spots.count), 0), spots.count - 1)], songs: [song])
        }
    }
    let live = Set(spots)
    var runs: [QueueTopUp<Item>] = []
    var opening: [Item] = []
    var firstQueued: String?
    var anchor: String?
    var run: [Item] = []
    func close() {
        if let anchor, !run.isEmpty { runs.append(QueueTopUp(after: anchor, songs: run)) }
        run = []
    }
    for song in album {
        let songId = id(song)
        if queued.contains(songId) {
            close()
            if firstQueued == nil { firstQueued = songId }
            anchor = live.contains(songId) ? songId : nil
        } else if firstQueued == nil {
            opening.append(song)
        } else if anchor != nil {
            run.append(song)
        }
    }
    close()
    guard !opening.isEmpty, firstQueued == current else { return runs }
    guard let onNow = runs.firstIndex(where: { $0.after == current }) else {
        return [QueueTopUp(after: current, songs: opening)] + runs
    }
    runs[onNow] = QueueTopUp(after: current, songs: opening + runs[onNow].songs)
    return runs
}
