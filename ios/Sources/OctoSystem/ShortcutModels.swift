import Foundation

/// A song reference passed between Shortcuts, Siri, and the app. Can represent either a track
/// already in the library or an online search find that has not been downloaded yet.
public struct SongRef: Hashable, Sendable, Codable, Identifiable {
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

    /// Short secondary line for Shortcuts entity displays.
    public var subtitle: String {
        let trimmedArtist = artist.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedArtist.isEmpty { return trimmedArtist }
        let trimmedAlbum = album.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedAlbum.isEmpty { return trimmedAlbum }
        return "Song"
    }
}

/// A playlist reference passed between Shortcuts and the app.
public struct PlaylistRef: Hashable, Sendable, Codable, Identifiable {
    public var id: String
    public var name: String
    public var songCount: Int

    public init(id: String, name: String, songCount: Int = 0) {
        self.id = id
        self.name = name
        self.songCount = songCount
    }

    /// Short secondary line for Shortcuts entity displays.
    public var subtitle: String {
        songCount == 1 ? "1 song" : "\(songCount) songs"
    }
}

/// Which catalogs a Shortcuts song search queries.
public enum ShortcutSearchScope: String, CaseIterable, Hashable, Sendable, Codable {
    case all
    case library
    case online

    public var includesLibrary: Bool { self == .all || self == .library }
    public var includesOnline: Bool { self == .all || self == .online }
}

/// Repeat mode choices exposed to Shortcuts.
public enum ShortcutRepeatChoice: String, CaseIterable, Hashable, Sendable, Codable {
    case off
    case all
    case one
}

/// Structured result of adding a song to the library (and optionally a playlist) from Shortcuts.
public struct ShortcutAddOutcome: Hashable, Sendable, Codable {
    public enum Status: Hashable, Sendable, Codable {
        case alreadyInLibrary
        case downloadRequested
        case saved
        case downloaded
        case refused(String)
        case failed(String)
    }

    public var status: Status
    public var song: SongRef?
    public var playlistAdded: Bool
    public var playlistNote: String?

    public init(
        status: Status,
        song: SongRef? = nil,
        playlistAdded: Bool = false,
        playlistNote: String? = nil
    ) {
        self.status = status
        self.song = song
        self.playlistAdded = playlistAdded
        self.playlistNote = playlistNote
    }

    /// Whether the add failed or was refused and should throw an error in Shortcuts.
    public var errorMessage: String? {
        switch status {
        case .refused(let reason), .failed(let reason):
            return reason
        case .alreadyInLibrary, .downloadRequested, .saved, .downloaded:
            return nil
        }
    }

    /// Plain-language status message for Shortcuts dialogs.
    public var dialog: String {
        let name = song.map { "\"\($0.title)\"" } ?? "The song"
        switch status {
        case .alreadyInLibrary:
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                return "\(name) is already in your library and was added to \"\(playlist)\"."
            }
            if let note = playlistNote, !note.isEmpty {
                return "\(name) is already in your library. \(note)"
            }
            return "\(name) is already in your library."
        case .downloaded:
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                return "Downloaded \(name) and added it to \"\(playlist)\"."
            }
            if let note = playlistNote, !note.isEmpty {
                return "Downloaded \(name) to your library. \(note)"
            }
            return "Downloaded \(name) to your library."
        case .downloadRequested:
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                return "Requested \(name) for your library and added it to \"\(playlist)\"."
            }
            if let note = playlistNote, !note.isEmpty {
                return "Requested \(name) for your library. \(note)"
            }
            return "Requested \(name) for your library."
        case .saved:
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                return "Saved \(name) and added it to \"\(playlist)\"."
            }
            if let note = playlistNote, !note.isEmpty {
                return "Saved \(name). \(note)"
            }
            return "Saved \(name)."
        case .refused(let reason), .failed(let reason):
            return reason
        }
    }
}

/// Generic success-or-error result returned from `OctoIntentHost` to Shortcut intents.
public enum ShortcutResult<Value: Sendable>: Sendable {
    case ok(Value)
    case error(String)
}
