import CarPlay
import Observation
import OctoKit
import OctoSystem
import UIKit

/// Whether the car's screen is connected now, kept from the moment it connects, so parts made
/// after it (a cold launch for the car) still know.
@MainActor
enum CarScreen {
    static var connected = false
}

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
            CarScreen.connected = true
            ConnectBridge.carConnected(true)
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
        waiting = nil
        library?.stop()
        let library = CarLibrary(player: player, interface: interfaceController)
        self.library = library
        let root = library.start()
        interfaceController.setRootTemplate(root, animated: false, completion: nil)
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        MainActor.assumeIsolated {
            Launch.shared.carPlayDisconnected()
            CarScreen.connected = false
            ConnectBridge.carConnected(false)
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
    private var recent: CPListTemplate
    private var playlists: CPListTemplate
    private var albums: CPListTemplate
    private var artists: CPListTemplate
    private weak var tabBar: CPTabBarTemplate?

    /// The pixels a row's cover is asked at: the list's largest row picture, in the car screen's
    /// own pixels.
    private let rowCoverPx: Int
    /// The pixels a visual shelf tile is asked at: `CPListImageRowItemRowElement.maximumImageSize`
    /// scaled to the car screen's own pixels.
    private let shelfCoverPx: Int
    private let shelfTileSize: CGSize
    private let shelfPlaceholder: UIImage

    private var copyWatch: Watch<String>?
    private var libraryWatch: Watch<LibraryStamp?>?
    private var playbackWatch: Watch<PlaybackStamp?>?
    private var languageWatch: Watch<OctoLocale>?
    /// The Connect offer the lead Quick Play row shows, by its kind and listening session.
    private var connectWatch: Watch<String>?
    private var refreshTask: Task<Void, Never>?
    private var resumeRefreshTask: Task<Void, Never>?
    private var stationsTask: Task<Void, Never>?
    private var cachedStations: [Station] = []
    private var lastStationContext: StationContext?
    private var stopped = false

    private var activeTapTask: Task<Void, Never>?
    private var activeTapFinish: Unchecked<() -> Void>?
    private var activeTapToken: UUID?
    private var askingDownloadTrackIds: Set<String> = []

    private weak var upNextTemplate: CPListTemplate?
    private var trackedLists: [TrackedList] = []
    private var activeDetailId: String?
    private weak var activeDetailTemplate: CPListTemplate?
    private var lastNowPlayingKey: NowPlayingButtonKey?
    private var lastResumeKey: CarPlayResumeKey?

    private final class TrackedList {
        weak var template: CPListTemplate?
        let persistent: Bool
        var rows: [(id: String, row: CPListItem)]

        init(template: CPListTemplate, persistent: Bool, rows: [(id: String, row: CPListItem)]) {
            self.template = template
            self.persistent = persistent
            self.rows = rows
        }
    }

    private struct StationContext: Equatable {
        var online: Bool
        var server: String?
    }

    private struct LibraryStamp: Equatable {
        var library: Int
        var likes: Int
        var playlists: Int
        var plays: Int
        var downloads: Int
        var offlineCount: Int
        var server: String?
        var online: Bool
    }

    private struct PlaybackStamp: Equatable {
        var currentKey: String?
        var trackId: String?
        var index: Int
        var queueCount: Int
        var upNextSlots: [QueueSlot]
        var playedSlots: [QueueSlot]
        var isPlaying: Bool
        var restoring: Bool
        var shuffled: Bool
        var repeatMode: RepeatMode
        var isLiked: Bool
        var downloadPhase: DownloadPhase?
        var outsideAdd: OutsideAdd
        var isAskingDownload: Bool
        var isRadioActive: Bool
        var radioBusy: Bool
    }

    /// Deliberately excludes `shuffled` and `repeatMode`: `MPRemoteCommandCenter` updates the
    /// system Shuffle/Repeat buttons directly so toggling them never rebuilds buttons or drops
    /// rotary-knob focus.
    private struct NowPlayingButtonKey: Equatable {
        var state: CarPlayNowPlayingState
        var isRadioActive: Bool
        var radioBusy: Bool
    }

    init(player: Player, interface: CPInterfaceController) {
        self.player = player
        _ = LanguageState.shared
        self.recent = CPListTemplate(title: OctoStrings.t("carplay.recently_played"), sections: [])
        self.playlists = CPListTemplate(title: OctoStrings.t("carplay.playlists"), sections: [])
        self.albums = CPListTemplate(title: OctoStrings.t("carplay.albums"), sections: [])
        self.artists = CPListTemplate(title: OctoStrings.t("carplay.artists"), sections: [])
        self.interface = interface
        let scale = max(interface.carTraitCollection.displayScale, 1)
        let rowImage = CPListItem.maximumImageSize
        rowCoverPx = Int((max(rowImage.width, rowImage.height) * scale).rounded(.up))
        let shelfImage = CPListImageRowItemRowElement.maximumImageSize
        shelfTileSize = CGSize(width: max(shelfImage.width, 44), height: max(shelfImage.height, 44))
        shelfCoverPx = Int((max(shelfImage.width, shelfImage.height) * scale).rounded(.up))
        shelfPlaceholder = Self.makePlaceholderTile(size: shelfTileSize)
        super.init()
        configureTabTemplates()
    }

    private func configureTabTemplates() {
        recent.tabImage = UIImage(systemName: "clock")
        playlists.tabImage = UIImage(systemName: "music.note.list")
        albums.tabImage = UIImage(systemName: "square.stack")
        artists.tabImage = UIImage(systemName: "music.mic")
        playlists.emptyViewTitleVariants = [OctoStrings.t("library.empty_playlists")]
        albums.emptyViewTitleVariants = [OctoStrings.t("library.empty_albums")]
        artists.emptyViewTitleVariants = [OctoStrings.t("library.empty_artists")]
    }

    private func localeChanged() {
        guard !stopped else { return }
        recent = CPListTemplate(title: OctoStrings.t("carplay.recently_played"), sections: [])
        playlists = CPListTemplate(title: OctoStrings.t("carplay.playlists"), sections: [])
        albums = CPListTemplate(title: OctoStrings.t("carplay.albums"), sections: [])
        artists = CPListTemplate(title: OctoStrings.t("carplay.artists"), sections: [])
        configureTabTemplates()
        let tabs = CarPlayLimits.clamp([recent, playlists, albums, artists], limit: min(CPTabBarTemplate.maximumTabCount, CarPlayLimits.maxTabCount))
        if let tabBar {
            tabBar.updateTemplates(tabs)
        } else {
            let rebuilt = CPTabBarTemplate(templates: tabs)
            self.tabBar = rebuilt
            interface?.setRootTemplate(rebuilt, animated: false, completion: nil)
        }
        reload()
        updateNowPlaying()
    }

    func start() -> CPTabBarTemplate {
        stopped = false
        CPNowPlayingTemplate.shared.add(self)
        player.onLibraryChanged = { [weak self] in self?.scheduleReload() }
        player.onHeartChange = { [weak self] _ in self?.updateNowPlaying() }
        player.onExternalPlayStarted = { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, !self.stopped else { return }
                await self.presentNowPlaying()
            }
        }
        lastResumeKey = currentResumeKey()
        updateNowPlaying()
        reload()
        refreshStationsIfNeeded(force: true)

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

        // Observe library, likes, playlists, plays, offline downloads, and connectivity with a
        // 250 ms debounce so tabs stay fresh while driving without churning on bulk sync updates.
        libraryWatch?.stop()
        libraryWatch = Watch({ [weak self] in self?.currentLibraryStamp() }) { [weak self] _ in
            self?.scheduleReload()
        }

        // Observe live playback, queue, shuffle, repeat, likes, downloads, and radio state so
        // Now Playing, Up Next, and playing indicators stay accurate immediately.
        playbackWatch?.stop()
        playbackWatch = Watch({ [weak self] in self?.currentPlaybackStamp() }) { [weak self] _ in
            self?.playbackChanged()
        }

        languageWatch?.stop()
        languageWatch = Watch({ LanguageState.shared.locale }) { [weak self] _ in
            self?.localeChanged()
        }

        connectWatch?.stop()
        connectWatch = Watch({ ConnectBridge.shared?.state.offers.offer.key ?? "" }) { [weak self] _ in
            guard let self, !self.stopped else { return }
            Task { @MainActor [weak self] in
                guard let self, !self.stopped else { return }
                await self.fillRecent()
            }
        }

        let tabs = CarPlayLimits.clamp([recent, playlists, albums, artists], limit: min(CPTabBarTemplate.maximumTabCount, CarPlayLimits.maxTabCount))
        let bar = CPTabBarTemplate(templates: tabs)
        tabBar = bar
        return bar
    }

    func stop() {
        stopped = true
        cancelActiveTap()
        CPNowPlayingTemplate.shared.remove(self)
        refreshTask?.cancel()
        refreshTask = nil
        resumeRefreshTask?.cancel()
        resumeRefreshTask = nil
        stationsTask?.cancel()
        stationsTask = nil
        copyWatch?.stop()
        copyWatch = nil
        libraryWatch?.stop()
        libraryWatch = nil
        playbackWatch?.stop()
        playbackWatch = nil
        languageWatch?.stop()
        languageWatch = nil
        connectWatch?.stop()
        connectWatch = nil
        tabBar = nil
        player.onLibraryChanged = nil
        player.onHeartChange = nil
        player.onExternalPlayStarted = nil
        askingDownloadTrackIds.removeAll()
        lastStationContext = nil
        upNextTemplate = nil
        trackedLists.removeAll()
        activeDetailId = nil
        activeDetailTemplate = nil
        lastNowPlayingKey = nil
        lastResumeKey = nil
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
            server: library.serverInUse,
            online: data.connectivity.online)
    }

    private func currentPlaybackStamp() -> PlaybackStamp {
        let item = player.currentItem
        let trackId = item?.trackId
        let isLiked = trackId.map { data?.likes.liked.contains($0) ?? false } ?? false
        let phase: DownloadPhase?
        if let item, item.isFind, let downloads = data?.downloads {
            let serverId = isFind(item.trackId) ? String(item.trackId.dropFirst(findPrefix.count)) : item.trackId
            phase = downloads.phases[serverId]
        } else {
            phase = nil
        }
        return PlaybackStamp(
            currentKey: item?.id,
            trackId: trackId,
            index: player.index,
            queueCount: player.items.count,
            upNextSlots: player.upNextSlots,
            playedSlots: player.playedSlots,
            isPlaying: player.isPlaying,
            restoring: player.restoring,
            shuffled: player.shuffled,
            repeatMode: player.repeatMode,
            isLiked: isLiked,
            downloadPhase: phase,
            outsideAdd: data?.downloads.outsideAdd() ?? .none,
            isAskingDownload: trackId.map { askingDownloadTrackIds.contains($0) } ?? false,
            isRadioActive: player.activeRadio?.kind == .explicitRadio,
            radioBusy: player.radioBusy)
    }

    private func scheduleReload() {
        guard !stopped else { return }
        refreshTask?.cancel()
        refreshTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(250))
            guard let self, !Task.isCancelled, !self.stopped else { return }
            await self.reloadAll()
            self.refreshStationsIfNeeded(force: false)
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

    private func refreshStationsIfNeeded(force: Bool) {
        guard !stopped, let data else { return }
        let context = StationContext(online: data.connectivity.online, server: data.library.serverInUse)
        guard force || context != lastStationContext else { return }
        lastStationContext = context
        stationsTask?.cancel()
        guard context.online, data.discovery.offersStations else {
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

    private func currentResumeKey() -> CarPlayResumeKey {
        let item = player.currentItem
        let offlinePlayable = item.map { isQueueItemLocallyPlayable($0, localTrackIds: nil) } ?? false
        return CarPlayResumeKey(
            hasQueue: !player.items.isEmpty,
            isPlaying: player.isPlaying,
            restoring: player.restoring,
            trackId: item?.trackId,
            index: player.index,
            count: player.items.count,
            isPlayableOffline: offlinePlayable
        )
    }

    private func isQueueItemLocallyPlayable(_ item: QueueItem, localTrackIds: Set<String>?) -> Bool {
        if item.isRadioStation { return false }
        if isOpenedFile(item.trackId) { return true }
        if data?.offline.done.contains(item.trackId) == true { return true }
        if item.uri.hasPrefix("file://") { return true }
        if let localTrackIds, localTrackIds.contains(item.trackId) { return true }
        return false
    }

    private func playbackChanged() {
        guard !stopped else { return }
        updateNowPlaying()
        if let upNext = upNextTemplate, interface?.templates.contains(where: { $0 === upNext }) == true {
            fillUpNext(upNext)
        }
        refreshPlayingIndicators()
        let resumeKey = currentResumeKey()
        if resumeKey != lastResumeKey {
            lastResumeKey = resumeKey
            resumeRefreshTask?.cancel()
            resumeRefreshTask = Task { @MainActor [weak self] in
                guard let self, !Task.isCancelled, !self.stopped else { return }
                await self.fillRecent()
            }
        }
    }

    private func registerTrackedRows(_ rows: [(id: String, row: CPListItem)], for template: CPListTemplate, persistent: Bool = false) {
        trackedLists.removeAll { $0.template == nil || $0.template === template }
        guard !rows.isEmpty else { return }
        trackedLists.append(TrackedList(template: template, persistent: persistent, rows: rows))
    }

    private func refreshPlayingIndicators() {
        let stack = interface?.templates ?? []
        trackedLists.removeAll { entry in
            guard let template = entry.template else { return true }
            return !entry.persistent && !stack.contains(where: { $0 === template })
        }
        let currentId = player.currentItem?.trackId
        for entry in trackedLists {
            for item in entry.rows {
                let playing = currentId != nil && item.id == currentId
                if item.row.isPlaying != playing {
                    item.row.isPlaying = playing
                }
            }
        }
    }

    /// The Connect strip's offer as the car's lead row: the song, with "Continue from {device}"
    /// under it. A tap takes the music here and opens Now Playing once it plays; a refusal says why.
    /// The row waits on the take at most 10 s; a start still loading then goes on, and the strip
    /// carries any later failure.
    private func connectRow() -> CPListItem? {
        guard let offers = ConnectBridge.shared?.state.offers,
              let model = CarPlayConnectRow.of(offers.offer, words: OctoStrings.shared.current) else { return nil }
        let symbol = model.isRadio ? "antenna.radiowaves.left.and.right" : "play.circle.fill"
        let row = item(model.title, model.detail.isEmpty ? nil : model.detail, nil, symbol: symbol) { [weak self] in
            await offers.tap(waitingAtMost: OfferRules.systemWaitCapMs)
            guard let self, !Task.isCancelled, !self.stopped else { return }
            if let notice = offers.notice {
                self.showAlert(ConnectStripWords.notice(notice, OctoStrings.shared.current, here: ConnectBridge.shared?.state.deviceName() ?? ""))
                offers.clearNotice()
            } else if self.player.isPlaying || self.player.wantsToPlay {
                await self.presentNowPlaying()
            }
        }
        if let coverId = model.coverArtId {
            let session = player.session
            let px = rowCoverPx
            let isOnline = model.isOnline
            let sourceId = session.inUse?.sourceId
            if let quick = Covers.shared.cached(coverId, size: px, online: isOnline, signedInSource: sourceId) {
                row.setImage(quick.image)
                if quick.sharp { return row }
            }
            Task { @MainActor [weak self] in
                guard let image = await Covers.shared.image(coverId, size: px, client: session.client, online: isOnline,
                                                            signedInSource: sourceId),
                      let self, !self.stopped else { return }
                row.setImage(image)
            }
        }
        return row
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

    /// Locally playable tracks when offline: downloaded copies plus songs stored on the phone.
    private func localPlayableTracks(_ data: DataServices) async -> [LibraryTrack] {
        let done = data.offline.done
        let all = await data.library.tracks()
        return all.filter { $0.onPhone || done.contains($0.id) }
    }

    private func offlineRecentlyAddedIds(_ tracks: [LibraryTrack]) -> [String] {
        guard !tracks.isEmpty else { return [] }
        var byAlbum: [String: [LibraryTrack]] = [:]
        for track in tracks {
            let key = track.albumId.isEmpty ? track.id : track.albumId
            byAlbum[key, default: []].append(track)
        }
        let sortedAlbums = byAlbum.values.sorted { lhs, rhs in
            let maxL = lhs.map(\.addedAt).max() ?? 0
            let maxR = rhs.map(\.addedAt).max() ?? 0
            return maxL > maxR
        }
        var ids: [String] = []
        for albumTracks in sortedAlbums.prefix(QuickPick.recentAlbums) {
            let ordered = albumTracks.sorted {
                if $0.albumOrder != $1.albumOrder { return $0.albumOrder < $1.albumOrder }
                return ($0.trackNo ?? 0) < ($1.trackNo ?? 0)
            }
            ids += ordered.map(\.id)
        }
        return ids
    }

    private func offlineAlbumMixIds(_ tracks: [LibraryTrack]) -> [String] {
        guard !tracks.isEmpty else { return [] }
        var byAlbum: [String: [LibraryTrack]] = [:]
        for track in tracks {
            let key = track.albumId.isEmpty ? track.id : track.albumId
            byAlbum[key, default: []].append(track)
        }
        let chosen = Array(byAlbum.values.shuffled().prefix(QuickPick.mixAlbums))
        return chosen.flatMap { $0.map(\.id) }
    }

    // MARK: Tabs

    private func fillRecent() async {
        guard !stopped, let data else { return }
        let library = data.library
        let online = data.connectivity.online
        let playedRaw = await library.recentlyPlayedAlbums(limit: 20)
        let addedRaw = await library.recentAlbums(limit: 20)
        let historyRaw = await library.history(limit: 20)
        let mostPlayedRaw = await library.mostPlayedTracks(limit: 20)
        let downloadedCount = data.offline.done.count
        let localTracks = online ? [] : await localPlayableTracks(data)
        let localTrackIds = Set(localTracks.map(\.id))
        let playableAlbumIds = Set(localTracks.map(\.albumId).filter { !$0.isEmpty })
        let played = online ? playedRaw : playedRaw.filter { playableAlbumIds.contains($0.id) }
        let added = online ? addedRaw : addedRaw.filter { playableAlbumIds.contains($0.id) }
        var seenRecentIds = Set<String>()
        let recentSongs = historyRaw.map(\.track).filter { track in
            guard seenRecentIds.insert(track.id).inserted else { return false }
            return online || localTrackIds.contains(track.id)
        }
        let mostPlayedSongs = online ? mostPlayedRaw : mostPlayedRaw.filter { localTrackIds.contains($0.id) }
        let likedCount = online ? await library.likedCount() : 0
        let offlineLiked = online ? [] : localTracks.filter { data.likes.liked.contains($0.id) }
        let hasPlayable = online ? (await library.trackCount() > 0) : !localTracks.isEmpty
        guard !stopped else { return }

        var quickItems: [CPListTemplateItem] = []
        if let lead = connectRow() { quickItems.append(lead) }
        if let currentItem = player.currentItem {
            let stationName = currentItem.isRadioStation ? (player.live?.station ?? currentItem.title) : nil
            let resumeModel = CarPlayResumeRow.evaluate(
                titleLabel: OctoStrings.t("carplay.resume_queue"),
                trackId: currentItem.trackId,
                trackTitle: currentItem.title,
                artist: currentItem.artist,
                stationName: stationName,
                artwork: currentItem.artwork,
                index: player.index,
                count: player.items.count,
                isPlaying: player.isPlaying,
                restoring: player.restoring,
                online: online,
                isPlayableOffline: isQueueItemLocallyPlayable(currentItem, localTrackIds: localTrackIds)
            )
            if let resumeModel {
                quickItems.append(item(resumeModel.title, resumeModel.detail, resumeModel.artwork, symbol: "play.circle.fill") { [weak self] in
                    guard let self else { return }
                    if self.player.engine.state == .ended {
                        self.player.engine.seek(to: self.player.engine.queue.current)
                    }
                    self.player.resume()
                    await self.presentNowPlaying()
                })
            }
        }
        if online && likedCount > 0 {
            let likedTitle = OctoStrings.t("library.liked_songs")
            let likedDetail = OctoStrings.t("carplay.liked_shuffle_detail", ["songs": songCount(likedCount)])
            quickItems.append(item(likedTitle, likedDetail, nil, symbol: "heart.fill") { [weak self] in
                guard let self, let lib = self.data?.library else { return }
                let ids = await lib.likedTracks().map(\.id)
                await self.play(ids, from: 0, name: likedTitle, shuffled: true)
            })
        } else if !online && !offlineLiked.isEmpty {
            let likedTitle = OctoStrings.t("library.liked_songs")
            let likedDetail = OctoStrings.t("carplay.liked_offline_detail", ["songs": songCount(offlineLiked.count)])
            let offlineLikedIds = offlineLiked.map(\.id)
            quickItems.append(item(likedTitle, likedDetail, nil, symbol: "heart.fill") { [weak self] in
                await self?.play(offlineLikedIds, from: 0, name: likedTitle, shuffled: true)
            })
        }
        if hasPlayable {
            let albumMixTitle = OctoStrings.t("carplay.album_mix")
            if online {
                quickItems.append(item(OctoStrings.t("carplay.shuffle_all"), nil, nil, symbol: "shuffle") { [weak self] in
                    guard let self else { return }
                    let loaded = await self.player.shuffleLibraryNow()
                    guard !Task.isCancelled, !self.stopped else { return }
                    if loaded > 0 {
                        await self.presentNowPlaying()
                    } else {
                        self.showAlert(OctoStrings.t("carplay.no_songs_to_play"))
                    }
                })
                quickItems.append(item(OctoStrings.t("carplay.recently_added"), OctoStrings.t("carplay.play_newest"), nil, symbol: "clock.arrow.circlepath") { [weak self] in
                    guard let self, let lib = self.data?.library else { return }
                    let (ids, shuffled) = await QuickPicks(library: lib).songs(.recentlyAdded)
                    await self.play(ids, from: 0, name: OctoStrings.t("carplay.recently_added"), shuffled: shuffled)
                })
                quickItems.append(item(albumMixTitle, nil, nil, symbol: "square.stack.fill") { [weak self] in
                    guard let self, let lib = self.data?.library else { return }
                    let (ids, shuffled) = await QuickPicks(library: lib).songs(.albumMix)
                    await self.play(ids, from: 0, name: albumMixTitle, shuffled: shuffled)
                })
            } else {
                let offlineIds = localTracks.map(\.id)
                let offlineSongsTitle = OctoStrings.t("carplay.offline_songs")
                quickItems.append(item(OctoStrings.t("carplay.shuffle_all"), offlineSongsTitle, nil, symbol: "shuffle") { [weak self] in
                    await self?.play(offlineIds, from: 0, name: offlineSongsTitle, shuffled: true)
                })
                quickItems.append(item(OctoStrings.t("carplay.recently_added"), OctoStrings.t("carplay.offline_newest"), nil, symbol: "clock.arrow.circlepath") { [weak self] in
                    guard let self else { return }
                    let ids = self.offlineRecentlyAddedIds(localTracks)
                    await self.play(ids, from: 0, name: OctoStrings.t("carplay.recently_added"), shuffled: false)
                })
                quickItems.append(item(albumMixTitle, OctoStrings.t("carplay.offline_mix"), nil, symbol: "square.stack.fill") { [weak self] in
                    guard let self else { return }
                    let ids = self.offlineAlbumMixIds(localTracks)
                    await self.play(ids, from: 0, name: albumMixTitle, shuffled: true)
                })
            }
        }
        if downloadedCount > 0 || !online || hasPlayable {
            quickItems.append(item(OctoStrings.t("carplay.downloads"), downloadedCount > 0 ? songCount(downloadedCount) : OctoStrings.t("carplay.offline_music"), nil, symbol: "arrow.down.circle.fill") { [weak self] in
                await self?.openDownloaded()
            })
        }

        let coming = copyStatus()
        let shelfCount = (played.isEmpty ? 0 : 1) + (added.isEmpty ? 0 : 1)
        let budget = CarPlayRecentBudget.plan(
            hasCopyStatus: coming != nil,
            quickPlayCount: quickItems.count,
            shelfCount: shelfCount,
            stationCount: cachedStations.count,
            recentSongCount: recentSongs.count,
            mostPlayedCount: mostPlayedSongs.count,
            maxItems: maxItems,
            maxSections: maxSections
        )

        var specs: [(header: String?, items: [CPListTemplateItem])] = []
        if budget.showCopyStatus, let coming {
            specs.append((nil, [coming]))
        }

        let clampedQuick = CarPlayLimits.clamp(quickItems, limit: budget.quickPlayLimit)
        if !clampedQuick.isEmpty {
            specs.append((OctoStrings.t("carplay.quick_play"), clampedQuick))
        }

        // Visual artwork shelves for Recently played and Recently added albums (offline-filtered).
        if budget.shelfLimit > 0 {
            var shelfRows: [CPListTemplateItem] = []
            if !played.isEmpty, shelfRows.count < budget.shelfLimit {
                shelfRows.append(albumShelfRow(title: OctoStrings.t("carplay.recently_played"), albums: played))
            }
            if !added.isEmpty, shelfRows.count < budget.shelfLimit {
                shelfRows.append(albumShelfRow(title: OctoStrings.t("carplay.recently_added"), albums: added))
            }
            if !shelfRows.isEmpty {
                specs.append((OctoStrings.t("carplay.albums"), shelfRows))
            }
        }

        // Live radio and server stations: collapse to a single navigation row when driving so
        // Recently played songs are never starved.
        let radioTitle = OctoStrings.t("carplay.live_radio")
        if budget.collapseStationsIntoSingleRow, !cachedStations.isEmpty {
            let stationCountText = OctoStrings.p("count.stations", count: cachedStations.count)
            let navRow = item(radioTitle, stationCountText, cachedStations.first?.artwork, symbol: "antenna.radiowaves.left.and.right") { [weak self] in
                await self?.openStations()
            }
            specs.append((radioTitle, [navRow]))
        } else if budget.inlineStationLimit > 0, !cachedStations.isEmpty {
            let visibleStations = CarPlayLimits.clamp(cachedStations, limit: budget.inlineStationLimit)
            let stationRows: [CPListTemplateItem] = visibleStations.map(stationRow)
            if !stationRows.isEmpty {
                specs.append((radioTitle, stationRows))
            }
        }

        // Recently played songs ahead of Most played when history exists (offline-aware, tracked live).
        var trackedSongs: [(id: String, row: CPListItem)] = []
        if budget.recentSongLimit > 0, !recentSongs.isEmpty {
            let recentHeader = OctoStrings.t("carplay.recently_played_songs")
            let visibleRecent = CarPlayLimits.clamp(recentSongs, limit: budget.recentSongLimit)
            let ids = recentSongs.map(\.id)
            let songRows: [CPListTemplateItem] = visibleRecent.enumerated().map { index, track in
                let row = trackItem(track) { [weak self] in
                    await self?.play(ids, from: index, name: recentHeader)
                }
                trackedSongs.append((track.id, row))
                return row
            }
            if !songRows.isEmpty {
                specs.append((recentHeader, songRows))
            }
        } else if budget.mostPlayedLimit > 0, !mostPlayedSongs.isEmpty {
            let mostHeader = OctoStrings.t("carplay.most_played")
            let visibleSongs = CarPlayLimits.clamp(mostPlayedSongs, limit: budget.mostPlayedLimit)
            let ids = mostPlayedSongs.map(\.id)
            let songRows: [CPListTemplateItem] = visibleSongs.enumerated().map { index, track in
                let row = trackItem(track) { [weak self] in
                    await self?.play(ids, from: index, name: mostHeader)
                }
                trackedSongs.append((track.id, row))
                return row
            }
            if !songRows.isEmpty {
                specs.append((mostHeader, songRows))
            }
        }

        lastResumeKey = currentResumeKey()
        registerTrackedRows(trackedSongs, for: recent, persistent: true)
        recent.updateSections(boundedSections(specs))
    }

    private func stationRow(_ station: Station) -> CPListItem {
        let symbol = station.streamUrl != nil ? "antenna.radiowaves.left.and.right" : "dot.radiowaves.left.and.right"
        let detail = station.songCount.map(songCount) ?? (station.streamUrl != nil ? OctoStrings.t("carplay.live_radio") : OctoStrings.t("carplay.radio"))
        return item(station.name, detail, station.artwork, symbol: symbol) { [weak self] in
            await self?.playStation(station)
        }
    }

    private func openStations() async {
        guard !stopped else { return }
        let detailId = "live-radio"
        if isDetailAlreadyTop(detailId) { return }
        let rows: [CPListTemplateItem] = CarPlayLimits.clamp(cachedStations, limit: maxItems).map(stationRow)
        let page = CPListTemplate(title: OctoStrings.t("carplay.live_radio"), sections: boundedSections([(nil, rows)]))
        if rows.isEmpty {
            page.emptyViewTitleVariants = [OctoStrings.t("carplay.empty_radio")]
        }
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    /// "Liked songs" when there are likes (offline-aware when disconnected), then each playlist
    /// (offline-filtered via one batched membership query when disconnected).
    private func fillPlaylists() async {
        guard !stopped, let data else { return }
        let library = data.library
        let online = data.connectivity.online
        var rows: [CPListTemplateItem] = []
        let likedTitle = OctoStrings.t("library.liked_songs")
        let localTracks = online ? [] : await localPlayableTracks(data)
        let localTrackIds = Set(localTracks.map(\.id))
        if online {
            let liked = await library.likedCount()
            if liked > 0 {
                rows.append(item(likedTitle, songCount(liked), nil, symbol: "heart.fill") { [weak self] in
                    await self?.openList(likedTitle, detailId: "liked") { await $0.likedTracks() }
                })
            }
        } else {
            let offlineLiked = localTracks.filter { data.likes.liked.contains($0.id) }
            if !offlineLiked.isEmpty {
                rows.append(item(likedTitle, songCount(offlineLiked.count), nil, symbol: "heart.fill") { [weak self] in
                    await self?.pushTrackList(title: likedTitle, detailId: "liked", tracks: offlineLiked)
                })
            }
        }
        let lists = await library.playlists()
        guard !stopped else { return }
        let listBudget = max(0, maxItems - rows.count)
        if online {
            for list in CarPlayLimits.clamp(lists, limit: listBudget) {
                rows.append(item(list.name, songCount(list.songCount), list.covers.first, symbol: "music.note.list") { [weak self] in
                    await self?.openList(list.name, detailId: "playlist:\(list.id)") { await $0.playlistTracks(list.id).map(\.track) }
                })
            }
        } else if !lists.isEmpty && !localTrackIds.isEmpty {
            let members = (try? await library.store.playlistMembers(lists.map(\.id))) ?? []
            guard !stopped else { return }
            let playableLists = CarPlayOfflinePlaylists.filter(
                playlists: lists,
                members: members,
                localTrackIds: localTrackIds
            )
            for entry in CarPlayLimits.clamp(playableLists, limit: listBudget) {
                let list = entry.playlist
                rows.append(item(list.name, songCount(entry.playableCount), list.covers.first, symbol: "music.note.list") { [weak self] in
                    await self?.openList(list.name, detailId: "playlist:\(list.id)") { await $0.playlistTracks(list.id).map(\.track) }
                })
            }
        }
        playlists.updateSections(boundedSections([(nil, rows)]))
    }

    private func fillAlbums() async {
        guard !stopped, let data else { return }
        let allRaw = await data.library.albums()
        let online = data.connectivity.online
        let all: [LibraryAlbum]
        if online {
            all = allRaw
        } else {
            let localTracks = await localPlayableTracks(data)
            let playableIds = Set(localTracks.map(\.albumId).filter { !$0.isEmpty })
            all = allRaw.filter { playableIds.contains($0.id) }
        }
        guard !stopped else { return }
        if all.isEmpty, online, let coming = copyStatus() {
            albums.updateSections([CPListSection(items: [coming])])
            return
        }
        let layout = CarPlayAlphabetBuckets.partition(
            all,
            sortKey: { $0.sortKey.isEmpty ? OctoKit.sortKey($0.title) : $0.sortKey },
            normalized: true,
            maxItems: maxItems,
            maxSubLevels: 1
        )
        let rows: [CPListTemplateItem]
        switch layout {
        case .flat(let list):
            rows = list.map(albumItem)
        case .buckets(let buckets):
            rows = buckets.map { bucket in
                let detail = bucketCountLabel(
                    total: bucket.count,
                    hasSubBuckets: !bucket.subBuckets.isEmpty,
                    formatFull: albumCount
                )
                return item(bucket.title, detail, bucket.items.first?.artwork, symbol: "square.stack") { [weak self] in
                    await self?.openAlbumBucket(bucket)
                }
            }
        }
        albums.updateSections(boundedSections([(nil, rows)]))
    }

    private func fillArtists() async {
        guard !stopped, let data else { return }
        let allRaw = await data.library.artists()
        let online = data.connectivity.online
        let all: [LibraryArtist]
        if online {
            all = allRaw
        } else {
            let localTracks = await localPlayableTracks(data)
            let playableIds = Set(localTracks.map(\.artistId).filter { !$0.isEmpty })
            all = allRaw.filter { playableIds.contains($0.id) }
        }
        guard !stopped else { return }
        if all.isEmpty, online, let coming = copyStatus() {
            artists.updateSections([CPListSection(items: [coming])])
            return
        }
        // Under strict driving item caps (<= 16), allow Level-2 sub-buckets so 1,000+ artist
        // libraries remain fully reachable; push() enforces CarPlay's depth-5 guard automatically.
        let artistSubLevels = maxItems <= 16 ? 1 : 0
        let layout = CarPlayAlphabetBuckets.partition(
            all,
            sortKey: { $0.sortKey.isEmpty ? OctoKit.sortKey($0.name) : $0.sortKey },
            normalized: true,
            maxItems: maxItems,
            maxSubLevels: artistSubLevels
        )
        let rows: [CPListTemplateItem]
        switch layout {
        case .flat(let list):
            rows = list.map(artistItem)
        case .buckets(let buckets):
            rows = buckets.map { bucket in
                let detail = bucketCountLabel(
                    total: bucket.count,
                    hasSubBuckets: !bucket.subBuckets.isEmpty,
                    formatFull: artistCount
                )
                return item(bucket.title, detail, bucket.items.first?.artwork, symbol: "music.mic") { [weak self] in
                    await self?.openArtistBucket(bucket)
                }
            }
        }
        artists.updateSections(boundedSections([(nil, rows)]))
    }

    private func openAlbumBucket(_ bucket: CarPlayBucket<LibraryAlbum>) async {
        guard !stopped else { return }
        let detailId = "albums-bucket:\(bucket.id)"
        if isDetailAlreadyTop(detailId) { return }
        let rows: [CPListTemplateItem]
        if !bucket.subBuckets.isEmpty {
            rows = CarPlayLimits.clamp(bucket.subBuckets, limit: maxItems).map { sub in
                let detail = bucketCountLabel(
                    total: sub.count,
                    hasSubBuckets: !sub.subBuckets.isEmpty,
                    formatFull: albumCount
                )
                return item(sub.title, detail, sub.items.first?.artwork, symbol: "square.stack") { [weak self] in
                    await self?.openAlbumSubBucket(sub)
                }
            }
        } else {
            rows = CarPlayLimits.clamp(bucket.items, limit: maxItems).map(albumItem)
        }
        let page = CPListTemplate(title: bucket.title, sections: boundedSections([(nil, rows)]))
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    private func openAlbumSubBucket(_ bucket: CarPlayBucket<LibraryAlbum>) async {
        guard !stopped else { return }
        let detailId = "albums-subbucket:\(bucket.id)"
        if isDetailAlreadyTop(detailId) { return }
        let rows: [CPListTemplateItem] = CarPlayLimits.clamp(bucket.items, limit: maxItems).map(albumItem)
        let page = CPListTemplate(title: bucket.title, sections: boundedSections([(nil, rows)]))
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    private func openArtistBucket(_ bucket: CarPlayBucket<LibraryArtist>) async {
        guard !stopped else { return }
        let detailId = "artists-bucket:\(bucket.id)"
        if isDetailAlreadyTop(detailId) { return }
        let rows: [CPListTemplateItem]
        if !bucket.subBuckets.isEmpty {
            rows = CarPlayLimits.clamp(bucket.subBuckets, limit: maxItems).map { sub in
                let detail = bucketCountLabel(
                    total: sub.count,
                    hasSubBuckets: !sub.subBuckets.isEmpty,
                    formatFull: artistCount
                )
                return item(sub.title, detail, sub.items.first?.artwork, symbol: "music.mic") { [weak self] in
                    await self?.openArtistSubBucket(sub)
                }
            }
        } else {
            rows = CarPlayLimits.clamp(bucket.items, limit: maxItems).map(artistItem)
        }
        let page = CPListTemplate(title: bucket.title, sections: boundedSections([(nil, rows)]))
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    private func openArtistSubBucket(_ bucket: CarPlayBucket<LibraryArtist>) async {
        guard !stopped else { return }
        let detailId = "artists-subbucket:\(bucket.id)"
        if isDetailAlreadyTop(detailId) { return }
        let rows: [CPListTemplateItem] = CarPlayLimits.clamp(bucket.items, limit: maxItems).map(artistItem)
        let page = CPListTemplate(title: bucket.title, sections: boundedSections([(nil, rows)]))
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    private func bucketCountLabel(total: Int, hasSubBuckets: Bool, formatFull: (Int) -> String) -> String {
        if !hasSubBuckets && total > maxItems {
            return OctoStrings.t("carplay.clamped_count", ["shown": String(maxItems), "total": formatFull(total)])
        }
        return formatFull(total)
    }

    private func artistItem(_ artist: LibraryArtist) -> CPListItem {
        item(artist.name, songCount(artist.songCount), artist.artwork, symbol: "music.mic") { [weak self] in
            await self?.openArtist(artist)
        }
    }

    // MARK: Detail Pages

    /// An album, a playlist, or Liked songs: Play + Shuffle, followed by its tracks.
    private func openList(_ title: String, detailId: String,
                          _ songs: @escaping @MainActor (Library) async -> [LibraryTrack]) async {
        guard !stopped, let data else { return }
        if isDetailAlreadyTop(detailId) { return }
        let raw = await songs(data.library)
        let tracks = data.connectivity.online ? raw : raw.filter { $0.onPhone || data.offline.done.contains($0.id) }
        guard !Task.isCancelled, !stopped else { return }
        await pushTrackList(title: title, detailId: detailId, tracks: tracks)
    }

    private func pushTrackList(title: String, detailId: String, tracks: [LibraryTrack]) async {
        let ids = tracks.map(\.id)
        var actionRows: [CPListTemplateItem] = []
        if !ids.isEmpty {
            actionRows.append(item(OctoStrings.t("action.play"), songCount(tracks.count), nil, symbol: "play.fill") { [weak self] in
                await self?.play(ids, from: 0, name: title, shuffled: false)
            })
            if ids.count > 1 {
                actionRows.append(item(OctoStrings.t("action.shuffle"), songCount(tracks.count), nil, symbol: "shuffle") { [weak self] in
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
            (tracks.isEmpty ? nil : OctoStrings.t("carplay.songs"), songRows),
        ])
        let page = CPListTemplate(title: title, sections: sections)
        if tracks.isEmpty {
            page.emptyViewTitleVariants = [OctoStrings.t("library.empty_songs")]
        }
        registerTrackedRows(tracked, for: page)
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    /// An artist page: Play all + Shuffle, followed by the artist's albums (pre-clamped).
    private func openArtist(_ artist: LibraryArtist) async {
        guard !stopped, let data else { return }
        let library = data.library
        let online = data.connectivity.online
        let detailId = "artist:\(artist.id)"
        if isDetailAlreadyTop(detailId) { return }
        let albumsRaw = await library.artistAlbums(artist.id)
        let tracksRaw = await library.artistTracks(artist.id)
        guard !Task.isCancelled, !stopped else { return }

        let tracks = online ? tracksRaw : tracksRaw.filter { $0.onPhone || data.offline.done.contains($0.id) }
        let playableAlbumIds = Set(tracks.map(\.albumId).filter { !$0.isEmpty })
        let albumsOf = online ? albumsRaw : albumsRaw.filter { playableAlbumIds.contains($0.id) }

        var allIds: [String] = []
        if !tracks.isEmpty {
            allIds = tracks.map(\.id)
        } else {
            for album in albumsOf {
                let albumSongs = await library.albumTracks(album.id)
                let usable = online ? albumSongs : albumSongs.filter { $0.onPhone || data.offline.done.contains($0.id) }
                allIds += usable.map(\.id)
            }
        }
        guard !Task.isCancelled, !stopped else { return }

        var actionRows: [CPListTemplateItem] = []
        if !allIds.isEmpty {
            let count = songCount(allIds.count)
            actionRows.append(item(OctoStrings.t("action.play_all"), count, nil, symbol: "play.fill") { [weak self] in
                await self?.play(allIds, from: 0, name: artist.name, shuffled: false)
            })
            if allIds.count > 1 {
                actionRows.append(item(OctoStrings.t("action.shuffle"), count, nil, symbol: "shuffle") { [weak self] in
                    await self?.play(allIds, from: 0, name: artist.name, shuffled: true)
                })
            }
        }

        let albumBudget = max(0, maxItems - actionRows.count)
        let albumRows: [CPListTemplateItem] = CarPlayLimits.clamp(albumsOf, limit: albumBudget).map(albumItem)
        let sections = boundedSections([
            (nil, actionRows),
            (albumRows.isEmpty ? nil : OctoStrings.t("carplay.albums"), albumRows),
        ])
        let page = CPListTemplate(title: artist.name, sections: sections)
        if actionRows.isEmpty && albumRows.isEmpty {
            page.emptyViewTitleVariants = [OctoStrings.t("carplay.empty_albums")]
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
            page.emptyViewTitleVariants = [OctoStrings.t("carplay.empty_albums")]
        }
        activeDetailId = detailId
        activeDetailTemplate = page
        await push(page, animated: true)
    }

    /// Downloaded music from `data.offline.done`, working 100% offline. Pre-clamps albums and
    /// songs against remaining `maxItems` budget before creating rows or fetching covers.
    private func openDownloaded() async {
        guard !stopped, let data else { return }
        let detailId = "downloaded"
        if isDetailAlreadyTop(detailId) { return }
        let doneIds = Array(data.offline.done)
        let fetched = doneIds.isEmpty ? [] : await data.library.tracks(ids: doneIds)
        guard !Task.isCancelled, !stopped else { return }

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
        let downloaded = OctoStrings.t("carplay.downloaded")
        var actionRows: [CPListTemplateItem] = []
        if !ids.isEmpty {
            actionRows.append(item(OctoStrings.t("action.play_all"), songCount(tracks.count), nil, symbol: "play.fill") { [weak self] in
                await self?.play(ids, from: 0, name: downloaded, shuffled: false)
            })
            if ids.count > 1 {
                actionRows.append(item(OctoStrings.t("action.shuffle"), songCount(tracks.count), nil, symbol: "shuffle") { [weak self] in
                    await self?.play(ids, from: 0, name: downloaded, shuffled: true)
                })
            }
        }

        var remaining = max(0, maxItems - actionRows.count)

        // Group downloaded tracks by album and pre-clamp before constructing rows.
        var grouped: [String: [LibraryTrack]] = [:]
        var albumOrderKeys: [String] = []
        for track in tracks where !track.albumId.isEmpty {
            if grouped[track.albumId] == nil { albumOrderKeys.append(track.albumId) }
            grouped[track.albumId, default: []].append(track)
        }
        let visibleAlbumKeys = CarPlayLimits.clamp(albumOrderKeys, limit: remaining)
        var albumRows: [CPListTemplateItem] = []
        for albumId in visibleAlbumKeys {
            guard let albumTracks = grouped[albumId], let first = albumTracks.first else { continue }
            let title = first.album.isEmpty ? OctoStrings.t("common.unknown_album") : first.album
            let subtitle = first.artist.isEmpty ? songCount(albumTracks.count) : "\(first.artist) \u{00B7} \(songCount(albumTracks.count))"
            albumRows.append(item(title, subtitle, first.artwork, symbol: "square.stack") { [weak self] in
                await self?.pushTrackList(title: title, detailId: "downloaded-album:\(albumId)", tracks: albumTracks)
            })
        }
        remaining = max(0, remaining - albumRows.count)

        var tracked: [(id: String, row: CPListItem)] = []
        let visibleTracks = CarPlayLimits.clamp(tracks, limit: remaining)
        let songRows: [CPListTemplateItem] = visibleTracks.enumerated().map { index, track in
            let row = trackItem(track) { [weak self] in
                await self?.play(ids, from: index, name: downloaded)
            }
            tracked.append((track.id, row))
            return row
        }

        var specs: [(header: String?, items: [CPListTemplateItem])] = []
        if !actionRows.isEmpty { specs.append((nil, actionRows)) }
        if !albumRows.isEmpty { specs.append((OctoStrings.t("carplay.albums"), albumRows)) }
        if !songRows.isEmpty { specs.append((OctoStrings.t("carplay.songs"), songRows)) }

        let page = CPListTemplate(title: downloaded, sections: boundedSections(specs))
        if tracks.isEmpty {
            page.emptyViewTitleVariants = [OctoStrings.t("carplay.empty_downloaded")]
            page.emptyViewSubtitleVariants = [OctoStrings.t("carplay.empty_downloaded_help")]
        }
        registerTrackedRows(tracked, for: page)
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
        let asking = item.map { askingDownloadTrackIds.contains($0.trackId) } ?? false
        let state = CarPlayNowPlayingState.evaluate(
            trackId: item?.trackId,
            isFind: item?.isFind ?? false,
            albumId: item?.albumId,
            artistId: item?.artistId,
            queueCount: player.items.count,
            hasLibrary: data != nil,
            liked: liked,
            downloads: downloadStates,
            askingDownload: asking,
            outsideAdd: data?.downloads.outsideAdd() ?? .none)

        let template = CPNowPlayingTemplate.shared
        template.isUpNextButtonEnabled = state.isUpNextEnabled
        template.upNextTitle = OctoStrings.t("carplay.up_next")
        template.isAlbumArtistButtonEnabled = state.isAlbumArtistEnabled

        let isRadioActive = player.activeRadio?.kind == .explicitRadio
        let radioBusy = player.radioBusy
        let key = NowPlayingButtonKey(state: state, isRadioActive: isRadioActive, radioBusy: radioBusy)
        guard key != lastNowPlayingKey else { return }
        lastNowPlayingKey = key

        var buttons: [CPNowPlayingButton] = []
        switch state.primaryAction {
        case .like(let isLiked):
            if let image = UIImage(systemName: isLiked ? "heart.fill" : "heart") {
                let heartButton = CPNowPlayingImageButton(image: image) { [weak self] _ in
                    MainActor.assumeIsolated { self?.player.likeFromOutside() }
                }
                heartButton.isSelected = isLiked
                buttons.append(heartButton)
            }
        case .download:
            buttons.append(CPNowPlayingAddToLibraryButton { [weak self] _ in
                MainActor.assumeIsolated { self?.requestDownloadFromCarPlay() }
            })
        case .downloadPending:
            if let check = UIImage(systemName: "checkmark") {
                let pendingButton = CPNowPlayingImageButton(image: check) { _ in }
                pendingButton.isEnabled = false
                buttons.append(pendingButton)
            }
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
            let radioButton = CPNowPlayingImageButton(image: radioImage) { [weak self] _ in
                MainActor.assumeIsolated { self?.startRadioFromCurrent() }
            }
            radioButton.isSelected = isRadioActive
            radioButton.isEnabled = !radioBusy
            buttons.append(radioButton)
        }

        template.updateNowPlayingButtons(Array(buttons.prefix(4)))
    }

    private func requestDownloadFromCarPlay() {
        guard !stopped, let item = player.currentItem, item.isFind else { return }
        let trackId = item.trackId
        guard !askingDownloadTrackIds.contains(trackId) else { return }
        if data?.connectivity.online == false {
            showAlert(OctoStrings.t("carplay.add_offline"))
            return
        }
        askingDownloadTrackIds.insert(trackId)
        updateNowPlaying()
        Task { @MainActor [weak self] in
            guard let self else { return }
            let result = await self.player.downloadFromOutsideNow()
            self.askingDownloadTrackIds.remove(trackId)
            guard !self.stopped else { return }
            self.updateNowPlaying()
            if let result, !result.asked {
                self.showAlert(result.refusal ?? result.error ?? OctoStrings.t("carplay.add_failed"))
            }
        }
    }

    private func startRadioFromCurrent() {
        guard !stopped, !player.radioBusy, let current = player.current else { return }
        if data?.connectivity.online == false {
            showAlert(OctoStrings.t("carplay.radio_offline"))
            return
        }
        Task { @MainActor [weak self] in
            guard let self, !self.stopped else { return }
            let beforeSession = self.player.activeRadio?.id
            await self.player.startRadio(from: current)
            guard !self.stopped else { return }
            if self.player.activeRadio?.id == beforeSession {
                self.showAlert(OctoStrings.t("carplay.radio_failed", ["title": current.title]))
            }
        }
    }

    nonisolated func nowPlayingTemplateUpNextButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
        MainActor.assumeIsolated {
            runTap(finish: Unchecked({})) { [weak self] in
                await self?.openUpNext()
            }
        }
    }

    nonisolated func nowPlayingTemplateAlbumArtistButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
        MainActor.assumeIsolated {
            runTap(finish: Unchecked({})) { [weak self] in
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
        let list = CPListTemplate(title: OctoStrings.t("carplay.up_next"), sections: [])
        list.emptyViewTitleVariants = [OctoStrings.t("carplay.empty_queue")]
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
        let ordered = CarPlayUpNextWindow.orderedSlots(
            upNext: player.upNextSlots,
            played: player.playedSlots,
            repeatMode: player.repeatMode,
            isLiveLineup: player.lineup != nil,
            limit: maxItems)

        let rows: [CPListTemplateItem]
        if !ordered.isEmpty {
            rows = ordered.compactMap { slot -> CPListTemplateItem? in
                guard items.indices.contains(slot.index) else { return nil }
                let queueItem = items[slot.index]
                let slotKey = slot.key
                let shown = queueItem.isRadioStation ? player.liveShown(songOf(queueItem)) : nil
                let title = shown?.title ?? queueItem.title
                let artist = shown?.artist ?? queueItem.artist
                let row = item(title, artist.isEmpty ? nil : artist, queueItem.artwork, symbol: queueItem.isRadioStation ? "antenna.radiowaves.left.and.right" : "music.note") { [weak self] in
                    guard let self else { return }
                    self.player.jump(toKey: slotKey)
                    await self.presentNowPlaying()
                }
                row.isPlaying = (slot.index == player.index)
                row.playingIndicatorLocation = .leading
                row.isExplicitContent = queueItem.explicit
                return row
            }
        } else {
            let indices = CarPlayUpNextWindow.slice(total: items.count, currentIndex: player.index, limit: maxItems)
            rows = indices.map { queueIndex in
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
        }
        list.updateSections(boundedSections([(nil, rows)]))
    }

    private func openCurrentAlbumOrArtist() async {
        guard !stopped, let item = player.currentItem, !item.isRadioStation, !isOpenedFile(item.trackId), !item.isFind,
              let library = data?.library else { return }
        var albumId = item.albumId
        var artistId = item.artistId
        if let id = albumId, !id.isEmpty, let album = await library.album(id) {
            guard !Task.isCancelled, !stopped else { return }
            await openList(album.title, detailId: "album:\(album.id)") { await $0.albumTracks(album.id) }
            return
        }
        // Fallback to the library track record in case the queued albumId or artistId was relinked.
        if let track = await library.track(item.trackId) {
            guard !Task.isCancelled, !stopped else { return }
            albumId = track.albumId
            artistId = track.artistId
            if !track.albumId.isEmpty, let album = await library.album(track.albumId) {
                guard !Task.isCancelled, !stopped else { return }
                await openList(album.title, detailId: "album:\(album.id)") { await $0.albumTracks(album.id) }
                return
            }
        }
        if let id = artistId, !id.isEmpty, let artist = await library.artist(id) {
            guard !Task.isCancelled, !stopped else { return }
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

    /// Runs a tap action, cancelling any prior hung tap (and releasing its `done()` spinner) so
    /// tapping Downloaded or another item in a dead zone never stalls behind a slow network call.
    private func runTap(finish: Unchecked<() -> Void>, choose: @escaping @MainActor () async -> Void) {
        guard !stopped else {
            finish.value()
            return
        }
        cancelActiveTap()
        let token = UUID()
        activeTapToken = token
        activeTapFinish = finish
        activeTapTask = Task { @MainActor [weak self] in
            defer {
                if let self, self.activeTapToken == token {
                    self.activeTapTask = nil
                    let pending = self.activeTapFinish
                    self.activeTapFinish = nil
                    pending?.value()
                }
            }
            await choose()
        }
    }

    private func cancelActiveTap() {
        activeTapTask?.cancel()
        activeTapTask = nil
        activeTapToken = nil
        if let pending = activeTapFinish {
            activeTapFinish = nil
            pending.value()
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

    /// Loads artwork tiles for a `CPListImageRowItem` shelf at `shelfCoverPx`, updating tiles
    /// progressively as each cover resolves instead of blocking on the slowest cover.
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
                    guard !self.stopped else { return }
                    guard let image else { continue }
                    images[index] = image
                    row.elements = albums.enumerated().map { idx, album in
                        CPListImageRowItemRowElement(
                            image: images[idx],
                            title: album.title,
                            subtitle: album.artist.isEmpty ? nil : album.artist)
                    }
                }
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
        guard !ids.isEmpty else {
            showAlert(OctoStrings.t("carplay.nothing_to_play"))
            return
        }
        let loaded = await player.playNow(ids: ids, from: index, name: name, shuffled: shuffled)
        guard !Task.isCancelled, !stopped else { return }
        if loaded > 0 {
            await presentNowPlaying()
        } else {
            showAlert(OctoStrings.t("carplay.nothing_to_play"))
        }
    }

    private func playStation(_ station: Station) async {
        guard !stopped, let data else { return }
        if !data.connectivity.online {
            showAlert(OctoStrings.t("carplay.station_offline", ["name": station.name]))
            return
        }
        if case .playStream = stationTap(station) {
            var lineup: [(stream: String, id: String)] = []
            var tappedIndex = 0
            for candidate in cachedStations {
                if case .playStream(let stream) = stationTap(candidate) {
                    let id = radioId(
                        streamUrl: stream,
                        name: candidate.name,
                        details: RadioDetails(coverArt: coverId(of: candidate.artwork) ?? candidate.id, homepage: candidate.homepage ?? ""))
                    if candidate.id == station.id { tappedIndex = lineup.count }
                    lineup.append((stream: stream, id: id))
                }
            }
            if lineup.isEmpty, case .playStream(let stream) = stationTap(station) {
                let id = radioId(
                    streamUrl: stream,
                    name: station.name,
                    details: RadioDetails(coverArt: coverId(of: station.artwork) ?? station.id, homepage: station.homepage ?? ""))
                lineup = [(stream: stream, id: id)]
                tappedIndex = 0
            }
            let loaded = await player.playStationsNow(lineup, tapped: tappedIndex)
            guard !Task.isCancelled, !stopped else { return }
            if loaded > 0 {
                await presentNowPlaying()
            } else {
                showAlert(OctoStrings.t("carplay.station_failed", ["name": station.name]))
            }
            return
        }
        do {
            let tracks = try await data.discovery.stationSongs(station.id)
            guard !Task.isCancelled, !stopped else { return }
            guard !tracks.isEmpty else {
                showAlert(OctoStrings.t("carplay.station_silent", ["name": station.name]))
                return
            }
            let loaded = await player.playServerListNow(tracks.map(\.asSong), id: station.id, name: station.name, octoGroup: station.octoGroup)
            guard !Task.isCancelled, !stopped else { return }
            if loaded > 0 {
                await presentNowPlaying()
            } else {
                showAlert(OctoStrings.t("carplay.station_failed", ["name": station.name]))
            }
        } catch {
            guard !Task.isCancelled, !stopped else { return }
            showAlert(OctoStrings.t("carplay.station_failed", ["name": station.name]))
        }
    }

    /// Shows a brief dismissible alert directly on CarPlay instead of phone-only toasts.
    private func showAlert(_ title: String) {
        guard !stopped, let interface else { return }
        let ok = CPAlertAction(title: OctoStrings.t("common.ok"), style: .default) { [weak interface] _ in
            MainActor.assumeIsolated {
                interface?.dismissTemplate(animated: true, completion: { _, _ in })
            }
        }
        let alert = CPAlertTemplate(titleVariants: [title], actions: [ok])
        if interface.presentedTemplate != nil {
            interface.dismissTemplate(animated: false) { [weak self, weak interface] _, _ in
                MainActor.assumeIsolated {
                    guard let self, !self.stopped, let interface else { return }
                    interface.presentTemplate(alert, animated: true, completion: { _, _ in })
                }
            }
        } else {
            interface.presentTemplate(alert, animated: true, completion: { _, _ in })
        }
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
        guard !Task.isCancelled, !stopped else { return }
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

    private func songCount(_ count: Int) -> String { OctoStrings.p("count.songs", count: count) }
    private func albumCount(_ count: Int) -> String { OctoStrings.p("count.albums", count: count) }
    private func artistCount(_ count: Int) -> String { OctoStrings.p("count.artists", count: count) }
}
