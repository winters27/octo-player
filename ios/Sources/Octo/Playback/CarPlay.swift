import CarPlay
import Observation
import OctoKit
import UIKit

/// Octo in the car: tabs for Recent, Playlists, Albums and Artists, Up Next queue management,
/// album/artist navigation, live radio, offline downloaded browsing, and the system Now Playing
/// screen. The car only shows apps signed with Apple's CarPlay audio entitlement.
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private var interfaceController: CPInterfaceController?
    private var library: CarLibrary?
    /// Waits for the app's parts while the car is connected.
    private var waitForParts: Task<Void, Never>?
    /// The empty list shown until the lists come, with the words that say why they are not there.
    private var waiting: CPListTemplate?
    /// Raised by each connect and disconnect, so words followed for an earlier connection end.
    private var generation = 0

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect interfaceController: CPInterfaceController) {
        MainActor.assumeIsolated {
            // A car connecting is the app's first active even when the app never comes to the
            // front; it is no unlock, so the lists wait for the parts.
            Launch.shared.carPlayConnected()
            generation += 1
            self.interfaceController = interfaceController
            // The car needs a root from the start, whatever there is to say yet.
            let list = CPListTemplate(title: "Octo", sections: [])
            waiting = list
            showLaunchLine()
            interfaceController.setRootTemplate(list, animated: false, completion: nil)
            waitForParts?.cancel()
            waitForParts = Task { [weak self] in
                guard let player = await Launch.shared.parts()?.player, !Task.isCancelled,
                      let self, let interface = self.interfaceController else { return }
                self.showLists(player, on: interface)
            }
        }
    }

    /// While the parts are not made, the car says why in the empty list's words and follows the
    /// words as they change, none included, for this connection alone; the lists take its place
    /// once the parts come.
    private func showLaunchLine() {
        guard library == nil, let waiting else { return }
        let generation = generation
        let line = withObservationTracking { Launch.shared.carLine } onChange: { [weak self] in
            Task { @MainActor in
                guard let self, self.generation == generation else { return }
                self.showLaunchLine()
            }
        }
        waiting.emptyViewTitleVariants = line?.carWords ?? []
    }

    private func showLists(_ player: Player, on interfaceController: CPInterfaceController) {
        library?.stop()
        let library = CarLibrary(player: player, interface: interfaceController)
        self.library = library
        let root = library.start()
        interfaceController.setRootTemplate(root, animated: false, completion: nil)
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        MainActor.assumeIsolated {
            Launch.shared.carPlayDisconnected()
            generation += 1
            waitForParts?.cancel()
            waitForParts = nil
            self.interfaceController = nil
            waiting = nil
            library?.stop()
            library = nil
        }
    }
}

/// The car's browse tree, live playback bridge, and Now Playing observer.
@MainActor
final class CarLibrary: NSObject, CPNowPlayingTemplateObserver {
    private unowned let player: Player
    private weak var interface: CPInterfaceController?
    private let recent = CPListTemplate(title: "Recent", sections: [])
    private let playlists = CPListTemplate(title: "Playlists", sections: [])
    private let albums = CPListTemplate(title: "Albums", sections: [])
    private let artists = CPListTemplate(title: "Artists", sections: [])

    /// The pixels a row's cover is asked at: the list's largest row picture, in the car screen's
    /// own pixels.
    private let rowCoverPx: Int
    /// The pixels a visual shelf tile is asked at: `CPListImageRowItem.maximumImageSize` scaled
    /// to the car screen's own pixels.
    private let shelfCoverPx: Int
    private let shelfTileSize: CGSize
    private let shelfPlaceholder: UIImage

    private var copyWatch: Watch<String>?
    private var libraryWatch: Watch<LibraryStamp?>?
    private var playbackWatch: Watch<PlaybackStamp?>?
    private var refreshTask: Task<Void, Never>?
    private var stationsTask: Task<Void, Never>?
    private var cachedStations: [Station] = []
    private var busy = false
    private var stopped = false

    private weak var upNextTemplate: CPListTemplate?
    private weak var activeTracksTemplate: CPListTemplate?
    private var activeTrackRows: [(id: String, row: CPListItem)] = []
    private var activeDetailId: String?
    private weak var activeDetailTemplate: CPListTemplate?
    private var lastNowPlayingKey: NowPlayingButtonKey?

    private struct LibraryStamp: Equatable {
        var library: Int
        var likes: Int
        var playlists: Int
        var plays: Int
        var downloads: Int
        var offlineCount: Int
        var server: String?
    }

    private struct PlaybackStamp: Equatable {
        var currentKey: String?
        var trackId: String?
        var index: Int
        var queueCount: Int
        var upNextSlots: [QueueSlot]
        var isPlaying: Bool
        var shuffled: Bool
        var repeatMode: RepeatMode
        var heart: NotificationHeart
    }

    private struct NowPlayingButtonKey: Equatable {
        var state: CarPlayNowPlayingState
        var shuffled: Bool
        var repeatMode: RepeatMode
    }

    init(player: Player, interface: CPInterfaceController) {
        self.player = player
        self.interface = interface
        let scale = max(interface.carTraitCollection.displayScale, 1)
        let rowImage = CPListItem.maximumImageSize
        rowCoverPx = Int((max(rowImage.width, rowImage.height) * scale).rounded(.up))
        let shelfImage = CPListImageRowItemRowElement.maximumImageSize
        shelfTileSize = CGSize(width: max(shelfImage.width, 44), height: max(shelfImage.height, 44))
        shelfCoverPx = Int((max(shelfImage.width, shelfImage.height) * scale).rounded(.up))
        shelfPlaceholder = Self.makePlaceholderTile(size: shelfTileSize)
        super.init()
        recent.tabImage = UIImage(systemName: "clock")
        playlists.tabImage = UIImage(systemName: "music.note.list")
        albums.tabImage = UIImage(systemName: "square.stack")
        artists.tabImage = UIImage(systemName: "music.mic")
        playlists.emptyViewTitleVariants = ["No playlists yet"]
        albums.emptyViewTitleVariants = ["No albums yet"]
        artists.emptyViewTitleVariants = ["No artists yet"]
    }

    func start() -> CPTabBarTemplate {
        stopped = false
        CPNowPlayingTemplate.shared.add(self)
        player.onLibraryChanged = { [weak self] in self?.scheduleReload() }
        player.onHeartChange = { [weak self] _ in self?.updateNowPlaying() }
        updateNowPlaying()
        reload()
        refreshStations()

        // While the server's music is still to come, the tabs that show it say how far it is,
        // again on each step and whole percent.
        copyWatch?.stop()
        copyWatch = Watch({ [weak self] in self?.copyKey ?? "" }) { [weak self] _ in
            guard let self, !self.stopped else { return }
            Task { @MainActor [weak self] in
                guard let self, !self.stopped else { return }
                await self.fillRecent()
                await self.fillAlbums()
                await self.fillArtists()
            }
        }

        // Observe library, likes, playlists, plays, and offline downloads with a 250 ms debounce
        // so tabs stay fresh while driving without churning on bulk sync updates.
        libraryWatch?.stop()
        libraryWatch = Watch({ [weak self] in self?.currentLibraryStamp() }) { [weak self] _ in
            self?.scheduleReload()
        }

        // Observe live playback, queue, shuffle, repeat, and heart state so Now Playing,
        // Up Next, and playing indicators stay accurate immediately.
        playbackWatch?.stop()
        playbackWatch = Watch({ [weak self] in self?.currentPlaybackStamp() }) { [weak self] _ in
            self?.playbackChanged()
        }

        let tabs = CarPlayLimits.clamp([recent, playlists, albums, artists], limit: min(CPTabBarTemplate.maximumTabCount, CarPlayLimits.maxTabCount))
        return CPTabBarTemplate(templates: tabs)
    }

    func stop() {
        stopped = true
        CPNowPlayingTemplate.shared.remove(self)
        refreshTask?.cancel()
        refreshTask = nil
        stationsTask?.cancel()
        stationsTask = nil
        copyWatch?.stop()
        copyWatch = nil
        libraryWatch?.stop()
        libraryWatch = nil
        playbackWatch?.stop()
        playbackWatch = nil
        player.onLibraryChanged = nil
        player.onHeartChange = nil
        upNextTemplate = nil
        activeTracksTemplate = nil
        activeTrackRows = []
        activeDetailId = nil
        activeDetailTemplate = nil
        lastNowPlayingKey = nil
    }

    private var data: DataServices? { player.data }
    private var maxItems: Int { max(CPListTemplate.maximumItemCount, 1) }
    private var maxSections: Int { max(CPListTemplate.maximumSectionCount, 1) }

    /// What the car shows of a first copy: its step and whole percent while the music is to come.
    private var copyKey: String {
        guard let sync = data?.serverSync, sync.awaiting == true else { return "" }
        let run = sync.copyRun
        return "\(run?.step.rawValue ?? -1)|\(run?.fraction.map(CopyWords.percent) ?? -1)"
    }

    private func currentLibraryStamp() -> LibraryStamp? {
        guard let data else { return nil }
        let library = data.library
        return LibraryStamp(
            library: library.libraryVersion,
            likes: library.likesVersion,
            playlists: library.playlistsVersion,
            plays: library.playsVersion,
            downloads: library.downloadsVersion,
            offlineCount: data.offline.done.count,
            server: library.serverInUse)
    }

    private func currentPlaybackStamp() -> PlaybackStamp {
        PlaybackStamp(
            currentKey: player.currentItem?.id,
            trackId: player.currentItem?.trackId,
            index: player.index,
            queueCount: player.items.count,
            upNextSlots: player.upNextSlots,
            isPlaying: player.isPlaying,
            shuffled: player.shuffled,
            repeatMode: player.repeatMode,
            heart: player.heart)
    }

    private func scheduleReload() {
        guard !stopped else { return }
        refreshTask?.cancel()
        refreshTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(250))
            guard let self, !Task.isCancelled, !self.stopped else { return }
            await self.reloadAll()
            self.refreshStations()
        }
    }

    /// Reads every tab again, as on connect or after a server switch.
    func reload() {
        guard !stopped else { return }
        refreshTask?.cancel()
        refreshTask = Task { @MainActor [weak self] in
            guard let self, !Task.isCancelled, !self.stopped else { return }
            await self.reloadAll()
        }
    }

    private func reloadAll() async {
        await fillRecent()
        await fillPlaylists()
        await fillAlbums()
        await fillArtists()
        updateNowPlaying()
    }

    private func refreshStations() {
        stationsTask?.cancel()
        guard !stopped, let data, data.connectivity.online, data.discovery.offersStations else {
            if !cachedStations.isEmpty {
                cachedStations = []
                Task { @MainActor [weak self] in
                    guard let self, !self.stopped else { return }
                    await self.fillRecent()
                }
            }
            return
        }
        stationsTask = Task { @MainActor [weak self] in
            guard let self, !Task.isCancelled, !self.stopped else { return }
            let fetched = (try? await data.discovery.stations()) ?? []
            guard !Task.isCancelled, !self.stopped else { return }
            if fetched != self.cachedStations {
                self.cachedStations = fetched
                await self.fillRecent()
            }
        }
    }

    private func playbackChanged() {
        guard !stopped else { return }
        updateNowPlaying()
        if let upNext = upNextTemplate, interface?.templates.contains(where: { $0 === upNext }) == true {
            fillUpNext(upNext)
        }
        refreshPlayingIndicators()
    }

    private func refreshPlayingIndicators() {
        guard let template = activeTracksTemplate,
              interface?.templates.contains(where: { $0 === template }) == true else {
            activeTracksTemplate = nil
            activeTrackRows = []
            return
        }
        let currentId = player.currentItem?.trackId
        for entry in activeTrackRows {
            let playing = currentId != nil && entry.id == currentId
            if entry.row.isPlaying != playing {
                entry.row.isPlaying = playing
            }
        }
    }

    /// The first copy's status row while the server's music is still to come: it neither opens
    /// nor plays, and says how far the copy is, with the cover of a song that came.
    private func copyStatus() -> CPListItem? {
        guard let sync = data?.serverSync, sync.awaiting == true else { return nil }
        let run = sync.copyRun.flatMap { $0.account == sync.account?.id ? $0 : nil }
        let row = CPListItem(text: CopyWords.onItsWay, detailText: run.map(CopyWords.description), image: UIImage(systemName: "arrow.down.circle"))
        row.isEnabled = false
        if let artwork = run?.artwork { loadCover(artwork, into: row) }
        return row
    }

    // MARK: Tabs

    private func fillRecent() async {
        guard !stopped, let data else { return }
        let library = data.library
        let played = await library.recentlyPlayedAlbums(limit: 20)
        let added = await library.recentAlbums(limit: 20)
        let songs = await library.mostPlayedTracks(limit: 20)
        let downloadedCount = data.offline.done.count
        guard !stopped else { return }

        var specs: [(header: String?, items: [CPListTemplateItem])] = []

        if let coming = copyStatus() {
            specs.append((nil, [coming]))
        }

        // Quick Play actions: Shuffle all, Recently added, Album mix, and Downloaded (offline).
        let quickItems: [CPListTemplateItem] = [
            item("Shuffle all", nil, nil, symbol: "shuffle") { [weak self] in
                guard let self else { return }
                await self.player.shuffleLibrary()
                if !self.player.items.isEmpty {
                    await self.presentNowPlaying()
                }
            },
            item("Recently added", nil, nil, symbol: "clock.arrow.circlepath") { [weak self] in
                guard let self, let lib = self.data?.library else { return }
                let (ids, shuffled) = await QuickPicks(library: lib).songs(.recentlyAdded)
                await self.play(ids, from: 0, name: "Recently added", shuffled: shuffled)
            },
            item("Album mix", nil, nil, symbol: "square.stack.fill") { [weak self] in
                guard let self, let lib = self.data?.library else { return }
                let (ids, shuffled) = await QuickPicks(library: lib).songs(.albumMix)
                await self.play(ids, from: 0, name: "Album mix", shuffled: shuffled)
            },
            item("Downloaded", downloadedCount > 0 ? songCount(downloadedCount) : "Offline music", nil, symbol: "arrow.down.circle.fill") { [weak self] in
                await self?.openDownloaded()
            },
        ]
        specs.append(("Quick play", quickItems))

        // Visual artwork shelves for Recently played and Recently added albums.
        var shelfRows: [CPListTemplateItem] = []
        if !played.isEmpty {
            shelfRows.append(albumShelfRow(title: "Recently played", albums: played))
        }
        if !added.isEmpty {
            shelfRows.append(albumShelfRow(title: "Recently added", albums: added))
        }
        if !shelfRows.isEmpty {
            specs.append(("Albums", shelfRows))
        }

        // Live radio and server stations when available.
        if !cachedStations.isEmpty {
            let stationRows: [CPListTemplateItem] = cachedStations.map { station in
                let symbol = station.streamUrl != nil ? "antenna.radiowaves.left.and.right" : "dot.radiowaves.left.and.right"
                let detail = station.songCount.map(songCount) ?? (station.streamUrl != nil ? "Live radio" : "Station")
                return item(station.name, detail, station.artwork, symbol: symbol) { [weak self] in
                    await self?.playStation(station)
                }
            }
            specs.append(("Live radio", stationRows))
        }

        // Most played songs.
        if !songs.isEmpty {
            let ids = songs.map(\.id)
            let songRows: [CPListTemplateItem] = songs.enumerated().map { index, track in
                trackItem(track) { [weak self] in
                    await self?.play(ids, from: index, name: "Most played")
                }
            }
            specs.append(("Most played", songRows))
        }

        recent.updateSections(boundedSections(specs))
    }

    /// "Liked songs" when there are likes, then each playlist.
    private func fillPlaylists() async {
        guard !stopped, let library = data?.library else { return }
        var rows: [CPListTemplateItem] = []
        let liked = await library.likedCount()
        if liked > 0 {
            rows.append(item("Liked songs", songCount(liked), nil, symbol: "heart.fill") { [weak self] in
                await self?.openList("Liked songs", detailId: "liked") { await $0.likedTracks() }
            })
        }
        let lists = await library.playlists()
        guard !stopped else { return }
        for list in lists {
            rows.append(item(list.name, songCount(list.songCount), list.covers.first, symbol: "music.note.list") { [weak self] in
                await self?.openList(list.name, detailId: "playlist:\(list.id)") { await $0.playlistTracks(list.id).map(\.track) }
            })
        }
        playlists.updateSections(boundedSections([(nil, rows)]))
    }

    private func fillAlbums() async {
        guard !stopped, let library = data?.library else { return }
        let all = await library.albums()
        guard !stopped else { return }
        if all.isEmpty, let coming = copyStatus() {
            albums.updateSections([CPListSection(items: [coming])])
            return
        }
        let rows: [CPListTemplateItem] = CarPlayLimits.clamp(all, limit: maxItems).map(albumItem)
        albums.updateSections(boundedSections([(nil, rows)]))
    }

    private func fillArtists() async {
        guard !stopped, let library = data?.library else { return }
        let all = await library.artists()
        guard !stopped else { return }
        if all.isEmpty, let coming = copyStatus() {
            artists.updateSections([CPListSection(items: [coming])])
            return
        }
        let rows: [CPListTemplateItem] = CarPlayLimits.clamp(all, limit: maxItems).map { artist in
            item(artist.name, songCount(artist.songCount), artist.artwork, symbol: "music.mic") { [weak self] in
                await self?.openArtist(artist)
            }
        }
        artists.updateSections(boundedSections([(nil, rows)]))
    }

    // MARK: Detail Pages

    /// An album, a playlist, or Liked songs: Play + Shuffle, followed by its tracks.
    private func openList(_ title: String, detailId: String,
                          _ songs: @escaping @MainActor (Library) async -> [LibraryTrack]) async {
        guard !stopped, let library = data?.library else { return }
        if isDetailAlreadyTop(detailId) { return }
        let tracks = await songs(library)
        guard !stopped else { return }
        await pushTrackList(title: title, detailId: detailId, tracks: tracks)
    }

    private func pushTrackList(title: String, detailId: String, tracks: [LibraryTrack]) async {
        let ids = tracks.map(\.id)
        var actionRows: [CPListTemplateItem] = []
        if !ids.isEmpty {
            actionRows.append(item("Play", songCount(tracks.count), nil, symbol: "play.fill") { [weak self] in
                await self?.play(ids, from: 0, name: title, shuffled: false)
            })
            if ids.count > 1 {
                actionRows.append(item("Shuffle", songCount(tracks.count), nil, symbol: "shuffle") { [weak self] in
                    await self?.play(ids, from: 0, name: title, shuffled: true)
                })
            }
        }

        var tracked: [(id: String, row: CPListItem)] = []
        let trackBudget = max(0, maxItems - actionRows.count)
        let songRows: [CPListTemplateItem] = CarPlayLimits.clamp(tracks, limit: trackBudget).enumerated().map { index, track in
            let row = trackItem(track) { [weak self] in
                await self?.play(ids, from: index, name: title)
            }
            tracked.append((track.id, row))
            return row
        }

        let sections = boundedSections([
            (nil, actionRows),
            (tracks.isEmpty ? nil : "Songs", songRows),
        ])
        let page = CPListTemplate(title: title, sections: sections)
        if tracks.isEmpty {
            page.emptyViewTitleVariants = ["No songs"]
        }
        activeTracksTemplate = page
        activeTrackRows = tracked
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    /// An artist page: Play all + Shuffle, followed by the artist's albums.
    private func openArtist(_ artist: LibraryArtist) async {
        guard !stopped, let library = data?.library else { return }
        let detailId = "artist:\(artist.id)"
        if isDetailAlreadyTop(detailId) { return }
        let albumsOf = await library.artistAlbums(artist.id)
        let tracks = await library.artistTracks(artist.id)
        guard !stopped else { return }

        var allIds: [String] = []
        if !tracks.isEmpty {
            allIds = tracks.map(\.id)
        } else {
            for album in albumsOf {
                allIds += await library.albumTracks(album.id).map(\.id)
            }
        }

        var actionRows: [CPListTemplateItem] = []
        if !allIds.isEmpty {
            let count = songCount(allIds.count)
            actionRows.append(item("Play all", count, nil, symbol: "play.fill") { [weak self] in
                await self?.play(allIds, from: 0, name: artist.name, shuffled: false)
            })
            if allIds.count > 1 {
                actionRows.append(item("Shuffle", count, nil, symbol: "shuffle") { [weak self] in
                    await self?.play(allIds, from: 0, name: artist.name, shuffled: true)
                })
            }
        }

        let albumRows: [CPListTemplateItem] = albumsOf.map(albumItem)
        let sections = boundedSections([
            (nil, actionRows),
            (albumRows.isEmpty ? nil : "Albums", albumRows),
        ])
        let page = CPListTemplate(title: artist.name, sections: sections)
        if actionRows.isEmpty && albumRows.isEmpty {
            page.emptyViewTitleVariants = ["No albums yet"]
        }
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    /// Opens the full album list when tapping a visual shelf row header.
    private func openAlbumCollection(title: String, detailId: String, albums list: [LibraryAlbum]) async {
        guard !stopped else { return }
        if isDetailAlreadyTop(detailId) { return }
        let rows: [CPListTemplateItem] = CarPlayLimits.clamp(list, limit: maxItems).map(albumItem)
        let page = CPListTemplate(title: title, sections: boundedSections([(nil, rows)]))
        if rows.isEmpty {
            page.emptyViewTitleVariants = ["No albums"]
        }
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    /// Downloaded music from `data.offline.done`, working 100% offline.
    private func openDownloaded() async {
        guard !stopped, let data else { return }
        let detailId = "downloaded"
        if isDetailAlreadyTop(detailId) { return }
        let doneIds = Array(data.offline.done)
        let fetched = doneIds.isEmpty ? [] : await data.library.tracks(ids: doneIds)
        guard !stopped else { return }

        let tracks = fetched.sorted { a, b in
            let albumCmp = a.album.localizedCaseInsensitiveCompare(b.album)
            if albumCmp != .orderedSame { return albumCmp == .orderedAscending }
            if a.albumOrder != b.albumOrder { return a.albumOrder < b.albumOrder }
            let discA = a.discNo ?? 0, discB = b.discNo ?? 0
            if discA != discB { return discA < discB }
            let noA = a.trackNo ?? 0, noB = b.trackNo ?? 0
            if noA != noB { return noA < noB }
            return a.title.localizedCaseInsensitiveCompare(b.title) == .orderedAscending
        }

        let ids = tracks.map(\.id)
        var actionRows: [CPListTemplateItem] = []
        if !ids.isEmpty {
            actionRows.append(item("Play all", songCount(tracks.count), nil, symbol: "play.fill") { [weak self] in
                await self?.play(ids, from: 0, name: "Downloaded", shuffled: false)
            })
            if ids.count > 1 {
                actionRows.append(item("Shuffle", songCount(tracks.count), nil, symbol: "shuffle") { [weak self] in
                    await self?.play(ids, from: 0, name: "Downloaded", shuffled: true)
                })
            }
        }

        // Group downloaded tracks by album so drivers can jump straight to an offline album.
        var grouped: [String: [LibraryTrack]] = [:]
        var albumOrderKeys: [String] = []
        for track in tracks where !track.albumId.isEmpty {
            if grouped[track.albumId] == nil { albumOrderKeys.append(track.albumId) }
            grouped[track.albumId, default: []].append(track)
        }
        var albumRows: [CPListTemplateItem] = []
        for albumId in albumOrderKeys {
            guard let albumTracks = grouped[albumId], let first = albumTracks.first else { continue }
            let title = first.album.isEmpty ? "Unknown album" : first.album
            let subtitle = first.artist.isEmpty ? songCount(albumTracks.count) : "\(first.artist) \u{00B7} \(songCount(albumTracks.count))"
            albumRows.append(item(title, subtitle, first.artwork, symbol: "square.stack") { [weak self] in
                await self?.pushTrackList(title: title, detailId: "downloaded-album:\(albumId)", tracks: albumTracks)
            })
        }

        var tracked: [(id: String, row: CPListItem)] = []
        let songRows: [CPListTemplateItem] = tracks.enumerated().map { index, track in
            let row = trackItem(track) { [weak self] in
                await self?.play(ids, from: index, name: "Downloaded")
            }
            tracked.append((track.id, row))
            return row
        }

        var specs: [(header: String?, items: [CPListTemplateItem])] = []
        if !actionRows.isEmpty { specs.append((nil, actionRows)) }
        if !albumRows.isEmpty { specs.append(("Albums", albumRows)) }
        if !songRows.isEmpty { specs.append(("Songs", songRows)) }

        let page = CPListTemplate(title: "Downloaded", sections: boundedSections(specs))
        if tracks.isEmpty {
            page.emptyViewTitleVariants = ["No downloaded music"]
            page.emptyViewSubtitleVariants = ["Download albums or songs on your iPhone for offline listening."]
        }
        activeTracksTemplate = page
        activeTrackRows = tracked
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    // MARK: Now Playing & Observer

    /// Updates `CPNowPlayingTemplate.shared` buttons, Up Next, and Album/Artist toggles from
    /// current playback state.
    func updateNowPlaying() {
        guard !stopped else { return }
        let item = player.currentItem
        let liked = data?.likes.liked ?? []
        var downloadStates: [String: DownloadState] = [:]
        if let item, item.isFind, let downloads = data?.downloads {
            let serverId = isFind(item.trackId) ? String(item.trackId.dropFirst(findPrefix.count)) : item.trackId
            downloadStates[item.trackId] = downloads.state(serverId)
        }
        let state = CarPlayNowPlayingState.evaluate(
            trackId: item?.trackId,
            isFind: item?.isFind ?? false,
            albumId: item?.albumId,
            artistId: item?.artistId,
            queueCount: player.items.count,
            liked: liked,
            downloads: downloadStates,
            outsideAdd: data?.downloads.outsideAdd() ?? .none)

        let template = CPNowPlayingTemplate.shared
        template.isUpNextButtonEnabled = state.isUpNextEnabled
        template.upNextTitle = "Up Next"
        template.isAlbumArtistButtonEnabled = state.isAlbumArtistEnabled

        let key = NowPlayingButtonKey(state: state, shuffled: player.shuffled, repeatMode: player.repeatMode)
        guard key != lastNowPlayingKey else { return }
        lastNowPlayingKey = key

        var buttons: [CPNowPlayingButton] = []
        switch state.primaryAction {
        case .like(let isLiked):
            if let image = UIImage(systemName: isLiked ? "heart.fill" : "heart") {
                buttons.append(CPNowPlayingImageButton(image: image) { [weak self] _ in
                    MainActor.assumeIsolated { self?.player.likeFromOutside() }
                })
            }
        case .download:
            buttons.append(CPNowPlayingAddToLibraryButton { [weak self] _ in
                MainActor.assumeIsolated { self?.player.downloadFromOutside() }
            })
        case .none:
            break
        }

        if state.showsPlaybackModes {
            buttons.append(CPNowPlayingShuffleButton { [weak self] _ in
                MainActor.assumeIsolated { self?.player.toggleShuffle() }
            })
            buttons.append(CPNowPlayingRepeatButton { [weak self] _ in
                MainActor.assumeIsolated { self?.player.cycleRepeat() }
            })
        }

        if state.canStartRadio, let radioImage = UIImage(systemName: "dot.radiowaves.left.and.right") {
            buttons.append(CPNowPlayingImageButton(image: radioImage) { [weak self] _ in
                MainActor.assumeIsolated { self?.startRadioFromCurrent() }
            })
        }

        template.updateNowPlayingButtons(Array(buttons.prefix(4)))
    }

    private func startRadioFromCurrent() {
        guard !stopped, let current = player.current else { return }
        Task { @MainActor [weak self] in
            guard let self, !self.stopped else { return }
            await self.player.startRadio(from: current)
        }
    }

    nonisolated func nowPlayingTemplateUpNextButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
        MainActor.assumeIsolated {
            guard !stopped, !busy else { return }
            busy = true
            Task { @MainActor [weak self] in
                defer { self?.busy = false }
                await self?.openUpNext()
            }
        }
    }

    nonisolated func nowPlayingTemplateAlbumArtistButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
        MainActor.assumeIsolated {
            guard !stopped, !busy else { return }
            busy = true
            Task { @MainActor [weak self] in
                defer { self?.busy = false }
                await self?.openCurrentAlbumOrArtist()
            }
        }
    }

    private func openUpNext() async {
        guard !stopped, let interface else { return }
        if let existing = upNextTemplate, interface.templates.last === existing {
            fillUpNext(existing)
            return
        }
        let list = CPListTemplate(title: "Up Next", sections: [])
        list.emptyViewTitleVariants = ["Up Next is empty"]
        fillUpNext(list)
        upNextTemplate = list
        await push(list, animated: true)
    }

    private func fillUpNext(_ list: CPListTemplate) {
        let items = player.items
        guard !items.isEmpty else {
            list.updateSections([])
            return
        }
        let slots = player.upNextSlots
        let queueIndices: [Int]
        if !slots.isEmpty {
            let slice = CarPlayUpNextWindow.slice(total: slots.count, currentIndex: 0, limit: maxItems)
            queueIndices = slice.compactMap { pos in
                let idx = slots[pos].index
                return items.indices.contains(idx) ? idx : nil
            }
        } else {
            queueIndices = CarPlayUpNextWindow.slice(total: items.count, currentIndex: player.index, limit: maxItems)
        }

        let rows: [CPListTemplateItem] = queueIndices.map { queueIndex in
            let queueItem = items[queueIndex]
            let shown = queueItem.isRadioStation ? player.liveShown(songOf(queueItem)) : nil
            let title = shown?.title ?? queueItem.title
            let artist = shown?.artist ?? queueItem.artist
            let row = item(title, artist.isEmpty ? nil : artist, queueItem.artwork, symbol: queueItem.isRadioStation ? "antenna.radiowaves.left.and.right" : "music.note") { [weak self] in
                guard let self else { return }
                self.player.jump(to: queueIndex)
                await self.presentNowPlaying()
            }
            row.isPlaying = (queueIndex == player.index)
            row.playingIndicatorLocation = .leading
            row.isExplicitContent = queueItem.explicit
            return row
        }
        list.updateSections(boundedSections([(nil, rows)]))
    }

    private func openCurrentAlbumOrArtist() async {
        guard !stopped, let item = player.currentItem, !item.isRadioStation, !isOpenedFile(item.trackId), !item.isFind,
              let library = data?.library else { return }
        if let albumId = item.albumId, !albumId.isEmpty, let album = await library.album(albumId) {
            await openList(album.title, detailId: "album:\(album.id)") { await $0.albumTracks(album.id) }
            return
        }
        if let artistId = item.artistId, !artistId.isEmpty, let artist = await library.artist(artistId) {
            await openArtist(artist)
        }
    }

    // MARK: Rows & Artwork

    private func albumItem(_ album: LibraryAlbum) -> CPListItem {
        item(album.title, album.artist, album.artwork, symbol: "square.stack") { [weak self] in
            await self?.openList(album.title, detailId: "album:\(album.id)") { await $0.albumTracks(album.id) }
        }
    }

    private func albumShelfRow(title: String, albums list: [LibraryAlbum]) -> CPListImageRowItem {
        let count = min(list.count, max(Int(CPMaximumNumberOfGridImages), 1))
        let visible = Array(list.prefix(count))
        let elements = visible.map { album in
            CPListImageRowItemRowElement(
                image: shelfPlaceholder,
                title: album.title,
                subtitle: album.artist.isEmpty ? nil : album.artist)
        }
        let row = CPListImageRowItem(text: title, elements: elements, allowsMultipleLines: false)
        row.handler = { [weak self] _, done in
            let finish = Unchecked(done)
            MainActor.assumeIsolated {
                guard let self else {
                    finish.value()
                    return
                }
                self.runTap(finish: finish) { [weak self] in
                    await self?.openAlbumCollection(title: title, detailId: "shelf:\(title)", albums: list)
                }
            }
        }
        row.listImageRowHandler = { [weak self] _, index, done in
            let finish = Unchecked(done)
            MainActor.assumeIsolated {
                guard let self, visible.indices.contains(index) else {
                    finish.value()
                    return
                }
                let chosen = visible[index]
                self.runTap(finish: finish) { [weak self] in
                    await self?.openList(chosen.title, detailId: "album:\(chosen.id)") { await $0.albumTracks(chosen.id) }
                }
            }
        }
        loadShelfCovers(visible, into: row)
        return row
    }

    private func trackItem(_ track: LibraryTrack, choose: @escaping @MainActor () async -> Void) -> CPListItem {
        let row = item(track.title, track.artist, track.artwork, symbol: "music.note", choose: choose)
        row.isPlaying = (player.currentItem?.trackId == track.id)
        row.playingIndicatorLocation = .leading
        row.isExplicitContent = (track.explicit == true)
        return row
    }

    private func item(_ text: String, _ detail: String?, _ artwork: String?, symbol: String = "music.note",
                      choose: @escaping @MainActor () async -> Void) -> CPListItem {
        let row = CPListItem(text: text, detailText: detail, image: UIImage(systemName: symbol))
        row.handler = { [weak self] _, done in
            let finish = Unchecked(done)
            MainActor.assumeIsolated {
                guard let self else {
                    finish.value()
                    return
                }
                self.runTap(finish: finish, choose: choose)
            }
        }
        if let artwork { loadCover(artwork, into: row) }
        return row
    }

    private func runTap(finish: Unchecked<() -> Void>, choose: @escaping @MainActor () async -> Void) {
        guard !stopped, !busy else {
            finish.value()
            return
        }
        busy = true
        Task { @MainActor [weak self] in
            defer {
                self?.busy = false
                finish.value()
            }
            await choose()
        }
    }

    /// A row's cover, asked at the size the car draws a row's picture.
    private func loadCover(_ artwork: String, into row: CPListItem) {
        let session = player.session
        let px = rowCoverPx
        Task {
            if let image = await ArtworkCache.shared.image(artwork, px: px, client: session.client, signedInSource: session.inUse?.sourceId) {
                row.setImage(image)
            }
        }
    }

    /// Loads artwork tiles for a `CPListImageRowItem` shelf at `shelfCoverPx`.
    private func loadShelfCovers(_ albums: [LibraryAlbum], into row: CPListImageRowItem) {
        let session = player.session
        let px = shelfCoverPx
        let fallback = shelfPlaceholder
        Task { @MainActor [weak self] in
            guard let self, !self.stopped else { return }
            let client = session.client
            let sourceId = session.inUse?.sourceId
            var images = Array(repeating: fallback, count: albums.count)
            await withTaskGroup(of: (Int, UIImage?).self) { group in
                for (index, album) in albums.enumerated() {
                    guard let artwork = album.artwork else { continue }
                    group.addTask {
                        let image = await ArtworkCache.shared.image(artwork, px: px, client: client, signedInSource: sourceId)
                        return (index, image)
                    }
                }
                for await (index, image) in group {
                    if let image { images[index] = image }
                }
            }
            guard !self.stopped else { return }
            row.elements = albums.enumerated().map { index, album in
                CPListImageRowItemRowElement(
                    image: images[index],
                    title: album.title,
                    subtitle: album.artist.isEmpty ? nil : album.artist)
            }
        }
    }

    private static func makePlaceholderTile(size: CGSize) -> UIImage {
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { context in
            UIColor.secondarySystemFill.setFill()
            context.fill(CGRect(origin: .zero, size: size))
            if let symbol = UIImage(systemName: "music.note")?.withTintColor(.secondaryLabel, renderingMode: .alwaysOriginal) {
                let side = min(size.width, size.height) * 0.45
                let rect = CGRect(x: (size.width - side) / 2, y: (size.height - side) / 2, width: side, height: side)
                symbol.draw(in: rect)
            }
        }
    }

    // MARK: Playback & Navigation

    private func play(_ ids: [String], from index: Int, name: String? = nil, shuffled: Bool = false) async {
        guard !ids.isEmpty else { return }
        player.play(ids: ids, from: index, name: name, shuffled: shuffled)
        await presentNowPlaying()
    }

    private func playStation(_ station: Station) async {
        guard !stopped, let data else { return }
        if case .playStream(let stream) = stationTap(station) {
            let id = radioId(streamUrl: stream, name: station.name,
                             details: RadioDetails(coverArt: coverId(of: station.artwork) ?? station.id, homepage: station.homepage ?? ""))
            player.playStations([id], from: 0)
            await presentNowPlaying()
            return
        }
        guard let tracks = try? await data.discovery.stationSongs(station.id), !tracks.isEmpty, !stopped else { return }
        player.playServerList(tracks.map(\.asSong), id: station.id, name: station.name, octoGroup: station.octoGroup)
        await presentNowPlaying()
    }

    /// Presents `CPNowPlayingTemplate.shared` safely: never double-pushes, pops to it when
    /// already deeper in the stack, and respects CarPlay's 5-level template stack depth limit.
    private func presentNowPlaying() async {
        guard !stopped, let interface else { return }
        let nowPlaying = CPNowPlayingTemplate.shared
        switch CarPlayTemplateStack.action(templates: interface.templates, nowPlaying: nowPlaying) {
        case .alreadyTop:
            return
        case .popToExisting:
            _ = try? await interface.pop(to: nowPlaying, animated: true)
        case .push:
            await push(nowPlaying, animated: true)
        }
    }

    /// Pushes a template while respecting CarPlay's 5-template stack depth limit.
    private func push(_ template: CPTemplate, animated: Bool) async {
        guard !stopped, let interface else { return }
        if CarPlayTemplateStack.pushAction(depth: interface.templates.count) == .popToRootThenPush {
            _ = try? await interface.popToRootTemplate(animated: false)
        }
        guard !stopped else { return }
        _ = try? await interface.pushTemplate(template, animated: animated)
    }

    private func isDetailAlreadyTop(_ detailId: String) -> Bool {
        guard let active = activeDetailTemplate, activeDetailId == detailId else { return false }
        return interface?.templates.last === active
    }

    private func boundedSections(_ specs: [(header: String?, items: [CPListTemplateItem])]) -> [CPListSection] {
        let nonEmpty = specs.filter { !$0.items.isEmpty }
        let clamped = CarPlayLimits.clampSections(nonEmpty.map(\.items), maxSections: maxSections, maxItems: maxItems)
        var out: [CPListSection] = []
        for (index, items) in clamped.enumerated() where !items.isEmpty {
            let header = nonEmpty[index].header
            out.append(CPListSection(items: items, header: header, sectionIndexTitle: nil))
        }
        return out
    }

    private func songCount(_ count: Int) -> String { count == 1 ? "1 song" : "\(count) songs" }
}
