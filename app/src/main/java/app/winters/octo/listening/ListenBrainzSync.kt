package app.winters.octo.listening

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import app.winters.octo.BuildConfig
import app.winters.octo.catalog.CatalogDao
import app.winters.octo.catalog.OnlineDao
import app.winters.octo.catalog.RENAME_SONG
import app.winters.octo.catalog.SourceDao
import app.winters.octo.catalog.UserDao
import app.winters.octo.catalog.isFind
import app.winters.octo.catalog.songDetails
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.diagnostics.crash.isOctoServer
import app.winters.octo.playback.FindMap
import app.winters.octo.playback.RealLengths
import app.winters.octo.playback.isOpenedFile
import app.winters.octo.playback.isRadio
import app.winters.octo.playback.openedFileOf
import app.winters.octo.subsonic.ListenOverlap
import app.winters.octo.subsonic.ServerListens
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.listens
import app.winters.octo.subsonic.overlap
import app.winters.octo.subsonic.scrobbleLinks
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

// Sends what is played on this phone to the listener's ListenBrainz
// profile, or to a listen server of their own, with or without a music
// server. Each counted play waits in a queue on the phone until it is
// there; sending never holds up playback or shows a message, and what fails
// is tried again later. The settings say why plays wait for a server of the
// listener's own.
@Singleton
class ListenBrainzSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val store: ListenBrainzStore,
    catalog: CatalogDao,
    sources: SourceDao,
    online: OnlineDao,
    // The renames a save part way has in force.
    user: UserDao,
    // Real lengths learned by playing, for songs whose listing was wrong.
    lengths: RealLengths,
    // Finds a start plays before their rows are written.
    finds: FindMap,
    // What the music server in use sends on by itself.
    private val sessions: SessionRepository,
) {
    private val songs = ListenedSongs(catalog, sources, online, user, lengths, finds)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val agent = "Octo/${BuildConfig.VERSION_NAME} (Android)"
    private val listenBrainz = ListenBrainzApi(listenBrainzClient(http, agent))
    private var own: Pair<String, ListenBrainzApi>? = null
    private val sending = Mutex()
    private val version = BuildConfig.VERSION_NAME
    private var started = false

    // Failures in a row, and when the next try is due after them.
    @Volatile private var failures = 0
    @Volatile private var nextTryAt = 0L
    private var retry: Job? = null

    val prefs: Flow<ListenBrainzPrefs> = store.prefs
    val queued: StateFlow<Int> = store.queued

    private val _waiting = MutableStateFlow<String?>(null)

    // Why plays wait for a server of the listener's own.
    val waiting: StateFlow<String?> = _waiting

    // At app start: sends what waited from last time, and again whenever a
    // connection comes back.
    fun start() {
        if (started) return
        started = true
        scope.launch {
            store.loadQueue()
            send(now = true)
        }
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scope.launch { send(now = true) }
                }
            },
        )
    }

    // A play counted. It waits in the queue until ListenBrainz has it.
    fun played(trackId: String, startedAt: Long) {
        scope.launch {
            val prefs = store.current()
            if (!prefs.keepsPlays) return@launch
            val song = songs.of(trackId) ?: return@launch
            if (!shouldSend(prefs.sendPlays, song.reachesServer)) return@launch
            val listen = song.listenAt(startedAt) ?: return@launch
            store.addListen(listen)
            send(now = false)
        }
    }

    // A song started. ListenBrainz shows it as playing now; a failure here
    // does not matter, as the next song replaces it. The player's id may
    // be one a save renamed since; the song is read by the id it is now.
    fun nowPlaying(trackId: String) {
        scope.launch {
            val prefs = store.current()
            if (!prefs.sends || !prefs.nowPlaying) return@launch
            val song = songs.of(trackId) ?: return@launch
            if (!shouldSend(prefs.sendPlays, song.reachesServer)) return@launch
            val listen = song.listenAt(System.currentTimeMillis()) ?: return@launch
            val to = store.destination() ?: return@launch
            val token = to.token ?: return@launch
            val api = apiFor(to.server) ?: return@launch
            if (api.playingNow(token, listen, version) == SubmitResult.Unauthorized) store.setNeedsAttention(to)
        }
    }

    // Finds where a typed address takes plays, before any key goes there.
    suspend fun find(address: ListenAddress.Own): ListenServerFound = address.find(listenLookClient(http, agent))

    // Checks a pasted token with the server it is for (`base`, or blank for
    // ListenBrainz) and, when it is accepted, keeps both and sends what is
    // waiting. Where the music server already sends its plays to the same
    // account, a first connection starts with only this phone's songs.
    suspend fun connect(token: String, base: String = ""): TokenCheck = coroutineScope {
        val clean = token.trim()
        val api = apiFor(base) ?: return@coroutineScope TokenCheck.Unreachable
        val first = !store.current().connected
        val listens = async { if (first) serverListens() else null }
        val check = api.validate(clean)
        if (check is TokenCheck.Valid) {
            val same = listens.await().overlap(listenServerName(base), check.user) == ListenOverlap.Same
            store.connect(clean, check.user, base, SendPlays.PhoneOnly.takeIf { same })
            failures = 0
            nextTryAt = 0
            _waiting.value = null
            scope.launch { send(now = true) }
        } else {
            listens.cancel()
        }
        check
    }

    // What the Octo server in use sends on by itself, or null when it sends
    // nothing, cannot say, or takes too long to.
    suspend fun serverListens(): ServerListens? {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return null
        if (!isOctoServer(session.isOcto, session.serverType, session.extensions)) return null
        return withTimeoutOrNull(SERVER_LISTENS_MS) {
            try {
                session.client.scrobbleLinks().listens()
            } catch (e: SubsonicException) {
                null
            }
        }
    }

    @Synchronized
    private fun apiFor(base: String): ListenBrainzApi? {
        if (base.isEmpty()) return listenBrainz
        own?.takeIf { it.first == base }?.let { return it.second }
        val url = base.toHttpUrlOrNull() ?: return null
        return ListenBrainzApi(ownServerClient(http, agent, url), url, ownServer = true).also { own = base to it }
    }

    fun disconnect() {
        scope.launch {
            sending.withLock { store.disconnect() }
            _waiting.value = null
        }
    }

    fun setEnabled(on: Boolean) {
        scope.launch {
            store.setEnabled(on)
            if (on) send(now = true)
        }
    }

    fun setSendPlays(mode: SendPlays) {
        scope.launch { store.setSendPlays(mode) }
    }

    fun setNowPlaying(on: Boolean) {
        scope.launch { store.setNowPlaying(on) }
    }

    // Sends the waiting plays, oldest first, in batches. `now` tries even
    // while waiting after failures; a new play waits its turn.
    private suspend fun send(now: Boolean) = sending.withLock {
        if (!now && System.currentTimeMillis() < nextTryAt) return@withLock
        if (!store.current().sends) return@withLock
        val to = store.destination() ?: return@withLock
        val api = apiFor(to.server)
        if (to.token == null || api == null) {
            // The saved token can no longer be opened, so it needs pasting again.
            store.setNeedsAttention(to)
            return@withLock
        }
        val ownServer = to.server.isNotEmpty()
        val most = if (ownServer) MAX_LISTENS_TO_OWN_SERVER else MAX_LISTENS_PER_REQUEST
        while (true) {
            val batch = nextBatch(store.queue(), most)
            if (batch.isEmpty()) break
            val result = deliver(api, to.token, batch)
            if (ownServer) _waiting.value = whyWaiting(result, listenServerName(to.server))
            when (result) {
                SubmitResult.Sent -> {
                    failures = 0
                    nextTryAt = 0
                }
                SubmitResult.Unauthorized -> {
                    store.setNeedsAttention(to)
                    return@withLock
                }
                is SubmitResult.RateLimited -> {
                    retryIn(result.retryInMs)
                    return@withLock
                }
                SubmitResult.Failed, SubmitResult.NotListening, SubmitResult.Rejected -> {
                    failures++
                    retryIn(retryDelayMs(failures))
                    return@withLock
                }
            }
        }
    }

    private fun whyWaiting(result: SubmitResult, name: String): String? = when (result) {
        SubmitResult.Failed -> ListenWords.notAnswering(name)
        SubmitResult.NotListening -> ListenWords.answersOtherwise(name)
        else -> null
    }

    // Sends one batch. When ListenBrainz refuses a batch, its halves go on
    // their own, so one bad play does not hold back the rest; a single play
    // refused is let go.
    private suspend fun deliver(api: ListenBrainzApi, token: String, batch: List<Listen>): SubmitResult {
        val result = api.submit(token, batch, version)
        return when {
            result == SubmitResult.Sent || (result == SubmitResult.Rejected && batch.size == 1) -> {
                store.removeListens(batch)
                SubmitResult.Sent
            }
            result == SubmitResult.Rejected -> {
                val half = batch.size / 2
                val first = deliver(api, token, batch.subList(0, half))
                if (first != SubmitResult.Sent) first else deliver(api, token, batch.subList(half, batch.size))
            }
            else -> result
        }
    }

    private fun retryIn(delayMs: Long) {
        nextTryAt = System.currentTimeMillis() + delayMs
        retry?.cancel()
        retry = scope.launch {
            delay(delayMs)
            send(now = true)
        }
    }

    private companion object {
        const val SERVER_LISTENS_MS = 8_000L
    }
}

// What the app knows about a song that played. Radio streams are left out;
// an opened file goes only when it has a title and artist. A library song
// is read by the id it is now: the player's id may be one a save renamed,
// which names no song once the save has moved its rows.
internal class ListenedSongs(
    private val catalog: CatalogDao,
    private val sources: SourceDao,
    private val online: OnlineDao,
    private val user: UserDao,
    private val lengths: RealLengths,
    private val finds: FindMap,
) {
    suspend fun of(trackId: String): PlayedSong? = listed(trackId)?.let { it.copy(durationMs = lengths.lengthMs(trackId, it.durationMs)) }

    private suspend fun listed(trackId: String): PlayedSong? = when {
        isRadio(trackId) -> null
        isOpenedFile(trackId) -> openedFileOf(trackId)?.let { PlayedSong(it.title, it.artist, "", 0, null, reachesServer = false) }
        isFind(trackId) -> (online.song(trackId) ?: finds[trackId])?.let { PlayedSong(it.title, it.artist, it.album, it.durationMs, null, reachesServer = true) }
        else -> library(user.currentId(RENAME_SONG, trackId))
    }

    private suspend fun library(id: String): PlayedSong? = catalog.track(id)?.let { track ->
        val copies = sources.copies(id)
        val details = songDetails(copies)
        PlayedSong(
            track.title, track.artist, track.album, track.durationMs, track.trackNo,
            playReachesServer(id, copies.map { it.sourceId }),
            recordingMbid = details.mbRecordingId,
            releaseMbid = details.mbAlbumId,
            releaseGroupMbid = details.mbReleaseGroupId,
            artistMbids = details.mbArtistIds,
        )
    }
}
