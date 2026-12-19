import Foundation

/// The lyrics pane's last shown answer for the playing song, so a passing "hidden" from the feed
/// (the pane closing and opening again on the same song) never blanks lyrics that are still there.
/// A new song lets go of it, and the listener hiding a song's lyrics (`hiddenForSong`) always shows.
public struct LyricsHold: Equatable, Sendable {
    public private(set) var state: LyricsState
    public private(set) var songId: String?

    public static let empty = LyricsHold(state: .hidden, songId: nil)

    public init(state: LyricsState, songId: String?) {
        self.state = state
        self.songId = songId
    }

    /// The hold after the feed says `next` while `songId` plays.
    public func noting(_ next: LyricsState, songId: String?) -> LyricsHold {
        if songId != self.songId { return LyricsHold(state: next, songId: songId) }
        if next == .hidden { return self }
        return LyricsHold(state: next, songId: songId)
    }

    /// What the pane shows for the feed's `state` while `songId` plays.
    public func shown(_ state: LyricsState, songId: String?) -> LyricsState {
        state == .hidden && songId == self.songId ? self.state : state
    }
}
