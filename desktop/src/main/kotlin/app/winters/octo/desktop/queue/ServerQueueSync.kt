package app.winters.octo.desktop.queue

import app.winters.octo.connect.SavedQueueOffer
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.player.SavedQueue
import app.winters.octo.desktop.server.Connection
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.system.isOpenedFile
import app.winters.octo.desktop.system.readSaved
import app.winters.octo.desktop.system.saveWhole
import app.winters.octo.playback.isRadio
import app.winters.octo.server.FLOOR_SAVE_COMPUTER_MS
import app.winters.octo.server.OwedSaveStep
import app.winters.octo.server.RemoteQueue
import app.winters.octo.server.ServerQueue
import app.winters.octo.server.isOwnSaveByContent
import app.winters.octo.server.owedSaveStep
import app.winters.octo.server.remoteQueueOf
import app.winters.octo.server.serverTime
import app.winters.octo.server.shouldOfferSavedQueue
import app.winters.octo.server.trimmed
import app.winters.octo.subsonic.INDEX_BASED_QUEUE
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

// How long the queue has to stay put before it is saved on the server.
private const val SAVE_AFTER_MS = 10_000L

// Coming back to the window more often than this asks the server only once.
private const val CHECK_EVERY_MS = 30_000L

// The queue as the server should keep it: server songs in the order they
// play (songs opened from files and live radio are left out), the current one's place,
// and where in it. When the current song is not on the server, the next
// one that is takes its place, from its start. Null when none is.
fun serverQueueOf(state: PlayerState, positionMs: Long): ServerQueue? {
    val current = state.current ?: return null
    val order = state.played + current + state.upcoming
    val currentRank = state.played.size
    val kept = order.withIndex().filter { !isOpenedFile(it.value.song.id) && !isRadio(it.value.song.id) }
    if (kept.isEmpty()) return null
    val ids = kept.map { it.value.song.id }
    val exact = kept.indexOfFirst { it.index == currentRank }
    if (exact >= 0) return ServerQueue(ids, exact, positionMs.coerceAtLeast(0))
    val next = kept.indexOfFirst { it.index > currentRank }
    return ServerQueue(ids, if (next >= 0) next else kept.lastIndex, 0)
}

// A queue saved on the server by another device, as the strip may offer it,
// and the queue itself to load when it is taken.
class SavedElsewhere(val offer: SavedQueueOffer, internal val remote: RemoteQueue)

// When this account last saved a queue on the server, the server's own
// time for that save, the newest offer answered, and the songs (as a hash)
// and place of that save, so a server whose answers carry no time still
// shows its own save as this account's after a restart.
@Serializable
private data class SyncMarks(
    val savedAt: Long = 0,
    val ownStamp: Long? = null,
    val answeredAt: Long = 0,
    val sentIdsHash: Int? = null,
    val sentIndex: Int? = null,
)

private val json = Json { ignoreUnknownKeys = true }

// Keeps the play queue on the server, as the phone does, so the phone (or
// another app) can carry on from it, and reads a queue saved elsewhere for
// the strip to offer. Saves a short while after the queue or the song
// changes, at a pause, every 15 s while playing with Octo Connect not
// online, and on quitting when something is still owed. A save that could
// not be sent stays owed and is tried again later. On unless switched off
// in Settings.
class ServerQueueSync(
    private val player: DesktopPlayer,
    private val settings: SettingsStore,
    private val connection: () -> Connection?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val saveAfterMs: Long = SAVE_AFTER_MS,
    private val now: () -> Long = System::currentTimeMillis,
    private val floorEveryMs: Long = FLOOR_SAVE_COMPUTER_MS,
) {
    // The signed-in account's folder, or null while signed out.
    @Volatile var folder: File? = null

    // The server's clock, read through Octo Connect when it is online.
    @Volatile var serverNow: () -> Long = now

    // Whether Octo Connect is online now; while it is not, a playing queue
    // is saved at least every 15 s, so the others can still pick it up.
    @Volatile var connectOnline: () -> Boolean = { false }

    private val _saved = MutableStateFlow<SavedElsewhere?>(null)

    // A queue saved on another device that the strip may offer.
    val saved: StateFlow<SavedElsewhere?> = _saved.asStateFlow()

    private val saving = Mutex()
    private var pending: Job? = null
    @Volatile private var skipPauseSave = false
    private var lastSent: ServerQueue? = null
    private var lastCheck = 0L

    // Since when (this computer's clock) a save is owed: the queue was
    // played or edited since the last save reached the server.
    @Volatile private var owedSince: Long? = null
    @Volatile private var owedFailed = false

    // A queue put back (from disk, or taken from an offer) is not a change,
    // so it is not saved over a newer queue from elsewhere.
    private var baseline: Pair<List<String>, Int>? = null

    private val on: Boolean get() = settings.current.listening.syncQueue

    private class CursorShape(val played: List<QueueEntry>, val current: QueueEntry, val upcoming: List<QueueEntry>)

    private fun sameCursorShape(a: CursorShape?, b: CursorShape?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.played === b.played && a.current.key == b.current.key && a.current.song.id == b.current.song.id && a.upcoming === b.upcoming
    }

    fun start(): Job = scope.launch {
        launch {
            player.state
                .map { state -> state.current?.let { CursorShape(state.played, it, state.upcoming) } }
                .distinctUntilChanged(::sameCursorShape)
                .map { shape ->
                    shape?.let {
                        val ids = ArrayList<String>(it.played.size + 1 + it.upcoming.size)
                        it.played.forEach { e -> ids.add(e.song.id) }
                        ids.add(it.current.song.id)
                        it.upcoming.forEach { e -> ids.add(e.song.id) }
                        Placing(ids, it.played.size)
                    }
                }
                .distinctUntilChanged()
                .drop(1)
                .collect { placing -> if (placing != null) changed(placing) }
        }
        launch {
            player.state.map { it.playing }.distinctUntilChanged().drop(1).collect { playing -> if (!playing) paused() }
        }
        launch {
            player.state.map { it.playing }.distinctUntilChanged().collectLatest { playing ->
                if (!playing) return@collectLatest
                owe()
                while (true) {
                    delay(floorEveryMs)
                    if (!connectOnline()) save(exact = true, floor = true)
                }
            }
        }
    }

    // What was put back is where things stand, not something new to save.
    fun restored(saved: SavedQueue) {
        baseline = saved.order.map { saved.songs[it].id } to saved.order.indexOf(saved.index)
    }

    // The queue the player holds now was put back from this computer, not
    // played: a pause before anything changes sends nothing, so it never
    // lands over a newer queue on a server just switched to.
    fun putBack() {
        lastSent = serverQueueOf(player.state.value, player.positionMs())?.trimmed()
    }

    // A server was signed in to, or signed out of.
    fun reset() {
        pending?.cancel()
        lastSent = null
        lastCheck = 0
        owedSince = null
        owedFailed = false
        _saved.value = null
    }

    // The window came forward, or Octo signed in: look for a queue saved
    // elsewhere, and send a save still owed. Asks the server at most every
    // half minute.
    fun check(force: Boolean = false) {
        val at = now()
        if (!force && at - lastCheck < CHECK_EVERY_MS) return
        lastCheck = at
        scope.launch {
            retryOwed()
            _saved.value = withContext(io) { runCatching { lookForSaved() }.getOrNull() }
        }
    }

    // The pause about to happen was made by another device taking the
    // music over: this computer's queue is no longer the one to keep, so
    // that pause saves nothing. Only a pause of music playing now counts.
    fun skipNextPauseSave() {
        if (!player.state.value.playing) return
        skipPauseSave = true
    }

    // The queue just taken over from another device is saved once, at once,
    // as this computer's.
    fun saveNow() {
        baseline = null
        owe()
        scope.launch { save(exact = true) }
    }

    // Loads a queue saved elsewhere and plays it from where it was left.
    fun take(offer: SavedElsewhere) {
        val remote = offer.remote
        val saved = SavedQueue(remote.songs, remote.songs.indices.toList(), remote.index, remote.positionMs)
        restored(saved)
        player.restore(saved)
        player.resume()
        if (_saved.value === offer) _saved.value = null
        val at = remote.changedAt ?: return
        scope.launch(io) { updateMarks { it.copy(answeredAt = maxOf(it.answeredAt, at)) } }
    }

    // Octo is quitting: a save still owed is sent now.
    suspend fun leaving() {
        if (owedSince == null) return
        save(exact = true)
    }

    // The network came back: a save that could not be sent is sent now,
    // unless a newer queue was saved meanwhile or it is over an hour old.
    suspend fun retryOwed() {
        val since = owedSince ?: return
        if (!owedFailed) return
        val server = connection() ?: return
        val found = withContext(io) { runCatching { remote(server) }.getOrNull() }
        val owedAtServer = since + (serverNow() - now())
        when (owedSaveStep(since, now(), found?.changedAt, readMarks().ownStamp, isOwnSave(found), owedAtServer)) {
            OwedSaveStep.Send -> save(exact = true)
            OwedSaveStep.Skip, OwedSaveStep.Drop -> {
                owedSince = null
                owedFailed = false
            }
        }
    }

    private fun owe() {
        if (owedSince == null) owedSince = now()
    }

    private data class Placing(val ids: List<String>, val index: Int)

    private fun changed(placing: Placing) {
        if (baseline == placing.ids to placing.index) return
        baseline = null
        owe()
        pending?.cancel()
        pending = scope.launch {
            delay(saveAfterMs)
            save(exact = false)
        }
    }

    private fun paused() {
        baseline = null
        pending?.cancel()
        if (skipPauseSave) {
            skipPauseSave = false
            owedSince = null
            return
        }
        pending = scope.launch { save(exact = true) }
    }

    // A save after a change is skipped when only the position moved; a
    // save at a pause is skipped only when nothing did. A save made while
    // Octo Connect is not online asks the server for nothing more when its
    // answer leaves out the server's time.
    private suspend fun save(exact: Boolean, floor: Boolean = false) {
        if (!on) return
        val server = connection() ?: return
        val state = player.state.value
        val queue = serverQueueOf(state, player.positionMs())?.trimmed() ?: return
        withContext(io) {
            saving.withLock {
                val sent = lastSent
                if (sent == queue || (!exact && sent?.ids == queue.ids && sent.index == queue.index)) {
                    if (sent == queue && !player.state.value.playing) owedSince = null
                    return@withLock
                }
                val byIndex = server.supports(INDEX_BASED_QUEUE)
                val changed = try {
                    if (byIndex) server.client.savePlayQueueByIndex(queue.ids, queue.index, queue.positionMs)
                    else server.client.savePlayQueue(queue.ids, queue.index, queue.positionMs)
                } catch (e: SubsonicException) {
                    owe()
                    owedFailed = true
                    return@withLock
                }
                lastSent = queue
                owedFailed = false
                owedSince = if (player.state.value.playing) now() else null
                val stamp = serverTime(changed) ?: if (floor) null else runCatching { remote(server) }.getOrNull()?.changedAt
                updateMarks { it.copy(savedAt = now(), ownStamp = stamp ?: it.ownStamp, sentIdsHash = queue.ids.hashCode(), sentIndex = queue.index) }
            }
        }
    }

    private suspend fun lookForSaved(): SavedElsewhere? {
        if (!on) return null
        val server = connection() ?: return null
        val found = try {
            remote(server)
        } catch (e: SubsonicException) {
            return null
        }
        val current = found?.current ?: return null
        val marks = readMarks()
        if (!shouldOfferSavedQueue(found, marks.ownStamp, marks.answeredAt, serverNow())) return null
        val own = isOwnSave(found, marks)
        val offer = SavedQueueOffer(
            trackId = current.id,
            changedMs = found.changedAt ?: return null,
            changedBy = found.changedBy,
            own = own,
            title = current.title,
            artist = current.displayArtist ?: current.artist.orEmpty(),
            coverArtId = current.coverArt,
        )
        return SavedElsewhere(offer, found)
    }

    // Whether the server's saved queue is the one this account sent last, by
    // its songs and place: the save made since Octo started, else the one
    // recorded before it was closed.
    private fun isOwnSave(found: RemoteQueue?, marks: SyncMarks = readMarks()): Boolean {
        val sent = lastSent
        if (sent != null) return isOwnSaveByContent(found, sent.ids, sent.index)
        val hash = marks.sentIdsHash ?: return false
        return found != null && found.index == marks.sentIndex && found.songs.map { it.id }.hashCode() == hash
    }

    private suspend fun remote(server: Connection): RemoteQueue? =
        if (server.supports(INDEX_BASED_QUEUE)) server.client.playQueueByIndex()?.let(::remoteQueueOf)
        else server.client.playQueue()?.let(::remoteQueueOf)

    private val marksFile get() = folder?.let { File(it, "queue-sync.json") }

    @Synchronized
    private fun readMarks(): SyncMarks =
        marksFile?.let(::readSaved)?.let { runCatching { json.decodeFromString(SyncMarks.serializer(), it) }.getOrNull() } ?: SyncMarks()

    @Synchronized
    private fun updateMarks(change: (SyncMarks) -> SyncMarks) {
        val file = marksFile ?: return
        saveWhole(file, json.encodeToString(SyncMarks.serializer(), change(readMarks())))
    }
}
