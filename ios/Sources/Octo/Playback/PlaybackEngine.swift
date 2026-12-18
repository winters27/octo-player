import AVFoundation
import OctoKit

/// The one player the rest of the app sees: the lock screen, the car, headphones and the app all
/// talk to this. It holds the queue, forwards to the deck that is playing, and hands over to the
/// other deck for a crossfade without anything outside noticing. It also answers calls and other
/// apps taking the sound.
@MainActor
final class PlaybackEngine: @preconcurrency SleepTarget {
    private(set) var deck: Deck
    private(set) var queue = PlayQueue()
    let output: DeckOutput
    let lengths: RealLengths
    private(set) var crossfader: Crossfader!
    private let decks: [Deck]
    private let streamContextNow: @MainActor () -> StreamContext

    /// What the player wants: playing, or paused.
    private(set) var playWhenReady = false
    /// The song stopped at its end (the sleep timer's end of song); playing again moves on.
    private var stoppedAtEnd = false
    /// The queue played out.
    private(set) var ended = false
    private var resumeWhenFocusReturns = false
    private var lastIsPlaying = false
    private var lastState: DeckState = .idle
    private var lengthTold: String?
    private var ticker: Timer?

    // MARK: What the player hears of

    /// The song on now changed, and why.
    var onSongChange: ((SongChange) -> Void)?
    /// Music started or stopped being heard.
    var onIsPlayingChange: ((Bool) -> Void)?
    /// The wish to play changed; `endOfSong` when it stopped by itself at the end of a song.
    var onPlayWhenReadyChange: ((_ playWhenReady: Bool, _ endOfSong: Bool) -> Void)?
    /// The queue's songs, order or modes changed.
    var onQueueChange: (() -> Void)?
    /// A song could not play.
    var onFailure: ((QueueItem, PlayError) -> Void)?
    /// Loading, ready or ended changed.
    var onStateChange: ((DeckState) -> Void)?
    /// The deck measured the song's length.
    var onLengthFound: ((QueueItem, Int) -> Void)?
    /// The listener sought within the current song (scrubber, lock screen, or previous-to-0).
    var onSeek: ((Int) -> Void)?

    init(sound: SoundProcessor?, scout: Scout?, profiles: ServerProfiles?, lengths: RealLengths,
         keepActive: @escaping @Sendable () -> Bool, streamContext: @escaping @MainActor () -> StreamContext) {
        // Songs streamed last time the app ran are let go.
        try? FileManager.default.removeItem(at: FileManager.default.temporaryDirectory.appendingPathComponent("playing", isDirectory: true))
        let first = Deck(name: "A", sound: sound, keepActive: keepActive)
        let second = Deck(name: "B", sound: sound, keepActive: keepActive)
        decks = [first, second]
        deck = first
        self.lengths = lengths
        streamContextNow = streamContext
        output = DeckOutput(decks: decks)
        crossfader = Crossfader(player: self, spare: second, mix: output.mix, sound: sound, scout: scout, profiles: profiles,
                                lengths: lengths)
        output.onInterruption = { [weak self] began, shouldResume in self?.interruption(began: began, shouldResume: shouldResume) }
        for each in decks {
            each.onRetire = { [weak self] in self?.ensureTicking() }
        }
    }

    func streamContext() -> StreamContext { streamContextNow() }

    /// A deck's source for a song, at `startMs`.
    func makeSource(_ item: QueueItem, startMs: Int, setUp: SongSetUp? = nil) -> DeckSource {
        let scheme = URL(string: item.uri)?.scheme
        let local = parseStreamUri(item.uri) == nil && isLocalScheme(scheme)
        // The sound waiting is held long enough for the start-after wait at the fastest speed.
        let holdSeconds = max(15, Double(startAfterMs) / 1_000 * Double(Pace.fastestSpeed) / 0.75)
        return DeckSource(item: item, setUp: setUp ?? songSetUp?(item), startMs: startMs, outputRate: deckRate, isLocal: local,
                          holdSeconds: holdSeconds,
                          skipSilence: skipSilence,
                          open: SongOpener.opener(item, context: streamContext(), outputRate: deckRate))
    }

    /// How a song's loudness is judged, decided as it is set up to play, in play order.
    var songSetUp: ((QueueItem) -> SongSetUp)?

    // MARK: Settings on both decks

    /// The listener's own speed and pitch. Every deck plays at it, except a tempo-matched song,
    /// which plays at its rate times it; during a blend the session hears of it.
    var pace = Pace(speed: 1, pitch: 1) {
        didSet {
            guard pace != oldValue else { return }
            crossfader.paceChanged(pace)
            output.updateDelays()
        }
    }

    /// Skips quiet stretches inside songs, on both decks.
    var skipSilence = false {
        didSet { for each in decks { each.skipSilence = skipSilence } }
    }

    /// A change to start-after reaches every deck at once.
    var startAfterMs = 1_000 {
        didSet { for each in decks { each.startAfterMs = startAfterMs } }
    }

    var automix: AutomixSettings {
        get { crossfader.settings }
        set { crossfader.settings = newValue }
    }

    // MARK: SleepTarget

    var sleepFade: Float = 1 {
        didSet { applyVolume() }
    }

    /// A change while a blend's start is registered undoes it first (the song on now ends where it
    /// stops); the same value again changes nothing.
    var pauseAtEndOfSong: Bool {
        get { deck.pauseAtEndOfSong }
        set { crossfader.endOfSongChanged(to: newValue) }
    }

    var currentKey: String? { queue.currentItem?.entryId }
    var isBlending: Bool { crossfader.isBlending }

    /// Whether the person wants music now: a call ending and headphones returning resume only this.
    var wantsMusic: Bool { wantedMusic(playWhenReady: playWhenReady, ended: ended, stoppedAtEnd: stoppedAtEnd) }

    /// Runs the app's own queue upkeep now, or once a blend under way is over.
    func deferUpkeep(_ write: @escaping () -> Void) { crossfader.deferUpkeep(write) }

    /// Runs a user-initiated queue edit now unless an audible blend is handed over, in which case
    /// it runs as soon as the outgoing deck finishes fading.
    func whenNotBlending(_ write: @escaping @MainActor () -> Void) { crossfader.whenNotBlending(write) }

    func hasEntry(_ key: String) -> Bool { queue.position(ofEntry: key) != nil }

    /// Every URI currently in the queue or loaded on either deck.
    var activeUris: Set<String> {
        var uris = Set(queue.items.map(\.uri))
        for each in decks {
            if let uri = each.current?.item.uri { uris.insert(uri) }
            if let uri = each.following?.item.uri { uris.insert(uri) }
        }
        return uris
    }

    // MARK: Where it is

    var currentItem: QueueItem? { queue.currentItem }
    var isPlaying: Bool { deck.isPlaying }
    var state: DeckState { ended ? .ended : deck.state }

    var positionMs: Int {
        guard queue.currentItem != nil else { return 0 }
        return deck.item == nil ? restoredPositionMs : deck.positionMs
    }

    /// Where a queue brought back without loading waits to start.
    private var restoredPositionMs = 0

    /// The deck's own measure of the song's length, when it has one.
    var measuredMs: Int? { deck.item?.entryId == queue.currentItem?.entryId ? deck.durationMs : nil }

    /// The format the deck found the current song to be: nil while the deck holds another one.
    var playingQuality: (codecMime: String?, bitDepth: Int?, sampleRate: Int?, bitrate: Int?)? {
        deck.item?.entryId == queue.currentItem?.entryId ? deck.current?.quality : nil
    }

    // MARK: The queue

    /// A new queue, playing from `startIndex` at `startMs`. `shuffled` starts it in a random
    /// play order.
    func setQueue(_ items: [QueueItem], startIndex: Int, startMs: Int = 0, shuffled: Bool? = nil, play: Bool) {
        crossfader.interrupt()
        queue.setItems(items, startIndex: startIndex)
        if let shuffled { queue.shuffle = shuffled }
        if shuffled == true, let first = queue.firstIndex, startIndex < 0 { queue.setCurrent(first) }
        ended = false
        stoppedAtEnd = false
        let wasPlaying = playWhenReady
        // A queue put in place to carry on from elsewhere waits paused; so does one asked to play
        // while the system will not give the sound (a call).
        let playing = play && startOutput()
        if playing { pausedAt = nil }
        playWhenReady = playing
        if playing || queue.currentItem?.isRadioStation != true {
            loadCurrent(atMs: startMs)
        } else {
            // A live station put in place paused is not opened until it plays.
            deck.clear()
        }
        onQueueChange?()
        onSongChange?(.playlistChanged)
        crossfader.followUp()
        if playing {
            if !wasPlaying { onPlayWhenReadyChange?(true, false) }
        } else if wasPlaying {
            onPlayWhenReadyChange?(false, false)
        }
    }

    /// A queue brought back as it was left, paused, without loading anything until it plays.
    func restoreQueue(_ items: [QueueItem], order: [Int]?, index: Int, positionMs: Int, repeatMode: RepeatMode, shuffle: Bool) {
        crossfader.interrupt()
        deck.clear()
        queue.setItems(items, startIndex: index)
        if let order { queue.setPlayOrder(order) }
        queue.repeatMode = repeatMode
        queue.shuffle = shuffle
        playWhenReady = false
        ended = false
        stoppedAtEnd = false
        restoredPositionMs = max(0, positionMs)
        crossfader.followUp()
        onQueueChange?()
        onSongChange?(.playlistChanged)
    }

    /// Loads the song on now on the playing deck, from `ms`.
    private func loadCurrent(atMs ms: Int) {
        guard let item = queue.currentItem else {
            deck.clear()
            return
        }
        lengthTold = nil
        restoredPositionMs = 0
        deck.parked = false
        deck.setPace(pace)
        deck.skipSilence = skipSilence
        deck.startAfterMs = startAfterMs
        deck.load(makeSource(item, startMs: ms))
        deck.playWhenReady = playWhenReady
        applyVolume()
        ensureTicking()
    }

    func play() {
        guard !queue.isEmpty else { return }
        // Playing asks for the sound first: refused (a call is on), the player stays paused.
        guard startOutput() else { return }
        pausedAt = nil
        resumeWhenFocusReturns = false
        if ended {
            // The queue played out: it starts again from its first song.
            ended = false
            if let first = queue.firstIndex { queue.setCurrent(first) }
            playWhenReady = true
            loadCurrent(atMs: 0)
            onSongChange?(.seek)
        } else if stoppedAtEnd {
            stoppedAtEnd = false
            playWhenReady = true
            if let next = queue.nextOnEnd {
                queue.setCurrent(next)
                loadCurrent(atMs: 0)
                onSongChange?(.auto)
            } else {
                loadCurrent(atMs: 0)
            }
        } else {
            playWhenReady = true
            if deck.item == nil || deck.item?.entryId != queue.currentItem?.entryId {
                loadCurrent(atMs: restoredPositionMs)
            } else if deck.current?.failure != nil {
                // The song failed to load before: it is tried again from where it was.
                loadCurrent(atMs: deck.positionMs)
            } else {
                // The old song's frames kept through a pause past a handover play first.
                crossfader.resumed()
                deck.playWhenReady = true
            }
        }
        onPlayWhenReadyChange?(true, false)
        ensureTicking()
    }

    func pause() {
        resumeWhenFocusReturns = false
        guard playWhenReady else { return }
        playWhenReady = false
        crossfader.interrupt(.pause, releasing: false)
        deck.playWhenReady = false
        dropLiveStream()
        crossfader.followUp()
        onPlayWhenReadyChange?(false, false)
        stopOutputLater()
    }

    /// A live station stopped lets go of its stream, so playing again rejoins what is on air
    /// then instead of what was buffered when it stopped.
    private func dropLiveStream() {
        guard deck.item?.isRadioStation == true else { return }
        deck.clear()
    }

    /// Stops and empties the player.
    func stop() {
        pausedAt = nil
        crossfader.interrupt()
        playWhenReady = false
        deck.clear()
        crossfader.followUp()
        onPlayWhenReadyChange?(false, false)
        output.stopNow()
    }

    func seek(toMs ms: Int) {
        guard queue.currentItem != nil else { return }
        crossfader.interrupt()
        ended = false
        stoppedAtEnd = false
        if deck.item == nil || deck.item?.entryId != queue.currentItem?.entryId {
            loadCurrent(atMs: ms)
        } else {
            deck.seek(toMs: ms)
            if playWhenReady { deck.playWhenReady = true }
        }
        crossfader.songChanged()
        crossfader.followUp()
        onSeek?(max(0, ms))
    }

    /// Plays the song on now again from its start as a new play, a version having been picked for
    /// it: a blend under way is undone and a spare unloaded (`interrupt`), what was read of the
    /// song and planned for it is forgotten, and the deck opens a new source at 0 (the old one's
    /// reader stopped and its source closed as it is retired) from the song's address without the
    /// old file's size and with the next restart count, playing. False when `entryId` is not the
    /// song on now, or it is not a server song.
    @discardableResult
    func restartCurrent(entryId: String) -> Bool {
        guard let item = queue.currentItem, item.entryId == entryId, !item.isRadioStation,
              let ref = parseStreamUri(item.uri), let at = queue.position(ofEntry: entryId) else { return false }
        crossfader.interrupt()
        crossfader.forgetReads(of: entryId)
        queue.update(at: at) { $0.uri = streamUri(ref.restarted()) }
        ended = false
        stoppedAtEnd = false
        let wasPlaying = playWhenReady
        playWhenReady = startOutput()
        loadCurrent(atMs: 0)
        crossfader.songChanged()
        crossfader.followUp()
        onQueueChange?()
        onSongChange?(.seek)
        if playWhenReady != wasPlaying { onPlayWhenReadyChange?(playWhenReady, false) }
        ensureTicking()
        return true
    }

    @discardableResult
    func rewriteQueueItems(
        matching fixedSongIds: Set<String>,
        sourceId: String? = nil,
        reloadMode: FixReloadMode = .none,
        offlineServerIdsByEntryId: [String: String] = [:]
    ) -> SongFixReloadPlan {
        let currentEntryId = queue.currentItem?.entryId
        let nextEntryId = queue.nextOnEnd.flatMap { queue.items[$0].entryId }
        let preloadedEntryId = crossfader.loadedEntry
        let entries = SongFixQueueEntry.resolve(
            queueItems: queue.items,
            sourceId: sourceId,
            offlineServerIdsByEntryId: offlineServerIdsByEntryId
        )
        let plan = SongFixReloadPlan.plan(
            queue: entries,
            currentEntryId: currentEntryId,
            nextEntryId: nextEntryId,
            preloadedEntryId: preloadedEntryId,
            wasPlaying: playWhenReady && !ended,
            fixedSongIds: fixedSongIds,
            reloadMode: reloadMode,
            sourceId: sourceId
        )
        guard !plan.rewrittenEntries.isEmpty else { return plan }
        let byEntry = Dictionary(uniqueKeysWithValues: plan.rewrittenEntries.map { ($0.entryId, $0) })
        for idx in queue.items.indices {
            let key = queue.items[idx].entryId ?? queue.items[idx].id
            guard let rewrite = byEntry[key] else { continue }
            queue.update(at: idx) { item in
                item.uri = rewrite.updatedUri
            }
        }
        for entryId in plan.forgetReadsEntryIds {
            crossfader.forgetReads(of: entryId)
        }
        let followingHit = deck.followingItem.map { byEntry[$0.entryId ?? $0.id] != nil } ?? false
        if plan.invalidateSpareDeck || followingHit {
            crossfader.edited(currentBefore: currentEntryId)
            refreshFollowing()
            crossfader.followUp()
        }
        onQueueChange?()
        return plan
    }

    @discardableResult
    func reloadCurrent(entryId: String, preservePosition: Bool) -> Bool {
        guard let item = queue.currentItem, item.entryId == entryId, !item.isRadioStation else { return false }
        let targetMs = preservePosition ? max(0, positionMs) : 0
        let wasPlaying = playWhenReady && !ended
        crossfader.interrupt()
        crossfader.forgetReads(of: entryId)
        ended = false
        stoppedAtEnd = false
        if wasPlaying {
            playWhenReady = startOutput()
        } else {
            playWhenReady = false
        }
        loadCurrent(atMs: targetMs)
        crossfader.songChanged()
        crossfader.followUp()
        onQueueChange?()
        onSongChange?(.seek)
        if playWhenReady != wasPlaying { onPlayWhenReadyChange?(playWhenReady, false) }
        ensureTicking()
        return true
    }

    /// Opens the current song again from where it is, with a fresh source: the server began
    /// sending another file for it than the one the player had read.
    func reopenCurrent() {
        guard queue.currentItem != nil else { return }
        let at = positionMs
        crossfader.interrupt()
        ended = false
        stoppedAtEnd = false
        loadCurrent(atMs: at)
        crossfader.songChanged()
        crossfader.followUp()
    }

    /// Plays the song at queue position `index` from `ms`.
    func seek(to index: Int, ms: Int = 0) {
        guard queue.items.indices.contains(index) else { return }
        crossfader.interrupt()
        ended = false
        stoppedAtEnd = false
        queue.setCurrent(index)
        loadCurrent(atMs: ms)
        crossfader.songChanged()
        crossfader.followUp()
        onSongChange?(.seek)
    }

    /// Skips on, even when repeating one song.
    func next() {
        guard let next = queue.nextForSkip else { return }
        seek(to: next)
    }

    var hasNext: Bool { queue.nextForSkip != nil }

    /// Back to the start of the song, or to the one before when the song has barely begun.
    func previous() {
        if positionMs > 3_000 {
            seek(toMs: 0)
        } else if let before = queue.previousForSkip {
            seek(to: before)
        } else {
            seek(toMs: 0)
        }
    }

    /// A write that changes nothing (a controller sending the mode it already has) is skipped, so
    /// it never ends a blend.
    var repeatMode: RepeatMode {
        get { queue.repeatMode }
        set {
            guard newValue != queue.repeatMode else { return }
            let before = queue.currentItem?.entryId
            queue.repeatMode = newValue
            crossfader.edited(currentBefore: before)
            changedUnder()
        }
    }

    var shuffle: Bool {
        get { queue.shuffle }
        set {
            guard newValue != queue.shuffle else { return }
            let before = queue.currentItem?.entryId
            queue.shuffle = newValue
            crossfader.edited(currentBefore: before)
            changedUnder()
        }
    }

    /// Adds songs at `index` (at the end when nil), by the queue's rules for added songs.
    /// When `trimPlayed` is true, trims old played history before appending and returns the
    /// index at which the new items were targeted.
    @discardableResult
    func add(_ items: [QueueItem], at index: Int? = nil, trimPlayed: Bool = false) -> Int {
        guard !items.isEmpty else { return queue.count }
        if queue.isEmpty {
            setQueue(items, startIndex: 0, play: false)
            return 0
        }
        let before = queue.currentItem?.entryId
        if trimPlayed { queue.trimPlayedHistory() }
        let target = index == nil ? queue.count : min(index!, queue.count)
        let countBefore = queue.count
        queue.add(items, at: target)
        crossfader.edited(currentBefore: before)
        changedUnder()
        return min(target, countBefore)
    }

    /// "Play next": right after the song on now, in the queue and in the play order.
    func addNext(_ items: [QueueItem]) {
        guard !items.isEmpty else { return }
        if queue.isEmpty {
            setQueue(items, startIndex: 0, play: false)
            return
        }
        let before = queue.currentItem?.entryId
        queue.addNext(items)
        crossfader.edited(currentBefore: before)
        changedUnder()
    }

    /// Takes out queue positions `from` until `to`.
    func remove(from: Int, to: Int) {
        let wasCurrent = queue.currentItem?.entryId
        let result = queue.remove(from: from, to: to)
        crossfader.edited(currentBefore: result.currentRemoved ? nil : wasCurrent)
        afterRemoval(result, wasCurrent)
    }

    func removeRuns(_ runs: [ClosedRange<Int>]) {
        let wasCurrent = queue.currentItem?.entryId
        let result = queue.removeRuns(runs)
        crossfader.edited(currentBefore: result.currentRemoved ? nil : wasCurrent)
        afterRemoval(result, wasCurrent)
    }

    private func afterRemoval(_ result: (currentRemoved: Bool, ended: Bool), _ wasCurrent: String?) {
        if queue.isEmpty {
            stop()
            onQueueChange?()
            onSongChange?(.playlistChanged)
            return
        }
        if result.currentRemoved {
            if result.ended {
                ended = true
                playWhenReady = false
                deck.clear()
                onPlayWhenReadyChange?(false, false)
            } else {
                loadCurrent(atMs: 0)
            }
            crossfader.followUp()
            onQueueChange?()
            onSongChange?(.playlistChanged)
            return
        }
        changedUnder()
    }

    func move(from: Int, to: Int, newIndex: Int) {
        let before = queue.currentItem?.entryId
        queue.move(from: from, to: to, newIndex: newIndex)
        crossfader.edited(currentBefore: before)
        changedUnder()
    }

    /// Puts songs back exactly where they were, for an undo.
    func putBack(_ runs: [(at: Int, items: [QueueItem])], order: [Int]) {
        let before = queue.currentItem?.entryId
        queue.putBack(runs, order: order)
        crossfader.edited(currentBefore: before)
        changedUnder()
    }

    /// A new play order; the same order again changes nothing and is skipped.
    func setPlayOrder(_ order: [Int]) {
        guard order != queue.order else { return }
        let before = queue.currentItem?.entryId
        queue.setPlayOrder(order)
        crossfader.edited(currentBefore: before)
        changedUnder()
    }

    /// Replaces upcoming radio entries in place without interrupting the currently playing track,
    /// preserving pinned user tracks and rebuilding Shuffle order. Calls `crossfader.edited` so
    /// any preloaded (not yet handed over) spare deck disarms cleanly.
    func replaceUpcomingMatching(_ matching: (QueueItem) -> Bool, replacement: [QueueItem]) {
        let before = queue.currentItem?.entryId
        queue.replaceUpcomingMatching(matching, replacement: replacement)
        crossfader.edited(currentBefore: before)
        changedUnder()
    }

    /// Runs an edit of the queue. `change` answers whether it took out the song on now with
    /// nothing left to play after it: then the queue has played out.
    func edit(_ change: (inout PlayQueue) -> Bool) {
        let before = queue.currentItem?.entryId
        let playedOut = change(&queue)
        crossfader.edited(currentBefore: before)
        if queue.isEmpty {
            stop()
        } else if queue.currentItem?.entryId != before {
            if playedOut {
                ended = true
                playWhenReady = false
                deck.clear()
                onPlayWhenReadyChange?(false, false)
            } else {
                loadCurrent(atMs: 0)
            }
            onSongChange?(.playlistChanged)
        }
        changedUnder()
    }

    /// Changes one song in place.
    func update(at index: Int, _ change: (inout QueueItem) -> Void) {
        queue.update(at: index, change)
        onQueueChange?()
    }

    func clear() {
        crossfader.interrupt()
        queue.clear()
        stop()
        crossfader.followUp()
        onQueueChange?()
        onSongChange?(.playlistChanged)
    }

    /// The queue changed but the song on now did not: the deck's follower is brought in line, then
    /// an undone blend hears what the playing song plays after its end.
    private func changedUnder() {
        refreshFollowing()
        crossfader.followUp()
        onQueueChange?()
    }

    // MARK: Hand-over between decks

    /// The blend begins: the incoming deck (registered and playing, held silent by the session
    /// until its start) becomes the one everything talks to, while the outgoing one keeps
    /// sounding. Their processors run the blend's volumes; the decks' own volume only carries the
    /// sleep timer's fade. The incoming deck keeps the play state it has.
    func handOver(into: Deck, from: Deck) {
        deck = into
        if let next = queue.nextOnEnd, queue.items[next].entryId == into.item?.entryId {
            queue.setCurrent(next)
        } else if let entry = into.item?.entryId, let at = queue.position(ofEntry: entry) {
            queue.setCurrent(at)
        }
        lengthTold = nil
        applyVolume()
        refreshFollowing()
        onSongChange?(.playlistChanged)
    }

    func endFade() {
        applyVolume()
    }

    /// Every deck in play carries the player's level: the song on now, the old song of a blend and
    /// a spare registered for the next one.
    private func applyVolume() {
        deck.volume = sleepFade
        crossfader.outgoing?.volume = sleepFade
        crossfader.spare.volume = sleepFade
    }

    // MARK: Calls and other apps

    private func interruption(began: Bool, shouldResume: Bool) {
        if began {
            // A call or a short interruption: pause, and come back after if music was wanted
            // (buffering counts; a finished queue or an earlier pause does not).
            resumeWhenFocusReturns = wantsMusic || resumeWhenFocusReturns
            guard playWhenReady else { return }
            playWhenReady = false
            crossfader.interrupt(.pause, releasing: false)
            deck.playWhenReady = false
            dropLiveStream()
            crossfader.followUp()
            onPlayWhenReadyChange?(false, false)
        } else {
            let resume = resumeWhenFocusReturns && shouldResume
            resumeWhenFocusReturns = false
            if resume { play() }
        }
    }

    // MARK: The ticker

    /// Starts the sound for playing. False when the system refused it (a call is on). A sound
    /// device that will not start fails the song on now, as a song that could not play.
    private func startOutput() -> Bool {
        switch output.start() {
        case .started:
            output.updateDelays()
            return true
        case .refused:
            return false
        case .failed:
            if let item = queue.currentItem {
                // Told once this request is done, so the failure is handled with the player wanting to play.
                DispatchQueue.main.async { [weak self] in
                    self?.onFailure?(item, PlayError(.audioTrackInitFailed, detail: "the sound device did not start"))
                }
            }
            return true
        }
    }

    /// While paused the sound waits a while silent, so headphones and the lock screen can bring
    /// it back at once; then it is let go.
    var silentWaitSeconds: Double = 600
    private var pausedAt: ContinuousClock.Instant?

    func updateSilentWait(seconds: Double) {
        silentWaitSeconds = seconds
        guard !playWhenReady || ended, output.isRunning else { return }
        let elapsed: Double = pausedAt.map { start in
            let d = start.duration(to: ContinuousClock.now)
            return max(0, Double(d.components.seconds) + Double(d.components.attoseconds) / 1e18)
        } ?? 0
        let remaining = seconds - elapsed
        if remaining <= 0 {
            pausedAt = nil
            output.stopNow()
        } else {
            output.stopLater(after: remaining)
        }
    }

    private func stopOutputLater() {
        pausedAt = ContinuousClock.now
        output.stopLater(after: silentWaitSeconds)
    }

    private func ensureTicking() {
        guard ticker == nil else { return }
        let timer = Timer(timeInterval: 0.04, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        RunLoop.main.add(timer, forMode: .common)
        ticker = timer
    }

    private func tick() {
        if !output.isRunning {
            for d in decks { _ = d.render.releaseStaleHeldWhileStopped() }
        }
        for event in deck.poll() { handle(event) }
        crossfader.tick()
        let playing = deck.isPlaying
        if playing != lastIsPlaying {
            lastIsPlaying = playing
            crossfader.isPlayingChanged(playing)
            onIsPlayingChange?(playing)
        }
        let now = state
        if now != lastState {
            lastState = now
            onStateChange?(now)
        }
        // The length is taught each time the deck has a new measure of the song (a reopened
        // source measures again); a live station's measure is never believed.
        if let item = queue.currentItem, !item.isRadioStation, let measured = measuredMs, measured > 0 {
            let told = "\(item.entryId ?? "")|\(measured)"
            if lengthTold != told {
                lengthTold = told
                onLengthFound?(item, measured)
            }
        }
        loadFollowingWhenNear()
        // The ticker runs on while a blend's generation is live, paused too, so its events are
        // always heard.
        if (!playWhenReady || ended) && !playing && !crossfader.live && !decks.contains(where: \.hasRetired) {
            ticker?.invalidate()
            ticker = nil
            crossfader.tickerStopped()
        }
    }

    private func handle(_ event: DeckEvent) {
        switch event {
        case .advanced(let from, let to):
            if let at = to.entryId.flatMap(queue.position(ofEntry:)) { queue.setCurrent(at) }
            lengthTold = nil
            crossfader.songChanged()
            refreshFollowing()
            onSongChange?(from.entryId == to.entryId ? .repeated : .auto)
        case .ended(_, let paused):
            if paused || deck.pauseAtEndOfSong {
                // Stopped at the end of the song, as asked: playing again moves on.
                stoppedAtEnd = true
                playWhenReady = false
                deck.pauseAtEndOfSong = false
                onPlayWhenReadyChange?(false, true)
                stopOutputLater()
            } else if let item = queue.currentItem, item.isRadioStation {
                // A live station that ends stops there with its line, as one that fails does:
                // the next station never starts by itself, and playing again rejoins this one.
                if playWhenReady { onFailure?(item, PlayError(.networkConnectionFailed, detail: "the live stream ended")) }
                if playWhenReady || deck.item != nil {
                    playWhenReady = false
                    deck.clear()
                    onPlayWhenReadyChange?(false, false)
                    stopOutputLater()
                }
            } else if queue.nextOnEnd == nil {
                ended = true
                onStateChange?(.ended)
                stopOutputLater()
            } else if let next = queue.nextOnEnd {
                // Nothing was loaded to follow in time: the next song plays now.
                queue.setCurrent(next)
                loadCurrent(atMs: 0)
                onSongChange?(.auto)
            }
        case .failed(let item, let error):
            // A blend not yet handed over is undone first, so the failure's own skip plays the
            // next song once on this deck.
            crossfader.deckFailed(deck)
            onFailure?(item, error)
        }
    }

    // MARK: The song to follow without a gap

    /// What should follow the song on now changed: the deck lets go of what it loaded for it.
    private func refreshFollowing() {
        let wanted = queue.nextOnEnd.map { queue.items[$0] }
        if let loaded = deck.followingItem, loaded.entryId != wanted?.entryId || loaded.uri != wanted?.uri {
            deck.setFollowing(nil)
        }
    }

    /// The song to follow is loaded once the one on now is close to its end, and whatever its end
    /// while a blend is registered, so the playing song's own advance is there before the start.
    /// A live station has no end, so nothing is loaded to follow it.
    private func loadFollowingWhenNear(now: Bool = false) {
        guard deck.followingItem == nil, !deck.pauseAtEndOfSong, let current = deck.current, !current.item.isRadioStation,
              current.item.entryId == queue.currentItem?.entryId, let next = queue.nextOnEnd else { return }
        let length = playingLengthMs(listedMs: lengths.lengthMs(current.item.trackId, listedMs: current.item.durationMs),
                                     playerMs: current.measuredMs, positionMs: deck.positionMs)
        let near = now || crossfader.armed || current.decodedToEnd.load(ordering: .relaxed)
            || (length > 0 && length - deck.positionMs < 30_000)
        guard near else { return }
        deck.setFollowing(makeSource(queue.items[next], startMs: 0))
    }

    /// The playing song's follower, loaded now: a blend was registered.
    func loadFollowingNow() { loadFollowingWhenNear(now: true) }
}
