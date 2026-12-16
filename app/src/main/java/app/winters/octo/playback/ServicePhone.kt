// The playback service's player as Octo Connect sees it: what plays, told in server song ids so
// the other devices can play it too (a library song by its copy on this server, a find by its own
// id, a phone file as local only), and each thing another device asks carried out on the queue
// window. Lives as long as the service; everything here runs on the main thread.
package app.winters.octo.playback

import android.os.SystemClock
import androidx.media3.common.Player
import app.winters.octo.catalog.ArtworkRef
import app.winters.octo.catalog.CatalogDao
import app.winters.octo.catalog.FIND_PREFIX
import app.winters.octo.catalog.SourceDao
import app.winters.octo.catalog.isFind
import app.winters.octo.connect.LocalQueueItem
import app.winters.octo.connect.PhoneNow
import app.winters.octo.connect.PhonePlayer
import app.winters.octo.connect.ServerPlay
import app.winters.octo.connect.SoundRead
import app.winters.octo.discovery.Resolved
import app.winters.octo.discovery.id
import app.winters.octo.discovery.resolveEachRead
import app.winters.octo.catalog.OnlineDao
import app.winters.octo.server.QueueSync
import app.winters.octo.server.serverIdsOf
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectRepeat
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.RadioStation
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** What the service lends Connect: its player, queue window and the server in use. */
internal class ServiceParts(
    val player: Player,
    val window: QueueWindow,
    val scope: CoroutineScope,
    val queueSync: QueueSync,
    val sources: SourceDao,
    val catalog: CatalogDao,
    val online: OnlineDao,
    val finds: FindMap,
    val sourceId: () -> String?,
    val client: () -> SubsonicClient?,
    val problem: () -> String?,
    val resolve: suspend (sourceId: String, songs: List<Song>) -> List<Resolved> = { source, songs -> resolveEachRead(sources, catalog, online, finds, source, songs) },
)

internal class ServicePhone(private val parts: ServiceParts) : PhonePlayer, Player.Listener {
    private val player get() = parts.player
    private val window get() = parts.window

    private val _now = MutableStateFlow(PhoneNow())
    override val now: StateFlow<PhoneNow> = _now.asStateFlow()

    private val serverIds = HashMap<String, String>()
    private var idsFor: String? = null
    private var looking = false

    fun start() {
        player.addListener(this)
        refresh()
    }

    fun stop() {
        player.removeListener(this)
    }

    override fun onEvents(player: Player, events: Player.Events) = refresh()

    /** Reads the player again; on the main thread. */
    fun refresh() {
        val source = parts.sourceId()
        if (source != idsFor) {
            idsFor = source
            serverIds.clear()
        }
        val items = List(player.mediaItemCount, player::getMediaItemAt)
        val current = player.currentMediaItemIndex
        val ids = items.map { it.mediaId }
        val entries = items.map { it.entryId }
        val shuffle = player.shuffleModeEnabled
        val timeline = player.currentTimeline
        val ahead = if (current in items.indices) upNextOrder(ids, current, entries) { timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, shuffle) } else emptyList()
        val behind = if (current in items.indices) playedOrder(ids, current, entries) { timeline.getPreviousWindowIndex(it, Player.REPEAT_MODE_OFF, shuffle) } else emptyList()
        val order = behind + ahead
        slots = order.map { it.index }
        val missing = ids.filter { !isRadio(it) && !isFind(it) && it !in serverIds }.distinct()
        if (missing.isNotEmpty()) lookUp(missing)
        val item = player.currentMediaItem
        val radio = item?.mediaId?.let(::isRadio) == true
        val queue = order.map { slot -> queueItem(items[slot.index]) }
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.mediaItemCount > 0
        _now.value = PhoneNow(
            loaded = item != null,
            playing = playing,
            buffering = playing && player.playbackState == Player.STATE_BUFFERING,
            positionMs = if (radio) 0 else player.currentPosition.coerceAtLeast(0),
            readAtMs = SystemClock.elapsedRealtime(),
            speed = player.playbackParameters.speed,
            shuffle = shuffle,
            repeat = wireRepeat(player.repeatMode),
            current = item?.let { nowPlaying(it, radio) },
            queue = if (radio) emptyList() else queue,
            index = if (radio || item == null) -1 else behind.size,
            radio = radio,
            problem = parts.problem(),
        )
    }

    private var slots: List<Int> = emptyList()

    private fun lookUp(missing: List<String>) {
        val source = parts.sourceId() ?: return
        if (looking) return
        looking = true
        parts.scope.launch {
            val found = runCatching { withContext(Dispatchers.IO) { parts.sources.serverIdsOf(source, missing) } }.getOrNull().orEmpty()
            looking = false
            if (idsFor != source) return@launch
            missing.forEach { id -> serverIds[id] = found[id] ?: NOT_ON_SERVER }
            refresh()
        }
    }

    private fun serverIdOf(id: String): String? = when {
        isFind(id) -> id.removePrefix(FIND_PREFIX)
        else -> serverIds[id]?.takeIf { it != NOT_ON_SERVER }
    }

    private fun kindOf(id: String): String = when {
        isRadio(id) -> ConnectTrackKind.RADIO
        isFind(id) -> ConnectTrackKind.OUTSIDE
        serverIdOf(id) != null -> ConnectTrackKind.LIBRARY
        else -> ConnectTrackKind.LOCAL
    }

    private fun coverOf(item: androidx.media3.common.MediaItem): String? =
        (ArtworkRef.decode(item.mediaMetadata.artworkRef()) as? ArtworkRef.Server)?.coverId

    private fun queueItem(item: androidx.media3.common.MediaItem): LocalQueueItem {
        val meta = item.mediaMetadata
        val kind = kindOf(item.mediaId)
        return LocalQueueItem(
            id = serverIdOf(item.mediaId) ?: item.mediaId,
            title = meta.title?.toString().orEmpty(),
            artist = meta.artist?.toString().orEmpty(),
            album = meta.albumTitle?.toString().orEmpty(),
            coverArtId = coverOf(item),
            durationMs = meta.durationMs ?: 0,
            kind = kind,
        )
    }

    private fun nowPlaying(item: androidx.media3.common.MediaItem, radio: Boolean): ConnectNowPlaying {
        val meta = item.mediaMetadata
        if (radio) {
            val (stream, name) = radioOf(item.mediaId) ?: ("" to "")
            return ConnectNowPlaying(
                title = meta.title?.toString()?.ifBlank { null } ?: name,
                kind = ConnectTrackKind.RADIO,
                stationId = stream,
                stationUuid = radioDetailsOf(item.mediaId).uuid.takeIf { it.isNotBlank() },
                stationName = name.ifBlank { meta.title?.toString().orEmpty() },
            )
        }
        val kind = kindOf(item.mediaId)
        val duration = player.duration.takeIf { it > 0 } ?: meta.durationMs ?: 0
        return ConnectNowPlaying(
            trackId = serverIdOf(item.mediaId) ?: item.mediaId,
            title = meta.title?.toString().orEmpty(),
            artist = meta.artist?.toString().orEmpty(),
            album = meta.albumTitle?.toString().orEmpty(),
            coverArtId = coverOf(item),
            durationMs = duration,
            kind = kind,
            playableRemotely = kind != ConnectTrackKind.LOCAL,
        )
    }

    override fun play() {
        if (player.mediaItemCount == 0) return
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    override fun pause() = player.pause()

    override fun pauseQuietly() {
        if (player.playWhenReady) parts.queueSync.skipNextPauseSave()
        player.pause()
    }

    override fun sounding(): SoundRead = SoundRead(
        playing = player.isPlaying,
        buffering = player.playbackState == Player.STATE_BUFFERING,
        positionMs = player.currentPosition.coerceAtLeast(0),
        durationMs = player.duration.coerceAtLeast(0),
    )

    override fun abandonStart() {
        pauseQuietly()
        player.stop()
    }

    override fun next() = player.seekToNext()

    override fun previous() = player.seekToPrevious()

    override fun seekTo(positionMs: Long) = player.seekTo(positionMs)

    override fun setShuffle(on: Boolean) {
        player.shuffleModeEnabled = on
    }

    override fun setRepeat(mode: String) {
        player.repeatMode = when (mode) {
            ConnectRepeat.ALL -> Player.REPEAT_MODE_ALL
            ConnectRepeat.ONE -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun windowIndexAt(index: Int, trackId: String?): Int? {
        val at = slots.getOrNull(index) ?: return null
        val item = player.getMediaItemAt(at)
        if (trackId != null && (serverIdOf(item.mediaId) ?: item.mediaId) != trackId) return null
        return at
    }

    override fun jumpTo(index: Int, trackId: String?): Boolean {
        val at = windowIndexAt(index, trackId) ?: return false
        player.seekToDefaultPosition(at)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
        return true
    }

    override fun moveUpcoming(fromIndex: Int, toIndex: Int): Boolean {
        val currentRank = _now.value.index
        if (fromIndex <= currentRank || toIndex <= currentRank) return false
        val from = slots.getOrNull(fromIndex)?.let { player.getMediaItemAt(it).entryId?.let(::entryOfKey) } ?: return false
        val beforeRank = if (toIndex > fromIndex) toIndex + 1 else toIndex
        val before = slots.getOrNull(beforeRank)?.let { player.getMediaItemAt(it).entryId?.let(::entryOfKey) }
        window.moveEntry(from, before)
        return true
    }

    override fun remove(index: Int, trackId: String?): Boolean {
        val at = windowIndexAt(index, trackId) ?: return false
        val entry = player.getMediaItemAt(at).entryId?.let(::entryOfKey) ?: return false
        window.removeEntries(listOf(entry))
        return true
    }

    override fun clearUpcoming() {
        val rank = _now.value.index
        val entries = slots.drop(rank + 1).mapNotNull { player.getMediaItemAt(it).entryId?.let(::entryOfKey) }
        if (entries.isNotEmpty()) window.removeEntries(entries)
    }

    override suspend fun playServerSongs(request: ServerPlay): Boolean {
        val local = localIds(request.ids, request.rows, request.current, request.start, request.stillWanted) ?: return false
        val kept = local.withIndex().filter { it.value != null }
        if (kept.isEmpty() || !request.stillWanted()) return false
        val start = kept.indexOfFirst { it.index >= request.start }.takeIf { it >= 0 } ?: 0
        val ids = kept.map { it.value!! }
        val asked = PlayRequest(ListSpec.Ids(ids), ListStart.At(start, request.positionMs), shuffle = false, playWhenReady = request.play, stillWanted = request.stillWanted)
        val answer = window.play(asked, explicit = false)
        if (!answer.started) return false
        request.shuffle?.let { player.shuffleModeEnabled = it }
        request.repeat?.let(::setRepeat)
        if (request.play) play() else player.pause()
        fillLater(request.ids, request.rows, request.stillWanted)
        return true
    }

    override suspend fun addServerSongs(ids: List<String>, next: Boolean): Boolean {
        val local = localIds(ids, emptyMap(), null, 0).orEmpty().filterNotNull()
        if (local.isEmpty()) return false
        window.addList(ListSpec.Ids(local), next, null)
        fillLater(ids, emptyMap())
        return true
    }

    override suspend fun playStation(stationId: String?, stationUuid: String?): Boolean {
        val client = parts.client() ?: return false
        val stations = if (stationId != null) runCatching { withContext(Dispatchers.IO) { client.radioStations() } }.getOrNull().orEmpty() else emptyList()
        val found = stations.firstOrNull { it.id == stationId && it.streamUrl.isNotBlank() } ?: return false
        val answer = window.play(PlayRequest(ListSpec.Ids(listOf(found.radioId())), ListStart.At(0, 0)), explicit = false)
        if (!answer.started) return false
        play()
        return true
    }

    override fun saveQueueNow() {
        parts.scope.launch { parts.queueSync.saveNow(window.serverView()) }
    }

    private suspend fun localIds(
        ids: List<String>,
        rows: Map<Int, app.winters.octo.subsonic.ConnectQueueRow>,
        current: ConnectNowPlaying?,
        start: Int,
        stillWanted: () -> Boolean = { true },
    ): List<String?>? =
        withContext(Dispatchers.IO) {
            val source = parts.sourceId() ?: return@withContext ids.map { null }
            val links = ids.distinct().chunked(LINK_CHUNK).flatMap { parts.sources.libraryLinks(source, it) }.associate { it.serverId to it.trackId }
            if (!stillWanted()) return@withContext null
            val unlinked = ids.withIndex().filter { links[it.value] == null }
            val songs = unlinked.map { (i, id) -> songOf(id, rows[i], current?.takeIf { i == start && it.trackId == id }) }
            val resolved = if (songs.isEmpty()) emptyList() else runCatching { parts.resolve(source, songs) }.getOrNull().orEmpty()
            if (!stillWanted()) return@withContext null
            val byIndex = unlinked.map { it.index }.zip(resolved.map(Resolved::id)).toMap()
            ids.mapIndexed { i, id -> links[id] ?: byIndex[i] }
        }

    private fun songOf(id: String, row: app.winters.octo.subsonic.ConnectQueueRow?, current: ConnectNowPlaying?): Song = when {
        row != null && row.title.isNotEmpty() -> Song(id, row.title, album = row.album.ifEmpty { null }, artist = row.artist.ifEmpty { null }, coverArt = row.coverArtId, duration = seconds(row.durationMs))
        current != null -> Song(id, current.title, album = current.album.ifEmpty { null }, artist = current.artist.ifEmpty { null }, coverArt = current.coverArtId, duration = seconds(current.durationMs))
        else -> Song(id)
    }

    private fun fillLater(ids: List<String>, rows: Map<Int, app.winters.octo.subsonic.ConnectQueueRow>, stillWanted: () -> Boolean = { true }) {
        val source = parts.sourceId() ?: return
        val client = parts.client() ?: return
        parts.scope.launch(Dispatchers.IO) {
            val links = ids.distinct().chunked(LINK_CHUNK).flatMap { parts.sources.libraryLinks(source, it) }.mapTo(HashSet()) { it.serverId }
            val waiting = ids.withIndex().filter { (i, id) -> id !in links && rows[i]?.title.isNullOrEmpty() }.map { it.value }.distinct()
            if (waiting.isEmpty() || !stillWanted()) return@launch
            val gate = Semaphore(RESOLVE_AT_ONCE)
            val songs = waiting.map { id -> async { gate.withPermit { runCatching { client.song(id) }.getOrNull() } } }.awaitAll().filterNotNull()
            if (songs.isNotEmpty() && stillWanted()) runCatching { parts.resolve(source, songs) }
        }
    }

    private fun seconds(ms: Long): Int = ((ms + 500) / 1_000).toInt()

    companion object {
        private const val NOT_ON_SERVER = "\u0000"
        private const val LINK_CHUNK = 900
        private const val RESOLVE_AT_ONCE = 4

        fun wireRepeat(mode: Int): String = when (mode) {
            Player.REPEAT_MODE_ALL -> ConnectRepeat.ALL
            Player.REPEAT_MODE_ONE -> ConnectRepeat.ONE
            else -> ConnectRepeat.OFF
        }
    }
}

private fun RadioStation.radioId(): String =
    radioId(streamUrl, name.ifBlank { streamUrl }, details = RadioDetails(coverArt = coverArt.orEmpty(), homepage = homePageUrl.orEmpty()))
