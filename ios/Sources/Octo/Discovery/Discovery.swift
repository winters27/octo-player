import Foundation
import Observation
import OctoKit

/// What a search of the library found, a few of each kind or one kind in full, and whether a
/// kind has more than shown, for its "See all".
struct LibraryResults: Sendable {
    var artists: [LibraryArtist] = []
    var albums: [LibraryAlbum] = []
    var songs: [LibraryTrack] = []
    var playlists: [PlaylistSummary] = []
    var moreArtists = false
    var moreAlbums = false
    var moreSongs = false
    var morePlaylists = false
    /// Songs found online whose library song is among these songs, as the library knew when they
    /// were looked up. Those are left out of the songs not in the library, so no song is listed
    /// twice.
    var listedFinds: Set<String> = []

    var isEmpty: Bool { artists.isEmpty && albums.isEmpty && songs.isEmpty && playlists.isEmpty }
}

/// How long the chart is kept before the empty search asks for it again.
private let chartKeptSeconds: TimeInterval = 60 * 60
/// How long a server's list of charts, and one chart's songs, are kept.
private let chartChoicesKeptSeconds: TimeInterval = 24 * 60 * 60
private let chartSongsKeptSeconds: TimeInterval = 60 * 60

/// What the signed-in server offers beyond the library: songs, albums and artists found online,
/// ranked lists, charts and stations, each matched to the library. What the server finds is read
/// through `ServerDiscovery`; the ranked lists and charts are kept here. Every call throws when the
/// server cannot answer, and answers nothing when no server is signed in.
@MainActor
@Observable
final class Discovery {
    @ObservationIgnored private let session: Session
    @ObservationIgnored private let online: ServerDiscovery
    @ObservationIgnored let library: Library

    @ObservationIgnored private var offered: [String: Bool] = [:]
    @ObservationIgnored private var chartsOfferedLive: [String: Bool] = [:]
    @ObservationIgnored private var chartCountriesOfferedLive: [String: Bool] = [:]
    /// The reads of other countries' charts on their way; a server still loading some is asked
    /// again when one finishes.
    @ObservationIgnored private let countryReads = CountryReads()
    @ObservationIgnored private var chart: (server: String, at: Date, list: RankedSongs<Song>)?
    @ObservationIgnored private var choices = CappedMap<String, (at: Date, value: ChartChoices)>(capacity: 64)
    @ObservationIgnored private var chartLists = CappedMap<String, (at: Date, value: ChartList<Song>)>(capacity: 128)
    @ObservationIgnored private var albumTops = CappedMap<String, [TopSongRef]>(capacity: 200)

    /// Counts the times the listener's own charts became another country's (a save, or a change
    /// made elsewhere), so Home asks for its chart again.
    private(set) var ownChartsChanged = 0

    init(session: Session, online: ServerDiscovery, library: Library) {
        self.session = session
        self.online = online
        self.library = library
    }

    /// Whether a server is signed in, so there is anything to discover.
    var available: Bool { session.client != nil }

    /// Which kept server what is found comes from; nil with none signed in.
    var server: String? { session.client == nil ? nil : session.activeId }

    /// The source the signed-in server's music is kept under.
    var sourceId: String? { session.client == nil ? nil : session.active?.sourceId }

    // MARK: The library

    /// The library's artists, albums, songs and playlists whose search keys hold `folded`, up to
    /// `caps` of each, and whether each kind has more.
    func searchLibrary(_ folded: String, caps: SearchCaps) async -> LibraryResults {
        var results = LibraryResults()
        if caps.artists > 0 || caps.albums > 0 || caps.songs > 0 {
            let found = await library.search(folded, artists: caps.artists > 0 ? caps.artists + 1 : 0,
                                             albums: caps.albums > 0 ? caps.albums + 1 : 0, songs: caps.songs > 0 ? caps.songs + 1 : 0)
            results.artists = Array(found.artists.prefix(caps.artists))
            results.albums = Array(found.albums.prefix(caps.albums))
            results.songs = Array(found.tracks.prefix(caps.songs))
            results.moreArtists = found.artists.count > caps.artists
            results.moreAlbums = found.albums.count > caps.albums
            results.moreSongs = found.tracks.count > caps.songs
        }
        if caps.playlists > 0 {
            let named = await library.playlists().filter { searchKey($0.name).contains(folded) }
            results.playlists = Array(named.prefix(caps.playlists))
            results.morePlaylists = named.count > caps.playlists
        }
        return results
    }

    // MARK: Search

    /// Songs, albums and artists the server has beyond the library. Nil with no server.
    func search(_ query: String) async throws -> Discovered? { try await online.search(query) }

    /// Pulls server library songs seen in search into the local catalog so newly acquired songs
    /// appear in the library section immediately without waiting for a full sync.
    func takeIn(_ found: Discovered) async -> Bool { await online.takeIn(found) }

    // MARK: Ranked lists

    /// Whether the server ranks songs: it lists octoTopSongs, or, running Octo, says so when asked.
    /// Kept only once the server itself said; a server out of reach is asked again next time.
    private func offersTopSongs() async -> Bool {
        guard let client = session.client, let server = session.active?.sourceId else { return false }
        if session.extensions.contains("\(octoTopSongs):1") { return true }
        if !session.runsOcto { return false }
        if let known = offered[server] { return known }
        guard let yes = await client.supportsIfKnown(octoTopSongs, version: 1) else { return false }
        offered[server] = yes
        return yes
    }

    /// An artist's top songs. `libraryId` is a library artist's id, which names the server's
    /// artist when it came from this server; `serverId` an artist the server found online.
    func artistTopSongs(name: String, libraryId: String?, serverId found: String?) async -> RankedSongs<Song>? {
        guard let client = session.client, let asked = session.activeId else { return nil }
        guard await offersTopSongs() else { return nil }
        let id = found ?? libraryId.flatMap { serverId(of: $0, sourceId: sourceId) }
        guard let list = try? await client.artistTopSongs(artist: name, id: id, count: searchTopSongs) else { return nil }
        guard session.activeId == asked else { return nil }
        return await ranked(list)
    }

    /// The chart of the moment, kept an hour per kept server.
    func popularChart() async -> RankedSongs<Song>? {
        guard let client = session.client, let asked = session.activeId else { return nil }
        if let kept = chart, kept.server == asked, Date().timeIntervalSince(kept.at) < chartKeptSeconds { return kept.list }
        guard await offersTopSongs() else { return nil }
        guard let list = try? await client.topChart(count: topChartSongs) else { return nil }
        // Another server in use by the time it came: not this one's chart.
        guard session.activeId == asked, let shown = await ranked(list) else { return nil }
        chart = (asked, Date(), shown)
        return shown
    }

    /// Whether the server offers the Charts page: octoTopSongs at version 2, or Octo saying so
    /// when asked.
    func offersCharts() async -> Bool {
        guard let client = session.client, let server = session.active?.sourceId else { return false }
        if chartsOffered(session.extensions) { return true }
        if !session.runsOcto { return false }
        if let known = chartsOfferedLive[server] { return known }
        guard let yes = await client.supportsIfKnown(octoTopSongs, version: octoTopSongsCharts) else { return false }
        chartsOfferedLive[server] = yes
        return yes
    }

    /// Whether the server offers charts of any country and saves the listener's own: octoTopSongs
    /// at version 3, or Octo saying so when asked.
    func offersChartCountries() async -> Bool {
        guard let client = session.client, let server = session.active?.sourceId else { return false }
        if chartCountriesOffered(session.extensions) { return true }
        if !session.runsOcto { return false }
        if let known = chartCountriesOfferedLive[server] { return known }
        guard let yes = await client.supportsIfKnown(octoTopSongs, version: octoTopSongsCountries) else { return false }
        chartCountriesOfferedLive[server] = yes
        return yes
    }

    /// The charts a country has, `country` nil for the listener's own, kept a day per server and
    /// country. `fresh` asks the server again and keeps its answer. Nil when it has none; throws
    /// when the server cannot answer or refuses.
    func chartChoices(country: String? = nil, fresh: Bool = false) async throws -> ChartChoices? {
        guard let client = session.client, let asked = session.activeId else { return nil }
        let key = chartChoicesKey(server: asked, country: country)
        if !fresh, let kept = choices[key], Date().timeIntervalSince(kept.at) < chartChoicesKeptSeconds { return kept.value }
        guard await offersCharts() else { return nil }
        let value = try await countryReads.read(country: country) { try await client.charts(country: country) }
        guard session.activeId == asked else { return nil }
        // The listener's own country changed elsewhere: their own charts kept here are another's.
        if country == nil, let old = choices[key]?.value, old.country != value.country {
            for existing in chartLists.keys where isOwnChartKey(existing, server: asked) { chartLists[existing] = nil }
            if chart?.server == asked { chart = nil }
            ownChartsChanged += 1
        }
        choices[key] = (Date(), value)
        return value
    }

    /// The listener's own charts as kept, without asking the server.
    func keptChartChoices() -> ChartChoices? {
        guard session.client != nil, let asked = session.activeId,
              let kept = choices[chartChoicesKey(server: asked, country: nil)],
              Date().timeIntervalSince(kept.at) < chartChoicesKeptSeconds else { return nil }
        return kept.value
    }

    /// Saves the listener's own chart country (`auto` follows the server) and answers their charts.
    func saveChartCountry(_ code: String) async throws -> ChartChoices? {
        guard let client = session.client, let asked = session.activeId else { return nil }
        let value = try await client.setChartCountry(code)
        return savedCharts(value, asked: asked)
    }

    /// Pins a country for the listener, or unpins it, and answers their charts.
    func pinChartCountry(_ code: String, pinned: Bool) async throws -> ChartChoices? {
        guard let client = session.client, let asked = session.activeId else { return nil }
        let value = try await client.pinChartCountry(code, pinned: pinned)
        return savedCharts(value, asked: asked)
    }

    /// After a save the listener's own lists and playlists are others: every chart kept for that
    /// server goes, and the answer is kept as their own charts.
    private func savedCharts(_ value: ChartChoices, asked: String) -> ChartChoices? {
        for existing in choices.keys where isChartKey(existing, server: asked) { choices[existing] = nil }
        for existing in chartLists.keys where isChartKey(existing, server: asked) { chartLists[existing] = nil }
        if chart?.server == asked { chart = nil }
        guard session.activeId == asked else { return nil }
        choices[chartChoicesKey(server: asked, country: nil)] = (Date(), value)
        ownChartsChanged += 1
        return value
    }

    /// A chart's songs, `country` nil for the listener's own, kept an hour per server, country and
    /// chart. Nil when it could not be read.
    func chart(_ id: String, country: String? = nil) async -> ChartList<Song>? {
        guard let client = session.client, let asked = session.activeId else { return nil }
        let key = chartListKey(server: asked, country: country, chart: id)
        if let kept = chartLists[key], Date().timeIntervalSince(kept.at) < chartSongsKeptSeconds { return kept.value }
        let count = chartSongs(id)
        guard await offersCharts(),
              let list = try? await countryReads.read(country: country, { try await client.topChart(count: count, chart: id, country: country) })
        else { return nil }
        // Another server in use by the time it came: not this one's chart.
        guard session.activeId == asked else { return nil }
        let entries = list.entry.filter { $0.song != nil }
        let tracks = await online.resolveInPlace(entries.compactMap(\.song)).map { $0?.asSong }
        let songs = rankTracks(entries, tracks, id: \.id)
        let shown = ChartList(chart: id, name: list.name, source: list.source, country: list.country, songs: songs)
        chartLists[key] = (Date(), shown)
        return shown
    }

    /// The server's songs as the app shows them, each in its place.
    private func ranked(_ list: TopSongs) async -> RankedSongs<Song>? {
        let entries = list.entry.filter { $0.song != nil }
        let tracks = await online.resolveInPlace(entries.compactMap(\.song)).map { $0?.asSong }
        let songs = rankTracks(entries, tracks, id: \.id)
        return songs.isEmpty ? nil : RankedSongs(artist: list.artist, source: list.source, songs: songs)
    }

    // MARK: Stations

    /// The kept server whose stations Home shows: the one signed in to, while it runs Octo.
    var stationsFrom: String? { online.offersStations ? session.activeId : nil }

    /// The stations the server runs: only Octo's.
    func stations() async throws -> [Station] { try await online.stations() }

    /// The lists Octo made for the listener and its mixes by Home's shelves, from its playlists.
    func octoLists() async throws -> (madeForYou: [Station], mixes: [HomeSection: [Station]]) { try await online.octoLists() }

    /// Octo's lists for the listener in their groups; nothing on a server that does not run Octo.
    func octoListGroups() async throws -> [(group: OctoListGroup, lists: [Playlist])] { try await online.octoListGroups() }

    /// Server lists found gone on their own pages, so Home can drop them.
    private(set) var goneLists: Set<String> = []

    /// A server list answered that it is gone.
    func listGone(_ id: String) { goneLists.insert(id) }

    /// The songs a station, or a Made for you list, has lined up now.
    func stationSongs(_ id: String) async throws -> [Song] { try await online.stationSongs(id).map(\.asSong) }

    // MARK: Pages

    /// An album the server found, with its songs in the server's order.
    func album(_ id: String) async throws -> OnlineAlbumPage? { try await online.album(id) }

    /// An artist the server found, with the albums it lists.
    func artist(_ id: String) async throws -> OnlineArtistPage? { try await online.artist(id) }

    /// The server signed in now, as `user@address`.
    var currentServer: String? {
        session.client.map { "\($0.credentials.username)@\($0.baseURL.absoluteString)" }
    }

    /// The artist again, only from the server asked before; nothing when it has changed or cannot answer.
    func artist(_ id: String, from server: String?) async -> OnlineArtistPage? {
        guard let server, currentServer == server else { return nil }
        let page = try? await online.artist(id)
        return currentServer == server ? page : nil
    }

    /// The artist's top songs, for marking an album's main song: the last 200 kept, per user,
    /// server and artist; nothing when it cannot be reached (asked again then).
    func artistTopRefs(_ artist: String) async -> [TopSongRef] {
        guard !artist.trimmingCharacters(in: .whitespaces).isEmpty, let client = session.client else { return [] }
        let key = "\(client.credentials.username)@\(client.baseURL.absoluteString)|\(SongIdentity.key(artist))"
        if let kept = albumTops[key] { return kept }
        guard let songs = try? await client.topSongs(artist: artist, count: albumHighlightRanked) else { return [] }
        let refs = songs.map { TopSongRef(id: $0.id, title: $0.title, artist: $0.byline) }
        albumTops[key] = refs
        return refs
    }

    // MARK: Resolving

    /// Songs from the server as the app shows them, in the order sent, each once: a library song as
    /// it is in the library, anything else as a find.
    func resolve(_ songs: [Song]) async -> [LibraryTrack] { await online.resolveFromServer(songs) }
}
