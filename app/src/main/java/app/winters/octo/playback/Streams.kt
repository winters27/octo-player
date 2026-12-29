package app.winters.octo.playback

import app.winters.octo.ui.family.appPicksQuality
import app.winters.octo.family.family
import app.winters.octo.family.FamilyHub
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import app.winters.octo.catalog.SourceTrackEntity
import app.winters.octo.connection.ConnectionSecurity
import app.winters.octo.data.KeptServers
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.offline.StreamCache
import app.winters.octo.output.OPUS_HEAD_BYTES
import app.winters.octo.output.holdsOpus
import app.winters.octo.server.cachesFoundSongs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.player.StreamPrefs
import app.winters.octo.subsonic.SubsonicClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import app.winters.octo.subsonic.OCTO_BEATS_PARAM
import app.winters.octo.subsonic.OCTO_PLAYBACK_REPORT
import app.winters.octo.subsonic.OctoPurpose
import app.winters.octo.subsonic.PLAY_TOKEN_PARAM
import app.winters.octo.subsonic.SONG_FIX_EXTENSION
import app.winters.octo.subsonic.STREAM_VERSIONS_EXTENSION
import app.winters.octo.subsonic.markedFor
import app.winters.octo.subsonic.playToken
import app.winters.octo.subsonic.purpose
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

// How long to wait for the saved sign-in to come back as the app starts.
private const val SESSION_WAIT_MS = 3_000L

// Why a server song cannot load: no connection, or no server signed in.
class StreamUnavailable(message: String) : IOException(message)

// What the server answered a song with: the type it named, if any, and
// whether the file's bytes are Opus.
class AnsweredFile(val type: String?, val opus: Boolean)

// Asks an address for its first bytes: what it sends, or null when it
// refuses. The bytes are read only when the type leaves room for Opus.
internal fun askFile(client: OkHttpClient, probe: Request.Builder): AnsweredFile? =
    client.newCall(probe.header("Range", "bytes=0-${OPUS_HEAD_BYTES - 1}").build()).execute().use { answer ->
        if (!answer.isSuccessful) return null
        val type = plainType(answer.header("Content-Type"))
        val mayHoldOpus = type == null || type == "audio/ogg" || type == "application/ogg"
        AnsweredFile(type, opus = mayHoldOpus && runCatching { holdsOpus(answer.body.byteStream()) }.getOrDefault(false))
    }

// Streams songs from the signed-in server. It knows the connection and the
// streaming settings, and signs each request as a deck opens it, so a new
// address is made for every load and seek and none is ever kept. Songs
// played are saved on the phone as they stream, by song, never by address.
@OptIn(UnstableApi::class)
@Singleton
class Streams internal constructor(
    private val context: Context,
    private val sessions: SessionRepository,
    private val settings: PlayerSettings,
    private val http: OkHttpClient,
    private val security: ConnectionSecurity,
    private val saved: StreamCache,
    // A family account's device left to its account plays the file as it
    // is, and the server applies the account's quality.
    private val family: FamilyHub,
    // Each entry's restart count, the second part of its play token.
    private val restarts: PlayRestarts,
    // Which outside songs' chosen version changed, asked before a play
    // reads a saved copy of one, and the drops that follow.
    private val feed: StreamVersionFeed,
    private val drops: VersionDrops,
    private val reportPlays: () -> Boolean = { true },
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        sessions: SessionRepository,
        settings: PlayerSettings,
        http: OkHttpClient,
        security: ConnectionSecurity,
        saved: StreamCache,
        family: FamilyHub,
        restarts: PlayRestarts,
        feed: StreamVersionFeed,
        drops: VersionDrops,
        queueSync: app.winters.octo.server.QueueSync,
    ) : this(context, sessions, settings, http, security, saved, family, restarts, feed, drops, { queueSync.reportPlays.value })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val serverDurations = ServerDurationCache()

    // The settings as they are now, for choices made while a song loads.
    private val current: StateFlow<StreamPrefs> =
        settings.streamPrefs.stateIn(scope, SharingStarted.Eagerly, StreamPrefs())

    suspend fun prefs(): StreamPrefs = settings.streamPrefs.first()

    // The signed-in server, once the saved sign-in is back, or null.
    suspend fun client(): SubsonicClient? {
        val state = withTimeoutOrNull(SESSION_WAIT_MS) { sessions.state.first { it !is SessionState.Loading } }
        return (state as? SessionState.SignedIn)?.session?.client
    }

    // Whether the phone has a connection a stream could use.
    fun online(): Boolean =
        capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    // Whether the phone is online over Wi-Fi or a cable, not mobile data.
    fun onWifi(): Boolean = online() && !onMobileData()

    // Mobile data is any connection that is not Wi-Fi or a cable.
    private fun onMobileData(): Boolean {
        val caps = capabilities() ?: return false
        return !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun capabilities(): NetworkCapabilities? =
        connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)

    // The stream size for the connection the phone is on.
    private fun quality(prefs: StreamPrefs): StreamQuality {
        val familyOn = (sessions.state.value as? SessionState.SignedIn)?.session?.family == true
        return streamQualityFor(appPicksQuality(familyOn, family.model.deviceMode), onMobileData(), prefs)
    }

    // The format smaller streams are asked for in: the Streaming format, or
    // MP3 from a server that cannot start the others partway.
    private fun format(prefs: StreamPrefs): DownloadFormat = streamFormatFrom(prefs.sentAs, serverStartsPartway())

    private fun serverStartsPartway(): Boolean {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return false
        return startsPartway(session.extensions, session.isOcto)
    }

    private fun requestOf(ref: StreamRef): StreamRequest = current.value.let { ref.request(quality(it), format(it)) }

    // Where the queue keeps a server copy.
    fun uriFor(copy: SourceTrackEntity): String = streamUri(refFor(copy))

    fun refFor(copy: SourceTrackEntity): StreamRef =
        StreamRef(copy.sourceId, copy.nativeId, copy.mimeType, bitrateOf(copy), size = copy.sizeBytes?.takeIf { it > 0 })

    // Where the queue keeps any server song, by its server, its id there,
    // its type and its bits a second.
    fun uriFor(sourceId: String?, serverId: String, mimeType: String?, bitrate: Int?): String =
        streamUri(StreamRef(sourceId, serverId, mimeType, bitrate))

    // What the player will receive for a server copy on this connection.
    fun mimeTypeFor(copy: SourceTrackEntity, prefs: StreamPrefs): String? = mimeTypeFor(copy.mimeType, bitrateOf(copy), prefs)

    fun mimeTypeFor(mimeType: String?, bitrate: Int?, prefs: StreamPrefs): String? =
        streamRequest(mimeType, bitrate, quality(prefs), format(prefs)).mimeType(mimeType)

    // What a deck loads songs with: phone files as they are, server songs
    // from their saved copy when there is one, otherwise signed as they open
    // and saved as they play. Radio stations open their streams as they are
    // and keep trying through a dropped connection. One for each deck.
    fun mediaSourceFactory(): MediaSource.Factory = RadioAwareSources(
        songs = DefaultMediaSourceFactory(dataSourceFactory(networkFactory()), extractors()).setLoadErrorHandlingPolicy(Retries(::online)),
        hls = DefaultMediaSourceFactory(networkFactory(), extractors()).setLoadErrorHandlingPolicy(RadioRetries()),
        streams = DefaultMediaSourceFactory(ReconnectingDataSource.Factory(networkFactory()), extractors()).setLoadErrorHandlingPolicy(RadioRetries()),
        onSong = ::noteListedLength,
    )

    private val listedLengths = ServerDurationCache()

    private fun noteListedLength(item: MediaItem) {
        val uri = item.localConfiguration?.uri ?: return
        val listed = item.mediaMetadata.durationMs ?: return
        if (isStream(uri)) listedLengths.put(uri.toString(), listed)
    }

    // What the scout reads songs with: the same chain the decks play from
    // (the pinned request, the saved copies, signing), so what it reads is
    // saved for playing too. It never names a signed address to its reader,
    // so opening the song again at another place goes through the whole
    // chain, and it reads from the server only when the server answers
    // requests for parts of the song.
    fun scoutSourceFactory(): DataSource.Factory =
        StableUriDataSource.Factory(dataSourceFactory(RangeGuardDataSource.Factory(scoutNetworkFactory()), scout = true))

    // Constant-bitrate seeking keeps ADTS AAC and headerless MP3 forward
    // seeking responsive while chooseMeasuredLengthMs + X-Octo-Duration-Ms
    // guard against CBR bitrate estimates poisoning VBR durations.
    // Smaller streams are read by time (see TimedStreams).
    fun extractors(): ExtractorsFactory =
        TimedExtractorsFactory(DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)) { listedLengths.get(it.toString()) }

    // `scout`: the scout's chain, whose reads never stand for a play's first
    // read (see freshen).
    private fun dataSourceFactory(network: DataSource.Factory, scout: Boolean = false): DataSource.Factory {
        val signing = { uri: Uri -> sign(uri, played = true, scout = scout) }
        val pinning = { uri: Uri -> pin(uri, scout) }
        val songs = streamSources(
            network = network,
            isStream = ::isStream,
            pin = pinning,
            sign = signing,
            cached = ::cachedFactory,
            keeping = ::keepsCopy,
            shapes = saved.shapes,
            onDuration = ::rememberServerDuration,
        )
        return timedSources(songs, signedSources(network, ::isStream, signing), ::isStream, pinning, ::savedWhole, ::serverStartsPartway)
    }

    private fun savedWhole(uri: Uri): Boolean =
        keepsCopy(uri) && parseStreamUri(uri.toString())?.let(::cacheKey)?.let(saved::isFullySaved) == true

    // Whether a song plays through its saved copy, which fills as it plays:
    // every server song while songs are kept, and a song found online only
    // while the server saves songs found online.
    private fun keepsCopy(uri: Uri): Boolean =
        saved.enabled.value && (!isFoundOnlineStream(uri.toString()) || cachesFoundSongs(sessions.outsideMusic.value))

    // Fills the saved copy of a song ahead of time, for the next songs in
    // the queue. Null while nothing is kept.
    // Marked as an offline copy (X-Octo-Purpose), like a download: an Octo
    // server keeps it apart from the song's play, so it is never held to a
    // video a play of the song started on.
    fun savingSource(): CacheDataSource? =
        if (saved.enabled.value) cachedFactory(ShapeGuardDataSource.Factory(signedFactory(offlineNetworkFactory()), ::isStream, saved.shapes)).createDataSource() else null

    // Reads a server song for downloading or relaying: from its saved copy
    // when there is one, otherwise from the server, without filling the
    // saved copies. A saved copy whose server now sends another file lets
    // go, so a part of one file is never read on with another's bytes.
    fun downloadSource(): DataSource =
        downloadChain(signedFactory(offlineNetworkFactory()), ::isStream, saved.shapes) {
            if (saved.enabled.value) cachedFactory(it).setCacheWriteDataSinkFactory(null) else null
        }.createDataSource()

    fun directDownloadSource(): DataSource =
        downloadChain(signedFactory(offlineNetworkFactory()), ::isStream, null) { null }.createDataSource()

    // The song with the request it loads with fixed in its address: see
    // chooseRequest. Unchanged when no server is known for it.
    fun pinned(ref: StreamRef): StreamRef {
        if (ref.pinned != null) return ref
        val source = ref.sourceId ?: currentSourceId() ?: return ref
        val request = chooseRequest(source, ref, quality(current.value), saved::isFullySaved, saved::isPartlySaved, format(current.value)) {
            savedCopyKey(source, ref, it, saved.copies)
        }
        return ref.copy(sourceId = source).pin(request)
    }

    // What another device on the Wi-Fi is sent for a server song: the
    // pinned request, or the one for streaming on Wi-Fi, since casting
    // always is. A smaller one is always MP3, which every device plays.
    fun deviceRequest(ref: StreamRef): StreamRequest = ref.pinned ?: streamRequest(ref.mimeType, ref.bitrate, current.value.wifi)

    // A signed address for another device on the network to fetch a
    // server song from itself, at the address the phone is using now (the
    // home one while at home). Null with no server signed in.
    suspend fun deviceAddress(ref: StreamRef, request: StreamRequest, played: Boolean = true): String? {
        val client = client() ?: return null
        if (fromAnotherServer(ref, currentSourceId())) return null
        val session = (sessions.state.value as? SessionState.SignedIn)?.session
        val (token, beats) = playStreamTokenAndBeats(
            played = played,
            scout = false,
            isOcto = session?.isOcto == true,
            extensions = session?.extensions.orEmpty(),
            ref = ref,
            restarts = restarts::of,
            reportPlays = reportPlays(),
        )
        return client.url("stream", streamParams(ref.serverId, request, token, beats)).toString()
    }

    // What the server sends a song as for `request`, asked with its first
    // bytes, or null when it refuses or cannot be reached. A song asked for
    // as it is can come as another file than listed. Marked like an offline
    // copy, so an Octo server does not count it as playing.
    suspend fun answeredFile(ref: StreamRef, request: StreamRequest): AnsweredFile? {
        val address = deviceAddress(ref, request, played = false) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { askFile(bytes, Request.Builder().url(address).purpose(OctoPurpose.Offline)) }.getOrNull()
        }
    }

    // The name a song is saved under, or null when no server is known for it.
    fun cacheKey(ref: StreamRef): String? {
        val source = ref.sourceId ?: currentSourceId() ?: return null
        return savedCopyKey(source, ref, requestOf(ref), saved.copies)
    }

    // The type a song's saved copy was noted as, if it has one: what a relay
    // of the saved copy really sends, whatever was asked.
    fun savedType(ref: StreamRef): String? = cacheKey(ref)?.let { saved.shapes.shape(it)?.type }

    private fun rememberServerDuration(uri: Uri, durationMs: Long) {
        val ref = parseStreamUri(uri.toString()) ?: return
        serverDurations.put("${ref.sourceId.orEmpty()}|${ref.serverId}", durationMs)
    }

    // The server-announced duration (X-Octo-Duration-Ms / X-Content-Duration)
    // captured in memory when the stream opened. Never touches SimpleCache or
    // disk on the Main thread and works even when stream caching is disabled.
    fun serverDurationMs(ref: StreamRef): Long? {
        val source = ref.sourceId ?: currentSourceId()
        return serverDurations.get("${source.orEmpty()}|${ref.serverId}")
            ?: serverDurations.get("|${ref.serverId}")
    }

    // Lets a server song's saved copy go when it is an HTML page, a sign-in
    // page's answer saved before such answers were refused, so the song is
    // fetched from the server next time. True when it went.
    fun dropStoredHtml(uri: String): Boolean {
        val ref = parseStreamUri(uri) ?: return false
        val key = cacheKey(pinned(ref)) ?: return false
        return saved.dropIfHtml(key)
    }

    // Songs come through the client that refuses a sign-in page's HTML from
    // the server's addresses in place of one (see ConnectionSecurity.byteClient).
    private val bytes: OkHttpClient by lazy { security.byteClient(http) }

    private fun networkFactory(): DataSource.Factory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(bytes))

    // The same, with every request marked as an offline copy. The server's
    // own addresses are told so (X-Octo-Purpose), and an Octo server does
    // not count it as playing; no other host hears of it.
    private fun offlineNetworkFactory(): DataSource.Factory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(offlineHttp))

    private val offlineHttp: OkHttpClient by lazy { bytes.markedFor(OctoPurpose.Offline) }

    // The scout's: every request marked as a scout read (X-Octo-Purpose), so
    // an Octo server starts no play for it, while its play token still names
    // the entry it analyzes.
    private fun scoutNetworkFactory(): DataSource.Factory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(scoutHttp))

    private val scoutHttp: OkHttpClient by lazy { bytes.markedFor(OctoPurpose.Scout) }

    private fun signedFactory(upstream: DataSource.Factory): DataSource.Factory = signedSources(upstream, ::isStream) { sign(it, played = false) }

    private fun cachedFactory(upstream: DataSource.Factory): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(saved.cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory(keys)
            // A saved copy that cannot be read is passed over for the server's.
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            // Written for the song's generation only (see FencedSink).
            .setCacheWriteDataSinkFactory(saved.fencedSinks())

    // Songs are saved by server, song, type, request and file size, never by
    // address.
    private val keys = CacheKeyFactory { spec ->
        parseStreamUri(spec.uri.toString())?.let(::cacheKey) ?: spec.key ?: spec.uri.toString()
    }

    private fun isStream(uri: Uri): Boolean = uri.scheme == STREAM_SCHEME

    fun currentSourceId(): String? = (sessions.state.value as? SessionState.SignedIn)?.session?.sourceId

    // Whether a song is another source's than the server in use: neither
    // that server's own nor one of the addresses it had before an edit.
    internal fun fromAnotherServer(ref: StreamRef, inUse: String?): Boolean = refusedSource(ref.sourceId, inUse, sessions.servers.value)

    // Runs on the loading thread, before the saved copy is looked for.
    private fun pin(uri: Uri, scout: Boolean): Uri {
        val ref = parseStreamUri(uri.toString()) ?: return uri
        freshen(ref, scout)
        return streamUri(pinned(ref)).toUri()
    }

    // A play of a song found online with a saved copy applies any already
    // queued version drop right away and refreshes the change feed in the
    // background rather than blocking stream open on a shared HTTP RPC (which
    // would stall skips across cached external songs when the network is slow).
    private fun freshen(ref: StreamRef, scout: Boolean) {
        freshenStreamRef(
            ref = ref,
            scout = scout,
            restarts = restarts::of,
            firstOpen = feed::firstOpen,
            songOf = ::songOf,
            online = ::online,
            hasSaved = saved::hasSong,
            opening = drops::opening,
            refresh = feed::refreshInBackground,
        )
    }

    // Runs on the loading thread, each time a stream opens. A play's own
    // reads (a deck's, the scout's) name their play to an Octo server with
    // its token; reads for saving ahead or downloading do not, being no play.
    private fun sign(uri: Uri, played: Boolean, scout: Boolean = false): Uri {
        if (!online()) throw StreamUnavailable("No connection")
        val session = (sessions.state.value as? SessionState.SignedIn)?.session
            ?: throw StreamUnavailable("No server signed in")
        val client = session.client
        val ref = parseStreamUri(uri.toString()) ?: throw StreamUnavailable("No song id")
        // Another source's song never goes to this server, where its id
        // would be some other song or none: a kept server's, or one removed
        // since. A song kept under this server's old address, before it was
        // edited, still plays.
        if (fromAnotherServer(ref, session.sourceId)) throw StreamUnavailable("Another server's song")
        val request = requestOf(ref)
        val (token, beats) = playStreamTokenAndBeats(
            played = played,
            scout = scout,
            isOcto = session.isOcto,
            extensions = session.extensions,
            ref = ref,
            restarts = restarts::of,
            reportPlays = reportPlays(),
        )
        return client.url("stream", streamParams(ref.serverId, request, token, beats, ref.startSeconds)).toString().toUri()
    }

    // The entry plays again from its start as a new play: its next requests
    // carry the next token.
    fun restarted(entryId: String): Int = restarts.restarted(entryId)

    // Current restart count for `entryId` without incrementing it.
    internal fun restartCount(entryId: String): Int = restarts.of(entryId)

    // One server song, as the saved copies and the version drops name it.
    fun songOf(ref: StreamRef): String? = (ref.sourceId ?: currentSourceId())?.let { songKey(it, ref.serverId) }

    // Lets every saved copy of a server song go, its writers fenced first
    // (see StreamCache.dropSong).
    fun dropSaved(ref: StreamRef) {
        songOf(ref)?.let(saved::dropSong)
    }

}

// The play token a server song's requests carry: its queue entry and how
// many times that entry was played again as a new play. None for a song
// with no entry in its address (a song added before the entry was written
// in, a download).
internal fun playTokenOf(ref: StreamRef, restarts: (String) -> Int): String? = ref.entry?.let { playToken(it, restarts(it)) }

// Computes `(octoPlay, octoBeats)` for a stream request. Advertising
// `octoPlaybackReport:1` proves the server is Octo even over a remote tunnel
// where `session.isOcto` (the LAN admin-page probe) is false.
internal fun freshenStreamRef(
    ref: StreamRef,
    scout: Boolean,
    restarts: (String) -> Int,
    firstOpen: (String) -> Boolean,
    songOf: (StreamRef) -> String?,
    online: () -> Boolean,
    hasSaved: (String) -> Boolean,
    opening: (String) -> Unit,
    refresh: () -> Unit,
): Boolean {
    val play = playTokenOf(ref, restarts) ?: return false
    if (!firstOpen(if (scout) "$play scout" else play)) return false
    val song = songOf(ref) ?: return false
    if (!online() || !hasSaved(song)) return false
    if (!scout) opening(song)
    refresh()
    return true
}

internal fun playStreamTokenAndBeats(
    played: Boolean,
    scout: Boolean,
    isOcto: Boolean,
    extensions: Set<String>,
    ref: StreamRef,
    restarts: (String) -> Int,
    reportPlays: Boolean = true,
): Pair<String?, Boolean> {
    val supportsPlaybackReport = reportPlays && "$OCTO_PLAYBACK_REPORT:1" in extensions
    val hasOctoStreamFeature = "$SONG_FIX_EXTENSION:1" in extensions || "$STREAM_VERSIONS_EXTENSION:1" in extensions
    val restartCount = ref.entry?.let(restarts) ?: 0
    val token = if (played && (isOcto || supportsPlaybackReport || hasOctoStreamFeature || restartCount > 0)) {
        playTokenOf(ref, restarts)
    } else {
        null
    }
    val beats = played && !scout && token != null && supportsPlaybackReport
    return token to beats
}

// What a stream request asks: the song, the request, and for a play its token
// (plus octoBeats=1 when the server lists octoPlaybackReport and this is an
// audible play stream, never scout/prefetch/offline/tokenless).
internal fun streamParams(
    serverId: String,
    request: StreamRequest,
    token: String?,
    beats: Boolean = false,
    startSeconds: Long? = null,
): Map<String, String> =
    mapOf("id" to serverId) +
        request.params.let { if (startSeconds == null) it else it - "estimateContentLength" } +
        listOfNotNull(
            startSeconds?.let { "timeOffset" to "$it" },
            token?.let { PLAY_TOKEN_PARAM to it },
            if (beats && token != null) OCTO_BEATS_PARAM to "1" else null,
        )

// A failed load is tried again as usual, except when that cannot help (see
// finalLoadError): then the song fails at once and is skipped, not waited
// on. Another file for the song fails at once too, and the song is opened
// again from its start (see the service's error handling).
@OptIn(UnstableApi::class)
internal class Retries(private val online: () -> Boolean) : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
        if (finalLoadError(loadErrorInfo.exception, online())) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
}

// Whether a failed load of a song is not worth trying again: no connection
// or no server, another file for the song, a sign-in page answering in place
// of the server, or a permanent missing-song HTTP status (404/410). Auth
// refusals (401/403) that are not sign-in pages still retry so token refresh
// can recover them.
internal fun finalLoadError(error: IOException, online: Boolean): Boolean =
    error is StreamUnavailable ||
        error is StreamChanged ||
        !online ||
        signInPageIn(error) ||
        permanentHttpErrorIn(error) ||
        webWaitIn(error) != null

internal fun permanentHttpErrorIn(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(16).any {
        it is HttpDataSource.InvalidResponseCodeException &&
            (it.responseCode == 404 || it.responseCode == 410)
    }

// A station's stream is opened again after it drops, a few times, waiting
// longer each time, even with no connection for a moment. A stream that
// was refused or gone, or is not audio, fails at once.
@OptIn(UnstableApi::class)
internal class RadioRetries : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
        radioRetryDelayMs(loadErrorInfo.errorCount, lastingRadioError(loadErrorInfo.exception))

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = RADIO_RETRIES
}

// Errors that opening the stream again would only repeat.
internal fun lastingRadioError(error: IOException): Boolean = when (error) {
    is ParserException, is FileNotFoundException, is HttpDataSource.CleartextNotPermittedException -> true
    is HttpDataSource.InvalidResponseCodeException -> error.responseCode in 400..499 && error.responseCode != 408 && error.responseCode != 429
    else -> false
}

// Radio stations go to their own loaders, everything else to the songs':
// an HLS station to one that reads its playlist and parts as they are, any
// other to one whose stream, should it end, is opened again
// (ReconnectingDataSource).
@OptIn(UnstableApi::class)
internal class RadioAwareSources(
    private val songs: MediaSource.Factory,
    private val hls: MediaSource.Factory,
    private val streams: MediaSource.Factory,
    private val onSong: (MediaItem) -> Unit = {},
) : MediaSource.Factory {
    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory = apply {
        listOf(songs, hls, streams).forEach { it.setDrmSessionManagerProvider(drmSessionManagerProvider) }
    }

    // Songs only: stations keep their own retries.
    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory = apply {
        songs.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
    }

    override fun getSupportedTypes(): IntArray = (songs.supportedTypes + hls.supportedTypes).distinct().toIntArray()

    override fun createMediaSource(mediaItem: MediaItem): MediaSource = when (radioLoader(mediaItem.mediaId)) {
        RadioLoader.None -> {
            onSong(mediaItem)
            songs.createMediaSource(mediaItem)
        }
        RadioLoader.Hls -> hls.createMediaSource(mediaItem)
        RadioLoader.Stream -> streams.createMediaSource(mediaItem)
    }
}

// Which loader an item takes.
internal enum class RadioLoader { None, Hls, Stream }

// A station marked HLS, or whose address ends in .m3u8, is HLS; any other
// station is one stream.
internal fun radioLoader(id: String): RadioLoader {
    val (stream, _) = radioOf(id) ?: return RadioLoader.None
    if (radioIsHls(id)) return RadioLoader.Hls
    val path = stream.substringBefore('?').substringBefore('#').lowercase()
    return if (path.endsWith(".m3u8")) RadioLoader.Hls else RadioLoader.Stream
}

// The chain a song is read through. Server songs get their request pinned
// in their address, then are read from their saved copy while songs are
// kept (filling it from the server as they go), or straight from the
// server, signed as they open. Everything else (phone files) opens from
// `network` as it is. Every answer for a server song is checked against the
// file it began as and its saved copy's (`shapes`): see
// ShapeGuardDataSource. One reader keeps one source of each kind for all
// its opens, so the check sees every answer the reader had.
@OptIn(UnstableApi::class)
internal fun streamSources(
    network: DataSource.Factory,
    isStream: (Uri) -> Boolean,
    pin: (Uri) -> Uri,
    sign: (Uri) -> Uri,
    cached: (DataSource.Factory) -> DataSource.Factory,
    keeping: (Uri) -> Boolean,
    shapes: StreamShapes? = null,
    onDuration: ((Uri, Long) -> Unit)? = null,
): DataSource.Factory {
    val signed = ShapeGuardDataSource.Factory(signedSources(network, isStream, sign), isStream, shapes, onDuration)
    val saved = cached(signed)
    val split = DataSource.Factory {
        val phone by lazy { network.createDataSource() }
        val kept by lazy { saved.createDataSource() }
        val direct by lazy { signed.createDataSource() }
        SplitDataSource { spec ->
            when {
                !isStream(spec.uri) -> phone
                keeping(spec.uri) -> kept
                else -> direct
            }
        }
    }
    return ResolvingDataSource.Factory(split) { spec -> if (isStream(spec.uri)) spec.withUri(pin(spec.uri)) else spec }
}

@OptIn(UnstableApi::class)
internal fun timedSources(
    songs: DataSource.Factory,
    partway: DataSource.Factory,
    isStream: (Uri) -> Boolean,
    pin: (Uri) -> Uri,
    savedWhole: (Uri) -> Boolean,
    startsPartway: () -> Boolean,
): DataSource.Factory = DataSource.Factory {
    TimedStreamDataSource(songs.createDataSource(), partway.createDataSource(), isStream, pin, savedWhole, startsPartway)
}

@OptIn(UnstableApi::class)
internal fun signedSources(upstream: DataSource.Factory, isStream: (Uri) -> Boolean, sign: (Uri) -> Uri): DataSource.Factory =
    ResolvingDataSource.Factory(upstream) { spec -> if (isStream(spec.uri)) spec.withUri(sign(spec.uri)) else spec }

// Opens server songs and everything else from different sources, picked
// as each one opens. A source picked again is told of the listeners once.
@OptIn(UnstableApi::class)
private class SplitDataSource(private val pick: (DataSpec) -> DataSource) : DataSource {
    private val listeners = ArrayList<TransferListener>()
    private val told = HashMap<DataSource, Int>()
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = pick(dataSpec)
        val already = told[source] ?: 0
        listeners.drop(already).forEach(source::addTransferListener)
        told[source] = listeners.size
        current = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(current).read(buffer, offset, length)

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}

// Whether a song from `source` is refused by the server in use (`inUse`,
// kept as `kept.inUse`): it streams only when it names no source, that
// server's own, or an address that server had before an edit. Any other
// source's id, a kept server's or a removed one's, would name some other
// song on this server, or none.
internal fun refusedSource(source: String?, inUse: String?, kept: KeptServers): Boolean =
    source != null && source != inUse && source !in kept.inUse?.formerSourceIds.orEmpty()

// The quality a stream asks for: this app's, for the connection the phone
// is on, when it picks; otherwise the file as it is, and the server applies
// the account's choice.
fun streamQualityFor(appPicks: Boolean, onMobile: Boolean, prefs: StreamPrefs): StreamQuality = when {
    !appPicks -> StreamQuality.Original
    onMobile -> prefs.mobile
    else -> prefs.wifi
}

// What a download or relay reads through: the server, checked answer by
// answer against what its saved copy was made from, under the saved copies
// when `cached` gives them (null while nothing is kept).
@OptIn(UnstableApi::class)
internal fun downloadChain(
    signed: DataSource.Factory,
    isStream: (Uri) -> Boolean,
    shapes: StreamShapes?,
    cached: (DataSource.Factory) -> DataSource.Factory?,
): DataSource.Factory {
    val guarded = ShapeGuardDataSource.Factory(signed, isStream, shapes)
    return cached(guarded) ?: guarded
}
