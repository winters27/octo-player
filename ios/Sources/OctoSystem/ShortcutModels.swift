import Foundation

/// A song reference passed between Shortcuts, Siri, and the app. Can represent a library track,
/// an online search find, a live radio item, or an opened local file.
public struct ShortcutSongRef: Hashable, Sendable, Codable, Identifiable {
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
    public var song: ShortcutSongRef?
    public var playlistAdded: Bool
    public var playlistAlreadyPresent: Bool
    public var playlistLocalOnly: Bool
    public var playlistError: String?
    public var playlistNote: String?

    public init(
        status: Status,
        song: ShortcutSongRef? = nil,
        playlistAdded: Bool = false,
        playlistAlreadyPresent: Bool = false,
        playlistLocalOnly: Bool = false,
        playlistError: String? = nil,
        playlistNote: String? = nil
    ) {
        self.status = status
        self.song = song
        self.playlistAdded = playlistAdded
        self.playlistAlreadyPresent = playlistAlreadyPresent
        self.playlistLocalOnly = playlistLocalOnly
        self.playlistError = playlistError
        self.playlistNote = playlistNote
    }

    /// Whether the add failed, was refused, or hit a hard playlist failure and should throw in Shortcuts.
    public var errorMessage: String? {
        switch status {
        case .refused(let reason), .failed(let reason):
            return reason
        case .alreadyInLibrary, .downloadRequested, .saved, .downloaded:
            return playlistError
        }
    }

    /// Plain-language status message for Shortcuts dialogs.
    public var dialog: String {
        let name = song.map { "\"\($0.title)\"" } ?? "The song"
        switch status {
        case .refused(let reason), .failed(let reason):
            return reason
        case .alreadyInLibrary:
            if let playlistError { return playlistError }
            if playlistAlreadyPresent, let playlist = playlistNote, !playlist.isEmpty {
                return "\(name) is already in your library and already in \"\(playlist)\"."
            }
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                let tail = playlistLocalOnly ? " on this device. It will sync when online." : "."
                return "\(name) is already in your library and was added to \"\(playlist)\"\(tail)"
            }
            if let note = playlistNote, !note.isEmpty {
                return "\(name) is already in your library. \(note)"
            }
            return "\(name) is already in your library."
        case .downloaded:
            if let playlistError { return playlistError }
            if playlistAlreadyPresent, let playlist = playlistNote, !playlist.isEmpty {
                return "Downloaded \(name); it is already in \"\(playlist)\"."
            }
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                let tail = playlistLocalOnly ? " on this device. It will sync when online." : "."
                return "Downloaded \(name) and added it to \"\(playlist)\"\(tail)"
            }
            if let note = playlistNote, !note.isEmpty {
                return "Downloaded \(name) to your library. \(note)"
            }
            return "Downloaded \(name) to your library."
        case .downloadRequested:
            if let playlistError { return playlistError }
            if playlistAlreadyPresent, let playlist = playlistNote, !playlist.isEmpty {
                return "Requested \(name) for your library; it is already in \"\(playlist)\"."
            }
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                let tail = playlistLocalOnly ? " on this device. It will sync when online." : "."
                return "Requested \(name) for your library and added it to \"\(playlist)\"\(tail)"
            }
            if let note = playlistNote, !note.isEmpty {
                return "Requested \(name) for your library. \(note)"
            }
            return "Requested \(name) for your library."
        case .saved:
            if let playlistError { return playlistError }
            if playlistAlreadyPresent, let playlist = playlistNote, !playlist.isEmpty {
                return "Saved \(name); it is already in \"\(playlist)\"."
            }
            if playlistAdded, let playlist = playlistNote, !playlist.isEmpty {
                let tail = playlistLocalOnly ? " on this device. It will sync when online." : "."
                return "Saved \(name) and added it to \"\(playlist)\"\(tail)"
            }
            if let note = playlistNote, !note.isEmpty {
                return "Saved \(name). \(note)"
            }
            return "Saved \(name)."
        }
    }
}

/// Structured result of creating a playlist from Shortcuts, including any skipped songs or offline save status.
public struct ShortcutCreatePlaylistResult: Hashable, Sendable, Codable {
    public var playlist: PlaylistRef
    public var skippedCount: Int
    public var skippedNote: String?
    public var localOnly: Bool

    public init(
        playlist: PlaylistRef,
        skippedCount: Int = 0,
        skippedNote: String? = nil,
        localOnly: Bool = false
    ) {
        self.playlist = playlist
        self.skippedCount = skippedCount
        self.skippedNote = skippedNote
        self.localOnly = localOnly
    }

    public var dialog: String {
        var parts: [String] = []
        if playlist.songCount > 0 {
            let tail = localOnly ? " on this device. It will sync when online." : "."
            parts.append("Created playlist \"\(playlist.name)\" with \(playlist.subtitle)\(tail)")
        } else {
            let tail = localOnly ? " on this device. It will sync when online." : "."
            parts.append("Created playlist \"\(playlist.name)\"\(tail)")
        }
        if skippedCount > 0 {
            if let note = skippedNote, !note.isEmpty {
                parts.append(note)
            } else {
                let noun = skippedCount == 1 ? "1 song was" : "\(skippedCount) songs were"
                parts.append("\(noun) skipped.")
            }
        }
        return parts.joined(separator: " ")
    }
}

/// Generic success-or-error result returned from `OctoIntentHost` to Shortcut intents.
public enum ShortcutResult<Value: Sendable>: Sendable {
    case ok(Value)
    case error(String)
}
