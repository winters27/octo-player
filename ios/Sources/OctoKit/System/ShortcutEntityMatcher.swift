import Foundation

/// A candidate album evaluated by `ShortcutEntityMatcher` across library and online catalogs.
public struct ShortcutAlbumCandidate: Hashable, Sendable {
    public var id: String
    public var title: String
    public var artist: String
    public var year: Int?
    public var songCount: Int
    public var inLibrary: Bool
    public var isOnline: Bool
    public var serverId: String?

    public init(
        id: String,
        title: String,
        artist: String = "",
        year: Int? = nil,
        songCount: Int = 0,
        inLibrary: Bool = true,
        isOnline: Bool = false,
        serverId: String? = nil
    ) {
        self.id = id
        self.title = title
        self.artist = artist
        self.year = year
        self.songCount = songCount
        self.inLibrary = inLibrary
        self.isOnline = isOnline
        self.serverId = serverId
    }
}

/// A candidate artist evaluated by `ShortcutEntityMatcher`.
public struct ShortcutArtistCandidate: Hashable, Sendable {
    public var id: String
    public var name: String
    public var albumCount: Int
    public var songCount: Int

    public init(id: String, name: String, albumCount: Int = 0, songCount: Int = 0) {
        self.id = id
        self.name = name
        self.albumCount = albumCount
        self.songCount = songCount
    }
}

/// A candidate playlist evaluated by `ShortcutEntityMatcher`.
public struct ShortcutPlaylistCandidate: Hashable, Sendable {
    public var id: String
    public var name: String
    public var songCount: Int

    public init(id: String, name: String, songCount: Int = 0) {
        self.id = id
        self.name = name
        self.songCount = songCount
    }
}

/// Pure playlist permission checks shared by Shortcuts add/remove actions and tests.
public enum ShortcutPlaylistAccess {
    /// Whether the user may add songs to `summary` (excludes read-only family, Octo import, and read-only server playlists).
    public static func canAdd(_ summary: PlaylistSummary) -> Bool {
        !(summary.family && !summary.familyMayAdd) && !summary.octoImport && !summary.serverReadOnly
    }

    /// Whether the user may remove songs from `summary` (matches `AlbumView.takesOut`).
    public static func canRemove(_ summary: PlaylistSummary) -> Bool {
        (!summary.family || summary.familyMayRemove) && !summary.octoImport && !summary.serverReadOnly
    }
}

/// What a name lookup picked, and whether another candidate scored close enough to it that the
/// name alone did not settle which one was meant.
public struct ShortcutMatch<Candidate: Sendable>: Sendable {
    public let candidate: Candidate
    public let isAmbiguous: Bool

    public init(candidate: Candidate, isAmbiguous: Bool) {
        self.candidate = candidate
        self.isAmbiguous = isAmbiguous
    }
}

/// Pure rankers and resolvers for variable-composable Shortcuts album, artist, and playlist lookups.
public enum ShortcutEntityMatcher {
    public static let albumWithArtistFloor = 450
    public static let albumTitleOnlyFloor = 260
    /// Two scores this close or closer are the same kind of match: a library copy against an
    /// online one of the same tier, or two names matched the same way.
    public static let ambiguityMargin = 50

    /// Whether the runner-up scored within `ambiguityMargin` of the pick.
    public static func isAmbiguous(topScore: Int, runnerUpScore: Int?) -> Bool {
        guard let runnerUpScore else { return false }
        return topScore - runnerUpScore <= ambiguityMargin
    }

    /// Ranks library and online album candidates by title + optional artist, preferring library
    /// copies over duplicate online albums and excluding zero-score non-matches.
    public static func rankAlbums(
        _ candidates: [ShortcutAlbumCandidate],
        title: String,
        artist: String? = nil,
        limit: Int = 15
    ) -> [ShortcutAlbumCandidate] {
        let maxCount = min(max(limit, 1), 50)
        return scoredAlbums(candidates, title: title, artist: artist)
            .prefix(maxCount)
            .map(\.candidate)
    }

    /// Picks the highest-ranked album candidate passing the confidence floor (rejects wrong-artist
    /// albums when an artist was supplied).
    public static func bestAlbum(
        _ candidates: [ShortcutAlbumCandidate],
        title: String,
        artist: String? = nil
    ) -> ShortcutAlbumCandidate? {
        matchAlbum(candidates, title: title, artist: artist)?.candidate
    }

    /// `bestAlbum`, and whether the runner-up scored within `ambiguityMargin` of it.
    public static func matchAlbum(
        _ candidates: [ShortcutAlbumCandidate],
        title: String,
        artist: String? = nil
    ) -> ShortcutMatch<ShortcutAlbumCandidate>? {
        let cleanArtist = artist?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let floor = cleanArtist.isEmpty ? albumTitleOnlyFloor : albumWithArtistFloor
        let scored = scoredAlbums(candidates, title: title, artist: artist)
        guard let top = scored.first, top.score >= floor else { return nil }
        return ShortcutMatch(candidate: top.candidate, isAmbiguous: isAmbiguous(topScore: top.score, runnerUpScore: scored.dropFirst().first?.score))
    }

    /// Ranks artist candidates by name (exact `sameArtistName` / `matchKey`, then prefix, then contains).
    public static func rankArtists(
        _ candidates: [ShortcutArtistCandidate],
        name: String,
        limit: Int = 15
    ) -> [ShortcutArtistCandidate] {
        let maxCount = min(max(limit, 1), 50)
        return scoredArtists(candidates, name: name)
            .prefix(maxCount)
            .map(\.candidate)
    }

    /// Picks the best matching artist for `name`.
    public static func bestArtist(
        _ candidates: [ShortcutArtistCandidate],
        name: String
    ) -> ShortcutArtistCandidate? {
        matchArtist(candidates, name: name)?.candidate
    }

    /// `bestArtist`, and whether the runner-up matched the name the same way.
    public static func matchArtist(
        _ candidates: [ShortcutArtistCandidate],
        name: String
    ) -> ShortcutMatch<ShortcutArtistCandidate>? {
        let scored = scoredArtists(candidates, name: name)
        guard let top = scored.first else { return nil }
        return ShortcutMatch(candidate: top.candidate, isAmbiguous: isAmbiguous(topScore: top.score, runnerUpScore: scored.dropFirst().first?.score))
    }

    /// Resolves a playlist by name: exact `matchKey`, then exact `searchKey`, then prefix, then contains.
    public static func bestPlaylist(
        _ candidates: [ShortcutPlaylistCandidate],
        name: String
    ) -> ShortcutPlaylistCandidate? {
        matchPlaylist(candidates, name: name)?.candidate
    }

    /// `bestPlaylist`, and whether another playlist matched the name the same way.
    public static func matchPlaylist(
        _ candidates: [ShortcutPlaylistCandidate],
        name: String
    ) -> ShortcutMatch<ShortcutPlaylistCandidate>? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let wantMatch = matchKey(trimmed)
        let wantSearch = searchKey(trimmed)
        guard !wantSearch.isEmpty else { return nil }

        let scored: [(candidate: ShortcutPlaylistCandidate, score: Int, order: Int)] = candidates.enumerated().compactMap { index, candidate in
            let candSearch = searchKey(candidate.name)
            let score: Int
            if !wantMatch.isEmpty && matchKey(candidate.name) == wantMatch {
                score = 1000
            } else if candSearch == wantSearch {
                score = 900
            } else if candSearch.hasPrefix(wantSearch) {
                score = 600
            } else if candSearch.contains(wantSearch) {
                score = 350
            } else {
                return nil
            }
            return (candidate, score, index)
        }
        let ranked = scored.sorted { lhs, rhs in
            lhs.score != rhs.score ? lhs.score > rhs.score : lhs.order < rhs.order
        }
        guard let top = ranked.first else { return nil }
        return ShortcutMatch(candidate: top.candidate, isAmbiguous: isAmbiguous(topScore: top.score, runnerUpScore: ranked.dropFirst().first?.score))
    }

    // MARK: - Artist Scoring

    private static func scoredArtists(
        _ candidates: [ShortcutArtistCandidate],
        name: String
    ) -> [(candidate: ShortcutArtistCandidate, score: Int, order: Int)] {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let wantMatch = matchKey(trimmed)
        let wantSearch = searchKey(trimmed)
        guard !wantSearch.isEmpty else { return [] }

        let scored: [(candidate: ShortcutArtistCandidate, score: Int, order: Int)] = candidates.enumerated().compactMap { index, candidate in
            let candMatch = matchKey(candidate.name)
            let candSearch = searchKey(candidate.name)
            let score: Int
            if SongIdentity.sameArtistName(candidate.name, trimmed) || (!wantMatch.isEmpty && candMatch == wantMatch) {
                score = 1000
            } else if candSearch == wantSearch {
                score = 900
            } else if candSearch.hasPrefix(wantSearch) {
                score = 600
            } else if candSearch.contains(wantSearch) {
                score = 350
            } else {
                return nil
            }
            return (candidate, score, index)
        }

        return scored.sorted { lhs, rhs in
            if lhs.score != rhs.score { return lhs.score > rhs.score }
            if lhs.candidate.songCount != rhs.candidate.songCount { return lhs.candidate.songCount > rhs.candidate.songCount }
            return lhs.order < rhs.order
        }
    }

    // MARK: - Album Scoring & Deduplication

    private static func scoredAlbums(
        _ candidates: [ShortcutAlbumCandidate],
        title: String,
        artist: String?
    ) -> [(candidate: ShortcutAlbumCandidate, score: Int, order: Int)] {
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedArtist = artist?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let wantMatch = matchKey(trimmedTitle)
        let wantSearch = searchKey(trimmedTitle)
        let wantArtistSearch = searchKey(trimmedArtist)
        guard !wantSearch.isEmpty || !wantArtistSearch.isEmpty else { return [] }

        let unique = deduplicateAlbumsPreferringLibrary(candidates)
        let scored: [(candidate: ShortcutAlbumCandidate, score: Int, order: Int)] = unique.enumerated().compactMap { index, candidate in
            let score = scoreAlbum(
                candidate,
                wantTitle: trimmedTitle,
                wantMatch: wantMatch,
                wantSearch: wantSearch,
                wantArtist: trimmedArtist,
                wantArtistSearch: wantArtistSearch
            )
            guard score > 0 else { return nil }
            return (candidate, score, index)
        }

        return scored.sorted { lhs, rhs in
            if lhs.score != rhs.score { return lhs.score > rhs.score }
            if lhs.candidate.inLibrary != rhs.candidate.inLibrary { return lhs.candidate.inLibrary }
            return lhs.order < rhs.order
        }
    }

    private static func deduplicateAlbumsPreferringLibrary(
        _ candidates: [ShortcutAlbumCandidate]
    ) -> [ShortcutAlbumCandidate] {
        let ordered = candidates.filter(\.inLibrary) + candidates.filter { !$0.inLibrary }
        var kept: [ShortcutAlbumCandidate] = []
        var seenIds = Set<String>()
        var seenKeys = Set<String>()

        for candidate in ordered {
            guard seenIds.insert(candidate.id).inserted else { continue }
            let key = "\(matchKey(candidate.title))|\(matchKey(candidate.artist))"
            if key != "|", !seenKeys.insert(key).inserted { continue }
            kept.append(candidate)
        }
        return kept
    }

    private static func scoreAlbum(
        _ candidate: ShortcutAlbumCandidate,
        wantTitle: String,
        wantMatch: String,
        wantSearch: String,
        wantArtist: String,
        wantArtistSearch: String
    ) -> Int {
        let candMatch = matchKey(candidate.title)
        let candSearch = searchKey(candidate.title)
        let candArtistSearch = searchKey(candidate.artist)
        let libraryBonus = candidate.inLibrary ? 25 : 0

        let titleExact = (!wantMatch.isEmpty && candMatch == wantMatch) || (!wantSearch.isEmpty && candSearch == wantSearch)
        let titleStarts = !wantSearch.isEmpty && candSearch.hasPrefix(wantSearch)
        let titleContains = !wantSearch.isEmpty && (candSearch.contains(wantSearch) || (!candSearch.isEmpty && wantSearch.contains(candSearch)))

        if !wantSearch.isEmpty && !wantArtistSearch.isEmpty {
            let artistExact = SongIdentity.sameArtistName(candidate.artist, wantArtist) || candArtistSearch == wantArtistSearch
            let artistContains = artistExact || candArtistSearch.contains(wantArtistSearch) || (!candArtistSearch.isEmpty && wantArtistSearch.contains(candArtistSearch))

            let base: Int
            if titleExact && artistExact {
                base = 1000
            } else if (titleExact && artistContains) || (titleStarts && artistExact) {
                base = 780
            } else if titleContains && artistContains {
                base = 520
            } else if titleExact || titleStarts {
                base = 300
            } else if titleContains {
                base = 160
            } else if artistExact || artistContains {
                base = 80
            } else {
                return 0
            }
            return base + libraryBonus
        }

        if !wantSearch.isEmpty {
            let base: Int
            if titleExact {
                base = 900
            } else if titleStarts {
                base = 640
            } else if titleContains {
                base = 420
            } else if SongIdentity.sameArtistName(candidate.artist, wantTitle) || candArtistSearch == wantSearch {
                base = 300
            } else if candArtistSearch.contains(wantSearch) {
                base = 150
            } else {
                return 0
            }
            return base + libraryBonus
        }

        if SongIdentity.sameArtistName(candidate.artist, wantArtist) || candArtistSearch == wantArtistSearch {
            return 800 + libraryBonus
        }
        if candArtistSearch.contains(wantArtistSearch) {
            return 400 + libraryBonus
        }
        return 0
    }
}
