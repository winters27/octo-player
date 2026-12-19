import AppIntents
import Foundation
import OctoIntents
import OctoKit
import OctoSystem

/// The second line under a song, album, playlist or artist in the Shortcuts app, in the app's language.
private enum EntityLines {
    static func song(_ ref: ShortcutSongRef) -> String {
        firstFilled(ref.artist, ref.album) ?? OctoStrings.t("siri.entity_song")
    }

    static func playlist(_ ref: PlaylistRef) -> String { songsCount(ref.songCount) }

    static func album(_ ref: AlbumRef) -> String {
        let count = ref.songCount > 0 ? songsCount(ref.songCount) : nil
        let parts = [firstFilled(ref.artist), count].compactMap { $0 }
        return parts.isEmpty ? OctoStrings.t("siri.entity_album") : parts.joined(separator: " \u{00B7} ")
    }

    static func artist(_ ref: OctoSystem.ArtistRef) -> String {
        if ref.songCount > 0 { return songsCount(ref.songCount) }
        if ref.albumCount > 0 { return albumsCount(ref.albumCount) }
        return OctoStrings.t("siri.entity_artist")
    }

    private static func firstFilled(_ texts: String...) -> String? {
        texts.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.first { !$0.isEmpty }
    }
}

private extension ConfirmationActionName {
    /// A red button labeled `accept` beside Cancel, for an action with no Undo.
    static func destructive(accept: String) -> ConfirmationActionName {
        .custom(
            acceptLabel: LocalizedStringResource(stringLiteral: accept),
            acceptAlternatives: [],
            denyLabel: LocalizedStringResource(stringLiteral: OctoStrings.t("action.cancel")),
            denyAlternatives: [],
            destructive: true
        )
    }
}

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
            subtitle: "\(EntityLines.song(ref))",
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
            subtitle: "\(EntityLines.playlist(ref))",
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

/// Supplies only playlists that the user can remove songs from (honoring `familyMayRemove` and
/// excluding Octo import playlists).
struct RemovablePlaylistOptionsProvider: DynamicOptionsProvider {
    func results() async throws -> [PlaylistEntity] {
        await OctoIntentHost.removablePlaylists().map(PlaylistEntity.init)
    }
}

/// An album in the listener's Octo library or online catalog.
struct AlbumEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Album" }
    static var defaultQuery: AlbumEntityQuery { AlbumEntityQuery() }

    let id: String
    let ref: AlbumRef

    @Property(title: "Title")
    var title: String

    @Property(title: "Artist")
    var artist: String

    @Property(title: "Song Count")
    var songCount: Int

    @Property(title: "In Library")
    var inLibrary: Bool

    init(_ ref: AlbumRef) {
        self.id = ref.id
        self.ref = ref
        self.title = ref.title
        self.artist = ref.artist
        self.songCount = ref.songCount
        self.inLibrary = ref.inLibrary
    }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(
            title: "\(ref.title)",
            subtitle: "\(EntityLines.album(ref))",
            image: .init(systemName: ref.inLibrary ? "square.stack" : "icloud.and.arrow.down")
        )
    }
}

/// Finds albums by id, search text, or recent library suggestions for Shortcuts.
struct AlbumEntityQuery: EntityStringQuery {
    func entities(for identifiers: [String]) async throws -> [AlbumEntity] {
        await OctoIntentHost.albums(ids: identifiers).map(AlbumEntity.init)
    }

    func entities(matching string: String) async throws -> [AlbumEntity] {
        await OctoIntentHost.albums(matching: string).map(AlbumEntity.init)
    }

    func suggestedEntities() async throws -> [AlbumEntity] {
        await OctoIntentHost.suggestedAlbums().map(AlbumEntity.init)
    }
}

/// An artist in the listener's Octo library.
struct ArtistEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Artist" }
    static var defaultQuery: ArtistEntityQuery { ArtistEntityQuery() }

    let id: String
    let ref: OctoSystem.ArtistRef

    @Property(title: "Name")
    var name: String

    @Property(title: "Album Count")
    var albumCount: Int

    @Property(title: "Song Count")
    var songCount: Int

    init(_ ref: OctoSystem.ArtistRef) {
        self.id = ref.id
        self.ref = ref
        self.name = ref.name
        self.albumCount = ref.albumCount
        self.songCount = ref.songCount
    }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(
            title: "\(ref.name)",
            subtitle: "\(EntityLines.artist(ref))",
            image: .init(systemName: "music.mic")
        )
    }
}

/// Finds artists by id, search text, or top library suggestions for Shortcuts.
struct ArtistEntityQuery: EntityStringQuery {
    func entities(for identifiers: [String]) async throws -> [ArtistEntity] {
        await OctoIntentHost.artists(ids: identifiers).map(ArtistEntity.init)
    }

    func entities(matching string: String) async throws -> [ArtistEntity] {
        await OctoIntentHost.artists(matching: string).map(ArtistEntity.init)
    }

    func suggestedEntities() async throws -> [ArtistEntity] {
        await OctoIntentHost.suggestedArtists().map(ArtistEntity.init)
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

/// Queue placement selectable in variable-composable playback intents.
enum ShortcutQueueModeEnum: String, AppEnum {
    case playNow
    case playNext
    case addToQueue

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Playback Mode" }
    static var caseDisplayRepresentations: [ShortcutQueueModeEnum: DisplayRepresentation] {
        [
            .playNow: "Play Now",
            .playNext: "Play Next",
            .addToQueue: "Add to Queue",
        ]
    }

    var mode: ShortcutQueueMode {
        switch self {
        case .playNow: .playNow
        case .playNext: .playNext
        case .addToQueue: .addToQueue
        }
    }
}

/// Queue clear scope selectable in `ClearQueueIntent`.
enum ShortcutClearQueueScopeEnum: String, AppEnum {
    case upcoming
    case all

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Clear Scope" }
    static var caseDisplayRepresentations: [ShortcutClearQueueScopeEnum: DisplayRepresentation] {
        [
            .upcoming: "Upcoming Songs",
            .all: "Entire Queue",
        ]
    }

    var scope: ShortcutClearQueueScope {
        switch self {
        case .upcoming: .upcoming
        case .all: .all
        }
    }
}

/// Sleep timer mode selectable in `SetSleepTimerIntent`.
enum ShortcutSleepTimerModeEnum: String, AppEnum {
    case minutes
    case endOfSong
    case afterSongs
    case off

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Sleep Timer Mode" }
    static var caseDisplayRepresentations: [ShortcutSleepTimerModeEnum: DisplayRepresentation] {
        [
            .minutes: "Minutes",
            .endOfSong: "End of Current Song",
            .afterSongs: "After Songs",
            .off: "Off",
        ]
    }

    var mode: ShortcutSleepTimerMode {
        switch self {
        case .minutes: .minutes
        case .endOfSong: .endOfSong
        case .afterSongs: .afterSongs
        case .off: .off
        }
    }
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
            let asked = try await $title.requestValue(IntentDialog(stringLiteral: OctoStrings.t("siri.ask_song_to_add")))
            effectiveTitle = asked.trimmingCharacters(in: .whitespacesAndNewlines)
            if effectiveTitle.isEmpty {
                throw ShortcutActionError(words: OctoStrings.t("siri.provide_song"))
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
            throw ShortcutActionError(words: OctoStrings.t("siri.could_not_resolve_song"))
        }
        return .result(value: SongEntity(resolved), dialog: IntentDialog(stringLiteral: Self.words(for: outcome)))
    }

    /// The outcome said in the app's language; a failure is thrown before this, so it never names one.
    static func words(for outcome: ShortcutAddOutcome) -> String {
        let how: ShortcutWords.AddedHow
        switch outcome.status {
        case .refused(let reason), .failed(let reason): return reason
        case .alreadyInLibrary: how = .alreadyInLibrary
        case .downloaded: how = .downloaded
        case .downloadRequested: how = .requested
        case .saved: how = .saved
        }
        if let playlistError = outcome.playlistError { return playlistError }
        let note = outcome.playlistNote ?? ""
        let playlist: ShortcutWords.PlaylistPart = if outcome.playlistAlreadyPresent && !note.isEmpty {
            .alreadyIn(note)
        } else if outcome.playlistAdded && !note.isEmpty {
            .added(note, offline: outcome.playlistLocalOnly)
        } else if !note.isEmpty {
            .note(note)
        } else {
            .none
        }
        return ShortcutWords.addDialog(how, songTitle: outcome.song?.title, playlist: playlist)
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
            throw ShortcutActionError(words: OctoStrings.t("siri.provide_playlist_name"))
        }
        switch await OctoIntentHost.createPlaylist(name: trimmed, songs: (songs ?? []).map(\.ref)) {
        case .ok(let result):
            let words = ShortcutWords.createdPlaylistDialog(
                name: result.playlist.name,
                songCount: result.playlist.songCount,
                offline: result.localOnly,
                skippedCount: result.skippedCount,
                skippedNote: result.skippedNote
            )
            return .result(value: PlaylistEntity(result.playlist), dialog: IntentDialog(stringLiteral: words))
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
struct TogglePlayPauseIntent: AppIntent, AudioPlaybackIntent {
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
struct PlaySongIntent: AppIntent, AudioPlaybackIntent {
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
struct PlayNextIntent: AppIntent, AudioPlaybackIntent {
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
struct AddToQueueIntent: AppIntent, AudioPlaybackIntent {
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
struct SetShuffleIntent: AppIntent, AudioPlaybackIntent {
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
struct SetRepeatIntent: AppIntent, AudioPlaybackIntent {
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

/// Removes a song (or the currently playing song) from one of your Octo playlists.
struct RemoveSongFromPlaylistIntent: AppIntent {
    static var title: LocalizedStringResource { "Remove Song from Playlist" }
    static var description: IntentDescription {
        IntentDescription("Removes a song or the currently playing song from one of your Octo playlists.")
    }

    @Parameter(title: "Song", inputConnectionBehavior: .connectToPreviousIntentResult)
    var song: SongEntity?

    @Parameter(title: "Title")
    var title: String?

    @Parameter(title: "Artist")
    var artist: String?

    @Parameter(
        title: "Playlist",
        requestValueDialog: IntentDialog("Which playlist should the song be removed from?"),
        optionsProvider: RemovablePlaylistOptionsProvider()
    )
    var playlist: PlaylistEntity

    @Parameter(title: "Remove All Copies", default: true)
    var removeAllCopies: Bool

    static var parameterSummary: some ParameterSummary {
        When(\.$song, .hasAnyValue) {
            Summary("Remove \(\.$song) from \(\.$playlist)") {
                \.$removeAllCopies
            }
        } otherwise: {
            When(\.$title, .hasAnyValue) {
                Summary("Remove \(\.$title) from \(\.$playlist)") {
                    \.$song
                    \.$artist
                    \.$removeAllCopies
                }
            } otherwise: {
                Summary("Remove current song from \(\.$playlist)") {
                    \.$song
                    \.$title
                    \.$artist
                    \.$removeAllCopies
                }
            }
        }
    }

    init() {}

    init(
        song: SongEntity? = nil,
        title: String? = nil,
        artist: String? = nil,
        playlist: PlaylistEntity,
        removeAllCopies: Bool = true
    ) {
        self.song = song
        self.title = title
        self.artist = artist
        self.playlist = playlist
        self.removeAllCopies = removeAllCopies
    }

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let named = song?.ref.title ?? title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let question = named.isEmpty
            ? OctoStrings.t("siri.confirm_remove_current", ["playlist": playlist.ref.name])
            : OctoStrings.t("siri.confirm_remove_song", ["title": named, "playlist": playlist.ref.name])
        try await requestConfirmation(
            conditions: .lowConfidenceSource,
            actionName: .destructive(accept: OctoStrings.t("action.remove")),
            dialog: IntentDialog(stringLiteral: question)
        )
        switch await OctoIntentHost.removeSongFromPlaylist(
            song: song?.ref,
            title: title,
            artist: artist,
            playlist: playlist.ref,
            removeAllCopies: removeAllCopies
        ) {
        case .ok(let dialog):
            return .result(dialog: IntentDialog(stringLiteral: dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Removes the currently playing library song from your Liked songs, persisting locally and syncing.
struct UnlikeCurrentSongIntent: AppIntent {
    static var title: LocalizedStringResource { "Unlike Current Song" }
    static var description: IntentDescription {
        IntentDescription("Removes the currently playing library song from your Liked songs.")
    }

    init() {}

    func perform() async throws -> some IntentResult & ProvidesDialog {
        switch await OctoIntentHost.unlikeCurrentSong() {
        case .ok(let dialog):
            return .result(dialog: IntentDialog(stringLiteral: dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Returns the songs currently in the playback queue.
struct GetQueueIntent: AppIntent {
    static var title: LocalizedStringResource { "Get Queue" }
    static var description: IntentDescription {
        IntentDescription("Returns the songs in your current Octo playback queue.")
    }

    @Parameter(title: "Include Played Songs", default: false)
    var includePlayed: Bool

    static var parameterSummary: some ParameterSummary {
        Summary("Get Octo queue") {
            \.$includePlayed
        }
    }

    init() {}

    init(includePlayed: Bool = false) {
        self.includePlayed = includePlayed
    }

    func perform() async throws -> some IntentResult & ReturnsValue<[SongEntity]> {
        switch await OctoIntentHost.getQueue(includePlayed: includePlayed) {
        case .ok(let songs):
            return .result(value: songs.map(SongEntity.init))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Clears upcoming songs or the entire playback queue in Octo.
struct ClearQueueIntent: AppIntent {
    static var title: LocalizedStringResource { "Clear Queue" }
    static var description: IntentDescription {
        IntentDescription("Clears upcoming songs or the entire playback queue in Octo.")
    }

    @Parameter(title: "Scope", default: .upcoming)
    var scope: ShortcutClearQueueScopeEnum

    static var parameterSummary: some ParameterSummary {
        Summary("Clear \(\.$scope)")
    }

    init() {}

    init(scope: ShortcutClearQueueScopeEnum = .upcoming) {
        self.scope = scope
    }

    func perform() async throws -> some IntentResult & ProvidesDialog {
        if scope == .all {
            try await requestConfirmation(
                conditions: .lowConfidenceSource,
                actionName: .destructive(accept: OctoStrings.t("action.clear")),
                dialog: IntentDialog(stringLiteral: OctoStrings.t("siri.confirm_clear_queue"))
            )
        }
        switch await OctoIntentHost.clearQueue(scope: scope.scope) {
        case .ok(let dialog):
            return .result(dialog: IntentDialog(stringLiteral: dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Downloads an album for offline listening (if in your library) or requests it from your server
/// (if found online).
struct DownloadAlbumIntent: AppIntent {
    static var title: LocalizedStringResource { "Download Album" }
    static var description: IntentDescription {
        IntentDescription("Downloads a library album for offline listening or requests an online album for your library.")
    }

    @Parameter(title: "Album", inputConnectionBehavior: .connectToPreviousIntentResult)
    var album: AlbumEntity?

    @Parameter(title: "Title")
    var title: String?

    @Parameter(title: "Artist")
    var artist: String?

    static var parameterSummary: some ParameterSummary {
        When(\.$album, .hasAnyValue) {
            Summary("Download \(\.$album)")
        } otherwise: {
            Summary("Download album \(\.$title)") {
                \.$album
                \.$artist
            }
        }
    }

    init() {}

    init(album: AlbumEntity? = nil, title: String? = nil, artist: String? = nil) {
        self.album = album
        self.title = title
        self.artist = artist
    }

    func perform() async throws -> some IntentResult & ReturnsValue<AlbumEntity> & ProvidesDialog {
        let trimmedTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var chosenAlbum = album
        if chosenAlbum == nil && trimmedTitle.isEmpty {
            chosenAlbum = try await $album.requestValue(IntentDialog(stringLiteral: OctoStrings.t("siri.ask_album_download")))
        }
        switch await OctoIntentHost.downloadAlbum(
            album: chosenAlbum?.ref,
            title: trimmedTitle.isEmpty ? nil : trimmedTitle,
            artist: artist
        ) {
        case .ok(let result):
            return .result(value: AlbumEntity(result.album), dialog: IntentDialog(stringLiteral: result.dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Sets or cancels the sleep timer in Octo.
struct SetSleepTimerIntent: AppIntent {
    static var title: LocalizedStringResource { "Set Sleep Timer" }
    static var description: IntentDescription {
        IntentDescription("Sets a sleep timer by minutes, song count, end of current song, or turns it off.")
    }

    @Parameter(title: "Mode", default: .minutes)
    var mode: ShortcutSleepTimerModeEnum

    @Parameter(title: "Minutes", default: 30, inclusiveRange: (1, 720))
    var minutes: Int

    @Parameter(title: "Songs", default: 2, inclusiveRange: (1, 50))
    var songCount: Int

    static var parameterSummary: some ParameterSummary {
        When(\.$mode, .equalTo, .minutes) {
            Summary("Set sleep timer for \(\.$minutes) minutes") {
                \.$mode
            }
        } otherwise: {
            When(\.$mode, .equalTo, .afterSongs) {
                Summary("Stop playback after \(\.$songCount) songs") {
                    \.$mode
                }
            } otherwise: {
                When(\.$mode, .equalTo, .endOfSong) {
                    Summary("Stop playback at the end of the current song") {
                        \.$mode
                    }
                } otherwise: {
                    Summary("Turn sleep timer \(\.$mode)")
                }
            }
        }
    }

    init() {}

    init(mode: ShortcutSleepTimerModeEnum = .minutes, minutes: Int = 30, songCount: Int = 2) {
        self.mode = mode
        self.minutes = minutes
        self.songCount = songCount
    }

    func perform() async throws -> some IntentResult & ProvidesDialog {
        switch await OctoIntentHost.setSleepTimer(mode: mode.mode, minutes: minutes, songCount: songCount) {
        case .ok(let dialog):
            return .result(dialog: IntentDialog(stringLiteral: dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

// MARK: - Variable-Composable Collection Playback Actions

/// Plays or queues a playlist (or Liked songs) by selection or by text variable.
struct PlayPlaylistIntent: AppIntent, AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Play Playlist" }
    static var description: IntentDescription {
        IntentDescription("Plays or queues a playlist from your library by selection or name, including Liked songs.")
    }

    @Parameter(title: "Playlist", inputConnectionBehavior: .connectToPreviousIntentResult)
    var playlist: PlaylistEntity?

    @Parameter(title: "Name")
    var name: String?

    @Parameter(title: "Shuffle", default: false)
    var shuffle: Bool

    @Parameter(title: "Queue Mode", default: .playNow)
    var queueMode: ShortcutQueueModeEnum

    static var parameterSummary: some ParameterSummary {
        When(\.$playlist, .hasAnyValue) {
            Summary("Play \(\.$playlist)") {
                \.$shuffle
                \.$queueMode
            }
        } otherwise: {
            Summary("Play playlist \(\.$name)") {
                \.$playlist
                \.$shuffle
                \.$queueMode
            }
        }
    }

    init() {}

    init(
        playlist: PlaylistEntity? = nil,
        name: String? = nil,
        shuffle: Bool = false,
        queueMode: ShortcutQueueModeEnum = .playNow
    ) {
        self.playlist = playlist
        self.name = name
        self.shuffle = shuffle
        self.queueMode = queueMode
    }

    func perform() async throws -> some IntentResult & ReturnsValue<SongEntity> & ProvidesDialog {
        let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var chosen = playlist
        if chosen == nil && trimmed.isEmpty {
            chosen = try await $playlist.requestValue(IntentDialog(stringLiteral: OctoStrings.t("siri.ask_playlist_play")))
        }
        switch await OctoIntentHost.playPlaylist(
            playlist: chosen?.ref,
            name: trimmed.isEmpty ? nil : trimmed,
            shuffle: shuffle,
            queueMode: queueMode.mode
        ) {
        case .ok(let result):
            return .result(value: SongEntity(result.firstSong), dialog: IntentDialog(stringLiteral: result.dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Plays or queues an album by selection or by title and optional artist.
struct PlayAlbumIntent: AppIntent, AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Play Album" }
    static var description: IntentDescription {
        IntentDescription("Plays or queues an album from your library or online catalog by selection or title and artist.")
    }

    @Parameter(title: "Album", inputConnectionBehavior: .connectToPreviousIntentResult)
    var album: AlbumEntity?

    @Parameter(title: "Title")
    var title: String?

    @Parameter(title: "Artist")
    var artist: String?

    @Parameter(title: "Shuffle", default: false)
    var shuffle: Bool

    @Parameter(title: "Queue Mode", default: .playNow)
    var queueMode: ShortcutQueueModeEnum

    static var parameterSummary: some ParameterSummary {
        When(\.$album, .hasAnyValue) {
            Summary("Play \(\.$album)") {
                \.$shuffle
                \.$queueMode
            }
        } otherwise: {
            Summary("Play album \(\.$title)") {
                \.$album
                \.$artist
                \.$shuffle
                \.$queueMode
            }
        }
    }

    init() {}

    init(
        album: AlbumEntity? = nil,
        title: String? = nil,
        artist: String? = nil,
        shuffle: Bool = false,
        queueMode: ShortcutQueueModeEnum = .playNow
    ) {
        self.album = album
        self.title = title
        self.artist = artist
        self.shuffle = shuffle
        self.queueMode = queueMode
    }

    func perform() async throws -> some IntentResult & ReturnsValue<SongEntity> & ProvidesDialog {
        let trimmed = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var chosen = album
        if chosen == nil && trimmed.isEmpty {
            chosen = try await $album.requestValue(IntentDialog(stringLiteral: OctoStrings.t("siri.ask_album_play")))
        }
        switch await OctoIntentHost.playAlbum(
            album: chosen?.ref,
            title: trimmed.isEmpty ? nil : trimmed,
            artist: artist,
            shuffle: shuffle,
            queueMode: queueMode.mode
        ) {
        case .ok(let result):
            return .result(value: SongEntity(result.firstSong), dialog: IntentDialog(stringLiteral: result.dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}

/// Plays or queues an artist's songs by selection or by name.
struct PlayArtistIntent: AppIntent, AudioPlaybackIntent {
    static var title: LocalizedStringResource { "Play Artist" }
    static var description: IntentDescription {
        IntentDescription("Plays or queues songs by an artist from your library by selection or name.")
    }

    @Parameter(title: "Artist", inputConnectionBehavior: .connectToPreviousIntentResult)
    var artist: ArtistEntity?

    @Parameter(title: "Name")
    var name: String?

    @Parameter(title: "Shuffle", default: true)
    var shuffle: Bool

    @Parameter(title: "Queue Mode", default: .playNow)
    var queueMode: ShortcutQueueModeEnum

    static var parameterSummary: some ParameterSummary {
        When(\.$artist, .hasAnyValue) {
            Summary("Play \(\.$artist)") {
                \.$shuffle
                \.$queueMode
            }
        } otherwise: {
            Summary("Play artist \(\.$name)") {
                \.$artist
                \.$shuffle
                \.$queueMode
            }
        }
    }

    init() {}

    init(
        artist: ArtistEntity? = nil,
        name: String? = nil,
        shuffle: Bool = true,
        queueMode: ShortcutQueueModeEnum = .playNow
    ) {
        self.artist = artist
        self.name = name
        self.shuffle = shuffle
        self.queueMode = queueMode
    }

    func perform() async throws -> some IntentResult & ReturnsValue<SongEntity> & ProvidesDialog {
        let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var chosen = artist
        if chosen == nil && trimmed.isEmpty {
            chosen = try await $artist.requestValue(IntentDialog(stringLiteral: OctoStrings.t("siri.ask_artist_play")))
        }
        switch await OctoIntentHost.playArtist(
            artist: chosen?.ref,
            name: trimmed.isEmpty ? nil : trimmed,
            shuffle: shuffle,
            queueMode: queueMode.mode
        ) {
        case .ok(let result):
            return .result(value: SongEntity(result.firstSong), dialog: IntentDialog(stringLiteral: result.dialog))
        case .error(let words):
            throw ShortcutActionError(words: words)
        }
    }
}
