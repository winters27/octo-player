import Foundation
import OctoSystem

/// What the app does for the intents. The app hands one to `OctoIntentHost` as it starts; an
/// intent run where there is none (a widget's own process) does nothing.
@MainActor
public protocol OctoIntentHandling: AnyObject {
    /// Carries out a widget button or a quick play start. Answers the words to say when there
    /// was nothing to play.
    func run(_ command: WidgetCommand) async -> String?
    /// Plays what the words name by the voice rules; nil or empty words shuffle everything.
    func playMusic(_ text: String?) async -> String?
    /// Plays one library item.
    func play(_ item: MusicItemRef) async -> String?
    /// Starts radio from one library item.
    func startRadio(_ item: MusicItemRef) async -> String?
    /// Library items whose names hold the words.
    func find(_ text: String) async -> [MusicItemRef]
    /// The items Siri should know by name.
    func suggestions() async -> [MusicItemRef]
    /// The items with these ids, those still in the library.
    func items(_ ids: [String]) async -> [MusicItemRef]

    // MARK: Shortcuts

    /// Searches library and/or online songs ranked for Shortcuts.
    func searchSongs(title: String, artist: String?, scope: ShortcutSearchScope, limit: Int) async -> ShortcutResult<[ShortcutSongRef]>
    /// Looks up songs by their ids (library, online find, or current playing item).
    func songs(ids: [String]) async -> [ShortcutSongRef]
    /// Suggested library songs for Shortcuts pickers.
    func suggestedSongs() async -> [ShortcutSongRef]
    /// Adds a song (by selection or by title and artist) to the library and optionally to a playlist.
    func addSongToLibrary(
        song: ShortcutSongRef?,
        title: String?,
        artist: String?,
        playlist: PlaylistRef?,
        waitForDownload: Bool
    ) async -> ShortcutAddOutcome
    /// Adds a song to an existing playlist and awaits persistence and sync.
    func addSongToPlaylist(_ song: ShortcutSongRef, playlist: PlaylistRef) async -> ShortcutResult<String>
    /// Creates a new playlist (optionally with songs) and awaits persistence and sync.
    func createPlaylist(name: String, songs: [ShortcutSongRef]) async -> ShortcutResult<ShortcutCreatePlaylistResult>
    /// Lists all user playlists.
    func playlists() async -> [PlaylistRef]
    /// Lists only playlists the user can add songs to.
    func writablePlaylists() async -> [PlaylistRef]
    /// Lists user playlists matching `text`.
    func playlists(matching text: String) async -> [PlaylistRef]
    /// Looks up user playlists by id.
    func playlists(ids: [String]) async -> [PlaylistRef]
    /// Toggles playback between playing and paused.
    func togglePlayPause() async -> String?
    /// Plays one song (library or online find).
    func playSong(_ song: ShortcutSongRef) async -> String?
    /// Queues one song to play next.
    func playNext(_ song: ShortcutSongRef) async -> String?
    /// Adds one song to the end of the queue.
    func addToQueue(_ song: ShortcutSongRef) async -> String?
    /// Sets shuffle on or off.
    func setShuffle(_ enabled: Bool) async -> String?
    /// Sets repeat mode to off, all, or one.
    func setRepeat(_ choice: ShortcutRepeatChoice) async -> String?
    /// Likes the currently playing library song and awaits persistence and sync.
    func likeCurrentSong() async -> ShortcutResult<String>
    /// Returns the song currently playing, if any.
    func currentSong() async -> ShortcutResult<ShortcutSongRef?>
}

/// Where the intents reach the app.
@MainActor
public enum OctoIntentHost {
    public static weak var handler: (any OctoIntentHandling)?
    /// The app's own wait, set as it starts: a few seconds at most for its parts, answering how
    /// ready it is then. The widgets' process, which runs no app, sets none.
    public static var waitForApp: (@MainActor () async -> AppReadiness)?

    /// The handler: through the app's own wait when it set one, else waiting up to three seconds
    /// for an app started for the intent to be ready.
    static func ready() async -> (any OctoIntentHandling)? {
        if let waitForApp = Self.waitForApp {
            _ = await waitForApp()
            return handler
        }
        var waits = 0
        while handler == nil && waits < 30 {
            try? await Task.sleep(for: .milliseconds(100))
            waits += 1
        }
        return handler
    }

    /// What a play intent reaches: the handler; once the app's own wait ended with none, the
    /// words for why; with no app at all, nothing.
    private enum Reach {
        case handler(any OctoIntentHandling)
        case words(String)
        case noApp
    }

    private static func reach() async -> Reach {
        guard let waitForApp = Self.waitForApp else {
            guard let handler = await ready() else { return .noApp }
            return .handler(handler)
        }
        let readiness = await waitForApp()
        if let handler = Self.handler { return .handler(handler) }
        return .words(words(for: readiness))
    }

    /// The words a play intent says when the app's wait ended with no handler.
    static func words(for readiness: AppReadiness) -> String { readiness.words }

    static func run(_ command: WidgetCommand) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.run(command)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func playMusic(_ text: String?) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.playMusic(text)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func play(_ item: MusicItemRef) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.play(item)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func startRadio(_ item: MusicItemRef) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.startRadio(item)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func find(_ text: String) async -> [MusicItemRef] { await ready()?.find(text) ?? [] }
    static func suggestions() async -> [MusicItemRef] { await ready()?.suggestions() ?? [] }
    static func items(_ ids: [String]) async -> [MusicItemRef] { await ready()?.items(ids) ?? [] }

    // MARK: Shortcuts

    private static let appUnavailable = "Open Octo and try again."

    public static func searchSongs(title: String, artist: String?, scope: ShortcutSearchScope, limit: Int) async -> ShortcutResult<[ShortcutSongRef]> {
        switch await reach() {
        case .handler(let handler): return await handler.searchSongs(title: title, artist: artist, scope: scope, limit: limit)
        case .words(let words): return .error(words)
        case .noApp: return .error(appUnavailable)
        }
    }

    public static func querySongs(matching text: String) async -> [ShortcutSongRef] {
        guard let handler = await ready() else { return [] }
        switch await handler.searchSongs(title: text, artist: nil, scope: .all, limit: 15) {
        case .ok(let songs): return songs
        case .error: return []
        }
    }

    public static func songs(ids: [String]) async -> [ShortcutSongRef] { await ready()?.songs(ids: ids) ?? [] }
    public static func suggestedSongs() async -> [ShortcutSongRef] { await ready()?.suggestedSongs() ?? [] }

    public static func addSongToLibrary(
        song: ShortcutSongRef?,
        title: String?,
        artist: String?,
        playlist: PlaylistRef?,
        waitForDownload: Bool
    ) async -> ShortcutAddOutcome {
        switch await reach() {
        case .handler(let handler):
            return await handler.addSongToLibrary(
                song: song,
                title: title,
                artist: artist,
                playlist: playlist,
                waitForDownload: waitForDownload
            )
        case .words(let words):
            return ShortcutAddOutcome(status: .failed(words))
        case .noApp:
            return ShortcutAddOutcome(status: .failed(appUnavailable))
        }
    }

    public static func addSongToPlaylist(_ song: ShortcutSongRef, playlist: PlaylistRef) async -> ShortcutResult<String> {
        switch await reach() {
        case .handler(let handler): return await handler.addSongToPlaylist(song, playlist: playlist)
        case .words(let words): return .error(words)
        case .noApp: return .error(appUnavailable)
        }
    }

    public static func createPlaylist(name: String, songs: [ShortcutSongRef]) async -> ShortcutResult<ShortcutCreatePlaylistResult> {
        switch await reach() {
        case .handler(let handler): return await handler.createPlaylist(name: name, songs: songs)
        case .words(let words): return .error(words)
        case .noApp: return .error(appUnavailable)
        }
    }

    public static func getPlaylists() async -> ShortcutResult<[PlaylistRef]> {
        switch await reach() {
        case .handler(let handler): return .ok(await handler.playlists())
        case .words(let words): return .error(words)
        case .noApp: return .error(appUnavailable)
        }
    }

    public static func playlists() async -> [PlaylistRef] { await ready()?.playlists() ?? [] }
    public static func writablePlaylists() async -> [PlaylistRef] { await ready()?.writablePlaylists() ?? [] }
    public static func playlists(matching text: String) async -> [PlaylistRef] { await ready()?.playlists(matching: text) ?? [] }
    public static func playlists(ids: [String]) async -> [PlaylistRef] { await ready()?.playlists(ids: ids) ?? [] }

    public static func togglePlayPause() async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.togglePlayPause()
        case .words(let words): return words
        case .noApp: return appUnavailable
        }
    }

    public static func playSong(_ song: ShortcutSongRef) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.playSong(song)
        case .words(let words): return words
        case .noApp: return appUnavailable
        }
    }

    public static func playNext(_ song: ShortcutSongRef) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.playNext(song)
        case .words(let words): return words
        case .noApp: return appUnavailable
        }
    }

    public static func addToQueue(_ song: ShortcutSongRef) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.addToQueue(song)
        case .words(let words): return words
        case .noApp: return appUnavailable
        }
    }

    public static func setShuffle(_ enabled: Bool) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.setShuffle(enabled)
        case .words(let words): return words
        case .noApp: return appUnavailable
        }
    }

    public static func setRepeat(_ choice: ShortcutRepeatChoice) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.setRepeat(choice)
        case .words(let words): return words
        case .noApp: return appUnavailable
        }
    }

    public static func likeCurrentSong() async -> ShortcutResult<String> {
        switch await reach() {
        case .handler(let handler): return await handler.likeCurrentSong()
        case .words(let words): return .error(words)
        case .noApp: return .error(appUnavailable)
        }
    }

    public static func currentSong() async -> ShortcutResult<ShortcutSongRef?> {
        switch await reach() {
        case .handler(let handler): return await handler.currentSong()
        case .words(let words): return .error(words)
        case .noApp: return .error(appUnavailable)
        }
    }
}

/// Nothing to play: the words Siri says instead.
struct NothingToPlay: Error, CustomLocalizedStringResourceConvertible {
    let words: String

    var localizedStringResource: LocalizedStringResource { LocalizedStringResource(stringLiteral: words) }
}

/// Plain user-facing error thrown by Shortcuts actions when an operation fails or is refused.
public struct ShortcutActionError: Error, CustomLocalizedStringResourceConvertible {
    public let words: String

    public init(words: String) {
        self.words = words
    }

    public var localizedStringResource: LocalizedStringResource { LocalizedStringResource(stringLiteral: words) }
}
