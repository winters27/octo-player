import MediaPlayer
import OctoKit
import UIKit

/// The song on the lock screen, in Control Center, on a watch and in the car: its words, picture
/// and place, and the buttons there (play, pause, previous, next, the scrub bar, and Close). The
/// heart, or the download that stands in for it, goes on the car's now playing screen: on the
/// lock screen it would take the place of Previous.
@MainActor
final class NowPlayingCenter {
    private unowned let player: Player
    private var artwork: MPMediaItemArtwork?
    /// The server connection and album the animated artwork belongs to. Keeps the artwork from being recreated on every playback update
    private var animatedArtworkIdentity: String?
    /// The album's animated art last used, so changes to its clips can be picked up even when the album stays the same
    private var animatedArtworkSource: AnimatedArt?
    /// The animated artwork offered to the system, by its supported shape (square or tall)
    private var animatedArtwork: [String: MPMediaItemAnimatedArtwork] = [:]
    private var artworkFor: String?
    /// The queue entry the picture shown belongs to.
    private var artworkEntry: String?
    /// The buttons last turned on and off, so they change only when what plays changes.
    private var shownButtons: RemoteButtons?
    /// The heart or download for the song on now.
    private(set) var heart: NotificationHeart = .none
    /// Told when the heart changes, for the car's now playing screen.
    var onHeartChange: ((NotificationHeart) -> Void)?
    /// Closed from the lock screen: nothing shows there until music plays again.
    private var closed = false

    init(player: Player) {
        self.player = player
        setUpCommands()
    }

    /// The picture for the lock screen is asked for from the system's own thread.
    nonisolated private static func artwork(_ image: UIImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }

    /// Puts the song on now, where it is and whether it plays, on the lock screen.
    func publish() {
        if let remote = ConnectBridge.shared?.shown {
            publishRemote(remote)
            return
        }
        let center = MPNowPlayingInfoCenter.default()
        let commands = MPRemoteCommandCenter.shared()
        commands.changeRepeatModeCommand.currentRepeatType = CarPlayRepeatMapping.toRemote(player.repeatMode).mpRepeatType
        commands.changeShuffleModeCommand.currentShuffleType = CarPlayShuffleMapping.toRemote(player.shuffled).mpShuffleType
        if player.isPlaying { closed = false }
        guard !closed, let item = player.engine.currentItem else {
            center.nowPlayingInfo = nil
            center.playbackState = .stopped
            updateHeart(nil)
            return
        }
        // A live station shows what it has on air, with "Artist · Station" under it, and the
        // song's artwork when the station sends one.
        let live = item.isRadioStation ? LiveTitleBoard.shared.shown(item.trackId) : nil
        let picture = artworkKey(item, live)
        if artworkFor != picture { loadArtwork(item, live, key: picture) }
        let buttons = RemoteButtons.of(player.engine.queue.items.map(\.trackId), current: player.index)
        // A live station connecting counts as on, so its Stop shows while it gets going.
        let playing = live == nil ? player.isPlaying : player.liveOn
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: live?.title ?? item.title,
            MPMediaItemPropertyArtist: live?.subtitle ?? item.artist,
            MPMediaItemPropertyAlbumTitle: live == nil ? item.album : "",
            MPNowPlayingInfoPropertyElapsedPlaybackTime: player.elapsed,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? Double(live == nil ? player.engine.pace.speed : 1) : 0.0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: Double(live == nil ? player.engine.pace.speed : 1),
            MPNowPlayingInfoPropertyPlaybackQueueIndex: player.index,
            MPNowPlayingInfoPropertyPlaybackQueueCount: player.engine.queue.count,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            MPNowPlayingInfoPropertyIsLiveStream: buttons.live,
        ]
        if buttons.showsDuration { info[MPMediaItemPropertyPlaybackDuration] = player.duration }
        if let track = item.trackNo { info[MPMediaItemPropertyAlbumTrackNumber] = track }
        if let disc = item.discNo { info[MPMediaItemPropertyDiscNumber] = disc }
        if item.explicit { info[MPMediaItemPropertyIsExplicit] = true }
        if let artwork {
            info[MPMediaItemPropertyArtwork] = artwork
        }

        updateAnimatedArtwork()

        for (key, value) in animatedArtwork {
            info[key] = value
        }

        center.nowPlayingInfo = info
        center.playbackState = playing ? .playing : .paused
        applyButtons(buttons)
        updateHeart(item)
    }

    /// While another device is controlled the lock screen shows what plays there, where it is
    /// and whether it plays, and its buttons act there. The audio session is left as it is.
    private func publishRemote(_ remote: RemotePlayback) {
        let center = MPNowPlayingInfoCenter.default()
        let commands = MPRemoteCommandCenter.shared()
        let device = remote.device
        commands.changeRepeatModeCommand.currentRepeatType = CarPlayRepeatMapping.toRemote(ConnectRepeat.mode(device.repeatMode)).mpRepeatType
        commands.changeShuffleModeCommand.currentShuffleType = device.shuffle ? .items : .off
        guard let current = device.current else {
            center.nowPlayingInfo = [MPMediaItemPropertyTitle: device.name, MPNowPlayingInfoPropertyPlaybackRate: 0.0]
            center.playbackState = .paused
            return
        }
        let live = current.kind == ConnectTrackKind.radio
        let key = "remote|\(device.deviceId)|\(current.coverArtId ?? "")"
        if artworkFor != key {
            artworkFor = key
            artwork = nil
            if let coverId = current.coverArtId, let client = player.session.client {
                let isOnline = current.kind == ConnectTrackKind.outside
                let sourceId = player.session.inUse?.sourceId
                Task {
                    guard let image = await Covers.shared.image(coverId, size: 512, client: client, online: isOnline,
                                                                signedInSource: sourceId),
                          artworkFor == key else { return }
                    artwork = Self.artwork(image)
                    publish()
                }
            }
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: live ? (current.stationName ?? current.title) : current.title,
            MPMediaItemPropertyArtist: [current.artist, device.name].filter { !$0.isEmpty }.joined(separator: " · "),
            MPMediaItemPropertyAlbumTitle: current.album,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(remote.positionMs) / 1_000,
            MPNowPlayingInfoPropertyPlaybackRate: device.playing ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            MPNowPlayingInfoPropertyIsLiveStream: live,
        ]
        if !live, current.durationMs > 0 { info[MPMediaItemPropertyPlaybackDuration] = Double(current.durationMs) / 1_000 }
        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        center.nowPlayingInfo = info
        center.playbackState = device.playing ? .playing : .paused
        shownButtons = nil
        commands.changePlaybackPositionCommand.isEnabled = !live
        commands.nextTrackCommand.isEnabled = !live
        commands.previousTrackCommand.isEnabled = !live
        commands.pauseCommand.isEnabled = true
        commands.togglePlayPauseCommand.isEnabled = true
        commands.stopCommand.isEnabled = live
        commands.changeRepeatModeCommand.isEnabled = !live
        commands.changeShuffleModeCommand.isEnabled = !live
        updateHeart(nil)
    }

    /// Turns the lock screen's buttons on and off for what plays: a live station cannot be
    /// moved through, its Next and Previous stop at the ends of its list, and its transport is
    /// Stop.
    private func applyButtons(_ buttons: RemoteButtons) {
        guard buttons != shownButtons else { return }
        shownButtons = buttons
        let commands = MPRemoteCommandCenter.shared()
        commands.changePlaybackPositionCommand.isEnabled = buttons.changePosition
        commands.seekForwardCommand.isEnabled = buttons.seek
        commands.seekBackwardCommand.isEnabled = buttons.seek
        commands.skipForwardCommand.isEnabled = buttons.skipInterval
        commands.skipBackwardCommand.isEnabled = buttons.skipInterval
        commands.nextTrackCommand.isEnabled = buttons.next
        commands.previousTrackCommand.isEnabled = buttons.previous
        commands.pauseCommand.isEnabled = buttons.pause
        commands.togglePlayPauseCommand.isEnabled = buttons.togglePlayPause
        commands.stopCommand.isEnabled = buttons.stop
        commands.changeRepeatModeCommand.isEnabled = !buttons.live
        commands.changeShuffleModeCommand.isEnabled = !buttons.live
    }

    /// Takes everything off the lock screen, as Close does.
    func clear() {
        closed = true
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        MPNowPlayingInfoCenter.default().playbackState = .stopped
    }

    /// The covers a live station's lock screen picture can come from, best first.
    private func liveSources(_ item: QueueItem, _ live: LiveShown) -> [LiveCoverSource] {
        liveCoverSources(octo: LiveLookup.shared.cover(live.onAir), shown: live, serverCover: item.artwork)
    }

    /// What the picture on the lock screen is for: the entry, and for a live station the covers
    /// it can show.
    private func artworkKey(_ item: QueueItem, _ live: LiveShown?) -> String {
        let covers = live.map { liveSources(item, $0).map { "\($0)" }.joined(separator: ",") } ?? ""
        return "\(item.entryId ?? item.trackId)|\(covers)"
    }

    /// The lock screen and car pictures are drawn about 512 px wide. A live station shows the
    /// song on air's cover in Octo, else the artwork it sent, else its logo, else its server
    /// cover; the tile Octo draws for it shows at once until one of them loads.
    private func loadArtwork(_ item: QueueItem, _ live: LiveShown?, key: String) {
        let entry = item.entryId ?? item.trackId
        let session = player.session
        if let live {
            let sources = liveSources(item, live)
            // A new station shows its drawn tile at once; a new song keeps the picture it has
            // until a better one is ready.
            if artworkEntry != entry || artwork == nil { artwork = Self.artwork(drawnStationTile(live.station, pixels: 512)) }
            artworkEntry = entry
            artworkFor = key
            if let best = sources.first, let quick = cachedLiveCover(best, pixels: 512) {
                artwork = Self.artwork(quick)
                return
            }
            Task {
                let found = await loadFirstLiveCover(sources, pixels: 512, client: session.client)
                guard artworkFor == key else { return }
                artwork = Self.artwork(found?.1 ?? drawnStationTile(live.station, pixels: 512))
                publish()
            }
            return
        }
        if artworkEntry != entry { artwork = nil }
        artworkEntry = entry
        artworkFor = key
        let reference = item.artwork
        Task {
            var image: UIImage?
            if ArtworkRef.decode(reference) != nil {
                image = await ArtworkCache.shared.image(reference, px: 512, client: session.client, signedInSource: session.inUse?.sourceId)
            } else if let coverId = reference, let client = session.client {
                image = await Covers.shared.image(coverId, size: 512, client: client, online: item.isFind,
                                                  signedInSource: session.inUse?.sourceId)
            }
            guard let image, artworkFor == key else { return }
            artwork = Self.artwork(image)
            publish()
        }
    }

    // MARK: Animated artwork
    /// Updates the lock screen's animated artwork when the album
    /// or its clips change, keeping the still artwork as a fallback.
    private func updateAnimatedArtwork() {
        let store = AnimatedArtStore.shared

        guard AppSettings.shared.animatedArt != .off,
              let albumId = store.albumId(of: player.current),
              let art = store.known(albumId) else {
            animatedArtwork.removeAll()
            animatedArtworkIdentity = nil
            animatedArtworkSource = nil
            return
        }

        let identity = "\(player.session.generation)|\(albumId)"

        guard animatedArtworkIdentity != identity ||
              animatedArtworkSource != art else {
            return
        }

        animatedArtworkIdentity = identity
        animatedArtworkSource = art
        animatedArtwork.removeAll()

        let supportedKeys = MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys

        let variants: [(String, LoopShape, AnimatedClip?)] = [
            (MPNowPlayingInfoProperty1x1AnimatedArtwork, .square, art.square),
            (MPNowPlayingInfoProperty3x4AnimatedArtwork, .tall, art.tall)
        ]

        for (key, shape, candidate) in variants {
            guard supportedKeys.contains(key),
                  let clip = candidate,
                  clip.playable else {
                continue
            }

            let fetcher = loopFetcher(
                for: clip,
                client: player.session.client
            )

            animatedArtwork[key] = Self.makeAnimatedArtwork(
                clip: clip,
                albumId: albumId,
                shape: shape,
                fetcher: fetcher
            )
        }

    }
    /// Gives the system the still image and local video file for
    /// an animated cover, loading each only when requested.
    nonisolated private static func makeAnimatedArtwork(
        clip: AnimatedClip,
        albumId: String,
        shape: LoopShape,
        fetcher: LoopFetcher
    ) -> MPMediaItemAnimatedArtwork {

        let files = NowPlayingLoopFiles()
        return MPMediaItemAnimatedArtwork(
            artworkID: UUID().uuidString,

            previewImageRequestHandler: { size in
                if let poster = await LoopSource.shared.poster(
                    clip,
                    albumId: albumId,
                    shape: shape,
                    fetcher: fetcher
                ) {
                    return poster
                }

                guard let file = await LoopSource.shared.file(
                    clip,
                    albumId: albumId,
                    shape: shape,
                    pixels: size,
                    fetcher: fetcher
                ),
                file.isFileURL,
                let frame = await LoopSource.shared.firstFrame(file)
                else {
                    return nil
                }

                return UIImage(cgImage: frame)
            },

            videoAssetFileURLRequestHandler: { size in
                guard let file = await LoopSource.shared.file(
                    clip,
                    albumId: albumId,
                    shape: shape,
                    pixels: size,
                    fetcher: fetcher
                ),
                file.isFileURL else {
                    return nil
                }

                return await files.retain(file)
            }
        )
    }

    // MARK: The heart

    /// The heart for a library song, the download for a song found online that was not asked
    /// for yet, nothing for no song or a station.
    func updateHeart(_ item: QueueItem?) {
        let liked = player.data?.likes.liked ?? []
        var states: [String: DownloadState] = [:]
        if let item, item.isFind, let downloads = player.data?.downloads {
            states[item.trackId] = downloads.state(serverIdOfFind(item.trackId))
        }
        let next = notificationHeart(item?.trackId, isFind: item?.isFind ?? false, liked: liked, downloads: states,
                                     add: player.data?.downloads.outsideAdd() ?? .none)
        guard next != heart else { return }
        heart = next
        onHeartChange?(next)
    }

    private func serverIdOfFind(_ trackId: String) -> String {
        isFind(trackId) ? String(trackId.dropFirst(findPrefix.count)) : trackId
    }

    // MARK: Buttons

    /// The buttons. The targets `Launch` held for presses made before the player existed come off
    /// first, so no press is answered twice.
    private func setUpCommands() {
        Launch.shared.releaseRemoteCommands()
        let commands = MPRemoteCommandCenter.shared()
        commands.playCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated {
                Diagnostics.shared.note(.remote)
                if let remote = PlayControls.remote {
                    remote.play()
                    return .success
                }
                guard let player = self?.player else { return .commandFailed }
                // Nothing to resume: no queue was kept, or none of it can play.
                if player.engine.queue.isEmpty && !player.restoring { return .noActionableNowPlayingItem }
                switch ConnectBridge.carPlayStart() {
                case .hold: return .success
                case .car: player.resume(byPerson: false)
                case .person: player.resume()
                }
                return .success
            }
        }
        commands.pauseCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated {
                Diagnostics.shared.note(.remote)
                if let remote = PlayControls.remote { remote.pause() } else { self?.player.pause() }
            }
            return .success
        }
        commands.togglePlayPauseCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated {
                Diagnostics.shared.note(.remote)
                if let remote = PlayControls.remote {
                    remote.togglePlay()
                    return .success
                }
                guard let player = self?.player else { return .commandFailed }
                // A headset or the lock screen brings back what was kept, never a shuffle of
                // everything: with nothing to resume, it says so.
                if player.engine.queue.isEmpty {
                    if !player.restoring { return .noActionableNowPlayingItem }
                    player.resume()
                    return .success
                }
                player.toggle()
                return .success
            }
        }
        commands.nextTrackCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated {
                Diagnostics.shared.note(.remote)
                if let player = self?.player { PlayControls.next(player) }
            }
            return .success
        }
        commands.previousTrackCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated {
                Diagnostics.shared.note(.remote)
                if let player = self?.player { PlayControls.previous(player) }
            }
            return .success
        }
        commands.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let position = event.positionTime
            MainActor.assumeIsolated {
                if let player = self?.player { PlayControls.seek(player, seconds: position) }
            }
            return .success
        }
        commands.likeCommand.isEnabled = false
        commands.likeCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated { self?.player.likeFromOutside() }
            return .success
        }
        commands.bookmarkCommand.isEnabled = false
        commands.bookmarkCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated { self?.player.downloadFromOutside() }
            return .success
        }
        commands.stopCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                if let remote = PlayControls.remote { return remote.stopRemote() }
                // A live station's Stop lets go of its stream and stays on the lock screen, so
                // Play reconnects to what is on air; a song's Stop closes the player.
                switch self.shownButtons?.stopDoes ?? .close {
                case .stopStream: self.player.pause()
                case .close: self.player.close()
                }
            }
            return .success
        }
        commands.dislikeCommand.isEnabled = false
        commands.ratingCommand.isEnabled = false
        commands.changeRepeatModeCommand.addTarget { [weak self] event in
            guard let event = event as? MPChangeRepeatModeCommandEvent else { return .commandFailed }
            let mode = CarPlayRepeatMapping.fromRemote(CarPlayRepeatType(event.repeatType))
            MainActor.assumeIsolated {
                if let remote = PlayControls.remote { remote.setRepeat(ConnectRepeat.of(mode)) } else { self?.player.setRepeat(mode) }
            }
            return .success
        }
        commands.changeShuffleModeCommand.addTarget { [weak self] event in
            guard let event = event as? MPChangeShuffleModeCommandEvent else { return .commandFailed }
            let on = CarPlayShuffleMapping.fromRemote(CarPlayShuffleType(event.shuffleType))
            MainActor.assumeIsolated {
                if let remote = PlayControls.remote {
                    remote.setShuffle(on)
                } else if self?.player.shuffled != on {
                    self?.player.toggleShuffle()
                }
            }
            return .success
        }
    }
}

private extension CarPlayRepeatType {
    var mpRepeatType: MPRepeatType {
        switch self {
        case .off: .off
        case .one: .one
        case .all: .all
        }
    }

    init(_ remote: MPRepeatType) {
        switch remote {
        case .one: self = .one
        case .all: self = .all
        case .off: self = .off
        @unknown default: self = .off
        }
    }
}

private extension CarPlayShuffleType {
    var mpShuffleType: MPShuffleType {
        switch self {
        case .off: .off
        case .items: .items
        case .collections: .collections
        }
    }

    init(_ remote: MPShuffleType) {
        switch remote {
        case .off: self = .off
        case .items: self = .items
        case .collections: self = .collections
        @unknown default: self = .off
        }
    }
}

/// Keeps the local video URLs handed to the system valid for the
/// lifetime of their animated artwork, independently of loop eviction.
private actor NowPlayingLoopFiles {
    private let directory = FileManager.default.temporaryDirectory
        .appendingPathComponent("now-playing-\(UUID().uuidString)", isDirectory: true)

    private var retained: [URL: URL] = [:]

    func retain(_ source: URL) -> URL? {
        guard source.isFileURL else { return nil }

        let manager = FileManager.default

        if let file = retained[source],
           manager.fileExists(atPath: file.path) {
            return file
        }

        let target = directory.appendingPathComponent(
            "\(UUID().uuidString)-\(source.lastPathComponent)"
        )

        do {
            try manager.createDirectory(
                at: directory,
                withIntermediateDirectories: true
            )

            do {
                try manager.linkItem(at: source, to: target)
            } catch {
                try manager.copyItem(at: source, to: target)
            }

            retained[source] = target
            return target
        } catch {
            try? manager.removeItem(at: target)
            return nil
        }
    }

    deinit {
        try? FileManager.default.removeItem(at: directory)
    }
}
