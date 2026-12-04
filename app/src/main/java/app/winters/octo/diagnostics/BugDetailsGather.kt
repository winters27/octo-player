package app.winters.octo.diagnostics

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.winters.octo.BuildConfig
import app.winters.octo.catalog.CatalogDatabase
import app.winters.octo.catalog.rawQuery
import app.winters.octo.connection.decodeConnection
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.data.StoredServer
import app.winters.octo.family.FamilyHub
import app.winters.octo.offline.OfflinePrefs
import app.winters.octo.offline.OfflineSettings
import app.winters.octo.offline.StreamCache
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.player.StreamPrefs
import app.winters.octo.playback.BetweenSongs
import app.winters.octo.sound.ReplayGainMode
import app.winters.octo.sound.SoundEngine
import app.winters.octo.sound.SoundSettings
import app.winters.octo.system.ShareToImportActivity
import app.winters.octo.theme.ThemeSettings
import app.winters.octo.theme.ThemeStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Each part of the details gets this long, and the whole gathering the same.
const val DETAILS_PART_MS = 2_000L
const val DETAILS_DEADLINE_MS = 2_000L

// Finished downloads of every server, counted on the done index.
private const val DONE_DOWNLOADS_SQL = "SELECT COUNT(*) FROM download WHERE state = 'Done'"

// The report's settings line, as the shared text writes it.
private const val SETTINGS_LEAD = "Settings: "

// The values the settings line reads, as they are stored.
class SettingsSnapshot(
    val player: PlayerPrefs,
    val stream: StreamPrefs,
    val offline: OfflinePrefs,
    val theme: ThemeSettings,
    val sound: SoundSettings,
    val signedIn: Boolean,
    val inFamily: Boolean,
)

// The report's first three lines' facts.
class DetailsHeader(val version: String?, val build: String?, val system: String?, val upMinutes: Long?) {
    companion object {
        fun thisPhone(): DetailsHeader = DetailsHeader(
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE.toString(),
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}",
            sinceProcessStart() / 60_000L,
        )
    }
}

// What one gathering found: the whole text, the settings as the sheet lists
// them, whether a part was not back in time, and the file, or null when it
// could not be written.
class GatheredDetails(val text: String, val settings: List<Pair<String, String>>, val notReady: Boolean, val file: File?)

// Where the parts of the details come from. Each is read on its own; one
// that is slow or fails leaves only its own part out.
interface DetailsParts {
    suspend fun memoryNow(): MemoryReading

    suspend fun settings(): SettingsSnapshot

    suspend fun librarySongs(): Int

    suspend fun downloads(): Int

    suspend fun savedSongs(): Int

    suspend fun logLines(): List<String>

    suspend fun launches(): List<LaunchFacts>

    suspend fun exits(): List<ExitCount>

    suspend fun crash(): String?
}

// Gathers the details off the main thread: the parts at once, each within
// `partMs`, all within `deadlineMs`. A part not back by then is left out
// and the result says so. Files shared over an hour ago go first, and the
// text is written as the one shared file.
class BugDetailsGather(
    private val parts: DetailsParts,
    private val header: DetailsHeader,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val partMs: Long = DETAILS_PART_MS,
    private val deadlineMs: Long = DETAILS_DEADLINE_MS,
) {
    private class Got<T>(val value: T)

    suspend fun gather(needles: ScrubNeedles, folder: File, nowMs: Long): GatheredDetails {
        withContext(io) { BugDetailsShare.sweep(folder, nowMs) }
        // Not joined at the end: a part still reading at the deadline is
        // left behind, never waited for.
        val reads = CoroutineScope(io + SupervisorJob())
        val memory = reads.part { parts.memoryNow() }
        val settings = reads.part { parts.settings() }
        val library = reads.part { parts.librarySongs() }
        val downloads = reads.part { parts.downloads() }
        val saved = reads.part { parts.savedSongs() }
        // The log is read once the reading above is in it, so its newest
        // line and the report's memory line are the same reading.
        val logs = reads.part {
            withTimeoutOrNull(partMs / 2) { memory.join() }
            parts.logLines()
        }
        val launches = reads.part { parts.launches() }
        val exits = reads.part { parts.exits() }
        val crash = reads.part { parts.crash() }
        withTimeoutOrNull(deadlineMs) { listOf(memory, settings, library, downloads, saved, logs, launches, exits, crash).forEach { it.join() } }
        val memoryGot = memory.got()
        val settingsGot = settings.got()
        val libraryGot = library.got()
        val downloadsGot = downloads.got()
        val savedGot = saved.got()
        val logsGot = logs.got()
        val launchesGot = launches.got()
        val exitsGot = exits.got()
        val crashGot = crash.got()
        reads.cancel()
        val notReady = listOf<Got<*>?>(memoryGot, settingsGot, libraryGot, downloadsGot, savedGot, logsGot, launchesGot, exitsGot, crashGot).any { it == null }
        val input = BugDetailsInput(
            version = header.version,
            build = header.build,
            system = header.system,
            upMinutes = header.upMinutes,
            memoryNow = (memoryGot?.value ?: UNREAD_MEMORY).fields(),
            settings = settingsValues(settingsGot?.value, libraryGot?.value, downloadsGot?.value, savedGot?.value),
            launches = launchesGot?.value.orEmpty(),
            exits = exitsGot?.value.orEmpty(),
            logLines = logsGot?.value.orEmpty(),
            crash = crashGot?.value,
            needles = needles,
            leftOut = buildSet {
                if (launchesGot == null) add(BugDetailsSection.Launches)
                if (exitsGot == null) add(BugDetailsSection.Exits)
                if (logsGot == null) add(BugDetailsSection.MemoryLog)
                if (crashGot == null) add(BugDetailsSection.Crash)
            },
        )
        val text = withContext(io) { BugDetails.text(input) }
        val file = withContext(io) { BugDetailsShare.write(folder, text, nowMs) }
        return GatheredDetails(text, settingsRows(text), notReady, file)
    }

    private fun <T> CoroutineScope.part(read: suspend () -> T): Deferred<Got<T>?> =
        async { withTimeoutOrNull(partMs) { Got(read()) } }

    // A part's answer once it is in, or null when it is still reading or failed.
    private suspend fun <T> Deferred<Got<T>?>.got(): Got<T>? =
        if (isCompleted) runCatching { await() }.getOrNull() else null
}

// The known values the scrub replaces in the log and crash parts: every
// kept server's host, its home address's host and its label, and every user
// name. Never written anywhere.
fun needlesOf(servers: List<StoredServer>, packageName: String): ScrubNeedles {
    val hosts = mutableListOf<String>()
    val users = mutableListOf<String>()
    servers.forEach { server ->
        server.serverUrl.toHttpUrlOrNull()?.host?.let(hosts::add)
        server.connection?.let(::decodeConnection)?.homeUrl?.toHttpUrlOrNull()?.host?.let(hosts::add)
        server.label.trim().takeIf { it.isNotEmpty() }?.let(hosts::add)
        server.username.takeIf { it.isNotBlank() }?.let(users::add)
    }
    return ScrubNeedles(hosts.distinct(), users.distinct(), packageName)
}

// The known values for a report made later: the kept servers, the values of
// servers removed or edited in the last 30 days, and this phone's name and
// model (the model only filters the name).
fun needlesOf(servers: List<StoredServer>, packageName: String, removed: RemovedValues, device: String, model: String): ScrubNeedles {
    val base = needlesOf(servers, packageName)
    return base.copy(
        servers = (base.servers + removed.servers).distinct(),
        users = (base.users + removed.users).distinct(),
        devices = listOf(device),
        model = model,
    )
}

// The fifteen settings in the shared order: choices by their stored names,
// switches as true or false, counts as numbers, and null for what was not read.
fun settingsValues(snapshot: SettingsSnapshot?, librarySongs: Int?, downloads: Int?, savedSongs: Int?): List<Pair<String, String?>> {
    val values = listOf(
        snapshot?.let { betweenSongsWord(it.player.betweenSongs) },
        snapshot?.player?.crossfadeSeconds?.toString(),
        snapshot?.let { (it.player.betweenSongs == BetweenSongs.Automix).toString() },
        snapshot?.player?.skipSilence?.toString(),
        snapshot?.let { "${it.stream.wifi.name}/${it.stream.mobile.name}" },
        snapshot?.offline?.cacheSize?.name,
        snapshot?.offline?.wifiOnly?.toString(),
        snapshot?.player?.animatedArt?.key,
        snapshot?.let { shapesSound(it.sound).toString() },
        snapshot?.theme?.let { if (it.match) "${it.light.name}/${it.dark.name}" else it.theme.name },
        snapshot?.signedIn?.toString(),
        snapshot?.inFamily?.toString(),
        librarySongs?.toString(),
        downloads?.toString(),
        savedSongs?.toString(),
    )
    return BugDetails.SETTINGS_NAMES.zip(values)
}

// The settings as the built text's settings line holds them, for the sheet.
fun settingsRows(text: String): List<Pair<String, String>> {
    val line = text.lineSequence().firstOrNull { it.startsWith(SETTINGS_LEAD) } ?: return emptyList()
    return line.removePrefix(SETTINGS_LEAD).split(", ").map { it.substringBefore('=') to it.substringAfter('=') }
}

private fun betweenSongsWord(choice: BetweenSongs): String = when (choice) {
    BetweenSongs.Gapless -> "off"
    BetweenSongs.Crossfade -> "crossfade"
    BetweenSongs.Automix -> "automix"
}

// Whether the sound in use is shaped at all.
private fun shapesSound(sound: SoundSettings): Boolean =
    sound.eqEnabled || sound.correction != null || sound.replayGain != ReplayGainMode.Off || sound.preampDb != 0f

// The newest of the crash note, the newest ANR's trace and the newest
// native crash, or null with none.
fun newestCrash(note: Pair<Long, String>?, anr: Pair<Long, String>?, native: ExitRecord?): String? {
    val nativeLine = native?.let { it.timestamp to "native crash, signal ${it.status} (no text trace)" }
    return listOfNotNull(note, anr, nativeLine).maxByOrNull { it.first }?.second
}

// The app's own parts: its stored settings, its counts, the memory log, the
// launch record, the crash note and Android's exit records.
class AppDetailsParts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val player: PlayerSettings,
    private val offline: OfflineSettings,
    private val themes: ThemeStore,
    private val sound: SoundEngine,
    private val sessions: SessionRepository,
    private val family: FamilyHub,
    private val db: CatalogDatabase,
    private val cache: StreamCache,
) : DetailsParts {
    private val dir: File get() = logsDir(context)

    override suspend fun memoryNow(): MemoryReading = DiagnosticsLog.current?.memoryNow() ?: MemoryReader(context).read()

    override suspend fun settings(): SettingsSnapshot = SettingsSnapshot(
        player = player.prefs.first(),
        stream = player.streamPrefs.first(),
        offline = offline.prefs.first(),
        theme = themes.settings.value,
        sound = sound.playing.value,
        signedIn = sessions.state.value is SessionState.SignedIn,
        inFamily = family.model.me != null,
    )

    override suspend fun librarySongs(): Int = db.dao().libraryTrackCount().first()

    override suspend fun downloads(): Int = db.listsDao().count(rawQuery(DONE_DOWNLOADS_SQL, emptyList()))

    override suspend fun savedSongs(): Int = cache.savedSongs()

    override suspend fun logLines(): List<String> = RollingLog(dir).lastLines(BugDetails.LOG_LINES_KEPT)

    override suspend fun launches(): List<LaunchFacts> =
        (DiagnosticsLog.current?.launches ?: LaunchRecord(File(dir, LAUNCHES_FILE))).facts()

    override suspend fun exits(): List<ExitCount> =
        ExitKinds.counts(ExitKinds.read(context, System.currentTimeMillis() - EXITS_COUNTED_MS), CrashNotes.oomAts(dir))

    override suspend fun crash(): String? = newestCrash(
        CrashNotes.newestRendered(dir),
        ExitKinds.newestAnrTrace(context, 0L, BugDetails.CRASH_CAP_BYTES),
        ExitKinds.newestNative(ExitKinds.read(context, 0L)),
    )
}

// The Help row's details: gathered when asked, shown in the sheet, handed
// to the share sheet.
@HiltViewModel
class BugDetailsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: SessionRepository,
    private val parts: AppDetailsParts,
) : ViewModel() {
    var gathering by mutableStateOf(false)
        private set

    var shown by mutableStateOf<GatheredDetails?>(null)
        private set

    fun gather() {
        if (gathering) return
        gathering = true
        // Taken on the main thread before any part is read.
        val needles = needlesOf(sessions.servers.value.servers, BuildConfig.APPLICATION_ID)
        viewModelScope.launch {
            try {
                shown = BugDetailsGather(parts, DetailsHeader.thisPhone()).gather(needles, BugDetailsShare.folder(context), System.currentTimeMillis())
            } finally {
                gathering = false
            }
        }
    }

    // The share sheet for the file shown, or null when none was written.
    fun shareIntent(): Intent? = shown?.file?.let {
        BugDetailsShare.intent(BugDetailsShare.uriFor(context, it), ComponentName(context, ShareToImportActivity::class.java))
    }

    fun close() {
        shown = null
    }
}
