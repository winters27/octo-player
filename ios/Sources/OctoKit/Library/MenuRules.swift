import Foundation

// What the song menu and the collection menus offer, in which groups, and their words.

/// The choices in a song's menu, in the order shown.
public enum SongAction: CaseIterable, Sendable {
    case playNext, addToQueue, startRadio, discoveryRadio, download, requestCopy, addToLastPlaylist, addToPlaylist, removeFromPlaylist, select
    case keepOffline, findFlac, shareFile, share, like, rate, goToAlbum, goToArtist, setAsSound, deleteFromPhone
    case removeFromMyLibrary, deleteFromDisk, info, fixSong, findSongs
    /// A song found online on a server that does not save them: the quiet line saying so, where
    /// the add would be.
    case outsideNote
}

/// Where the menu was opened, as the choices care about it.
public struct MenuPlace: Equatable, Sendable {
    /// On the page of the song's own album, or its own artist.
    public var onAlbumPage = false
    public var onArtistPage = false
    /// On a row of a playlist page, which can be taken out.
    public var inPlaylist = false
    /// In a list that can pick songs, and not picking already.
    public var selectable = false

    public init(onAlbumPage: Bool = false, onArtistPage: Bool = false, inPlaylist: Bool = false, selectable: Bool = false) {
        self.onAlbumPage = onAlbumPage
        self.onArtistPage = onArtistPage
        self.inPlaylist = inPlaylist
        self.selectable = selectable
    }
}

/// Where a song's menu was opened from: the album page it is on, the artist page, or its row on
/// a playlist page. `selecting` says whether the list is picking already, nil when it cannot
/// pick; `selectKey` is the row's key in it.
public struct SongMenuContext: Equatable, Sendable {
    public var albumId: String?
    public var artistId: String?
    public var playlistId: String?
    public var playlistItemId: Int64?
    public var selecting: Bool?
    public var selectKey: String?

    public init(albumId: String? = nil, artistId: String? = nil, playlistId: String? = nil, playlistItemId: Int64? = nil,
                selecting: Bool? = nil, selectKey: String? = nil) {
        self.albumId = albumId
        self.artistId = artistId
        self.playlistId = playlistId
        self.playlistItemId = playlistItemId
        self.selecting = selecting
        self.selectKey = selectKey
    }
}

/// What the context means for one song: "Go to album" only leads somewhere from a page other
/// than that album's.
public func menuPlace(_ context: SongMenuContext, albumId: String, artistId: String) -> MenuPlace {
    MenuPlace(
        onAlbumPage: context.albumId != nil && context.albumId == albumId,
        onArtistPage: context.artistId != nil && context.artistId == artistId,
        inPlaylist: context.playlistId != nil && context.playlistItemId != nil,
        selectable: context.selecting == false && context.selectKey != nil)
}

/// What a song's menu offers. A song found online offers the add instead of the library's
/// choices. `offline` is a library song only on a server, or one already kept. `phone` is a song
/// with a file on the phone. `lastPlaylist` is a playlist added to lately. `upgrade` is an Octo
/// server that can look for a better copy. `findSongs` is a server that can run the song's
/// search again. `disk` is a server that lets this user delete its copy. `requestCopy` and
/// `removeFromMine` are for family members.
/// `findsToPlaylists` is a server listing octoPlaylistSongs, where a song found online goes in
/// the listener's playlists too. `outsideAdd` is what an add on a song found online does for this
/// account (none puts the note in its place), and `savesOutside` is false on a server that does not
/// save songs found online, where looking for better copies and Find songs are left out.
public func songActions(
    find: Bool, radio: Bool, share: Bool = false, offline: Bool = false, place: MenuPlace = MenuPlace(), phone: Bool = false,
    lastPlaylist: Bool = false, upgrade: Bool = false, findSongs: Bool = false, disk: Bool = false, requestCopy: Bool = false,
    removeFromMine: Bool = false, findsToPlaylists: Bool = false, discoveryRadio: Bool = false, fixSong: Bool = false,
    outsideAdd: OutsideAdd = .download, savesOutside: Bool = true
) -> [SongAction] {
    var out: [SongAction] = [.playNext, .addToQueue]
    if radio { out.append(.startRadio) }
    if radio && discoveryRadio { out.append(.discoveryRadio) }
    if find {
        out.append(outsideAdd == .none ? .outsideNote : .download)
        if requestCopy && outsideAdd != .none { out.append(.requestCopy) }
        if findsToPlaylists {
            if lastPlaylist { out.append(.addToLastPlaylist) }
            out.append(.addToPlaylist)
        }
        if place.inPlaylist { out.append(.removeFromPlaylist) }
        if place.selectable { out.append(.select) }
    } else {
        if lastPlaylist { out.append(.addToLastPlaylist) }
        out.append(.addToPlaylist)
        if place.inPlaylist { out.append(.removeFromPlaylist) }
        if place.selectable { out.append(.select) }
        if offline { out.append(.keepOffline) }
        if upgrade && savesOutside { out.append(.findFlac) }
        if phone { out.append(.shareFile) }
        if share { out.append(.share) }
        out.append(.like)
        out.append(.rate)
        if !place.onAlbumPage { out.append(.goToAlbum) }
        if !place.onArtistPage { out.append(.goToArtist) }
        if phone {
            out.append(.setAsSound)
            out.append(.deleteFromPhone)
        }
        if removeFromMine { out.append(.removeFromMyLibrary) }
        if disk { out.append(.deleteFromDisk) }
    }
    out.append(.info)
    if fixSong { out.append(.fixSong) }
    if findSongs && savesOutside { out.append(.findSongs) }
    return out
}

private let songMenuOrder: [[SongAction]] = [
    [.playNext, .addToQueue, .startRadio, .discoveryRadio],
    [.addToLastPlaylist, .addToPlaylist, .like, .rate, .download, .outsideNote, .requestCopy, .keepOffline, .findFlac],
    [.goToAlbum, .goToArtist],
    [.share, .shareFile, .setAsSound, .info, .fixSong, .findSongs, .select],
    [.removeFromPlaylist, .deleteFromPhone, .removeFromMyLibrary, .deleteFromDisk],
]

/// Whether Fix this song is offered. While the server does not save songs found online
/// (`savesOutside` false) a library song keeps its details fix and a song found online only its
/// stream versions, since every other fix fetches a copy.
public func offersSongFix(
    extensions: [String],
    signedIn: Bool,
    hasServerCopy: Bool,
    isFind: Bool,
    isStation: Bool,
    savesOutside: Bool,
    isOpenedFile: Bool = false,
    familyMe: FamilyMe? = nil
) -> Bool {
    guard signedIn, !isStation, !isOpenedFile else { return false }
    guard hasServerCopy || isFind else { return false }
    if let me = familyMe {
        if me.role == .kid { return false }
        if me.role == .listener && me.abilities.addToLibrary == .saveOnly { return false }
        if isFind && me.role == .listener { return false }
    }
    let hasSongFix = extensions.contains("\(songFixExtension):1")
    let hasStreamVersions = extensions.contains("\(STREAM_VERSIONS_EXTENSION):1")
    if isFind {
        return hasStreamVersions || (hasSongFix && savesOutside)
    }
    return hasSongFix
}

/// The actions offered, in their groups, leaving out empty groups.
public func songMenuGroups(_ actions: [SongAction]) -> [[SongAction]] {
    songMenuOrder.map { group in group.filter(actions.contains) }.filter { !$0.isEmpty }
}

/// The add row's words for a song not in the library, and how its adding is going.
public func downloadLabel(_ state: DownloadState) -> String {
    switch state {
    case .none: "Add to your library"
    case .requested: "Adding to your library"
    case .done: "In your library"
    }
}

/// The row's words for a library song downloaded to the phone, or not yet. `byHand` is a
/// download asked for from a menu, which can be removed here; one a rule keeps goes with its rule.
public func keepOfflineLabel(_ state: DownloadStatus?, byHand: Bool) -> String {
    switch state {
    case nil: "Download"
    case .queued: "Waiting to download"
    case .downloading: "Downloading"
    case .done: byHand ? "Remove download" : "Kept downloaded"
    case .failed: "Download failed, try again"
    }
}

/// Whether the row can be tapped.
public func keepOfflineEnabled(_ state: DownloadStatus?, byHand: Bool) -> Bool {
    state == nil || state == .failed || (state == .done && byHand)
}

/// The rating a tap on a star gives: that many stars, or none when the song already has exactly
/// that many.
public func nextRating(current: Int, tapped: Int) -> Int { tapped == current ? 0 : tapped }

/// "3 stars", or nothing for a song not rated yet.
public func starsLabel(_ rating: Int) -> String? {
    if rating <= 0 { return nil }
    return rating == 1 ? "1 star" : "\(rating) stars"
}

// MARK: Collections

/// The choices in a collection's menu, in the order shown.
public enum CollectionAction: CaseIterable, Sendable {
    case play, shuffle, playNext, addToQueue, addToPlaylist, download, findFlac, startRadio, discoveryRadio
    case addToFavorites, removeFromFavorites, pinToHome, unpin, moveToFront, moveToFolder
    case goToArtist, rename, duplicate, makePublic, makePrivate, delete
}

/// Whether songs found online can go in the listener's playlists: a server listing
/// octoPlaylistSongs.
public func findsGoInPlaylists(_ extensions: [String]) -> Bool {
    extensions.contains { $0.hasPrefix(playlistSongsExtension + ":") }
}

/// The songs of `items` an add to a playlist takes: every song when songs found online can go in
/// (`findsGoIn`), otherwise the library's alone.
public func playlistAddable<T>(_ items: [T], isFind: (T) -> Bool, findsGoIn: Bool) -> [T] {
    findsGoIn ? items : items.filter { !isFind($0) }
}

/// An album's songs for an add to a playlist: with songs found online going in (`findsGoIn`) and
/// the server's listing of it holding some (`server`, its songs found online in their places), the
/// whole album; otherwise its library songs. An album found online has only the listing's.
public func albumSongsToAdd(_ library: [LibraryTrack], server: [LibraryTrack]?, findsGoIn: Bool) -> [LibraryTrack] {
    guard findsGoIn, let server, server.contains(where: { isFind($0.id) }) else { return library }
    return wholeAlbum(library, server: server)
}

/// Where a collection stands on Home: not pinned, pinned, or pinned first.
public enum PinSpot: Sendable {
    case none, pinned, first
}

private let playing: [CollectionAction] = [.play, .shuffle, .playNext, .addToQueue]

private func favoriteRow(_ favorite: Bool) -> CollectionAction { favorite ? .removeFromFavorites : .addToFavorites }

private func pinRows(_ spot: PinSpot) -> [CollectionAction] {
    switch spot {
    case .none: [.pinToHome]
    case .pinned: [.unpin, .moveToFront]
    case .first: [.unpin]
    }
}

/// An album can be downloaded when some of its songs are only on a server and not downloaded
/// yet. `lossy` is how many of its songs an Octo server could look for a better copy of.
public func albumActions(canDownload: Bool, favorite: Bool = false, pin: PinSpot = .none, radio: Bool = false,
                         lossy: Int = 0, discoveryRadio: Bool = false) -> [CollectionAction] {
    var out = playing
    if radio { out.append(.startRadio) }
    if radio && discoveryRadio { out.append(.discoveryRadio) }
    out.append(.addToPlaylist)
    if canDownload { out.append(.download) }
    if lossy > 0 { out.append(.findFlac) }
    out.append(favoriteRow(favorite))
    out += pinRows(pin)
    out.append(.goToArtist)
    return out
}

public func artistActions(radio: Bool, favorite: Bool = false, pin: PinSpot = .none,
                          discoveryRadio: Bool = false) -> [CollectionAction] {
    var out = playing
    if radio { out.append(.startRadio) }
    if radio && discoveryRadio { out.append(.discoveryRadio) }
    out.append(favoriteRow(favorite))
    out += pinRows(pin)
    return out
}

/// An empty playlist has nothing to play, only itself to pin, rename, copy, change visibility, or
/// delete. With `folders` (folders kept, a playlist that can be filed) it can move to a folder. An
/// imported playlist's copy (`imported`) is never renamed, made public/private, or deleted here.
/// `renames` and `deletes` gate Family and read-only playlists; `isPublic` (nil when visibility
/// cannot be changed) offers "Make private" when true or "Make public" when false.
public func playlistActions(empty: Bool, pin: PinSpot = .none, imported: Bool = false, folders: Bool = false,
                            renames: Bool = true, deletes: Bool = true, isPublic: Bool? = nil) -> [CollectionAction] {
    var out: [CollectionAction] = empty ? [] : playing
    out += pinRows(pin)
    if folders { out.append(.moveToFolder) }
    if renames && !imported { out.append(.rename) }
    out.append(.duplicate)
    if !imported, let isPublic { out.append(isPublic ? .makePrivate : .makePublic) }
    if deletes && !imported { out.append(.delete) }
    return out
}

private let collectionMenuOrder: [[CollectionAction]] = [
    [.play, .shuffle, .playNext, .addToQueue, .startRadio, .discoveryRadio],
    [.addToPlaylist, .addToFavorites, .removeFromFavorites, .download, .findFlac],
    [.pinToHome, .unpin, .moveToFront, .moveToFolder],
    [.goToArtist],
    [.rename, .duplicate, .makePublic, .makePrivate, .delete],
]

/// The actions offered, in their groups, leaving out empty groups.
public func collectionMenuGroups(_ actions: [CollectionAction]) -> [[CollectionAction]] {
    collectionMenuOrder.map { group in group.filter(actions.contains) }.filter { !$0.isEmpty }
}

/// Where a pin is in the row Home shows.
public func pinSpot<Key: Equatable>(_ shown: [Key], _ key: Key) -> PinSpot {
    switch shown.firstIndex(of: key) {
    case nil: .none
    case 0: .first
    default: .pinned
    }
}
