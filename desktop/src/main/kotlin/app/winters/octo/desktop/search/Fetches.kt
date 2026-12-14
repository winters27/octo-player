package app.winters.octo.desktop.search

import app.winters.octo.desktop.OutsideDownloadOk
import app.winters.octo.desktop.library.LibraryIndex
import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.mayDownloadOutside
import app.winters.octo.server.refusalNote
import app.winters.octo.desktop.library.askableSongs
import app.winters.octo.desktop.library.outsideIds
import app.winters.octo.desktop.server.userMessage
import app.winters.octo.subsonic.Acquisition
import app.winters.octo.subsonic.AcquisitionStage
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.ui.downloads.AskedSong
import app.winters.octo.ui.downloads.stillAsked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

// Where fetching one song into the library has got to, as the "+" button
// shows it: the plus, a ring filling, a check, or an alert.
sealed interface FetchPhase {
    data object None : FetchPhase
    data object Waiting : FetchPhase
    data object Searching : FetchPhase
    data class Downloading(val progress: Float?) : FetchPhase
    data object Checking : FetchPhase
    data object Adding : FetchPhase
    data object Done : FetchPhase
    data class Failed(val reason: String) : FetchPhase
}

// What the server's word for a download means, as on the phone. A finished
// download is "adding" until the server has taken it into the library.
fun phaseOf(acquisition: Acquisition): FetchPhase = when (acquisition.stage) {
    AcquisitionStage.Queued, AcquisitionStage.Unknown -> FetchPhase.Waiting
    AcquisitionStage.Searching -> FetchPhase.Searching
    AcquisitionStage.Downloading -> FetchPhase.Downloading(acquisition.fraction)
    AcquisitionStage.Verifying -> FetchPhase.Checking
    AcquisitionStage.Importing -> FetchPhase.Adding
    AcquisitionStage.Done -> FetchPhase.Done
    AcquisitionStage.Failed -> FetchPhase.Failed(acquisition.error?.trim()?.takeIf(String::isNotEmpty) ?: "the server did not say why")
}

// The words a screen reader says for a phase.
fun phaseText(phase: FetchPhase): String = when (phase) {
    FetchPhase.None -> "Not in your library"
    FetchPhase.Waiting -> "Waiting its turn"
    FetchPhase.Searching -> "Searching for a source"
    is FetchPhase.Downloading -> phase.progress?.let { "Downloading, ${(it * 100).roundToInt()} percent" } ?: "Downloading"
    FetchPhase.Checking -> "Checking it's the right song"
    FetchPhase.Adding -> "Adding to your library"
    FetchPhase.Done -> "In your library"
    is FetchPhase.Failed -> "Could not add it: ${phase.reason}"
}

// Whether a song is on its way: asked for and not yet in the library or failed.
val FetchPhase.inFlight: Boolean
    get() = this == FetchPhase.Waiting || this == FetchPhase.Searching || this is FetchPhase.Downloading ||
        this == FetchPhase.Checking || this == FetchPhase.Adding

// How often to ask how the downloads are going while any is on its way.
const val FETCH_POLL_MS = 2_000L

internal const val MAX_TERMINAL_PHASES = 1_000
internal const val MAX_LANDED = 2_000
internal const val MAX_ALBUMS = 256
internal const val MAX_ALBUM_FAILURES = 256

// Has an Octo server fetch songs found online into the library: starring a
// find asks for it, and the server's octoAcquisitions list says how each is
// going. Only used when the server lists that extension.
class Fetches(
    private val client: SubsonicClient,
    parent: CoroutineScope,
    // Called when a song has arrived, so the library is read again.
    private val onArrived: () -> Unit = {},
    // Called when a song was asked for, so the downloads drawer looks now.
    private val onAsked: () -> Unit = {},
    private val pollMs: Long = FETCH_POLL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    // What an add does for this account, and the server's mode: a download
    // is asked for only while the add downloads, whatever a screen drew
    // before the mode changed.
    private val outsideAdd: () -> OutsideAdd = { OutsideAdd.Download },
    private val mode: () -> OutsideMusic = { OutsideMusic.Unreported },
    // Says why an ask was not sent.
    private val onRefused: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))

    // Whether this account's add does not download now: then nothing is
    // starred, no phase changes, and the words say why.
    private fun refused(): Boolean {
        val add = outsideAdd()
        if (mayDownloadOutside(add)) return false
        onRefused(refusalNote(mode(), add))
        return true
    }

    private val _phases = MutableStateFlow<Map<String, FetchPhase>>(emptyMap())

    // Each song asked for, by its id on the server.
    val phases: StateFlow<Map<String, FetchPhase>> = _phases

    private val watchLock = Any()
    private var watch: Job? = null

    // The library's own id for each song brought in, once the server names
    // it, so the song plays from the file it fetched rather than streaming
    // from where it was found.
    private val landed: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > MAX_LANDED
        },
    )

    // When each song was asked for, once the server took the ask.
    private val askedAt = ConcurrentHashMap<String, Long>()

    internal val landedCount: Int get() = synchronized(landed) { landed.size }
    internal val askedCount: Int get() = askedAt.size
    internal val isClosed: Boolean get() = !scope.isActive

    fun close() {
        synchronized(watchLock) {
            watch?.cancel()
            watch = null
        }
        scope.cancel()
    }

    private val _albums = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    // Each album asked for here, with the ids of its songs that were outside
    // the library when it was last asked: what its card counts as missing.
    // An empty set is an album whose songs were all in the library already.
    val albums: StateFlow<Map<String, Set<String>>> = _albums

    private val _askingAlbums = MutableStateFlow<Set<String>>(emptySet())

    // Albums being read before their songs are asked for.
    val askingAlbums: StateFlow<Set<String>> = _askingAlbums

    private val _albumFailures = MutableStateFlow<Map<String, String>>(emptyMap())

    // Albums that could not even be read, with why.
    val albumFailures: StateFlow<Map<String, String>> = _albumFailures

    private val _listedAlbums = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    // From the server's list when this run began (resume): the songs still on
    // their way, by album name (albumKey), two or more to an album. What a
    // card whose album was not asked for in this run counts as its ask.
    val listedAlbums: StateFlow<Map<String, Set<String>>> = _listedAlbums

    // Takes up, once, the downloads the server lists from before this run:
    // each one still on its way joins `phases` and is followed, and its
    // album is remembered by name.
    fun resume() {
        scope.launch {
            val list = try {
                client.acquisitions()
            } catch (e: SubsonicException) {
                return@launch
            }
            val now = clock()
            val open = list.groupBy { it.id }.values
                .map { rows -> rows.maxBy { it.startedAt.orEmpty() } }
                .filter { phaseOf(it).inFlight }
            open.forEach { askedAt.putIfAbsent(it.id, now) }
            _phases.update { phases -> phases + open.filter { it.id !in phases }.associate { it.id to phaseOf(it) } }
            _listedAlbums.value = listedAlbums(open)
            follow()
        }
    }

    // Asks for an album in one album star call (matching Android and iOS),
    // marking its songs that the library lacks and are not already on their way
    // as waiting before listing the album so a card never flashes a plus between.
    fun requestAlbum(albumId: String, songs: List<Song>, outside: Set<String>, ok: OutsideDownloadOk) {
        if (refused()) return
        _albumFailures.update { it - albumId }
        val outsideSet = songs.filter { song -> song.id in outside }.map { song -> song.id }.toSet()
        val askable = askableSongs(songs, outside, phases.value).map(Song::id)
        if (askable.isEmpty()) {
            _albums.update { capAlbums((it - albumId) + (albumId to outsideSet), _phases.value) }
            return
        }
        askable.forEach { askedAt.remove(it) }
        _phases.update { phases -> phases + askable.associateWith { FetchPhase.Waiting } }
        _albums.update { capAlbums((it - albumId) + (albumId to outsideSet), _phases.value) }
        scope.launch {
            try {
                client.starAlbums(listOf(albumId))
                val now = clock()
                askable.forEach { askedAt[it] = now }
                onAsked()
                follow()
            } catch (e: SubsonicException) {
                val reason = e.userMessage()
                askable.forEach { askedAt.remove(it) }
                _phases.update { phases ->
                    capTerminalPhases((phases - askable.toSet()) + askable.associateWith { FetchPhase.Failed(reason) })
                }
                _albumFailures.update { capAlbumFailures((it - albumId) + (albumId to reason)) }
            }
        }
    }

    // The same from a card, which holds none of its songs: reads the album
    // first, the library telling which songs it lacks (`index`). A second
    // press while it reads does nothing. An album that cannot be read, or
    // lists no songs, fails before anything is starred.
    fun requestAlbum(albumId: String, index: LibraryIndex?, ok: OutsideDownloadOk) {
        if (refused()) return
        if (albumId in _askingAlbums.getAndUpdate { it + albumId }) return
        _albumFailures.update { it - albumId }
        scope.launch {
            try {
                val songs = client.album(albumId).song
                if (songs.isEmpty()) {
                    _albumFailures.update { capAlbumFailures((it - albumId) + (albumId to "the server listed no songs for it")) }
                } else {
                    requestAlbum(albumId, songs, outsideIds(songs, index, canFetch = true), ok)
                }
            } catch (e: SubsonicException) {
                _albumFailures.update { capAlbumFailures((it - albumId) + (albumId to e.userMessage())) }
            } finally {
                _askingAlbums.update { it - albumId }
            }
        }
    }

    fun phase(id: String): FetchPhase = phases.value[id] ?: FetchPhase.None

    // The library copy of a song asked for here, if it has landed.
    fun landedId(id: String): String? = landed[id]

    // Lets go of each song brought in here whose library copy the library
    // no longer has (`has` answers by library id), as when it was deleted,
    // so its "+" asks for it again.
    fun forgetGone(has: (String) -> Boolean) {
        val snapshot = synchronized(landed) { landed.entries.map { it.key to it.value } }
        val gone = snapshot.filter { (_, libraryId) -> !has(libraryId) }.mapTo(HashSet()) { it.first }
        if (gone.isEmpty()) return
        synchronized(landed) {
            gone.forEach { landed.remove(it) }
        }
        gone.forEach { askedAt.remove(it) }
        _phases.update { phases -> phases.filterKeys { it !in gone } }
    }

    // Lets go of the songs whose ask the server took back (Remove), by their
    // ids on the server, so each one's "+" asks for it again. A song already
    // in the library stays as it is.
    fun forgetAsked(ids: Collection<String>) {
        val gone = ids.filter { id -> phases.value[id].let { it != null && it != FetchPhase.Done } }
        if (gone.isEmpty()) return
        gone.forEach { askedAt.remove(it) }
        _phases.update { phases -> phases.filterKeys { it !in gone } }
    }

    // Asks the server to fetch a song. A failed one can be asked again.
    fun request(id: String, ok: OutsideDownloadOk) {
        if (refused()) return
        val now = phase(id)
        if (now != FetchPhase.None && now !is FetchPhase.Failed) return
        askedAt.remove(id)
        _phases.update { it + (id to FetchPhase.Waiting) }
        scope.launch {
            try {
                client.star(listOf(id))
                askedAt[id] = clock()
                onAsked()
                follow()
            } catch (e: SubsonicException) {
                askedAt.remove(id)
                _phases.update { capTerminalPhases((it - id) + (id to FetchPhase.Failed(e.userMessage()))) }
            }
        }
    }

    // Asks how things are going until nothing is on its way.
    private fun follow() {
        synchronized(watchLock) {
            if (!scope.isActive || watch?.isActive == true) return
            watch = scope.launch {
                while (isActive && _phases.value.values.any { it.inFlight }) {
                    poll()
                    delay(pollMs)
                }
            }
        }
    }

    // One look at the server's list. Each song asked for takes the newest
    // entry with its id. One the list does not show is no longer on its way
    // once it is not still taken as asked for (stillAsked), so it can be
    // asked for again; until the server took the ask it stays queued.
    suspend fun poll() {
        val since = clock()
        val list = try {
            client.acquisitions()
        } catch (e: SubsonicException) {
            return
        }
        val now = clock()
        var arrived = false
        var dropAsked = emptyList<Pair<String, Long>>()
        var newlyLanded = emptyList<Pair<String, String>>()
        _phases.update { phases ->
            arrived = false
            val drops = ArrayList<Pair<String, Long>>()
            val landedNow = ArrayList<Pair<String, String>>()
            val updated = LinkedHashMap<String, FetchPhase>(phases.size)
            val newlyTerminal = ArrayList<Pair<String, FetchPhase>>()
            for ((id, phase) in phases) {
                if (!phase.inFlight) {
                    updated[id] = phase
                    continue
                }
                val entry = list.filter { it.id == id }.maxByOrNull { it.startedAt.orEmpty() }
                if (entry == null) {
                    val asked = askedAt[id]
                    if (asked != null && !stillAsked(AskedSong(id, asked), since, now)) {
                        drops += id to asked
                    } else {
                        updated[id] = phase
                    }
                    continue
                }
                val next = phaseOf(entry)
                if (next.inFlight) {
                    updated[id] = next
                } else {
                    newlyTerminal += id to next
                    askedAt[id]?.let { drops += id to it }
                    if (next == FetchPhase.Done) {
                        arrived = true
                        entry.libraryId?.takeIf(String::isNotBlank)?.let { library -> landedNow += id to library }
                    }
                }
            }
            for ((id, phase) in newlyTerminal) {
                updated[id] = phase
            }
            dropAsked = drops
            newlyLanded = landedNow
            capTerminalPhases(updated)
        }
        dropAsked.forEach { (id, askedTime) -> askedAt.remove(id, askedTime) }
        if (newlyLanded.isNotEmpty()) {
            synchronized(landed) {
                newlyLanded.forEach { (id, library) -> landed[id] = library }
            }
        }
        if (arrived) onArrived()
    }

    private fun capTerminalPhases(phases: Map<String, FetchPhase>): Map<String, FetchPhase> {
        val terminal = phases.values.count { !it.inFlight }
        if (terminal <= MAX_TERMINAL_PHASES) return phases
        var drop = terminal - MAX_TERMINAL_PHASES
        val out = LinkedHashMap<String, FetchPhase>(phases.size - drop)
        for ((id, phase) in phases) {
            if (!phase.inFlight && drop > 0) {
                drop--
                continue
            }
            out[id] = phase
        }
        return out
    }

    private fun capAlbums(albums: Map<String, Set<String>>, phases: Map<String, FetchPhase>): Map<String, Set<String>> {
        if (albums.size <= MAX_ALBUMS) return albums
        val out = LinkedHashMap(albums)
        var excess = out.size - MAX_ALBUMS
        val iter = out.entries.iterator()
        while (excess > 0 && iter.hasNext()) {
            val (_, songIds) = iter.next()
            val active = songIds.any { phases[it]?.inFlight == true }
            if (!active) {
                iter.remove()
                excess--
            }
        }
        while (out.size > MAX_ALBUMS) {
            val first = out.keys.firstOrNull() ?: break
            out.remove(first)
        }
        return out
    }

    private fun capAlbumFailures(failures: Map<String, String>): Map<String, String> {
        if (failures.size <= MAX_ALBUM_FAILURES) return failures
        val drop = failures.size - MAX_ALBUM_FAILURES
        val out = LinkedHashMap<String, String>(MAX_ALBUM_FAILURES)
        var skipped = 0
        for ((k, v) in failures) {
            if (skipped < drop) {
                skipped++
                continue
            }
            out[k] = v
        }
        return out
    }
}

// The songs still on their way in the server's list, by album name
// (albumKey), for albums with two or more of them: one song asked alone is
// that song's ask, not its album's.
fun listedAlbums(open: Collection<Acquisition>): Map<String, Set<String>> =
    open.filter { !it.album.isNullOrBlank() }
        .groupBy { albumKey(it.album!!, it.artist) }
        .mapValues { (_, rows) -> rows.map { it.id }.toSet() }
        .filterValues { it.size >= 2 }

// An album's name and artist as the server's list and a card both give
// them, for matching the two: two albums of one name by different artists
// stay apart.
fun albumKey(name: String, artist: String): String = name.trim().lowercase() + "\u0000" + artist.trim().lowercase()
