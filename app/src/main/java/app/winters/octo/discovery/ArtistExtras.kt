package app.winters.octo.discovery

import app.winters.octo.catalog.ArtistEntity
import app.winters.octo.catalog.CatalogDao
import app.winters.octo.catalog.ReleaseGroup
import app.winters.octo.catalog.groupAlbums
import app.winters.octo.catalog.SongIdentity
import app.winters.octo.catalog.SourceDao
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.isFind
import app.winters.octo.catalog.matchKey
import app.winters.octo.catalog.newestFirst
import app.winters.octo.catalog.onlineArtwork
import app.winters.octo.catalog.searchKey
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.server.serverSourceId
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.ArtistInfo
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

// How many of an artist's top songs their page shows.
const val TOP_SONGS = 10

// The server extension that lets top songs be asked for by artist id.
private const val TOP_SONGS_BY_ID = "topSongsByArtistId"

// An artist like the one on the page: in the library when `libraryId` is
// set, otherwise only on the server, under `serverId`.
data class SimilarArtist(val name: String, val artwork: String?, val libraryId: String?, val serverId: String)

// What the signed-in server adds to a library artist's page. Any part can be
// empty, and the page shows only the parts that are not. `outside` is the
// rest of their releases, the ones outside the library, on shelves by
// kind, as an Octo server lists them beside the library's.
data class ArtistExtras(
    val topSongs: List<TrackEntity> = emptyList(),
    val about: String? = null,
    val similar: List<SimilarArtist> = emptyList(),
    val outside: List<Pair<ReleaseGroup, List<OnlineAlbum>>> = emptyList(),
    val outsideGrown: Boolean = false,
)

// The extras as "Library songs only" shows them: top songs in the library
// (with those the server owns, `owned`, that the phone's copy lacks), and
// similar artists the library has, and none of their releases outside it.
fun ArtistExtras.inLibraryOnly(owned: Set<String> = emptySet()): ArtistExtras =
    copy(
        topSongs = librarySongsOnly(topSongs, true) { isFind(it.id) && it.id !in owned },
        similar = similar.filter { it.libraryId != null },
        outside = emptyList(),
        outsideGrown = false,
    )

// The releases a server lists for an artist that are outside the library,
// on shelves by kind, newest first on each. A server that is not Octo marks
// none, so has none.
internal fun outsideAlbumShelves(albums: List<Album>, sourceId: String): List<Pair<ReleaseGroup, List<OnlineAlbum>>> =
    groupAlbums(newestFirst(albums.filter { it.isExternal }, year = { it.year }, name = { it.name }))
        .map { (group, shelf) -> group to shelf.map { onlineAlbumOf(it, sourceId) } }

// What the server adds to an artist's page as it comes: the quick extras
// first, already with the releases outside the library that were kept (from
// an earlier answer, or the ones shown before a pull asked again, on the same
// server only), then those releases once the server answers. Both are asked
// for at once. A failed answer changes nothing, so the shelves shown stay.
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <A> extrasAsTheyCome(
    artists: Flow<A>,
    extras: suspend (A) -> ArtistExtras?,
    outside: suspend (A) -> List<Pair<ReleaseGroup, List<OnlineAlbum>>>?,
    kept: (A) -> ArtistExtrasSource.Kept?,
    more: (A) -> Flow<List<Pair<ReleaseGroup, List<OnlineAlbum>>>> = { emptyFlow() },
): Flow<ArtistExtras?> {
    // The shelves last shown, and the server they came from: shown again
    // only on that server, so another server's albums never stand in.
    var shown: ArtistExtrasSource.Kept? = null
    return artists.transformLatest { artist ->
        coroutineScope {
            val answer = async { outside(artist) }
            val now = kept(artist)
            val last = shown?.takeIf { it.server == now?.server }?.shelves
            val before = now?.shelves ?: last.orEmpty()
            val quick = extras(artist)
            emit(withOutside(quick, before, grown = last != null))
            suspend fun show(shelves: List<Pair<ReleaseGroup, List<OnlineAlbum>>>, grown: Boolean) {
                if (now != null) shown = ArtistExtrasSource.Kept(now.server, shelves)
                emit(withOutside(quick, shelves, grown))
            }
            show(answer.await() ?: return@coroutineScope, grown = now?.shelves != null)
            more(artist).collect { show(it, grown = true) }
        }
    }
}

private fun withOutside(extras: ArtistExtras?, outside: List<Pair<ReleaseGroup, List<OnlineAlbum>>>, grown: Boolean): ArtistExtras? =
    extras?.copy(outside = outside, outsideGrown = grown)
        ?: outside.takeIf { it.isNotEmpty() }?.let { ArtistExtras(outside = it, outsideGrown = grown) }

// How many artists' answers a page source keeps: going back to any of the
// last this many asks the server nothing again.
internal const val PAGE_ANSWERS_KEPT = 200

// Answers kept by key, the `kept` used most recently, for pages that ask
// the server once. `count` is set to how many are kept after each change.
// An answer asked for while anything was forgotten is handed back but not
// kept, so an answer already on its way never undoes a forget.
internal class PageAnswers<V : Any>(kept: Int, private val count: AtomicInteger) {
    private val rows = RecentRows<V>(kept)
    private val lock = Any()
    private var forgets = 0L

    // The kept answer for `key`, read without asking.
    fun peek(key: String): V? = rows[key]

    // The kept answer for `key` when it is `whole`, else `ask`'s, kept when there is one.
    suspend fun answer(key: String, whole: (V) -> Boolean = { true }, ask: suspend () -> V?): V? {
        rows[key]?.takeIf(whole)?.let { return it }
        val before = synchronized(lock) { forgets }
        val answer = ask() ?: return null
        synchronized(lock) {
            if (forgets == before) {
                rows[key] = answer
                count.set(rows.size)
            }
        }
        return answer
    }

    // Drops every answer whose key matches, and keeps none of those asked
    // for before now.
    fun forget(matching: (String) -> Boolean) {
        synchronized(lock) {
            forgets++
            rows.removeAll(matching)
            count.set(rows.size)
        }
    }

    val size: Int get() = rows.size
}

// Reads what the server knows about library artists: their top songs, a
// biography and artists like them. The answers for the last
// PAGE_ANSWERS_KEPT artists are kept, per server and user, so going back to
// one of those pages asks nothing again. Nothing comes back without a
// server, or when it cannot be reached.
@Singleton
class ArtistExtrasSource @Inject constructor(
    private val sessions: SessionRepository,
    private val sources: SourceDao,
    private val catalog: CatalogDao,
    private val discovery: Discovery,
) {
    private val cache = PageAnswers<ArtistExtras>(PAGE_ANSWERS_KEPT, kept)
    private val outsideCache = PageAnswers<OutsideReleases>(PAGE_ANSWERS_KEPT, outsideKept)
    private val extensions = ConcurrentHashMap<String, Set<String>>()

    // Drops what was kept for one artist, so the next read asks the server again.
    fun forget(artistId: String) {
        cache.forget { it.endsWith("|$artistId") }
        outsideCache.forget { it.endsWith("|$artistId") }
    }

    suspend fun forArtist(artist: ArtistEntity): ArtistExtras? {
        val client = (sessions.state.value as? SessionState.SignedIn)?.session?.client ?: return null
        val sourceId = serverSourceId(client.baseUrl)
        val server = "${client.username}@${client.baseUrl}"
        return cache.answer("$server|${artist.id}") {
            val serverId = serverArtistId(client, sourceId, artist)
            val (info, songs) = coroutineScope {
                val info = async { serverId?.let { id -> answerOf { client.artistInfo(id) } } }
                val songs = async {
                    val byId = serverId?.takeIf { TOP_SONGS_BY_ID in extensionsOf(server, client) }
                    answerOf { client.topSongs(artist.name, TOP_SONGS, byId) }?.let { found ->
                        if (byId != null) found else ownSongs(found, artist.name)
                    }
                }
                info.await() to songs.await()
            }
            // Neither answered: the server could not be reached, so ask again next time.
            if (info == null && songs == null) return@answer null

            ArtistExtras(
                topSongs = songs?.let { discovery.resolveFromServer(it) }.orEmpty().take(TOP_SONGS),
                about = info?.biography?.let(::cleanBiography),
                similar = info?.let { similarArtists(sourceId, artist, it) }.orEmpty(),
            )
        }
    }

    // The rest of the artist's releases, outside the library, on shelves by
    // kind. Asked for apart from the other extras, since Octo looks the whole
    // discography up and answers more slowly, so the page shows them once
    // they come. Kept like the other extras; nothing when the server could
    // not be reached, so it is asked again next time.
    suspend fun outsideFor(artist: ArtistEntity): List<Pair<ReleaseGroup, List<OnlineAlbum>>>? {
        val client = (sessions.state.value as? SessionState.SignedIn)?.session?.client ?: return null
        return askOutside(client, artist, knownId = null)?.shelves
    }

    private suspend fun askOutside(client: SubsonicClient, artist: ArtistEntity, knownId: String?): OutsideReleases? {
        val sourceId = serverSourceId(client.baseUrl)
        return outsideCache.answer(outsideKey(client, artist), whole = { !it.moreComing }) {
            // No server id is no answer: the shown shelves stay and nothing is kept.
            val serverId = knownId ?: serverArtistId(client, sourceId, artist) ?: return@answer null
            answerOf { client.artist(serverId) }
                ?.let { OutsideReleases(serverId, outsideAlbumShelves(it.album, sourceId), it.octoAlbumsPending) }
        }
    }

    fun moreOutside(artist: ArtistEntity, pageOpen: Flow<Boolean>, following: AlbumFollowing = AlbumFollowing()): Flow<List<Pair<ReleaseGroup, List<OnlineAlbum>>>> =
        flow {
            val server = currentServer() ?: return@flow
            val first = outsideCache.peek("$server|${artist.id}") ?: return@flow
            followAlbums(
                first,
                moreComing = { it.moreComing },
                following = following,
                pageOpen = pageOpen,
                ask = {
                    askWhileOn(server, ::currentServer) {
                        (sessions.state.value as? SessionState.SignedIn)?.session?.client?.let { askOutside(it, artist, first.serverId) }
                    }
                },
                show = { emit(it.shelves) },
            )
        }

    private class OutsideReleases(
        val serverId: String,
        val shelves: List<Pair<ReleaseGroup, List<OnlineAlbum>>>,
        val moreComing: Boolean,
    )

    // The releases outside the library kept from the last answer for this
    // artist on the server signed in now, read without asking, so the page
    // has them on its first frame. Null when nobody is signed in.
    fun keptOutside(artist: ArtistEntity): Kept? =
        currentServer()?.let { server -> Kept(server, outsideCache.peek("$server|${artist.id}")?.shelves) }

    // Kept outside releases (none when nothing is kept), and the server they are for.
    data class Kept(val server: String, val shelves: List<Pair<ReleaseGroup, List<OnlineAlbum>>>?)

    private fun currentServer(): String? =
        (sessions.state.value as? SessionState.SignedIn)?.session?.client?.let { "${it.username}@${it.baseUrl}" }

    private fun outsideKey(client: SubsonicClient, artist: ArtistEntity) = "${client.username}@${client.baseUrl}|${artist.id}"

    // The artist's id on the server: the library's own when the artist came
    // from it, the server's artist of the same name when the library merged
    // them, or failing both, the one a search finds.
    private suspend fun serverArtistId(client: SubsonicClient, sourceId: String, artist: ArtistEntity): String? {
        serverArtistIdOf(artist.id, sourceId)?.let { return it }
        sources.artistsNamed(sourceId, searchKey(artist.name))
            .firstNotNullOfOrNull { row -> serverArtistIdOf(row.id, sourceId)?.takeIf { SongIdentity.sameArtistName(row.name, artist.name) } }
            ?.let { return it }
        val found = answerOf { client.search(artist.name, artists = 5, albums = 0, songs = 0).artist } ?: return null
        return found.firstOrNull { SongIdentity.sameArtistName(it.name, artist.name) }?.id
    }

    // Artists like this one, each opening in the library when it is there.
    private suspend fun similarArtists(sourceId: String, artist: ArtistEntity, info: ArtistInfo): List<SimilarArtist> {
        val others = info.similarArtist.filter { it.id.isNotEmpty() && !SongIdentity.sameArtistName(it.name, artist.name) }
        if (others.isEmpty()) return emptyList()
        val library = catalog.artistsWithKeys(others.map { searchKey(it.name) }.distinct()).associateBy { matchKey(it.name) }
        return others.map { other ->
            val known = library[matchKey(other.name)]
            SimilarArtist(
                name = known?.name ?: other.name,
                artwork = known?.artwork ?: onlineArtwork(sourceId, other.coverArt),
                libraryId = known?.id,
                serverId = other.id,
            )
        }.distinctBy { it.libraryId ?: it.serverId }
    }

    private suspend fun extensionsOf(server: String, client: SubsonicClient): Set<String> =
        extensions[server] ?: (answerOf { client.extensions() }?.mapTo(HashSet()) { it.name } ?: emptySet())
            .also { extensions[server] = it }

    // A server call's answer, or nothing when the server could not give one.
    private suspend fun <T> answerOf(call: suspend () -> T): T? =
        try {
            call()
        } catch (e: SubsonicException) {
            null
        }

    companion object {
        // How many artists' answers are kept now, for the memory log.
        val kept = AtomicInteger()

        // How many artists' outside releases are kept now.
        val outsideKept = AtomicInteger()
    }
}

// The server's own id for a library artist id of the form
// "<server source>:<id>". Nothing for other sources, or for an artist the
// library named itself because the server gave no id.
fun serverArtistIdOf(artistId: String, sourceId: String): String? =
    artistId.takeIf { it.startsWith("$sourceId:") }?.removePrefix("$sourceId:")?.takeIf { it.isNotEmpty() && !it.startsWith("artist:") }

// Top songs that are the artist's own, for a server asked by name, which
// can also send songs by someone else of a similar name.
internal fun ownSongs(songs: List<Song>, artistName: String): List<Song> =
    songs.filter { sameArtist(it.artist.orEmpty(), artistName) }
