import Foundation
import OctoIntents
import OctoKit
import OctoSystem

/// The songs behind each Quick play start, the launcher's quick actions and Siri's "Play my
/// Liked songs".
@MainActor
struct QuickPicks {
    let library: Library

    /// The songs a start plays, in order, and whether to shuffle them. Empty when there are
    /// none, and for Resume, which plays the queue.
    func songs(_ pick: QuickPick) async -> (ids: [String], shuffled: Bool) {
        switch pick {
        case .liked:
            return (await library.likedTracks().map(\.id), true)
        case .recentlyAdded:
            // Newest album first, each in its own order.
            var ids: [String] = []
            for album in await library.recentAlbums(limit: QuickPick.recentAlbums) { ids += await library.albumTracks(album.id).map(\.id) }
            return (ids, false)
        case .albumMix:
            var ids: [String] = []
            let albums = (try? await library.store.randomAlbums(limit: QuickPick.mixAlbums)) ?? []
            for album in albums { ids += await library.albumTracks(album.id).map(\.id) }
            return (ids, true)
        case .resume:
            return ([], false)
        }
    }

    /// Every library song, for a play button with no queue to go back to.
    func everything() async -> [String] { (try? await library.store.allTrackIds()) ?? [] }
}

/// What the widgets' buttons and links, Siri, Shortcuts and the launcher's quick actions ask the
/// player for, carried out in one place.
@MainActor
final class SystemActions: OctoIntentHandling {
    static weak var shared: SystemActions?

    let player: Player
    let router: Router

    init(player: Player, router: Router) {
        self.player = player
        self.router = router
    }

    private var library: Library? { player.data?.library }
    private var picks: QuickPicks? { library.map(QuickPicks.init) }

    /// The words when a start finds nothing.
    static var noSongs: String { OctoStrings.t("siri.no_songs") }
    static var noLiked: String { OctoStrings.t("siri.no_liked") }
    static var nothingToPlay: String { OctoStrings.t("siri.nothing_to_play") }
    static var noRadio: String { OctoStrings.t("siri.no_radio") }
    private static var likedSongsName: String { OctoStrings.t("library.liked_songs") }

    /// "Hello by Adele", or the title alone when no artist was given.
    private static func titleAndArtist(_ title: String, _ artist: String?) -> String {
        guard let artist, !artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return title }
        return OctoStrings.t("siri.title_by_artist", ["title": title, "artist": artist])
    }

    // MARK: Commands

    /// Carries out a widget command once the queue kept from last time is back. Answers the
    /// words to show when there was nothing to play.
    func run(_ command: WidgetCommand) async -> String? {
        await restored()
        switch command {
        case .play, .quick(.resume):
            return await resumeOrShuffle()
        case .pause:
            player.pause()
        case .next:
            player.next()
        case .previous:
            player.previous()
        case .quick(let pick):
            guard let picks else { return Self.noSongs }
            let (ids, shuffled) = await picks.songs(pick)
            guard !ids.isEmpty else { return pick == .liked ? Self.noLiked : Self.noSongs }
            let loaded = await player.playNow(ids: ids, shuffled: shuffled)
            guard loaded > 0 else { return pick == .liked ? Self.noLiked : Self.noSongs }
            player.noteExternalPlayStarted()
        }
        return nil
    }

    /// Carries on with the queue, or with none, shuffles everything, as the play button does.
    private func resumeOrShuffle() async -> String? {
        guard player.engine.queue.isEmpty else {
            // A queue that played out starts the song it ended on again from its start.
            if player.engine.state == .ended { player.engine.seek(to: player.engine.queue.current) }
            player.resume()
            player.noteExternalPlayStarted()
            return nil
        }
        switch await ConnectBridge.systemResume() {
        case .taken:
            player.noteExternalPlayStarted()
            return nil
        case .superseded:
            return nil
        case .none:
            break
        }
        guard let picks else {
            let loaded = await player.shuffleLibraryNow()
            guard loaded > 0 else { return Self.noSongs }
            player.noteExternalPlayStarted()
            return nil
        }
        let ids = await picks.everything()
        guard !ids.isEmpty else { return Self.noSongs }
        let loaded = await player.playNow(ids: ids, shuffled: true)
        guard loaded > 0 else { return Self.noSongs }
        player.noteExternalPlayStarted()
        return nil
    }

    /// Waits up to ten seconds for the saved queue to come back.
    private func restored() async {
        var waits = 0
        while player.restoring && waits < 100 {
            try? await Task.sleep(for: .milliseconds(100))
            waits += 1
        }
    }

    // MARK: Links

    /// A link a widget opened the app with: the full player, or a button's command. A start that
    /// played opens the full player, as the launcher's quick actions do; one with nothing to
    /// play says so.
    func open(_ link: OctoLink) {
        switch link {
        case .open:
            break
        case .player:
            // Asked for with nothing loaded, the player opens as soon as a song loads.
            Task {
                await restored()
                router.drive = .openPlayer
            }
        case .command(let command):
            Task {
                let words = await run(command)
                // Resume with nothing to play plays nothing and says nothing.
                if let words, !Self.resumes(command) {
                    router.show(words)
                } else if case .quick = command {
                    router.drive = .openPlayer
                }
            }
        }
    }

    /// Whether a command is the play button's resume.
    private static func resumes(_ command: WidgetCommand) -> Bool {
        switch command {
        case .play, .quick(.resume): true
        default: false
        }
    }

    // MARK: The launcher's quick actions

    /// Plays what a quick action asks for with the widgets' lists, then opens the player; with
    /// nothing to play it says so.
    func run(_ shortcut: LauncherShortcut) async {
        let words: String?
        switch shortcut {
        case .shuffleAll:
            await restored()
            let ids = await picks?.everything() ?? []
            if ids.isEmpty {
                words = Self.noSongs
            } else {
                let loaded = await player.playNow(ids: ids, shuffled: true)
                if loaded > 0 {
                    player.noteExternalPlayStarted()
                    words = nil
                } else {
                    words = Self.noSongs
                }
            }
        case .liked: words = await run(.quick(.liked))
        case .recentlyAdded: words = await run(.quick(.recentlyAdded))
        case .resume:
            // Resume always counts as started: the player opens, or opens once a song loads.
            _ = await run(.play)
            words = nil
        }
        if let words {
            router.show(words)
        } else {
            router.drive = .openPlayer
        }
    }

    // MARK: Voice

    /// Plays what the words name by the voice rules; no words shuffle everything.
    func playMusic(_ text: String?) async -> String? {
        await restored()
        let words = text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let loaded = await player.playFromSearch(words)
        guard loaded > 0 else {
            return words.isEmpty ? Self.noSongs : Self.nothingToPlay
        }
        player.noteExternalPlayStarted()
        return nil
    }

    /// Plays or queues what a spoken request asks for, honoring queue location, shuffle, and repeat.
    func voice(
        _ ask: VoiceAsk,
        queueLocation: VoiceQueueLocation = .now,
        shuffle: Bool = false,
        repeatMode: OctoKit.RepeatMode? = nil
    ) async -> String? {
        await restored()
        let error: String?
        switch ask {
        case .search(let text):
            error = await runVoiceSearch(text, queueLocation: queueLocation, shuffle: shuffle)
        case .query(let query):
            error = await runVoiceQuery(query, queueLocation: queueLocation, shuffle: shuffle)
        case .liked:
            if queueLocation == .now {
                error = await run(.quick(.liked))
            } else if let picks {
                let (ids, _) = await picks.songs(.liked)
                guard !ids.isEmpty else { return Self.noLiked }
                error = await enqueueLibraryIds(ids, name: Self.likedSongsName, shuffled: true, queueLocation: queueLocation)
            } else {
                error = Self.noLiked
            }
        case .resume:
            error = await run(.play)
            if error == nil, shuffle, !player.shuffled {
                await player.setShuffleNow(true)
            }
        case .playlist(let name):
            if let all = await library?.playlists() {
                let candidates = all.map { ShortcutPlaylistCandidate(id: $0.id, name: $0.name, songCount: $0.songCount) }
                if let hit = ShortcutEntityMatcher.bestPlaylist(candidates, name: name),
                   let list = all.first(where: { $0.id == hit.id }) {
                    let ids = await library?.playlistTracks(list.id).map(\.track.id) ?? []
                    guard !ids.isEmpty else { return Self.nothingToPlay }
                    error = await enqueueLibraryIds(ids, name: list.name, shuffled: shuffle, queueLocation: queueLocation)
                    break
                }
            }
            error = await runVoiceSearch(name, queueLocation: queueLocation, shuffle: shuffle)
        case .radio(let text):
            guard let item = await find(text).first(where: { $0.kind != .playlist && $0.kind != .liked }) else { return Self.noRadio }
            error = await startRadio(item)
        }
        if error == nil, let repeatMode {
            await player.setRepeatNow(repeatMode)
        }
        return error
    }

    private func runVoiceSearch(_ text: String, queueLocation: VoiceQueueLocation, shuffle: Bool) async -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if queueLocation == .now {
            let loaded = await player.playFromSearch(trimmed, shuffled: shuffle)
            guard loaded > 0 else {
                return trimmed.isEmpty ? Self.noSongs : Self.nothingToPlay
            }
            player.noteExternalPlayStarted()
            return nil
        }
        guard let library else { return Self.nothingToPlay }
        let ids: [String]
        if trimmed.isEmpty {
            ids = await library.tracks().sorted { $0.sortKey < $1.sortKey }.map(\.id)
        } else {
            let name = matchKey(trimmed)
            let found = await library.search(trimmed, artists: 5, albums: 5, songs: 50)
            if let album = found.albums.prefix(5).first(where: { !name.isEmpty && matchKey($0.title) == name }) {
                ids = await library.albumTracks(album.id).map(\.id)
            } else if let artist = found.artists.prefix(5).first(where: { SongIdentity.sameArtistName($0.name, trimmed) }) {
                var artistIds: [String] = []
                for album in await library.artistAlbums(artist.id) { artistIds += await library.albumTracks(album.id).map(\.id) }
                if artistIds.isEmpty { artistIds = await library.artistTracks(artist.id).map(\.id) }
                ids = artistIds
            } else {
                ids = found.tracks.prefix(50).map(\.id)
            }
        }
        guard !ids.isEmpty else { return trimmed.isEmpty ? Self.noSongs : Self.nothingToPlay }
        return await enqueueLibraryIds(ids, name: trimmed.isEmpty ? nil : trimmed, shuffled: shuffle, queueLocation: queueLocation)
    }

    private func runVoiceQuery(_ query: VoiceQuery, queueLocation: VoiceQueueLocation, shuffle: Bool) async -> String? {
        guard let library else { return Self.nothingToPlay }

        if query.kind == .genre, let genre = query.genre {
            let key = matchKey(genre)
            let genres = await library.genres()
            if let matched = genres.first(where: { matchKey($0.name) == key }) ?? genres.first(where: { searchKey($0.name).contains(searchKey(genre)) }) {
                let ids = await library.genreTrackIds(matched.name)
                if !ids.isEmpty {
                    return await enqueueLibraryIds(ids, name: matched.name, shuffled: true, queueLocation: queueLocation)
                }
            }
            return await runVoiceSearch(genre, queueLocation: queueLocation, shuffle: shuffle)
        }

        if query.kind == .album || (query.title == nil && query.album != nil), let albumTitle = query.album ?? query.title {
            if let album = await findLibraryAlbum(title: albumTitle, artist: query.artist, library: library) {
                let ids = await library.albumTracks(album.id).map(\.id)
                if !ids.isEmpty {
                    return await enqueueLibraryIds(ids, name: album.title, shuffled: shuffle, queueLocation: queueLocation)
                }
            }
        }

        if let title = query.title, let artist = query.artist {
            let candidates = await searchLibraryTracks(title: title, artist: artist, library: library)
            let sourceId = player.data?.discovery.sourceId
            let matcherCandidates = candidates.map { shortcutCandidate(from: $0, inLibrary: true, sourceId: sourceId) }
            if let best = ShortcutSongMatcher.bestMatch(candidates: matcherCandidates, title: title, artist: artist) {
                return await enqueueLibraryIds([best.id], name: nil, shuffled: false, queueLocation: queueLocation)
            }
            if let album = await findLibraryAlbum(title: title, artist: artist, library: library) {
                let ids = await library.albumTracks(album.id).map(\.id)
                if !ids.isEmpty {
                    return await enqueueLibraryIds(ids, name: album.title, shuffled: shuffle, queueLocation: queueLocation)
                }
            }
        }

        if let artist = query.artist, !artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
           (query.title != nil || query.album != nil) {
            return Self.nothingToPlay
        }
        return await runVoiceSearch(query.primaryText, queueLocation: queueLocation, shuffle: shuffle)
    }

    private func findLibraryAlbum(title: String, artist: String?, library: Library) async -> LibraryAlbum? {
        let searched = await library.search(title, artists: 0, albums: 25, songs: 0).albums
        let pool = searched.isEmpty ? await library.albums() : searched
        let candidates = pool.map {
            ShortcutAlbumCandidate(
                id: $0.id,
                title: $0.title,
                artist: $0.artist,
                year: $0.year,
                songCount: $0.songCount,
                inLibrary: true,
                isOnline: false,
                serverId: $0.nativeId.isEmpty ? nil : $0.nativeId
            )
        }
        guard let best = ShortcutEntityMatcher.bestAlbum(candidates, title: title, artist: artist) else {
            return nil
        }
        return pool.first(where: { $0.id == best.id })
    }

    private func enqueueLibraryIds(
        _ ids: [String],
        name: String?,
        shuffled: Bool,
        queueLocation: VoiceQueueLocation
    ) async -> String? {
        guard !ids.isEmpty else { return Self.nothingToPlay }
        switch queueLocation {
        case .now:
            let loaded = await player.playNow(ids: ids, name: name, shuffled: shuffled)
            guard loaded > 0 else { return Self.nothingToPlay }
            player.noteExternalPlayStarted()
            return nil
        case .next, .later:
            guard let library else { return Self.nothingToPlay }
            let orderedIds = shuffled ? ids.shuffled() : ids
            let tracks = await library.tracks(ids: orderedIds)
            let songs: [Song] = tracks.map { track in
                var song = track.asSong
                song.id = track.id
                return song
            }
            guard !songs.isEmpty else { return Self.nothingToPlay }
            let count = queueLocation == .next ? await player.playNextNow(songs) : await player.appendNow(songs)
            return count > 0 ? nil : Self.nothingToPlay
        }
    }

    // MARK: Library items

    /// Plays one library item: an album in its order, an artist's songs shuffled, a playlist in
    /// its order, a song on its own, the liked songs shuffled.
    func play(_ item: MusicItemRef) async -> String? {
        await restored()
        guard let library else { return Self.nothingToPlay }
        let loaded: Int
        switch item.kind {
        case .liked:
            return await run(.quick(.liked))
        case .album:
            let ids = await library.albumTracks(item.libraryId).map(\.id)
            guard !ids.isEmpty else { return Self.nothingToPlay }
            loaded = await player.playNow(ids: ids, name: item.title)
        case .artist:
            var ids: [String] = []
            for album in await library.artistAlbums(item.libraryId) { ids += await library.albumTracks(album.id).map(\.id) }
            if ids.isEmpty { ids = await library.artistTracks(item.libraryId).map(\.id) }
            guard !ids.isEmpty else { return Self.nothingToPlay }
            loaded = await player.playNow(ids: ids, name: item.title, shuffled: true)
        case .playlist:
            let ids = await library.playlistTracks(item.libraryId).map(\.track.id)
            guard !ids.isEmpty else { return Self.nothingToPlay }
            loaded = await player.playNow(ids: ids, name: item.title)
        case .song:
            guard await library.track(item.libraryId) != nil else { return Self.nothingToPlay }
            loaded = await player.playNow(ids: [item.libraryId])
        }
        guard loaded > 0 else { return Self.nothingToPlay }
        player.noteExternalPlayStarted()
        return nil
    }

    /// Radio from one library item: a song, or the most played song of an album, artist or
    /// list here, else its first.
    func startRadio(_ item: MusicItemRef) async -> String? {
        await restored()
        guard let library else { return Self.noRadio }
        let tracks: [LibraryTrack]
        switch item.kind {
        case .song: tracks = await library.track(item.libraryId).map { [$0] } ?? []
        case .album: tracks = await library.albumTracks(item.libraryId)
        case .artist: tracks = await library.artistTracks(item.libraryId)
        case .playlist: tracks = await library.playlistTracks(item.libraryId).map(\.track)
        case .liked: tracks = await library.likedTracks()
        }
        guard let first = tracks.first else { return Self.noRadio }
        let ids = Set(tracks.map(\.id))
        let played = await library.playedTracks().filter { ids.contains($0.track.id) }
        let seed = byPlayCount(played, limit: 1).first ?? first
        var song = seed.asSong
        song.id = seed.id
        let beforeSession = player.activeRadio?.id
        await player.startRadio(from: song)
        if player.activeRadio?.id != beforeSession {
            player.noteExternalPlayStarted()
        }
        return nil
    }

    /// Library items whose names hold the words: the liked songs when named, then playlists,
    /// artists, albums and songs.
    func find(_ text: String) async -> [MusicItemRef] {
        guard let library else { return [] }
        let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
        var items: [MusicItemRef] = []
        if namesLikedSongs(words) { items.append(.liked) }
        let key = searchKey(words)
        if !key.isEmpty {
            items += await library.playlists().filter { searchKey($0.name).contains(key) }.prefix(10)
                .map { MusicItemRef(kind: .playlist, libraryId: $0.id, title: $0.name) }
        }
        let found = await library.search(words, artists: 5, albums: 10, songs: 15)
        items += found.artists.map { MusicItemRef(kind: .artist, libraryId: $0.id, title: $0.name) }
        items += found.albums.map { MusicItemRef(kind: .album, libraryId: $0.id, title: $0.title, subtitle: $0.artist) }
        items += found.tracks.map { MusicItemRef(kind: .song, libraryId: $0.id, title: $0.title, subtitle: $0.artist) }
        return items
    }

    /// What Siri should know by name: the liked songs, the playlists, the artists with the most
    /// songs, and the albums played lately and added lately.
    func suggestions() async -> [MusicItemRef] {
        guard let library else { return [] }
        var items: [MusicItemRef] = []
        if await library.likedCount() > 0 { items.append(.liked) }
        items += await library.playlists().prefix(50).map { MusicItemRef(kind: .playlist, libraryId: $0.id, title: $0.name) }
        let artists = await library.artists().sorted { $0.songCount > $1.songCount }.prefix(100)
        items += artists.map { MusicItemRef(kind: .artist, libraryId: $0.id, title: $0.name) }
        let albums = await library.recentlyPlayedAlbums(limit: 50) + library.recentAlbums(limit: 50)
        items += albums.map { MusicItemRef(kind: .album, libraryId: $0.id, title: $0.title, subtitle: $0.artist) }
        var seen = Set<String>()
        return items.filter { seen.insert($0.id).inserted }
    }

    /// The items with these ids that the library still holds.
    func items(_ ids: [String]) async -> [MusicItemRef] {
        guard let library else { return [] }
        var items: [MusicItemRef] = []
        for id in ids {
            guard let (kind, libraryId) = MusicItemRef.parse(id) else { continue }
            switch kind {
            case .liked: items.append(.liked)
            case .song:
                if let track = await library.track(libraryId) { items.append(MusicItemRef(kind: .song, libraryId: track.id, title: track.title, subtitle: track.artist)) }
            case .album:
                if let album = await library.album(libraryId) { items.append(MusicItemRef(kind: .album, libraryId: album.id, title: album.title, subtitle: album.artist)) }
            case .artist:
                if let artist = await library.artist(libraryId) { items.append(MusicItemRef(kind: .artist, libraryId: artist.id, title: artist.name)) }
            case .playlist:
                if let list = await library.playlist(libraryId) { items.append(MusicItemRef(kind: .playlist, libraryId: list.id, title: list.name)) }
            }
        }
        return items
    }

    // MARK: Shortcuts

    private struct PlaylistWriteOutcome {
        var added = false
        var alreadyPresent = false
        var localOnly = false
        var playlistName: String?
        var hardError: String?
    }

    func searchSongs(title: String, artist: String?, scope: ShortcutSearchScope, limit: Int) async -> ShortcutResult<[ShortcutSongRef]> {
        guard let data = player.data else { return .error(Self.noSongs) }
        let clamped = ShortcutSongMatcher.clampedLimit(limit)
        let queryText = ShortcutSongMatcher.buildQuery(title: title, artist: artist)
        guard !queryText.isEmpty else { return .ok([]) }

        let gathered = await gatherSongCandidates(title: title, artist: artist, scope: scope, data: data)
        if let fatal = gathered.fatalError {
            return .error(fatal)
        }
        let ranked = ShortcutSongMatcher.rank(candidates: gathered.candidates, title: title, artist: artist, limit: clamped)
        if ranked.isEmpty, let onlineError = gathered.onlineError {
            return .error(onlineError)
        }
        return .ok(ranked.map(songRef(from:)))
    }

    func songs(ids: [String]) async -> [ShortcutSongRef] {
        guard let data = player.data, !ids.isEmpty else { return [] }
        let sourceId = data.discovery.sourceId
        let currentRef = await currentPlayingSongRef()
        var results: [ShortcutSongRef] = []
        for id in ids {
            if let currentRef, currentRef.id == id {
                results.append(currentRef)
                continue
            }
            if isFind(id) {
                let bareId = findServerId(id)
                if let track = await data.library.songs(ids: [id]).first {
                    let adopted = !isFind(track.id)
                    results.append(ShortcutSongRef(
                        id: id,
                        title: track.title,
                        artist: track.artist,
                        album: track.album,
                        inLibrary: adopted,
                        isOnline: !adopted,
                        serverId: bareId
                    ))
                    continue
                }
                if let adoptedId = await adoptedTrackId(for: bareId, data: data),
                   let track = await data.library.track(adoptedId) {
                    results.append(ShortcutSongRef(
                        id: id,
                        title: track.title,
                        artist: track.artist,
                        album: track.album,
                        inLibrary: true,
                        isOnline: false,
                        serverId: bareId
                    ))
                }
                continue
            }
            if let track = await data.library.track(id) {
                results.append(songRef(from: track, sourceId: sourceId))
            }
        }
        return results
    }

    func suggestedSongs() async -> [ShortcutSongRef] {
        guard let data = player.data else { return [] }
        let sourceId = data.discovery.sourceId
        var tracks = await data.library.mostPlayedTracks(limit: 25)
        if tracks.count < 25 {
            tracks += await data.library.likedTracks().prefix(25)
        }
        var seen = Set<String>()
        return tracks.filter { seen.insert($0.id).inserted }.prefix(30).map { songRef(from: $0, sourceId: sourceId) }
    }

    func addSongToLibrary(
        song: ShortcutSongRef?,
        title: String?,
        artist: String?,
        playlist: PlaylistRef?,
        waitForDownload: Bool
    ) async -> ShortcutAddOutcome {
        guard let data = player.data else {
            return ShortcutAddOutcome(status: .failed(Self.noSongs))
        }

        // Fail fast if a target playlist was provided but is missing or read-only.
        let targetPlaylistSummary: PlaylistSummary?
        if let playlist {
            guard let summary = await data.library.playlists().first(where: { $0.id == playlist.id }) else {
                return ShortcutAddOutcome(status: .failed(OctoStrings.t("siri.playlist_not_found", ["name": playlist.name])))
            }
            if !isWritablePlaylist(summary) {
                return ShortcutAddOutcome(status: .failed(OctoStrings.t("siri.playlist_cannot_add", ["name": summary.name])))
            }
            targetPlaylistSummary = summary
        } else {
            targetPlaylistSummary = nil
        }

        // 1. Resolve the song from either the provided selection or a confidence-checked search.
        let resolved: ShortcutSongRef
        if let given = song {
            if isOpenedFile(given.id) {
                return ShortcutAddOutcome(status: .failed(OctoStrings.t("siri.opened_file_cannot_add_library")))
            }
            if isRadio(given.id) {
                let radioTitle = given.title.trimmingCharacters(in: .whitespacesAndNewlines)
                let radioArtist = given.artist.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !radioTitle.isEmpty, !radioArtist.isEmpty else {
                    return ShortcutAddOutcome(status: .failed(OctoStrings.t("siri.radio_no_song_info")))
                }
                switch await findBestSongForAdd(title: radioTitle, artist: radioArtist, data: data) {
                case .error(let words):
                    return ShortcutAddOutcome(status: .failed(words))
                case .ok(let best):
                    resolved = await refreshSongRef(best, data: data)
                }
            } else {
                let refreshed = await refreshSongRef(given, data: data)
                if !refreshed.inLibrary && !refreshed.isOnline {
                    return ShortcutAddOutcome(status: .failed(OctoStrings.t("siri.song_gone", ["title": given.title])))
                }
                resolved = refreshed
            }
        } else {
            let trimmedTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !trimmedTitle.isEmpty else {
                return ShortcutAddOutcome(status: .failed(OctoStrings.t("siri.provide_song")))
            }
            switch await findBestSongForAdd(title: trimmedTitle, artist: artist, data: data) {
            case .error(let words):
                return ShortcutAddOutcome(status: .failed(words))
            case .ok(let best):
                resolved = await refreshSongRef(best, data: data)
            }
        }

        // 2. If already in library, optionally add straight to the playlist.
        if resolved.inLibrary {
            guard let summary = targetPlaylistSummary else {
                return ShortcutAddOutcome(status: .alreadyInLibrary, song: resolved)
            }
            let write = await addResolvedTrackToPlaylist(
                trackId: resolved.id,
                isOnline: false,
                songTitle: resolved.title,
                summary: summary,
                data: data
            )
            return ShortcutAddOutcome(
                status: .alreadyInLibrary,
                song: resolved,
                playlistAdded: write.added,
                playlistAlreadyPresent: write.alreadyPresent,
                playlistLocalOnly: write.localOnly,
                playlistError: write.hardError,
                playlistNote: write.playlistName
            )
        }

        // 3. Song is outside the library: load Family permissions before checking outsideAdd.
        await data.downloads.ensureFamilyPlan()
        let bareServerId = findServerId(resolved.serverId ?? resolved.id)
        let externalSong = Song(
            id: bareServerId,
            title: resolved.title,
            artist: resolved.artist,
            album: resolved.album,
            isExternal: true
        )
        let route = outsideRoute(data.downloads.outsideAdd())
        let ask = await data.downloads.addOutsideForShortcut(externalSong)
        if let refusal = ask.refusal {
            return ShortcutAddOutcome(status: .refused(refusal), song: resolved)
        }
        guard ask.asked else {
            return ShortcutAddOutcome(status: .failed(ask.error ?? OctoStrings.t("siri.could_not_add", ["title": resolved.title])), song: resolved)
        }

        let fId = findId(bareServerId)
        if route == .toggleSave {
            guard let summary = targetPlaylistSummary else {
                return ShortcutAddOutcome(status: .saved, song: resolved)
            }
            let persistedId = await ensureCatalogTrackId(for: externalSong, fallback: fId, data: data)
            let isStillOnline = isFind(persistedId)
            if isStillOnline && !data.playlistSync.findsGoIn {
                return ShortcutAddOutcome(
                    status: .saved,
                    song: resolved,
                    playlistNote: OctoStrings.t("siri.saved_family_not_library", ["title": resolved.title, "playlist": summary.name])
                )
            }
            let write = await addResolvedTrackToPlaylist(
                trackId: persistedId,
                isOnline: isStillOnline,
                songTitle: resolved.title,
                summary: summary,
                data: data
            )
            return ShortcutAddOutcome(
                status: .saved,
                song: resolved,
                playlistAdded: write.added,
                playlistAlreadyPresent: write.alreadyPresent,
                playlistLocalOnly: write.localOnly,
                playlistError: write.hardError,
                playlistNote: write.playlistName
            )
        }

        // 4. Download was requested. Optionally await adoption and/or add to playlist.
        let canAddFindImmediately = targetPlaylistSummary.map {
            data.playlistSync.findsGoIn && !refusesFinds($0.upkeep)
        } ?? false

        if waitForDownload {
            let stopWatching = data.downloads.watchingForShortcut(bareServerId)
            defer { stopWatching() }
            let adoption = await waitForShortcutAdoption(timeout: .seconds(20), pollInterval: .milliseconds(500)) {
                await MainActor.run { () -> ShortcutAdoptionPoll in
                    if let adoptedId = data.downloads.adoptedId(for: bareServerId) {
                        return .adopted(adoptedId)
                    }
                    if case .failed(let reason) = data.downloads.phase(bareServerId) {
                        return .failed(reason.isEmpty ? nil : reason)
                    }
                    return .pending
                }
            }

            switch adoption {
            case .adopted(let adoptedId):
                let upgraded: ShortcutSongRef
                if let track = await data.library.track(adoptedId) {
                    upgraded = songRef(from: track, sourceId: data.discovery.sourceId)
                } else {
                    upgraded = ShortcutSongRef(
                        id: adoptedId,
                        title: resolved.title,
                        artist: resolved.artist,
                        album: resolved.album,
                        inLibrary: true,
                        isOnline: false,
                        serverId: bareServerId
                    )
                }
                guard let summary = targetPlaylistSummary else {
                    return ShortcutAddOutcome(status: .downloaded, song: upgraded)
                }
                let write = await addResolvedTrackToPlaylist(
                    trackId: upgraded.id,
                    isOnline: false,
                    songTitle: upgraded.title,
                    summary: summary,
                    data: data
                )
                return ShortcutAddOutcome(
                    status: .downloaded,
                    song: upgraded,
                    playlistAdded: write.added,
                    playlistAlreadyPresent: write.alreadyPresent,
                    playlistLocalOnly: write.localOnly,
                    playlistError: write.hardError,
                    playlistNote: write.playlistName
                )

            case .failed(let reason):
                return ShortcutAddOutcome(
                    status: .failed(reason ?? OctoStrings.t("siri.download_failed", ["title": resolved.title])),
                    song: resolved
                )

            case .timedOut, .cancelled:
                guard let summary = targetPlaylistSummary else {
                    return ShortcutAddOutcome(
                        status: .downloadRequested,
                        song: resolved,
                        playlistNote: OctoStrings.t("siri.still_downloading")
                    )
                }
                if canAddFindImmediately {
                    let persistedId = await ensureCatalogTrackId(for: externalSong, fallback: fId, data: data)
                    let write = await addResolvedTrackToPlaylist(
                        trackId: persistedId,
                        isOnline: isFind(persistedId),
                        songTitle: resolved.title,
                        summary: summary,
                        data: data
                    )
                    return ShortcutAddOutcome(
                        status: .downloadRequested,
                        song: resolved,
                        playlistAdded: write.added,
                        playlistAlreadyPresent: write.alreadyPresent,
                        playlistLocalOnly: write.localOnly,
                        playlistError: write.hardError,
                        playlistNote: write.playlistName
                    )
                }
                return ShortcutAddOutcome(
                    status: .downloadRequested,
                    song: resolved,
                    playlistNote: OctoStrings.t("siri.still_downloading_add_later", ["playlist": summary.name])
                )
            }
        }

        guard let summary = targetPlaylistSummary else {
            return ShortcutAddOutcome(status: .downloadRequested, song: resolved)
        }
        if canAddFindImmediately {
            let persistedId = await ensureCatalogTrackId(for: externalSong, fallback: fId, data: data)
            let write = await addResolvedTrackToPlaylist(
                trackId: persistedId,
                isOnline: isFind(persistedId),
                songTitle: resolved.title,
                summary: summary,
                data: data
            )
            return ShortcutAddOutcome(
                status: .downloadRequested,
                song: resolved,
                playlistAdded: write.added,
                playlistAlreadyPresent: write.alreadyPresent,
                playlistLocalOnly: write.localOnly,
                playlistError: write.hardError,
                playlistNote: write.playlistName
            )
        }
        if refusesFinds(summary.upkeep) && data.playlistSync.findsGoIn {
            return ShortcutAddOutcome(
                status: .downloadRequested,
                song: resolved,
                playlistError: PlaylistFolderWords.upkeepRefusesFinds
            )
        }
        return ShortcutAddOutcome(
            status: .downloadRequested,
            song: resolved,
            playlistNote: OctoStrings.t("siri.add_after_download", ["playlist": summary.name])
        )
    }

    func addSongToPlaylist(_ song: ShortcutSongRef, playlist: PlaylistRef) async -> ShortcutResult<String> {
        guard let data = player.data else { return .error(Self.noSongs) }
        if isRadio(song.id) {
            return .error(OctoStrings.t("siri.radio_cannot_add_playlist"))
        }
        if isOpenedFile(song.id) {
            return .error(OctoStrings.t("siri.opened_file_cannot_add_playlist"))
        }
        guard let summary = await data.library.playlists().first(where: { $0.id == playlist.id }) else {
            return .error(OctoStrings.t("siri.playlist_not_found", ["name": playlist.name]))
        }
        if !isWritablePlaylist(summary) {
            return .error(OctoStrings.t("siri.playlist_cannot_add", ["name": summary.name]))
        }

        let resolved = await refreshSongRef(song, data: data)
        let trackId: String
        let isStillOnline: Bool
        if resolved.inLibrary {
            trackId = resolved.id
            isStillOnline = false
        } else if resolved.isOnline {
            let bareId = findServerId(resolved.serverId ?? resolved.id)
            let fId = findId(bareId)
            let raw = Song(id: bareId, title: resolved.title, artist: resolved.artist, album: resolved.album, isExternal: true)
            trackId = await ensureCatalogTrackId(for: raw, fallback: fId, data: data)
            isStillOnline = isFind(trackId)
        } else {
            return .error(OctoStrings.t("siri.song_gone", ["title": song.title]))
        }

        let write = await addResolvedTrackToPlaylist(
            trackId: trackId,
            isOnline: isStillOnline,
            songTitle: resolved.title,
            summary: summary,
            data: data
        )
        if let error = write.hardError {
            return .error(error)
        }
        let targetName = write.playlistName ?? summary.name
        if write.alreadyPresent {
            return .ok(OctoStrings.t("siri.already_in_playlist", ["title": resolved.title, "playlist": targetName]))
        }
        let words = write.localOnly
            ? OctoStrings.t("siri.added_to_playlist_offline", ["title": resolved.title, "playlist": targetName])
            : OctoStrings.t("siri.added_to_playlist", ["title": resolved.title, "playlist": targetName])
        return .ok(words)
    }

    func createPlaylist(name: String, songs: [ShortcutSongRef]) async -> ShortcutResult<ShortcutCreatePlaylistResult> {
        guard let data = player.data else { return .error(Self.noSongs) }
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .error(OctoStrings.t("siri.provide_playlist_name")) }

        var trackIds: [String] = []
        var skippedLocal = 0
        var skippedReasons: [String] = []
        func noteReason(_ text: String) {
            if !skippedReasons.contains(text) { skippedReasons.append(text) }
        }

        let findsAllowed = data.playlistSync.findsGoIn
        for song in songs {
            if isRadio(song.id) {
                skippedLocal += 1
                noteReason(OctoStrings.t("siri.reason_radio"))
                continue
            }
            if isOpenedFile(song.id) {
                skippedLocal += 1
                noteReason(OctoStrings.t("siri.reason_opened_file"))
                continue
            }
            let resolved = await refreshSongRef(song, data: data)
            if resolved.inLibrary {
                trackIds.append(resolved.id)
            } else if resolved.isOnline && findsAllowed {
                let bareId = findServerId(resolved.serverId ?? resolved.id)
                let fId = findId(bareId)
                let raw = Song(id: bareId, title: resolved.title, artist: resolved.artist, album: resolved.album, isExternal: true)
                let actualId = await ensureCatalogTrackId(for: raw, fallback: fId, data: data)
                trackIds.append(actualId)
            } else {
                skippedLocal += 1
                noteReason(resolved.isOnline ? OctoStrings.t("siri.reason_online") : OctoStrings.t("siri.reason_gone"))
            }
        }

        if !songs.isEmpty && trackIds.isEmpty {
            let reason = skippedReasons.first.map { $0.prefix(1).uppercased() + $0.dropFirst() + "." }
                ?? OctoStrings.t("siri.none_can_be_added")
            return .error(reason)
        }

        do {
            let created = try await data.playlists.createAndWaitWithOutcome(trimmed, trackIds: trackIds, syncNow: true)
            let serverSkipped = max(0, trackIds.count - created.survivingCount)
            if !songs.isEmpty && created.survivingCount == 0 && serverSkipped > 0 {
                data.playlists.delete(created.id)
                return .error(OctoStrings.t("siri.server_skipped_all", ["playlist": trimmed]))
            }
            if serverSkipped > 0 {
                noteReason(OctoStrings.p("siri.reason_server_skipped", count: serverSkipped))
            }
            let totalSkipped = skippedLocal + serverSkipped
            let skippedNote: String? = if totalSkipped > 0 {
                OctoStrings.p("siri.songs_skipped_because", count: totalSkipped, ["reasons": skippedReasons.joined(separator: "; ")])
            } else {
                nil
            }
            return .ok(ShortcutCreatePlaylistResult(
                playlist: PlaylistRef(id: created.id, name: trimmed, songCount: created.survivingCount),
                skippedCount: totalSkipped,
                skippedNote: skippedNote,
                localOnly: created.syncOutcome == .queuedOffline
            ))
        } catch {
            return .error(OctoStrings.t("siri.could_not_create_playlist", ["name": trimmed]))
        }
    }

    func playlists() async -> [PlaylistRef] {
        guard let library else { return [] }
        return await library.playlists().map { PlaylistRef(id: $0.id, name: $0.name, songCount: $0.songCount) }
    }

    func writablePlaylists() async -> [PlaylistRef] {
        guard let library else { return [] }
        return await library.playlists()
            .filter(isWritablePlaylist)
            .map { PlaylistRef(id: $0.id, name: $0.name, songCount: $0.songCount) }
    }

    func removablePlaylists() async -> [PlaylistRef] {
        guard let library else { return [] }
        return await library.playlists()
            .filter(canRemoveFromPlaylist)
            .map { PlaylistRef(id: $0.id, name: $0.name, songCount: $0.songCount) }
    }

    func playlists(matching text: String) async -> [PlaylistRef] {
        guard let library else { return [] }
        let key = searchKey(text)
        let all = await library.playlists()
        let filtered = key.isEmpty ? all : all.filter { searchKey($0.name).contains(key) }
        return filtered.map { PlaylistRef(id: $0.id, name: $0.name, songCount: $0.songCount) }
    }

    func playlists(ids: [String]) async -> [PlaylistRef] {
        guard let library, !ids.isEmpty else { return [] }
        let wanted = Set(ids)
        let byId = Dictionary(uniqueKeysWithValues: await library.playlists().filter { wanted.contains($0.id) }.map { ($0.id, $0) })
        return ids.compactMap { byId[$0] }.map { PlaylistRef(id: $0.id, name: $0.name, songCount: $0.songCount) }
    }

    func togglePlayPause() async -> String? {
        await restored()
        if player.isPlaying || player.wantsToPlay {
            player.pause()
            return nil
        }
        return await resumeOrShuffle()
    }

    func playSong(_ song: ShortcutSongRef) async -> String? {
        await restored()
        switch await playableSong(for: song) {
        case .error(let words):
            return words
        case .ok(let playable):
            let loaded = await player.playNow([playable])
            if loaded > 0 {
                player.noteExternalPlayStarted()
                return nil
            }
            return OctoStrings.t("siri.could_not_play", ["title": song.title])
        }
    }

    func playNext(_ song: ShortcutSongRef) async -> String? {
        await restored()
        switch await playableSong(for: song) {
        case .error(let words):
            return words
        case .ok(let playable):
            let count = await player.playNextNow([playable])
            return count > 0 ? nil : OctoStrings.t("siri.could_not_queue", ["title": song.title])
        }
    }

    func addToQueue(_ song: ShortcutSongRef) async -> String? {
        await restored()
        switch await playableSong(for: song) {
        case .error(let words):
            return words
        case .ok(let playable):
            let count = await player.appendNow([playable])
            return count > 0 ? nil : OctoStrings.t("siri.could_not_add_to_queue", ["title": song.title])
        }
    }

    func setShuffle(_ enabled: Bool) async -> String? {
        await restored()
        await player.setShuffleNow(enabled)
        return nil
    }

    func setRepeat(_ choice: ShortcutRepeatChoice) async -> String? {
        await restored()
        let mode: OctoKit.RepeatMode = switch choice {
        case .off: .off
        case .all: .all
        case .one: .one
        }
        await player.setRepeatNow(mode)
        return nil
    }

    func likeCurrentSong() async -> ShortcutResult<String> {
        await restored()
        guard let item = player.currentItem, let current = player.current else {
            return .error(OctoStrings.t("siri.nothing_playing"))
        }
        if item.isRadioStation {
            return .error(OctoStrings.t("siri.radio_cannot_like"))
        }
        if isOpenedFile(item.trackId) {
            return .error(OctoStrings.t("siri.not_in_library_cannot_like", ["title": current.title]))
        }
        guard let data = player.data else { return .error(Self.noSongs) }

        let targetTrackId: String
        if item.isFind {
            let bareId = findServerId(item.trackId)
            if let adoptedId = await adoptedTrackId(for: bareId, data: data) {
                targetTrackId = adoptedId
            } else {
                return .error(OctoStrings.t("siri.not_in_library_yet_like", ["title": current.title]))
            }
        } else {
            targetTrackId = item.trackId
        }

        let alreadyLiked = (try? await data.library.store.isLiked(targetTrackId)) ?? data.likes.isLiked(targetTrackId)
        if alreadyLiked {
            return .ok(OctoStrings.t("siri.already_liked", ["title": current.title]))
        }
        let result = await data.likes.setAndWait(targetTrackId, liked: true)
        guard result.saved else {
            return .error(OctoStrings.t("siri.could_not_like", ["title": current.title]))
        }
        if !result.syncedToServer {
            return .ok(OctoStrings.t("siri.liked_offline", ["title": current.title]))
        }
        return .ok(OctoStrings.t("siri.liked", ["title": current.title]))
    }

    func unlikeCurrentSong() async -> ShortcutResult<String> {
        await restored()
        guard let item = player.currentItem, let current = player.current else {
            return .error(OctoStrings.t("siri.nothing_playing"))
        }
        if item.isRadioStation {
            return .error(OctoStrings.t("siri.radio_cannot_unlike"))
        }
        if isOpenedFile(item.trackId) {
            return .error(OctoStrings.t("siri.not_in_library", ["title": current.title]))
        }
        guard let data = player.data else { return .error(Self.noSongs) }

        let targetTrackId: String
        if item.isFind {
            let bareId = findServerId(item.trackId)
            if let adoptedId = await adoptedTrackId(for: bareId, data: data) {
                targetTrackId = adoptedId
            } else {
                return .error(OctoStrings.t("siri.not_in_library_yet", ["title": current.title]))
            }
        } else {
            targetTrackId = item.trackId
        }

        let currentlyLiked = (try? await data.library.store.isLiked(targetTrackId)) ?? data.likes.isLiked(targetTrackId)
        if !currentlyLiked {
            return .ok(OctoStrings.t("siri.not_liked", ["title": current.title]))
        }
        let result = await data.likes.setAndWait(targetTrackId, liked: false)
        guard result.saved else {
            return .error(OctoStrings.t("siri.could_not_unlike", ["title": current.title]))
        }
        if !result.syncedToServer {
            return .ok(OctoStrings.t("siri.unliked_offline", ["title": current.title]))
        }
        return .ok(OctoStrings.t("siri.unliked", ["title": current.title]))
    }

    func currentSong() async -> ShortcutResult<ShortcutSongRef?> {
        await restored()
        return .ok(await currentPlayingSongRef())
    }

    func removeSongFromPlaylist(
        song: ShortcutSongRef?,
        title: String?,
        artist: String?,
        playlist: PlaylistRef,
        removeAllCopies: Bool
    ) async -> ShortcutResult<String> {
        await restored()
        guard let data = player.data else { return .error(Self.noSongs) }
        guard let summary = await data.library.playlists().first(where: { $0.id == playlist.id }) else {
            return .error(OctoStrings.t("siri.playlist_not_found", ["name": playlist.name]))
        }
        if !canRemoveFromPlaylist(summary) {
            return .error(OctoStrings.t("siri.playlist_cannot_remove", ["name": summary.name]))
        }

        let resolved: ShortcutSongRef
        if let given = song {
            if isRadio(given.id) {
                return .error(OctoStrings.t("siri.radio_cannot_remove_playlist"))
            }
            if isOpenedFile(given.id) {
                return .error(OctoStrings.t("siri.opened_file_cannot_remove_playlist"))
            }
            resolved = await refreshSongRef(given, data: data)
        } else if let trimmedTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmedTitle.isEmpty {
            let playlistTracks = await data.library.playlistTracks(summary.id).map(\.track)
            let sourceId = data.discovery.sourceId
            let playlistCandidates = playlistTracks.map { shortcutCandidate(from: $0, inLibrary: !isFind($0.id), sourceId: sourceId) }
            if let hit = ShortcutSongMatcher.bestMatch(candidates: playlistCandidates, title: trimmedTitle, artist: artist) {
                resolved = songRef(from: hit)
            } else {
                let libTracks = await searchLibraryTracks(title: trimmedTitle, artist: artist, library: data.library)
                let libCandidates = libTracks.map { shortcutCandidate(from: $0, inLibrary: true, sourceId: sourceId) }
                guard let hit = ShortcutSongMatcher.bestMatch(candidates: libCandidates, title: trimmedTitle, artist: artist) else {
                    let queryDesc = Self.titleAndArtist(trimmedTitle, artist)
                    return .ok(OctoStrings.t("siri.not_in_playlist", ["title": queryDesc, "playlist": summary.name]))
                }
                resolved = songRef(from: hit)
            }
        } else {
            guard let current = await currentPlayingSongRef() else {
                return .error(OctoStrings.t("siri.nothing_playing_provide_song"))
            }
            if isRadio(current.id) {
                return .error(OctoStrings.t("siri.radio_cannot_remove_playlist"))
            }
            if isOpenedFile(current.id) {
                return .error(OctoStrings.t("siri.opened_file_cannot_remove_playlist"))
            }
            resolved = await refreshSongRef(current, data: data)
        }

        var matchIds = Set([resolved.id])
        if let given = song {
            matchIds.insert(given.id)
            if let srv = given.serverId, !srv.isEmpty {
                let bare = findServerId(srv)
                matchIds.insert(findId(bare))
                if let adopted = await adoptedTrackId(for: bare, data: data) {
                    matchIds.insert(adopted)
                }
            }
            if isFind(given.id) {
                let bare = findServerId(given.id)
                matchIds.insert(findId(bare))
                if let adopted = await adoptedTrackId(for: bare, data: data) {
                    matchIds.insert(adopted)
                }
            }
        }
        if let srv = resolved.serverId, !srv.isEmpty {
            let bare = findServerId(srv)
            matchIds.insert(findId(bare))
            if let adopted = await adoptedTrackId(for: bare, data: data) {
                matchIds.insert(adopted)
            }
        }
        if isFind(resolved.id) {
            let bare = findServerId(resolved.id)
            matchIds.insert(findId(bare))
            if let adopted = await adoptedTrackId(for: bare, data: data) {
                matchIds.insert(adopted)
            }
        }

        let items = (try? await data.library.store.playlistItems(summary.id)) ?? []
        let matching = items.filter { matchIds.contains($0.trackId) }
        guard !matching.isEmpty else {
            return .ok(OctoStrings.t("siri.not_in_playlist", ["title": resolved.title, "playlist": summary.name]))
        }

        let idsToRemove = removeAllCopies ? matching.map(\.id) : [matching[0].id]
        do {
            let syncOutcome = try await data.playlists.removeAndWait(summary.id, itemIds: idsToRemove)
            let offline = syncOutcome == .queuedOffline
            let names = ["title": resolved.title, "playlist": summary.name]
            if idsToRemove.count > 1 {
                return .ok(offline
                    ? OctoStrings.p("siri.removed_copies_offline", count: idsToRemove.count, names)
                    : OctoStrings.p("siri.removed_copies", count: idsToRemove.count, names))
            }
            return .ok(offline
                ? OctoStrings.t("siri.removed_from_playlist_offline", names)
                : OctoStrings.t("siri.removed_from_playlist", names))
        } catch {
            return .error(OctoStrings.t("siri.could_not_remove", ["title": resolved.title, "playlist": summary.name]))
        }
    }

    func getQueue(includePlayed: Bool) async -> ShortcutResult<[ShortcutSongRef]> {
        await restored()
        let items = player.items
        guard !items.isEmpty else { return .ok([]) }

        let orderedItems: [QueueItem]
        if includePlayed {
            let allSlots = player.playedSlots + player.upNextSlots
            if !allSlots.isEmpty {
                orderedItems = allSlots.compactMap { items.indices.contains($0.index) ? items[$0.index] : nil }
            } else {
                orderedItems = items
            }
        } else if !player.upNextSlots.isEmpty {
            orderedItems = player.upNextSlots.compactMap { items.indices.contains($0.index) ? items[$0.index] : nil }
        } else {
            let start = min(max(player.index, 0), items.count)
            orderedItems = Array(items[start...])
        }

        let sourceId = player.data?.discovery.sourceId
        let libraryIds = distinct(orderedItems.filter { !$0.isRadioStation && !isOpenedFile($0.trackId) && !$0.isFind }.map(\.trackId))
        var tracksById: [String: LibraryTrack] = [:]
        if !libraryIds.isEmpty, let library {
            for track in await library.tracks(ids: libraryIds) {
                tracksById[track.id] = track
            }
        }

        let currentEntryId = player.currentItem?.id
        let refs: [ShortcutSongRef] = orderedItems.map { item in
            if item.isRadioStation {
                if item.id == currentEntryId, let live = player.live, live.onAir.named {
                    return ShortcutSongRef(
                        id: item.trackId,
                        title: live.onAir.title,
                        artist: live.onAir.artist,
                        album: live.station,
                        inLibrary: false,
                        isOnline: false,
                        serverId: nil
                    )
                }
                return ShortcutSongRef(
                    id: item.trackId,
                    title: item.title,
                    artist: "",
                    album: item.artist,
                    inLibrary: false,
                    isOnline: false,
                    serverId: nil
                )
            }
            if !item.isFind, let track = tracksById[item.trackId] {
                return songRef(from: track, sourceId: sourceId)
            }
            if item.isFind {
                let bareId = findServerId(item.trackId)
                return ShortcutSongRef(
                    id: item.trackId,
                    title: item.title,
                    artist: item.artist,
                    album: item.album,
                    inLibrary: false,
                    isOnline: true,
                    serverId: bareId
                )
            }
            return ShortcutSongRef(
                id: item.trackId,
                title: item.title,
                artist: item.artist,
                album: item.album,
                inLibrary: false,
                isOnline: false,
                serverId: nil
            )
        }
        return .ok(refs)
    }

    func clearQueue(scope: ShortcutClearQueueScope) async -> ShortcutResult<String> {
        await restored()
        guard !player.items.isEmpty else {
            return .ok(OctoStrings.t("siri.queue_already_empty"))
        }
        switch scope {
        case .upcoming:
            if player.upNextSlots.count <= 1 {
                return .ok(OctoStrings.t("siri.no_upcoming"))
            }
            _ = player.clearUpcoming()
            await player.saveQueueAndWait()
            return .ok(OctoStrings.t("siri.cleared_upcoming"))
        case .all:
            await player.clearQueueNow()
            return .ok(OctoStrings.t("siri.cleared_queue"))
        }
    }

    func downloadAlbum(album: AlbumRef?, title: String?, artist: String?) async -> ShortcutResult<ShortcutDownloadAlbumResult> {
        guard let data = player.data else { return .error(Self.noSongs) }

        let resolved: AlbumRef
        switch await resolveAlbumRef(album: album, title: title, artist: artist, allowOnline: true, data: data) {
        case .error(let words):
            return .error(words)
        case .ok(let found):
            resolved = found.album
        }

        if resolved.inLibrary {
            let outcome = await data.offline.downloadAlbumAndWait(resolved.id)
            switch outcome {
            case .alreadyDownloaded:
                return .ok(ShortcutDownloadAlbumResult(
                    album: resolved,
                    dialog: OctoStrings.t("siri.album_already_downloaded", ["album": resolved.title])
                ))
            case .queued(let count, let waitingForWifi):
                let names = ["album": resolved.title, "songs": songsCount(count)]
                return .ok(ShortcutDownloadAlbumResult(
                    album: resolved,
                    dialog: waitingForWifi
                        ? OctoStrings.t("siri.downloading_album_wifi", names)
                        : OctoStrings.t("siri.downloading_album", names)
                ))
            case .refused(let reason):
                return .error(reason)
            case .offline:
                return .error(OctoStrings.t("siri.offline_download_album", ["album": resolved.title]))
            case .empty:
                return .error(OctoStrings.t("siri.album_nothing_to_download", ["album": resolved.title]))
            }
        }

        // Online album acquisition via server.
        guard data.session.outsideMusic.showsOutside else {
            return .error(OUTSIDE_OFF_NOTE)
        }
        guard data.session.client != nil else {
            return .error(OctoStrings.t("siri.sign_in_download"))
        }
        guard OnlineWatch.shared.online else {
            return .error(OctoStrings.t("siri.offline_downloads"))
        }

        await data.downloads.ensureFamilyPlan()
        let add = data.downloads.outsideAdd()
        guard albumAddShown(add) else {
            return .error(refusalNote(data.downloads.outsideMusic, add))
        }

        let srvId = resolved.serverId ?? Self.bareOnlineAlbumId(resolved.id)
        let ask = await data.downloads.addOutsideAlbumForShortcut(srvId, title: resolved.title) {
            try await data.discovery.album(srvId)?.songs.map(\.asSong) ?? []
        }
        if let refusal = ask.refusal {
            return .error(refusal)
        }
        guard ask.asked else {
            return .error(ask.error ?? OctoStrings.t("siri.could_not_download", ["album": resolved.title]))
        }
        return .ok(ShortcutDownloadAlbumResult(
            album: resolved,
            dialog: OctoStrings.t("siri.requested_album", ["album": resolved.title])
        ))
    }

    func setSleepTimer(mode: ShortcutSleepTimerMode, minutes: Int, songCount: Int) async -> ShortcutResult<String> {
        await restored()
        switch mode {
        case .off:
            if player.sleepState == .off {
                return .ok(OctoStrings.t("siri.sleep_already_off"))
            }
            player.cancelSleep()
            return .ok(OctoStrings.t("siri.sleep_off"))
        case .minutes:
            let clamped = min(max(minutes, 1), maxSleepMinutes)
            player.startSleep(minutes: clamped)
            return .ok(sleepSetWords(somethingPlays: player.isPlaying || player.wantsToPlay))
        case .endOfSong:
            player.sleepAtEndOfSong()
            return .ok(sleepSetWords(somethingPlays: player.currentItem != nil))
        case .afterSongs:
            let clamped = min(max(songCount, 1), 50)
            if clamped == 1 {
                player.sleepAtEndOfSong()
            } else {
                player.sleepAfterSongs(clamped)
            }
            return .ok(sleepSetWords(somethingPlays: player.currentItem != nil))
        }
    }

    private func sleepSetWords(somethingPlays: Bool) -> String {
        let summary = ["summary": ShortcutWords.sleepWhen(player.sleepState)]
        return somethingPlays
            ? OctoStrings.t("siri.sleep_set", summary)
            : OctoStrings.t("siri.sleep_set_nothing_playing", summary)
    }

    func albums(ids: [String]) async -> [AlbumRef] {
        guard let data = player.data, !ids.isEmpty else { return [] }
        var results: [AlbumRef] = []
        for id in ids {
            if id.hasPrefix(Self.onlineAlbumPrefix) {
                let bare = Self.bareOnlineAlbumId(id)
                if data.session.outsideMusic.showsOutside, OnlineWatch.shared.online,
                   let page = try? await data.discovery.album(bare) {
                    results.append(albumRef(from: page.album))
                }
            } else if let album = await data.library.album(id) {
                results.append(albumRef(from: album))
            }
        }
        return results
    }

    func albums(matching text: String) async -> [AlbumRef] {
        guard let data = player.data else { return [] }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return await suggestedAlbums() }
        let candidates = await gatherAlbumCandidates(title: trimmed, artist: nil, allowOnline: true, data: data).candidates
        return ShortcutEntityMatcher.rankAlbums(candidates, title: trimmed, artist: nil, limit: 20).map(albumRef(from:))
    }

    func suggestedAlbums() async -> [AlbumRef] {
        guard let library else { return [] }
        let combined = await library.recentlyPlayedAlbums(limit: 20) + library.recentAlbums(limit: 20)
        var seen = Set<String>()
        var unique = combined.filter { seen.insert($0.id).inserted }
        if unique.count < 20 {
            let more = await library.albums().prefix(30).filter { seen.insert($0.id).inserted }
            unique.append(contentsOf: more)
        }
        return Array(unique.prefix(30)).map(albumRef(from:))
    }

    func artists(ids: [String]) async -> [OctoSystem.ArtistRef] {
        guard let library, !ids.isEmpty else { return [] }
        var results: [OctoSystem.ArtistRef] = []
        for id in ids {
            if let artist = await library.artist(id) {
                results.append(artistRef(from: artist))
            }
        }
        return results
    }

    func artists(matching text: String) async -> [OctoSystem.ArtistRef] {
        guard let library else { return [] }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return await suggestedArtists() }
        let searched = await library.search(trimmed, artists: 25, albums: 0, songs: 0).artists
        let pool = searched.isEmpty ? await library.artists() : searched
        let candidates = pool.map { ShortcutArtistCandidate(id: $0.id, name: $0.name, albumCount: $0.albumCount, songCount: $0.songCount) }
        return ShortcutEntityMatcher.rankArtists(candidates, name: trimmed, limit: 20).map {
            OctoSystem.ArtistRef(id: $0.id, name: $0.name, albumCount: $0.albumCount, songCount: $0.songCount)
        }
    }

    func suggestedArtists() async -> [OctoSystem.ArtistRef] {
        guard let library else { return [] }
        let sorted = await library.artists().sorted { $0.songCount > $1.songCount }.prefix(30)
        return sorted.map(artistRef(from:))
    }

    func playPlaylist(
        playlist: PlaylistRef?,
        name: String?,
        shuffle: Bool,
        queueMode: ShortcutQueueMode
    ) async -> ShortcutResult<ShortcutPlayCollectionResult> {
        await restored()
        guard let data = player.data else { return .error(Self.noSongs) }
        let trimmedName = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        if playlist == nil && !trimmedName.isEmpty && namesLikedSongs(trimmedName) {
            let tracks = await data.library.likedTracks()
            guard !tracks.isEmpty else { return .error(Self.noLiked) }
            return await playResolvedCollection(
                tracks: tracks,
                collectionName: Self.likedSongsName,
                kind: .playlist,
                ambiguous: false,
                shuffle: shuffle,
                queueMode: queueMode,
                data: data
            )
        }

        let target: PlaylistSummary?
        var ambiguous = false
        if let given = playlist {
            let all = await data.library.playlists()
            target = all.first(where: { $0.id == given.id }) ?? all.first(where: { matchKey($0.name) == matchKey(given.name) })
        } else if !trimmedName.isEmpty {
            let all = await data.library.playlists()
            let candidates = all.map { ShortcutPlaylistCandidate(id: $0.id, name: $0.name, songCount: $0.songCount) }
            if let hit = ShortcutEntityMatcher.matchPlaylist(candidates, name: trimmedName) {
                target = all.first(where: { $0.id == hit.candidate.id })
                ambiguous = hit.isAmbiguous
            } else {
                target = nil
            }
        } else {
            return .error(OctoStrings.t("siri.choose_playlist"))
        }

        guard let summary = target else {
            let label = playlist?.name ?? trimmedName
            return .error(OctoStrings.t("siri.playlist_not_found", ["name": label]))
        }
        let tracks = await data.library.playlistTracks(summary.id).map(\.track)
        guard !tracks.isEmpty else {
            return .error(OctoStrings.t("siri.playlist_empty", ["name": summary.name]))
        }
        return await playResolvedCollection(
            tracks: tracks,
            collectionName: summary.name,
            kind: .playlist,
            ambiguous: ambiguous,
            shuffle: shuffle,
            queueMode: queueMode,
            data: data
        )
    }

    func playAlbum(
        album: AlbumRef?,
        title: String?,
        artist: String?,
        shuffle: Bool,
        queueMode: ShortcutQueueMode
    ) async -> ShortcutResult<ShortcutPlayCollectionResult> {
        await restored()
        guard let data = player.data else { return .error(Self.noSongs) }

        let resolved: AlbumRef
        let ambiguous: Bool
        switch await resolveAlbumRef(album: album, title: title, artist: artist, allowOnline: true, data: data) {
        case .error(let words):
            return .error(words)
        case .ok(let found):
            resolved = found.album
            ambiguous = found.ambiguous
        }

        let tracks: [LibraryTrack]
        if resolved.inLibrary {
            tracks = await data.library.albumTracks(resolved.id)
        } else {
            guard keepsInQueue(isFind: true, mode: data.session.outsideMusic) else {
                return .error(OUTSIDE_OFF_NOTE)
            }
            guard data.session.client != nil else {
                return .error(OctoStrings.t("siri.sign_in_play_albums"))
            }
            guard OnlineWatch.shared.online else {
                return .error(OctoStrings.t("siri.offline_albums"))
            }
            let srvId = resolved.serverId ?? Self.bareOnlineAlbumId(resolved.id)
            do {
                tracks = try await data.discovery.album(srvId)?.songs ?? []
            } catch {
                return .error(userMessage(error))
            }
        }

        guard !tracks.isEmpty else {
            return .error(OctoStrings.t("siri.album_no_playable", ["album": resolved.title]))
        }
        return await playResolvedCollection(
            tracks: tracks,
            collectionName: resolved.title,
            kind: .album(artist: resolved.artist),
            ambiguous: ambiguous,
            shuffle: shuffle,
            queueMode: queueMode,
            data: data
        )
    }

    func playArtist(
        artist: OctoSystem.ArtistRef?,
        name: String?,
        shuffle: Bool,
        queueMode: ShortcutQueueMode
    ) async -> ShortcutResult<ShortcutPlayCollectionResult> {
        await restored()
        guard let data = player.data else { return .error(Self.noSongs) }
        let trimmedName = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        let target: LibraryArtist?
        var ambiguous = false
        if let given = artist {
            target = await data.library.artist(given.id)
        } else if !trimmedName.isEmpty {
            let searched = await data.library.search(trimmedName, artists: 25, albums: 0, songs: 0).artists
            let pool = searched.isEmpty ? await data.library.artists() : searched
            let candidates = pool.map { ShortcutArtistCandidate(id: $0.id, name: $0.name, albumCount: $0.albumCount, songCount: $0.songCount) }
            if let hit = ShortcutEntityMatcher.matchArtist(candidates, name: trimmedName) {
                target = pool.first(where: { $0.id == hit.candidate.id })
                ambiguous = hit.isAmbiguous
            } else {
                target = nil
            }
        } else {
            return .error(OctoStrings.t("siri.choose_artist"))
        }

        guard let foundArtist = target else {
            let label = artist?.name ?? trimmedName
            return .error(OctoStrings.t("siri.artist_not_found", ["name": label]))
        }

        var tracks: [LibraryTrack] = []
        var seen = Set<String>()
        for album in await data.library.artistAlbums(foundArtist.id) {
            for track in await data.library.albumTracks(album.id) where seen.insert(track.id).inserted {
                tracks.append(track)
            }
        }
        if tracks.isEmpty {
            tracks = await data.library.artistTracks(foundArtist.id)
        }
        guard !tracks.isEmpty else {
            return .error(OctoStrings.t("siri.artist_no_songs", ["name": foundArtist.name]))
        }
        return await playResolvedCollection(
            tracks: tracks,
            collectionName: foundArtist.name,
            kind: .artist,
            ambiguous: ambiguous,
            shuffle: shuffle,
            queueMode: queueMode,
            data: data
        )
    }

    // MARK: Shortcuts helpers

    private static let onlineAlbumPrefix = "online-album:"

    private static func bareOnlineAlbumId(_ id: String) -> String {
        id.hasPrefix(onlineAlbumPrefix) ? String(id.dropFirst(onlineAlbumPrefix.count)) : id
    }

    private func albumRef(from album: LibraryAlbum) -> AlbumRef {
        AlbumRef(
            id: album.id,
            title: album.title,
            artist: album.artist,
            year: album.year,
            songCount: album.songCount,
            inLibrary: true,
            isOnline: false,
            serverId: album.nativeId.isEmpty ? nil : album.nativeId
        )
    }

    private func albumRef(from album: OnlineAlbum) -> AlbumRef {
        AlbumRef(
            id: Self.onlineAlbumPrefix + album.id,
            title: album.title,
            artist: album.artist,
            year: album.year,
            songCount: album.songCount,
            inLibrary: false,
            isOnline: true,
            serverId: album.id
        )
    }

    private func albumRef(from candidate: ShortcutAlbumCandidate) -> AlbumRef {
        AlbumRef(
            id: candidate.id,
            title: candidate.title,
            artist: candidate.artist,
            year: candidate.year,
            songCount: candidate.songCount,
            inLibrary: candidate.inLibrary,
            isOnline: candidate.isOnline,
            serverId: candidate.serverId
        )
    }

    private func artistRef(from artist: LibraryArtist) -> OctoSystem.ArtistRef {
        OctoSystem.ArtistRef(id: artist.id, name: artist.name, albumCount: artist.albumCount, songCount: artist.songCount)
    }

    private func gatherAlbumCandidates(
        title: String,
        artist: String?,
        allowOnline: Bool,
        data: DataServices
    ) async -> (candidates: [ShortcutAlbumCandidate], onlineError: String?) {
        let searchedLib = await data.library.search(title, artists: 0, albums: 30, songs: 0).albums
        let libAlbums = searchedLib.isEmpty ? await data.library.albums() : searchedLib
        var candidates: [ShortcutAlbumCandidate] = libAlbums.map {
            ShortcutAlbumCandidate(
                id: $0.id,
                title: $0.title,
                artist: $0.artist,
                year: $0.year,
                songCount: $0.songCount,
                inLibrary: true,
                isOnline: false,
                serverId: $0.nativeId.isEmpty ? nil : $0.nativeId
            )
        }

        var onlineError: String?
        if allowOnline && data.session.outsideMusic.showsOutside && data.discovery.sourceId != nil && OnlineWatch.shared.online {
            let queryText = ShortcutSongMatcher.buildQuery(title: title, artist: artist)
            if !queryText.isEmpty {
                do {
                    if let found = try await data.discovery.search(queryText) {
                        for online in found.albums + found.partAlbums {
                            candidates.append(ShortcutAlbumCandidate(
                                id: Self.onlineAlbumPrefix + online.id,
                                title: online.title,
                                artist: online.artist,
                                year: online.year,
                                songCount: online.songCount,
                                inLibrary: false,
                                isOnline: true,
                                serverId: online.id
                            ))
                        }
                    }
                } catch {
                    onlineError = userMessage(error)
                }
            }
        }
        return (candidates, onlineError)
    }

    /// An album a Shortcut named, and whether its title alone also fit another album closely.
    private struct ResolvedAlbum: Sendable {
        var album: AlbumRef
        var ambiguous = false
    }

    private func resolveAlbumRef(
        album: AlbumRef?,
        title: String?,
        artist: String?,
        allowOnline: Bool,
        data: DataServices
    ) async -> ShortcutResult<ResolvedAlbum> {
        if let given = album {
            if !given.id.hasPrefix(Self.onlineAlbumPrefix), let existing = await data.library.album(given.id) {
                return .ok(ResolvedAlbum(album: albumRef(from: existing)))
            }
            if given.isOnline || given.id.hasPrefix(Self.onlineAlbumPrefix) {
                // Check if the album was adopted into the library since the entity was picked.
                let libMatches = await data.library.search(given.title, artists: 0, albums: 15, songs: 0).albums
                let libCandidates = libMatches.map {
                    ShortcutAlbumCandidate(id: $0.id, title: $0.title, artist: $0.artist, year: $0.year, songCount: $0.songCount, inLibrary: true)
                }
                if let adopted = ShortcutEntityMatcher.bestAlbum(libCandidates, title: given.title, artist: given.artist.isEmpty ? nil : given.artist) {
                    return .ok(ResolvedAlbum(album: albumRef(from: adopted)))
                }
                return .ok(ResolvedAlbum(album: given))
            }
            return .error(OctoStrings.t("siri.album_gone", ["album": given.title]))
        }

        let trimmedTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !trimmedTitle.isEmpty else {
            return .error(OctoStrings.t("siri.choose_album"))
        }
        let gathered = await gatherAlbumCandidates(title: trimmedTitle, artist: artist, allowOnline: allowOnline, data: data)
        if let best = ShortcutEntityMatcher.matchAlbum(gathered.candidates, title: trimmedTitle, artist: artist) {
            return .ok(ResolvedAlbum(album: albumRef(from: best.candidate), ambiguous: best.isAmbiguous))
        }
        if let onlineError = gathered.onlineError {
            return .error(onlineError)
        }
        let query = ["query": Self.titleAndArtist(trimmedTitle, artist)]
        if allowOnline {
            if !data.session.outsideMusic.showsOutside {
                return .error(OctoStrings.t("siri.album_not_found_outside_off", query.merging(["note": OUTSIDE_OFF_NOTE]) { $1 }))
            }
            if data.discovery.sourceId == nil {
                return .error(OctoStrings.t("siri.album_not_found_sign_in", query))
            }
            if !OnlineWatch.shared.online {
                return .error(OctoStrings.t("siri.album_not_found_offline", query))
            }
        }
        return .error(OctoStrings.t("siri.album_not_found", query))
    }

    private func playResolvedCollection(
        tracks: [LibraryTrack],
        collectionName: String,
        kind: ShortcutWords.CollectionKind,
        ambiguous: Bool,
        shuffle: Bool,
        queueMode: ShortcutQueueMode,
        data: DataServices
    ) async -> ShortcutResult<ShortcutPlayCollectionResult> {
        guard !tracks.isEmpty else {
            return .error(OctoStrings.t("siri.nothing_in_collection", ["name": collectionName]))
        }
        let sourceId = data.discovery.sourceId
        let hasFind = tracks.contains(where: { isFind($0.id) })
        switch queueMode {
        case .playNow:
            let loaded: Int
            if hasFind {
                let songs: [Song] = tracks.map { track in
                    var song = track.asSong
                    if !isFind(track.id) { song.id = track.id }
                    return song
                }
                loaded = await player.playNow(songs, from: 0, source: .played(collectionName), shuffled: shuffle)
            } else {
                loaded = await player.playNow(ids: tracks.map(\.id), from: 0, name: collectionName, shuffled: shuffle)
            }
            guard loaded > 0 else {
                return .error(OctoStrings.t("siri.could_not_play", ["title": collectionName]))
            }
            player.noteExternalPlayStarted()
            let first = await currentPlayingSongRef() ?? songRef(from: tracks[0], sourceId: sourceId)
            let dialog = ShortcutWords.collectionDialog(shuffle ? .shuffle : .play, name: collectionName, kind: kind, ambiguous: ambiguous)
            return .ok(ShortcutPlayCollectionResult(firstSong: first, dialog: dialog))

        case .playNext, .addToQueue:
            let ordered = shuffle ? tracks.shuffled() : tracks
            let songs: [Song] = ordered.map { track in
                var song = track.asSong
                if !isFind(track.id) { song.id = track.id }
                return song
            }
            let queued = queueMode == .playNext ? await player.playNextNow(songs) : await player.appendNow(songs)
            guard queued > 0 else {
                return .error(OctoStrings.t("siri.could_not_queue", ["title": collectionName]))
            }
            let first = songRef(from: ordered[0], sourceId: sourceId)
            let dialog = ShortcutWords.collectionDialog(queueMode == .playNext ? .playNext : .addToQueue,
                                                        name: collectionName, kind: kind, ambiguous: ambiguous)
            return .ok(ShortcutPlayCollectionResult(firstSong: first, dialog: dialog))
        }
    }

    private func isWritablePlaylist(_ summary: PlaylistSummary) -> Bool {
        ShortcutPlaylistAccess.canAdd(summary)
    }

    private func canRemoveFromPlaylist(_ summary: PlaylistSummary) -> Bool {
        ShortcutPlaylistAccess.canRemove(summary)
    }

    private func currentPlayingSongRef() async -> ShortcutSongRef? {
        guard let item = player.currentItem, let current = player.current else { return nil }
        if item.isRadioStation {
            if let live = player.live, live.onAir.named {
                return ShortcutSongRef(
                    id: item.trackId,
                    title: live.onAir.title,
                    artist: live.onAir.artist,
                    album: live.station,
                    inLibrary: false,
                    isOnline: false,
                    serverId: nil
                )
            }
            return ShortcutSongRef(
                id: item.trackId,
                title: current.title,
                artist: "",
                album: current.byline,
                inLibrary: false,
                isOnline: false,
                serverId: nil
            )
        }
        if !item.isFind, let track = await library?.track(item.trackId) {
            return songRef(from: track, sourceId: player.data?.discovery.sourceId)
        }
        if item.isFind {
            let bareId = findServerId(item.trackId)
            return ShortcutSongRef(
                id: item.trackId,
                title: current.title,
                artist: current.byline,
                album: current.album ?? "",
                inLibrary: false,
                isOnline: true,
                serverId: bareId
            )
        }
        return ShortcutSongRef(
            id: item.trackId,
            title: current.title,
            artist: current.byline,
            album: current.album ?? "",
            inLibrary: false,
            isOnline: false,
            serverId: nil
        )
    }

    private struct GatheredCandidates {
        var candidates: [ShortcutSongCandidate] = []
        var onlineError: String?
        var fatalError: String?
    }

    private func gatherSongCandidates(
        title: String,
        artist: String?,
        scope: ShortcutSearchScope,
        data: DataServices
    ) async -> GatheredCandidates {
        let queryText = ShortcutSongMatcher.buildQuery(title: title, artist: artist)
        guard !queryText.isEmpty else { return GatheredCandidates() }

        let allowsOnline = data.session.outsideMusic.showsOutside
        if scope == .online && !allowsOnline {
            return GatheredCandidates(fatalError: OUTSIDE_OFF_NOTE)
        }
        if scope == .online && data.discovery.sourceId == nil {
            return GatheredCandidates(fatalError: OctoStrings.t("siri.no_server"))
        }

        let shouldSearchLibrary = scope.includesLibrary
        let shouldSearchOnline = scope.includesOnline && allowsOnline && data.discovery.sourceId != nil

        var libraryTracks: [LibraryTrack] = []
        var onlineTracks: [LibraryTrack] = []
        var onlineError: String?
        var needsLibraryRefresh = false

        if shouldSearchLibrary && shouldSearchOnline {
            async let libTask = searchLibraryTracks(title: title, artist: artist, library: data.library)
            async let netTask = searchOnlineTracks(queryText: queryText, title: title, artist: artist, discovery: data.discovery)
            let (lib, net) = await (libTask, netTask)
            libraryTracks = lib
            onlineTracks = net.tracks
            onlineError = net.error
            needsLibraryRefresh = net.tookIn
        } else if shouldSearchLibrary {
            libraryTracks = await searchLibraryTracks(title: title, artist: artist, library: data.library)
        } else if shouldSearchOnline {
            let net = await searchOnlineTracks(queryText: queryText, title: title, artist: artist, discovery: data.discovery)
            onlineTracks = net.tracks
            onlineError = net.error
        }

        if needsLibraryRefresh && shouldSearchLibrary {
            libraryTracks = await searchLibraryTracks(title: title, artist: artist, library: data.library)
        }

        if let onlineError, scope == .online {
            return GatheredCandidates(fatalError: onlineError)
        }

        let sourceId = data.discovery.sourceId
        let candidates = libraryTracks.map { shortcutCandidate(from: $0, inLibrary: true, sourceId: sourceId) }
            + onlineTracks.map { shortcutCandidate(from: $0, inLibrary: false, sourceId: sourceId) }
        return GatheredCandidates(candidates: candidates, onlineError: onlineError)
    }

    private func searchOnlineTracks(
        queryText: String,
        title: String,
        artist: String?,
        discovery: ServerDiscovery
    ) async -> (tracks: [LibraryTrack], tookIn: Bool, error: String?) {
        do {
            var tracks: [LibraryTrack] = []
            var tookIn = false
            if let found = try await discovery.search(queryText) {
                if await discovery.takeIn(found) { tookIn = true }
                tracks = found.songs
            }
            if tracks.isEmpty, let artist, !artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                let titleOnly = ShortcutSongMatcher.buildQuery(title: title, artist: nil)
                if !titleOnly.isEmpty, titleOnly != queryText, let fallback = try await discovery.search(titleOnly) {
                    if await discovery.takeIn(fallback) { tookIn = true }
                    tracks = fallback.songs
                }
            }
            return (tracks, tookIn, nil)
        } catch {
            return ([], false, userMessage(error))
        }
    }

    private func findBestSongForAdd(title: String, artist: String?, data: DataServices) async -> ShortcutResult<ShortcutSongRef> {
        let gathered = await gatherSongCandidates(title: title, artist: artist, scope: .all, data: data)
        if let fatal = gathered.fatalError {
            return .error(fatal)
        }
        if let best = ShortcutSongMatcher.bestMatch(candidates: gathered.candidates, title: title, artist: artist) {
            return .ok(songRef(from: best))
        }
        if let onlineError = gathered.onlineError {
            return .error(onlineError)
        }
        return .error(OctoStrings.t("siri.song_not_found", ["query": Self.titleAndArtist(title, artist)]))
    }

    private func searchLibraryTracks(title: String, artist: String?, library: Library) async -> [LibraryTrack] {
        var exactKeys = Set(titleKeys(title))
        let parsedCore = SongIdentity.parseTitle(title, artist: artist ?? "").core
        let coreKey = searchKey(parsedCore)
        if !coreKey.isEmpty { exactKeys.insert(coreKey) }

        var tracks: [LibraryTrack] = []
        if !exactKeys.isEmpty {
            tracks += await library.tracksWithKeys(Array(exactKeys))
        }
        for query in ShortcutSongMatcher.libraryQueries(title: title, artist: artist) {
            tracks += await library.search(query, artists: 0, albums: 0, songs: 50).tracks
        }
        var seen = Set<String>()
        return tracks.filter { !isFind($0.id) && seen.insert($0.id).inserted }
    }

    private func adoptedTrackId(for songId: String, data: DataServices) async -> String? {
        if let live = data.downloads.adoptedId(for: songId) { return live }
        let fId = findId(findServerId(songId))
        if let persisted = await data.library.adoptions()[fId], !persisted.isEmpty { return persisted }
        return nil
    }

    private func refreshSongRef(_ ref: ShortcutSongRef, data: DataServices) async -> ShortcutSongRef {
        if isRadio(ref.id) || isOpenedFile(ref.id) {
            var copy = ref
            copy.inLibrary = false
            copy.isOnline = false
            return copy
        }
        let sourceId = data.discovery.sourceId
        if let track = await data.library.songs(ids: [ref.id]).first {
            return songRef(from: track, sourceId: sourceId)
        }
        if ref.isOnline || isFind(ref.id) {
            let bareId = findServerId(ref.serverId ?? ref.id)
            if let adoptedId = await adoptedTrackId(for: bareId, data: data),
               let track = await data.library.track(adoptedId) {
                return songRef(from: track, sourceId: sourceId)
            }
            return ref
        }
        // Previously-library track no longer exists in the catalog: never claim inLibrary = true.
        var missing = ref
        missing.inLibrary = false
        missing.isOnline = false
        return missing
    }

    private func ensureCatalogTrackId(for externalSong: Song, fallback findTrackId: String, data: DataServices) async -> String {
        if let adopted = await adoptedTrackId(for: externalSong.id, data: data),
           await data.library.track(adopted) != nil {
            return adopted
        }
        if let existing = await data.library.songs(ids: [findTrackId]).first {
            return existing.id
        }
        if let resolved = await data.discovery.idsFromServer([externalSong]).first, !resolved.isEmpty {
            return resolved
        }
        return findTrackId
    }

    private func playableSong(for ref: ShortcutSongRef) async -> ShortcutResult<Song> {
        guard let data = player.data else { return .error(Self.nothingToPlay) }
        if isRadio(ref.id) {
            return .error(OctoStrings.t("siri.radio_cannot_play"))
        }
        if isOpenedFile(ref.id) {
            return .error(OctoStrings.t("siri.opened_file_cannot_play"))
        }
        let resolved = await refreshSongRef(ref, data: data)
        if resolved.inLibrary, let track = await data.library.songs(ids: [resolved.id]).first {
            var song = track.asSong
            song.id = track.id
            return .ok(song)
        }
        if resolved.isOnline {
            guard keepsInQueue(isFind: true, mode: data.session.outsideMusic) else {
                return .error(OUTSIDE_OFF_NOTE)
            }
            guard data.session.client != nil else {
                return .error(OctoStrings.t("siri.sign_in_play_songs"))
            }
            guard OnlineWatch.shared.online else {
                return .error(OctoStrings.t("siri.offline_songs"))
            }
            if let track = await data.library.songs(ids: [resolved.id]).first {
                var song = track.asSong
                song.id = track.id
                return .ok(song)
            }
            let bareId = findServerId(resolved.serverId ?? resolved.id)
            return .ok(Song(id: bareId, title: resolved.title, artist: resolved.artist, album: resolved.album, isExternal: true))
        }
        return .error(OctoStrings.t("siri.song_gone", ["title": ref.title]))
    }

    private func addResolvedTrackToPlaylist(
        trackId: String,
        isOnline: Bool,
        songTitle: String,
        summary: PlaylistSummary,
        data: DataServices
    ) async -> PlaylistWriteOutcome {
        if !isWritablePlaylist(summary) {
            return PlaylistWriteOutcome(hardError: OctoStrings.t("siri.playlist_cannot_add", ["name": summary.name]))
        }
        if isOnline {
            if !data.playlistSync.findsGoIn {
                return PlaylistWriteOutcome(hardError: OctoStrings.t("siri.not_in_library_wait_download", ["title": songTitle, "playlist": summary.name]))
            }
            if refusesFinds(summary.upkeep) {
                return PlaylistWriteOutcome(hardError: PlaylistFolderWords.upkeepRefusesFinds)
            }
        }
        // Idempotent check: avoid adding duplicates when an automation runs twice.
        let existing = await data.library.playlistTracks(summary.id)
        if existing.contains(where: { $0.track.id == trackId }) {
            return PlaylistWriteOutcome(alreadyPresent: true, playlistName: summary.name)
        }
        do {
            let outcome = try await data.playlists.addAndWait(summary.id, trackIds: [trackId])
            if outcome.skippedByServer {
                return PlaylistWriteOutcome(hardError: OctoStrings.t("siri.server_skipped_song", ["title": songTitle, "playlist": summary.name]))
            }
            if outcome.addedRowIds.isEmpty {
                return PlaylistWriteOutcome(hardError: OctoStrings.t("siri.could_not_add_to_playlist", ["title": songTitle, "playlist": summary.name]))
            }
            return PlaylistWriteOutcome(
                added: true,
                localOnly: outcome.syncOutcome == .queuedOffline,
                playlistName: summary.name
            )
        } catch {
            return PlaylistWriteOutcome(hardError: OctoStrings.t("siri.could_not_add_to_playlist", ["title": songTitle, "playlist": summary.name]))
        }
    }

    private func shortcutCandidate(from track: LibraryTrack, inLibrary: Bool, sourceId: String?) -> ShortcutSongCandidate {
        let online = !inLibrary || isFind(track.id)
        let srvId = online ? findServerId(track.id) : serverId(of: track.id, sourceId: sourceId)
        return ShortcutSongCandidate(
            id: track.id,
            title: track.title,
            artist: track.artist,
            album: track.album,
            inLibrary: !online,
            isOnline: online,
            serverId: srvId
        )
    }

    private func songRef(from candidate: ShortcutSongCandidate) -> ShortcutSongRef {
        ShortcutSongRef(
            id: candidate.id,
            title: candidate.title,
            artist: candidate.artist,
            album: candidate.album,
            inLibrary: candidate.inLibrary,
            isOnline: candidate.isOnline,
            serverId: candidate.serverId
        )
    }

    private func songRef(from track: LibraryTrack, sourceId: String?) -> ShortcutSongRef {
        let online = isFind(track.id)
        let srvId = online ? findServerId(track.id) : serverId(of: track.id, sourceId: sourceId)
        return ShortcutSongRef(
            id: track.id,
            title: track.title,
            artist: track.artist,
            album: track.album,
            inLibrary: !online,
            isOnline: online,
            serverId: srvId
        )
    }
}
