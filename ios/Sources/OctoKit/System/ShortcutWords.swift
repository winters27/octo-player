import Foundation
import OctoWords

/// The sentences Siri and the Shortcuts app say back after an Octo action, in the app's language.
public enum ShortcutWords {
    /// How a song reached the library.
    public enum AddedHow: Sendable {
        case alreadyInLibrary, downloaded, requested, saved
    }

    /// What happened with the playlist an added song was also meant for.
    public enum PlaylistPart: Sendable, Equatable {
        case none
        case alreadyIn(String)
        case added(String, offline: Bool)
        case note(String)
    }

    /// How a playlist, album or artist was started.
    public enum CollectionMove: Sendable {
        case play, shuffle, playNext, addToQueue
    }

    /// What was started, for naming it back.
    public enum CollectionKind: Sendable, Equatable {
        case album(artist: String)
        case artist
        case playlist
    }

    public static func quoted(_ text: String, strings: OctoCatalog = OctoStrings.shared.current) -> String {
        strings.get("siri.quoted", ["name": text])
    }

    /// "Downloaded "One More Time" to your library. Added it to "Party"."
    public static func addDialog(
        _ how: AddedHow,
        songTitle: String?,
        playlist: PlaylistPart,
        strings: OctoCatalog = OctoStrings.shared.current
    ) -> String {
        let name = songTitle.map { quoted($0, strings: strings) } ?? strings.get("siri.the_song")
        let first = switch how {
        case .alreadyInLibrary: strings.get("siri.add.already_in_library", ["name": name])
        case .downloaded: strings.get("siri.add.downloaded", ["name": name])
        case .requested: strings.get("siri.add.requested", ["name": name])
        case .saved: strings.get("siri.add.saved", ["name": name])
        }
        let second: String? = switch playlist {
        case .none: nil
        case .alreadyIn(let list): strings.get("siri.add.playlist_already", ["playlist": list])
        case .added(let list, offline: false): strings.get("siri.add.playlist_added", ["playlist": list])
        case .added(let list, offline: true): strings.get("siri.add.playlist_added_offline", ["playlist": list])
        case .note(let note): note.isEmpty ? nil : note
        }
        return [first, second].compactMap { $0 }.joined(separator: " ")
    }

    /// "Created playlist "Gym" with 12 songs." and, when some were left out, how many.
    public static func createdPlaylistDialog(
        name: String,
        songCount: Int,
        offline: Bool,
        skippedCount: Int,
        skippedNote: String?,
        strings: OctoCatalog = OctoStrings.shared.current
    ) -> String {
        let songs = strings.plural("count.songs", count: songCount)
        let created = switch (songCount > 0, offline) {
        case (true, false): strings.get("siri.created_playlist_with", ["name": name, "songs": songs])
        case (true, true): strings.get("siri.created_playlist_with_offline", ["name": name, "songs": songs])
        case (false, false): strings.get("siri.created_playlist", ["name": name])
        case (false, true): strings.get("siri.created_playlist_offline", ["name": name])
        }
        guard skippedCount > 0 else { return created }
        let skipped = skippedNote.flatMap { $0.isEmpty ? nil : $0 } ?? strings.plural("siri.songs_skipped", count: skippedCount)
        return created + " " + skipped
    }

    /// When a sleep timer stops the music, for "Sleep timer set: 30 minutes left."
    public static func sleepWhen(_ state: SleepState, strings: OctoCatalog = OctoStrings.shared.current) -> String {
        switch state {
        case .off: strings.get("siri.sleep_when_off")
        case .counting(let remainingMs): strings.plural("siri.sleep_when_minutes", count: (remainingMs + 59_999) / 60_000)
        case .endOfSong: strings.get("siri.sleep_when_end_of_song")
        case .songs(let left): strings.plural("siri.sleep_when_songs", count: left)
        case .afterSong(_, let title): strings.get("siri.sleep_when_after_song", ["title": title])
        }
    }

    /// "Playing "Gym Mix"." When the name also fit another one closely, it names the pick fully
    /// ("Playing "Believe" by Cher.") and says how to ask for another.
    public static func collectionDialog(
        _ move: CollectionMove,
        name: String,
        kind: CollectionKind,
        ambiguous: Bool,
        strings: OctoCatalog = OctoStrings.shared.current
    ) -> String {
        let label: String
        if ambiguous, case .album(let artist) = kind, !artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            label = strings.get("siri.album_by", ["album": name, "artist": artist])
        } else {
            label = quoted(name, strings: strings)
        }
        let sentence = switch move {
        case .play: strings.get("siri.playing", ["name": label])
        case .shuffle: strings.get("siri.shuffling", ["name": label])
        case .playNext: strings.get("siri.queued_next", ["name": label])
        case .addToQueue: strings.get("siri.queued_end", ["name": label])
        }
        guard ambiguous else { return sentence }
        let hint = switch kind {
        case .album: strings.get("siri.hint_add_artist")
        case .artist, .playlist: strings.get("siri.hint_full_name")
        }
        return sentence + " " + hint
    }
}
