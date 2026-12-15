import Foundation

/// What a spoken request asks to play, as Siri hands it over: the name said, the artist, album
/// or genre it named, and the kind of thing it heard.
public struct VoiceRequest: Sendable, Equatable {
    public enum Kind: Sendable, Equatable {
        case unknown, song, album, artist, playlist, genre, station, music
    }

    public var name: String?
    public var artist: String?
    public var album: String?
    public var genres: [String]
    public var kind: Kind
    /// "Play this": the song on now.
    public var current: Bool
    /// Asked to carry on rather than to start something.
    public var resume: Bool

    public init(name: String? = nil, artist: String? = nil, album: String? = nil, genres: [String] = [], kind: Kind = .unknown,
                current: Bool = false, resume: Bool = false) {
        self.name = name
        self.artist = artist
        self.album = album
        self.genres = genres
        self.kind = kind
        self.current = current
        self.resume = resume
    }
}

/// Where a spoken play request should land in the queue.
public enum VoiceQueueLocation: Sendable, Equatable {
    case now
    case next
    case later
}

/// Structured multi-field spoken search query so artist, album, title, and genre stay paired
/// instead of discarding artist when Siri supplies both title and artist.
public struct VoiceQuery: Sendable, Equatable {
    public var title: String?
    public var artist: String?
    public var album: String?
    public var genre: String?
    public var kind: VoiceRequest.Kind

    public init(
        title: String? = nil,
        artist: String? = nil,
        album: String? = nil,
        genre: String? = nil,
        kind: VoiceRequest.Kind = .unknown
    ) {
        self.title = title
        self.artist = artist
        self.album = album
        self.genre = genre
        self.kind = kind
    }

    /// Primary fallback text when a single search string is needed.
    public var primaryText: String {
        [title, album, artist, genre].compactMap { $0 }.first { !$0.isEmpty } ?? ""
    }
}

/// What the player does for a spoken request.
public enum VoiceAsk: Sendable, Equatable {
    /// The voice rules: an album or artist named exactly, else songs that match; empty text
    /// shuffles everything.
    case search(String)
    /// Multi-field or genre-typed spoken request preserving artist alongside title or album.
    case query(VoiceQuery)
    /// Every liked song, shuffled.
    case liked
    /// The playlist with this name, else the voice rules for the same words.
    case playlist(String)
    /// Radio from what this names.
    case radio(String)
    /// Carry on with the queue, or with none, shuffle everything.
    case resume
}

/// The names the liked songs go by when asked for out loud.
private let likedNames: Set<String> = Set([
    "liked songs", "my liked songs", "liked", "my likes", "likes", "liked music", "my liked music",
    "favorites", "my favorites", "favorite songs", "my favorite songs", "loved songs", "my loved songs",
].map(matchKey))

/// Whether the words name the liked songs.
public func namesLikedSongs(_ text: String) -> Bool {
    likedNames.contains(matchKey(text))
}

/// Turns a spoken request into what to play. Preserves artist alongside title or album when Siri
/// supplies both (such as "Play Sicko Mode by Travis Scott" or "Play Views by Drake"), routes
/// genre asks cleanly, and falls back to single-field voice rules otherwise.
public func voiceAsk(_ request: VoiceRequest) -> VoiceAsk {
    if request.current { return .resume }
    let clean: (String?) -> String? = { raw in
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return trimmed
    }
    let name = clean(request.name)
    let album = clean(request.album)
    let artist = clean(request.artist)
    let genre = request.genres.compactMap(clean).first

    let said = name ?? album ?? artist ?? genre
    guard let said else { return request.resume ? .resume : .search("") }
    if request.kind == .station { return .radio(said) }
    if [.unknown, .playlist, .music].contains(request.kind), artist == nil, album == nil, namesLikedSongs(said) {
        return .liked
    }
    if request.kind == .playlist { return .playlist(said) }
    if request.kind == .genre, let targetGenre = genre ?? name {
        return .query(VoiceQuery(title: nil, artist: artist, album: nil, genre: targetGenre, kind: .genre))
    }
    if request.kind == .album, let targetAlbum = album ?? name, let artist {
        return .query(VoiceQuery(title: nil, artist: artist, album: targetAlbum, genre: genre, kind: .album))
    }
    if let title = name, let artist {
        return .query(VoiceQuery(title: title, artist: artist, album: album, genre: genre, kind: request.kind))
    }
    if let targetAlbum = album, let artist {
        let effectiveKind: VoiceRequest.Kind = request.kind == .unknown ? .album : request.kind
        return .query(VoiceQuery(title: nil, artist: artist, album: targetAlbum, genre: genre, kind: effectiveKind))
    }
    return .search(said)
}
