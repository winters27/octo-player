package app.winters.octo.server

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.winters.octo.catalog.SourceDao
import app.winters.octo.connect.SavedQueueOffer
import app.winters.octo.data.Drains
import app.winters.octo.data.Session
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.lyrics.NetworkWatch
import app.winters.octo.playback.QueueSnapshot
import app.winters.octo.subsonic.INDEX_BASED_QUEUE
import app.winters.octo.subsonic.PlayQueue
import app.winters.octo.subsonic.PlayQueueByIndex
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton

// The name the app gives servers as its client (SubsonicClient's `c`). A
// queue saved under any other name came from another app or device.
const val OUR_CLIENT_NAME = "Octo"

// How long the queue has to stay put before it is saved on the server.
private const val SAVE_AFTER_MS = 10_000L

// Coming back to the front more often than this asks the server only once.
private const val CHECK_EVERY_MS = 30_000L

// How long the queue has to reach a server being left.
private const val LEAVE_SAVE_MS = 3_000L

// The phone's queue as a queue for the server. Songs the server does not
// have are left out. With shuffle on, the songs go in the order they will
// play, so the other device carries on with the same songs next. When the
// current song is not on the server, the next one that is takes its place,
// from its start. Null when no song is on the server.
fun serverQueueOf(snapshot: QueueSnapshot, serverIdOf: (String) -> String?): ServerQueue? {
    val ids = snapshot.trackIds
    val shuffled = snapshot.shuffle && snapshot.shuffleOrder.size == ids.size && snapshot.shuffleOrder.toSet() == ids.indices.toSet()
    val order = if (shuffled) snapshot.shuffleOrder else ids.indices.toList()
    // Each song on the server: its place in play order, and its server id.
    val kept = order.mapIndexedNotNull { rank, position -> serverIdOf(ids[position])?.let { Triple(rank, position, it) } }
    if (kept.isEmpty()) return null
    val serverIds = kept.map { it.third }
    val exact = kept.indexOfFirst { it.second == snapshot.index }
    if (exact >= 0) return ServerQueue(serverIds, exact, snapshot.positionMs.coerceAtLeast(0))
    val currentRank = order.indexOf(snapshot.index)
    val next = kept.indexOfFirst { it.first > currentRank }
    return ServerQueue(serverIds, if (next >= 0) next else kept.lastIndex, 0)
}

// The queue saved on the server as an offer reads it, never holding its
// songs: the answer drained to a file, read once for its head and how many
// songs it has, then once more for the song it was on (by place, or the
// first with the current song's id, else the first), as remoteQueueOf has
// it. Its songs are that one song. Null when the server keeps no queue.
internal suspend fun offeredQueue(client: SubsonicClient, byIndex: Boolean, drains: Drains): RemoteQueue? =
    offeredQueueChecked(client, byIndex, drains, null).remote

// The queue saved on the server as offeredQueue reads it, and whether it is
// the queue `sent` (its songs and current place), compared as it is read.
internal class OfferedQueue(val remote: RemoteQueue?, val sameAsSent: Boolean)

/** A queue this phone sent, as kept across restarts: its songs' ids by their FNV-1a hash, and its place. */
internal data class SentMark(val idsHash: Long, val index: Int)

/** FNV-1a over song ids, one at a time, each closed by a separator so ids never run together. */
internal class IdsHash {
    var value: Long = FNV_OFFSET
        private set

    fun add(id: String) {
        for (c in id) value = (value xor c.code.toLong()) * FNV_PRIME
        value = (value xor ID_END) * FNV_PRIME
    }

    private companion object {
        const val FNV_OFFSET = -0x340d631b7bdddcdbL
        const val FNV_PRIME = 0x100000001b3L
        const val ID_END = 0x1FL
    }
}

internal fun sentMarkOf(queue: ServerQueue): SentMark = SentMark(IdsHash().apply { queue.ids.forEach(::add) }.value, queue.index)

internal suspend fun offeredQueueChecked(client: SubsonicClient, byIndex: Boolean, drains: Drains, sent: SentMark?): OfferedQueue =
    drains.use("server-offer-${System.nanoTime()}.json") { file ->
        client.drainPlayQueue(byIndex, file)
        var count = 0
        val head = client.readPlayQueue(file, byIndex) { songs -> count += songs.size }
        if (count == 0) return@use OfferedQueue(null, false)
        val wanted = if (byIndex) (head.currentIndex ?: 0).coerceIn(0, count - 1) else -1
        var at = 0
        var byId: Song? = null
        var first: Song? = null
        var indexed: Song? = null
        val hash = IdsHash()
        var currentAt = -1
        client.readPlayQueue(file, byIndex) { songs ->
            for (song in songs) {
                if (at == 0) first = song
                if (at == wanted) indexed = song
                if (!byIndex && byId == null && song.id == head.currentId) {
                    byId = song
                    currentAt = at
                }
                hash.add(song.id)
                at++
            }
        }
        val same = sent != null && sent.idsHash == hash.value
        val current = if (byIndex) indexed else byId ?: first
        val index = if (byIndex) wanted else currentAt.coerceAtLeast(0)
        val remote = current?.let {
            RemoteQueue(
                songs = listOf(it),
                index = 0,
                // A position only means something in the song it was saved for.
                positionMs = if (byIndex || byId != null) head.positionMs.coerceAtLeast(0) else 0,
                changedAt = serverTime(head.changed),
                changedBy = head.changedBy,
            )
        }
        OfferedQueue(remote, same && remote != null && sent?.index == index)
    }

// An offer to pick up the server's saved queue, as the strip reads it.
fun savedOfferOf(offer: ResumeOffer): SavedQueueOffer = SavedQueueOffer(
    trackId = offer.remote.current?.id,
    changedMs = offer.remote.changedAt ?: 0L,
    changedBy = offer.remote.changedBy,
    title = offer.title,
    artist = offer.artist.orEmpty(),
    coverArtId = offer.remote.current?.coverArt,
)

// An offer to carry on from another device.
class ResumeOffer(val device: String, val title: String, val artist: String?, internal val remote: RemoteQueue)

private val Context.queueData by preferencesDataStore("server_queue")

// Keeps the play queue on the server, so another device (or another app)
// can carry on from it, and offers to carry on from a queue saved elsewhere.
// Saves a short while after the queue or the song changes, and at a pause.
@Singleton
class QueueSync internal constructor(
    private val context: Context,
    private val session: () -> Session?,
    private val signedInSession: suspend () -> Session?,
    private val serverIdsOf: suspend (sourceId: String, trackIds: List<String>) -> Map<String, String>,
    private val drains: Drains,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val saveAfterMs: Long = SAVE_AFTER_MS,
    networkChanges: Flow<Unit> = emptyFlow(),
    private val wallNow: () -> Long = { System.currentTimeMillis() },
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        sessions: SessionRepository,
        sources: SourceDao,
        drains: Drains,
        network: NetworkWatch,
    ) : this(
        context,
        { (sessions.state.value as? SessionState.SignedIn)?.session },
        {
            val state = withTimeoutOrNull(3_000) { sessions.state.first { it !is SessionState.Loading } }
            (state as? SessionState.SignedIn)?.session
        },
        { sourceId, ids -> sources.serverIdsOf(sourceId, ids) },
        drains,
        networkChanges = network.changes,
    )

    private val saving = Mutex()
    private var pending: Job? = null
    @Volatile private var skipPauseSave = false

    @Volatile var holdOffers: () -> Boolean = { false }

    // The server's clock, and whether Octo Connect is online, as Connect
    // knows them.
    @Volatile var serverNow: () -> Long = { System.currentTimeMillis() }
    @Volatile var connectOnline: () -> Boolean = { false }

    // A save this phone still owes the server: what to send, and since when
    // (this phone's clock). Owed once it played or the queue changed, until
    // a save of it went through.
    private class Owed(val snapshot: QueueSnapshot?, val sinceMs: Long)

    @Volatile private var owed: Owed? = null
    // Whether music plays here, from its start until a pause: a save made
    // meanwhile leaves the place owed, since it moves on.
    @Volatile private var playing = false
    // What the server was last sent, by account, so the same queue is not
    // sent twice.
    @Volatile private var lastSent: Pair<String, ServerQueue>? = null
    @Volatile private var lastCheck = 0L
    // The restored queue's songs and current place, until something changes.
    @Volatile private var baseline: Pair<List<String>, Int>? = null

    // "Sync play queue with the server", on unless switched off.
    val enabled: Flow<Boolean> = context.queueData.data.map { it[SYNC_ON] ?: true }

    // "Tell the server what you play" (scrobble + octoPlaybackReport), on unless switched off.
    val reportPlays: StateFlow<Boolean> = context.queueData.data
        .map { it[REPORT_PLAYS] ?: true }
        .stateIn(scope, SharingStarted.Eagerly, true)

    fun setReportPlays(on: Boolean) {
        scope.launch { context.queueData.edit { it[REPORT_PLAYS] = on } }
    }

    private val _offer = MutableStateFlow<ResumeOffer?>(null)
    val offer: StateFlow<ResumeOffer?> = _offer

    init {
        scope.launch { networkChanges.collect { retryOwed() } }
    }

    fun setEnabled(on: Boolean) {
        scope.launch {
            context.queueData.edit { it[SYNC_ON] = on }
            if (!on) {
                pending?.cancel()
                _offer.value = null
            }
        }
    }

    // The queue the phone brought back from last time. Bringing it back is
    // not a change, so it is not saved over a newer queue from elsewhere.
    fun restored(snapshot: QueueSnapshot) {
        baseline = snapshot.trackIds to snapshot.index
    }

    // The queue or the current song changed: save once it has settled, on
    // the server in use now.
    fun changed(snapshot: QueueSnapshot) {
        val session = inUse()
        synchronized(this) {
            if (baseline == snapshot.trackIds to snapshot.index) return
            baseline = null
            owe(snapshot)
            pending?.cancel()
            pending = scope.launch {
                delay(saveAfterMs)
                save(session ?: return@launch, snapshot, exact = false)
            }
        }
    }

    // Playback paused: save now, with the exact position.
    fun paused(snapshot: QueueSnapshot) {
        val session = inUse()
        synchronized(this) {
            playing = false
            baseline = null
            pending?.cancel()
            pending = null
            if (skipPauseSave) {
                skipPauseSave = false
                owed = null
                return
            }
            owe(snapshot)
            pending = scope.launch { save(session ?: return@launch, snapshot, exact = true) }
        }
    }

    // Music started here: the queue's place is owed to the server from now.
    fun played() {
        synchronized(this) {
            playing = true
            if (owed == null) owed = Owed(null, wallNow())
        }
    }

    private fun owe(snapshot: QueueSnapshot) {
        owed = Owed(snapshot, owed?.sinceMs ?: wallNow())
    }

    // Leaving: the app's task swept away or the player service ending. A
    // save owed goes out now, from this object's own lifetime (the service's
    // work is cancelled next), with `snapshot` taken before; nothing owed,
    // nothing sent.
    fun leavingApp(snapshot: QueueSnapshot): Job? {
        val session = inUse() ?: return null
        synchronized(this) {
            if (owed == null) return null
            baseline = null
            pending?.cancel()
            owe(snapshot)
            return scope.launch { save(session, snapshot, exact = true) }.also { pending = it }
        }
    }

    // While Octo Connect is not online and music plays here, the queue's
    // place goes to the server now and then (FLOOR_SAVE_PHONE_MS), so
    // another device can pick it up; it trusts its own record of what it
    // sent rather than asking the server again.
    fun floorTick(snapshot: QueueSnapshot): Job? {
        if (connectOnline()) return null
        val session = inUse() ?: return null
        synchronized(this) {
            baseline = null
            owe(snapshot)
            pending?.cancel()
            return scope.launch { save(session, snapshot, exact = true, refetch = false) }.also { pending = it }
        }
    }

    // A save that could not go through is tried again (on the network's
    // return and when the app comes back): dropped after an hour, and never
    // sent over a queue the server got from elsewhere since.
    fun retryOwed() {
        val due = owed ?: return
        val snapshot = due.snapshot ?: return
        if (pending?.isActive == true) return
        scope.launch {
            val session = signedIn() ?: return@launch
            val prefs = context.queueData.data.first()
            val serverChanged = runCatching { offered(session)?.changedAt }.getOrNull()
            when (owedSaveStep(due.sinceMs, wallNow(), serverChanged, prefs[stampKey(session.id)])) {
                OwedSaveStep.Drop, OwedSaveStep.Skip -> if (owed === due) owed = null
                OwedSaveStep.Send -> save(session, snapshot, exact = true)
            }
        }
    }

    // Whether a save is owed now.
    internal val owes: Boolean get() = owed != null

    fun skipNextPauseSave() {
        skipPauseSave = true
    }

    fun saveNow(snapshot: QueueSnapshot) {
        val session = inUse() ?: return
        synchronized(this) {
            baseline = null
            owe(snapshot)
            pending?.cancel()
            pending = scope.launch { save(session, snapshot, exact = true) }
        }
    }

    // Leaving a server for another: its queue goes to it now, exactly, and
    // is done before the next server is in use.
    suspend fun leaving(snapshot: QueueSnapshot) {
        val session = inUse() ?: return
        synchronized(this) {
            pending?.cancel()
            pending = null
            baseline = null
        }
        _offer.value = null
        // A server out of reach does not hold the switch up for long.
        withTimeoutOrNull(LEAVE_SAVE_MS) { save(session, snapshot, exact = true) }
    }

    // Forgets what was noted for a server taken off the list.
    suspend fun forget(account: String) {
        context.queueData.edit { p ->
            listOf(savedKey(account), answeredKey(account), stampKey(account), sentHashKey(account)).forEach { p.remove(it) }
            p.remove(sentIndexKey(account))
        }
    }

    // Another server is in use: the queue it offers is looked for at once.
    fun arrived() {
        lastCheck = 0L
        _offer.value = null
        check()
    }

    // The app came to the front: look for a queue saved elsewhere.
    fun check() {
        scope.launch {
            val now = System.currentTimeMillis()
            if (now - lastCheck < CHECK_EVERY_MS) return@launch
            lastCheck = now
            try {
                lookForOffer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Quietly nothing: the offer is a nicety.
                Log.w("Octo", "queue check failed: ${e.javaClass.simpleName}")
            }
        }
    }

    // Looks for a queue saved elsewhere now, however recently it last
    // looked: a car's driver cannot ask again by coming back to the app.
    suspend fun checkNow() {
        lastCheck = System.currentTimeMillis()
        try {
            lookForOffer()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Octo", "queue check failed: ${e.javaClass.simpleName}")
        }
    }

    // An offer taken up: put away, so the same queue is not offered again.
    // The queue itself is read again when it plays (ListSpec.ServerQueue).
    suspend fun taken(offer: ResumeOffer) = answered(offer)

    private suspend fun offered(session: Session): RemoteQueue? = offeredQueue(session.client, session.hasExtension(INDEX_BASED_QUEUE), drains)

    // Not now: the same queue is not offered again.
    fun dismiss(offer: ResumeOffer) {
        scope.launch { answered(offer) }
    }

    private suspend fun answered(offer: ResumeOffer) {
        if (_offer.value === offer) _offer.value = null
        val session = signedIn() ?: return
        val at = offer.remote.changedAt ?: return
        context.queueData.edit { it[answeredKey(session.id)] = at }
    }

    private suspend fun lookForOffer() {
        if (!enabled.first()) {
            _offer.value = null
            return
        }
        val session = signedIn()
        if (session == null) {
            _offer.value = null
            return
        }
        val prefs = context.queueData.data.first()
        val kept = prefs[sentHashKey(session.id)]?.let { hash -> prefs[sentIndexKey(session.id)]?.let { SentMark(hash, it) } }
        val sent = lastSent?.takeIf { it.first == session.id }?.second?.let(::sentMarkOf) ?: kept
        val read = try {
            offeredQueueChecked(session.client, session.hasExtension(INDEX_BASED_QUEUE), drains, sent)
        } catch (e: SubsonicException) {
            return
        }
        val remote = read.remote
        // An older version kept these by the server's address.
        val answeredAt = prefs[answeredKey(session.id)] ?: prefs[oldAnsweredKey(session.sourceId)] ?: 0L
        val ownStamp = prefs[stampKey(session.id)] ?: prefs[oldStampKey(session.sourceId)]
        val current = remote?.current
        val offered = current != null && !read.sameAsSent && !holdOffers() && shouldOfferSavedQueue(remote, ownStamp, answeredAt, serverNow())
        _offer.value = if (offered && current != null && remote != null) {
            ResumeOffer(remote.changedBy.orEmpty().trim().ifEmpty { "another device" }, current.title, current.displayArtist ?: current.artist, remote)
        } else {
            null
        }
    }

    // A save after a change is skipped when only the position moved; a
    // save at a pause is skipped only when nothing did.
    private suspend fun save(session: Session, snapshot: QueueSnapshot, exact: Boolean, refetch: Boolean = true) = saving.withLock {
        val due = owed
        if (!enabled.first()) return@withLock
        val serverIds = serverIdsOf(session.sourceId, snapshot.trackIds)
        val queue = serverQueueOf(snapshot) { serverIds[it] }?.trimmed() ?: return@withLock settle(due, snapshot)
        val sent = lastSent?.takeIf { it.first == session.id }?.second
        if (sent == queue || (!exact && sent?.ids == queue.ids && sent.index == queue.index)) return@withLock settle(due, snapshot)
        try {
            val changed = if (session.hasExtension(INDEX_BASED_QUEUE)) {
                session.client.savePlayQueueByIndex(queue.ids, queue.index, queue.positionMs)
            } else {
                session.client.savePlayQueue(queue.ids, queue.index, queue.positionMs)
            }
            lastSent = session.id to queue
            settle(due, snapshot)
            // The server's time for this save is how this phone knows its own
            // queue later, whatever name other phones running it give: from
            // the save's answer, else asked again (a save while Connect is
            // away knows its own by what it sent instead, kept across restarts).
            val stamp = serverTime(changed) ?: if (refetch) runCatching { offered(session) }.getOrNull()?.changedAt else null
            val mark = sentMarkOf(queue)
            context.queueData.edit {
                it[savedKey(session.id)] = System.currentTimeMillis()
                if (stamp != null) it[stampKey(session.id)] = stamp
                it[sentHashKey(session.id)] = mark.idsHash
                it[sentIndexKey(session.id)] = mark.index
            }
        } catch (e: SubsonicException) {
            Log.w("Octo", "queue save failed: ${e.javaClass.simpleName}")
        }
    }

    // A save went through (or had nothing to send): what was owed when it
    // began is paid, unless more was owed since; while music still plays
    // here, its place is owed again from now.
    private fun settle(due: Owed?, snapshot: QueueSnapshot?) {
        synchronized(this) { if (owed === due) owed = if (playing) Owed(snapshot ?: due?.snapshot, wallNow()) else null }
    }

    // The signed-in session, once the saved sign-in is back, or null.
    private suspend fun signedIn(): Session? = signedInSession()

    // The server in use right now, if any.
    private fun inUse(): Session? = session()

    internal val lastSaved: ServerQueue? get() = lastSent?.second

    internal suspend fun settled() {
        pending?.join()
    }

    private fun Session.hasExtension(name: String) = extensions.any { it.startsWith("$name:") }

    private companion object {
        val SYNC_ON = booleanPreferencesKey("sync_on")
        val REPORT_PLAYS = booleanPreferencesKey("report_plays")

        // When this phone last saved its queue on a server, the last offer
        // answered there, and the server's own time for that save, for each
        // kept server by its id.
        fun savedKey(account: String) = longPreferencesKey("saved_at@$account")
        fun answeredKey(account: String) = longPreferencesKey("answered_at@$account")
        fun stampKey(account: String) = longPreferencesKey("own_stamp@$account")

        // The last queue this phone sent there, by its songs' hash and its
        // place, so its own save is known after a restart.
        fun sentHashKey(account: String) = longPreferencesKey("sent_hash@$account")
        fun sentIndexKey(account: String) = intPreferencesKey("sent_index@$account")

        // The same, as an older version kept them by the server's address.
        fun oldSavedKey(sourceId: String) = longPreferencesKey("saved_at:$sourceId")
        fun oldAnsweredKey(sourceId: String) = longPreferencesKey("answered_at:$sourceId")
        fun oldStampKey(sourceId: String) = longPreferencesKey("own_stamp:$sourceId")
    }
}
