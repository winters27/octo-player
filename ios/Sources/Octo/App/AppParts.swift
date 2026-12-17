import OctoKit
import SwiftUI

/// Every part the app runs on, made once by `build` after the phone has been unlocked since it
/// started and the library has opened, each in the order the next needs it. Nothing else makes
/// any of them.
@MainActor
final class AppParts {
    let session: Session
    let player: Player
    let router: Router
    let lyrics: LyricsStore
    let sound: SoundStore
    let downloads: Downloads
    let data: DataServices
    let discovery: Discovery
    let serverDownloads: ServerDownloads
    let liveLists: LiveListStore
    let liveLibrary: LiveLibrary
    let artistExtras: ArtistExtrasSource
    let overlays: Overlays
    let motion: MotionSettings
    let ambience: AmbientSettings
    let pageArtworks: PageArtworks
    let selectionBar: SelectionBarState
    let selectionActions: SelectionActions
    let libraryActions: LibraryActions
    let artworkColors: ArtworkColorStore
    let accounts: Accounts
    /// The ways in from outside the app; kept here so they live as long as it does.
    let entries: SystemEntries
    let connect: ConnectBridge

    /// Makes every part on the opened catalog, then hands the player the button pressed before
    /// it existed.
    static func build(opened: OpenedCatalog, held: HeldCommand.Kept?) -> AppParts {
        AppParts(opened: opened, held: held)
    }

    private init(opened: OpenedCatalog, held: HeldCommand.Kept?) {
        // The settings objects come first, as the app's stored settings always have.
        let motion = MotionSettings()
        let ambience = AmbientSettings()
        let pageArtworks = PageArtworks()
        let session = Session()
        let sound = SoundStore()
        let router = Router()
        router.session = session
        let data = DataServices(session: session, opened: opened, activity: Launch.shared.activity,
                                announce: { words, done in router.show(words, done: done) },
                                announceLong: { words in router.show(words, long: true) })
        Diagnostics.shared.phase(.data)
        let downloads = data.downloads
        let discovery = Discovery(session: session, online: data.discovery, library: data.library)
        let serverDownloads = ServerDownloads(session: session, router: router)
        downloads.onAsk = { serverDownloads.wake() }
        serverDownloads.onRemoved = { row in Task { await downloads.forgetAsked(row) } }
        let liveLists = LiveListStore(session: session)
        let liveLibrary = LiveLibrary(library: data.library)
        let artistExtras = ArtistExtrasSource(session: session, library: data.library, discovery: discovery)
        let player = Player(session: session, sound: sound.processor, data: data)
        player.announce = { router.show($0) }
        serverDownloads.onSongReplaced = { [weak player] songId, reloadMode, sourceId in
            await player?.songFixed(songId: songId, reloadMode: reloadMode, sourceId: sourceId)
        }
        MemoryRelief.shared.attach(player: player)
        MemoryRelief.shared.onMemoryWarning { [weak liveLibrary, weak downloads] in
            liveLibrary?.clearMemory()
            downloads?.clearMemory()
            TopSongsKept.clear()
            LibraryActions.current?.forgetAlbumFacts()
            await LoopSource.shared.clearMemory()
        }
        Diagnostics.shared.phase(.player)
        let overlays = Overlays()
        let selectionBar = SelectionBarState()
        let selectionActions = SelectionActions()
        let libraryActions = LibraryActions(
            state: LibraryState(data: data, session: session), player: player, router: router, session: session,
            selection: selectionActions, selectionBar: selectionBar)
        let lyrics = LyricsStore(session: session, library: data.library, player: player)
        let artworkColors = ArtworkColorStore(session: session)
        Diagnostics.shared.phase(.stores)
        data.start()
        CacheUpkeep.start(activity: Launch.shared.activity)
        SegmentedAccent.tint(ThemeState.shared.resolved)
        _ = LanguageState.shared
        let accounts = Accounts(session: session, router: router)
        libraryActions.state.family = accounts.family
        downloads.outsideAdd = { [weak family = accounts.family] in family?.outside.add ?? .none }
        downloads.ensureFamilyPlan = { [weak family = accounts.family] in _ = await family?.model.plan() }
        downloads.saveOutside = { [weak family = accounts.family] song in family?.toggleSaved(findId(song.id), title: song.title) }
        downloads.saveOutsideAndWait = { [weak family = accounts.family] song in
            guard let family else { return DownloadAskResult(asked: false, error: "Could not reach the server") }
            return await family.saveAndWait(findId(song.id), title: song.title)
        }
        let entries = SystemEntries(session: session, player: player, router: router, accounts: accounts)
        SystemEntries.shared = entries
        SystemHooks.start(player: player, router: router)
        let connect = ConnectBridge(player: player, session: session, router: router)
        FamilyNotices.session = session
        AccountHooks.install(data, session: session, family: accounts.family)
        AnimatedArtStore.shared.attach(session: session, player: player, library: data.library)
        #if DEBUG
        DataDrive.install(data) { router.show($0) }
        AnimatedDrive.install(player: player, session: session)
        PageBarDrive.install()
        SwipeDrive.install()
        QueueDrive.install(router: router)
        #endif
        self.session = session
        self.player = player
        self.router = router
        self.lyrics = lyrics
        self.sound = sound
        self.downloads = downloads
        self.data = data
        self.discovery = discovery
        self.serverDownloads = serverDownloads
        self.liveLists = liveLists
        self.liveLibrary = liveLibrary
        self.artistExtras = artistExtras
        self.overlays = overlays
        self.motion = motion
        self.ambience = ambience
        self.pageArtworks = pageArtworks
        self.selectionBar = selectionBar
        self.selectionActions = selectionActions
        self.libraryActions = libraryActions
        self.artworkColors = artworkColors
        self.accounts = accounts
        self.entries = entries
        self.connect = connect
        // Each command waits for the saved queue to come back, so it acts on what was kept. A
        // held play or play or pause resumes: nothing played before the parts, and a toggle with
        // an empty queue would shuffle the whole library.
        switch held {
        case .resume?:
            switch ConnectBridge.carPlayStart() {
            case .hold: break
            case .car: player.resume(byPerson: false)
            case .person: player.resume()
            }
        case .pause?: player.pause()
        case .next?: player.next()
        case .previous?: player.previous()
        case nil: break
        }
        Diagnostics.shared.phase(.initEnd)
    }
}
