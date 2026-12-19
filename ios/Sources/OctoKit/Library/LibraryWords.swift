import Foundation
import OctoWords

// The words and small rules the library pages share.

/// "1,234" whatever the phone's language: the comma grouping the other apps write.
public func grouped(_ count: Int) -> String { SettingsSummaries.grouped(count) }

/// "1 song" or "1,234 songs" (with CLDR plural forms and locale thousands grouping).
public func countText(_ count: Int, _ one: String, _ many: String) -> String {
    let key: String? = switch one {
    case "song": "count.songs"
    case "track": "count.tracks"
    case "album": "count.albums"
    case "artist": "count.artists"
    case "playlist": "count.playlists"
    case "genre": "count.genres"
    case "folder": "count.folders"
    case "station": "count.stations"
    case "disc": "count.discs"
    case "day": "count.days"
    case "filter": "count.filters"
    default: nil
    }
    if let key { return OctoStrings.pGrouped(key, count: count) }
    return SettingsSummaries.count(count, one: one, many: many)
}

/// A song's length as a row shows it, like 3:45. Nothing when it is not known, rather than 0:00.
public func rowLength(_ durationMs: Int64) -> String? { durationMs >= 1_000 ? asClock(Int(durationMs / 1_000)) : nil }

/// The widest length the row's length column is sized for: anything under an hour.
public let lengthSlotSample = "00:00"

/// Whether an album's rows start with track numbers: when at least half its songs carry one. Any
/// other shows their covers, as the Songs page does, rather than a mostly empty column.
public func hasTrackNumbers(_ trackNumbers: [Int?]) -> Bool {
    !trackNumbers.isEmpty && trackNumbers.filter { ($0 ?? 0) > 0 }.count * 2 >= trackNumbers.count
}

/// The album a row names. A song found online often has its own title for an album, which says
/// nothing new, so that is left off.
public func rowAlbum(title: String, album: String, find: Bool) -> String {
    rowAlbum(Song(id: "", title: title, album: album, isExternal: find))
}

/// "Artist • Album" under a song's title.
public func songSubtitle(title: String, artist: String, album: String, find: Bool) -> String {
    songSubtitle(Song(id: "", title: title, artist: artist, album: album, isExternal: find))
}

/// "120 of 2,835 songs", for a filtered list.
public func filteredCount(shown: Int, all: Int) -> String {
    "\(grouped(shown)) of \(grouped(all)) \(all == 1 ? "song" : "songs")"
}

/// Which way the sort button's arrow points, in degrees: the up arrow as drawn for ascending,
/// turned half round for descending.
public func sortArrowTurn(descending: Bool) -> Double { descending ? 180 : 0 }

/// Whether a page title, at its whole one-line width, fits beside its buttons on a line `width`
/// wide.
public func titleFitsBeside(titleWidth: Double, buttonsWidth: Double, width: Double) -> Bool {
    titleWidth + buttonsWidth <= width
}

/// The button for the phone's music, worded for whether the system still asks.
public func accessButtonLabel(deniedForever: Bool) -> String { deniedForever ? "Open settings" : "Allow access" }

// MARK: Deleting from disk

public let deleteFromDiskWords = "Delete from disk"
public let recentlyRemovedWords = "Recently removed"
public let putBackWords = "Put back"
public let lookUpTagsWords = "Look up tags"
public let undoLastChangeWords = "Undo the last change"

/// What the question names: the song's title for one, "3 songs" for more.
public func deleteNames(_ titles: [String]) -> String {
    titles.count == 1 ? titles[0] : countText(titles.count, "song", "songs")
}

/// The question before songs leave the server's disk.
public func deleteTitle(_ count: Int) -> String {
    count == 1 ? "Delete this song from disk?" : "Delete \(countText(count, "song", "songs")) from disk?"
}

/// What deleting does, for `names`. The server keeps the file in its trash for `keepDays` (0 is
/// until someone clears it).
public func deleteBody(_ names: String, keepDays: Int) -> String {
    let kept = keepDays > 0 ? "for \(countText(keepDays, "day", "days"))" : "until someone clears it"
    return "This takes \(names) off the server's disk and out of your library. The server keeps the file in its trash \(kept), "
        + "so you can put it back from Library health. Octo will not download it again by itself."
}

/// The line after a delete.
public func deletedLine(_ count: Int, title: String?) -> String {
    if count == 1, let title { return "Deleted \(title) from disk." }
    return "Deleted \(countText(count, "song", "songs")) from disk."
}

/// What Recently removed says about a song whose file another copy replaced.
public func replacedText(was: String?, now: String?) -> String {
    var parts: [String] = []
    if let was = was?.trimmingCharacters(in: .whitespaces), !was.isEmpty { parts.append("was \(was)") }
    if let now = now?.trimmingCharacters(in: .whitespaces), !now.isEmpty { parts.append("now \(now)") }
    return parts.isEmpty ? "Replaced by another copy" : "Replaced: \(parts.joined(separator: ", "))"
}

/// What a screen reader says for that line.
public func replacedSpoken(was: String?, now: String?) -> String {
    let text = replacedText(was: was, now: now)
    return text.hasPrefix("Replaced: ") ? "Replaced by another copy. Yours " + text.dropFirst("Replaced: ".count) : text
}

/// One song's time left in the trash, from the server's "goneAt", counted from `nowMillis`.
public func goneText(goneAtMillis: Int64?, nowMillis: Int64) -> String {
    guard let goneAtMillis else { return "Kept until someone clears the trash" }
    let days = max(0, (goneAtMillis - nowMillis) / 86_400_000)
    switch days {
    case 0: return "Deleted for good today"
    case 1: return "Deleted for good tomorrow"
    default: return "Deleted for good in \(days) days"
    }
}

/// When the server deletes a song for good, from its "goneAt", or nil when it keeps it until
/// someone clears the trash or did not say.
public func goneAtMillis(_ text: String?) -> Int64? {
    guard let text, !text.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
    let parser = ISO8601DateFormatter()
    parser.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    if let date = parser.date(from: text) { return Int64(date.timeIntervalSince1970 * 1_000) }
    parser.formatOptions = [.withInternetDateTime]
    return parser.date(from: text).map { Int64($0.timeIntervalSince1970 * 1_000) }
}

/// How long the server keeps a deleted song, in a sentence.
public func keepsFor(_ keepDays: Int) -> String {
    keepDays > 0 ? "The server keeps a song deleted from disk for \(countText(keepDays, "day", "days")), then deletes it for good."
        : "The server keeps a song deleted from disk until someone clears its trash."
}

// MARK: Album page

/// The album's genre: the one most of its songs have, compared ignoring case, the first to
/// appear when two tie, written as first seen. Nothing when no song has one.
public func albumGenre(_ genres: [String]) -> String? {
    var counts: [String: (first: String, count: Int, order: Int)] = [:]
    for (order, genre) in genres.enumerated() where !genre.trimmingCharacters(in: .whitespaces).isEmpty {
        let key = genre.lowercased()
        if let seen = counts[key] {
            counts[key] = (seen.first, seen.count + 1, seen.order)
        } else {
            counts[key] = (genre, 1, order)
        }
    }
    return counts.values.max { a, b in a.count != b.count ? a.count < b.count : a.order > b.order }?.first
}

/// The average of the ratings its songs have, leaving out songs with none. Nothing when no song
/// is rated.
public func averageRating(_ ratings: [Int]) -> Double? {
    let rated = ratings.filter { (1...5).contains($0) }
    return rated.isEmpty ? nil : Double(rated.reduce(0, +)) / Double(rated.count)
}

/// Stars to one place, dropping a whole number's ".0": "4.3", "4".
public func starsText(_ average: Double) -> String {
    let rounded = (average * 10).rounded() / 10
    return rounded.truncatingRemainder(dividingBy: 1) == 0 ? String(Int(rounded)) : String(format: "%.1f", rounded)
}

/// What a screen reader says for the average.
public func averageRatingSpoken(_ average: Double) -> String {
    let stars = starsText(average)
    return "Songs rated \(stars) \(stars == "1" ? "star" : "stars") on average"
}

/// What the album's download button says: what is left to do, if anything. On a page that also
/// lists songs outside the library (`outside`), it counts the songs it saves, so it never says the
/// whole album is on the phone. Once the rest is done, songs that could not download (`failed`) are
/// offered again, never left as "Downloading".
public func albumDownloadLabel(songs: Int, held: Int, done: Int, outside: Int = 0, failed: Int = 0) -> String {
    if albumDownloadRetries(songs: songs, held: held, done: done, failed: failed) {
        return OctoStrings.p("keep.retry", count: failed)
    }
    let count = songs == 1 ? "1 song" : "\(songs) songs"
    if outside <= 0 {
        if held < songs { return "Download album" }
        if done < songs { return "Downloading" }
        return "Downloaded"
    }
    if held < songs { return "Download \(count) to this phone" }
    if done < songs { return "Downloading" }
    return "\(count) downloaded"
}

/// Whether every download the album asked for has ended, some of them without the song: its button
/// then offers those again.
public func albumDownloadRetries(songs: Int, held: Int, done: Int, failed: Int) -> Bool {
    failed > 0 && held >= songs && done + failed >= held
}

/// "<in library> of <songs> in your library", when some but not all songs are in it.
public func albumLibraryNote(inLibrary: Int, songs: Int) -> String? {
    inLibrary > 0 && inLibrary < songs ? "\(inLibrary) of \(songs) in your library" : nil
}

/// The add action's words on an album page with songs it lacks.
public func addMissingLabel(missing: Int) -> String {
    missing == 1 ? "Add the missing song" : "Add the \(missing) missing songs"
}

// MARK: Favorites

/// The parts of the Favorites page, in the order they show.
public enum FavoriteSegment: String, CaseIterable, Sendable, Codable {
    case songs = "Songs", albums = "Albums", artists = "Artists"

    public var label: String {
        switch self {
        case .songs: OctoStrings.t("library.songs")
        case .albums: OctoStrings.t("library.albums")
        case .artists: OctoStrings.t("library.artists")
        }
    }
}

/// Which part the page opens on, once all three are read: liked songs when there are any,
/// otherwise the first part that has something; Songs when nothing does.
public func firstSegment(songs: Int, albums: Int, artists: Int) -> FavoriteSegment {
    if songs > 0 { return .songs }
    if albums > 0 { return .albums }
    if artists > 0 { return .artists }
    return .songs
}

// MARK: Downloads on the phone

/// A size in the units people read: "850 KB", "12.4 MB", "3.1 GB".
public func sizeLabel(_ bytes: Int64) -> String { SettingsWords.sizeLabel(bytes) }

/// Which rule keeps a download that was not asked for by hand, if one does. Reasons are
/// "manual", "liked" and "playlist:<id>".
public func keptBy(_ reasons: Set<String>, playlistNames: [String: String]) -> String? {
    if reasons.contains("manual") { return nil }
    let liked = reasons.contains("liked")
    let playlists = Set(reasons.compactMap { reason -> String? in
        guard reason.hasPrefix("playlist:") else { return nil }
        return String(reason.dropFirst("playlist:".count))
    })
    let named = playlists.compactMap { playlistNames[$0] }
        .sorted { $0.caseInsensitiveCompare($1) == .orderedAscending }
    let unnamed = playlists.count - named.count
    let labels = (liked ? [OctoStrings.t("library.liked_songs")] : []) + named
    guard let first = labels.first else {
        if unnamed == 0 { return nil }
        return unnamed == 1 ? OctoStrings.t("downloads.kept_with_a_playlist") : OctoStrings.p("downloads.kept_with_playlists", count: unnamed)
    }
    let rest = labels.count + unnamed - 1
    if rest == 0 { return OctoStrings.t("downloads.kept_with", ["name": first]) }
    if rest == 1 && labels.count == 2 && labels[0] != labels[1] {
        return OctoStrings.t("downloads.kept_with_two", ["first": first, "second": labels[1]])
    }
    if rest == 1 && liked { return OctoStrings.t("downloads.kept_with_and_a_playlist", ["name": first]) }
    return OctoStrings.p(liked ? "downloads.kept_with_more" : "downloads.kept_with_more_other", count: rest, ["name": first])
}

/// The line under a download: where it is, or why it is kept.
public func downloadDetail(_ state: DownloadStatus, progress: Double, sizeBytes: Int64, reasons: Set<String>,
                           playlistNames: [String: String]) -> String {
    switch state {
    case .queued: return OctoStrings.t("downloads.waiting")
    case .downloading: return OctoStrings.t("downloads.progress", ["percent": String(Int((progress * 100).rounded()))])
    case .failed: return OctoStrings.t("downloads.failed_retry")
    case .done: return [sizeLabel(sizeBytes), keptBy(reasons, playlistNames: playlistNames)].compactMap { $0 }.joined(separator: " · ")
    }
}

/// How many distinct songs a list has that can be on the phone (`total`), how many of those are
/// only on a server, how many of those have a finished download, and how many have only a download
/// that gave up (`failed`). A song twice counts once.
public struct KeepCounts: Equatable, Sendable {
    public let serverOnly: Int
    public let done: Int
    public let total: Int
    public let failed: Int
    public var onPhone: Int { total - serverOnly + done }
    public var onTheirWay: Int { max(0, serverOnly - done - failed) }

    public init(serverOnly: Int, done: Int, total: Int? = nil, failed: Int = 0) {
        self.serverOnly = serverOnly
        self.done = done
        self.total = total ?? serverOnly
        self.failed = failed
    }

    /// Counts a list's songs, found-online ones left out.
    public init(tracks: [(id: String, onPhone: Bool, isFound: Bool)], isDone: (String) -> Bool,
                isFailed: (String) -> Bool = { _ in false }) {
        var seen = Set<String>()
        var serverOnly = 0
        var done = 0
        var failed = 0
        for track in tracks where !track.isFound && seen.insert(track.id).inserted {
            guard !track.onPhone else { continue }
            serverOnly += 1
            if isDone(track.id) {
                done += 1
            } else if isFailed(track.id) {
                failed += 1
            }
        }
        self.init(serverOnly: serverOnly, done: done, total: seen.count, failed: failed)
    }
}

/// The line under a switched-on keep rule: how many of its songs are on the phone, local files and
/// downloads alike, out of every song it can keep there, and how many could not download, so a
/// count that stops short says why.
public func keptSummary(_ counts: KeepCounts) -> String {
    if counts.total == 0 { return OctoStrings.t("keep.no_songs") }
    if counts.serverOnly == 0 { return OctoStrings.t("keep.all_local") }
    if counts.done >= counts.serverOnly { return OctoStrings.p("keep.all_on_phone", count: counts.total) }
    let some = OctoStrings.t("keep.some_on_phone", ["on": String(counts.onPhone), "total": String(counts.total)])
    return [some, keepFailedNote(counts)].compactMap { $0 }.joined(separator: ". ")
}

/// How many songs could not download, or nil.
public func keepFailedNote(_ counts: KeepCounts) -> String? {
    counts.failed > 0 ? OctoStrings.p("keep.failed", count: counts.failed) : nil
}

/// The Keep downloaded switch's name.
public var keepDownloadedTitle: String { OctoStrings.t("playlist.keep_downloaded") }

/// What an off Keep downloaded switch does, with how many songs are already on the phone (downloaded
/// through another playlist, say) when any are.
public var keepDownloadedOff: String { OctoStrings.t("keep.off_help") }

/// The line under a Keep downloaded switch.
public func keepDetail(checked: Bool, _ counts: KeepCounts) -> String {
    if checked { return keptSummary(counts) }
    if counts.serverOnly == 0 || counts.onPhone == 0 { return keepDownloadedOff }
    if counts.done >= counts.serverOnly { return OctoStrings.p("keep.off_all_there", count: counts.total) }
    return OctoStrings.t("keep.off_some_there", ["on": String(counts.onPhone), "total": String(counts.total)])
}

/// Whether a playlist's More menu offers a plain Download: only while it is not kept (Keep
/// downloaded already fetches everything) and some of its songs are not on the phone yet. One that
/// only failed is offered too, and Download tries it again.
public func offersDownload(kept: Bool, _ counts: KeepCounts) -> Bool {
    !kept && counts.done < counts.serverOnly
}

/// The More menu's way to try again the songs a kept list could not download, while there are any.
public func keepRetryLabel(_ counts: KeepCounts) -> String? {
    counts.failed > 0 ? OctoStrings.p("keep.retry", count: counts.failed) : nil
}

/// The details-line note while a kept list's songs are still on their way, or nil.
public func keepingNote(_ counts: KeepCounts) -> String? {
    counts.serverOnly > 0 && counts.done < counts.serverOnly ? keptSummary(counts) : nil
}

/// The words on the Songs page's filters button: "Filters" with none on, else how many are.
public func filtersLabel(_ on: Int) -> String {
    if on < 1 { return OctoStrings.t("library.filter") == "Filter" ? "Filters" : OctoStrings.t("library.filter") }
    return OctoStrings.p("count.filters", count: on)
}

// MARK: Playlists

/// A playlist page's one details line: its songs and length, how far its downloads are while it
/// is kept downloaded, and how many songs only this phone has while the playlist is also on the
/// server. A family playlist leads with "By Family".
/// "12 songs · 45:10 · 3 of 9 downloaded · 2 songs only on this phone".
public func playlistDetails(songs: Int, length: String?, kept: String?, phoneOnly: Int, onServer: Bool, family: Bool = false) -> String {
    let mine = onServer && phoneOnly > 0 ? (phoneOnly == 1 ? "1 song only on this phone" : "\(phoneOnly) songs only on this phone") : nil
    return [family ? "By Family" : nil, songsCount(songs), songs > 0 ? length : nil, kept, mine].compactMap { $0 }.joined(separator: " · ")
}

/// Which playlists hold which of the songs, from (playlist, song) rows.
public func holdingsByPlaylist(_ rows: [(String, String)]) -> [String: Set<String>] {
    var out: [String: Set<String>] = [:]
    for (playlist, song) in rows { out[playlist, default: []].insert(song) }
    return out
}

/// The lead lines on the Playlists page.
public enum PlaylistsLead: CaseIterable, Sendable {
    case newPlaylist, newLiveList, importFile, importNote
}

/// The lead lines to show: making a playlist or a live list, importing, then how the last
/// import went while there is one.
public func playlistsLead(importNote: Bool) -> [PlaylistsLead] {
    PlaylistsLead.allCases.filter { $0 != .importNote || importNote }
}

// MARK: Finding a better copy

/// The song menu's row.
public let findHigherQualityWords = "Find higher quality"

/// The album menu's row: "Find higher quality for 9 songs".
public func findHigherQualityLabel(_ count: Int) -> String { "Find higher quality for \(songsCount(count))" }

/// What is asked before an album's songs go to the server. `source` is where the server says it
/// looks, named only when it said.
public func findHigherQualityAsk(_ count: Int, source: String? = nil) -> String {
    let named = source?.trimmingCharacters(in: .whitespaces) ?? ""
    return "Look for a higher quality copy of \(songsCount(count))\(named.isEmpty ? "" : " on \(named)")?"
}

public let keepsOriginalWords = "Each original is kept until its replacement passes."
