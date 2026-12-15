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
    static let noSongs = "No songs in your library yet"
    static let noLiked = "No liked songs yet"
    static let nothingToPlay = "Nothing to play"
    static let noRadio = "No songs to start a radio from"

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
            player.play(ids: ids, shuffled: shuffled)
        }
        return nil
    }

    /// Carries on with the queue, or with none, shuffles everything, as the play button does.
    private func resumeOrShuffle() async -> String? {
        guard player.engine.queue.isEmpty else {
            // A queue that played out starts the song it ended on again from its start.
            if player.engine.state == .ended { player.engine.seek(to: player.engine.queue.current) }
            player.resume()
            return nil
        }
        guard let picks else {
            await player.shuffleLibrary()
            return nil
        }
        let ids = await picks.everything()
        guard !ids.isEmpty else { return Self.noSongs }
        player.play(ids: ids, shuffled: true)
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
                player.play(ids: ids, shuffled: true)
                words = nil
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
        await player.playFromSearch(words)
        guard player.engine.queue.isEmpty else { return nil }
        return words.isEmpty ? Self.noSongs : Self.nothingToPlay
    }

    /// Plays what a spoken request asks for.
    func voice(_ ask: VoiceAsk) async -> String? {
        switch ask {
        case .search(let text): return await playMusic(text)
        case .liked: return await run(.quick(.liked))
        case .resume: return await run(.play)
        case .playlist(let name):
            let key = matchKey(name)
            if let list = await library?.playlists().first(where: { matchKey($0.name) == key }) {
                return await play(MusicItemRef(kind: .playlist, libraryId: list.id, title: list.name))
            }
            return await playMusic(name)
        case .radio(let text):
            guard let item = await find(text).first(where: { $0.kind != .playlist && $0.kind != .liked }) else { return Self.noRadio }
            return await startRadio(item)
        }
    }

    // MARK: Library items

    /// Plays one library item: an album in its order, an artist's songs shuffled, a playlist in
    /// its order, a song on its own, the liked songs shuffled.
    func play(_ item: MusicItemRef) async -> String? {
        await restored()
        guard let library else { return Self.nothingToPlay }
        switch item.kind {
        case .liked:
            return await run(.quick(.liked))
        case .album:
            let ids = await library.albumTracks(item.libraryId).map(\.id)
            guard !ids.isEmpty else { return Self.nothingToPlay }
            player.play(ids: ids, name: item.title)
        case .artist:
            var ids: [String] = []
            for album in await library.artistAlbums(item.libraryId) { ids += await library.albumTracks(album.id).map(\.id) }
            if ids.isEmpty { ids = await library.artistTracks(item.libraryId).map(\.id) }
            guard !ids.isEmpty else { return Self.nothingToPlay }
            player.play(ids: ids, name: item.title, shuffled: true)
        case .playlist:
            let ids = await library.playlistTracks(item.libraryId).map(\.track.id)
            guard !ids.isEmpty else { return Self.nothingToPlay }
            player.play(ids: ids, name: item.title)
        case .song:
            guard await library.track(item.libraryId) != nil else { return Self.nothingToPlay }
            player.play(ids: [item.libraryId])
        }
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
        await player.startRadio(from: song)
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

    func searchSongs(title: String, artist: String?, scope: ShortcutSearchScope, limit: Int) async -> ShortcutResult<[OctoSystem.SongRef]> {
        guard let data = player.data else { return .error(Self.noSongs) }
        let clamped = ShortcutSongMatcher.clampedLimit(limit)
        let queryText = ShortcutSongMatcher.buildQuery(title: title, artist: artist)
        guard !queryText.isEmpty else { return .ok([]) }

        var libraryTracks: [LibraryTrack] = []
        if scope.includesLibrary {
            libraryTracks = await searchLibraryTracks(title: title, artist: artist, library: data.library)
        }

        var onlineTracks: [LibraryTrack] = []
        var onlineError: String?
        if scope.includesOnline {
            if data.discovery.sourceId == nil {
                if scope == .online {
                    return .error("No server is signed in.")
                }
            } else {
                do {
                    if let found = try await data.discovery.search(queryText) {
                        if await data.discovery.takeIn(found), scope.includesLibrary {
                            libraryTracks = await searchLibraryTracks(title: title, artist: artist, library: data.library)
                        }
                        onlineTracks = found.songs
                    }
                    // If combined title + artist returned no online hits, retry once with just the clean title.
                    if onlineTracks.isEmpty, let artist, !artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        let titleOnly = ShortcutSongMatcher.buildQuery(title: title, artist: nil)
                        if !titleOnly.isEmpty, titleOnly != queryText, let fallback = try await data.discovery.search(titleOnly) {
                            if await data.discovery.takeIn(fallback), scope.includesLibrary {
                                libraryTracks = await searchLibraryTracks(title: title, artist: artist, library: data.library)
                            }
                            onlineTracks = fallback.songs
                        }
                    }
                } catch {
                    onlineError = userMessage(error)
                }
            }
        }

        if let onlineError, scope == .online || libraryTracks.isEmpty {
            return .error(onlineError)
        }

        let sourceId = data.discovery.sourceId
        let candidates = libraryTracks.map { shortcutCandidate(from: $0, inLibrary: true, sourceId: sourceId) }
            + onlineTracks.map { shortcutCandidate(from: $0, inLibrary: false, sourceId: sourceId) }
        let ranked = ShortcutSongMatcher.rank(candidates: candidates, title: title, artist: artist, limit: clamped)
        return .ok(ranked.map(songRef(from:)))
    }

    func songs(ids: [String]) async -> [OctoSystem.SongRef] {
        guard let data = player.data, !ids.isEmpty else { return [] }
        let sourceId = data.discovery.sourceId
        return await data.library.songs(ids: ids).map { songRef(from: $0, sourceId: sourceId) }
    }

    func suggestedSongs() async -> [OctoSystem.SongRef] {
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
        song: OctoSystem.SongRef?,
        title: String?,
        artist: String?,
        playlist: PlaylistRef?,
        waitForDownload: Bool
    ) async -> ShortcutAddOutcome {
        guard let data = player.data else {
            return ShortcutAddOutcome(status: .failed(Self.noSongs))
        }

        // 1. Resolve the song from either the provided entity or a title/artist search.
        let resolved: OctoSystem.SongRef
        if let given = song {
            resolved = await refreshSongRef(given, data: data)
        } else {
            let trimmedTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !trimmedTitle.isEmpty else {
                return ShortcutAddOutcome(status: .failed("Provide a song or a song title."))
            }
            switch await searchSongs(title: trimmedTitle, artist: artist, scope: .all, limit: 10) {
            case .error(let words):
                return ShortcutAddOutcome(status: .failed(words))
            case .ok(let matches):
                guard let best = matches.first else {
                    let queryDesc = artist.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : "\(trimmedTitle) by \($0)" } ?? trimmedTitle
                    return ShortcutAddOutcome(status: .failed("Could not find \"\(queryDesc)\" in your library or online."))
                }
                resolved = await refreshSongRef(best, data: data)
            }
        }

        // 2. If already in library, optionally add straight to the playlist.
        if resolved.inLibrary {
            guard let playlist else {
                return ShortcutAddOutcome(status: .alreadyInLibrary, song: resolved)
            }
            let (added, note) = await addResolvedTrackToPlaylist(
                trackId: resolved.id,
                isOnline: false,
                songTitle: resolved.title,
                playlist: playlist,
                data: data
            )
            return ShortcutAddOutcome(status: .alreadyInLibrary, song: resolved, playlistAdded: added, playlistNote: note)
        }

        // 3. Song is outside the library: request download or Family save via Downloads.addOutside.
        let bareServerId = findServerId(resolved.serverId ?? resolved.id)
        let externalSong = Song(
            id: bareServerId,
            title: resolved.title,
            artist: resolved.artist,
            album: resolved.album,
            isExternal: true
        )
        let route = outsideRoute(data.downloads.outsideAdd())
        let ask = await data.downloads.addOutside(externalSong, announceError: false)
        if let refusal = ask.refusal {
            return ShortcutAddOutcome(status: .refused(refusal), song: resolved)
        }
        guard ask.asked else {
            return ShortcutAddOutcome(status: .failed(ask.error ?? "Could not add \"\(resolved.title)\"."), song: resolved)
        }

        let fId = findId(bareServerId)
        if route == .toggleSave {
            guard let playlist else {
                return ShortcutAddOutcome(status: .saved, song: resolved)
            }
            let (added, note) = await addResolvedTrackToPlaylist(
                trackId: fId,
                isOnline: true,
                songTitle: resolved.title,
                playlist: playlist,
                data: data
            )
            return ShortcutAddOutcome(status: .saved, song: resolved, playlistAdded: added, playlistNote: note)
        }

        // 4. Download was requested. Optionally await adoption and/or add to playlist.
        let targetPlaylistSummary: PlaylistSummary? = if let playlist {
            await data.library.playlists().first { $0.id == playlist.id }
        } else {
            nil
        }
        let canAddFindImmediately = targetPlaylistSummary.map {
            data.playlistSync.findsGoIn && !refusesFinds($0.upkeep) && !($0.family && !$0.familyMayAdd) && !$0.octoImport
        } ?? false

        if waitForDownload {
            let stopShowing = data.downloads.showing(bareServerId)
            defer { stopShowing() }
            let adoption = await waitForShortcutAdoption(timeout: .seconds(20), pollInterval: .milliseconds(500)) {
                await MainActor.run { () -> ShortcutAdoptionPoll in
                    if let adoptedId = data.downloads.adoptions?[fId], !adoptedId.isEmpty {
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
                let upgraded: OctoSystem.SongRef
                if let track = await data.library.track(adoptedId) {
                    upgraded = songRef(from: track, sourceId: data.discovery.sourceId)
                } else {
                    upgraded = OctoSystem.SongRef(
                        id: adoptedId,
                        title: resolved.title,
                        artist: resolved.artist,
                        album: resolved.album,
                        inLibrary: true,
                        isOnline: false,
                        serverId: bareServerId
                    )
                }
                guard let playlist else {
                    return ShortcutAddOutcome(status: .downloaded, song: upgraded)
                }
                let (added, note) = await addResolvedTrackToPlaylist(
                    trackId: upgraded.id,
                    isOnline: false,
                    songTitle: upgraded.title,
                    playlist: playlist,
                    data: data
                )
                return ShortcutAddOutcome(status: .downloaded, song: upgraded, playlistAdded: added, playlistNote: note)

            case .failed(let reason):
                return ShortcutAddOutcome(
                    status: .failed(reason ?? "Download failed for \"\(resolved.title)\"."),
                    song: resolved
                )

            case .timedOut, .cancelled:
                guard let playlist else {
                    return ShortcutAddOutcome(
                        status: .downloadRequested,
                        song: resolved,
                        playlistAdded: false,
                        playlistNote: "Still downloading in the background."
                    )
                }
                if canAddFindImmediately {
                    let (added, note) = await addResolvedTrackToPlaylist(
                        trackId: fId,
                        isOnline: true,
                        songTitle: resolved.title,
                        playlist: playlist,
                        data: data
                    )
                    return ShortcutAddOutcome(status: .downloadRequested, song: resolved, playlistAdded: added, playlistNote: note)
                }
                return ShortcutAddOutcome(
                    status: .downloadRequested,
                    song: resolved,
                    playlistAdded: false,
                    playlistNote: "Still downloading. Add it to \"\(playlist.name)\" once it arrives in your library."
                )
            }
        }

        guard let playlist else {
            return ShortcutAddOutcome(status: .downloadRequested, song: resolved)
        }
        if canAddFindImmediately {
            let (added, note) = await addResolvedTrackToPlaylist(
                trackId: fId,
                isOnline: true,
                songTitle: resolved.title,
                playlist: playlist,
                data: data
            )
            return ShortcutAddOutcome(status: .downloadRequested, song: resolved, playlistAdded: added, playlistNote: note)
        }
        let note: String
        if let summary = targetPlaylistSummary {
            if summary.family && !summary.familyMayAdd || summary.octoImport {
                note = "You cannot add songs to \"\(summary.name)\"."
            } else if refusesFinds(summary.upkeep) {
                note = PlaylistFolderWords.upkeepRefusesFinds
            } else {
                note = "It can be added to \"\(summary.name)\" once it finishes downloading."
            }
        } else {
            note = "Playlist \"\(playlist.name)\" was not found."
        }
        return ShortcutAddOutcome(status: .downloadRequested, song: resolved, playlistAdded: false, playlistNote: note)
    }

    func addSongToPlaylist(_ song: OctoSystem.SongRef, playlist: PlaylistRef) async -> ShortcutResult<String> {
        guard let data = player.data else { return .error(Self.noSongs) }
        let resolved = await refreshSongRef(song, data: data)
        if !resolved.inLibrary {
            // Ensure online finds are stored in the catalog before adding when findsGoIn allows them.
            let bareId = findServerId(resolved.serverId ?? resolved.id)
            let fId = findId(bareId)
            if await data.library.finds([fId]).isEmpty {
                let raw = Song(id: bareId, title: resolved.title, artist: resolved.artist, album: resolved.album, isExternal: true)
                _ = await data.discovery.idsFromServer([raw])
            }
        }
        let (added, note) = await addResolvedTrackToPlaylist(
            trackId: resolved.inLibrary ? resolved.id : findId(findServerId(resolved.serverId ?? resolved.id)),
            isOnline: !resolved.inLibrary,
            songTitle: resolved.title,
            playlist: playlist,
            data: data
        )
        if added {
            return .ok("Added \"\(resolved.title)\" to \"\(note ?? playlist.name)\".")
        }
        return .error(note ?? "Could not add \"\(resolved.title)\" to \"\(playlist.name)\".")
    }

    func createPlaylist(name: String, songs: [OctoSystem.SongRef]) async -> ShortcutResult<PlaylistRef> {
        guard let data = player.data else { return .error(Self.noSongs) }
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .error("Provide a name for the playlist.") }

        var trackIds: [String] = []
        let findsAllowed = data.playlistSync.findsGoIn
        for song in songs {
            let resolved = await refreshSongRef(song, data: data)
            if resolved.inLibrary {
                trackIds.append(resolved.id)
            } else if findsAllowed {
                let bareId = findServerId(resolved.serverId ?? resolved.id)
                let fId = findId(bareId)
                if await data.library.finds([fId]).isEmpty {
                    let raw = Song(id: bareId, title: resolved.title, artist: resolved.artist, album: resolved.album, isExternal: true)
                    _ = await data.discovery.idsFromServer([raw])
                }
                trackIds.append(fId)
            }
        }

        if !songs.isEmpty && trackIds.isEmpty {
            return .error("Those songs are not in your library yet. Add them to your library before creating a playlist with them.")
        }

        do {
            let id = try await data.playlists.createAndWait(trimmed, trackIds: trackIds, syncNow: true)
            let count = await data.library.playlistTracks(id).count
            return .ok(PlaylistRef(id: id, name: trimmed, songCount: count))
        } catch {
            return .error("Could not create playlist \"\(trimmed)\".")
        }
    }

    func playlists() async -> [PlaylistRef] {
        guard let library else { return [] }
        return await library.playlists().map { PlaylistRef(id: $0.id, name: $0.name, songCount: $0.songCount) }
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

    func playSong(_ song: OctoSystem.SongRef) async -> String? {
        await restored()
        guard let playable = await playableSong(for: song) else { return Self.nothingToPlay }
        await player.playNow([playable])
        return player.engine.queue.isEmpty ? Self.nothingToPlay : nil
    }

    func playNext(_ song: OctoSystem.SongRef) async -> String? {
        await restored()
        guard let playable = await playableSong(for: song) else { return Self.nothingToPlay }
        let count = await player.playNextNow([playable])
        return count > 0 ? nil : "Could not queue \"\(song.title)\"."
    }

    func addToQueue(_ song: OctoSystem.SongRef) async -> String? {
        await restored()
        guard let playable = await playableSong(for: song) else { return Self.nothingToPlay }
        let count = await player.appendNow([playable])
        return count > 0 ? nil : "Could not add \"\(song.title)\" to the queue."
    }

    func setShuffle(_ enabled: Bool) async -> String? {
        await restored()
        player.setShuffle(enabled)
        return nil
    }

    func setRepeat(_ choice: ShortcutRepeatChoice) async -> String? {
        await restored()
        let mode: OctoKit.RepeatMode = switch choice {
        case .off: .off
        case .all: .all
        case .one: .one
        }
        player.setRepeat(mode)
        return nil
    }

    func likeCurrentSong() async -> ShortcutResult<String> {
        await restored()
        guard let item = player.currentItem, let current = player.current else {
            return .error("Nothing is playing right now.")
        }
        if item.isRadioStation {
            return .error("Live radio stations cannot be liked.")
        }
        if item.isFind {
            return .error("\"\(current.title)\" is not in your library yet. Add it to your library before liking it.")
        }
        guard let data = player.data else { return .error(Self.noSongs) }
        let alreadyLiked = (try? await data.library.store.isLiked(item.trackId)) ?? data.likes.isLiked(item.trackId)
        if alreadyLiked {
            return .ok("\"\(current.title)\" is already in your Liked songs.")
        }
        let saved = await data.likes.setAndWait(item.trackId, liked: true)
        if saved {
            return .ok("Added \"\(current.title)\" to your Liked songs.")
        }
        return .error("Could not like \"\(current.title)\".")
    }

    func currentSong() async -> ShortcutResult<OctoSystem.SongRef?> {
        await restored()
        guard let item = player.currentItem, let current = player.current else {
            return .ok(nil)
        }
        if !item.isFind, !item.isRadioStation, let track = await library?.track(item.trackId) {
            return .ok(songRef(from: track, sourceId: player.data?.discovery.sourceId))
        }
        if item.isFind {
            let bareId = findServerId(item.trackId)
            return .ok(OctoSystem.SongRef(
                id: item.trackId,
                title: current.title,
                artist: current.byline,
                album: current.album ?? "",
                inLibrary: false,
                isOnline: true,
                serverId: bareId
            ))
        }
        return .ok(OctoSystem.SongRef(
            id: item.trackId,
            title: current.title,
            artist: current.byline,
            album: current.album ?? "",
            inLibrary: false,
            isOnline: item.isRadioStation,
            serverId: nil
        ))
    }

    // MARK: Shortcuts helpers

    private func searchLibraryTracks(title: String, artist: String?, library: Library) async -> [LibraryTrack] {
        var tracks: [LibraryTrack] = []
        let exactKeys = Array(SongIdentity.titleLookupKeys(title, artist))
        if !exactKeys.isEmpty {
            tracks += await library.tracksWithKeys(exactKeys)
        }
        for query in ShortcutSongMatcher.libraryQueries(title: title, artist: artist) {
            tracks += await library.search(query, artists: 0, albums: 0, songs: 50).tracks
        }
        var seen = Set<String>()
        return tracks.filter { !isFind($0.id) && seen.insert($0.id).inserted }
    }

    private func refreshSongRef(_ ref: OctoSystem.SongRef, data: DataServices) async -> OctoSystem.SongRef {
        let sourceId = data.discovery.sourceId
        if let track = await data.library.songs(ids: [ref.id]).first {
            return songRef(from: track, sourceId: sourceId)
        }
        if ref.isOnline {
            let bareId = findServerId(ref.serverId ?? ref.id)
            let fId = findId(bareId)
            let adoptedId: String?
            if let liveAdopted = data.downloads.adoptions?[fId], !liveAdopted.isEmpty {
                adoptedId = liveAdopted
            } else {
                adoptedId = await data.library.adoptions()[fId]
            }
            if let adoptedId, !adoptedId.isEmpty,
               let track = await data.library.track(adoptedId) {
                return songRef(from: track, sourceId: sourceId)
            }
        }
        return ref
    }

    private func playableSong(for ref: OctoSystem.SongRef) async -> Song? {
        guard let data = player.data else { return nil }
        let resolved = await refreshSongRef(ref, data: data)
        if let track = await data.library.songs(ids: [resolved.id]).first {
            var song = track.asSong
            song.id = track.id
            return song
        }
        if resolved.isOnline {
            let bareId = findServerId(resolved.serverId ?? resolved.id)
            return Song(id: bareId, title: resolved.title, artist: resolved.artist, album: resolved.album, isExternal: true)
        }
        return nil
    }

    private func addResolvedTrackToPlaylist(
        trackId: String,
        isOnline: Bool,
        songTitle: String,
        playlist: PlaylistRef,
        data: DataServices
    ) async -> (added: Bool, note: String?) {
        guard let summary = await data.library.playlists().first(where: { $0.id == playlist.id }) else {
            return (false, "Playlist \"\(playlist.name)\" was not found.")
        }
        if (summary.family && !summary.familyMayAdd) || summary.octoImport {
            return (false, "You cannot add songs to \"\(summary.name)\".")
        }
        if isOnline {
            if !data.playlistSync.findsGoIn {
                return (false, "\"\(songTitle)\" is not in your library yet. Add it to your library and wait for it to download before adding it to \"\(summary.name)\".")
            }
            if refusesFinds(summary.upkeep) {
                return (false, PlaylistFolderWords.upkeepRefusesFinds)
            }
        }
        do {
            let rows = try await data.playlists.addAndWait(summary.id, trackIds: [trackId])
            if rows.isEmpty {
                return (false, "Could not add \"\(songTitle)\" to \"\(summary.name)\".")
            }
            return (true, summary.name)
        } catch {
            return (false, "Could not add \"\(songTitle)\" to \"\(summary.name)\".")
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

    private func songRef(from candidate: ShortcutSongCandidate) -> OctoSystem.SongRef {
        OctoSystem.SongRef(
            id: candidate.id,
            title: candidate.title,
            artist: candidate.artist,
            album: candidate.album,
            inLibrary: candidate.inLibrary,
            isOnline: candidate.isOnline,
            serverId: candidate.serverId
        )
    }

    private func songRef(from track: LibraryTrack, sourceId: String?) -> OctoSystem.SongRef {
        let online = isFind(track.id)
        let srvId = online ? findServerId(track.id) : serverId(of: track.id, sourceId: sourceId)
        return OctoSystem.SongRef(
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
