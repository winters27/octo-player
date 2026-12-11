import Foundation
import OctoKit

/// Keeps music playing when the queue runs out. Near the end of the last song, with repeat off,
/// it adds songs like it, marked as Autoplay's so the queue can tell them from the listener's
/// own. The player calls `check` whenever the song, the queue, repeat or playing changes.
/// Turning the setting off stops it adding. A station the server keeps going is left to it.
@MainActor
final class Autoplay {
    private let data: DataServices
    private unowned let player: Player
    private var enabled: Bool { AppSettings.shared.player.autoplay }

    /// Watches the last song until it is time, then adds; for one entry at a time.
    private var watch: Task<Void, Never>?
    private var watching: String?
    /// The last song Autoplay added after, so it tries once per song.
    private var doneFor: String?

    init(data: DataServices, player: Player) {
        self.data = data
        self.player = player
    }

    func check() {
        let engine = player.engine
        let item = engine.currentItem
        let key = item?.entryId
        let last = enabled && key != nil && key != doneFor && !(item?.isRadioStation ?? true)
            && engine.repeatMode == .off && engine.queue.nextOnEnd == nil
            && (engine.isPlaying || engine.ended) && !player.stationKeepsGoing && !player.radioBusy
        guard last, let key, let item else {
            // Paused, repeat on, songs added, a station kept going, or switched off: stand down.
            stop()
            return
        }
        if watch != nil && watching == key { return }
        stop()
        watching = key
        watch = Task { [weak self] in await self?.watchAndAdd(key, seedId: item.trackId) }
    }

    func stop() {
        watch?.cancel()
        watch = nil
        watching = nil
    }

    /// Resets the once-per-song latch when radio discovery or `libraryOnly` changes so a paused
    /// 100% Autoplay can resume immediately if the listener lowers discovery. Pass `recheck: false`
    /// when an active radio retune will handle the session instead.
    func clearDoneFor(recheck: Bool = true) {
        doneFor = nil
        if recheck { check() }
    }

    private func watchAndAdd(_ key: String, seedId: String) async {
        let engine = player.engine
        let lead = autoplayLead(crossfadeMs: engine.automix.maxOverlapMs)
        while !autoplayDue(enabled, repeatMode: engine.repeatMode, hasNext: engine.queue.nextOnEnd != nil,
                           remainingMs: remainingMs(), leadMs: lead) {
            try? await Task.sleep(for: .milliseconds(autoplayWatchEveryMs))
            if Task.isCancelled { return }
        }
        if player.radioBusy { return }
        let entries = engine.queue.items
        let queued = entries.map(\.trackId)
        // The listener's own songs keep Autoplay near their taste.
        let anchors = Array(entries.suffix(30).filter { $0.source != .autoplay }.map(\.trackId).filter { $0 != seedId }.suffix(10).reversed())
        let sessionOverride = player.activeRadio?.overridePercent
        let result = await picksAfter(seedId, queued: queued, anchors: anchors, overridePercent: sessionOverride)
        let items = await player.playable.items(ids: result.ids, source: .autoplay).compactMap { $0 }
        // Stood down meanwhile (paused, repeat on, songs added, switched off): nothing is marked
        // or added.
        if Task.isCancelled || player.radioBusy { return }
        // Tried once for this song, whatever came of it.
        doneFor = key
        if watching == key {
            watch = nil
            watching = nil
        }
        let notice = radioShortfallNotice(effectivePercent: result.effectivePercent, pickedCount: items.count, requestedCount: autoplayBatch)
        if items.isEmpty {
            if result.effectivePercent == 100 {
                engine.deferUpkeep { [weak self] in
                    guard let self else { return }
                    let engine = self.player.engine
                    guard self.enabled, engine.currentItem?.entryId == key, engine.queue.nextOnEnd == nil,
                          !self.player.stationKeepsGoing, !self.player.radioBusy else { return }
                    self.player.recordAutoplaySession(
                        seedIds: result.seedIds,
                        exclude: result.exclude,
                        cache: result.cache,
                        overridePercent: sessionOverride,
                        appliedPercent: result.effectivePercent,
                        notice: notice)
                    if let notice { self.player.announce(notice) }
                }
            }
            playbackLog.info("autoplay: nothing to add")
            return
        }
        // The add waits out a blend under way (it is the app's own upkeep, not the person's edit),
        // and only goes in if the song is still the last one, the setting still on, and no
        // station is kept going meanwhile.
        engine.deferUpkeep { [weak self] in
            guard let self else { return }
            let engine = self.player.engine
            guard self.enabled, engine.currentItem?.entryId == key, engine.queue.nextOnEnd == nil,
                  !self.player.stationKeepsGoing, !self.player.radioBusy else { return }
            let first = engine.queue.count
            let ended = engine.ended
            self.player.addAutoplay(items)
            self.player.recordAutoplaySession(
                seedIds: result.seedIds,
                exclude: result.exclude,
                cache: result.cache,
                overridePercent: sessionOverride,
                appliedPercent: result.effectivePercent,
                notice: notice)
            // The song already ended while the server answered: carry on.
            if ended {
                engine.seek(to: first)
                engine.play()
            }
            playbackLog.info("autoplay: added \(items.count)")
        }
    }

    private struct AutoplayResult {
        var ids: [String]
        var seedIds: [String]
        var exclude: Set<String>
        var cache: DualBucketCache
        var effectivePercent: Int
    }

    /// Octo's radio for the seed and the listener's own recent songs (`anchors`), from the
    /// library and the server's suggestions. At 100% All New, never falls back to owned
    /// same-artist or same-genre library tracks.
    private func picksAfter(_ seedId: String, queued: [String], anchors: [String], overridePercent: Int?) async -> AutoplayResult {
        guard let seed = await seedTrack(seedId) else {
            return AutoplayResult(ids: [], seedIds: [], exclude: [], cache: DualBucketCache(), effectivePercent: 0)
        }
        let recent = await data.library.playedTracks().sorted { $0.lastPlayedAt > $1.lastPlayedAt }
            .prefix(autoplayRecentPlays).map(\.track.id)
        let exclude = Set(queued + recent + [seed.id])
        let own = await data.library.tracks(ids: anchors)
        var byId: [String: LibraryTrack] = [:]
        for track in own { byId[track.id] = track }
        let seeds = [seed] + anchors.compactMap { byId[$0] }
        let seedIds = seeds.map(\.id)
        let outcome = await LibraryRadio(data: data).buildAndMix(
            seeds, count: autoplayBatch, exclude: exclude, before: Array(queued.suffix(30)), overridePercent: overridePercent)
        if !outcome.ids.isEmpty || outcome.effectivePercent == 100 {
            return AutoplayResult(
                ids: outcome.ids, seedIds: seedIds, exclude: exclude, cache: outcome.cache, effectivePercent: outcome.effectivePercent)
        }
        let fallback = autoplayPicks(
            similar: [], sameArtist: await sameArtist(seed).shuffled(), sameGenre: await sameGenre(seed).shuffled(), exclude: exclude)
        return AutoplayResult(
            ids: fallback, seedIds: seedIds, exclude: exclude, cache: outcome.cache, effectivePercent: outcome.effectivePercent)
    }

    /// The song as the library has it, or as found online.
    private func seedTrack(_ id: String) async -> LibraryTrack? {
        await data.library.songs(ids: [id]).first
    }

    /// The library's songs by the seed's artist. A song found online is matched to a library
    /// artist by name.
    private func sameArtist(_ seed: LibraryTrack) async -> [String] {
        let artistIds = isFind(seed.id) ? await data.library.artistsWithKeys([searchKey(seed.artist)]).map(\.id) : [seed.artistId]
        var ids: [String] = []
        for artist in artistIds {
            for album in await data.library.artistAlbums(artist) {
                ids += await data.library.albumTracks(album.id).map(\.id)
            }
        }
        return ids
    }

    private func sameGenre(_ seed: LibraryTrack) async -> [String] {
        seed.genre.trimmingCharacters(in: .whitespaces).isEmpty ? [] : await data.library.genreTrackIds(seed.genre)
    }

    /// How long until the song ends, in real time at the current speed.
    private func remainingMs() -> Int {
        let engine = player.engine
        guard let item = engine.currentItem else { return 0 }
        let length = engine.measuredMs.flatMap { $0 > 0 ? $0 : nil } ?? item.durationMs
        guard length > 0 else { return 0 }
        return Int(Double(max(0, length - engine.positionMs)) / Double(engine.pace.speed))
    }
}
