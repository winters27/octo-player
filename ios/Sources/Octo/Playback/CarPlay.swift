import CarPlay
import Observation
import OctoKit
import UIKit

/// What the car's screen reaches: the player and the library. Set as the app starts.
@MainActor
enum CarLink {
    static weak var player: Player?
}

/// Octo in the car: tabs for Recent, Playlists, Albums and Artists, each list playing from where
/// it is chosen, and the system's now playing screen with Octo's song on it. The car only shows
/// apps signed with Apple's CarPlay audio entitlement.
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
        let library = CarLibrary(player: player, interface: interfaceController)
        self.library = library
        player.onLibraryChanged = { [weak library] in library?.reload() }
        player.onHeartChange = { [weak library] heart in library?.showHeart(heart) }
        library.showHeart(player.heart)
        interfaceController.setRootTemplate(library.root(), animated: false, completion: nil)
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        MainActor.assumeIsolated {
            Launch.shared.carPlayDisconnected()
            generation += 1
            waitForParts?.cancel()
            waitForParts = nil
            self.interfaceController = nil
            waiting = nil
            library = nil
            CarLink.player?.onLibraryChanged = nil
            CarLink.player?.onHeartChange = nil
        }
    }
}

/// The car's browse tree, read from the library.
@MainActor
final class CarLibrary {
    private unowned let player: Player
    private weak var interface: CPInterfaceController?
    private let recent = CPListTemplate(title: "Recent", sections: [])
    private let playlists = CPListTemplate(title: "Playlists", sections: [])
    private let albums = CPListTemplate(title: "Albums", sections: [])
    private let artists = CPListTemplate(title: "Artists", sections: [])
    /// The pixels a row's cover is asked at: the list's largest row picture, in the car screen's
    /// own pixels.
    private let rowCoverPx: Int

    init(player: Player, interface: CPInterfaceController) {
        self.player = player
        self.interface = interface
        let rowImage = CPListItem.maximumImageSize
        rowCoverPx = Int((max(rowImage.width, rowImage.height) * max(interface.carTraitCollection.displayScale, 1)).rounded(.up))
        recent.tabImage = UIImage(systemName: "clock")
        playlists.tabImage = UIImage(systemName: "music.note.list")
        albums.tabImage = UIImage(systemName: "square.stack")
        artists.tabImage = UIImage(systemName: "music.mic")
    }

    func root() -> CPTabBarTemplate {
        reload()
        // While the server's music is still to come, the tabs that show it say how far it is, again
        // on each step and whole percent. A car connecting again replaces the last watch.
        copyWatch?.stop()
        copyWatch = Watch({ [weak self] in self?.copyKey ?? "" }) { [weak self] _ in
            Task {
                await self?.fillRecent()
                await self?.fillAlbums()
                await self?.fillArtists()
            }
        }
        return CPTabBarTemplate(templates: [recent, playlists, albums, artists])
    }

    private var copyWatch: Watch<String>?

    /// What the car shows of a first copy: its step and whole percent while the music is to come.
    private var copyKey: String {
        guard let sync = data?.serverSync, sync.awaiting == true else { return "" }
        let run = sync.copyRun
        return "\(run?.step.rawValue ?? -1)|\(run?.fraction.map(CopyWords.percent) ?? -1)"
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

    /// Reads every tab again, as after a server switch.
    func reload() {
        Task {
            await fillRecent()
            await fillPlaylists()
            await fillAlbums()
            await fillArtists()
        }
    }

    private var data: DataServices? { player.data }
    private var most: Int { CPListTemplate.maximumItemCount }

    // MARK: Tabs

    /// The 20 albums played most recently, then the 20 most played songs.
    private func fillRecent() async {
        guard let library = data?.library else { return }
        let played = await library.recentlyPlayedAlbums(limit: 20)
        let songs = await library.mostPlayedTracks(limit: 20)
        let albumItems = played.map(albumItem)
        let ids = songs.map(\.id)
        let songItems = songs.enumerated().map { index, track in
            item(track.title, track.artist, track.artwork) { [weak self] in
                self?.play(ids, from: index)
            }
        }
        // A first copy on its way leads the tab, as on the phone's Home.
        let coming = copyStatus().map { [CPListSection(items: [$0])] } ?? []
        recent.updateSections(coming + [
            CPListSection(items: Array(albumItems.prefix(most / 2)), header: "Recently played", sectionIndexTitle: nil),
            CPListSection(items: Array(songItems.prefix(most / 2)), header: "Most played", sectionIndexTitle: nil),
        ].filter { !$0.items.isEmpty })
    }

    /// "Liked songs" when there are likes, then each playlist.
    private func fillPlaylists() async {
        guard let library = data?.library else { return }
        var items: [CPListItem] = []
        let liked = await library.likedCount()
        if liked > 0 {
            items.append(item("Liked songs", songCount(liked), nil) { [weak self] in
                self?.openList("Liked songs") { await $0.likedTracks() }
            })
        }
        for list in await library.playlists() {
            items.append(item(list.name, songCount(list.songCount), list.covers.first) { [weak self] in
                self?.openList(list.name) { await $0.playlistTracks(list.id).map(\.track) }
            })
        }
        playlists.updateSections([CPListSection(items: Array(items.prefix(most)))])
    }

    /// An album, a playlist or Liked songs opens its songs, with Play first to play it from the
    /// top; choosing a song plays the list from that song.
    private func openList(_ title: String, _ songs: @escaping @MainActor (Library) async -> [LibraryTrack]) {
        Task {
            guard let library = data?.library else { return }
            let tracks = await songs(library)
            let ids = tracks.map(\.id)
            var rows = [item("Play", songCount(tracks.count), nil, symbol: "play.fill") { [weak self] in self?.play(ids, from: 0) }]
            rows += tracks.prefix(max(0, most - 1)).enumerated().map { index, track in
                item(track.title, track.artist, track.artwork) { [weak self] in self?.play(ids, from: index) }
            }
            interface?.pushTemplate(CPListTemplate(title: title, sections: [CPListSection(items: rows)]), animated: true, completion: nil)
        }
    }

    private func fillAlbums() async {
        guard let library = data?.library else { return }
        let all = await library.albums()
        if all.isEmpty, let coming = copyStatus() {
            albums.updateSections([CPListSection(items: [coming])])
            return
        }
        albums.updateSections([CPListSection(items: Array(all.prefix(most)).map(albumItem))])
    }

    private func fillArtists() async {
        guard let library = data?.library else { return }
        let all = await library.artists()
        if all.isEmpty, let coming = copyStatus() {
            artists.updateSections([CPListSection(items: [coming])])
            return
        }
        let items = Array(all.prefix(most)).map { artist in
            item(artist.name, nil, artist.artwork) { [weak self] in self?.openArtist(artist) }
        }
        artists.updateSections([CPListSection(items: items)])
    }

    /// An artist opens their albums.
    private func openArtist(_ artist: LibraryArtist) {
        Task {
            guard let albumsOf = await data?.library.artistAlbums(artist.id) else { return }
            let page = CPListTemplate(title: artist.name, sections: [CPListSection(items: Array(albumsOf.prefix(most)).map(albumItem))])
            interface?.pushTemplate(page, animated: true, completion: nil)
        }
    }

    private func albumItem(_ album: LibraryAlbum) -> CPListItem {
        item(album.title, album.artist, album.artwork) { [weak self] in
            self?.openList(album.title) { await $0.albumTracks(album.id) }
        }
    }

    private func songCount(_ count: Int) -> String { count == 1 ? "1 song" : "\(count) songs" }

    // MARK: Rows

    private func item(_ text: String, _ detail: String?, _ artwork: String?, symbol: String = "music.note",
                      choose: @escaping @MainActor () -> Void) -> CPListItem {
        let row = CPListItem(text: text, detailText: detail, image: UIImage(systemName: symbol))
        row.handler = { _, done in
            MainActor.assumeIsolated { choose() }
            done()
        }
        if let artwork { loadCover(artwork, into: row) }
        return row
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

    /// The heart for a library song, or the download for a song found online, beside the
    /// song on the car's now playing screen.
    func showHeart(_ heart: NotificationHeart) {
        var buttons: [CPNowPlayingButton] = []
        switch heart {
        case .like(let liked):
            if let image = UIImage(systemName: liked ? "heart.fill" : "heart") {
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
        CPNowPlayingTemplate.shared.updateNowPlayingButtons(buttons)
    }

    /// Plays a list from one of its songs. Lists chosen in the car carry no name.
    private func play(_ ids: [String], from index: Int) {
        guard !ids.isEmpty else { return }
        player.play(ids: ids, from: index)
        interface?.pushTemplate(CPNowPlayingTemplate.shared, animated: true, completion: nil)
    }
}
