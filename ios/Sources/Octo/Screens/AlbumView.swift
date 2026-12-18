import OctoKit
import SwiftUI

// MARK: Album

/// An album's page: the cover, the title and who it is by, the details, Play and Shuffle with
/// the heart and More (sharing, downloading and the rest) after them, then its songs disc by
/// disc and more by the artist.
struct AlbumView: View {
    let album: Album
    @Environment(Library.self) private var library
    @Environment(LibraryState.self) private var state
    @Environment(LibraryActions.self) private var actions
    @Environment(Session.self) private var session
    @Environment(Downloads.self) private var downloads
    @Environment(Accounts.self) private var accounts
    @Environment(Router.self) private var router
    @State private var shown: LibraryAlbum?
    @State private var tracks: [LibraryTrack] = []
    /// The server's listing for the album in view, once asked: songs found online join the
    /// library's in their places.
    @State private var serverSongs: [LibraryTrack] = []
    /// Which album and server `serverSongs` belongs to, so a new album or server starts clear.
    @State private var serverKey = ""
    /// Bumped when a downloaded find arrives so the server listing is asked again.
    @State private var serverRound = 0
    /// Which `album.id` has finished `library.resolveAlbum`, so the online fallback waits for it.
    @State private var resolvedAlbumId: String?
    @State private var arrivalTask: Task<Void, Never>?
    @State private var more: [LibraryAlbum] = []
    @State private var highlight: String?
    @State private var onlyMine = false
    @State private var online: Album?
    /// The server album the page shares, once the look-up finds one.
    @State private var shareAlbumId: String?
    @State private var animated = AnimatedArtStore.shared
    /// The header's cover is on screen.
    @State private var coverShown = false
    /// The album on the server in use that most of the page's songs come from.
    @State private var serverAlbum: String?
    /// How the server's fill-in of the songs the library lacks stands, for the album in view and
    /// for an album the library does not hold.
    @State private var fillIn: AlbumFillInPhase = .settled
    @State private var onlineFillIn: AlbumFillInPhase = .settled
    /// Whether the fill-in line has shown on this visit, so its space stays and nothing below it
    /// moves when it goes.
    @State private var fillInShown = false
    @Environment(Player.self) private var player
    @Environment(\.tabWake) private var tabWake
    @Environment(\.shellAwake) private var fallbackAwake

    private var awake: Bool { tabWake?.awake ?? fallbackAwake }

    private var currentServerKey: String { "\(shown?.id ?? "")|\(session.activeId ?? "")" }

    /// The server's listing with songs found online in their places, when it lists any.
    private var whole: [LibraryTrack]? {
        guard !serverKey.isEmpty, serverKey == currentServerKey, serverSongs.contains(where: \.isFound) else { return nil }
        var adoptions: [String: String] = [:]
        for (serverId, trackId) in downloads.adoptions ?? [:] { adoptions[findId(serverId)] = trackId }
        return wholeAlbum(tracks, server: serverSongs, adoptions: adoptions)
    }

    /// The songs the page lists: the whole album with its finds, unless only the library's are
    /// wanted.
    private var listed: [LibraryTrack] {
        if let whole, !onlyMine, !libraryOnly { return whole }
        return tracks
    }

    /// The setting that leaves songs found online out everywhere.
    private var libraryOnly: Bool { AppSettings.shared.player.libraryOnly(session.outsideMusic) }

    /// Whether the page lists songs found online among the library's.
    private var mixed: Bool { whole != nil && !onlyMine && !libraryOnly }

    private var finds: [LibraryTrack] { (whole ?? []).filter(\.isFound) }

    /// The fill-in's line, unless songs found online are left out here anyway.
    private var fillInLine: String? { onlyMine || libraryOnly ? nil : albumFillInLine(fillIn) }

    /// The places held among the rows for songs still being found, by row.
    private func heldPlaces(_ list: [LibraryTrack], album: LibraryAlbum) -> SlotPlaces? {
        guard fillIn == .finding, !onlyMine, !libraryOnly else { return nil }
        let places = slotPlaces(albumSlots(list, listed: album.songCount, disc: \.discNo, track: \.trackNo), disc: \.discNo)
        return places.isEmpty ? nil : places
    }

    var body: some View {
        LibraryList {
            if let shown {
                header(shown)
                songs(shown)
                if !more.isEmpty {
                    Shelf(title: "More by \(shown.artist)") {
                        ForEach(more) { other in AlbumCard(album: other.asAlbum, library: other) }
                    }
                    .padding(.top, 16)
                }
            } else if let online {
                OnlineAlbum(album: online, fillIn: libraryOnly ? .settled : onlineFillIn)
            }
        }
        .barClearance()
        .inlineTitle(shown?.title ?? online?.name ?? album.name)
        .pageArtwork(.album(album), shown.flatMap { coverRef(of: $0.artwork) } ?? album.coverArt)
        .selectableSongs(state.pickables(listed), tracks: listed)
        .libraryRefreshable {}
        .task(id: "\(album.id)|\(library.stamp(.library, .ratings, .finds))") { await read() }
        .task(id: "\(shown?.id ?? "")|\(library.stamp(.library))|\(session.activeId ?? "")|\(serverRound)") { await askServer() }
        .task(id: "\(album.id)|\(resolvedAlbumId == album.id && shown == nil)|\(session.activeId ?? "")") { await askOnline() }
        .task(id: "\(shown?.id ?? "")|\(state.canShare)") { await lookUpShareAlbum() }
        .task(id: loopAlbumId) { _ = await animated.want(loopAlbumId) }
        .onChange(of: downloads.arrived) { _, _ in
            guard !finds.isEmpty else { return }
            arrivalTask?.cancel()
            arrivalTask = Task {
                try? await Task.sleep(for: .milliseconds(1_500))
                guard !Task.isCancelled else { return }
                serverRound += 1
            }
        }
        .onDisappear { arrivalTask?.cancel() }
    }

    /// Finds the server album most of the page's songs came from; "Share" is hidden while it
    /// looks and when it finds none.
    private func lookUpShareAlbum() async {
        shareAlbumId = nil
        guard state.canShare, let id = shown?.id else { return }
        let found = await state.data.controls.shareableAlbumId(id)
        if !Task.isCancelled { shareAlbumId = found }
    }

    private func read() async {
        guard let found = await library.resolveAlbum(album.id) else {
            guard !Task.isCancelled else { return }
            shown = nil
            serverSongs = []
            serverKey = ""
            if online?.id != album.id { online = nil }
            resolvedAlbumId = album.id
            return
        }
        let loadedTracks = await library.albumTracks(found.id)
        guard !Task.isCancelled else { return }
        if shown?.id != found.id {
            serverSongs = []
            serverKey = ""
        }
        tracks = loadedTracks
        shown = found
        online = nil
        resolvedAlbumId = album.id
        serverAlbum = await state.data.controls.shareableAlbumId(found.id)
        more = await library.artistAlbums(found.artistId)
            .filter { $0.id != found.id }
            .sorted { a, b in
                let ya = a.year ?? 0, yb = b.year ?? 0
                return ya != yb ? ya > yb : a.sortKey < b.sortKey
            }
        highlight = await mainSong(found)
    }

    /// Asks the signed-in server for an album the local library does not hold yet and, while the
    /// server is still finding the songs it lacks, asks again on the widening fill-in schedule.
    private func askOnline() async {
        guard resolvedAlbumId == album.id, shown == nil, let client = session.client else { return }
        let targetId = album.id
        let targetServer = session.activeId
        if online?.id != targetId {
            online = nil
            onlineFillIn = .settled
        }
        guard online == nil || online?.octoFillInPending == true else { return }
        func stillAsked() -> Bool {
            !Task.isCancelled && resolvedAlbumId == targetId && shown == nil && session.activeId == targetServer
                && (online?.id == nil || online?.id == targetId)
        }
        await pollAlbumFillIn(
            pending: \.octoFillInPending,
            ask: { try? await client.album(targetId) },
            show: { full in
                guard stillAsked() else { return }
                animated.note(full.id, full.animatedArt)
                online = full
            },
            phase: { phase in
                guard stillAsked() else { return }
                onlineFillIn = phase
            }
        )
    }

    /// Asks the signed-in Octo server for this album's listing and, while the server is still
    /// finding the songs the library lacks, asks again on the widening fill-in schedule. Kept in
    /// its own task so `.finds` updates from storing resolved finds never re-trigger polling. Songs
    /// that arrive while the queue still plays what the page showed join it.
    private func askServer() async {
        guard let found = shown else { return }
        let key = "\(found.id)|\(session.activeId ?? "")"
        if key != serverKey {
            serverSongs = []
            serverKey = key
            fillIn = .settled
            fillInShown = false
        }
        let trackIds = await library.albumTracks(found.id).map(\.id)
        guard !Task.isCancelled, asksAlbumFillIn(librarySongs: trackIds.count) else { return }
        await pollAlbumFillIn(
            pending: \.pending,
            ask: { try? await state.data.discovery.libraryAlbum(trackIds) },
            show: { listing in
                guard serverKey == key, currentServerKey == key else { return }
                let before = listed.map(\.id)
                serverSongs = outsideAlbumSongs(listing.sent, listing.resolved)
                let now = listed
                if now.map(\.id) != before, !onlyMine, !libraryOnly { topUpQueue(shown: before, album: now) }
            },
            phase: { phase in
                guard serverKey == key, currentServerKey == key else { return }
                fillIn = phase
                if phase == .finding { fillInShown = true }
            }
        )
    }

    /// Songs that arrived while the queue still plays what the page showed (`shown`, by id) join it
    /// as the album's own: in album order after the album song before each, or shuffled among the
    /// songs still to come.
    private func topUpQueue(shown: [String], album: [LibraryTrack]) {
        guard let current = player.currentItem, case .played = current.source else { return }
        let queue = player.engine.queue
        let queued = queue.trackIds
        guard stillPlayingFromAlbum(shown: shown, queued: queued, current: current.trackId) else { return }
        let upcoming = queue.upcoming().compactMap { queue.items.indices.contains($0) ? queue.items[$0].trackId : nil }
        let runs = albumQueueTopUp(album, id: \.id, queued: Set(queued), current: current.trackId, upcoming: upcoming, shuffled: queue.shuffle)
        for run in runs {
            player.insertFromList(run.songs.map(\.queueSong), after: run.after, source: current.source)
        }
    }

    /// The album's main song: of its songs, the one that comes first in the artist's top songs on
    /// the server, by id, else by title (features left out) and artist.
    private func mainSong(_ found: LibraryAlbum) async -> String? {
        guard let client = session.client, !tracks.isEmpty, !found.artist.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        let key = "\(client.credentials.username)@\(client.baseURL.absoluteString)|\(SongIdentity.key(found.artist))"
        let ranked: [TopSongRef]
        if let kept = TopSongsKept.byKey[key] {
            ranked = kept
        } else {
            let top: [Song]?
            if session.profile?.has("octoTopSongs") == true,
               let answer = try? await client.artistTopSongs(artist: found.artist, id: tracks.first?.serverArtistId,
                                                             count: albumHighlightRanked) {
                top = answer.songs
            } else {
                top = try? await client.topSongs(artist: found.artist, count: albumHighlightRanked)
            }
            // Nothing kept when the server could not be reached, so it is asked again next time.
            guard let top else { return nil }
            ranked = top.map { TopSongRef(id: $0.id, title: $0.title, artist: $0.artist ?? $0.byline) }
            TopSongsKept.byKey[key] = ranked
        }
        let hit = albumHighlight(tracks.map { (id: $0.nativeId, title: $0.title, artist: $0.artist) }, ranked)
        return hit.flatMap { native in tracks.first { $0.nativeId == native }?.id }
    }

    private func details(_ album: LibraryAlbum) -> [String] {
        let count = mixed ? listed.count : album.songCount
        let length = mixed ? Int(listed.reduce(0) { $0 + $1.durationMs } / 1_000) : Int(album.durationMs / 1_000)
        return [album.year.map(String.init), songsCount(count), asLength(length)].compactMap { $0 }
    }

    /// The album on the server in use whose animated art the header plays: the one its songs'
    /// server copies come from, or the server's own album the page shows.
    private var loopAlbumId: String? { serverAlbum ?? online?.id }

    /// Under the cover: the title, who it is by, the details (year, songs, length, genre, rating,
    /// how much is in the library), then Play and Shuffle with the heart and More after them.
    /// Sharing, downloading, adding the missing songs and Only my songs are in More.
    @ViewBuilder
    private func header(_ album: LibraryAlbum) -> some View {
        VStack(spacing: 0) {
            ArtCover(artwork: album.artwork, size: 240, radius: 10)
                .overlay {
                    if let clip = AppSettings.shared.animatedArt.onAlbumPage(animated.known(loopAlbumId)) {
                        CoverLoop(clip: clip, albumId: loopAlbumId, side: 240, radius: 10, shown: coverShown && awake)
                    }
                }
                .onAppear { coverShown = true }
                .onDisappear { coverShown = false }
                .octoShadow(0.35, radius: 10, y: 4)
                .frame(maxWidth: .infinity)
            Text(album.title)
                .font(.octoTitle)
                .multilineTextAlignment(.center)
                .bigTitle()
                .padding(.top, 20)
            Button { router.go(.artist(id: album.artistId, name: album.artist)) } label: {
                Text(album.artist).font(.octoBody).foregroundStyle(OctoColor.accent)
            }
            .buttonStyle(.plain)
            .padding(.top, 4)
            FactsLine(facts: fullDetails(album))
                .padding(.top, 6)
            if fillInShown && (fillInLine != nil || finds.isEmpty) { FillInLineView(line: fillInLine) }
            HStack(spacing: 8) {
                PlayShuffle(enabled: !listed.isEmpty) {
                    actions.play(listed, source: album.title)
                } shuffle: {
                    actions.play(listed, shuffled: true, source: album.title)
                }
                HStack(spacing: 0) {
                    FavoriteHeart(on: state.favoriteAlbumIds.contains(album.id)) {
                        actions.setFavorite(album: album.id, !state.favoriteAlbumIds.contains(album.id))
                    }
                    .frame(width: 48, height: 48)
                    GlassMoreMenu(quiet: true) { moreItems(album) }
                }
            }
            .frame(maxWidth: 520)
            .padding(.top, 14)
            .padding(.trailing, -16)
        }
        .padding(.horizontal, 20)
        .padding(.top, detailTopGap)
        .padding(.bottom, 12)
    }

    /// The details line: year, songs and length, then the genre and the average rating when the
    /// songs have them, then how many of the songs are in the library while some are not.
    private func fullDetails(_ album: LibraryAlbum) -> [String] {
        let genre = albumGenre(tracks.map(\.genre))
        let average = averageRating(tracks.map { state.rating(of: $0) })
        let note = finds.isEmpty ? nil : albumLibraryNote(inLibrary: tracks.count, songs: (whole ?? tracks).count)
        return details(album) + [genre, average.map { "★ \(starsText($0)) average" }, note].compactMap { $0 }
    }

    /// The album's other actions, in More.
    @ViewBuilder
    private func moreItems(_ album: LibraryAlbum) -> some View {
        let serverOnly = tracks.filter { !$0.onPhone }
        if state.canShare && shareAlbumId != nil {
            Menu {
                ShareLinkItems(target: .album(album.id), title: album.title, heading: "Share \"\(album.title)\"")
            } label: {
                Label("Share", systemImage: OctoIcon.share.symbol)
            }
        }
        if !serverOnly.isEmpty {
            let held = serverOnly.filter { state.kept($0.id) != nil }.count
            let done = serverOnly.filter { state.kept($0.id)?.status == .done }.count
            let failed = serverOnly.filter { state.kept($0.id)?.status == .failed }.map(\.id)
            let retries = albumDownloadRetries(songs: serverOnly.count, held: held, done: done, failed: failed.count)
            // The page's songs outside the library, as its library note counts them.
            let outside = finds.isEmpty ? 0 : max(0, (whole ?? tracks).count - tracks.count)
            Button {
                if retries { state.offline.retry(failed) } else { state.offline.download(serverOnly.map(\.id)) }
            } label: {
                Label(albumDownloadLabel(songs: serverOnly.count, held: held, done: done, outside: outside, failed: failed.count),
                      systemImage: (retries || held < serverOnly.count ? OctoIcon.download : (done < serverOnly.count ? .downloading : .downloaded)).symbol)
            }
            .disabled(!retries && held >= serverOnly.count)
        }
        if !finds.isEmpty {
            addMissing
            if !libraryOnly {
                Toggle(isOn: $onlyMine) { Label("Only my songs", systemImage: OctoIcon.library.symbol) }
            }
        }
        if let genre = albumGenre(tracks.map(\.genre)) {
            Button { router.go(.library(.genre(genre))) } label: { Label("Go to \(genre)", systemImage: OctoIcon.genres.symbol) }
        }
    }

    /// Asks the server to add every song on the album it lacks, not asked for yet. An account with no
    /// add on this server reads why in its place.
    @ViewBuilder
    private var addMissing: some View {
        let add = accounts.family.outside.add
        let waiting = finds.filter { downloads.state($0.asSong.id) == .none }
        if !albumAddShown(add) {
            if add == .none {
                Button {} label: { Label(refusalNote(downloads.outsideMusic, add), systemImage: OctoIcon.info.symbol) }
                    .disabled(true)
            }
        } else if !waiting.isEmpty {
            Button {
                Task {
                    var announced = false
                    for song in waiting.map(\.asSong) {
                        if !(await downloads.addOutside(song, announceError: !announced).asked) { announced = true }
                    }
                }
            } label: {
                Label(addMissingLabel(missing: waiting.count), systemImage: OctoIcon.addToLibrary.symbol)
            }
        } else if finds.contains(where: { downloads.state($0.asSong.id) == .requested }) {
            Button { router.showServerDownloads() } label: {
                Label(downloads.keepsLog ? "Adding, show downloads" : "Adding", systemImage: OctoIcon.downloading.symbol)
            }
            .disabled(!downloads.keepsLog)
        }
    }

    @ViewBuilder
    private func songs(_ album: LibraryAlbum) -> some View {
        let list = listed
        let discs = discGroups(list)
        let numbered = hasTrackNumbers(list.map(\.trackNo))
        let places = heldPlaces(list, album: album)
        ForEach(discs, id: \.number) { disc in
            if discs.count > 1 {
                Text("Disc \(disc.number)")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(OctoColor.textMuted)
                    .padding(.leading, 20)
                    .padding(.top, 16)
                    .padding(.bottom, 4)
            }
            ForEach(disc.items) { item in
                let track = item.track
                ForEach(places?.before[item.position] ?? [], id: \.self) { FillInSlotRow(track: $0) }
                TrackRow(track: track, lead: numbered ? .number(track.trackNo) : .artwork, subtitle: track.artist == album.artist ? "" : track.artist,
                         context: SongMenuContext(albumId: album.id), ownership: mixed, highlighted: track.id == highlight) {
                    actions.play(list, from: item.position, source: album.title)
                }
                ForEach(places?.after[item.position] ?? [], id: \.self) { FillInSlotRow(track: $0) }
            }
        }
    }

    private struct IndexedAlbumTrack: Identifiable {
        let id: String
        let position: Int
        let track: LibraryTrack
    }

    /// Songs by disc (no disc number counts as disc 1), discs in the order they first appear.
    /// Row keys stay stable by track id (with an occurrence suffix if duplicates exist) so tracks
    /// joining ahead do not shift existing rows' identity.
    private func discGroups(_ list: [LibraryTrack]) -> [(number: Int, items: [IndexedAlbumTrack])] {
        var order: [Int] = []
        var groups: [Int: [IndexedAlbumTrack]] = [:]
        var seen: [String: Int] = [:]
        for (position, track) in list.enumerated() {
            let disc = track.discNo ?? 1
            let occurrence = seen[track.id, default: 0]
            seen[track.id] = occurrence + 1
            let key = occurrence == 0 ? track.id : "\(track.id)#\(occurrence)"
            if groups[disc] == nil { order.append(disc) }
            groups[disc, default: []].append(IndexedAlbumTrack(id: key, position: position, track: track))
        }
        return order.map { ($0, groups[$0] ?? []) }
    }
}

/// The artists' top songs read for marking albums' main songs, by server, user and artist,
/// bounded so long sessions never accumulate entries indefinitely.
@MainActor
enum TopSongsKept {
    static var byKey = CappedMap<String, [TopSongRef]>(capacity: 200)

    static func clear() {
        byKey.removeAll()
    }
}

/// The fill-in's quiet line under an album's details, read out when it changes. With no line (the
/// songs came) it keeps its space, so nothing below it moves, unless the library note under the
/// details has taken that space.
private struct FillInLineView: View {
    let line: String?

    var body: some View {
        Text(line ?? " ")
            .font(.octoCaption)
            .foregroundStyle(OctoColor.textMuted)
            .multilineTextAlignment(.center)
            .opacity(line == nil ? 0 : 1)
            .accessibilityHidden(line == nil)
            .padding(.top, 4)
            .onChange(of: line) { _, now in
                if let now { AccessibilityNotification.Announcement(now).post() }
            }
    }
}

/// The place held for a song still being found: its track number and the faint, slowly breathing
/// bar of a title, the height of a song row. Not a song, so nothing to tap; VoiceOver says which
/// track it holds.
private struct FillInSlotRow: View {
    let track: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dim = false

    var body: some View {
        HStack(spacing: 12) {
            Text(String(track))
                .font(.octoCaption.monospacedDigit())
                .foregroundStyle(OctoColor.textMuted)
                .frame(width: 28, alignment: .trailing)
            Capsule().fill(OctoInkColor.quaternary).frame(width: [150, 118, 170, 132][track % 4], height: 11)
            Spacer(minLength: 0)
        }
        .opacity(dim ? 0.45 : 1)
        .padding(.horizontal, ListRow.side)
        .padding(.vertical, 4)
        .frame(minHeight: 56)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(albumFillInSlotSpoken(track))
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) { dim = true }
        }
    }
}

/// An album the library does not hold, as the server lists it, with the fill-in's line and the
/// places held for songs still being found.
private struct OnlineAlbum: View {
    let album: Album
    var fillIn: AlbumFillInPhase = .settled
    @Environment(Player.self) private var player
    @Environment(\.tabWake) private var tabWake
    @Environment(\.shellAwake) private var fallbackAwake
    @State private var animated = AnimatedArtStore.shared
    @State private var coverShown = false
    @State private var lineShown = false

    private var awake: Bool { tabWake?.awake ?? fallbackAwake }

    private var heldPlaces: SlotPlaces? {
        guard fillIn == .finding else { return nil }
        let places = slotPlaces(albumSlots(album.song, listed: album.songCount, disc: \.discNumber, track: \.track), disc: \.discNumber)
        return places.isEmpty ? nil : places
    }

    private struct IndexedOnlineSong: Identifiable {
        let id: String
        let position: Int
        let song: Song
    }

    private var indexedSongs: [IndexedOnlineSong] {
        var seen: [String: Int] = [:]
        return album.song.enumerated().map { position, song in
            let occurrence = seen[song.id, default: 0]
            seen[song.id] = occurrence + 1
            return IndexedOnlineSong(id: "\(song.id)#\(occurrence)", position: position, song: song)
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            BadgedCover(id: album.coverArt, size: 240, radius: 10, external: album.isExternal)
                .overlay {
                    if let clip = AppSettings.shared.animatedArt.onAlbumPage(animated.known(album.id)) {
                        CoverLoop(clip: clip, albumId: album.id, side: 240, radius: 10, shown: coverShown && awake)
                    }
                }
                .onAppear { coverShown = true }
                .onDisappear { coverShown = false }
                .octoShadow(0.35, radius: 10, y: 4)
            Text(album.name).font(.octoTitle).multilineTextAlignment(.center).bigTitle().padding(.top, 20)
            Text(album.byline).font(.octoBody).foregroundStyle(OctoColor.textSecondary).padding(.top, 4)
            if lineShown { FillInLineView(line: albumFillInLine(fillIn)) }
            PlayButtons(songs: album.song).padding(.top, 14)
        }
        .padding(.horizontal, 20)
        .padding(.top, detailTopGap)
        .padding(.bottom, 12)
        .onChange(of: fillIn, initial: true) { _, now in
            if now == .finding { lineShown = true }
        }
        let places = heldPlaces
        ForEach(indexedSongs) { item in
            ForEach(places?.before[item.position] ?? [], id: \.self) { FillInSlotRow(track: $0) }
            SongRow(song: item.song, list: album.song, position: item.position, showsCover: false, number: item.song.track ?? item.position + 1,
                    subtitle: item.song.byline == album.byline ? "" : item.song.byline, offersAdd: true)
            ForEach(places?.after[item.position] ?? [], id: \.self) { FillInSlotRow(track: $0) }
        }
    }
}

// MARK: Artist

/// An artist's page: the picture and name, Radio, the heart, Play and Shuffle, their songs, top
/// songs from the server, albums on their shelves, the biography and similar artists.
struct ArtistView: View {
    let id: String
    let name: String
    @Environment(Library.self) private var library
    @Environment(LibraryState.self) private var state
    @Environment(LibraryActions.self) private var actions
    @Environment(Session.self) private var session
    @Environment(Downloads.self) private var downloads
    @Environment(ArtistExtrasSource.self) private var extrasSource
    @State private var artist: LibraryArtist?
    @State private var songs: [LibraryTrack] = []
    @State private var albums: [LibraryAlbum] = []
    @State private var top: [LibraryTrack] = []
    @State private var offersAdd = false
    @State private var biography: String?
    @State private var similar: [(id: String, name: String, coverArt: String?, library: LibraryArtist?)] = []
    @State private var allSongs = false
    @State private var moreAbout = false
    @State private var aboutClipped = false
    @State private var read = false
    /// The order the albums shown are in.
    @State private var albumsOrder: ListOrder?
    /// Their releases outside the library, and the server that listed them.
    @State private var outside: OutsideShelves?
    /// The server's latest answer, which `outside` comes to without moving what is on screen.
    @State private var latest: OutsideAnswer?
    @State private var round = 0
    @State private var sights = AlbumSights<ReleaseGroup>()
    @State private var width: CGFloat = 390
    @State private var screenBottom: CGFloat = 852
    @Environment(\.duoFold) private var fold

    private var columns: [GridItem] {
        let count = AdaptiveGrid.layout(containerWidth: Double(width), fold: fold).columns
        return Array(repeating: GridItem(.flexible(), spacing: 14, alignment: .top), count: count)
    }

    var body: some View {
        let order = state.order(.artistAlbums)
        ScrollViewReader { proxy in
            LibraryList {
                header
                if !songs.isEmpty { songsSection }
                if !top.isEmpty { topSection }
                shelves
                outsideShelves
                if let biography { aboutSection(biography).notesReached(screenBottom: screenBottom) { sights.noteAfter("about", $0, join: joinAlbums) } }
                if !similar.isEmpty { similarSection.notesReached(screenBottom: screenBottom) { sights.noteAfter("similar", $0, join: joinAlbums) } }
                Color.clear.frame(height: 20)
            }
            .onScrollGeometryChange(for: Bool.self) { $0.contentSize.height > $0.containerSize.height } action: { _, now in sights.noteScrolls(now) }
            .topOnNewOrder(albumsOrder) { proxy.scrollTo("albums", anchor: .top) }
        }
        .barClearance()
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).maxY } action: { screenBottom = $0 }
        .background { albumsFollow }
        .inlineTitle(artist?.name ?? name)
        .pageArtwork(.artist(id: id, name: name), artist.flatMap { coverId(of: $0.artwork) })
        .libraryRefreshable { await askAgain() }
        .task(id: "\(id)|\(library.stamp(.library, .plays))|\(order.by.id)|\(order.descending)") { await readAll() }
        .onChange(of: downloads.arrived) { _, _ in
            // A top song downloaded from here turns into a library song once its check has landed.
            Task {
                try? await Task.sleep(for: .milliseconds(1_500))
                if top.contains(where: { $0.isFound && downloads.state($0.asSong.id) == .done }) { await askAgain() }
            }
        }
    }

    private func readAll() async {
        let found = await library.resolveArtist(id, name: name)
        artist = found
        if let found {
            songs = await library.artistTracks(found.id)
            let sorted = await library.sortedAlbums(state.order(.artistAlbums), artistId: found.id)
            albums = sorted.items
            albumsOrder = sorted.order
        }
        read = true
        await readExtras()
    }

    /// A pull: what the server said about the artist is forgotten and asked for again.
    private func askAgain() async {
        guard let artist else { return }
        extrasSource.forget(artist.id)
        await readExtras(pulled: true)
    }

    /// Top songs, the biography and similar artists, from the server, and beside them their releases outside
    /// the library, which the server answers more slowly. A missing answer keeps the shelves shown.
    private func readExtras(pulled: Bool = false) async {
        guard let artist else { return }
        if outside == nil, let kept = extrasSource.keptOutside(artist) { outside = kept.shown }
        async let shelves = extrasSource.outsideFor(artist)
        if var extras = await extrasSource.forArtist(artist) {
            if AppSettings.shared.player.libraryOnly(session.outsideMusic) { extras = extras.inLibraryOnly() }
            top = extras.topSongs
            // Once offered, kept while the page is open, so lengths do not shift when the last find
            // turns into a library song.
            offersAdd = offersAdd || top.contains(where: \.isFound)
            biography = extras.about
            var people: [(id: String, name: String, coverArt: String?, library: LibraryArtist?)] = []
            for other in extras.similar {
                var mine: LibraryArtist?
                if let id = other.libraryId { mine = await library.artist(id) }
                people.append((mine?.id ?? other.serverId, mine?.name ?? other.name, coverId(of: mine?.artwork ?? other.artwork), mine))
            }
            similar = people
        }
        take(await shelves, pulled: pulled)
    }

    private func take(_ answer: OutsideAnswer?, pulled: Bool) {
        let server = extrasSource.currentServer
        let growing = !pulled && outside?.server == server && answer?.server == server
        latest = answer
        round += 1
        let same = sameAlbums(outside?.shelves ?? [], answer?.shelves ?? [], id: \.id)
        if growing, !same { joinAlbums() } else { outside = outsideShown(current: outside, answer: answer?.shown, server: server) }
    }

    private func joinAlbums() {
        guard let latest, let outside, latest.server == outside.server else { return }
        sights.waiting = !sameAlbums(outside.shelves, latest.shelves, id: \.id)
        guard sights.waiting else { return }
        let joined = joinShelves(shown: outside.shelves, fresh: latest.shelves, seen: sights.seen(outside.shelves.map(\.group)),
                                 id: \.id, name: \.title)
        if !sameAlbums(joined, outside.shelves, id: \.id) { self.outside = (latest.server, joined) }
    }

    private var albumsFollow: some View {
        let shows = !AppSettings.shared.player.libraryOnly(session.outsideMusic)
        return AlbumsFollow(answer: latest, round: round, moreComing: { shows && $0.moreComing }, ask: {
            guard let artist, let latest else { return nil }
            return await extrasSource.outsideFor(artist, after: latest)
        }, show: {
            latest = $0
            joinAlbums()
        })
    }

    private var header: some View {
        VStack(spacing: 0) {
            ArtCover(artwork: artist?.artwork, size: 160, radius: 80)
            Text(artist?.name ?? name).font(.octoTitle).multilineTextAlignment(.center).bigTitle().padding(.top, 16)
            // The counts, then Radio and the heart on the same line.
            if let artist {
                HStack(spacing: 0) {
                    Text("\(albumsCount(artist.albumCount)) • \(songsCount(artist.songCount))")
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textMuted)
                        .lineLimit(2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.trailing, 8)
                    if !songs.isEmpty {
                        QuietAction(icon: .radio, text: "Radio") {
                            let seeds = songs
                            Task { await actions.startRadio(seeds: seeds) }
                        }
                        if !AppSettings.shared.player.libraryOnly(session.outsideMusic) && session.client != nil {
                            QuietAction(icon: .sparkle, text: "Discovery") {
                                let seeds = songs
                                let target = actions.discoveryQuickStartTarget
                                Task { await actions.startRadio(seeds: seeds, overridePercent: target) }
                            }
                            .accessibilityLabel("Discovery radio")
                        }
                    }
                    FavoriteHeart(on: state.favoriteArtistIds.contains(artist.id)) {
                        actions.setFavorite(artist: artist.id, !state.favoriteArtistIds.contains(artist.id))
                    }
                }
                .padding(.top, 8)
            }
            if !songs.isEmpty {
                PlayShuffle { actions.play(songs, source: artistName) } shuffle: { actions.play(songs, shuffled: true, source: artistName) }
                    .padding(.top, 4)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 20)
        .padding(.top, detailTopGap)
        .padding(.bottom, 8)
    }

    @ViewBuilder
    private var songsSection: some View {
        HStack {
            SectionTitle("Songs")
            if songs.count > 10 {
                QuietButton(allSongs ? "Show fewer" : "See all") { allSongs.toggle() }.padding(.trailing, 10)
            }
        }
        ForEach(Array(songs.prefix(allSongs ? songs.count : 10).enumerated()), id: \.element.id) { position, track in
            TrackRow(track: track, subtitle: track.album) { actions.play(songs, from: position, source: artistName) }
        }
    }

    /// The artist's name as the queue names what it plays from.
    private var artistName: String { artist?.name ?? name }

    @ViewBuilder
    private var topSection: some View {
        SectionTitle("Top songs")
        ForEach(Array(top.enumerated()), id: \.element.id) { position, track in
            TrackRow(track: track,
                     subtitle: rowAlbum(title: track.title, album: track.album, find: track.isFound),
                     context: SongMenuContext(artistId: artist?.id), offersAdd: offersAdd) {
                actions.play(top, from: position, source: artistName)
            }
        }
    }

    @ViewBuilder
    private var shelves: some View {
        let groups = groupReleases(albums, types: \.types, own: { $0.artistId == (artist?.id ?? id) })
        let titled = groups.count > 1 || !songs.isEmpty || !top.isEmpty
        ForEach(Array(groups.enumerated()), id: \.offset) { index, shelf in
            if index == 0, albums.count > 1 {
                SortBar(name: titled ? shelf.group.title : nil, list: .artistAlbums).padding(.top, 8).id("albums")
            } else if titled {
                SectionTitle(shelf.group.title).padding(.top, 8)
            }
            LazyVGrid(columns: columns, alignment: .leading, spacing: 18) {
                ForEach(shelf.items) { album in GridAlbumCard(album: album) }
            }
            .padding(.horizontal, 20)
            .animation(.easeOut(duration: 0.25), value: shelf.items.map(\.id))
        }
    }

    /// The rest of their releases as the server lists them, outside the library, on shelves after the library's,
    /// each saying so in its name and opening as the server has it. None with "Library songs only" on, which
    /// applies at once.
    @ViewBuilder
    private var outsideShelves: some View {
        let shown: [(group: ReleaseGroup, items: [OctoKit.OnlineAlbum])] =
            AppSettings.shared.player.libraryOnly(session.outsideMusic) ? [] : (outside?.shelves ?? [])
        let grid = AdaptiveGrid.layout(containerWidth: Double(width), fold: fold)
        let count: Int = grid.columns
        let cell: CGFloat = CGFloat(grid.cellWidth)
        ForEach(shown, id: \.group) { shelf in
            outsideShelf(shelf.group, shelf.items, count: count, cell: cell)
        }
    }

    /// One shelf of releases outside the library, in cards of one width so the rows line up.
    @ViewBuilder
    private func outsideShelf(_ group: ReleaseGroup, _ items: [OctoKit.OnlineAlbum], count: Int, cell: CGFloat) -> some View {
        let columns = Array(repeating: GridItem(.fixed(cell), spacing: 14, alignment: .top), count: count)
        SectionTitle(outsideShelfTitle(group)).padding(.top, 8)
        LazyVGrid(columns: columns, alignment: .leading, spacing: 18) {
            ForEach(items) { album in OnlineAlbumCard(album: album, width: cell) }
        }
        .notesAlbums(cards: items.count, columns: count, screenBottom: screenBottom) { sights.note(group, $0, join: joinAlbums) }
        .padding(.horizontal, 20)
    }

    /// The biography, four lines at first; "More", shown only when it is cut short, shows the rest.
    private func aboutSection(_ text: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionTitle("About").padding(.top, 8)
            Text(text)
                .font(.octoBodySmall)
                .foregroundStyle(OctoInkColor.primary)
                .lineLimit(moreAbout ? nil : 4)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background {
                    // The whole text, measured where it cannot be seen, against the four lines.
                    if !moreAbout {
                        GeometryReader { shown in
                            Text(text)
                                .font(.octoBodySmall)
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(width: shown.size.width, alignment: .leading)
                                .hidden()
                                .onGeometryChange(for: Bool.self) { $0.size.height > shown.size.height + 1 } action: { aboutClipped = $0 }
                        }
                    }
                }
                .padding(.horizontal, 20)
            if aboutClipped && !moreAbout {
                Button("More") { moreAbout = true }
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(OctoColor.textPrimary)
                    .buttonStyle(.plain)
                    .padding(.vertical, 8)
                    .padding(.horizontal, 20)
            }
        }
    }

    private var similarSection: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionTitle("Similar artists").padding(.top, 8)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(similar, id: \.id) { other in
                        // One the library does not have opens as the server shows it.
                        if let mine = other.library {
                            ArtistCircle(id: other.id, name: other.name, coverArt: other.coverArt, library: mine)
                        } else {
                            OnlineArtistCircle(id: other.id, name: other.name, coverArt: other.coverArt)
                        }
                    }
                }
                .padding(.horizontal, 20)
            }
            .clipped()
            .scrollIndicators(.hidden)
        }
    }
}


// MARK: Playlists

/// Every playlist: ways to make or import one, then the live lists in the order they were made,
/// then the listener's own playlists and the server's in the chosen order, then, on a server that
/// runs Octo, the lists Octo made under "From Octo", by kind. A list Octo made is only there.
struct PlaylistsView: View {
    @Environment(Library.self) private var library
    @Environment(LibraryState.self) private var state
    @Environment(LibraryActions.self) private var actions
    @Environment(ServerSync.self) private var sync
    @Environment(Router.self) private var router
    @Environment(LiveListStore.self) private var liveLists
    @Environment(LiveLibrary.self) private var liveLibrary
    @Environment(Discovery.self) private var discovery
    @State private var playlists: [PlaylistSummary]?
    /// Octo's lists in their groups, kept through a failed read.
    @State private var octoGroups: [(group: OctoListGroup, lists: [Playlist])] = []
    /// The server's id for each of the listener's playlists kept in step with one.
    @State private var serverIds: [String: String] = [:]
    /// Last displayed mosaic covers while this page is visible, surviving memory relief.
    @State private var shownCovers: [String: [String]] = [:]
    @State private var importing = false
    @State private var importNote: ImportNote?
    /// Whether the Library upkeep group is open, on this phone; closed until opened.
    @AppStorage("playlists.upkeepOpen") private var upkeepOpen = false

    private var folders: PlaylistFolderStore { state.data.folders }

    /// How the last import went, until the page closes.
    struct ImportNote {
        var working = false
        var failed = false
        var report: ImportReport?
        var showMissed = false
    }

    var body: some View {
        let order = state.order(.playlists)
        let claimed = Set(octoGroups.flatMap { $0.lists.map(\.id) })
        let gone = discovery.goneLists
        let shown = sortPlaylists(playlists ?? [], order).filter { !claimed.contains(serverIds[$0.id] ?? $0.id) }
        let rows = playlistPageRows(shown, key: \.placeKey, upkeep: { $0.upkeep != nil }, tree: folders.offered ? folders.tree : nil, folder: nil)
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    FirstRowMark().id("top")
                    VStack(spacing: 0) {
                        PageHeader("Playlists", count: playlists.map { _ in countText(shown.count + liveLists.lists.count, "playlist", "playlists") })
                        ControlLine(overflow: playlists == nil ? [] : [.sort(.playlists)]) {
                            // The ways to make a list, in the order the page once listed them.
                            GlassMoreMenu(icon: .addToLibrary, label: "New") {
                                Button("New playlist", systemImage: OctoIcon.addToLibrary.symbol) { actions.askNewPlaylist(.tracks([])) }
                                if folders.offered {
                                    Button(PlaylistFolderWords.newFolder, systemImage: OctoIcon.playlistFolder.symbol) { actions.askNewFolder(in: nil) }
                                }
                                Button { router.go(.liveListEditor(id: nil)) } label: {
                                    Label {
                                        Text("New live list")
                                        Text("Songs picked by rules, always up to date")
                                    } icon: {
                                        Image(systemName: "wand.and.stars")
                                    }
                                }
                                Button("Import a playlist file", systemImage: OctoIcon.folder.symbol) { importing = true }
                            }
                        }
                    }
                    .padding(.top, pageTopGap)
                    if let importNote { importNoteView(importNote) }
                    ForEach(liveLists.lists, id: \.id) { list in
                        NavigationLink(value: Route.liveList(id: list.id)) {
                            PlaylistLine(name: list.name, subtitle: liveListCoverLine) { liveCover(list) }
                        }
                        .buttonStyle(SqueezeStyle())
                        .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: OctoRadius.row))
                        .contextMenu { LiveListOptionsItems(list: list) }
                    }
                    // Folders A to Z, a gap, the playlists in no folder, then Octo's library upkeep
                    // lists in a group of their own, closed until opened.
                    ForEach(rows.folders) { entry in PlaylistFolderNavRow(entry: entry) }
                    if !rows.folders.isEmpty && !rows.playlists.isEmpty { Color.clear.frame(height: 16) }
                    ForEach(rows.playlists) { playlist in PlaylistNavRow(playlist: playlist) }
                    if !rows.upkeep.isEmpty { UpkeepGroup(lists: rows.upkeep, open: $upkeepOpen) }
                    fromOcto
                }
                .padding(.bottom, 20)
                .animation(.easeOut(duration: 0.25), value: shown.map(\.id))
            }
            .topOnNewOrder(playlists == nil ? nil : order) { proxy.scrollTo("top", anchor: .top) }
        }
        .inlineTitle("Playlists")
        .barClearance()
        .libraryRefreshable {}
        .task {
            sync.syncAgain()
            state.data.playlists.freshen()
        }
        .task(id: library.stamp(.playlists, .library)) {
            let all = await library.playlists()
            var ids: [String: String] = [:]
            for summary in all where summary.onServer {
                if let serverId = await library.playlist(summary.id)?.serverId { ids[summary.id] = serverId }
            }
            serverIds = ids
            playlists = all
        }
        .task(id: "\(discovery.server ?? "")|\(library.stamp(.playlists))") {
            if let groups = try? await discovery.octoListGroups() { octoGroups = groups }
        }
        .task(id: library.stamp(.library, .likes, .plays)) { await liveLibrary.read() }
        .task(id: LiveCoversKey(version: liveLibrary.version, queries: liveLists.lists.map(\.query))) {
            for list in liveLists.lists {
                await liveLibrary.pickCovers(list.query)
                if let covers = liveLibrary.coverKeys(for: list.query) {
                    shownCovers[list.id] = covers
                }
            }
        }
        .onDisappear { shownCovers = [:] }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.m3uPlaylist, .plainText, .data]) { result in
            if case .success(let url) = result { Task { await importFile(url) } }
        }
    }

    /// The lists Octo made for the listener, under a heading for each kind. Each opens as the
    /// server has it; a station there plays as a station.
    @ViewBuilder
    private var fromOcto: some View {
        let gone = discovery.goneLists
        if octoGroups.contains(where: { $0.lists.contains { !gone.contains($0.id) } }) {
            SectionTitle("From Octo").padding(.top, 24).padding(.bottom, 4)
            ForEach(octoGroups.filter { !$0.lists.allSatisfy { gone.contains($0.id) } }, id: \.group) { entry in
                Text(entry.group.title)
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(OctoColor.textMuted)
                    .padding(.leading, 20)
                    .padding(.top, 16)
                    .padding(.bottom, 4)
                    .accessibilityAddTraits(.isHeader)
                ForEach(entry.lists.filter { !gone.contains($0.id) }) { list in
                    NavigationLink(value: Route.playlist(list)) {
                        PlaylistLine(name: list.name, subtitle: songsCount(list.songCount)) {
                            Cover(id: list.coverArt ?? list.id, size: 56)
                        }
                    }
                    .buttonStyle(SqueezeStyle())
                }
            }
        }
    }

    /// A live list's picture: designed from its name on the colors of the covers of the first
    /// albums it holds now, or in the mosaic style its rules mark.
    @ViewBuilder
    private func liveCover(_ list: LiveList) -> some View {
        let covers = liveLibrary.coverKeys(for: list.query) ?? shownCovers[list.id] ?? []
        if AppSettings.shared.playlistCovers == .designed {
            DesignedCover(id: list.id, name: list.name, covers: covers, size: 56, line: liveListCoverLine)
        } else {
            LiveMarkTile(size: 56, radius: OctoRadius.artS)
        }
    }

    @ViewBuilder
    private func importNoteView(_ note: ImportNote) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(note.working ? "Importing…" : note.failed ? "That file couldn't be read." : note.report.map(importSummary) ?? "")
                .font(.octoBodySmall)
                .foregroundStyle(OctoColor.textMuted)
            if let report = note.report, !report.missed.isEmpty {
                Button(note.showMissed ? "Hide songs not found" : "Show \(report.missed.count) not found") {
                    importNote?.showMissed.toggle()
                }
                .font(.octoCaption)
                .foregroundStyle(OctoColor.textSecondary)
                .buttonStyle(.plain)
                .padding(.vertical, 8)
                .accessibilityValue(note.showMissed ? "Shown" : "Hidden")
                if note.showMissed {
                    ForEach(Array(report.missed.enumerated()), id: \.offset) { _, line in
                        Text(line).font(.octoCaption).foregroundStyle(OctoColor.textMuted).lineLimit(2)
                    }
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    /// Reads a playlist file, finds its songs in the library and makes a playlist of them.
    private func importFile(_ url: URL) async {
        importNote = ImportNote(working: true)
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        guard let data = try? Data(contentsOf: url), data.count <= playlistFileLimit else {
            importNote = ImportNote(failed: true)
            return
        }
        let entries = parseM3u(playlistText(data))
        let name = playlistNameOf(url.lastPathComponent)
        let tracks = await library.tracks()
        // Where each phone song's file sits, by library id, for lines that name a file.
        let files = actions.state.data.device.files
        var paths: [String: String] = [:]
        for copy in (try? await library.store.sourceTracks(deviceSource)) ?? [] where !copy.mergedId.isEmpty {
            if let native = Int64(copy.nativeId), let path = files[native], paths[copy.mergedId] == nil { paths[copy.mergedId] = path }
        }
        let match = matchM3u(entries, library: tracks.map { M3uSong($0.id, $0.title, $0.artist, $0.durationMs) }, paths: paths)
        let found = await library.tracks(ids: match.trackIds)
        // The note under the lead lines says how it went.
        if !entries.isEmpty, !found.isEmpty { actions.state.data.playlists.create(name, trackIds: found.map(\.id)) }
        importNote = ImportNote(report: ImportReport(name, match.trackIds.count, entries.count, match.missed.map(\.shown)))
    }
}

/// The live lists whose songs are worked out for their pictures, against the library as last read.
private struct LiveCoversKey: Hashable {
    let version: Int
    let queries: [LibraryQuery]
}

// MARK: Playlist

/// A playlist opened from the server's list: its page, by the library's copy of it. One of Octo's
/// lists, and any list the library keeps no copy of, opens as the server has it.
struct PlaylistView: View {
    let playlist: Playlist
    @Environment(Library.self) private var library
    @Environment(Session.self) private var session
    @State private var id: String?
    @State private var serverOnly = false

    var body: some View {
        Group {
            if let id {
                PlaylistPage(id: id)
            } else if serverOnly {
                ServerListPage(playlist: playlist)
            } else {
                LibrarySpinner().padding(.top, detailTopGap)
            }
        }
        .task {
            if opensAsServerList(playlist, runsOcto: session.runsOcto, listener: session.client?.credentials.username ?? "") {
                serverOnly = true
                return
            }
            let all = await library.playlists()
            var match: String?
            for summary in all {
                if summary.id == playlist.id { match = summary.id; break }
                if await library.playlist(summary.id)?.serverId == playlist.id { match = summary.id; break }
            }
            if let match { id = match } else { serverOnly = true }
        }
    }
}

/// A list on the server the library keeps no copy of, like a station or a Made for you list: its
/// cover and name, Play and Shuffle, then the songs it has lined up now. It cannot be changed
/// here. A station plays as a station, from a row, Play or Shuffle alike, adding more of its
/// songs as it runs low. A list the server answers is gone says so, and leaves Home.
struct ServerListPage: View {
    let playlist: Playlist
    @Environment(Discovery.self) private var discovery
    @Environment(Player.self) private var player
    @Environment(Session.self) private var session
    @State private var page: LoadState<[Song]> = .loading
    @State private var hiddenPersonalCount = 0

    var body: some View {
        let hiddenNote = hiddenPersonalSongsNote(max(playlist.octoHiddenPersonalCount, hiddenPersonalCount))
        LoadStateView(state: page, retry: { Task { await reload() } }) { songs in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    header(songs)
                    if let hiddenNote, !songs.isEmpty {
                        MutedNote(hiddenNote, vertical: 10)
                    }
                    if songs.isEmpty {
                        MutedNote(hiddenNote ?? "Nothing is lined up on \(playlist.name) right now.", vertical: 20)
                    }
                    ForEach(Array(songs.enumerated()), id: \.element.id) { position, song in
                        SongRow(song: song, list: songs, position: position, offersAdd: true, tap: {
                            play(songs, from: position)
                        })
                    }
                    Color.clear.frame(height: 20)
                }
            }
            .barClearance()
        }
        .inlineTitle(playlist.name)
        .task { if page.value == nil { await reload() } }
    }

    private func header(_ songs: [Song]) -> some View {
        let seconds = songs.reduce(0) { $0 + $1.duration }
        let details = [songsCount(songs.count), seconds > 0 ? asLength(seconds) : nil].compactMap { $0 }.joined(separator: " · ")
        return VStack(spacing: 0) {
            Cover(id: playlist.coverArt, size: 240, radius: 10)
                .octoShadow(0.35, radius: 10, y: 4)
            Text(playlist.name).font(.octoTitle).multilineTextAlignment(.center).bigTitle().padding(.top, 20)
            Text(details)
                .font(.octoCaption)
                .foregroundStyle(OctoColor.textMuted)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.top, 14)
            if !songs.isEmpty {
                PlayShuffle { play(songs) } shuffle: { play(songs, shuffled: true) }
                    .padding(.top, 10)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 20)
        .padding(.top, detailTopGap)
        .padding(.bottom, 16)
    }

    private func play(_ songs: [Song], from position: Int = 0, shuffled: Bool = false) {
        player.playServerList(songs, from: position, id: playlist.id, name: playlist.name, octoGroup: playlist.octoGroup,
                              shuffled: shuffled)
    }

    private func reload() async {
        page = .loading
        do {
            if let client = session.client {
                let detail = try await client.playlist(playlist.id)
                hiddenPersonalCount = detail.octoHiddenPersonalCount
                page = .ready(detail.entry)
            } else {
                page = .ready(try await discovery.stationSongs(playlist.id))
            }
        } catch OctoError.notFound {
            discovery.listGone(playlist.id)
            page = .failed(stationGoneLine(playlist.name))
        } catch {
            // A read that was canceled keeps what the page had.
            guard let words = userMessage(for: error) else { return }
            page = .failed(words)
        }
    }
}

/// A playlist's page: its cover and name, the play line with Reorder, More, Play and Shuffle,
/// then its songs, which can be swiped away, picked, and dragged into another order by their
/// handles while reordering.
struct PlaylistPage: View {
    let id: String
    @Environment(Library.self) private var library
    @Environment(LibraryState.self) private var state
    @Environment(LibraryActions.self) private var actions
    @Environment(Accounts.self) private var accounts
    @Environment(OfflineDownloads.self) private var offline
    @Environment(\.dismiss) private var dismiss
    @State private var summary: PlaylistSummary?
    @State private var rows: [PlaylistTrack] = []
    @State private var phoneOnly = 0
    @State private var read = false
    @State private var editMode: EditMode = .inactive

    private var reordering: Bool { editMode.isEditing }

    /// Whether songs can be taken out here: not from a read-only server playlist, an imported copy,
    /// or a family playlist unless the listener may remove songs.
    private func takesOut(_ playlist: PlaylistSummary) -> Bool {
        (!playlist.family || playlist.familyMayRemove) && !playlist.octoImport && !playlist.serverReadOnly
    }

    var body: some View {
        LibraryList {
            if let summary {
                let hiddenNote = summary.serverId.flatMap { hiddenPersonalSongsNote(state.data.playlistSync.hiddenPersonalCount(serverId: $0)) }
                header(summary)
                if let hiddenNote, !rows.isEmpty {
                    MutedNote(hiddenNote, vertical: 10)
                }
                if read, rows.isEmpty {
                    let emptyText = ShortcutPlaylistAccess.canAdd(summary)
                        ? "This playlist is empty. Long press any song and choose Add to playlist."
                        : OctoStrings.t("playlist.empty")
                    MutedNote(hiddenNote ?? emptyText, vertical: 20)
                }
                ForEach(Array(rows.enumerated()), id: \.element.itemId) { position, row in
                    playlistRow(position, row, summary)
                }
                .onMove(perform: reordering ? { from, to in move(from, to, summary) } : nil)
                Color.clear.frame(height: 20)
            }
        }
        .environment(\.editMode, $editMode)
        .barClearance()
        .inlineTitle(summary?.name ?? "")
        .toolbar {
            if reordering {
                ToolbarItem(placement: .confirmationAction) {
                    Button(OctoStrings.t("action.done")) { withAnimation { editMode = .inactive } }
                }
            }
        }
        .selectableSongs(state.pickables(rows), tracks: rows.map(\.track), onRemove: summary.map(takesOut) == true ? { picked in
            guard let summary else { return }
            actions.remove(picked.compactMap { Int64($0.key) }, from: summary)
        } : nil)
        .task(id: id) { state.data.playlists.freshen() }
        .task(id: "\(id)|\(library.stamp(.playlists, .library))") { await readPage() }
    }

    private func readPage() async {
        let all = await library.playlists()
        guard let found = all.first(where: { $0.id == id }) else {
            if read { dismiss() }
            read = true
            return
        }
        summary = found
        rows = await state.playlistTracks(id)
        phoneOnly = (try? await library.store.phoneOnlyCount(id)) ?? 0
        read = true
    }

    @ViewBuilder
    private func header(_ playlist: PlaylistSummary) -> some View {
        let tracks = rows.map(\.track)
        let length = Int(tracks.reduce(0) { $0 + $1.durationMs } / 1_000)
        VStack(spacing: 0) {
            PlaylistCover(playlist: playlist, size: 240, radius: 10)
                .octoShadow(0.35, radius: 10, y: 4)
            Text(playlist.name).font(.octoTitle).multilineTextAlignment(.center).bigTitle().padding(.top, 20)
            HStack(spacing: 8) {
                Text(playlistDetails(songs: rows.count, length: asLength(length),
                                     kept: keptDownloadedWords(offline, tracks: tracks, playlistId: playlist.id),
                                     phoneOnly: phoneOnly, onServer: playlist.onServer, family: playlist.family))
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.textMuted)
                    .lineLimit(3)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if rows.count > 1 && !playlist.family && !playlist.octoImport && !playlist.serverReadOnly { ReorderButton(editMode: $editMode) }
                Menu {
                    KeepDownloadedToggle(tracks: tracks, playlistId: playlist.id)
                    PlaylistOptionsItems(playlist: playlist,
                                         serverOnly: offersDownload(kept: keptDownloaded(offline, playlistId: playlist.id),
                                                                    keepCounts(offline, tracks: tracks))) { dismiss() }
                } label: {
                    QuietActionLabel(icon: .more, text: "More")
                }
                .buttonStyle(.plain)
                .accessibilityLabel("More")
            }
            .padding(.top, 14)
            if !rows.isEmpty {
                PlayShuffle { actions.play(tracks, source: playlist.name) } shuffle: { actions.play(tracks, shuffled: true, source: playlist.name) }
                    .padding(.top, 10)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 20)
        .padding(.top, detailTopGap)
        .padding(.bottom, 16)
    }

    private func playlistRow(_ position: Int, _ row: PlaylistTrack, _ playlist: PlaylistSummary) -> some View {
        TrackRow(
            track: row.track,
            context: SongMenuContext(playlistId: playlist.id, playlistItemId: takesOut(playlist) ? row.itemId : nil, selectKey: String(row.itemId)),
            selectKey: String(row.itemId),
            swipe: reordering ? .none : (takesOut(playlist) ? .remove {
                rows.removeAll { $0.itemId == row.itemId }
                actions.remove([row.itemId], from: playlist)
            } : .queue)
        ) {
            actions.play(rows.map(\.track), from: position, source: playlist.name)
        }
    }

    /// Moves a row where it was dropped: into the place of the row that was there.
    private func move(_ from: IndexSet, _ to: Int, _ playlist: PlaylistSummary) {
        guard let start = from.first, rows.indices.contains(start) else { return }
        let item = rows[start].itemId
        var moved = rows
        moved.move(fromOffsets: from, toOffset: to)
        guard let landed = moved.firstIndex(where: { $0.itemId == item }), landed != start else { return }
        let landing = rows[landed].itemId
        rows = moved
        actions.move(item, onto: landing, in: playlist)
    }
}

/// Reorder, or Done while reordering, on a playlist page: the rows show their handles while
/// reordering. Hidden while the list is picking songs.
private struct ReorderButton: View {
    @Binding var editMode: EditMode
    @Environment(\.songSelection) private var selection

    var body: some View {
        let reordering = editMode.isEditing
        if selection?.active != true {
            QuietAction(icon: reordering ? .check : .sort, text: reordering ? "Done" : "Reorder", checked: reordering) {
                withAnimation { editMode = reordering ? .inactive : .active }
            }
        }
    }
}
