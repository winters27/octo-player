import Foundation
import Observation
import OctoKit

/// An artist like the one on the page: in the library when `libraryId` is set, otherwise only on the
/// server, under `serverId`.
struct SimilarArtist: Sendable, Hashable {
    var name: String
    var artwork: String?
    var libraryId: String?
    var serverId: String
}

/// What the signed-in server adds to a library artist's page. Any part can be empty, and the page
/// shows only the parts that are not.
struct ArtistExtras: Sendable {
    var topSongs: [LibraryTrack] = []
    var about: String?
    var similar: [SimilarArtist] = []

    /// The extras as "Library songs only" shows them: top songs in the library, and similar artists
    /// the library has.
    func inLibraryOnly() -> ArtistExtras {
        ArtistExtras(topSongs: librarySongsOnly(topSongs, hide: true) { isFind($0.id) }, about: about,
                     similar: similar.filter { $0.libraryId != nil })
    }
}

/// A server's answer for an artist's releases outside the library, and whether it is still finding more.
struct OutsideAnswer {
    let server: String
    let serverId: String
    let shelves: [(group: ReleaseGroup, items: [OnlineAlbum])]
    let moreComing: Bool

    var shown: OutsideShelves { (server, shelves) }

    var asItStands: OutsideAnswer { OutsideAnswer(server: server, serverId: serverId, shelves: shelves, moreComing: false) }
}

/// Reads what the server knows about library artists: their top songs, a biography and artists like
/// them. The last 200 artist pages are kept, per server and user, so going back to a page asks
/// nothing again. Nothing comes back without a server, or when it cannot be reached.
@MainActor
@Observable
final class ArtistExtrasSource {
    @ObservationIgnored private let session: Session
    @ObservationIgnored private let library: Library
    @ObservationIgnored private let discovery: Discovery
    @ObservationIgnored private var cache = CappedMap<String, ArtistExtras>(capacity: 200)
    @ObservationIgnored private var outsideCache = CappedMap<String, OutsideAnswer>(capacity: 200)
    /// Each artist's forgets, so an answer a forget overtook is shown but not kept.
    @ObservationIgnored private var forgets = ForgetCounts<String>()
    @ObservationIgnored private var extensions: [String: Set<String>] = [:]

    init(session: Session, library: Library, discovery: Discovery) {
        self.session = session
        self.library = library
        self.discovery = discovery
    }

    /// Drops what was kept for one artist, so the next read asks the server again.
    func forget(_ artistId: String) {
        forgets.forget(artistId)
        for key in cache.keys where key.hasSuffix("|\(artistId)") { cache[key] = nil }
        for key in outsideCache.keys where key.hasSuffix("|\(artistId)") { outsideCache[key] = nil }
    }

    /// The server signed in now, as `user@address`, which every kept answer is filed under.
    var currentServer: String? {
        session.client.map { "\($0.credentials.username)@\($0.baseURL.absoluteString)" }
    }

    /// The rest of the artist's releases, outside the library, on shelves by kind, with the server they came
    /// from. Asked for apart from the other extras, since Octo looks the whole discography up and answers more
    /// slowly. Kept like them; nothing when the server could not be reached or the artist's id could not be
    /// found, so it is asked again next time.
    /// An answer the server was still adding to is asked for again, and stands in when it cannot be.
    func outsideFor(_ artist: LibraryArtist, after last: OutsideAnswer? = nil) async -> OutsideAnswer? {
        guard let client = session.client, let sourceId = session.active?.sourceId, let server = currentServer else { return nil }
        if let last, last.server != server { return nil }
        let kept = keptOutside(artist)
        if let kept, !kept.moreComing { return kept }
        let asked = forgets.count(artist.id)
        var knownId = last?.serverId
        if knownId == nil { knownId = await serverArtistId(client, sourceId: sourceId, artist: artist) }
        guard let serverId = knownId, let answer = try? await client.artist(serverId) else { return last == nil ? kept?.asItStands : nil }
        let shelves = OutsideAnswer(server: server, serverId: serverId, shelves: outsideAlbumShelves(answer.album, sourceId: sourceId),
                                    moreComing: answer.octoAlbumsPending)
        if forgets.stillCurrent(artist.id, since: asked) { outsideCache["\(server)|\(artist.id)"] = shelves }
        return shelves
    }

    /// The releases outside the library kept from the last answer, read without asking.
    func keptOutside(_ artist: LibraryArtist) -> OutsideAnswer? {
        currentServer.flatMap { outsideCache["\($0)|\(artist.id)"] }
    }

    func forArtist(_ artist: LibraryArtist) async -> ArtistExtras? {
        guard let client = session.client, let sourceId = session.active?.sourceId, let server = currentServer else { return nil }
        if let kept = cache["\(server)|\(artist.id)"] { return kept }
        let asked = forgets.count(artist.id)
        let serverId = await serverArtistId(client, sourceId: sourceId, artist: artist)
        async let infoAnswer = Self.info(client, serverId)
        let byId = await extensionsOf(server, client).contains(topSongsByArtistId) ? serverId : nil
        let songs: [Song]? = (try? await client.topSongs(artist: artist.name, count: artistPageTopSongs, id: byId))
            .map { byId != nil ? $0 : ownSongs($0, artist: artist.name) }
        let info = await infoAnswer
        // Neither answered: the server could not be reached, so ask again next time.
        if info == nil && songs == nil { return nil }
        let extras = ArtistExtras(
            topSongs: Array(await discovery.resolve(songs ?? []).prefix(artistPageTopSongs)),
            about: info?.biography.flatMap(cleanBiography),
            similar: await similarArtists(sourceId, artist: artist, info: info))
        if forgets.stillCurrent(artist.id, since: asked) { cache["\(server)|\(artist.id)"] = extras }
        return extras
    }

    /// The artist's id on the server: the library's own when the artist came from it, the server's
    /// artist of the same name when the library merged them, or failing both, the one a search
    /// finds.
    private func serverArtistId(_ client: SubsonicClient, sourceId: String, artist: LibraryArtist) async -> String? {
        if let id = serverArtistIdOf(artist.id, sourceId: sourceId) { return id }
        let named = (try? await library.store.artistsNamed(sourceId, key: searchKey(artist.name))) ?? []
        for row in named {
            if let id = serverArtistIdOf(row.id, sourceId: sourceId), SongIdentity.sameArtistName(row.name, artist.name) { return id }
        }
        guard let found = try? await client.search(artist.name, artists: 5, albums: 0, songs: 0).artist else { return nil }
        return found.first { SongIdentity.sameArtistName($0.name, artist.name) }?.id
    }

    /// Artists like this one, each opening in the library when it is there.
    private func similarArtists(_ sourceId: String, artist: LibraryArtist, info: ServerArtistInfo?) async -> [SimilarArtist] {
        let others = (info?.similarArtist ?? []).filter { !$0.id.isEmpty && !SongIdentity.sameArtistName($0.name, artist.name) }
        if others.isEmpty { return [] }
        let keys = Array(Set(others.map { searchKey($0.name) }))
        var known: [String: LibraryArtist] = [:]
        for row in await library.artistsWithKeys(keys) where known[matchKey(row.name)] == nil { known[matchKey(row.name)] = row }
        var seen = Set<String>()
        return others.compactMap { other in
            let mine = known[matchKey(other.name)]
            let similar = SimilarArtist(name: mine?.name ?? other.name,
                                        artwork: mine?.artwork ?? onlineArtwork(sourceId, other.coverArt),
                                        libraryId: mine?.id, serverId: other.id)
            return seen.insert(similar.libraryId ?? similar.serverId).inserted ? similar : nil
        }
    }

    private nonisolated static func info(_ client: SubsonicClient, _ id: String?) async -> ServerArtistInfo? {
        guard let id else { return nil }
        return try? await client.artistInfo2(id: id)
    }

    private func extensionsOf(_ server: String, _ client: SubsonicClient) async -> Set<String> {
        if let known = extensions[server] { return known }
        let names = Set(((try? await client.extensionList()) ?? []).map { String($0.split(separator: ":").first ?? "") })
        extensions[server] = names
        return names
    }
}
