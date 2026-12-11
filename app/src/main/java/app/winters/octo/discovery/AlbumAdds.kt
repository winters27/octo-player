package app.winters.octo.discovery

import app.winters.octo.catalog.OnlineDao
import app.winters.octo.catalog.OnlineSongEntity
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.WorkOwners
import app.winters.octo.catalog.isFind
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.ui.common.Feedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

// How long an album stays "being asked for" after its walk, at most, while
// the downloads list takes in the songs the walk asked for.
internal const val ASK_SETTLES_MS = 5_000L

// What an album's add needs from the rest of the app: the server's listing
// of the album, the downloads list, the finds already owned, and the words
// shown when it fails.
internal interface AlbumSteps {
    // The downloads list's step for each song asked for.
    val phases: Flow<Map<String, DownloadPhase>>

    // A fresh owner for one walk's rows.
    fun owner(): String

    // Reads the album's listing for `owner`; false when the server has none.
    suspend fun read(albumId: String, owner: String): Boolean

    // Hands the listing's songs on a page at a time.
    suspend fun findPages(owner: String, each: suspend (List<TrackEntity>) -> Unit)

    suspend fun clear(owner: String)

    // Stars the album and marks the songs `pages` hands on as asked for.
    suspend fun requestAlbumPaged(albumId: String, title: String, ok: OutsideDownloadOk, pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit): Boolean

    suspend fun requestAlbumPagedResult(
        albumId: String,
        title: String,
        ok: OutsideDownloadOk,
        pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit,
    ): DownloadAskResult = DownloadAskResult(requestAlbumPaged(albumId, title, ok, pages))

    fun owns(id: String): Boolean

    fun say(text: String)
}

private class AppAlbumSteps(
    private val downloads: Downloads,
    private val lists: ServerReads,
    private val owners: WorkOwners,
    private val owned: OwnedFinds,
    private val feedback: Feedback,
) : AlbumSteps {
    override val phases: Flow<Map<String, DownloadPhase>> = downloads.phases
    override fun owner(): String = owners.vm()
    override suspend fun read(albumId: String, owner: String): Boolean = lists.read(ServerListKind.Album, albumId, owner) != null
    override suspend fun findPages(owner: String, each: suspend (List<TrackEntity>) -> Unit) = lists.findPages(owner, each)
    override suspend fun clear(owner: String) = lists.clear(owner)
    override suspend fun requestAlbumPaged(albumId: String, title: String, ok: OutsideDownloadOk, pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit): Boolean =
        downloads.requestAlbumPagedResult(albumId, title, ok, pages).asked
    override suspend fun requestAlbumPagedResult(
        albumId: String,
        title: String,
        ok: OutsideDownloadOk,
        pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit,
    ): DownloadAskResult = downloads.requestAlbumPagedResult(albumId, title, ok, pages)
    override fun owns(id: String): Boolean = id in owned
    override fun say(text: String) = feedback.show(text)
}

// Whole albums found online asked for, from their page or from a card: which
// are being asked for right now, and the finds each one's add asked for, so
// a card shows how its album is going the same way its page does. `rows` are
// the rows asked for on the server in use; `settleMs` is how long an album
// waits at most for the downloads list after its walk.
@Singleton
class AlbumAdds internal constructor(
    private val steps: AlbumSteps,
    rows: Flow<List<OnlineSongEntity>>,
    private val settleMs: Long,
    private val scope: CoroutineScope,
) {
    @Inject constructor(
        downloads: Downloads,
        lists: ServerReads,
        owners: WorkOwners,
        owned: OwnedFinds,
        feedback: Feedback,
        online: OnlineDao,
        sessions: SessionRepository,
    ) : this(
        AppAlbumSteps(downloads, lists, owners, owned, feedback),
        combine(online.requestedFlow(), sessions.state) { rows, state -> rowsHere(rows, (state as? SessionState.SignedIn)?.session?.sourceId) },
        ASK_SETTLES_MS,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) {
        scope.launch {
            sessions.state
                .map { (it as? SessionState.SignedIn)?.session?.sourceId }
                .distinctUntilChanged()
                .drop(1)
                .collect { _expected.value = emptyMap() }
        }
    }

    private val _asking = MutableStateFlow<Set<String>>(emptySet())

    // Albums being asked for now: from the tap until the downloads list
    // holds every song the add asked for, so the plus never shows between.
    val asking: StateFlow<Set<String>> = _asking

    private val _expected = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    // The finds each album's last add here asked for, by album: what its
    // card counts as missing while the app runs. An empty set is an album
    // whose songs were all owned already.
    val expected: StateFlow<Map<String, Set<String>>> = _expected

    // Each album's finds asked for: those its add asked for here, and every
    // find asked for that the server files under it. Null until the rows
    // asked for have been read once.
    val finds: StateFlow<Map<String, Set<String>>?> = combine(rows, _expected, ::albumFinds)
        .stateIn(scope, SharingStarted.Eagerly, null)

    // The songs of each album's last ask in the rows, for a card after a
    // relaunch, when `expected` is empty. Null until read once.
    val lastAsks: StateFlow<Map<String, Set<String>>?> = rows
        .map(::albumLastAsks)
        .stateIn(scope, SharingStarted.Eagerly, null)

    // Asks for an album from a card, which holds none of its songs. The
    // album is marked as being asked for before anything starts, and a
    // second tap while it is does nothing.
    fun start(albumId: String, title: String, ok: OutsideDownloadOk) {
        if (!claim(albumId)) return
        scope.launch { run(albumId, title, ok, null) }
    }

    // Has the server download the album into the library, the songs it
    // lacks asked for a page at a time, from `pages`, the album's page's own.
    // Answers whether it was asked (true when a card's ask is already
    // running); when it was not, says so.
    suspend fun add(albumId: String, title: String, ok: OutsideDownloadOk, pages: suspend (suspend (List<TrackEntity>) -> Unit) -> Unit): Boolean {
        if (!claim(albumId)) return true
        return run(albumId, title, ok, pages)
    }

    // Marks the album as being asked for; false when it already was.
    private fun claim(albumId: String): Boolean = albumId !in _asking.getAndUpdate { it + albumId }

    private suspend fun run(albumId: String, title: String, ok: OutsideDownloadOk, pages: (suspend (suspend (List<TrackEntity>) -> Unit) -> Unit)?): Boolean {
        val walked = LinkedHashSet<String>()
        try {
            val outcome = if (pages != null) {
                steps.requestAlbumPagedResult(albumId, title, ok) { emit -> pages { page -> walked += askedIn(page); emit(page) } }
            } else {
                walk(albumId, title, ok) { page -> walked += askedIn(page) }
            }
            if (!outcome.asked) {
                val reason = outcome.refused ?: outcome.error
                steps.say(if (reason != null) "Could not add \"$title\": $reason" else "Could not add \"$title\"")
                return false
            }
            _expected.update { it + (albumId to walked.toSet()) }
            // Room's rows reach the downloads list a moment after the walk; wait until every
            // walked id is actively on its way (not stale None or Failed from an earlier attempt).
            withTimeoutOrNull(settleMs) {
                steps.phases.first { phases ->
                    walked.all { id ->
                        val p = phases[id]
                        p != null && p != DownloadPhase.None && p !is DownloadPhase.Failed
                    }
                }
            }
            return true
        } finally {
            _asking.update { it - albumId }
        }
    }

    private suspend fun walk(albumId: String, title: String, ok: OutsideDownloadOk, note: (List<TrackEntity>) -> Unit): DownloadAskResult {
        val owner = steps.owner()
        return try {
            if (!steps.read(albumId, owner)) return DownloadAskResult(false)
            steps.requestAlbumPagedResult(albumId, title, ok) { emit -> steps.findPages(owner) { page -> note(page); emit(page) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DownloadAskResult(false)
        } finally {
            withContext(NonCancellable) { steps.clear(owner) }
        }
    }

    // The finds of a page that the album's add asks for: those not owned
    // already, as `Downloads.requestAlbumPaged` picks them.
    private fun askedIn(page: List<TrackEntity>): List<String> = page.filter { isFind(it.id) && !steps.owns(it.id) }.map { it.id }
}

// The rows asked for on server `sourceId`; none while signed out.
fun rowsHere(rows: List<OnlineSongEntity>, sourceId: String?): List<OnlineSongEntity> =
    if (sourceId == null) emptyList() else rows.filter { it.sourceId == sourceId }

// Each album's finds asked for: `expected` by album, joined by every row
// asked for that names its album.
fun albumFinds(rows: List<OnlineSongEntity>, expected: Map<String, Set<String>>): Map<String, Set<String>> {
    val out = HashMap(expected)
    for (row in rows) {
        val album = row.albumId?.takeIf(String::isNotEmpty) ?: continue
        out[album] = out[album].orEmpty() + row.id
    }
    return out
}

// Each album's last ask in the rows asked for: of the groups of its rows
// asked for at one moment, the newest with two or more. One song asked alone
// (from search, say) is that song's ask, not the album's, even when it came
// after the album's.
fun albumLastAsks(rows: List<OnlineSongEntity>): Map<String, Set<String>> =
    rows.filter { it.requestedAt > 0 && !it.albumId.isNullOrEmpty() }
        .groupBy { it.albumId!! }
        .mapNotNull { (album, asked) ->
            asked.groupBy { it.requestedAt }
                .filterValues { it.size >= 2 }
                .maxByOrNull { it.key }
                ?.let { (_, group) -> album to group.map { it.id }.toSet() }
        }
        .toMap()

// How many of an album's songs its card waits for: the finds this run's
// add asked for, else the album's last ask in the rows, else its songs less
// those the library holds, at least one (a card only stands for an album
// with some).
fun albumMissing(expected: Set<String>?, lastAsk: Set<String>?, songCount: Int, ownedCount: Int?): Int =
    expected?.size ?: lastAsk?.size ?: albumMissing(songCount, ownedCount)

fun albumMissing(songCount: Int, ownedCount: Int?): Int = (songCount - (ownedCount ?: 0)).coerceAtLeast(1)

// The one step an album's add is on, from the steps of the songs asked for
// from it: the slowest step any song still on its way is on, with the fill
// the whole album's. Until as many songs are asked for as it lacks, it is
// asked for (Waiting) while `asking`, else not asked (None). A failed song
// fails the album only once no other is still on its way.
fun albumAddPhase(missing: Int, asked: List<DownloadPhase>, asking: Boolean): DownloadPhase {
    val live = asked.filter { it != DownloadPhase.None }
    if (live.size < missing) return if (asking) DownloadPhase.Waiting else DownloadPhase.None
    val open = live.filter { it != DownloadPhase.Done && it !is DownloadPhase.Failed }
    if (open.isEmpty()) return live.firstOrNull { it is DownloadPhase.Failed } ?: DownloadPhase.Done
    if (open.all { it == DownloadPhase.Adding }) return DownloadPhase.Adding
    if (open.all { it == DownloadPhase.Checking || it == DownloadPhase.Adding }) return DownloadPhase.Checking
    val started = live.any { it is DownloadPhase.Downloading || it == DownloadPhase.Checking || it == DownloadPhase.Adding || it == DownloadPhase.Done }
    if (started) return DownloadPhase.Downloading(albumFraction(live))
    if (open.any { it == DownloadPhase.Searching }) return DownloadPhase.Searching
    return DownloadPhase.Waiting
}

// How far a whole album has got: each song's share, a song past downloading
// whole, one waiting or searching nothing. Null while no song says how far.
fun albumFraction(phases: List<DownloadPhase>): Float? {
    var known = false
    var sum = 0f
    for (phase in phases) {
        when (phase) {
            is DownloadPhase.Downloading -> phase.progress?.let { known = true; sum += it.coerceIn(0f, 1f) }
            DownloadPhase.Checking, DownloadPhase.Adding, DownloadPhase.Done -> { known = true; sum += 1f }
            else -> Unit
        }
    }
    return if (known && phases.isNotEmpty()) sum / phases.size else null
}
