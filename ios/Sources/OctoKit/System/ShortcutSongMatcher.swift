import Foundation

/// A candidate song evaluated by `ShortcutSongMatcher` across library and online results.
public struct ShortcutSongCandidate: Hashable, Sendable {
    public var id: String
    public var title: String
    public var artist: String
    public var album: String
    public var inLibrary: Bool
    public var isOnline: Bool
    public var serverId: String?

    public init(
        id: String,
        title: String,
        artist: String,
        album: String = "",
        inLibrary: Bool,
        isOnline: Bool = false,
        serverId: String? = nil
    ) {
        self.id = id
        self.title = title
        self.artist = artist
        self.album = album
        self.inLibrary = inLibrary
        self.isOnline = isOnline
        self.serverId = serverId
    }
}

/// Pure query builder, deduplicator, and ranker for iOS Shortcuts song searches, including
/// Shazam-style title + artist inputs such as `"SICKO MODE (feat. Drake)"` + `"Travis Scott"`.
public enum ShortcutSongMatcher {
    /// Clamps a user-supplied Shortcuts result limit into `1...25`.
    public static func clampedLimit(_ limit: Int) -> Int {
        min(max(limit, 1), 25)
    }

    /// Builds a clean combined query string for online search from a title and optional artist.
    /// Strips featured-artist tags, version noise, and excess whitespace while preserving the core
    /// title and primary artist.
    public static func buildQuery(title: String, artist: String? = nil) -> String {
        let foldedTitle = SongIdentity.fold(title)
        let foldedArtist = SongIdentity.fold(artist)
        let parsed = SongIdentity.parseTitle(title, artist: foldedArtist)
        let cleanTitle = parsed.core.isEmpty ? foldedTitle : parsed.core

        let rawArtist = !foldedArtist.isEmpty ? foldedArtist : (parsed.artistFromTitle ?? "")
        let primaryArtist: String
        if rawArtist.isEmpty {
            primaryArtist = ""
        } else {
            let credit = SongIdentity.parseArtists(rawArtist)
            primaryArtist = credit.primary.isEmpty ? rawArtist : credit.primary
        }

        if cleanTitle.isEmpty { return primaryArtist }
        if primaryArtist.isEmpty { return cleanTitle }

        let titleKey = SongIdentity.key(cleanTitle)
        let artistKey = SongIdentity.key(primaryArtist)
        if !artistKey.isEmpty && titleKey == artistKey { return cleanTitle }
        return "\(cleanTitle) \(primaryArtist)"
    }

    /// Produces the clean title/artist queries to run against the local SQLite library index
    /// (where `searchKey` indexes titles and `artist` indexes artists separately).
    public static func libraryQueries(title: String, artist: String? = nil) -> [String] {
        let foldedTitle = SongIdentity.fold(title)
        let foldedArtist = SongIdentity.fold(artist)
        let parsed = SongIdentity.parseTitle(title, artist: foldedArtist)
        let cleanTitle = parsed.core.isEmpty ? foldedTitle : parsed.core

        var queries: [String] = []
        func appendIfNew(_ value: String) {
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            let k = SongIdentity.key(trimmed)
            guard !k.isEmpty else { return }
            if !queries.contains(where: { SongIdentity.key($0) == k }) {
                queries.append(trimmed)
            }
        }

        appendIfNew(cleanTitle)
        if !foldedTitle.isEmpty { appendIfNew(foldedTitle) }
        if queries.isEmpty {
            let rawArtist = !foldedArtist.isEmpty ? foldedArtist : (parsed.artistFromTitle ?? "")
            if !rawArtist.isEmpty {
                let primary = SongIdentity.parseArtists(rawArtist).primary
                appendIfNew(primary.isEmpty ? rawArtist : primary)
            }
        }
        return queries
    }

    /// Deduplicates and ranks combined library and online candidates for a Shortcuts query.
    /// Exact title + artist matches rank first, library copies always win over duplicate online
    /// finds, followed by title matches and artist matches.
    public static func rank(
        candidates: [ShortcutSongCandidate],
        title: String,
        artist: String? = nil,
        limit: Int = 10
    ) -> [ShortcutSongCandidate] {
        let maxCount = clampedLimit(limit)
        let foldedTitle = SongIdentity.fold(title)
        let foldedArtist = SongIdentity.fold(artist)
        let parsedQuery = SongIdentity.parseTitle(title, artist: foldedArtist)
        let effectiveTitle = parsedQuery.core.isEmpty ? foldedTitle : parsedQuery.core
        let effectiveArtist = !foldedArtist.isEmpty ? foldedArtist : (parsedQuery.artistFromTitle ?? "")

        let wantTitleKey = SongIdentity.key(effectiveTitle)
        let wantTitleLoose = SongIdentity.looseKey(effectiveTitle)
        let wantRawTitleKey = SongIdentity.key(foldedTitle)
        let wantArtistKey = SongIdentity.key(effectiveArtist)
        let wantArtistPrimary = SongIdentity.key(SongIdentity.parseArtists(effectiveArtist).primary)

        guard !wantTitleKey.isEmpty || !wantArtistKey.isEmpty else { return [] }

        let unique = deduplicatePreferringLibrary(candidates)
        let queryWords = tokenizedKeys(foldedTitle)

        let scored: [(candidate: ShortcutSongCandidate, score: Int, order: Int)] = unique.enumerated().map { index, candidate in
            let score = scoreCandidate(
                candidate,
                effectiveTitle: effectiveTitle,
                effectiveArtist: effectiveArtist,
                wantTitleKey: wantTitleKey,
                wantTitleLoose: wantTitleLoose,
                wantRawTitleKey: wantRawTitleKey,
                wantArtistKey: wantArtistKey,
                wantArtistPrimary: wantArtistPrimary,
                queryWords: queryWords
            )
            return (candidate, score, index)
        }

        return scored
            .sorted { lhs, rhs in
                if lhs.score != rhs.score { return lhs.score > rhs.score }
                if lhs.candidate.inLibrary != rhs.candidate.inLibrary { return lhs.candidate.inLibrary }
                return lhs.order < rhs.order
            }
            .prefix(maxCount)
            .map(\.candidate)
    }

    /// Removes duplicate recordings, always retaining the library copy when both a library track
    /// and an online find represent the same recording.
    private static func deduplicatePreferringLibrary(_ candidates: [ShortcutSongCandidate]) -> [ShortcutSongCandidate] {
        // Process library tracks first so they claim their recording slot ahead of online finds.
        let ordered = candidates.filter(\.inLibrary) + candidates.filter { !$0.inLibrary }
        var kept: [ShortcutSongCandidate] = []
        var seenIds = Set<String>()
        var seenMatchKeys = Set<String>()

        for candidate in ordered {
            guard seenIds.insert(candidate.id).inserted else { continue }
            let mk = SongIdentity.matchKey(candidate.artist, candidate.title)
            if !mk.isEmpty && seenMatchKeys.contains(mk) { continue }

            let duplicateRecording = kept.contains { existing in
                let verdict = SongIdentity.same(existing.title, existing.artist, candidate.title, candidate.artist).verdict
                return verdict == .same
            }
            if duplicateRecording { continue }

            if !mk.isEmpty { seenMatchKeys.insert(mk) }
            kept.append(candidate)
        }
        return kept
    }

    private static func scoreCandidate(
        _ candidate: ShortcutSongCandidate,
        effectiveTitle: String,
        effectiveArtist: String,
        wantTitleKey: String,
        wantTitleLoose: String,
        wantRawTitleKey: String,
        wantArtistKey: String,
        wantArtistPrimary: String,
        queryWords: [String]
    ) -> Int {
        let candParsed = SongIdentity.parseTitle(candidate.title, artist: candidate.artist)
        let candTitleKey = SongIdentity.key(candParsed.core.isEmpty ? candidate.title : candParsed.core)
        let candTitleLoose = SongIdentity.looseKey(candParsed.core.isEmpty ? candidate.title : candParsed.core)
        let candFullTitleKey = SongIdentity.key(candidate.title)
        let candCredit = SongIdentity.parseArtists(candidate.artist)
        let candArtistKey = SongIdentity.key(candidate.artist)
        let candArtistPrimary = SongIdentity.key(candCredit.primary)

        let libraryBonus = candidate.inLibrary ? 25 : 0

        if !wantTitleKey.isEmpty && !wantArtistKey.isEmpty {
            let match = SongIdentity.same(effectiveTitle, effectiveArtist, candidate.title, candidate.artist)
            let titleExact = candTitleKey == wantTitleKey
                || candFullTitleKey == wantTitleKey
                || (!wantRawTitleKey.isEmpty && candFullTitleKey == wantRawTitleKey)
                || (!wantTitleLoose.isEmpty && candTitleLoose == wantTitleLoose)
            let titleStarts = candTitleKey.hasPrefix(wantTitleKey) || candFullTitleKey.hasPrefix(wantTitleKey)
            let titleContains = candTitleKey.contains(wantTitleKey)
                || candFullTitleKey.contains(wantTitleKey)
                || (!candTitleKey.isEmpty && wantTitleKey.contains(candTitleKey))

            let artistExact = SongIdentity.sameArtistName(effectiveArtist, candidate.artist)
                || (!wantArtistPrimary.isEmpty && candArtistPrimary == wantArtistPrimary)
                || candArtistKey == wantArtistKey
            let artistContains = artistExact
                || candArtistKey.contains(wantArtistKey)
                || (!wantArtistPrimary.isEmpty && candArtistKey.contains(wantArtistPrimary))
                || (!candArtistPrimary.isEmpty && wantArtistKey.contains(candArtistPrimary))
                || candCredit.featured.contains { SongIdentity.sameArtistName($0, effectiveArtist) }

            let base: Int
            if match.verdict == .same {
                base = 1000 + Int((match.confidence * 50.0).rounded())
            } else if titleExact && artistExact {
                base = 900
            } else if (titleExact && artistContains) || (titleStarts && artistExact) {
                base = 750
            } else if match.verdict == .sameSongDifferentVersion {
                base = 600
            } else if titleContains && artistContains {
                base = 450
            } else if titleExact || titleStarts {
                base = 300
            } else if titleContains {
                base = 160
            } else if artistExact || artistContains {
                base = 80
            } else {
                base = 0
            }
            return base + libraryBonus
        }

        // Single-field query (title/free-text or artist-only)
        let needle = !wantTitleKey.isEmpty ? wantTitleKey : wantArtistKey
        let needleLoose = !wantTitleLoose.isEmpty ? wantTitleLoose : SongIdentity.looseKey(effectiveArtist)
        let needleText = !effectiveTitle.isEmpty ? effectiveTitle : effectiveArtist

        let base: Int
        if !wantTitleKey.isEmpty {
            if candTitleKey == needle || candFullTitleKey == needle || (!wantRawTitleKey.isEmpty && candFullTitleKey == wantRawTitleKey) {
                base = 900
            } else if !needleLoose.isEmpty && candTitleLoose == needleLoose {
                base = 760
            } else if candTitleKey.hasPrefix(needle) || candFullTitleKey.hasPrefix(needle) {
                base = 620
            } else if candTitleKey.contains(needle) || candFullTitleKey.contains(needle) {
                base = 480
            } else if SongIdentity.sameArtistName(needleText, candidate.artist) || candArtistKey == needle || candArtistPrimary == needle {
                base = 340
            } else if queryWords.count >= 2 && allWordsMatch(queryWords, title: candFullTitleKey, artist: candArtistKey) {
                base = 260
            } else if candArtistKey.contains(needle) {
                base = 140
            } else {
                base = 0
            }
        } else {
            if SongIdentity.sameArtistName(effectiveArtist, candidate.artist) || candArtistPrimary == wantArtistPrimary || candArtistKey == wantArtistKey {
                base = 800
            } else if candArtistKey.contains(wantArtistKey) || (!wantArtistPrimary.isEmpty && candArtistKey.contains(wantArtistPrimary)) {
                base = 400
            } else {
                base = 0
            }
        }
        return base + libraryBonus
    }

    private static func tokenizedKeys(_ text: String) -> [String] {
        text.split(whereSeparator: { $0.isWhitespace })
            .map { SongIdentity.key(String($0)) }
            .filter { !$0.isEmpty }
    }

    private static func allWordsMatch(_ words: [String], title: String, artist: String) -> Bool {
        words.allSatisfy { word in title.contains(word) || artist.contains(word) }
    }
}

/// One poll observation during `waitForShortcutAdoption`.
public enum ShortcutAdoptionPoll: Equatable, Sendable {
    case adopted(String)
    case failed(String?)
    case pending
}

/// Outcome of `waitForShortcutAdoption`.
public enum ShortcutAdoptionResult: Equatable, Sendable {
    case adopted(String)
    case failed(String?)
    case timedOut
    case cancelled
}

/// Polls until an online download is adopted into the library, fails, times out, or is cancelled.
public func waitForShortcutAdoption(
    timeout: Duration = .seconds(20),
    pollInterval: Duration = .milliseconds(400),
    elapsed: (@Sendable () -> Duration)? = nil,
    sleep: (@Sendable (Duration) async throws -> Void)? = nil,
    check: @Sendable () async -> ShortcutAdoptionPoll
) async -> ShortcutAdoptionResult {
    let clock = ContinuousClock()
    let started = clock.now
    let step = pollInterval > .zero ? pollInterval : .milliseconds(50)
    let readElapsed: @Sendable () -> Duration = elapsed ?? { started.duration(to: clock.now) }
    let sleepForDuration: @Sendable (Duration) async throws -> Void = sleep ?? { duration in
        try await Task.sleep(for: duration, clock: clock)
    }

    while true {
        if Task.isCancelled { return .cancelled }
        switch await check() {
        case .adopted(let trackId):
            return .adopted(trackId)
        case .failed(let reason):
            return .failed(reason)
        case .pending:
            break
        }
        if Task.isCancelled { return .cancelled }

        let used = readElapsed()
        if used >= timeout { return .timedOut }
        let remaining = timeout - used
        let sleepFor = remaining < step ? remaining : step
        do {
            try await sleepForDuration(sleepFor)
        } catch {
            return .cancelled
        }
    }
}
