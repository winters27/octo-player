import AppIntents
import Foundation
import OctoIntents
import OctoSystem

// MARK: - Entities & Queries

/// A song returned from search, currently playing, or passed into library, playlist, or playback
/// actions in iOS Shortcuts.
struct SongEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Song" }
    static var defaultQuery: SongEntityQuery { SongEntityQuery() }

    let id: String
    let ref: ShortcutSongRef

    @Property(title: "Title")
    var title: String

    @Property(title: "Artist")
    var artist: String

    @Property(title: "Album")
    var album: String

    @Property(title: "In Library")
    var inLibrary: Bool

    init(_ ref: ShortcutSongRef) {
        self.id = ref.id
        self.ref = ref
        self.title = ref.title
        self.artist = ref.artist
        self.album = ref.album
        self.inLibrary = ref.inLibrary
    }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(
            title: "\(ref.title)",
            subtitle: "\(ref.subtitle)",
            image: .init(systemName: ref.inLibrary ? "music.note" : "icloud.and.arrow.down")
        )
    }
}

/// Finds songs by id, search text, or recent library suggestions for Shortcuts.
struct SongEntityQuery: EntityStringQuery {
    func entities(for identifiers: [String]) async throws -> [SongEntity] {
        await OctoIntentHost.songs(ids: identifiers).map(SongEntity.init)
    }

    func entities(matching string: String) async throws -> [SongEntity] {
        await OctoIntentHost.querySongs(matching: string).map(SongEntity.init)
    }

    func suggestedEntities() async throws -> [SongEntity] {
        await OctoIntentHost.suggestedSongs().map(SongEntity.init)
    }
}

/// One of the listener's playlists in Octo.
struct PlaylistEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Playlist" }
    static var defaultQuery: PlaylistEntityQuery { PlaylistEntityQuery() }

    let id: String
    let ref: PlaylistRef

    @Property(title: "Name")
    var name: String

    @Property(title: "Song Count")
    var songCount: Int

    init(_ ref: PlaylistRef) {
        self.id = ref.id
        self.ref = ref
        self.name = ref.name
        self.songCount = ref.songCount
    }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(
            title: "\(ref.name)",
            subtitle: "\(ref.subtitle)",
            image: .init(systemName: "music.note.list")
        )
    }
}

/// Lists and searches all user playlists for Shortcuts.
struct PlaylistEntityQuery: EntityStringQuery {
    func entities(for identifiers: [String]) async throws -> [PlaylistEntity] {
        await OctoIntentHost.playlists(ids: identifiers).map(PlaylistEntity.init)
    }

    func entities(matching string: String) async throws -> [PlaylistEntity] {
        await OctoIntentHost.playlists(matching: string).map(PlaylistEntity.init)
    }

    func suggestedEntities() async throws -> [PlaylistEntity] {
        await OctoIntentHost.playlists().map(PlaylistEntity.init)
    }
}

/// Supplies only playlists that the user can add songs to (excluding read-only family and import
/// playlists) for playlist-mutating Shortcuts actions.
struct WritablePlaylistOptionsProvider: DynamicOptionsProvider {
    func results() async throws -> [PlaylistEntity] {
        await OctoIntentHost.writablePlaylists().map(PlaylistEntity.init)
    }
}

// MARK: - Enums

/// Catalog scope selectable in `SearchSongsIntent`.
enum ShortcutSearchScopeEnum: String, AppEnum {
    case all
    case library
    case online

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Search Scope" }
    static var caseDisplayRepresentations: [ShortcutSearchScopeEnum: DisplayRepresentation] {
        [
            .all: "All",
            .library: "Library Only",
            .online: "Online Only",
        ]
    }

    var scope: ShortcutSearchScope {
        switch self {
        case .all: .all
        case .library: .library
        case .online: .online
        }
    }
}

/// Repeat mode selectable in `SetRepeatIntent`.
enum ShortcutRepeatEnum: String, AppEnum {
    case off
    case all
    case one

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Repeat Mode" }
    static var caseDisplayRepresentations: [ShortcutRepeatEnum: DisplayRepresentation] {
        [
            .off: "Off",
            .all: "All",
            .one: "One",
        ]
    }

    var choice: ShortcutRepeatChoice {
        switch self {
        case .off: .off
        case .all: .all
        case .one: .one
        }
    }
}

/// On/off toggle selectable in `SetShuffleIntent` so Shortcuts summaries read naturally.
enum ShortcutToggleEnum: String, AppEnum {
    case on
    case off

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Shuffle State" }
    static var caseDisplayRepresentations: [ShortcutToggleEnum: DisplayRepresentation] {
        [
            .on: "on",
            .off: "off",
        ]
    }

    var isOn: Bool { self == .on }
}

// MARK: - Search, Library & Playlist Actions

/// Searches the library and/or online server catalog for songs and returns ranked results.
struct SearchSongsIntent: AppIntent {
    static var title: LocalizedStringResource { "Search Songs" }
    static var description: IntentDescription {
        IntentDescription("Searches your Octo library and online catalog for songs.")
    }

    @Parameter(title: "Title or Query", requestValueDialog: IntentDialog("What song do you want to search for?"))
    var title: String

    @Parameter(title: "Artist")
    var artist: String?

    @Parameter(title: "Scope", default: .all)
    var scope: ShortcutSearchScopeEnum

    @Parameter(title: "Limit", default: 10, inclusiveRange: (1, 25))
    var limit: Int

    static var parameterSummary: some ParameterSummary {
        Summary("Search for \(\.$title)") {
            \.$artist
            \.$scope
            \.$limit
        }
    }

    init() {}

    init(title: String, artist: String? = nil, scope: ShortcutSearchScopeEnum = .all, limit: Int = 10) {
        self.title = title
        self.artist = artist
        self.scope = scope
        self.limit = limit
    }

    func perform() async throws -> some IntentResult & ReturnsValue<[SongEntity]> {
        let clamped = min(max(limit, 1), 25)
        switch await OctoIntentHost.searchSongs(title: title, artist: artist, scope: scope.scope, limit: clamped) {
        case .ok(let songs):
            return .result(value: songs.map(SongEntity.init))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Adds a song to the library (accepting either a previous song result or title + artist such as
/// from Shazam) and optionally adds it to a chosen playlist.
struct AddSongToLibraryIntent: AppIntent {
    static var title: LocalizedStringResource { "Add Song to Library" }
    static var description: IntentDescription {
        IntentDescription("Finds a song by selection or by title and artist, adds it to your library, and optionally adds it to a playlist.")
    }

    @Parameter(title: "Song", inputConnectionBehavior: .connectToPreviousIntentResult)
    var song: SongEntity?

    @Parameter(title: "Title")
    var title: String?

    @Parameter(title: "Artist")
    var artist: String?

    @Parameter(title: "Playlist", optionsProvider: WritablePlaylistOptionsProvider())
    var playlist: PlaylistEntity?

    @Parameter(title: "Wait for Download", default: false)
    var waitForDownload: Bool

    static var parameterSummary: some ParameterSummary {
        When(\.$song, .hasAnyValue) {
            Summary("Add \(\.$song) to library") {
                \.$playlist
                \.$waitForDownload
            }
        } otherwise: {
            Summary("Add \(\.$title) by \(\.$artist) to library") {
                \.$song
                \.$playlist
                \.$waitForDownload
            }
        }
    }

    init() {}

    init(
        song: SongEntity? = nil,
        title: String? = nil,
        artist: String? = nil,
        playlist: PlaylistEntity? = nil,
        waitForDownload: Bool = false
    ) {
        self.song = song
        self.title = title
        self.artist = artist
        self.playlist = playlist
        self.waitForDownload = waitForDownload
    }

    func perform() async throws -> some IntentResult & ReturnsValue<SongEntity> & ProvidesDialog {
        var effectiveTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if song == nil && effectiveTitle.isEmpty {
            let asked = try await $title.requestValue(IntentDialog("What song do you want to add?"))
            effectiveTitle = asked.trimmingCharacters(in: .whitespacesAndNewlines)
            if effectiveTitle.isEmpty {
                throw ShortcutActionError(words: "Provide a song or a song title.")
            }
        }
        let outcome = await OctoIntentHost.addSongToLibrary(
            song: song?.ref,
            title: effectiveTitle.isEmpty ? nil : effectiveTitle,
            artist: artist,
            playlist: playlist?.ref,
            waitForDownload: waitForDownload
        )
        if let error = outcome.errorMessage {
            throw ShortcutActionError(words: error)
        }
        guard let resolved = outcome.song else {
            throw ShortcutActionError(words: "Could not resolve the song.")
        }
        return .result(value: SongEntity(resolved), dialog: IntentDialog(stringLiteral: outcome.dialog))
    }
}

/// Adds a song to an existing Octo playlist, waiting for local save and server sync.
struct AddSongToPlaylistIntent: AppIntent {
    static var title: LocalizedStringResource { "Add Song to Playlist" }
    static var description: IntentDescription {
        IntentDescription("Adds a song to one of your Octo playlists.")
    }

    @Parameter(title: "Song", requestValueDialog: IntentDialog("Which song should be added?"))
    var song: SongEntity

    @Parameter(
        title: "Playlist",
        requestValueDialog: IntentDialog("Which playlist should it be added to?"),
        optionsProvider: WritablePlaylistOptionsProvider()
    )
    var playlist: PlaylistEntity

    static var parameterSummary: some ParameterSummary {
        Summary("Add \(\.$song) to \(\.$playlist)")
    }

    init() {}

    init(song: SongEntity, playlist: PlaylistEntity) {
        self.song = song
        self.playlist = playlist
    }

    func perform() async throws -> some IntentResult & ProvidesDialog {
        switch await OctoIntentHost.addSongToPlaylist(song.ref, playlist: playlist.ref) {
        case .ok(let dialog):
            return .result(dialog: IntentDialog(stringLiteral: dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Creates a new Octo playlist, optionally populated with songs, and waits for persistence.
struct CreatePlaylistIntent: AppIntent {
    static var title: LocalizedStringResource { "Create Playlist" }
    static var description: IntentDescription {
        IntentDescription("Creates a new playlist in Octo, optionally with songs.")
    }

    @Parameter(title: "Name", requestValueDialog: IntentDialog("What should the playlist be named?"))
    var name: String

    @Parameter(title: "Songs")
    var songs: [SongEntity]?

    static var parameterSummary: some ParameterSummary {
        Summary("Create playlist \(\.$name)") {
            \.$songs
        }
    }

    init() {}

    init(name: String, songs: [SongEntity]? = nil) {
        self.name = name
        self.songs = songs
    }

    func perform() async throws -> some IntentResult & ReturnsValue<PlaylistEntity> & ProvidesDialog {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw ShortcutActionError(words: "Provide a name for the playlist.")
        }
        switch await OctoIntentHost.createPlaylist(name: trimmed, songs: (songs ?? []).map(\.ref)) {
        case .ok(let result):
            return .result(value: PlaylistEntity(result.playlist), dialog: IntentDialog(stringLiteral: result.dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Returns all of the user's playlists in Octo.
struct GetPlaylistsIntent: AppIntent {
    static var title: LocalizedStringResource { "Get Playlists" }
    static var description: IntentDescription {
        IntentDescription("Returns all of your playlists in Octo.")
    }

    init() {}

    func perform() async throws -> some IntentResult & ReturnsValue<[PlaylistEntity]> {
        switch await OctoIntentHost.getPlaylists() {
        case .ok(let lists):
            return .result(value: lists.map(PlaylistEntity.init))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

// MARK: - Playback, Queue & Now Playing Actions

/// Toggles playback between playing and paused.
struct TogglePlayPauseIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Play or Pause" }
    static var description: IntentDescription {
        IntentDescription("Toggles playback between playing and paused in Octo.")
    }

    init() {}

    func perform() async throws -> some IntentResult {
        if let words = await OctoIntentHost.togglePlayPause() {
            throw ShortcutActionError(words: words)
        }
        return .result()
    }
}

/// Plays a specific song (from the library or online search).
struct PlaySongIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Play Song" }
    static var description: IntentDescription {
        IntentDescription("Plays a specific song from your library or online search.")
    }

    @Parameter(title: "Song", requestValueDialog: IntentDialog("Which song do you want to play?"))
    var song: SongEntity

    static var parameterSummary: some ParameterSummary {
        Summary("Play \(\.$song)")
    }

    init() {}

    init(song: SongEntity) {
        self.song = song
    }

    func perform() async throws -> some IntentResult {
        if let words = await OctoIntentHost.playSong(song.ref) {
            throw ShortcutActionError(words: words)
        }
        return .result()
    }
}

/// Queues a specific song to play next.
struct PlayNextIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Play Song Next" }
    static var description: IntentDescription {
        IntentDescription("Queues a song to play right after the current song.")
    }

    @Parameter(title: "Song", requestValueDialog: IntentDialog("Which song should play next?"))
    var song: SongEntity

    static var parameterSummary: some ParameterSummary {
        Summary("Play \(\.$song) next")
    }

    init() {}

    init(song: SongEntity) {
        self.song = song
    }

    func perform() async throws -> some IntentResult {
        if let words = await OctoIntentHost.playNext(song.ref) {
            throw ShortcutActionError(words: words)
        }
        return .result()
    }
}

/// Adds a specific song to the end of the playback queue.
struct AddToQueueIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Add Song to Queue" }
    static var description: IntentDescription {
        IntentDescription("Adds a song to the end of your Octo queue.")
    }

    @Parameter(title: "Song", requestValueDialog: IntentDialog("Which song should be added to the queue?"))
    var song: SongEntity

    static var parameterSummary: some ParameterSummary {
        Summary("Add \(\.$song) to queue")
    }

    init() {}

    init(song: SongEntity) {
        self.song = song
    }

    func perform() async throws -> some IntentResult {
        if let words = await OctoIntentHost.addToQueue(song.ref) {
            throw ShortcutActionError(words: words)
        }
        return .result()
    }
}

/// Turns shuffle on or off for the playback queue.
struct SetShuffleIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Set Shuffle" }
    static var description: IntentDescription {
        IntentDescription("Turns shuffle on or off for the playback queue.")
    }

    @Parameter(title: "Shuffle", default: .on)
    var state: ShortcutToggleEnum

    static var parameterSummary: some ParameterSummary {
        Summary("Turn shuffle \(\.$state)")
    }

    init() {}

    init(state: ShortcutToggleEnum) {
        self.state = state
    }

    func perform() async throws -> some IntentResult {
        if let words = await OctoIntentHost.setShuffle(state.isOn) {
            throw ShortcutActionError(words: words)
        }
        return .result()
    }
}

/// Sets the repeat mode to off, all, or one.
struct SetRepeatIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Set Repeat" }
    static var description: IntentDescription {
        IntentDescription("Sets the repeat mode to off, all, or one.")
    }

    @Parameter(title: "Repeat", default: .all)
    var mode: ShortcutRepeatEnum

    static var parameterSummary: some ParameterSummary {
        Summary("Set repeat to \(\.$mode)")
    }

    init() {}

    init(mode: ShortcutRepeatEnum) {
        self.mode = mode
    }

    func perform() async throws -> some IntentResult {
        if let words = await OctoIntentHost.setRepeat(mode.choice) {
            throw ShortcutActionError(words: words)
        }
        return .result()
    }
}

/// Likes the currently playing library song, persisting locally and syncing to the server.
struct LikeCurrentSongIntent: AppIntent {
    static var title: LocalizedStringResource { "Like Current Song" }
    static var description: IntentDescription {
        IntentDescription("Adds the currently playing library song to your Liked songs.")
    }

    init() {}

    func perform() async throws -> some IntentResult & ProvidesDialog {
        switch await OctoIntentHost.likeCurrentSong() {
        case .ok(let dialog):
            return .result(dialog: IntentDialog(stringLiteral: dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Returns the song currently playing in Octo, or nil if nothing is loaded.
struct GetCurrentSongIntent: AppIntent {
    static var title: LocalizedStringResource { "Get Current Song" }
    static var description: IntentDescription {
        IntentDescription("Returns the song currently playing in Octo.")
    }

    init() {}

    func perform() async throws -> some IntentResult & ReturnsValue<SongEntity?> {
        switch await OctoIntentHost.currentSong() {
        case .ok(let ref):
            return .result(value: ref.map(SongEntity.init))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}
