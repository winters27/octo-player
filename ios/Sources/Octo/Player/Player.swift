import AVFoundation
import Observation
import OctoKit
import Synchronization
import SwiftUI
import UIKit

/// The queue and the audio. Two decks play the songs, through Octo's sound processor, with
/// gapless changes, crossfades and Automix blends between them. The lock screen, Control Center,
/// CarPlay, AirPlay and headphone buttons all drive this one player. Around it: the play count,
/// the sleep timer, Autoplay, the queue kept on the phone and on the server, and headphones that
/// bring the music back.
@MainActor
@Observable
final class Player {
    /// The queue's songs in queue order, as the screens show them.
    private(set) var queue: [Song] = []
    /// The queue as the player holds it: every song with its entry, source and address.
    private(set) var items: [QueueItem] = []
    private(set) var index = 0
    private(set) var isPlaying = false
    /// Waiting for sound while it should play.
    private(set) var isWaiting = false
    /// Whether it should play: playing, or on its way to (connecting, buffering).
    private(set) var wantsToPlay = false
    private(set) var elapsed: TimeInterval = 0
    private(set) var duration: TimeInterval = 0
    /// The song radio was started from, while the queue is a radio.
    private(set) var radioSeed: Song?
    /// Active radio or Autoplay session for live retuning from Queue, Now Playing, and Settings.
    private(set) var activeRadio: ActiveRadioSession?
    /// True while a live retune is fetching additional outside songs from the server.
    private(set) var retuningRadio = false
    private(set) var repeatMode: RepeatMode = .off
    private(set) var shuffled = false
    /// Playback speed, 0.5 to 2.
    private(set) var speed: Float = 1
    /// Whether voices keep their pitch at other speeds.
    private(set) var keepsPitch = true
    /// The pitch moved, in semitones.
    private(set) var semitones = 0
    /// Where the sleep timer stands.
    private(set) var sleepState: SleepState = .off
    /// What the playing song is, for the quality badge.
    private(set) var quality: AudioQuality?
    /// The songs to come, current first, and the songs played, oldest first, each by its key.
    private(set) var upNextSlots: [QueueSlot] = []
    private(set) var playedSlots: [QueueSlot] = []
    /// True until the queue kept from last time is back.
    private(set) var restoring = true
    /// The real lengths of songs whose listing was wrong, learned by playing them, by song id, so
    /// rows show the length of the sound.
    private(set) var learnedLengths: [String: Int] = [:]
    /// Counts the moments the position jumps or changes pace: a seek, a new song or the same one
    /// again, play or pause, a new speed. Views that run their own clock off the position take a
    /// fresh reading on each.
    private(set) var timeEvents = 0

    typealias RepeatMode = OctoKit.RepeatMode

    /// When the music stops on its own.
    enum SleepTimer: Equatable {
        case at(Date)
        /// After this many more songs end, counting the one playing.
        case afterSongs(Int)
    }

    /// The song on now. A live station shows what it has on air as the song, with "Artist ·
    /// Station" under it; while it names no song, its own name with its tagline or where it is.
    var current: Song? {
        guard queue.indices.contains(index) else { return nil }
        return liveShown(queue[index])
    }

    /// A station's lines as its stream names them now; any other song as it is.
    func liveShown(_ song: Song) -> Song {
        guard isRadio(song.id), let live = LiveTitleBoard.shared.shown(song.id) else { return song }
        var shown = song
        shown.title = live.title
        shown.artist = live.subtitle
        shown.displayArtist = live.subtitle
        return shown
    }

    /// What the live station on now has on air, nil while a song plays.
    var live: LiveShown? {
        guard let item = currentItem, item.isRadioStation else { return nil }
        return LiveTitleBoard.shared.shown(item.trackId)
    }

    /// The stations Back and Next step through while a live station plays, nil while a song
    /// plays.
    var lineup: LiveLineup? { liveLineup(items.map(\.trackId), current: index) }

    /// Whether the live station on now is on: playing or connecting, so its button is Stop.
    var liveOn: Bool { isPlaying || wantsToPlay }

    /// How long the listener has been on the live station, as the live bar shows it.
    var listened: String { listenedFor(Int(elapsed * 1_000)) }
    var currentItem: QueueItem? { items.indices.contains(index) ? items[index] : nil }
    /// How far through the song, from 0 to 1.
    var progress: Double { duration > 0 ? min(elapsed / duration, 1) : 0 }
    /// The songs after the one playing, in the order they will play.
    var upNext: [Song] { upNextSlots.dropFirst().compactMap { queue.indices.contains($0.index) ? queue[$0.index] : nil } }
    var hasNext: Bool { engine.hasNext }

    /// The sleep timer as a time or a count of songs.
    var sleep: SleepTimer? {
        switch sleepState {
        case .off: nil
        case .counting(let remainingMs): .at(Date().addingTimeInterval(Double(remainingMs) / 1000))
        case .endOfSong: .afterSongs(1)
        case .songs(let left): .afterSongs(left)
        case .afterSong: .afterSongs(1)
        }
    }

    @ObservationIgnored let session: Session
    @ObservationIgnored let data: DataServices?
    @ObservationIgnored let engine: PlaybackEngine
    @ObservationIgnored let lengths = RealLengths()
    @ObservationIgnored let serverQueue: ServerQueueSync
    @ObservationIgnored var playable: PlayableItems { PlayableItems(session: session, data: data) }
    /// Shows a line at the bottom of the screen.
    @ObservationIgnored var announce: (String) -> Void = { _ in }
    /// The car's browse tree, told when the library changes.
    @ObservationIgnored var onLibraryChanged: (() -> Void)?
    /// Called when external playback (Siri, Shortcuts, widgets) starts playback so active CarPlay
    /// sessions can surface Now Playing immediately.
    @ObservationIgnored var onExternalPlayStarted: (@MainActor () -> Void)?
    /// Told when Close takes the music off the lock screen, for the home screen widget.
    @ObservationIgnored var onClose: (() -> Void)?
    /// The car's now playing screen, told when the heart beside the song changes.
    @ObservationIgnored var onHeartChange: ((NotificationHeart) -> Void)? {
        get { nowPlaying.onHeartChange }
        set { nowPlaying.onHeartChange = newValue }
    }
    /// The heart or download beside the song on now.
    var heart: NotificationHeart { nowPlaying.heart }

    @ObservationIgnored private let sound: SoundProcessor
    @ObservationIgnored private let clock = MainClock()
    @ObservationIgnored private var tracker: PlayTracker!
    @ObservationIgnored private var sleepTimer: OctoKit.SleepTimer!
    @ObservationIgnored private var autoplay: Autoplay?
    @ObservationIgnored private var stationRefill: StationRefill?
    @ObservationIgnored private var nowPlaying: NowPlayingCenter!
    @ObservationIgnored private var headset: HeadsetWatch!
    @ObservationIgnored private let queueStore = QueueStore(rows: QueueFile.standard, parked: ParkedQueues(PlayerTexts()))
    @ObservationIgnored private let shared: PlayerShared
    @ObservationIgnored private var failuresInARow = 0
    /// The queue entry that last failed to play, and why in words.
    @ObservationIgnored private var lastFailure: (entryId: String, words: String)?
    @ObservationIgnored private var waitingForConnection = false
    @ObservationIgnored private var waitingForWeb = false
    @ObservationIgnored private nonisolated let onlineObserver = Mutex<UUID?>(nil)
    @ObservationIgnored private nonisolated let webWaitTask = Mutex<Task<Void, Never>?>(nil)
    /// The queue entry last opened again because the server began sending another file for it.
    @ObservationIgnored private var reopenedEntry: String?
    /// The songs' transition profiles from the server in use, let go for songs given another version.
    @ObservationIgnored private let profiles: ServerProfiles
    /// Songs given another version whose saved copies wait until they stop playing.
    @ObservationIgnored private var versionDrops = VersionDrops()
    @ObservationIgnored private var localVersionHandled: [String: Date] = [:]
    @ObservationIgnored private var saveSoon: Task<Void, Never>?
    @ObservationIgnored private var ticker: Timer?
    @ObservationIgnored private var ticks = 0
    /// When `elapsed` was last read, so the position can be told between reads.
    @ObservationIgnored private var tickedAt = Date()
    /// The queue as it was left for a server switch, until it is handed over.
    @ObservationIgnored private var leftQueue: OctoKit.QueueSnapshot?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private var lastPace: Pace?
    @ObservationIgnored private var lastSkipSilence: Bool?
    @ObservationIgnored private var lastLibraryOnly: Bool?
    @ObservationIgnored private var lastOutsideMusic: OutsideMusic?
    @ObservationIgnored private var lastRadioDiscoveryPercent: Int?
    @ObservationIgnored private var nextRadioSessionId: UInt64 = 0
    @ObservationIgnored private var radioRetuneGeneration: UInt64 = 0
    @ObservationIgnored private var radioTask: Task<Void, Never>?
    @ObservationIgnored private var pendingBlendRetune = false
    /// Lengths learned by playing, kept with songs found online too.
    @ObservationIgnored private var findLengths: FindLengths?
    /// Requests made while the saved queue was coming back, run in order once it is.
    @ObservationIgnored private var afterRestore: [@MainActor () -> Void] = []
    /// While the server in use changes, nothing is saved over the queue being handed over.
    @ObservationIgnored private var holding = false
    /// Real playing-time reports (`octoPlaybackReport` v1), following "Tell the server what you play".
    @ObservationIgnored private var playbackReports = PlaybackReports()
    @ObservationIgnored private var activeReportClient: SubsonicClient?
    @ObservationIgnored private var beatTask: Task<Void, Never>?
    @ObservationIgnored private var lastReportPositionMs: Int64 = 0
    @ObservationIgnored private lazy var playbackReportSender: PlaybackReportSender<SubsonicClient> = .forSubsonic(
        nowMs: { Self.monotonicMs() },
        onAnswer: { [weak self] report, listening in
            Task { @MainActor [weak self] in
                self?.handlePlaybackReportAnswer(report, listening: listening)
            }
        }
    )

    init(session: Session, sound: SoundProcessor, data: DataServices? = nil) {
        self.session = session
        self.sound = sound
        self.data = data
        let shared = PlayerShared()
        self.shared = shared
        let profiles = ServerProfiles(session: { shared.profileSession.withLock { $0 } })
        self.profiles = profiles
        engine = PlaybackEngine(sound: sound, scout: Scout(), profiles: profiles, lengths: lengths,
                                keepActive: { shared.crossfadeOn.load(ordering: .relaxed) },
                                streamContext: { StreamContext.now(session) })
        serverQueue = ServerQueueSync(session: session, data: data)
        serverQueue.current = { [weak self] in
            guard let self, !self.engine.queue.isEmpty else { return nil }
            return (self.queueSnapshot(), self.engine.queue.items)
        }
        serverQueue.isPlaying = { [weak self] in self?.engine.isPlaying ?? false }
        tracker = PlayTracker(
            started: { [weak self] trackId in self?.announceNowPlaying(trackId) },
            record: { [weak self] trackId, startedAt, heardMs, durationMs in
                self?.recordPlay(trackId, startedAt: startedAt, heardMs: heardMs, durationMs: durationMs)
            },
            isPlaying: { [weak self] in self?.engine.isPlaying ?? false },
            clock: clock)
        sleepTimer = OctoKit.SleepTimer(clock: SleepClock())
        sleepTimer.attach(engine)
        sleepTimer.onChange = { [weak self] state in self?.sleepState = state }
        nowPlaying = NowPlayingCenter(player: self)
        headset = HeadsetWatch(player: self)
        observers.append(NotificationCenter.default.addObserver(forName: UserDefaults.didChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, !ServerSyncChoices().reportPlays, self.playbackReports.current != nil else { return }
                self.stopPlaybackReports()
            }
        })
        if let data {
            autoplay = Autoplay(data: data, player: self)
            let refill = StationRefill(data: data, player: self)
            refill.settled = { [weak self] in self?.autoplay?.check() }
            stationRefill = refill
            data.serverSwitch.player = self
            data.serverSwitch.onForget("playback") { [weak self] account in
                await self?.queueStore.forget(account)
                self?.serverQueue.forget(account)
            }
            data.plays.realLength = { [weak self] trackId, listedMs in
                Int64(self?.lengths.lengthMs(trackId, listedMs: Int(listedMs)) ?? Int(listedMs))
            }
            let store = data.library.store
            let lengths = lengths
            findLengths = FindLengths(
                store: { id, ms in try await store.setFindLength(id, durationMs: ms) },
                correct: { id, listed, measured in lengths.learn(id, listedMs: Int(listed), playerMs: Int(measured)).map(Int64.init) })
        }
        engine.songSetUp = { [sound] item in sound.songSetUp(soundSong(item)) }
        wireEngine()
        // A station's new title shows on the lock screen at once, and its song is looked up in
        // Octo for its cover and the heart; the cover follows when Octo answers.
        LiveTitleBoard.shared.onChange = { [weak self] in
            self?.lookUpLiveSong()
            self?.nowPlaying.publish()
        }
        LiveLookup.shared.onAnswer = { [weak self] in self?.nowPlaying.publish() }
        // A corrected length shows at once in the queue, the time line and the rows.
        lengths.onChange = { [weak self] corrected in
            Task { @MainActor in
                guard let self else { return }
                self.learnedLengths = corrected
                self.publishQueue()
                self.publishPosition()
            }
        }
        engine.output.onRouteChange = { [weak self] reason, now, before in self?.headset.routeChanged(reason, now: now, before: before) }
        followSettings()
        listenForApp()
        attachVersionFeed()
        let observerId = OnlineWatch.shared.observe { [weak self] online in
            guard let self, online, self.waitingForConnection else { return }
            self.waitingForConnection = false
            self.engine.play()
        }
        onlineObserver.withLock { $0 = observerId }
        Task { await restoreSaved() }
    }

    deinit {
        if let id = onlineObserver.withLock({ $0 }) {
            OnlineWatch.shared.removeObserver(id)
        }
        webWaitTask.withLock { task in
            task?.cancel()
            task = nil
        }
    }

    private func clearWebWait() {
        waitingForWeb = false
        webWaitTask.withLock { task in
            task?.cancel()
            task = nil
        }
    }

    // MARK: Playing

    /// Plays songs from `start`. `source` names the list for the queue's headings; `shuffled`
    /// starts at a random song in a random order.
    func play(_ songs: [Song], from start: Int = 0, radio seed: Song? = nil, source: QueueSource = .played(nil), shuffled: Bool = false) {
        guard !songs.isEmpty else { return }
        if seed == nil, ConnectBridge.playThere(songs, start: start, shuffled: shuffled) { return }
        if seed == nil { clearRadioSession() }
        radioSeed = seed
        Task {
            await playNow(songs, from: start, radio: seed, source: source, shuffled: shuffled)
        }
    }

    /// Resolves and loads `songs` onto the engine before returning, answering how many loaded.
    @discardableResult
    func playNow(_ songs: [Song], from start: Int = 0, radio seed: Song? = nil, source: QueueSource = .played(nil), shuffled: Bool = false) async -> Int {
        guard !songs.isEmpty else { return 0 }
        let found = await playable.items(songs, source: source)
        let items = found.compactMap { $0 }
        guard !items.isEmpty else { return 0 }
        if seed == nil { clearRadioSession() }
        radioSeed = seed
        // The chosen song by its place; the first when it is gone.
        load(items, startIndex: shuffled ? -1 : chosenStart(found, start), shuffled: shuffled, keepRadio: seed != nil)
        await saveQueueAndWait()
        return items.count
    }

    /// Releases security-scoped access for any opened file no longer in the queue or on a deck.
    func syncOpenedFileAccess() {
        OpenedFileAccess.sync(keepingActiveUris: engine.activeUris)
    }

    /// Plays songs by their library ids, starting at one of them, or shuffled.
    func play(ids: [String], from start: Int = 0, name: String? = nil, shuffled: Bool = false) {
        guard !ids.isEmpty else { return }
        clearRadioSession()
        Task {
            let found = await playable.items(ids: ids, source: .played(name))
            let items = found.compactMap { $0 }
            guard !items.isEmpty else { return }
            load(items, startIndex: shuffled ? -1 : chosenStart(found, start), shuffled: shuffled)
        }
    }

    /// Resolves and loads songs by library ids onto the engine before returning, answering how many loaded.
    @discardableResult
    func playNow(ids: [String], from start: Int = 0, name: String? = nil, shuffled: Bool = false) async -> Int {
        guard !ids.isEmpty else { return 0 }
        let found = await playable.items(ids: ids, source: .played(name))
        let items = found.compactMap { $0 }
        guard !items.isEmpty, !Task.isCancelled else { return 0 }
        clearRadioSession()
        load(items, startIndex: shuffled ? -1 : chosenStart(found, start), shuffled: shuffled)
        await saveQueueAndWait()
        return items.count
    }

    /// Every new list the person starts here comes through this one place, so Octo Connect hears it.
    private func load(_ items: [QueueItem], startIndex: Int, shuffled: Bool, keepRadio: Bool = false) {
        ConnectBridge.personPlayed(newList: true)
        if !keepRadio { clearRadioSession() }
        waitingForConnection = false
        clearWebWait()
        headset.forgetLoss()
        // Shuffled, the queue starts at the first song of its random order.
        engine.setQueue(items, startIndex: shuffled ? -1 : startIndex, shuffled: shuffled, play: true)
    }

    /// Signals that external playback (Siri, Shortcuts, widgets) started playing.
    func noteExternalPlayStarted() {
        ConnectBridge.localStart()
        onExternalPlayStarted?()
    }

    /// A spoken request, like "play Nothing Was the Same". An album or artist named exactly (case,
    /// accents and punctuation aside) wins, then songs that match; saying nothing in particular
    /// shuffles everything. Only the library is searched. A miss leaves any existing queue intact
    /// and returns 0.
    @discardableResult
    func playFromSearch(_ query: String, shuffled forceShuffle: Bool = false) async -> Int {
        guard let library = data?.library else { return 0 }
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        var ids: [String] = []
        var shuffled = forceShuffle
        if text.isEmpty {
            ids = await library.tracks().sorted { $0.sortKey < $1.sortKey }.map(\.id)
            shuffled = true
        } else {
            let name = matchKey(text)
            let found = await library.search(text, artists: 5, albums: 5, songs: 50)
            if let album = found.albums.prefix(5).first(where: { !name.isEmpty && matchKey($0.title) == name }) {
                ids = await library.albumTracks(album.id).map(\.id)
            } else if let artist = found.artists.prefix(5).first(where: { SongIdentity.sameArtistName($0.name, text) }) {
                for album in await library.artistAlbums(artist.id) { ids += await library.albumTracks(album.id).map(\.id) }
                shuffled = true
            } else {
                ids = found.tracks.prefix(50).map(\.id)
            }
        }
        guard !ids.isEmpty else { return 0 }
        let items = await playable.items(ids: ids, source: .none).compactMap { $0 }
        guard !items.isEmpty else { return 0 }
        load(items, startIndex: 0, shuffled: shuffled)
        await saveQueueAndWait()
        return items.count
    }

    func shuffle(_ songs: [Song]) {
        play(songs, shuffled: true)
    }

    /// Plays one of the server's lists from `start`: a station as a station, which adds more of
    /// its songs as it runs low, any other list under its name (`octoGroup` is the kind Octo says
    /// it is). A station shuffled has its songs put in a new order and played in it, so the songs
    /// it adds later come after them.
    func playServerList(_ songs: [Song], from start: Int = 0, id: String, name: String, octoGroup: String? = nil,
                        shuffled: Bool = false) {
        let source = serverListSource(id: id, name: name, octoGroup: octoGroup)
        if shuffled && source.isStation {
            play(songs.shuffled(), from: 0, source: source)
        } else {
            play(songs, from: start, source: source, shuffled: shuffled)
        }
    }

    /// Resolves and loads a server list or station before returning, answering how many loaded.
    @discardableResult
    func playServerListNow(_ songs: [Song], from start: Int = 0, id: String, name: String, octoGroup: String? = nil,
                           shuffled: Bool = false) async -> Int {
        let source = serverListSource(id: id, name: name, octoGroup: octoGroup)
        if shuffled && source.isStation {
            return await playNow(songs.shuffled(), from: 0, source: source)
        } else {
            return await playNow(songs, from: start, source: source, shuffled: shuffled)
        }
    }

    /// With nothing loaded, the play button shuffles the whole library.
    func shuffleLibrary() async {
        _ = await shuffleLibraryNow()
    }

    /// Shuffles the whole library and awaits resolution, returning how many songs loaded.
    @discardableResult
    func shuffleLibraryNow() async -> Int {
        if let data {
            let ids = await data.library.tracks().map(\.id)
            if !ids.isEmpty {
                return await playNow(ids: ids, shuffled: true)
            }
        }
        guard let client = session.client, let songs = try? await client.randomSongs(count: 100), !songs.isEmpty else { return 0 }
        return await playNow(songs)
    }

    /// Library songs only as it holds now: the person's choice, or a server with songs found
    /// online off.
    private var keepsToLibrary: Bool { AppSettings.shared.player.libraryOnly(session.outsideMusic) }

    /// Effective discovery share for the active radio session (respecting `libraryOnly`).
    var activeRadioEffectivePercent: Int? {
        guard let activeRadio else { return nil }
        let prefs = AppSettings.shared.player
        return effectiveDiscoveryPercent(
            globalDefaultPercent: prefs.radioDiscoveryPercent,
            sessionOverridePercent: activeRadio.overridePercent,
            libraryOnly: keepsToLibrary)
    }

    /// True while a radio start, retune, blend-deferred retune, or empty 100% All New session
    /// owns the queue so Autoplay stands down.
    var radioBusy: Bool {
        radioAutoplayBlocked(
            hasTask: radioTask != nil,
            retuning: retuningRadio,
            pendingBlendRetune: pendingBlendRetune,
            activeSession: activeRadio)
    }

    /// Cancels any in-flight radio work and drops the active radio session.
    func clearRadioSession(keepGeneration: Bool = false) {
        radioTask?.cancel()
        radioTask = nil
        if !keepGeneration {
            radioRetuneGeneration &+= 1
        }
        retuningRadio = false
        pendingBlendRetune = false
        activeRadio = nil
        radioSeed = nil
    }

    private func beginRadioAttempt(expectedGen: UInt64?) -> UInt64 {
        if let expectedGen { return expectedGen }
        radioTask?.cancel()
        radioTask = nil
        retuningRadio = false
        pendingBlendRetune = false
        radioRetuneGeneration &+= 1
        return radioRetuneGeneration
    }

    /// Radio from a plain `Song` (Now Playing, Siri, search, drive).
    func startRadio(from song: Song, overridePercent: Int? = nil) async {
        let entryGen = beginRadioAttempt(expectedGen: nil)
        guard let data else {
            await startFallbackRadio(from: song, overridePercent: overridePercent, expectedGen: entryGen)
            return
        }
        var seed = await data.library.songs(ids: [song.id]).first
        guard radioRetuneGeneration == entryGen else { return }
        if seed == nil {
            seed = await data.discovery.resolveFromServer([song]).first
            guard radioRetuneGeneration == entryGen else { return }
        }
        guard let seed else {
            announce("Couldn't find songs like \(song.title)")
            autoplay?.check()
            return
        }
        await startRadio(
            seed: seed,
            seeds: [seed],
            exclude: [],
            sourceName: "\(seed.title) radio",
            overridePercent: overridePercent,
            expectedGen: entryGen)
    }

    /// Unified entry point for all library-backed radios (song, album, artist, Discovery radio, Siri).
    /// Starts the seed immediately, populates the dual-bucket cache, keeps the seed + session alive
    /// even when 100% All New returns zero unowned songs, and attaches an honest shortfall notice.
    func startRadio(
        seed: LibraryTrack,
        seeds: [LibraryTrack],
        exclude: Set<String> = [],
        sourceName: String? = nil,
        overridePercent: Int? = nil,
        expectedGen: UInt64? = nil
    ) async {
        let entryGen = beginRadioAttempt(expectedGen: expectedGen)
        guard let data else {
            await startFallbackRadio(from: seed.asSong, overridePercent: overridePercent, expectedGen: entryGen)
            return
        }
        let title = sourceName ?? "\(seed.title) radio"
        let source: QueueSource = .played(title)
        let seedItems = await playable.items(ids: [seed.id], source: source).compactMap { $0 }
        guard radioRetuneGeneration == entryGen else { return }
        guard let seedItem = seedItems.first else {
            announce("Couldn't find songs like \(seed.title)")
            autoplay?.check()
            return
        }

        clearRadioSession(keepGeneration: true)
        let startGen = entryGen
        nextRadioSessionId &+= 1
        let sessionId = nextRadioSessionId
        let allSeeds = seeds.isEmpty ? [seed] : seeds
        let prefs = AppSettings.shared.player
        let initialOverride = keepsToLibrary ? nil : overridePercent.map(clampDiscoveryPercent)
        let initialEffective = effectiveDiscoveryPercent(
            globalDefaultPercent: prefs.radioDiscoveryPercent,
            sessionOverridePercent: initialOverride,
            libraryOnly: keepsToLibrary)
        let session = ActiveRadioSession(
            id: sessionId,
            kind: .explicitRadio,
            sourceName: title,
            seedTrackIds: allSeeds.map(\.id),
            excludeTrackIds: exclude,
            overridePercent: initialOverride,
            appliedPercent: initialEffective)
        activeRadio = session
        radioSeed = seed.asSong
        load([seedItem], startIndex: 0, shuffled: false, keepRadio: true)

        let startedEntryId = engine.queue.items.first?.entryId
        let startedTrackId = seedItem.trackId
        let fetchTask = Task { [weak self] in
            guard let self else { return }
            defer {
                if self.radioRetuneGeneration == startGen {
                    self.radioTask = nil
                    self.autoplay?.check()
                }
            }
            let stillStarted = { [weak self] () -> Bool in
                guard let self else { return false }
                return !Task.isCancelled
                    && self.radioRetuneGeneration == startGen
                    && self.activeRadio?.id == sessionId
                    && self.engine.queue.items.first?.entryId == startedEntryId
                    && self.engine.queue.items.first?.trackId == startedTrackId
            }
            var queued = 0
            let outcome = await LibraryRadio(data: data).buildAndMixInParts(
                allSeeds,
                count: radioLength,
                exclude: exclude,
                before: [seed.id],
                overridePercent: initialOverride
            ) { head in
                guard stillStarted() else { return }
                let items = head.ids.isEmpty ? [] : await self.playable.items(ids: head.ids, source: source).compactMap { $0 }
                guard stillStarted(), !items.isEmpty else { return }
                queued = items.count
                self.engine.add(items, at: self.engine.queue.count)
            }
            guard stillStarted() else { return }

            let more = outcome.ids.isEmpty ? [] : await self.playable.items(ids: outcome.ids, source: source).compactMap { $0 }
            guard stillStarted() else { return }

            let notice = radioShortfallNotice(effectivePercent: outcome.effectivePercent, pickedCount: queued + more.count, requestedCount: radioLength)
            self.activeRadio?.cache = outcome.cache
            self.activeRadio?.appliedPercent = outcome.effectivePercent
            self.activeRadio?.notice = notice
            if !more.isEmpty {
                let after = self.engine.queue.items.lastIndex { $0.source == source }.map { $0 + 1 } ?? self.engine.queue.count
                self.engine.add(more, at: after)
            }
            if let notice {
                self.announce(notice)
            }
        }
        radioTask = fetchTask
        autoplay?.check()
        await fetchTask.value
    }

    /// Fallback radio when `DataServices` is absent: still honors `libraryOnly` and `discoveryPercent`.
    private func startFallbackRadio(from song: Song, overridePercent: Int?, expectedGen: UInt64? = nil) async {
        let entryGen = beginRadioAttempt(expectedGen: expectedGen)
        guard let client = session.client else {
            autoplay?.check()
            return
        }
        let prefs = AppSettings.shared.player
        let libraryOnly = keepsToLibrary
        let initialOverride = libraryOnly ? nil : overridePercent.map(clampDiscoveryPercent)
        let effective = effectiveDiscoveryPercent(
            globalDefaultPercent: prefs.radioDiscoveryPercent,
            sessionOverridePercent: initialOverride,
            libraryOnly: libraryOnly)
        let source: QueueSource = .played("\(song.title) radio")
        let seedItems = await playable.items([song], source: source).compactMap { $0 }
        guard radioRetuneGeneration == entryGen else { return }
        guard let seedItem = seedItems.first else {
            autoplay?.check()
            return
        }

        clearRadioSession(keepGeneration: true)
        let startGen = entryGen
        nextRadioSessionId &+= 1
        let sessionId = nextRadioSessionId
        activeRadio = ActiveRadioSession(
            id: sessionId,
            kind: .explicitRadio,
            sourceName: "\(song.title) radio",
            seedTrackIds: [song.id],
            overridePercent: initialOverride,
            appliedPercent: effective)
        radioSeed = song
        load([seedItem], startIndex: 0, shuffled: false, keepRadio: true)

        let startedEntryId = engine.queue.items.first?.entryId
        let startedTrackId = seedItem.trackId
        let fetchTask = Task { [weak self] in
            guard let self else { return }
            defer {
                if self.radioRetuneGeneration == startGen {
                    self.radioTask = nil
                    self.autoplay?.check()
                }
            }
            let requestCount = effective >= 50 ? 100 : radioLength
            let stillStarted = { [weak self] () -> Bool in
                guard let self else { return false }
                return !Task.isCancelled
                    && self.radioRetuneGeneration == startGen
                    && self.activeRadio?.id == sessionId
                    && self.engine.queue.items.first?.entryId == startedEntryId
                    && self.engine.queue.items.first?.trackId == startedTrackId
            }
            let followsUp = self.session.profile?.lists(RadioFollowUp.extensionName, version: RadioFollowUp.version) ?? false
            let calls = RadioCalls.on(client, id: song.id, count: requestCount, discoveryPercent: effective, progressive: followsUp)
            var oneList: [Song] = []
            var queued = 0
            guard let rest = try? await radioInParts(calls, seedId: song.id, first: { songs, partial in
                guard partial else {
                    oneList = songs
                    return
                }
                guard stillStarted() else { return }
                let filtered = filterFallbackRadioSongs(songs, seedId: song.id, effectivePercent: effective, libraryOnly: libraryOnly)
                let items = filtered.isEmpty ? [] : await self.playable.items(filtered, source: source).compactMap { $0 }
                guard stillStarted(), !items.isEmpty else { return }
                queued = items.count
                self.engine.add(items, at: self.engine.queue.count)
            }) else { return }
            guard stillStarted() else { return }

            let filtered = filterFallbackRadioSongs(oneList + rest, seedId: song.id, effectivePercent: effective, libraryOnly: libraryOnly)
            let more = filtered.isEmpty ? [] : await self.playable.items(filtered, source: source).compactMap { $0 }
            guard stillStarted() else { return }

            let notice = radioShortfallNotice(effectivePercent: effective, pickedCount: queued + more.count, requestedCount: radioLength)
            self.activeRadio?.appliedPercent = effective
            self.activeRadio?.notice = notice
            if !more.isEmpty {
                let after = self.engine.queue.items.lastIndex { $0.source == source }.map { $0 + 1 } ?? self.engine.queue.count
                self.engine.add(more, at: after)
            }
            if let notice { self.announce(notice) }
        }
        radioTask = fetchTask
        autoplay?.check()
        await fetchTask.value
    }

    /// Records or updates the active `AutoplayRadio` session after Autoplay commits (or hits an
    /// empty 100% All New result).
    func recordAutoplaySession(
        seedIds: [String],
        exclude: Set<String>,
        cache: DualBucketCache,
        overridePercent: Int?,
        appliedPercent: Int,
        notice: String?
    ) {
        guard !radioBusy else { return }
        if let existing = activeRadio, existing.kind == .explicitRadio,
           existing.appliedPercent == 100, existing.notice == allNewEmptyNotice {
            return
        }
        let clampedApplied = clampDiscoveryPercent(appliedPercent)
        if var existing = activeRadio, existing.kind == .autoplayRadio {
            existing.seedTrackIds = seedIds
            existing.excludeTrackIds = exclude
            existing.cache = cache
            existing.appliedPercent = clampedApplied
            existing.notice = notice
            activeRadio = existing
            return
        }
        nextRadioSessionId &+= 1
        activeRadio = ActiveRadioSession(
            id: nextRadioSessionId,
            kind: .autoplayRadio,
            sourceName: "Autoplay",
            seedTrackIds: seedIds,
            excludeTrackIds: exclude,
            overridePercent: overridePercent,
            appliedPercent: clampedApplied,
            notice: notice,
            cache: cache)
    }

    /// Live-retunes the active radio session's upcoming tracks without interrupting the playing
    /// song, preserving pinned tracks and deferring only across an active handed-over crossfade.
    func retuneActiveRadio(to rawPercent: Int, clearOverride: Bool = false) {
        guard let data, let session = activeRadio else { return }
        let prefs = AppSettings.shared.player
        let target = clampDiscoveryPercent(rawPercent)
        let nextOverride = clearOverride ? nil : (keepsToLibrary ? session.overridePercent : target)
        let effective = effectiveDiscoveryPercent(
            globalDefaultPercent: prefs.radioDiscoveryPercent,
            sessionOverridePercent: nextOverride,
            libraryOnly: keepsToLibrary)

        if !session.needsRetune(to: effective, isRetuning: retuningRadio || pendingBlendRetune) {
            activeRadio?.overridePercent = nextOverride
            return
        }

        radioTask?.cancel()
        radioRetuneGeneration &+= 1
        let gen = radioRetuneGeneration
        let sessionId = session.id

        activeRadio?.overridePercent = nextOverride
        activeRadio?.retuneNotice = nil
        retuningRadio = true
        pendingBlendRetune = false
        autoplay?.check()
        radioTask = Task { [weak self] in
            guard let self else { return }
            var handedToBlend = false
            defer {
                if !handedToBlend && self.radioRetuneGeneration == gen {
                    self.retuningRadio = false
                    self.pendingBlendRetune = false
                    self.radioTask = nil
                    self.autoplay?.check()
                }
            }
            let targetCount = session.kind == .autoplayRadio ? autoplayBatch : radioLength
            let radioSource: QueueSource = session.kind == .autoplayRadio ? .autoplay : .played(session.sourceName)
            let context = retuneMixContext(
                queue: self.engine.queue,
                sessionExcludeTrackIds: session.excludeTrackIds,
                radioSource: radioSource)

            let outcome = await LibraryRadio(data: data).retuneMix(
                seedIds: session.seedTrackIds,
                cache: session.cache,
                targetPercent: effective,
                count: targetCount,
                exclude: context.excludeTrackIds,
                before: context.beforeTrackIds)
            guard !Task.isCancelled, self.radioRetuneGeneration == gen, self.activeRadio?.id == sessionId else { return }

            if outcome.keepsQueue {
                self.activeRadio?.keepAfterFailedRetune(
                    previousOverride: session.overridePercent,
                    globalDefaultPercent: AppSettings.shared.player.radioDiscoveryPercent,
                    cache: outcome.cache)
                if let words = self.activeRadio?.retuneNotice { self.announce(words) }
                return
            }

            let replacement = outcome.ids.isEmpty ? [] : await self.playable.items(ids: outcome.ids, source: radioSource).compactMap { $0 }
            guard !Task.isCancelled, self.radioRetuneGeneration == gen, self.activeRadio?.id == sessionId else { return }

            let notice = radioShortfallNotice(
                effectivePercent: outcome.effectivePercent,
                pickedCount: replacement.count,
                requestedCount: targetCount)

            handedToBlend = true
            self.pendingBlendRetune = true
            self.engine.whenNotBlending { [weak self] in
                guard let self, self.radioRetuneGeneration == gen, self.activeRadio?.id == sessionId else { return }
                let wasEnded = self.engine.ended
                self.engine.replaceUpcomingMatching({ $0.source == radioSource }, replacement: replacement)
                self.activeRadio?.cache = outcome.cache
                self.activeRadio?.appliedPercent = outcome.effectivePercent
                self.activeRadio?.notice = notice
                self.retuningRadio = false
                self.pendingBlendRetune = false
                self.radioTask = nil
                if wasEnded, !replacement.isEmpty, let next = self.engine.queue.nextOnEnd {
                    self.engine.seek(to: next)
                    self.engine.play()
                }
                if let notice { self.announce(notice) }
                self.autoplay?.check()
            }
        }
    }

    /// Saves the active session's current override percentage as the new global Settings default
    /// and clears the session override so the two stay aligned.
    func saveActiveRadioAsDefault() {
        guard let pct = activeRadioEffectivePercent else { return }
        AppSettings.shared.setRadioDiscoveryPercent(pct)
        activeRadio?.overridePercent = nil
        announce("Saved \(pct)% as default radio discovery")
    }

    /// Applies the current global Settings default immediately to the active radio session.
    func applyGlobalRadioDefaultNow() {
        guard activeRadio != nil else { return }
        let def = AppSettings.shared.player.radioDiscoveryPercent
        retuneActiveRadio(to: def, clearOverride: true)
    }

    /// Plays the live station at `start` among the stations of the list it was tapped in, each
    /// by its radio id: the whole list is queued, in its order and never shuffled, so Back and
    /// Next step through it.
    func playStations(_ ids: [String], from start: Int) {
        if ids.indices.contains(start), ConnectBridge.stationThere(ids[start]) { return }
        playStationsHere(ids, from: start)
    }

    /// The same, always on this phone.
    func playStationsHere(_ ids: [String], from start: Int) {
        let songs = ids.compactMap(radioSong)
        guard !songs.isEmpty else { return }
        clearRadioSession()
        Task {
            let found = await playable.items(songs, source: .played(nil))
            let items = found.compactMap { $0 }
            guard !items.isEmpty else { return }
            load(items, startIndex: chosenStart(found, min(max(start, 0), songs.count - 1)), shuffled: false)
        }
    }

    /// Plays the station tapped (`tapped` is its place in `stations`) among the stations of the
    /// list it was tapped in, each stream once, in the list's order.
    func playStations(_ stations: [(stream: String, id: String)], tapped: Int) {
        let lineup = lineupOf(stations, tapped: tapped, stream: { $0.stream }, id: { $0.id })
        playStations(lineup.ids, from: lineup.index)
    }

    /// Resolves and loads the live station lineup before returning, answering how many stations loaded.
    @discardableResult
    func playStationsNow(_ stations: [(stream: String, id: String)], tapped: Int) async -> Int {
        let lineup = lineupOf(stations, tapped: tapped, stream: { $0.stream }, id: { $0.id })
        let songs = lineup.ids.compactMap(radioSong)
        guard !songs.isEmpty else { return 0 }
        let found = await playable.items(songs, source: .played(nil))
        let items = found.compactMap { $0 }
        guard !items.isEmpty, !Task.isCancelled else { return 0 }
        clearRadioSession()
        load(items, startIndex: chosenStart(found, min(max(lineup.index, 0), songs.count - 1)), shuffled: false)
        await saveQueueAndWait()
        return items.count
    }

    /// Play or pause. With nothing queued, the whole library plays shuffled. Asked while the saved
    /// queue is still coming back, it waits for it.
    func toggle() {
        whenRestored { [weak self] in
            guard let self else { return }
            if self.engine.queue.isEmpty {
                Task { await self.shuffleLibrary() }
            } else if self.engine.playWhenReady && self.engine.state != .ended {
                self.pause()
            } else {
                self.resume()
            }
        }
    }

    /// Plays the queue. Asked while the saved queue is still coming back, it plays once it is.
    /// `byPerson` is false for a start another device or the system asked for (a command, earbuds
    /// coming back, a car connecting); every other Play here is the person's own.
    func resume(byPerson: Bool = true) {
        if byPerson { ConnectBridge.personPlayed(newList: false) }
        whenRestored { [weak self] in
            guard let self, !self.engine.queue.isEmpty else { return }
            self.headset.forgetLoss()
            self.engine.play()
        }
    }

    /// A route the person chose without the strip (Resume from Siri, a widget or a shortcut): a
    /// song loaded here plays at once; with nothing loaded, the music last played on another
    /// device that plays nowhere now is taken here. False when there was nothing to take, so the
    /// caller falls back to its own start; a newer play that took over meanwhile is not that.
    func resumeOrTakeElsewhere() async -> Bool {
        if !engine.queue.isEmpty {
            resume()
            return true
        }
        return await ConnectBridge.systemResume() != SystemResume.none
    }

    /// A queue coming back is paused anyway, so a pause never waits. `byPerson` is false for a
    /// pause another device or Connect itself asked for; the person's own pause ends a Connect
    /// start still loading here.
    func pause(byPerson: Bool = true) {
        if byPerson { ConnectBridge.personPaused() }
        waitingForConnection = false
        clearWebWait()
        headset.forgetLoss()
        engine.pause()
    }

    /// Runs a request now, or once the saved queue is back, in the order asked, so nothing
    /// mistakes a queue still coming back for an empty one.
    private func whenRestored(_ request: @escaping @MainActor () -> Void) {
        if restoring {
            afterRestore.append(request)
        } else {
            request()
        }
    }

    /// Nothing playing and nothing queued, as after signing out.
    func stop() {
        ConnectBridge.personPaused()
        waitingForConnection = false
        clearWebWait()
        stopPlaybackReports()
        tracker.flush()
        sleepTimer.cancel()
        engine.clear()
        syncOpenedFileAccess()
        clearRadioSession()
        publishQueue()
        publishPosition()
        nowPlaying.publish()
    }

    /// Close, from the lock screen: the queue is kept, the timer goes, the music stops and the
    /// lock screen lets go of it.
    func close() {
        waitingForConnection = false
        clearWebWait()
        saveQueue()
        sleepTimer.cancel()
        engine.pause()
        engine.output.stopNow()
        nowPlaying.clear()
        onClose?()
    }

    /// Next always moves on, even when repeating one song. On a live station it is the next
    /// station of its list, and nothing at the last one.
    func next() { step(forward: true, byPerson: true) }

    /// Back to the start of the song, or to the one before when the song has barely begun. On a
    /// live station it is the station before in its list, and nothing at the first one.
    func previous() { step(forward: false, byPerson: true) }

    /// Next or previous; `byPerson` is false when another device asked for it.
    func step(forward: Bool, byPerson: Bool) {
        whenRestored { [weak self] in
            guard let self else { return }
            if let lineup = self.lineup {
                if let station = forward ? lineup.next : lineup.previous { self.jump(to: station, byPerson: byPerson) }
                return
            }
            if forward { self.engine.next() } else { self.engine.previous() }
        }
    }

    /// Plays the song at a queue position. Started from a pause by the person, it is their play.
    func jump(to position: Int, byPerson: Bool = true) {
        guard engine.queue.items.indices.contains(position) else { return }
        if byPerson && !engine.playWhenReady { ConnectBridge.personPlayed(newList: false) }
        engine.seek(to: position)
        if !engine.playWhenReady { engine.play() }
    }

    /// Plays the queue entry with this key.
    func jump(toKey key: String, byPerson: Bool = true) {
        guard let slot = (upNextSlots + playedSlots).first(where: { $0.key == key }) else { return }
        jump(to: slot.index, byPerson: byPerson)
    }

    /// Moves to `seconds` into the song. A live station cannot be moved through.
    func seek(to seconds: TimeInterval) {
        guard currentItem?.isRadioStation != true else { return }
        elapsed = max(0, seconds)
        tickedAt = Date()
        engine.seek(toMs: Int(max(0, seconds) * 1000))
        timeEvents += 1
        nowPlaying.publish()
    }

    func cycleRepeat() {
        setRepeat(repeatMode.cycled)
    }

    func setRepeat(_ mode: RepeatMode) {
        whenRestored { [weak self] in
            guard let self else { return }
            self.engine.repeatMode = mode
            self.repeatMode = mode
            self.autoplay?.check()
        }
    }

    /// Sets repeat mode and awaits queue disk settlement for background Shortcuts.
    func setRepeatNow(_ mode: RepeatMode) async {
        engine.repeatMode = mode
        repeatMode = mode
        autoplay?.check()
        await saveQueueAndWait()
    }

    /// Shuffle changes the play order only; the queue keeps its order.
    func toggleShuffle() {
        whenRestored { [weak self] in
            guard let self else { return }
            self.engine.shuffle = !self.engine.shuffle
            self.shuffled = self.engine.shuffle
            self.autoplay?.check()
        }
    }

    /// Sets shuffle explicitly to `on` once the queue is restored.
    func setShuffle(_ on: Bool) {
        whenRestored { [weak self] in
            guard let self else { return }
            self.engine.shuffle = on
            self.shuffled = on
            self.autoplay?.check()
        }
    }

    /// Sets shuffle explicitly and awaits queue disk settlement for background Shortcuts.
    func setShuffleNow(_ on: Bool) async {
        engine.shuffle = on
        shuffled = on
        autoplay?.check()
        await saveQueueAndWait()
    }

    func setSpeed(_ value: Float) {
        AppSettings.shared.setSpeed(value)
    }

    func setKeepsPitch(_ on: Bool) {
        AppSettings.shared.setKeepPitch(on)
    }

    func setPitchSemitones(_ value: Int) {
        AppSettings.shared.setPitchSemitones(value)
    }

    // MARK: The sleep timer

    func setSleep(_ timer: SleepTimer?) {
        switch timer {
        case nil: sleepTimer.cancel()
        case .at(let date): sleepTimer.start(minutes: max(1, Int((date.timeIntervalSinceNow / 60).rounded(.up))))
        case .afterSongs(let count): sleepTimer.startAfterSongs(count)
        }
    }

    func startSleep(minutes: Int) { sleepTimer.start(minutes: minutes) }
    func sleepAtEndOfSong() { sleepTimer.startEndOfSong() }
    func extendSleep(minutes: Int) { sleepTimer.extend(minutes: minutes) }
    func sleepAfterSongs(_ count: Int) { sleepTimer.startAfterSongs(count) }
    func sleepAfter(key: String, title: String) { sleepTimer.startAfter(key: key, title: title) }
    func cancelSleep() { sleepTimer.cancel() }

    // MARK: The queue

    /// "Play next": right after the song on now, in the queue and in the play order. With nothing
    /// queued, the songs wait there, paused.
    func playNext(_ songs: [Song]) {
        if ConnectBridge.queueThere(songs, next: true) { return }
        Task {
            let items = await playable.items(songs, source: .you).compactMap { $0 }
            whenRestored { self.engine.addNext(items) }
        }
    }

    /// Resolves and queues `songs` next before returning, answering how many were queued.
    @discardableResult
    func playNextNow(_ songs: [Song]) async -> Int {
        let items = await playable.items(songs, source: .you).compactMap { $0 }
        guard !items.isEmpty else { return 0 }
        engine.addNext(items)
        await saveQueueAndWait()
        return items.count
    }

    /// "Add to queue": at the end, before any Autoplay songs still to come. With nothing queued,
    /// the songs wait there, paused.
    func append(_ songs: [Song]) {
        if ConnectBridge.queueThere(songs, next: false) { return }
        Task {
            let items = await playable.items(songs, source: .you).compactMap { $0 }
            whenRestored { self.engine.add(items) }
        }
    }

    /// Resolves and appends `songs` to the queue before returning, answering how many were queued.
    @discardableResult
    func appendNow(_ songs: [Song]) async -> Int {
        let items = await playable.items(songs, source: .you).compactMap { $0 }
        guard !items.isEmpty else { return 0 }
        engine.add(items)
        await saveQueueAndWait()
        return items.count
    }

    /// Songs of the list playing that reached it while it played (an album's songs found online),
    /// put in right after the entry on now or still to come that plays `trackId`, as the list's own
    /// (`source`): there in the queue and, shuffled, there in the play order too. Nothing goes in
    /// once that song has played or left the queue.
    func insertFromList(_ songs: [Song], after trackId: String, source: QueueSource) {
        guard !songs.isEmpty else { return }
        Task { [weak self] in
            guard let self else { return }
            let items = await self.playable.items(songs, source: source).compactMap { $0 }
            guard !items.isEmpty else { return }
            self.whenRestored { [weak self] in
                guard let self else { return }
                let queue = self.engine.queue
                let live = [queue.current] + queue.upcoming()
                guard let at = live.first(where: { queue.items.indices.contains($0) && queue.items[$0].trackId == trackId }) else { return }
                _ = self.engine.add(items, at: at + 1)
            }
        }
    }

    /// Play next with an undo: undo finds the run of those songs nearest where they went in and
    /// takes it out. It hands on how many songs went in (songs that cannot play are left out).
    func playNextUndoable(_ songs: [Song], inserted: @escaping (_ count: Int, _ undo: @escaping () -> Void) -> Void) {
        if ConnectBridge.queueThere(songs, next: true) { return }
        Task { [weak self] in
            guard let self else { return }
            let items = await self.playable.items(songs, source: .you).compactMap { $0 }
            guard !items.isEmpty else { return }
            self.whenRestored { [weak self] in self?.putNextUndoable(items, inserted: inserted) }
        }
    }

    private func putNextUndoable(_ items: [QueueItem], inserted: @escaping (_ count: Int, _ undo: @escaping () -> Void) -> Void) {
        // Where the songs go in the list, which is where undo looks first.
        let near = min(engine.queue.current + 1, engine.queue.count)
        engine.addNext(items)
        let ids = items.map(\.trackId)
        inserted(items.count) { [weak self] in
            guard let self else { return }
            if let first = findInserted(self.engine.queue.trackIds, ids, insertedAt: near) {
                self.engine.remove(from: first, to: first + ids.count)
            }
        }
    }

    /// Add to queue with an undo: the songs go at the end, before any Autoplay songs still to come,
    /// and undo finds the run of those songs nearest there and takes it out. It hands on how many
    /// songs went in (songs that cannot play are left out).
    func appendUndoable(_ songs: [Song], inserted: @escaping (_ count: Int, _ undo: @escaping () -> Void) -> Void) {
        if ConnectBridge.queueThere(songs, next: false) { return }
        Task { [weak self] in
            guard let self else { return }
            let items = await self.playable.items(songs, source: .you).compactMap { $0 }
            guard !items.isEmpty else { return }
            self.whenRestored { [weak self] in self?.putLastUndoable(items, inserted: inserted) }
        }
    }

    private func putLastUndoable(_ items: [QueueItem], inserted: @escaping (_ count: Int, _ undo: @escaping () -> Void) -> Void) {
        // Where the songs go, which is where undo looks first.
        let queue = engine.queue
        let near = ownSongsAt(queue.count, upcoming: queue.upcoming(), autoplay: queue.items.map { $0.source == .autoplay })
        engine.add(items)
        let ids = items.map(\.trackId)
        inserted(items.count) { [weak self] in
            guard let self else { return }
            if let first = findInserted(self.engine.queue.trackIds, ids, insertedAt: near) {
                self.engine.remove(from: first, to: first + ids.count)
            }
        }
    }

    @discardableResult
    func addAutoplay(_ items: [QueueItem]) -> Int {
        engine.add(items, at: nil, trimPlayed: true)
    }

    /// More of a station's songs, at the end of the queue.
    @discardableResult
    func addStationSongs(_ items: [QueueItem]) -> Int {
        engine.add(items, at: nil, trimPlayed: true)
    }

    /// Whether a station in the queue is being kept going, so Autoplay leaves it alone.
    var stationKeepsGoing: Bool { stationRefill?.keepsGoing ?? false }

    /// Takes out songs of the up-next list, by their place in it (after the song on now).
    func remove(at offsets: IndexSet) {
        let slots = Array(upNextSlots.dropFirst())
        let positions = offsets.compactMap { slots.indices.contains($0) ? slots[$0].index : nil }
            .filter { $0 != engine.queue.current }.sorted(by: >)
        guard !positions.isEmpty else { return }
        engine.removeRuns(positions.map { $0...$0 })
    }

    /// Moves songs of the up-next list, by their place in it.
    func move(from source: IndexSet, to destination: Int) {
        let slots = Array(upNextSlots.dropFirst())
        guard let from = source.first, slots.indices.contains(from) else { return }
        let fromIndex = slots[from].index
        let target = destination > from ? destination - 1 : destination
        guard slots.indices.contains(target) else { return }
        engine.move(from: fromIndex, to: fromIndex + 1, newIndex: slots[target].index)
    }

    /// Moves a song from one queue position to another.
    func moveInQueue(from: Int, to: Int) {
        engine.move(from: from, to: from + 1, newIndex: to)
    }

    /// Takes one song out by its key; the answer puts it back.
    @discardableResult
    func removeEntry(_ key: String) -> QueueUndo? {
        var undo: QueueUndo?
        engine.edit { undo = $0.removeEntry(key); return undo?.ended ?? false }
        return undo
    }

    /// Songs not yet played go; the one playing stays.
    @discardableResult
    func clearUpcoming() -> QueueUndo? {
        clearRadioSession()
        var undo: QueueUndo?
        engine.edit { undo = $0.clearAllButCurrent(); return undo?.ended ?? false }
        return undo
    }

    /// Clears the entire queue (ending any live radio session) and awaits disk settlement.
    func clearQueueNow() async {
        clearRadioSession()
        engine.clear()
        await saveQueueAndWait()
    }

    @discardableResult
    func removePlayed() -> QueueUndo? {
        var undo: QueueUndo?
        engine.edit { undo = $0.removePlayed(); return undo?.ended ?? false }
        return undo
    }

    /// Takes these songs out wherever they are, as when their files are about to go.
    @discardableResult
    func removeSongs(_ trackIds: Set<String>) -> QueueUndo? {
        var undo: QueueUndo?
        engine.edit { undo = $0.removeSongs(trackIds); return undo?.ended ?? false }
        return undo
    }

    /// Moves a song already queued to play next.
    func playEntryNext(_ key: String) {
        engine.edit { _ = $0.playEntryNext(key); return false }
    }

    /// Puts an edit back; false when the queue changed some other way since.
    @discardableResult
    func undo(_ undo: QueueUndo) -> Bool {
        var done = false
        engine.edit { done = $0.undo(undo); return false }
        return done
    }

    /// The queue as it is, to put back with Undo.
    var snapshot: QueueSnapshot { QueueSnapshot(songs: queue, index: index, items: engine.queue.items, order: engine.queue.order) }

    struct QueueSnapshot {
        let songs: [Song]
        let index: Int
        var items: [QueueItem] = []
        var order: [Int] = []
    }

    /// Puts back songs taken out since the snapshot, where they were.
    func restore(_ snapshot: QueueSnapshot) {
        guard !snapshot.items.isEmpty else { return }
        undo(QueueUndo(items: snapshot.items, order: snapshot.order, kept: engine.queue.items.map { $0.entryId ?? "" }))
    }

    /// Where the song is at a moment between reads, for anything that moves smoothly (lyrics).
    func position(at date: Date) -> TimeInterval {
        guard isPlaying, !isWaiting else { return elapsed }
        let advanced = elapsed + date.timeIntervalSince(tickedAt) * Double(engine.pace.speed)
        return duration > 0 ? min(advanced, duration) : advanced
    }

    // MARK: The lock screen's heart and download

    func likeFromOutside() {
        guard let item = engine.currentItem, !item.isFind, let data else { return }
        data.likes.toggle(item.trackId)
        nowPlaying.updateHeart(item)
    }

    func downloadFromOutside() {
        Task { _ = await downloadFromOutsideNow() }
    }

    /// Asks the server to download the current outside track and returns the server outcome.
    func downloadFromOutsideNow() async -> DownloadAskResult? {
        guard let item = engine.currentItem, item.isFind, let data else { return nil }
        let song = songOf(item)
        let result = await data.downloads.addOutside(serverSong(song, item))
        nowPlaying.updateHeart(item)
        return result
    }

    private func serverSong(_ song: Song, _ item: QueueItem) -> Song {
        var server = song
        server.id = isFind(item.trackId) ? String(item.trackId.dropFirst(findPrefix.count)) : (parseStreamUri(item.uri)?.serverId ?? song.id)
        server.isExternal = true
        return server
    }

    // MARK: The queue the server keeps

    /// The strip's Resume for the queue saved on the server: it loads at its song and place and
    /// plays, as the person's own start.
    func takeSavedQueue(_ saved: SavedQueueOffer) async {
        guard let taken = await serverQueue.take(saved) else {
            announce(OctoStrings.shared.current.get("connect.err_songs_not_on_server"))
            return
        }
        let mode = session.outsideMusic
        let read = await playable.items(ids: taken.trackIds, source: .played(nil))
        let found = read.map { item in item.flatMap { keepsInQueue(isFind: $0.isFind, mode: mode) ? $0 : nil } }
        let modeNotice = queueModeNotice(read.compactMap { $0 }.count - found.compactMap { $0 }.count)
        if let modeNotice { announce(modeNotice) }
        let items = found.compactMap { $0 }
        guard !items.isEmpty else {
            if modeNotice == nil { announce(OctoStrings.shared.current.get("connect.err_songs_not_on_server")) }
            return
        }
        ConnectBridge.personPlayed(newList: true)
        clearRadioSession()
        waitingForConnection = false
        clearWebWait()
        headset.forgetLoss()
        let index = chosenStart(found, min(max(taken.index, 0), taken.trackIds.count - 1))
        engine.setQueue(items, startIndex: index, startMs: taken.positionMs, shuffled: false, play: true)
    }

    func setQueueSync(_ on: Bool) {
        serverQueue.setEnabled(on)
    }

    /// A pause the server asked for (another device has the music now): no queue is saved for it.
    func pauseQuietly() {
        if engine.playWhenReady { serverQueue.skipNextPauseSave() }
        pause(byPerson: false)
    }

    /// Saves the queue on the server once, now, as this phone's, as after a move brought it here.
    func saveQueueToServerNow() {
        serverQueue.saveNow(queueSnapshot(), items: engine.queue.items)
    }

    /// A move here that never sounded in its time, or that the strip gave up on: it stops, and
    /// the queue it was loading goes; nothing else changes, and nothing is saved for it.
    func stopConnectStart() {
        if engine.playWhenReady { serverQueue.skipNextPauseSave() }
        waitingForConnection = false
        clearWebWait()
        engine.pause()
        engine.clear()
        clearRadioSession()
        publishQueue()
        publishPosition()
        nowPlaying.publish()
    }

    func startSleep(forMs ms: Int) { sleepTimer.start(forMs: ms) }

    /// Each song's id on the server in use, nil for a song only on this phone.
    func serverIds(for songs: [Song]) async -> [String?] {
        guard let server = session.inUse else { return songs.map { _ in nil } }
        let found = await playable.items(songs, source: .played(nil))
        let ids = await serverQueue.serverIdsOf(server.sourceId, found.compactMap { $0 })
        return found.map { $0.flatMap { ids[$0.trackId] } }
    }

    /// The lock screen shows what plays again, here or on the device being controlled.
    func publishNowPlaying() { nowPlaying.publish() }

    /// Plays songs another device sent, from `start` at `startMs`, playing or paused, with its
    /// shuffle and repeat. Answers how many could play; nothing changes here when the start is no
    /// longer wanted once the songs are looked up (a newer start, or its time ran out).
    @discardableResult
    func playFromConnect(_ songs: [Song], start: Int, startMs: Int, play: Bool, shuffle: Bool?, repeatMode: RepeatMode?,
                         stillWanted: @escaping @MainActor () -> Bool) async -> Int {
        guard !songs.isEmpty else { return 0 }
        let found = await playable.items(songs, source: .played(nil))
        let items = found.compactMap { $0 }
        guard !items.isEmpty, stillWanted() else { return 0 }
        clearRadioSession()
        radioSeed = nil
        waitingForConnection = false
        clearWebWait()
        headset.forgetLoss()
        engine.setQueue(items, startIndex: chosenStart(found, min(max(start, 0), songs.count - 1)), startMs: max(0, startMs), shuffled: false,
                        play: play)
        if let shuffle { setShuffle(shuffle) }
        if let repeatMode { setRepeat(repeatMode) }
        return items.count
    }

    /// Plays a station another device sent, alone, as that device's start and never the person's;
    /// nothing changes here when the start is no longer wanted once the station is looked up.
    func playStationFromConnect(_ id: String, stillWanted: @escaping @MainActor () -> Bool) async -> Bool {
        guard let song = radioSong(id) else { return false }
        let items = await playable.items([song], source: .played(nil)).compactMap { $0 }
        guard !items.isEmpty, stillWanted() else { return false }
        clearRadioSession()
        radioSeed = nil
        waitingForConnection = false
        clearWebWait()
        headset.forgetLoss()
        engine.setQueue(items, startIndex: 0, shuffled: false, play: true)
        return true
    }

    /// Why the song now current failed to play, while it is still the current one.
    var currentFailure: String? {
        guard let failure = lastFailure, failure.entryId == engine.currentItem?.entryId else { return nil }
        return failure.words
    }

    /// Puts the songs another device sent around the one at `around`, which `playFromConnect`
    /// started alone, then its shuffle. Nothing when another song plays by then.
    func fillFromConnect(_ songs: [Song], around start: Int, shuffle: Bool?, stillWanted: @escaping @MainActor () -> Bool) async {
        let current = { [engine] in engine.currentItem.map { $0.entryId ?? $0.trackId } }
        guard songs.indices.contains(start), let playing = current() else { return }
        let before = Array(songs[..<start])
        let after = Array(songs[(start + 1)...])
        let found = await playable.items(before + after, source: .played(nil))
        guard current() == playing, stillWanted() else { return }
        let head = found.prefix(before.count).compactMap { $0 }
        let tail = found.dropFirst(before.count).compactMap { $0 }
        if !head.isEmpty { engine.add(head, at: 0) }
        if !tail.isEmpty { engine.add(tail) }
        if let shuffle { setShuffle(shuffle) }
    }

    // MARK: What the engine says

    private func wireEngine() {
        engine.onSongChange = { [weak self] reason in self?.songChanged(reason) }
        engine.onIsPlayingChange = { [weak self] playing in self?.isPlayingChanged(playing) }
        engine.onPlayWhenReadyChange = { [weak self] playWhenReady, endOfSong in
            guard let self else { return }
            if playWhenReady {
                self.waitingForConnection = false
                self.clearWebWait()
            }
            // Any pause or playing again forgets when the output went away; a pause because it
            // went away notes the time again after this.
            self.headset.forgetLoss()
            self.sleepTimer.playWhenReadyChanged(playWhenReady, endOfSong: endOfSong)
            if !playWhenReady {
                self.saveQueue()
                self.serverQueue.paused(self.queueSnapshot(), items: self.engine.queue.items)
                self.engine.silentWaitSeconds = self.headset.silentWaitSeconds
            }
            self.publishState()
            // The lock screen's Play or Stop follows at once, a station still connecting too.
            self.nowPlaying.publish()
            self.autoplay?.check()
        }
        engine.onQueueChange = { [weak self] in self?.queueChanged() }
        engine.onFailure = { [weak self] item, error in self?.failed(item, error) }
        engine.onStateChange = { [weak self] state in
            guard let self else { return }
            if state == .ready {
                self.failuresInARow = 0
                self.lastFailure = nil
                self.waitingForConnection = false
                self.clearWebWait()
            }
            if state == .ended { self.stopPlaybackReports() }
            self.publishState()
            self.autoplay?.check()
        }
        engine.onSeek = { [weak self] ms in
            self?.reportPlaybackSeek(positionMs: Int64(max(0, ms)))
        }
        engine.onLengthFound = { [weak self] item, measured in
            guard let self else { return }
            if let findLengths = self.findLengths {
                let trackId = item.trackId, listed = Int64(item.durationMs)
                Task { try? await findLengths.learn(trackId, listedMs: listed, playerMs: Int64(measured)) }
            } else {
                _ = self.lengths.learn(item.trackId, listedMs: item.durationMs, playerMs: measured)
            }
            self.tracker.lengthFound(item.trackId, length: playingLengthMs(listedMs: self.lengths.lengthMs(item.trackId, listedMs: item.durationMs),
                                                                           playerMs: measured))
            self.publishPosition()
            self.publishQuality()
        }
    }

    private func songChanged(_ reason: SongChange) {
        waitingForConnection = false
        clearWebWait()
        timeEvents += 1
        publishQueue()
        publishPosition()
        publishQuality()
        sleepTimer.songChanged(reason)
        let item = engine.currentItem
        reportPlaybackSongChanged(item, reason: reason)
        tracker.moved(item?.trackId, length: item.map { lengths.lengthMs($0.trackId, listedMs: $0.durationMs) } ?? 0)
        saveQueue()
        serverQueue.changed(queueSnapshot(), items: engine.queue.items)
        stationRefill?.check()
        autoplay?.check()
        lookUpLiveSong()
        nowPlaying.publish()
        updatePrefetch()
        ensureTicking()
        // A song given another version while it played loses its saved copies once it stops.
        Task { await settleVersionDrops(opening: nil) }
    }

    /// Asks Octo once for the song the live station on now has on air.
    private func lookUpLiveSong() {
        guard let live, live.onAir.named else { return }
        LiveLookup.shared.start(live.onAir, session: session)
    }

    private func isPlayingChanged(_ playing: Bool) {
        isPlaying = playing
        timeEvents += 1
        serverQueue.played(playing)
        tracker.playingChanged(playing)
        reportPlaybackIsPlayingChanged(playing)
        // Saved whenever the music stops being heard: a pause, the queue playing out, a stall.
        if !playing { saveQueue() }
        publishState()
        publishPosition()
        nowPlaying.publish()
        autoplay?.check()
        updatePrefetch()
        ensureTicking()
    }

    /// Hands fetching ahead what comes next: the queue in play order, repeat, and whether music plays.
    private func updatePrefetch() {
        guard let prefetcher = data?.prefetcher else { return }
        let state = engine.queue
        let repeatMode: PrefetchRepeat = switch state.repeatMode {
        case .off: .off
        case .one: .one
        case .all: .all
        }
        prefetcher.update(PrefetchQueue(entries: state.items.map { PrefetchEntry(trackId: $0.trackId, uri: $0.uri) },
                                        playOrder: state.playOrder(), current: state.current, repeatMode: repeatMode,
                                        playing: engine.isPlaying))
    }

    private func queueChanged() {
        publishQueue()
        sleepTimer.queueChanged()
        saveSoon?.cancel()
        saveSoon = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(500))
            guard !Task.isCancelled else { return }
            self?.saveQueue()
        }
        serverQueue.changed(queueSnapshot(), items: engine.queue.items)
        stationRefill?.check()
        autoplay?.check()
        nowPlaying.publish()
        updatePrefetch()
        syncOpenedFileAccess()
    }

    /// A song that fails while music should play is skipped with one line; once as many songs
    /// have failed in a row as the queue holds, or nothing is next, it stops. The count starts
    /// over only when a song becomes ready. A live station that fails stops there with its line,
    /// never moving on to the next station by itself. A library song whose file on the phone
    /// would not play first plays from its other copy, such as the server's, in its place.
    private func failed(_ item: QueueItem, _ error: PlayError) {
        // The server began sending another file for the playing song: it opens again from where
        // it is, once for each time it is in the queue.
        if error.code == .sourceChanged, let entry = item.entryId, entry == engine.currentItem?.entryId, reopenedEntry != entry {
            reopenedEntry = entry
            engine.reopenCurrent()
            return
        }
        guard engine.playWhenReady else { return }
        playbackLog.notice("playback failed: \(error.detail, privacy: .public)")
        if data != nil, let entry = item.entryId,
           triesAnotherCopy(trackId: item.trackId, uri: item.uri, isFind: item.isFind, code: error.code) {
            PlayableItems.unplayableCopies.insert(item.uri)
            Task { await playOtherCopy(item, entry: entry, error) }
            return
        }
        if case .waitWeb(let seconds) = playbackErrorAction(error, online: OnlineWatch.shared.online) {
            waitForWeb(item, seconds: seconds)
            return
        }
        if playbackErrorAction(error, online: OnlineWatch.shared.online) == .waitOffline {
            waitingForConnection = true
            announce(waitingForConnectionText)
            engine.pause()
            return
        }
        skip(item, error)
    }

    /// Too many songs from the web at once: the song pauses in place and says how long, then
    /// plays again after the server's wait. Pausing, playing or another song meanwhile ends the
    /// wait, as it ends a wait for the connection.
    private func waitForWeb(_ item: QueueItem, seconds: Int) {
        waitingForConnection = false
        clearWebWait()
        waitingForWeb = true
        announce(webWaitLine(seconds))
        engine.pause()
        let entry = item.entryId
        let task = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(for: .seconds(seconds))
            } catch {
                return
            }
            guard !Task.isCancelled, let self, self.waitingForWeb, self.engine.queue.currentItem?.entryId == entry else { return }
            self.clearWebWait()
            self.engine.play()
        }
        webWaitTask.withLock { $0 = task }
    }

    /// Plays the song at its place from another of its copies, chosen again now that its phone
    /// file is passed over; with no other copy it is skipped. Nothing changes when the listener
    /// moved on meanwhile.
    private func playOtherCopy(_ item: QueueItem, entry: String, _ error: PlayError) async {
        let other = await playable.items(ids: [item.trackId], source: item.source).first ?? nil
        guard engine.playWhenReady, engine.queue.currentItem?.entryId == entry, let at = engine.queue.position(ofEntry: entry) else { return }
        guard let other, other.uri != item.uri else { return skip(item, error) }
        playbackLog.notice("playing \(item.title, privacy: .public) from another copy")
        engine.update(at: at) { $0 = other.withSource(item.source) }
        engine.seek(to: at)
        // A sound device that stopped meanwhile is asked again, as a skip does.
        if !engine.output.isRunning { engine.play() }
    }

    private func skip(_ item: QueueItem, _ error: PlayError) {
        let why = item.isRadioStation ? stationFailureWords(error) : playFailureOf(error, outside: item.isFind).words
        let title = item.title.trimmingCharacters(in: .whitespaces).isEmpty ? "a song" : item.title
        if let entry = item.entryId { lastFailure = (entry, why) }
        failuresInARow += 1
        if item.isRadioStation || failuresInARow >= engine.queue.count || engine.queue.nextForSkip == nil {
            announce(stoppedLine(title, why))
            engine.pause()
        } else {
            announce(skippedLine(title, why))
            engine.next()
            // A sound device that would not start is asked again for the next song.
            if !engine.output.isRunning { engine.play() }
        }
    }

    // MARK: Plays

    /// A song is heard for the first time: now playing, on the server and ListenBrainz.
    private func announceNowPlaying(_ trackId: String) {
        guard let item = engine.queue.items.first(where: { $0.trackId == trackId }) else { return }
        if isRadio(trackId) { return }
        if let data {
            data.plays.started(trackId)
            // A file opened from another app goes to ListenBrainz by its title and artist alone.
            if isOpenedFile(trackId) { ListenBrainzSync.shared.nowPlaying(openedFileSong(item)) }
            return
        }
        Task {
            guard ServerSyncChoices().reportPlays else { return }
            if let serverId = parseStreamUri(item.uri)?.serverId, let client = session.client {
                try? await client.scrobble(serverId, submission: false, at: Date())
            }
        }
    }

    /// A song was heard enough to count: kept on the phone at once (an opened file under its own
    /// id, which no library song has), noted for the server in use now and sent there, and sent to
    /// ListenBrainz. Noted at once, so a play counted as a server switch begins still counts for
    /// the server it played from.
    private func recordPlay(_ trackId: String, startedAt: Int, heardMs: Int, durationMs: Int) {
        guard countsAsPlay(playedMs: heardMs, durationMs: durationMs), !isRadio(trackId) else { return }
        let item = engine.queue.items.first { $0.trackId == trackId }
        if let data {
            data.plays.record(trackId, startedAt: Int64(startedAt), playedMs: Int64(heardMs), durationMs: Int64(durationMs))
            if isOpenedFile(trackId), let item {
                ListenBrainzSync.shared.played(openedFileSong(item), startedAt: Date(timeIntervalSince1970: Double(startedAt) / 1000))
            }
            return
        }
        guard ServerSyncChoices().reportPlays, let item, let serverId = parseStreamUri(item.uri)?.serverId, let server = session.inUse else { return }
        Task {
            try? await server.client.scrobble(serverId, submission: true, at: Date(timeIntervalSince1970: Double(startedAt) / 1000))
        }
    }

    /// An opened file as ListenBrainz hears of it: its title and artist, and nothing else, never
    /// reaching the server.
    private func openedFileSong(_ item: QueueItem) -> PlayedSong {
        // The file's own title and artist, not the name shown for a file without them, so one
        // without them is not sent.
        let file = openedFileOf(item.trackId)
        return PlayedSong(file?.title ?? "", file?.artist ?? "", "",
                          durationMs: Int64(lengths.lengthMs(item.trackId, listedMs: item.durationMs)), trackNumber: nil, reachesServer: false)
    }

    // MARK: What the screens show

    private func publishQueue() {
        let queueState = engine.queue
        items = queueState.items
        // Each song shows the length of its sound once playing found its listing wrong.
        queue = queueState.items.map { lengths.applyTo(songOf($0)) }
        index = queueState.current
        repeatMode = queueState.repeatMode
        shuffled = queueState.shuffle
        upNextSlots = queueState.upNext()
        playedSlots = queueState.played()
        let soon = ([current].compactMap { $0 } + upNext.prefix(2))
        Covers.shared.coming(soon.compactMap { song in song.coverArt.map { (reference: $0, online: song.isExternal) } },
                             client: session.client)
    }

    private func publishState() {
        isPlaying = engine.isPlaying
        isWaiting = engine.playWhenReady && engine.state == .buffering
        wantsToPlay = engine.playWhenReady && engine.state != .ended
    }

    private func publishPosition() {
        guard let item = engine.currentItem else {
            elapsed = 0
            duration = 0
            return
        }
        let position = engine.positionMs
        let listed = lengths.lengthMs(item.trackId, listedMs: item.durationMs)
        elapsed = Double(position) / 1000
        duration = Double(playingLengthMs(listedMs: listed, playerMs: engine.measuredMs, positionMs: position)) / 1000
        tickedAt = Date()
    }

    /// The badge: what the deck opened once the song is open, the listed file type before then.
    private func publishQuality() {
        guard let item = engine.currentItem else {
            quality = nil
            return
        }
        let found = engine.playingQuality
        // The phone's output rate, when the song is resampled to play.
        let now = audioQuality(codecMime: found?.codecMime, fileMime: item.mimeType ?? item.fileMime, bitDepth: found?.bitDepth,
                               sampleRate: found?.sampleRate, bitrate: found?.bitrate)
            .map { $0.playingAt(Int(AVAudioSession.sharedInstance().sampleRate)) }
        if now != quality { quality = now }
    }

    /// Reads the position four times a second while there is a song, and saves the queue every
    /// 15 seconds while it plays.
    private func ensureTicking() {
        guard ticker == nil else { return }
        let timer = Timer(timeInterval: 0.25, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        RunLoop.main.add(timer, forMode: .common)
        ticker = timer
    }

    /// While it plays with Octo Connect not online, the queue goes to the server at least each minute.
    private func floorSave() {
        guard serverQueue.floorDue(playing: engine.isPlaying) else { return }
        serverQueue.saveNow(queueSnapshot(), items: engine.queue.items)
    }

    private func tick() {
        publishPosition()
        if isPlaying && playbackReports.current != nil {
            lastReportPositionMs = Int64(max(0, engine.positionMs))
        }
        publishState()
        // The badge follows the deck: what opened once it opens, and the output's rate.
        publishQuality()
        ticks += 1
        if isPlaying && ticks % 60 == 0 { saveQueue() }
        if isPlaying && ticks % 5 == 0 { floorSave() }
        if ticks % 4 == 0 { nowPlaying.publish() }
        if !isPlaying && !engine.playWhenReady {
            ticker?.invalidate()
            ticker = nil
        }
    }

    // MARK: Settings

    /// Acts on the settings and keeps acting on them as they change.
    private func followSettings() {
        applySettings()
        withObservationTracking {
            _ = AppSettings.shared.player
            _ = AppSettings.shared.stream
            _ = session.inUse?.account
            _ = session.profile
            _ = session.outsideMusic
        } onChange: { [weak self] in
            Task { @MainActor in self?.followSettings() }
        }
    }

    private func applySettings() {
        let prefs = AppSettings.shared.player
        let pace = prefs.pace
        // Speed, pitch and skip silence reach the player only when they change, so a blend is
        // not cut short.
        if pace != lastPace {
            lastPace = pace
            engine.pace = pace
            timeEvents += 1
            reportPlaybackRateChanged(Double(pace.speed))
        }
        if prefs.skipSilence != lastSkipSilence {
            lastSkipSilence = prefs.skipSilence
            engine.skipSilence = prefs.skipSilence
        }
        var suppressAutoplayCheck = false
        let hadLibraryOnly = lastLibraryOnly != nil
        if keepsToLibrary != lastLibraryOnly {
            lastLibraryOnly = keepsToLibrary
            if hadLibraryOnly {
                let hasRadio = activeRadio != nil
                autoplay?.clearDoneFor(recheck: !hasRadio)
                if let session = activeRadio {
                    suppressAutoplayCheck = true
                    let target = effectiveDiscoveryPercent(
                        globalDefaultPercent: prefs.radioDiscoveryPercent,
                        sessionOverridePercent: session.overridePercent,
                        libraryOnly: keepsToLibrary)
                    retuneActiveRadio(to: target, clearOverride: session.overridePercent == nil)
                }
            }
        }
        let hadDiscovery = lastRadioDiscoveryPercent != nil
        if prefs.radioDiscoveryPercent != lastRadioDiscoveryPercent {
            lastRadioDiscoveryPercent = prefs.radioDiscoveryPercent
            if hadDiscovery {
                if let session = activeRadio {
                    suppressAutoplayCheck = true
                    if !keepsToLibrary, session.overridePercent == nil {
                        autoplay?.clearDoneFor(recheck: false)
                        retuneActiveRadio(to: prefs.radioDiscoveryPercent, clearOverride: true)
                    }
                } else {
                    autoplay?.clearDoneFor(recheck: true)
                }
            }
        }
        let mode = session.outsideMusic
        if mode != lastOutsideMusic {
            let before = lastOutsideMusic
            lastOutsideMusic = mode
            if before != nil && !mode.showsOutside { leaveFoundSongs() }
            nowPlaying.updateHeart(engine.currentItem)
        }
        speed = prefs.speed
        keepsPitch = prefs.keepPitch
        semitones = prefs.pitchSemitones
        engine.startAfterMs = AppSettings.shared.stream.startAfter.ms
        engine.automix = prefs.automix
        let targetSilentWait = headset.silentWaitSeconds
        if engine.silentWaitSeconds != targetSilentWait {
            engine.updateSilentWait(seconds: targetSilentWait)
        }
        shared.crossfadeOn.store(prefs.crossfadeMs > 0, ordering: .relaxed)
        let inUse = session.inUse
        let probed = session.active?.isOcto ?? false
        let serverType = session.active?.serverType ?? session.profile?.info.type
        shared.profileSession.withLock {
            $0 = inUse.map {
                ProfileSession.forServer(sourceId: $0.sourceId, probed: probed, serverType: serverType, extensions: $0.extensions,
                                         client: $0.client)
            }
        }
        stationRefill?.check()
        if !suppressAutoplayCheck { autoplay?.check() }
    }

    /// The server turned songs found online off: they leave the queue, and the listener is told how
    /// many.
    private func leaveFoundSongs() {
        let cut = queueAfterMode(engine.queue.items, mode: session.outsideMusic) { $0.isFind }
        guard cut.dropped > 0 else { return }
        removeSongs(Set(cut.left.map(\.trackId)))
        if let notice = cut.notice { announce(notice) }
    }

    // MARK: The queue kept on the phone

    private func queueSnapshot() -> OctoKit.QueueSnapshot {
        let state = engine.queue
        return OctoKit.QueueSnapshot(trackIds: state.trackIds, shuffleOrder: state.order, index: state.current,
                                     positionMs: max(0, engine.positionMs), repeatMode: state.repeatMode.rawValue,
                                     shuffle: state.shuffle, items: state.items)
    }

    /// Saves the queue in use now; never while it is coming back, or while a server switch hands
    /// the queues over.
    func saveQueue() {
        guard !restoring, !holding else { return }
        queueStore.save(queueSnapshot())
    }

    /// Cancels any debounced queue save, writes the queue immediately, and awaits settlement on disk.
    func saveQueueAndWait() async {
        saveSoon?.cancel()
        saveSoon = nil
        guard !restoring, !holding else { return }
        saveQueue()
        await queueStore.settle()
    }

    /// Brings back the queue in use, paused at its song and place, once the library is there.
    /// Requests made meanwhile run after, in order.
    private func restoreSaved() async {
        restoring = true
        defer {
            restoring = false
            let waiting = afterRestore
            afterRestore = []
            for request in waiting { request() }
        }
        if let data {
            let deadline = Date().addingTimeInterval(5)
            while data.library.ready == nil && Date() < deadline { try? await Task.sleep(for: .milliseconds(100)) }
        }
        guard let saved = await queueStore.load(), !saved.trackIds.isEmpty else {
            publishQueue()
            return
        }
        let resolved = await playable.items(ids: saved.trackIds, source: .none)
        let savedItems = saved.items ?? []
        var items: [QueueItem?] = []
        let mode = session.outsideMusic
        var leftForMode = 0
        // Songs gone from the library are left out.
        for (position, id) in saved.trackIds.enumerated() {
            let old = savedItems.indices.contains(position) && savedItems[position].trackId == id ? savedItems[position] : nil
            if var fresh = resolved[position], keepsInQueue(isFind: fresh.isFind, mode: mode) {
                // Each song keeps where it came from; entries are given again as they go in.
                if let old { fresh.source = old.source }
                items.append(fresh)
            } else {
                if resolved[position] != nil { leftForMode += 1 }
                items.append(nil)
            }
        }
        if let notice = queueModeNotice(leftForMode) { announce(notice) }
        let found = items.map { $0 != nil }
        let point = restorePoint(found, savedIndex: saved.index, positionMs: saved.positionMs)
        let order = restoredShuffle(saved.shuffleOrder, found)
        let kept = items.compactMap { $0 }
        // Something started playing while the saved queue was read: that one stays.
        guard engine.queue.isEmpty else { return }
        guard !kept.isEmpty else {
            publishQueue()
            return
        }
        // Bringing the queue back is not a change for the server's copy of it.
        serverQueue.restored(OctoKit.QueueSnapshot(trackIds: kept.map(\.trackId), shuffleOrder: order ?? [], index: point.index,
                                                   positionMs: point.positionMs, repeatMode: saved.repeatMode, shuffle: saved.shuffle),
                             items: kept)
        engine.restoreQueue(kept, order: order, index: point.index, positionMs: point.positionMs,
                            repeatMode: RepeatMode(rawValue: saved.repeatMode) ?? .off, shuffle: saved.shuffle)
        publishQueue()
        publishPosition()
        nowPlaying.publish()
    }

    // MARK: The app

    private func listenForApp() {
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                self.saveQueue()
                self.serverQueue.leavingApp(self.queueSnapshot(), items: self.engine.queue.items)
            }
        })
        observers.append(center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.serverQueue.check() }
        })
        observers.append(center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.serverQueue.check()
                // Songs other devices gave another version meanwhile.
                self?.readVersionChanges()
            }
        })
        observers.append(center.addObserver(forName: UIApplication.willTerminateNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                self.saveQueue()
                self.serverQueue.leavingApp(self.queueSnapshot(), items: self.engine.queue.items)
                self.tracker.flush()
                self.sleepTimer.cancel()
            }
        })
    }
}

// MARK: Changing server

extension Player: SwitchPlayer {
    /// Stops what plays for the server being left: the last song counts, and the player is
    /// emptied; then the queue goes to that server (at most 3 s). Nothing is saved over the queues
    /// until the switch is done.
    func leave() async -> Bool {
        holding = true
        saveSoon?.cancel()
        let wasPlaying = engine.isPlaying
        let left = queueSnapshot()
        let leftItems = engine.queue.items
        leftQueue = left.trackIds.isEmpty ? nil : left
        stopPlaybackReports()
        empty()
        if !left.trackIds.isEmpty { await serverQueue.leaving(left, items: leftItems) }
        return wasPlaying
    }

    /// What plays stops and counts, the timer goes, and the player is empty.
    private func empty() {
        stopPlaybackReports()
        guard !engine.queue.isEmpty else {
            clearRadioSession()
            return
        }
        tracker.flush()
        sleepTimer.cancel()
        engine.clear()
        clearRadioSession()
        publishQueue()
        publishPosition()
        nowPlaying.publish()
    }

    func handOver(from: String, to: String, keepWhenNone: Bool) async -> Bool {
        let left = leftQueue
        leftQueue = nil
        return await queueStore.handOver(from: from, left: left, to: to, keepWhenNone: keepWhenNone)
    }

    func serverArrived() {
        serverQueue.arrived()
        readVersionChanges()
    }

    /// The arriving server's queue comes back in place of whatever is in the player, paused.
    func restore() async {
        empty()
        await restoreSaved()
        holding = false
        saveQueue()
    }

    func keep() async {
        holding = false
    }

    func libraryChanged() {
        onLibraryChanged?()
    }
}

/// The song the sound processor judges a queue item's loudness by.
func soundSong(_ item: QueueItem) -> Song {
    var song = songOf(item)
    if song.replayGain == nil, let stored = item.loudness {
        song.replayGain = ReplayGain(trackGain: stored.trackGain, trackPeak: stored.trackPeak,
                                     albumGain: stored.albumGain, albumPeak: stored.albumPeak)
    }
    return song
}

/// What the player shares with other threads: whether crossfade is on (so each deck keeps its
/// live reading), and the server the transition profiles are asked of.
final class PlayerShared: @unchecked Sendable {
    let crossfadeOn = Atomic<Bool>(false)
    let profileSession = Mutex<ProfileSession?>(nil)
}

// MARK: Read by the full player

extension Player {
    /// The position as the playing deck has it at this moment, for views that move with the
    /// song every frame (the lyrics, the progress line).
    var livePosition: TimeInterval { Double(engine.positionMs) / 1_000 }
}

// MARK: Versions picked for songs found online

extension Player {
    /// The song on now plays again from its start as a new play of its entry (a version was picked
    /// for it), and a file changing under it may be opened again once more. False when that entry
    /// no longer plays.
    @discardableResult
    func restartCurrent(entryId: String) -> Bool {
        guard engine.restartCurrent(entryId: entryId) else { return false }
        if reopenedEntry == entryId { reopenedEntry = nil }
        return true
    }

    @discardableResult
    func reloadCurrent(entryId: String, preservePosition: Bool) -> Bool {
        guard engine.reloadCurrent(entryId: entryId, preservePosition: preservePosition) else { return false }
        if reopenedEntry == entryId { reopenedEntry = nil }
        publishPosition()
        nowPlaying.publish()
        return true
    }

    private static let localVersionSuppressionSeconds: TimeInterval = 15

    func songFixed(songId: String, reloadMode: FixReloadMode, sourceId: String? = nil) async {
        guard let source = sourceId ?? session.inUse?.sourceId, !songId.isEmpty else { return }
        let ids: Set<String> = [songId]
        markLocalVersionHandled(ids, sourceId: source)
        let resolved = await serverIdsForQueue(sourceId: source)
        let offlineEntries = await offlineServerIdsForQueue(sourceId: source, resolved: resolved)
        let currentSong = currentServerSongId(sourceId: source, resolved: resolved)
        let opening = currentSong == songId ? songId : nil
        await dropVersions(
            ids,
            sourceId: source,
            opening: opening,
            extraTimingIds: matchingTrackIds(ids, sourceId: source, resolved: resolved)
        )
        let coverIds = await coverAliases(for: songId, sourceId: source, resolved: resolved)
        await Covers.shared.drop(coverIds: coverIds, sourceId: source)
        await ArtworkCache.shared.drop(coverIds: Set(coverIds), sourceId: source)
        let refreshed = await data?.serverSync.refreshSongMetadata(songId, sourceId: source) ?? false
        data?.serverSync.syncNow()
        await data?.offline.invalidateAndRefetch(serverIds: ids, sourceId: source, metadataRefreshed: refreshed)
        let plan = engine.rewriteQueueItems(
            matching: ids,
            sourceId: source,
            reloadMode: reloadMode,
            offlineServerIdsByEntryId: offlineEntries
        )
        if plan.reloadCurrent, let entryId = plan.currentEntryToReload {
            reloadCurrent(entryId: entryId, preservePosition: plan.preservePosition)
        }
        readVersionChanges()
    }

    func streamVersionTaken(entryId: String?, answer: StreamVersions) async {
        guard let sourceId = session.inUse?.sourceId else { return }
        var ids = Set(answer.ids)
        if !answer.id.isEmpty { ids.insert(answer.id) }
        let resolved = await serverIdsForQueue(sourceId: sourceId)
        let offlineEntries = await offlineServerIdsForQueue(sourceId: sourceId, resolved: resolved)
        let current = engine.currentItem.flatMap { item -> String? in
            if let entryId {
                return item.entryId == entryId ? serverSongOf(item.uri, sourceId: sourceId) : nil
            }
            let activeId = serverSongOf(item.uri, sourceId: sourceId) ?? resolved[item.trackId]
            return activeId.flatMap { ids.contains($0) ? $0 : nil }
        }
        if let current { ids.insert(current) }
        markLocalVersionHandled(ids, sourceId: sourceId)
        await dropVersions(
            ids,
            sourceId: sourceId,
            opening: current,
            extraTimingIds: matchingTrackIds(ids, sourceId: sourceId, resolved: resolved)
        )
        let plan = engine.rewriteQueueItems(
            matching: ids,
            sourceId: sourceId,
            reloadMode: .restart,
            offlineServerIdsByEntryId: offlineEntries
        )
        if plan.reloadCurrent, let activeEntry = plan.currentEntryToReload,
           entryId == nil || entryId == activeEntry {
            reloadCurrent(entryId: activeEntry, preservePosition: false)
        }
        readVersionChanges()
    }

    func readVersionChanges() {
        Task { await StreamVersionFeed.shared.refreshAfterChange() }
    }

    func versionsChanged(_ plan: FeedPlan, sourceId: String, opening: String?) async {
        var songs = plan.dropIds
        if plan.dropAll {
            songs.formUnion(await StreamCache.shared.videoSongs(sourceId: sourceId))
            songs.formUnion(await data?.library.findIds(sourceId: sourceId) ?? [])
        }
        songs = unsuppressedVersionSongs(songs, sourceId: sourceId)
        guard !songs.isEmpty || plan.dropAll else { return }
        let resolved = await serverIdsForQueue(sourceId: sourceId)
        let offlineEntries = await offlineServerIdsForQueue(sourceId: sourceId, resolved: resolved)
        await dropVersions(
            songs,
            sourceId: sourceId,
            opening: opening,
            everyProfile: plan.dropAll,
            extraTimingIds: matchingTrackIds(songs, sourceId: sourceId, resolved: resolved),
            forceDrop: !plan.dropAll
        )
        guard !songs.isEmpty else { return }
        await data?.offline.invalidateAndRefetch(serverIds: songs, sourceId: sourceId, metadataRefreshed: false)
        _ = engine.rewriteQueueItems(
            matching: songs,
            sourceId: sourceId,
            reloadMode: .none,
            offlineServerIdsByEntryId: offlineEntries
        )
    }

    private func dropVersions(
        _ songs: Set<String>,
        sourceId: String,
        opening: String?,
        everyProfile: Bool = false,
        extraTimingIds: Set<String> = [],
        forceDrop: Bool = false
    ) async {
        guard !songs.isEmpty || everyProfile else { return }
        profiles.forget(everyProfile ? nil : songs)
        for id in songs {
            LyricsSongTiming.shared.reset(findId(id))
            LyricsSongTiming.shared.reset(id)
            LyricsSongTiming.shared.reset("\(sourceId):\(id)")
        }
        for trackId in extraTimingIds {
            LyricsSongTiming.shared.reset(trackId)
        }
        if forceDrop {
            for id in songs { await StreamCache.shared.dropSong(sourceId: sourceId, serverId: id) }
            return
        }
        let now = versionDrops.take(songs, playing: playingSongs(sourceId), opening: opening)
        for id in songs.subtracting(now) { await StreamCache.shared.fence(sourceId: sourceId, serverId: id) }
        for id in now { await StreamCache.shared.dropSong(sourceId: sourceId, serverId: id) }
    }

    private func markLocalVersionHandled(_ songIds: Set<String>, sourceId: String, now: Date = Date()) {
        pruneLocalVersionHandled(now: now)
        for id in songIds where !id.isEmpty {
            localVersionHandled["\(sourceId)|\(id)"] = now
        }
    }

    private func pruneLocalVersionHandled(now: Date = Date()) {
        localVersionHandled = localVersionHandled.filter {
            now.timeIntervalSince($0.value) < Self.localVersionSuppressionSeconds
        }
    }

    private func unsuppressedVersionSongs(_ songIds: Set<String>, sourceId: String, now: Date = Date()) -> Set<String> {
        pruneLocalVersionHandled(now: now)
        return Set(songIds.filter { localVersionHandled["\(sourceId)|\($0)"] == nil })
    }

    private func coverAliases(for songId: String, sourceId: String, resolved: [String: String]) async -> [String] {
        var aliases: [String] = [songId, "mf-\(songId)"]
        func addAlbum(_ raw: String?) {
            guard let raw, !raw.isEmpty else { return }
            let native = serverId(of: raw, sourceId: sourceId) ?? raw
            guard !native.isEmpty else { return }
            aliases.append(native)
            if !native.hasPrefix("al-") {
                aliases.append("al-\(native)")
            }
        }
        for item in engine.queue.items {
            let matchedId = serverSongOf(item.uri, sourceId: sourceId)
                ?? resolved[item.trackId]
                ?? serverId(of: item.trackId, sourceId: sourceId)
            guard matchedId == songId else { continue }
            if let coverArt = item.song?.coverArt, !coverArt.isEmpty {
                aliases.append(coverArt)
            }
            if let artwork = item.artwork, !artwork.isEmpty {
                aliases.append(artwork)
            }
            addAlbum(item.song?.albumId)
            addAlbum(item.albumId)
        }
        if let store = data?.library.store,
           let copy = try? await store.serverCopy(sourceId, songId) {
            if let artwork = copy.artwork, !artwork.isEmpty {
                aliases.append(artwork)
            }
            addAlbum(copy.albumId)
        }
        return aliases
    }

    private func serverIdsForQueue(sourceId: String) async -> [String: String] {
        var out: [String: String] = [:]
        for item in engine.queue.items where parseStreamUri(item.uri) == nil && !item.isRadioStation && !isOpenedFile(item.trackId) {
            if let direct = serverId(of: item.trackId, sourceId: sourceId) {
                out[item.trackId] = direct
            } else if let copies = await data?.library.copies(item.trackId),
                      let id = serverSongId(copies: copies, serverInUse: sourceId) {
                out[item.trackId] = id
            }
        }
        return out
    }

    private func offlineServerIdsForQueue(sourceId: String, resolved: [String: String]) async -> [String: String] {
        let fileItems = engine.queue.items.filter {
            parseStreamUri($0.uri) == nil
                && !$0.isRadioStation
                && !isOpenedFile($0.trackId)
                && $0.uri.lowercased().hasPrefix("file://")
        }
        guard !fileItems.isEmpty else { return [:] }
        var out: [String: String] = [:]
        let offlineFolderPath = OfflineDownloads.folder.standardizedFileURL.path
        for item in fileItems {
            let downloads: [KeptDownload]
            if let store = data?.library.store {
                downloads = (try? await store.downloads(forTrack: item.trackId)) ?? []
            } else {
                downloads = []
            }
            var candidates: [String] = []
            if let mapped = resolved[item.trackId] {
                candidates.append(mapped)
            }
            if let direct = serverId(of: item.trackId, sourceId: sourceId) {
                candidates.append(direct)
            }
            if let songId = item.song?.id, let direct = serverId(of: songId, sourceId: sourceId) {
                candidates.append(direct)
            }
            if let copies = await data?.library.copies(item.trackId) {
                for copy in copies where copy.sourceId == sourceId {
                    candidates.append(copy.nativeId)
                }
            }
            if let matchedServerId = SongFixQueueEntry.matchOfflineDownload(
                fileUri: item.uri,
                sourceId: sourceId,
                downloads: downloads,
                offlineFolderPath: offlineFolderPath,
                candidateServerIds: candidates
            ) {
                out[item.entryId ?? item.id] = matchedServerId
            }
        }
        return out
    }

    private func currentServerSongId(sourceId: String, resolved: [String: String]) -> String? {
        guard let item = engine.currentItem else { return nil }
        if let streamed = serverSongOf(item.uri, sourceId: sourceId) { return streamed }
        if let mapped = resolved[item.trackId] { return mapped }
        return serverId(of: item.trackId, sourceId: sourceId)
    }

    private func matchingTrackIds(_ songIds: Set<String>, sourceId: String, resolved: [String: String]) -> Set<String> {
        var trackIds: Set<String> = []
        for (trackId, serverId) in resolved where songIds.contains(serverId) {
            trackIds.insert(trackId)
        }
        for item in engine.queue.items {
            if let streamed = serverSongOf(item.uri, sourceId: sourceId), songIds.contains(streamed) {
                trackIds.insert(item.trackId)
            }
        }
        return trackIds
    }

    /// The waiting drops of songs that no longer play (or open now) go.
    func settleVersionDrops(opening: String?) async {
        guard !versionDrops.waiting.isEmpty, let sourceId = session.inUse?.sourceId else { return }
        let done = versionDrops.settle(playing: playingSongs(sourceId), opening: opening)
        for id in done { await StreamCache.shared.dropSong(sourceId: sourceId, serverId: id) }
    }

    /// The server songs playing now, by their id there: the deck's, and the one leaving in a blend.
    private func playingSongs(_ sourceId: String) -> Set<String> {
        let items = [engine.deck.item, engine.crossfader.outgoing?.item].compactMap { $0 }
        return Set(items.compactMap { serverSongOf($0.uri, sourceId: sourceId) })
    }

    /// Hands the list of changes the server in use and the player's drops.
    private func attachVersionFeed() {
        let feed = StreamVersionFeed.shared
        Task {
            await feed.attach(
                server: { [weak self] in await self?.versionServer() },
                apply: { [weak self] plan, sourceId, opening in await self?.versionsChanged(plan, sourceId: sourceId, opening: opening) },
                settle: { [weak self] opening in await self?.settleVersionDrops(opening: opening) })
        }
    }

    /// The server in use, as the list of changes reads it.
    private func versionServer() -> ServerInUse? { session.inUse }
}

// MARK: Playback reports

extension Player {
    nonisolated static func monotonicMs() -> Int64 {
        Int64(ProcessInfo.processInfo.systemUptime * 1_000)
    }

    private func eligiblePlaybackTarget(_ item: QueueItem?) -> (client: SubsonicClient, play: ActivePlay)? {
        guard ServerSyncChoices().reportPlays,
              let item,
              let inUse = session.inUse,
              inUse.lists(OCTO_PLAYBACK_REPORT),
              let play = playbackReportIdentity(of: item, sourceId: inUse.sourceId)
        else { return nil }
        return (inUse.client, play)
    }

    private func reportPlaybackSongChanged(_ item: QueueItem?, reason: SongChange) {
        let now = Self.monotonicMs()
        let pos = Int64(max(0, engine.positionMs))
        let rate = Double(engine.pace.speed)
        guard let target = eligiblePlaybackTarget(item) else {
            stopPlaybackReports(now: now, pos: lastReportPositionMs, rate: rate)
            lastReportPositionMs = pos
            return
        }
        if let active = playbackReports.current,
           active.id == target.play.id,
           PlaybackReports.isRestartToken(previous: active.token, next: target.play.token) {
            activeReportClient = target.client
            let emitted = playbackReports.restart(nowMs: now, id: target.play.id, newToken: target.play.token, positionMs: 0, rate: rate)
            playbackReportSender.enqueue(client: target.client, reports: emitted)
            if engine.isPlaying {
                playbackReportSender.enqueue(client: target.client, reports: playbackReports.sound(nowMs: now, positionMs: 0, rate: rate))
            }
        } else {
            let previousClient = activeReportClient
            let emitted = playbackReports.track(
                nowMs: now,
                id: target.play.id,
                token: target.play.token,
                positionMs: reason == .repeated ? 0 : pos,
                soundPlaying: engine.isPlaying,
                rate: rate,
                previousPositionMs: lastReportPositionMs
            )
            for report in emitted {
                let client = report.state == "stopped" ? (previousClient ?? target.client) : target.client
                playbackReportSender.enqueue(client: client, report: report)
            }
            activeReportClient = target.client
        }
        lastReportPositionMs = pos
        reschedulePlaybackBeat()
    }

    private func reportPlaybackIsPlayingChanged(_ playing: Bool) {
        let now = Self.monotonicMs()
        let pos = Int64(max(0, engine.positionMs))
        let rate = Double(engine.pace.speed)
        if playing {
            if playbackReports.current == nil {
                guard let target = eligiblePlaybackTarget(engine.currentItem) else { return }
                let emitted = playbackReports.track(
                    nowMs: now,
                    id: target.play.id,
                    token: target.play.token,
                    positionMs: pos,
                    soundPlaying: true,
                    rate: rate
                )
                activeReportClient = target.client
                playbackReportSender.enqueue(client: target.client, reports: emitted)
            } else if let client = activeReportClient {
                playbackReportSender.enqueue(client: client, reports: playbackReports.sound(nowMs: now, positionMs: pos, rate: rate))
            }
        } else if let client = activeReportClient {
            playbackReportSender.enqueue(client: client, reports: playbackReports.pause(nowMs: now, positionMs: pos, rate: rate))
        }
        lastReportPositionMs = pos
        reschedulePlaybackBeat()
    }

    private func reportPlaybackSeek(positionMs: Int64) {
        guard let client = activeReportClient else { return }
        let now = Self.monotonicMs()
        let rate = Double(engine.pace.speed)
        playbackReportSender.enqueue(client: client, reports: playbackReports.seek(nowMs: now, positionMs: positionMs, rate: rate))
        lastReportPositionMs = positionMs
        reschedulePlaybackBeat()
    }

    private func reportPlaybackRateChanged(_ rate: Double) {
        guard let client = activeReportClient else { return }
        let now = Self.monotonicMs()
        let pos = Int64(max(0, engine.positionMs))
        playbackReportSender.enqueue(client: client, reports: playbackReports.rate(nowMs: now, positionMs: pos, rate: rate))
        lastReportPositionMs = pos
        reschedulePlaybackBeat()
    }

    private func stopPlaybackReports(now: Int64? = nil, pos: Int64? = nil, rate: Double? = nil) {
        let nowMs = now ?? Self.monotonicMs()
        let posMs = pos ?? Int64(max(0, engine.positionMs))
        let spd = rate ?? Double(engine.pace.speed)
        let emitted = playbackReports.stop(nowMs: nowMs, positionMs: posMs, rate: spd)
        if let client = activeReportClient {
            playbackReportSender.enqueue(client: client, reports: emitted)
        }
        activeReportClient = nil
        reschedulePlaybackBeat()
    }

    private func handlePlaybackReportAnswer(_ report: PlaybackReport, listening: Bool) {
        playbackReports.answer(id: report.mediaId, token: report.octoPlay, mayStopBeats: report.mayStopBeats, listening: listening)
        reschedulePlaybackBeat()
    }

    private func reschedulePlaybackBeat() {
        beatTask?.cancel()
        guard let dueAt = playbackReports.nextBeatAtMs() else {
            beatTask = nil
            return
        }
        let waitMs = max(0, dueAt - Self.monotonicMs())
        beatTask = Task { @MainActor [weak self] in
            if waitMs > 0 {
                try? await Task.sleep(for: .milliseconds(waitMs))
            }
            guard !Task.isCancelled, let self else { return }
            self.onPlaybackBeatDue()
        }
    }

    private func onPlaybackBeatDue() {
        guard let client = activeReportClient else { return }
        let now = Self.monotonicMs()
        let pos = Int64(max(0, engine.positionMs))
        let rate = Double(engine.pace.speed)
        let emitted = playbackReports.tick(nowMs: now, positionMs: pos, rate: rate)
        playbackReportSender.enqueue(client: client, reports: emitted)
        lastReportPositionMs = pos
        reschedulePlaybackBeat()
    }
}
