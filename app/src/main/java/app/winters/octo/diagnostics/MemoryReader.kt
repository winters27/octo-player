package app.winters.octo.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import app.winters.octo.OctoApp
import app.winters.octo.discovery.ArtistExtrasSource
import app.winters.octo.discovery.TopSongsSource
import app.winters.octo.offline.SongWriters
import app.winters.octo.playback.CarArtGrants
import app.winters.octo.playback.OctoPlaybackService
import app.winters.octo.playback.RealLengths
import app.winters.octo.playlists.PlaylistArt
import app.winters.octo.sound.LiveTapFeed
import coil3.ImageLoader
import java.io.File

private const val MB = 1024L * 1024

// One memory reading: the five fields both phones write first, then
// Android's own in the order the memory line writes them. A value that could
// not be read is null.
class MemoryReading(
    val footprintMb: Long?,
    val availableMb: Long?,
    val app: String?,
    val playing: Boolean?,
    val tapHops: Long?,
    val extra: List<Pair<String, String?>>,
)

// A reading with nothing in it, for a report whose reading was not back in time.
val UNREAD_MEMORY = MemoryReading(null, null, null, null, null, emptyList())

// The reading's fields from footprint on, as the report's memory line
// writes them.
fun MemoryReading.fields(): List<Pair<String, String>> =
    HealthLines.memoryFields(footprintMb, availableMb, app, playing, tapHops, extra)

// Reads the process's memory and the counts the app's parts keep, each on
// its own: one that fails is null and the rest still read. Debug's memory
// summary is taken once per reading.
class MemoryReader(
    private val context: Context,
    private val memoryInfo: () -> Debug.MemoryInfo = { Debug.MemoryInfo().also(Debug::getMemoryInfo) },
    private val procStatus: () -> String = { File("/proc/self/status").readText() },
    private val openFiles: () -> Int = { File("/proc/self/fd").list()!!.size },
    private val importance: () -> Int = { ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance },
) {
    // The total PSS, the nearest Android figure to what the system holds
    // against the app.
    fun footprintMb(): Long? = orNull { memoryInfo().totalPss / 1024L }

    fun read(): MemoryReading {
        val info = orNull { memoryInfo() }
        val status = orNull { procStatus() }
        val heap = Runtime.getRuntime()
        return MemoryReading(
            footprintMb = info?.let { orNull { it.totalPss / 1024L } },
            availableMb = orNull { available() },
            app = orNull { ExitKinds.side(importance()) },
            playing = OctoPlaybackService.playingNow,
            tapHops = LiveTapFeed.lastHops.toLong(),
            extra = listOf(
                "rss" to status?.let { field(it, "VmRSS") }?.let { (it / 1024).toString() },
                "java" to info?.let { statMb(it, "summary.java-heap") },
                "native" to info?.let { statMb(it, "summary.native-heap") },
                "graphics" to info?.let { statMb(it, "summary.graphics") },
                "code" to info?.let { statMb(it, "summary.code") },
                "stack" to info?.let { statMb(it, "summary.stack") },
                "heap" to "${(heap.totalMemory() - heap.freeMemory()) / MB}/${heap.totalMemory() / MB}",
                "heapMax" to (heap.maxMemory() / MB).toString(),
                "threads" to status?.let { field(it, "Threads") }?.toString(),
                "fds" to orNull { openFiles() }?.toString(),
                "covers" to covers(OctoApp.coverLoader),
                "playlistArt" to PlaylistArt.pictureKb.get().toString(),
                "standIns" to PlaylistArt.standInKb.get().toString(),
                "artistPages" to ArtistExtrasSource.kept.get().toString(),
                "artistOutside" to ArtistExtrasSource.outsideKept.get().toString(),
                "topSongs" to TopSongsSource.kept.get().toString(),
                "lengths" to RealLengths.kept.get().toString(),
                "fenced" to SongWriters.held.get().toString(),
                "carGrants" to CarArtGrants.packagesHeld.get().toString(),
                "services" to OctoPlaybackService.live.get().toString(),
            ),
        )
    }

    private fun available(): Long {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)!!.getMemoryInfo(memory)
        return memory.availMem / MB
    }
}

// The value a block answers, or null when it fails.
private inline fun <T> orNull(block: () -> T): T? = runCatching(block).getOrNull()

// A number field of /proc/self/status (`VmRSS:	  204800 kB`, `Threads:	42`).
private fun field(status: String, name: String): Long? =
    status.lineSequence().firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull()

// A Debug summary stat, given in KB, as MB.
private fun statMb(info: Debug.MemoryInfo, name: String): String? =
    info.getMemoryStat(name)?.toLongOrNull()?.let { (it / 1024).toString() }

// The cover memory cache's size and count, null while Coil has not built
// the loader.
private fun covers(loader: ImageLoader?): String? =
    loader?.memoryCache?.let { cache -> "${cache.size / MB}/${cache.keys.size}" }
