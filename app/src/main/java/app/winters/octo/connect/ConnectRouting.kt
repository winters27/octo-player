// Songs, albums and playlists tapped while another device is controlled: read as the queue would
// read them, turned into the server's song ids, and sent to that device to play or queue. Songs
// that are only on this phone stay here and are counted; a station goes by its server id.
package app.winters.octo.connect

import app.winters.octo.catalog.SourceDao
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.playback.ListSpec
import app.winters.octo.playback.ListStart
import app.winters.octo.playback.QueueStarts
import app.winters.octo.playback.StartRead
import app.winters.octo.playback.isRadio
import app.winters.octo.playback.radioDetailsOf
import app.winters.octo.playback.radioOf
import app.winters.octo.server.serverIdsOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConnectRouting @Inject constructor(
    private val connect: AndroidConnect,
    private val starts: QueueStarts,
    private val sources: SourceDao,
    private val sessions: SessionRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Whether taps go to the controlled device now. */
    val routes: Boolean get() = connect.routesControls

    fun playList(spec: ListSpec, start: ListStart?, shuffle: Boolean) {
        scope.launch {
            val (ids, at) = idsOf(spec, start, shuffle) ?: return@launch
            val tapped = ids.getOrNull(at)
            if (tapped != null && isRadio(tapped)) {
                val stream = radioOf(tapped)?.first.orEmpty()
                connect.playStationThere(connect.stationIdOf(stream), radioDetailsOf(tapped).uuid.takeIf { it.isNotBlank() })
                return@launch
            }
            val (server, skipped) = serverIds(ids)
            val kept = server.withIndex().filter { it.value != null }
            val from = kept.indexOfFirst { it.index >= at }.coerceAtLeast(0)
            connect.playThere(kept.map { it.value!! }, from, shuffle, skipped)
        }
    }

    fun addList(spec: ListSpec, next: Boolean) {
        scope.launch {
            val (ids, _) = idsOf(spec, null, false) ?: return@launch
            connect.queueThere(serverIds(ids).first.filterNotNull(), next)
        }
    }

    private suspend fun idsOf(spec: ListSpec, start: ListStart?, shuffle: Boolean): Pair<List<String>, Int>? = withContext(Dispatchers.IO) {
        if (spec is ListSpec.Ids) return@withContext spec.ids to ((start as? ListStart.At)?.index ?: 0)
        when (val read = runCatching { starts.read(spec, start, shuffle, shownOverWindow = false, pageOwner = null) }.getOrNull()) {
            is StartRead.Whole -> read.ids to read.start
            is StartRead.Big -> listOf(read.trackId) to 0
            else -> null
        }
    }

    // Each song's server id (null for one only on this phone), and how many stay here.
    private suspend fun serverIds(ids: List<String>): Pair<List<String?>, Int> = withContext(Dispatchers.IO) {
        val session = (sessions.state.value as? SessionState.SignedIn)?.session ?: return@withContext ids.map { null } to ids.size
        val found = sources.serverIdsOf(session.sourceId, ids)
        val mapped = ids.map { id -> if (isRadio(id)) null else found[id] }
        mapped to mapped.count { it == null }
    }
}
