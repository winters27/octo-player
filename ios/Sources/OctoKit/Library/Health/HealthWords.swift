import Foundation

// The words for library health, so a finding reads the same on every app: what each check is
// called, what it means, and what to do about it.

extension HealthCheck {
    public var title: String {
        switch self {
        case .duplicates: "Songs you have twice"
        case .splitAlbums: "Albums split apart"
        case .noLength: "Songs with no length"
        case .noTrackNumber: "No track number"
        case .noAlbumArtist: "No album artist"
        case .noCover: "No cover art"
        case .noYear: "No year"
        case .noGenre: "No genre"
        }
    }

    /// How much a check found, in its own terms.
    public func countLabel(_ count: Int) -> String {
        switch self {
        case .duplicates: countText(count, "song with more than one copy", "songs with more than one copy")
        case .splitAlbums: countText(count, "album", "albums")
        default: countText(count, "song", "songs")
        }
    }

    /// What a finding means for the listener.
    public var meaning: String {
        switch self {
        case .duplicates:
            "The same recording is in your library more than once, so it shows up twice in your lists and takes up space."
        case .splitAlbums:
            "Each of these albums shows up as more than one album, because its songs' tags do not agree."
        case .noLength:
            "The server could not tell how long these songs are, which usually means the file is damaged or cut short."
        case .noTrackNumber:
            "These songs are on albums but have no track number, so their albums play out of order."
        case .noAlbumArtist:
            "Without an album artist, an album can be filed under each song's own artist and fall apart."
        case .noCover:
            "These songs have no picture, so they show a blank square."
        case .noYear:
            "These songs have no year, so year filters leave them out and they sort last by year."
        case .noGenre:
            "These songs have no genre, so genre pages and genre filters leave them out."
        }
    }

    /// `meaning` for `count` findings: one album or song is "this", not "these". Copies and album
    /// artists keep their one sentence.
    public func meaningFor(count: Int, crossLibrary: Bool = false) -> String {
        if self == .splitAlbums && crossLibrary {
            return count == 1
                ? "This album shows up as more than one album, because its songs are in different libraries on your server."
                : "Each of these albums shows up as more than one album, because its songs are in different libraries on your server."
        }
        guard count == 1 else { return meaning }
        return switch self {
        case .splitAlbums: "This album shows up as more than one album, because its songs' tags do not agree."
        case .noLength: "The server could not tell how long this song is, which usually means the file is damaged or cut short."
        case .noTrackNumber: "This song is on an album but has no track number, so its album plays out of order."
        case .noCover: "This song has no picture, so it shows a blank square."
        case .noYear: "This song has no year, so year filters leave it out and it sorts last by year."
        case .noGenre: "This song has no genre, so genre pages and genre filters leave it out."
        case .duplicates, .noAlbumArtist: meaning
        }
    }

    /// What to do about it.
    public var advice: String {
        switch self {
        case .duplicates:
            "The first copy of each is the one to keep: it sounds best, or has the fullest tags. "
                + "Remove the others, unless a copy belongs to an album you want to keep whole."
        case .splitAlbums:
            "Give every song of the album the same album title, album artist and year with a tag editor, then let the server rescan."
        case .noLength:
            "Play one to check. If it will not play, replace the file."
        case .noCover:
            "Add a picture to the files, or put a cover image in the album's folder, then let the server rescan."
        case .noTrackNumber, .noAlbumArtist, .noYear, .noGenre:
            "Add the missing tag with a tag editor, then let the server rescan."
        }
    }

    /// What a fix button says for `count` items.
    public func fixAllLabel(_ count: Int) -> String {
        switch self {
        case .duplicates: "Fix \(countText(count, "song", "songs"))"
        case .splitAlbums: "Join \(countText(count, "album", "albums"))"
        case .noCover: "Find \(countText(count, "cover", "covers"))"
        case .noLength: "Find higher quality for \(countText(count, "song", "songs"))"
        case .noYear, .noGenre, .noAlbumArtist:
            count == 1 ? "Fill in 1 song from its album" : "Fill in \(countText(count, "song", "songs")) from their albums"
        case .noTrackNumber: "Look up \(countText(count, "song", "songs"))"
        }
    }

    /// The same button in fewer words, for a line too narrow for the whole label: the title above
    /// it never shortens, the button does. The other checks' labels are as short as they get.
    public func fixAllShortLabel(_ count: Int) -> String {
        switch self {
        case .noYear, .noGenre, .noAlbumArtist: "Fill in \(countText(count, "song", "songs"))"
        case .noLength: "Find better copies"
        default: fixAllLabel(count)
        }
    }

    /// How a fix for a check works, in a sentence, for the preview, for a check with `count`
    /// findings: a fill-in with one song has no others to look up.
    public func fixMeaning(count: Int) -> String {
        switch self {
        case .duplicates:
            "Keeps the best copy of each song, fills in the tags it lacks from the others, and moves the others to the server's trash, where they can be put back."
        case .splitAlbums:
            "Gives the songs of the other parts the album tags of the largest part, album artist and all, so each album shows as one. "
                + "When one part's album artist already names every part's artist, that part leads instead."
        case .noCover:
            "Looks for each album's cover and puts it inside songs that have no picture. A picture already there is never replaced."
        case .noLength:
            "Asks the server for a higher quality copy of each song, which takes the damaged file's place once it passes the server's checks."
        case .noYear, .noGenre, .noAlbumArtist:
            count == 1
                ? "Fills in the tag where the rest of the album agrees on it. If it does not, the song can be looked up the way a download is tagged, "
                    + "and every change is shown before it is written."
                : "Fills in the tag where the rest of the album agrees on it. The others can be looked up the way a download is tagged, "
                    + "and every change is shown before it is written."
        case .noTrackNumber:
            "Looks each song up the way a download is tagged, and shows what it found before anything is written."
        }
    }
}

extension DuplicateBasis {
    public var words: String {
        switch self {
        case .tags: "Tagged as the same recording"
        case .titleAndLength: "Same title, artist and length"
        }
    }
}

extension BestReason {
    /// Which copy to keep and why, for a set whose best copy sounds like `best`.
    public func words(_ best: String) -> String {
        switch self {
        case .sound: "Keep the first, \(best)"
        case .tags: "They sound alike; the first has fuller tags"
        case .none: "They sound alike"
        }
    }
}

extension DuplicateGroup {
    /// "3 copies. Same title, artist and length. Keep the first, FLAC, 24-bit, 96 kHz."
    public func summary(_ fields: HealthFields<T>) -> String {
        "\(copies.count) copies. \(basis.words). \(bestReason.words(qualityText(best, fields)))."
    }

    /// The song and its artist.
    public func heading(_ fields: HealthFields<T>) -> String {
        guard let artist = fields.artist(best), !artist.trimmingCharacters(in: .whitespaces).isEmpty else { return fields.title(best) }
        return "\(fields.title(best)) by \(artist)"
    }
}

extension SplitAlbum {
    public var heading: String {
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let by = artist.trimmingCharacters(in: .whitespaces).isEmpty ? name : "\(name) by \(artist.trimmingCharacters(in: .whitespacesAndNewlines))"
        return "\(by), shown as \(parts.count) albums"
    }

    /// Why the parts are one album, when their album artists differ, then what they disagree on.
    public var summary: String { summary(rule: nil) }

    /// The same, where the server's rule is known: when it groups albums by folder and every
    /// difference is something the checks cannot name, the parts are apart because of their folders.
    public func summary(rule: AlbumRule?) -> String {
        let byFolder = rule == .folder || rule == .folderOnly
        let onlyOther = !differences.isEmpty && differences.allSatisfy { $0.kind == .other }
        let lines = byFolder && onlyOther ? [splitFolderLine] : differences.map(\.words)
        return (reasons.map(\.words) + lines).joined(separator: " ")
    }

    /// The words for a split album kept apart by libraries: the reasons and the differences that
    /// can be named, and nothing for "something else", which only guesses there is a difference.
    /// An album whose tags agree has no words.
    public var crossLibrarySummary: String {
        (reasons.map(\.words) + differences.filter { $0.kind != .other }.map(\.words)).joined(separator: " ")
    }
}

extension SplitReason {
    public var words: String {
        let trim: (String) -> String = { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        switch basis {
        case .sharedArtist:
            return trim(song).isEmpty
                ? "One album filed under two artists: the part by \(trim(other)) names \(trim(artist)) too."
                : "One album filed under two artists: the part by \(trim(other)) has \(trim(song)) by \(trim(artist))."
        case .sameRelease: return "The parts are tagged as the same MusicBrainz release."
        case .sameReleaseGroup: return "The parts are tagged as the same MusicBrainz release group."
        case .sameBarcode: return "The parts carry the same barcode, \(value)."
        case .sameLabelAndYear: return "The parts came out on the same label in the same year: \(value)."
        }
    }
}

extension AlbumDifferenceValues {
    public var words: String {
        let trimmed = values.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        let listed = trimmed.map { $0.isEmpty ? "none" : $0 }.joined(separator: ", ")
        // A space before or after the words is there but cannot be seen.
        let spaceOnly = Set(trimmed).count == 1
        if spaceOnly && kind == .title { return "The album title has a stray space on some songs." }
        if spaceOnly && kind == .albumArtist { return "The album artist has a stray space on some songs." }
        switch kind {
        case .title: return "The album title is written differently: \(listed)."
        case .albumArtist: return "The album artist differs: \(listed)."
        case .year: return "The year differs: \(listed)."
        case .other: return "Something else in the tags differs, often a release date or an album id on only some songs."
        }
    }
}

/// How a copy sounds, in a few words: "FLAC, 24-bit, 96 kHz" or "MP3, 320 kbps".
public func qualityText<T>(_ song: T, _ fields: HealthFields<T>) -> String {
    qualityText(format: fields.format(song), lossless: fields.lossless(song), bitDepth: fields.bitDepth(song),
                sampleRate: fields.sampleRate(song), bitRate: fields.bitRate(song))
}

public func qualityText(format: String?, lossless: Bool, bitDepth: Int?, sampleRate: Int?, bitRate: Int?) -> String {
    var parts: [String] = []
    if let format, !format.trimmingCharacters(in: .whitespaces).isEmpty { parts.append(format.uppercased()) }
    if lossless {
        if let bitDepth, bitDepth > 0 { parts.append("\(bitDepth)-bit") }
        if let sampleRate, sampleRate > 0 {
            let tenths = (sampleRate + 50) / 100
            parts.append(tenths % 10 == 0 ? "\(tenths / 10) kHz" : "\(tenths / 10).\(tenths % 10) kHz")
        }
    } else if let bitRate, bitRate > 0 {
        parts.append("\(bitRate) kbps")
    }
    return parts.isEmpty ? "unknown quality" : parts.joined(separator: ", ")
}

extension HealthReport {
    /// The line under the page's title.
    public var overview: String {
        let checkedText = "Checked \(countText(checked, "song", "songs"))."
        if clean { return checkedText }
        let kinds = findings.count
        return "\(checkedText) \(kinds == 1 ? "One thing" : "\(kinds) things") could be better."
    }
}

/// What the page says when there is nothing to fix.
public let healthAllClear = "No second copies, no split albums and no missing tags. There is nothing to fix."

// MARK: Who can fix, by hand, and what a join leaves apart

/// The split row's line when only the folders keep its parts apart.
public let splitFolderLine = "The songs' tags agree, but your library server groups albums by folder, and these parts are in different folders."

/// What a join of songs in different libraries says, on a row in place of Join and as the server's detail.
public let crossLibraryJoinLine = "Not joined: these songs are in different libraries on your server."

/// What an older server answers to a join it would not have merged, which 1.13.0 apps show.
public let oldJoinLine = "Join it on Octo's dashboard."

/// The run's head when every join step changed nothing and some albums still show apart.
public let albumTagsMatchedLine = "The album tags already matched."

/// Quiet note shown on a check page when a Family member has both personal and shared findings.
public let personalOnlyFixNote = "Fixes here apply only to songs in your library. Editing a shared pool copy detaches a personal copy toward your storage limit."

extension HealthCheck {
    /// What a person does to the check's findings, for the sentences that say who can.
    public var verb: String {
        switch self {
        case .duplicates: "fix these copies"
        case .splitAlbums: "join these albums"
        case .noTrackNumber: "look these songs up"
        case .noAlbumArtist, .noYear, .noGenre: "fill these tags in"
        case .noCover: "find these covers"
        case .noLength: "find better copies of these songs"
        }
    }

    /// `verb` for `count` findings: one album, song or cover is "this", not "these". Copies stay
    /// plural, as a set is always two or more.
    public func verbFor(count: Int) -> String {
        guard count == 1 else { return verb }
        return switch self {
        case .duplicates: verb
        case .splitAlbums: "join this album"
        case .noTrackNumber: "look this song up"
        case .noAlbumArtist, .noYear, .noGenre: "fill this tag in"
        case .noCover: "find this cover"
        case .noLength: "find a better copy of this song"
        }
    }

    /// What to do by hand. For split albums it follows how the server groups albums; without a
    /// rule it is the check's own advice. `crossLibrary`: every split album is kept apart by
    /// libraries, which no folder or release id can help.
    /// `count`: how many findings the check has; one song is "it", not "one".
    public func handAdvice(rule: AlbumRule?, crossLibrary: Bool = false, count: Int = 2) -> String {
        if self == .splitAlbums && crossLibrary { return "Move \(count == 1 ? "the" : "each") album's songs into one library, then let the server rescan." }
        if self == .noLength && count == 1 { return "Play it to check. If it will not play, replace the file." }
        guard self == .splitAlbums, let rule else { return advice }
        switch rule {
        case .tags:
            return "Give every song of the album the same album title, album artist, year and MusicBrainz release id with a tag editor, then let the server rescan."
        case .folder, .unknown:
            return "Put the album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."
        case .folderOnly:
            return "Put the album's songs in one folder, then let the server rescan."
        }
    }
}

/// "a", "a and b", "a, b and c".
private func listed(_ items: [String]) -> String {
    switch items.count {
    case 0, 1: items.first ?? ""
    case 2: "\(items[0]) and \(items[1])"
    default: items.dropLast().joined(separator: ", ") + " and " + items[items.count - 1]
    }
}

/// The download sources in words, trimmed; a blank list reads "a download source".
private func sourcesText(_ sources: String) -> String {
    let trimmed = sources.trimmingCharacters(in: .whitespacesAndNewlines)
    return trimmed.isEmpty ? "a download source" : trimmed
}

/// The sentence that says who can fix a check's findings on the signed-in server. On a page that
/// also holds songs from elsewhere it says whose songs it speaks of. `banner`: the dashboard's
/// banner already names what an admin turns on page-wide, so only the check's own action is said,
/// and nothing (nil) when there is none; the apps never show a banner.
public func whoCanFix(_ check: HealthCheck, _ refusal: HealthRefusal, mixed: Bool = false) -> String {
    whoLine(check, refusal, mixed: mixed, banner: false) ?? ""
}

/// The who line, or nil when the banner says it all. `count`: how many findings the check has,
/// so one reads "this song" (more than one unless told).
public func whoLine(_ check: HealthCheck, _ refusal: HealthRefusal, mixed: Bool, banner: Bool, count: Int = 2) -> String? {
    let verb = check.verbFor(count: count)
    let sentence: String
    if banner, case .adminBlockers(let blockers) = refusal {
        switch blockers.action {
        case .some(.delete): sentence = "To \(verb) here, also turn on the Delete action under Library actions."
        case .some(.betterQuality): sentence = "To \(verb) here, also turn on the Better quality action under Library actions."
        case nil: return nil
        }
        return mixedLine(sentence, mixed)
    }
    switch refusal {
    case .ownerOnly:
        sentence = "Only your server's owner can \(verb), from Library health in the Octo app or on Octo's dashboard."
    case .unknown:
        sentence = "Your server's owner can \(verb) from Library health on Octo's dashboard."
    case .noUsername:
        sentence = "Sign in with your username to fix these here."
    case .offListener:
        sentence = "Library actions are off on this server, so nothing can be fixed from here. "
            + "Your server's owner can turn them on under Library actions on Octo's dashboard."
    case .adminBlockers(let blockers):
        sentence = "To \(verb) here, open Library actions on Octo's dashboard and \(listed(blockers.items))."
    case .cannotCovers:
        sentence = "This server cannot look covers up."
    case .cannotTags:
        sentence = "This server cannot change these tags."
    case .cannotRemove:
        sentence = "This server cannot remove songs."
    case .noSource(let sources):
        sentence = "Finding a higher quality copy needs \(sourcesText(sources)) set up on this server."
    case .noSourceListener(let sources):
        sentence = "Your server's owner has not set up \(sourcesText(sources)) here."
    case .notListedListener:
        sentence = "Your server's owner can add you to the library actions allowed list to \(verb) here."
    case .rehearsalListener:
        sentence = "Library actions are in rehearsal mode on this server, so your server's owner has paused fixes for now."
    case .actionOffListener:
        sentence = check == .duplicates
            ? "Your server's owner has not turned on Delete here."
            : "Your server's owner has not turned on Better quality here."
    }
    return mixedLine(sentence, mixed)
}

private func mixedLine(_ sentence: String, _ mixed: Bool) -> String {
    guard mixed, let first = sentence.first else { return sentence }
    return "Songs on your Octo server: " + first.lowercased() + String(sentence.dropFirst())
}

/// What to do by hand, under the sentence that says who can fix it.
public func handLine(_ check: HealthCheck, rule: AlbumRule?, crossLibrary: Bool = false, count: Int = 2) -> String {
    "By hand: " + check.handAdvice(rule: rule, crossLibrary: crossLibrary, count: count)
}

/// The words of a check's page: what it means and, under a refusal, who can fix it, with the
/// by-hand line apart.
public struct CheckWords: Equatable, Sendable {
    public var primary: String
    public var hand: String?

    public init(primary: String, hand: String? = nil) {
        self.primary = primary
        self.hand = hand
    }
}

/// Whether nobody can fix a check from any page, its owner included: split albums that are all
/// kept apart by libraries, which no join can make one.
public func nobodyCanFix(_ check: HealthCheck, crossLibrary: Bool) -> Bool {
    check == .splitAlbums && crossLibrary
}

/// The words of a check's page. Under a refusal: what it means and who can fix it, then the
/// by-hand line (with no rule read, the check's own advice). Otherwise today's paragraph: what it means,
/// then what the fix does when it can be done, or what to do by hand. `crossLibrary`: every split
/// album is kept apart by libraries, so nobody can join them: no who line under any refusal, only
/// what they mean and the move by hand.
public func checkWords(check: HealthCheck, refusal: HealthRefusal?, rule: AlbumRule?, fixable: Bool, mixed: Bool,
                       banner: Bool = false, count: Int = 2, crossLibrary: Bool = false) -> CheckWords {
    let meaning = check.meaningFor(count: count, crossLibrary: crossLibrary)
    if nobodyCanFix(check, crossLibrary: crossLibrary) {
        if refusal == nil && !fixable {
            return CheckWords(primary: "\(meaning) \(check.handAdvice(rule: rule, crossLibrary: crossLibrary, count: count))")
        }
        return CheckWords(primary: meaning, hand: handLine(check, rule: rule, crossLibrary: crossLibrary, count: count))
    }
    if let refusal {
        let said = whoLine(check, refusal, mixed: mixed, banner: banner, count: count).map { " \($0)" } ?? ""
        return CheckWords(primary: "\(meaning)\(said)", hand: handLine(check, rule: rule, crossLibrary: crossLibrary, count: count))
    }
    return CheckWords(primary: "\(meaning) \(fixable ? check.fixMeaning(count: count) : check.handAdvice(rule: rule, crossLibrary: crossLibrary, count: count))")
}

/// What the Join sheet says about the server's rule, when songs in other folders will keep showing apart.
public func joinSheetRuleLine(_ rule: AlbumRule?) -> String? {
    switch rule {
    case .some(.folder):
        "Your library server groups albums by folder. Songs in other folders keep showing apart after this join; "
            + "to join them, put the album's songs in one folder or give them one MusicBrainz release id with a tag editor."
    case .some(.folderOnly):
        "Your library server groups albums only by folder. Songs in other folders keep showing apart after this join; "
            + "put the album's songs in one folder."
    default:
        nil
    }
}

/// The head's join part: "moved 3 songs onto their album" when every join landed with its album
/// or the server did not say, "gave 3 songs their album's tags" when some still show apart.
public func joinHead(_ count: Int, merged: Bool) -> String {
    merged ? "moved \(countText(count, "song", "songs")) onto their album" : "gave \(countText(count, "song", "songs")) their album's tags"
}

/// One join step's answer about whether the song now shows with its album.
public struct JoinAnswer: Hashable, Sendable {
    public var step: FixStep
    public var merges: JoinMerges
    public var reason: MergeReason?
    /// Whether the join wrote the album's tags; false for one that changed nothing or was not done.
    public var wrote: Bool

    public init(step: FixStep, merges: JoinMerges, reason: MergeReason? = nil, wrote: Bool = true) {
        self.step = step
        self.merges = merges
        self.reason = reason
        self.wrote = wrote
    }

    /// The song the album is joined onto, which tells one album from another.
    public var lead: String {
        if case .joinAlbum(_, _, let like) = step { like } else { step.id }
    }
}

private func stillShows(_ albums: Int, _ rest: String) -> String {
    "\(albums == 1 ? "1 album still shows" : "\(grouped(albums)) albums still show") apart: \(rest)"
}

/// What a run's joins left apart, one sentence per reason with how many albums answered it (an
/// album whose songs gave two reasons counts under both), then one for albums the server could
/// not predict: a join that wrote and could not tell, or a reason this app does not know. A "no"
/// with no reason adds nothing. Empty when every album joined. Each is its own line; a run's
/// summary joins them with a space.
public func afterLines(_ answers: [JoinAnswer]) -> [String] {
    var apart: [MergeReason: Set<String>] = [:]
    var unknown = false
    for answer in answers {
        switch answer.merges {
        case .yes:
            break
        case .unknown:
            if answer.wrote { unknown = true }
        case .no:
            switch answer.reason {
            case .some(.other): unknown = true
            case .some(let reason): apart[reason, default: []].insert(answer.lead)
            case nil: break
            }
        }
    }
    var lines: [String] = []
    if let n = apart[.folder]?.count {
        lines.append(stillShows(n, "your library server groups albums by folder. "
            + "Put each album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."))
    }
    if let n = apart[.folderOnly]?.count {
        lines.append(stillShows(n, "your library server groups albums only by folder. Put each album's songs in one folder, then let the server rescan."))
    }
    if let n = apart[.releaseIds]?.count {
        lines.append(stillShows(n, "their songs do not all have the same MusicBrainz release id. "
            + "Give every song of each album the same release id with a tag editor, then let the server rescan."))
    }
    if let n = apart[.libraries]?.count {
        lines.append(stillShows(n, "their songs are in different libraries on your server, so they cannot become one album there."))
    }
    if unknown {
        lines.append("If an album still shows apart after the server's next scan, put its songs in one folder, "
            + "or give them one MusicBrainz release id with a tag editor.")
    }
    return lines
}
