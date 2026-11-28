package app.winters.octo.desktop.health

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.winters.octo.desktop.server.userMessage
import app.winters.octo.health.CrossLibraryIndex
import app.winters.octo.health.FIX_OTHER_SERVER
import app.winters.octo.health.FixOutcome
import app.winters.octo.health.FixStep
import app.winters.octo.health.HealthCheck
import app.winters.octo.health.HealthReport
import app.winters.octo.health.SubsonicAlbumHealth
import app.winters.octo.health.SubsonicHealth
import app.winters.octo.health.checkLibrary
import app.winters.octo.health.runFix
import app.winters.octo.health.settledFor
import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.LibraryActions
import app.winters.octo.subsonic.LibraryActionResult
import app.winters.octo.subsonic.LibraryTrash
import app.winters.octo.subsonic.Merge
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.actionsOrNull
import app.winters.octo.subsonic.readActionsOnOcto
import app.winters.octo.subsonic.SongLookup
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The Library health page's state: the report on the library as it was
// last read, worked out away from the window's thread; the check being
// looked at; what the server lets this user do to its files; the fix
// running now; and the songs fixed here, left out of their check until the
// server's list catches up. Kept for the whole sign-in, so leaving the page
// and coming back neither checks again nor shows a fixed song.
@Stable
class HealthModel(
    private val client: () -> SubsonicClient?,
    private val scope: CoroutineScope,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    // How long the page waits for the read of what this user may do, at most.
    private val actionsWaitMs: Long = ACTIONS_WAIT_MS,
) {
    private var full by mutableStateOf<HealthReport<Song>?>(null)
    private var checkedSongs: List<Song>? = null
    private var job: Job? = null

    // Ids of songs removed here.
    private var removed by mutableStateOf<Set<String>>(emptySet())

    // Songs fixed here, by the check they were fixed for.
    private var settled by mutableStateOf<Map<HealthCheck, Set<String>>>(emptyMap())

    // The check picked on the page; null shows the first one with findings.
    var picked by mutableStateOf<HealthCheck?>(null)

    // What is known of what the server lets this user do to its files: not an
    // Octo server, not yet answered, failed, or read. The one read of the
    // desktop: the upgrades model asks through this too.
    var actionsRead by mutableStateOf<ActionsRead>(ActionsRead.NotRead)
        private set

    // Whether the wait for the read has run out.
    private var readWaited by mutableStateOf(false)

    // The read as a page may say it: null while the wait for it goes on.
    val readSettled: ActionsRead? get() = actionsRead.takeIf { it !is ActionsRead.NotRead || readWaited }

    // What this user may do to the server's files; null until the server has
    // said, on a server that is not Octo, and for a sign-in that names no
    // user (which can fix nothing).
    val actions: LibraryActions? get() = actionsRead.actionsOrNull?.takeIf { it.named }

    // The albums the server found split across libraries, which no join can merge.
    private val crossNow = derivedStateOf { CrossLibraryIndex(actions?.splitNotes.orEmpty()) }
    val cross: CrossLibraryIndex get() = crossNow.value

    // The fix running now, or null.
    var running by mutableStateOf<FixProgress?>(null)
        private set

    // Asks the fix running now to end; each run has its own.
    private var stopRun: (() -> Unit)? = null

    // Songs whose tags, album or cover were changed here, which can be put
    // back one at a time from their menu.
    var changed by mutableStateOf<Set<String>>(emptySet())
        private set

    // The server's trash, once asked for.
    var trash by mutableStateOf<LibraryTrash?>(null)
        private set

    // The report with what was fixed here left out, or null while checking.
    private val left = derivedStateOf {
        val report = full?.without(removed, SubsonicHealth) ?: return@derivedStateOf null
        settled.entries.fold(report) { now, (check, ids) -> now.settledFor(check, ids, SubsonicHealth) }
    }
    val report: HealthReport<Song>? get() = left.value

    // The check the page shows.
    val shown: HealthCheck?
        get() {
            val now = report ?: return null
            return picked?.takeIf { now.count(it) > 0 } ?: now.findings.firstOrNull()
        }

    // Whether songs can be taken off the server's disk from here.
    val canDelete: Boolean get() = actions?.canRemove == true

    // Checks these songs, unless they are the ones checked already. Their
    // albums tell the release a part came out on, for albums split across
    // album artists.
    fun check(songs: List<Song>, albums: List<Album> = emptyList()) {
        if (songs === checkedSongs) return
        checkedSongs = songs
        job?.cancel()
        job = scope.launch {
            val found = withContext(work) { checkLibrary(songs, SubsonicAlbumHealth(albums)) }
            full = found
            // What the server list now shows is what the server holds.
            removed = removed.filterTo(HashSet()) { id -> songs.any { it.id == id } }
            settled = emptyMap()
        }
    }

    // Whether `client` is the signed-in server's now. What a server said
    // after another took its place is not shown.
    fun isCurrent(client: SubsonicClient): Boolean = client === client()

    // Asks the server what this user may do to its files, and keeps the
    // answer. The page waits for it, at most `actionsWaitMs`, before it says
    // it could not tell.
    fun askServer() {
        val client = client() ?: return
        scope.launch { readNow() }
        if (actionsRead is ActionsRead.NotRead && !readWaited) {
            scope.launch {
                delay(actionsWaitMs)
                if (isCurrent(client) && actionsRead is ActionsRead.NotRead) readWaited = true
            }
        }
    }

    // The same, done when it returns: any server is read, a server that is
    // not Octo answers NotOcto, and one that cannot be reached or answers
    // wrongly keeps what an earlier read said.
    suspend fun readNow() {
        val client = client() ?: return
        val now = client.readActionsOnOcto(actionsRead)
        if (isCurrent(client)) actionsRead = now
    }

    // Runs fix steps one after another, `label` saying what for while it
    // goes, on the server `on` (the signed-in one when not given). Songs it
    // fixed leave `settle` (and removed songs every check) until the
    // server's list catches up. `done` hears how it went, unless another
    // server has taken its place by then: the run still finishes there, but
    // its result is not this page's to show. One runs at a time. Answers
    // why it did not start, or null when it did.
    fun run(
        label: String,
        steps: List<FixStep>,
        settle: HealthCheck? = null,
        on: SubsonicClient? = null,
        done: (FixOutcome) -> Unit = {},
    ): String? {
        val client = on ?: client() ?: return "Not signed in"
        if (!isCurrent(client)) return FIX_OTHER_SERVER
        if (steps.isEmpty()) return null
        running?.let { return it.busy }
        val stopAsked = AtomicBoolean(false)
        stopRun = { stopAsked.set(true) }
        running = FixProgress(label, 0, steps.size)
        scope.launch {
            val outcome = runFix(
                steps,
                send = { step -> withContext(Dispatchers.IO) { send(client, step) } },
                progress = { at, total -> if (isCurrent(client)) running = FixProgress(label, at, total) },
                stop = { stopAsked.get() },
                failure = { e -> (e as? SubsonicException)?.userMessage() ?: e.message ?: "something went wrong" },
            )
            if (!isCurrent(client)) return@launch
            removed = removed + outcome.removed
            val restored = outcome.done.filterIsInstance<FixStep.Restore>().mapTo(HashSet()) { it.id }
            if (restored.isNotEmpty()) {
                removed = removed - restored
                trash = trash?.let { it.copy(songs = it.songs.filterNot { song -> song.id in restored }) }
            }
            val edited = outcome.done.filter { it is FixStep.Retag || it is FixStep.JoinAlbum || it is FixStep.AddCover }.mapTo(HashSet()) { it.id }
            // A join the server says still shows its song apart is not
            // settled out of its check: the album is still split.
            val settles = outcome.done.filter { it is FixStep.Retag || it is FixStep.AddCover || (it is FixStep.JoinAlbum && outcome.merged(it)) }
                .mapTo(HashSet()) { it.id }
            val undone = outcome.done.filterIsInstance<FixStep.Undo>().mapTo(HashSet()) { it.id }
            changed = changed + edited - undone
            if (settle != null && settles.isNotEmpty()) settled = settled + (settle to (settled[settle].orEmpty() + settles))
            running = null
            stopRun = null
            done(outcome)
        }
        return null
    }

    // Ends the fix running now after the song it is on.
    fun stop() {
        stopRun?.invoke()
    }

    // The tags a download of the song would get, or null when the server
    // could not say; `failed` hears why.
    suspend fun lookUp(song: Song, failed: (String) -> Unit = {}): SongLookup? {
        val client = client() ?: return null
        return try {
            val lookup = withContext(Dispatchers.IO) { client.lookUpTags(song.id) }
            if (lookup.found) return lookup
            failed(lookup.detail?.takeIf(String::isNotBlank) ?: "Nothing was found for ${song.title}.")
            null
        } catch (e: SubsonicException) {
            failed("Could not look up ${song.title}. ${e.userMessage()}")
            null
        }
    }

    // Reads the server's trash.
    fun readTrash(done: (String?) -> Unit = {}) {
        val client = client() ?: return
        scope.launch {
            try {
                val read = withContext(Dispatchers.IO) { client.libraryTrash() }
                if (!isCurrent(client)) return@launch
                trash = read
                done(null)
            } catch (e: SubsonicException) {
                done("Could not read the server's trash. ${e.userMessage()}")
            }
        }
    }

    // A different account: everything is forgotten.
    fun forget() {
        job?.cancel()
        full = null
        checkedSongs = null
        removed = emptySet()
        settled = emptyMap()
        picked = null
        actionsRead = ActionsRead.NotRead
        readWaited = false
        running = null
        stopRun = null
        changed = emptySet()
        trash = null
    }

    private suspend fun send(client: SubsonicClient, step: FixStep): LibraryActionResult =
        if (step.with.isEmpty()) client.libraryAction(step.id, step.action) else client.libraryAction(step.id, step.action, step.with)
}

// How long the page waits for the read of what the user may do, at most.
const val ACTIONS_WAIT_MS = 5_000L

// Whether a done join left its song shown with its album: the server said
// so, or (an older server) did not say.
private fun FixOutcome.merged(step: FixStep): Boolean {
    val merge = joins[step]?.merge
    return merge == null || merge == Merge.Yes
}

// How far a fix has got: `done` of `total` songs.
data class FixProgress(val label: String, val done: Int, val total: Int) {
    // A run of one step has no count to show and nothing to stop between two: it says what it is doing.
    val words: String get() = if (total == 1) "$label…" else "$label: $done of $total"

    // How far the ring fills; none, so it turns, for a run of one step.
    val fraction: Float? get() = if (total > 1) done.toFloat() / total else null

    // A step already sent cannot be stopped, so only a run of more than one can be.
    val stoppable: Boolean get() = total > 1

    // Why another fix waits: one runs at a time.
    val busy: String get() = "$label is still going ($done of $total). Try again once it is done."
}
