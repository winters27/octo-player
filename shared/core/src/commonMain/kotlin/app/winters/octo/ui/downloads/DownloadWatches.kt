package app.winters.octo.ui.downloads

import app.winters.octo.subsonic.Acquisition
import app.winters.octo.subsonic.AcquisitionStage
import app.winters.octo.subsonic.FoundCandidate
import app.winters.octo.subsonic.FoundSongs
import app.winters.octo.subsonic.PICK_SKIPPED
import app.winters.octo.subsonic.PickResult
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.Upgrade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

// How often the drawer's list is asked for: while it is open, while
// something runs (so its button can show it), and otherwise, to notice a
// download started somewhere else.
const val DOWNLOADS_OPEN_POLL_MS = 2_000L
const val DOWNLOADS_RUNNING_POLL_MS = 3_000L
const val DOWNLOADS_IDLE_POLL_MS = 30_000L

// How often an open log, and a running Find songs search, are asked for.
const val LOG_POLL_MS = 1_500L
const val FIND_POLL_MS = 1_500L

// How long a finished download's log is still asked for: its lyrics are
// looked for once the song is in, and their line comes a little after.
const val LOG_FINISHED_GRACE_MS = 60_000L

// What following the drawer needs from the app: the server's two lists.
interface DownloadsSource {
    // The downloads, or throws when the server cannot be asked now.
    suspend fun acquisitions(): List<Acquisition>

    // The higher quality copies asked for, or an empty list on a server
    // that cannot look for them.
    suspend fun upgrades(): List<Upgrade>

    // Takes finished downloads off the list on the server, or one by key.
    suspend fun clear(key: String?)

    // Keeps the held download with this key anyway, or throws with the
    // server's reason.
    suspend fun keepAnyway(key: String)

    // Takes the download with this key off the person's list, or throws with
    // the server's reason (NotFound when it is gone already).
    suspend fun remove(key: String)
}

// A Remove whose answer has not come back: no list can end its hiding.
private const val REMOVE_PENDING = Long.MAX_VALUE

// A row's Keep anyway once tapped: `sending` until the server answered and
// the list was asked for again, then the server's words if it said no.
data class Keeping(val sending: Boolean = false, val error: String? = null)

// Follows the drawer's rows for one server, for as long as it is started.
// Not tied to any thread: the rows are a StateFlow and every change goes
// through it.
class DownloadsWatch(
    private val source: DownloadsSource,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _rows = MutableStateFlow<List<DownloadRow>>(emptyList())

    // What the drawer shows, running first.
    val rows: StateFlow<List<DownloadRow>> = _rows

    private val _upgrades = MutableStateFlow<List<Upgrade>>(emptyList())

    // The higher quality copies as the server last listed them.
    val upgrades: StateFlow<List<Upgrade>> = _upgrades

    // Whether the server has answered since the start.
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded

    private val _listedSince = MutableStateFlow<Long?>(null)

    // When the newest list that came back was asked for, or null before any
    // did: songs asked for before then are on it if they are on their way.
    val listedSince: StateFlow<Long?> = _listedSince

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private var lastAcquisitions: List<Acquisition> = emptyList()
    private var lastUpgrades: List<Upgrade> = emptyList()

    // Rows cleared here that the server still lists: upgrades, which it
    // keeps a week for the apps to read.
    private val hidden = HashSet<String>()

    private val _keeping = MutableStateFlow<Map<String, Keeping>>(emptyMap())

    // Each tapped Keep anyway by its row's log key, while it is sent and
    // after the server said no. A refusal stays until the row is tapped
    // again or no longer offers Keep anyway.
    val keeping: StateFlow<Map<String, Keeping>> = _keeping

    private val _removeErrors = MutableStateFlow<Map<String, String>>(emptyMap())

    // The server's words for each row whose Remove it refused, by the row's
    // key, until the row is removed or no longer offers Remove.
    val removeErrors: StateFlow<Map<String, String>> = _removeErrors

    // Rows asked to be removed, hidden at once, by key: while the call is out
    // REMOVE_PENDING, then the number of the newest look begun when the server
    // answered. A list from a later look ends the hiding. Guarded by `hidden`.
    private val removing = HashMap<String, Long>()

    // The looks begun so far; each takes the next number as it begins.
    @Volatile
    private var looksBegun = 0L

    // One look at the server at a time, so an older answer never lands
    // after a newer one.
    private val looking = Mutex()

    // Whether the drawer is open: it is then asked for every two seconds.
    @Volatile
    var open: Boolean = false
        set(value) {
            val opening = value && !field
            field = value
            if (opening) wake()
        }

    // Whether the app is in front; behind it, only running rows are
    // followed, at the slow pace.
    @Volatile
    var foreground: Boolean = true

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                poll()
                withTimeoutOrNull(delayMs()) { wake.receive() }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    // Forgets what the last server said, for a sign-in to another one.
    fun reset() {
        lastAcquisitions = emptyList()
        lastUpgrades = emptyList()
        synchronized(hidden) {
            hidden.clear()
            removing.clear()
        }
        _loaded.value = false
        _listedSince.value = null
        _rows.value = emptyList()
        _upgrades.value = emptyList()
        _keeping.value = emptyMap()
        _removeErrors.value = emptyMap()
    }

    // Asks again now, as after a song was asked for.
    fun wake() {
        wake.trySend(Unit)
    }

    private fun delayMs(): Long = when {
        open && foreground -> DOWNLOADS_OPEN_POLL_MS
        runningCount(_rows.value) > 0 && foreground -> DOWNLOADS_RUNNING_POLL_MS
        else -> DOWNLOADS_IDLE_POLL_MS
    }

    // One look at the server.
    suspend fun poll() {
        looking.withLock { look() }
    }

    private suspend fun look() {
        val askedAt = clock()
        val number = ++looksBegun
        try {
            lastAcquisitions = source.acquisitions()
            lastUpgrades = try {
                source.upgrades()
            } catch (e: SubsonicException) {
                lastUpgrades
            }
            _loaded.value = true
            _upgrades.value = lastUpgrades
            // A list asked for after a Remove was answered says whether the
            // row is still there; an older one may still name it.
            synchronized(hidden) { removing.values.removeAll { it < number } }
            show()
            _listedSince.value = askedAt
        } catch (e: SubsonicException) {
            // Kept as it was: a moment without the server changes nothing.
        }
    }

    private fun show() {
        val rows = synchronized(hidden) { drawerRows(lastAcquisitions, lastUpgrades, clock(), hidden + removing.keys) }
        _rows.value = rows
        _keeping.update { now -> now.filter { (key, state) -> state.sending || stillOffered(rows, key) } }
        _removeErrors.update { now -> now.filter { (key, _) -> stillRemovable(rows, key) } }
    }

    // Whether a refusal for `key` still has a row to sit under: the row
    // offers Remove, or the list does not show it.
    private fun stillRemovable(rows: List<DownloadRow>, key: String): Boolean {
        val row = rows.firstOrNull { it.key == key } ?: return true
        return row.removable
    }

    // Whether a refusal for `key` still has a button to sit under: its row
    // offers Keep anyway, or the list does not show it and only its log can.
    private fun stillOffered(rows: List<DownloadRow>, key: String): Boolean {
        val row = rows.firstOrNull { it.logKey == key } ?: return true
        return keepAnywayLabel(row) != null
    }

    // Sends Keep anyway for a download, by its log key, then asks for the
    // list again, and does `also` (reading an open log again), so the row
    // and the log show what came of it before the button comes back. A
    // second tap while one is out sends nothing.
    suspend fun keepAnyway(key: String, also: suspend () -> Unit = {}) {
        val before = _keeping.getAndUpdate { if (it[key]?.sending == true) it else it + (key to Keeping(sending = true)) }
        if (before[key]?.sending == true) return
        val error = try {
            source.keepAnyway(key)
            null
        } catch (e: SubsonicException) {
            keepAnywayError(e)
        }
        poll()
        also()
        _keeping.update { now ->
            if (error != null && stillOffered(_rows.value, key)) now + (key to Keeping(error = error)) else now - key
        }
    }

    // The key of the newest download of a song by the id it was asked for
    // with, so a song's own button can open its log.
    fun keyFor(id: String): String? =
        lastAcquisitions.filter { (it.id == id || it.libraryId == id) && !isRemoving(it.key) }.maxByOrNull { it.startedAt.orEmpty() }?.key

    // Whether the download with this key was asked to be removed and no list
    // asked for since the answer has shown it.
    private fun isRemoving(key: String?): Boolean = key != null && synchronized(hidden) { key in removing }

    // Takes the download with this key off the list. The row is hidden at
    // once; once the server answered it stays hidden until a list asked for
    // after the answer comes back (an older one may still name it), and then
    // shows only if that list does. Nothing to remove (70) means it is gone
    // already: no words. Any other refusal brings the row back with the
    // server's words in `removeErrors`. The list is asked again either way.
    // Answers whether the download is gone; a Remove of a row already out
    // sends nothing and answers false.
    suspend fun remove(key: String): Boolean {
        val first = synchronized(hidden) {
            if (key in removing) {
                false
            } else {
                removing[key] = REMOVE_PENDING
                true
            }
        }
        if (!first) return false
        _removeErrors.update { it - key }
        show()
        val error = try {
            source.remove(key)
            null
        } catch (e: SubsonicException) {
            if (removeGone(e)) null else removeError(e)
        }
        synchronized(hidden) {
            removing.remove(key)
            if (error == null) removing[key] = looksBegun
        }
        show()
        if (error != null) _removeErrors.update { if (stillRemovable(_rows.value, key)) it + (key to error) else it }
        poll()
        return error == null
    }

    // Takes finished rows off the list, or the one with this key. The
    // server forgets its downloads; upgrades stay on it and are hidden here.
    suspend fun clear(key: String? = null) {
        val gone = _rows.value.filter { it.finished && (key == null || it.key == key) }
        if (gone.isEmpty()) return
        synchronized(hidden) { gone.forEach { hidden += it.key } }
        show()
        try {
            if (key == null) source.clear(null) else gone.mapNotNull { it.logKey }.forEach { source.clear(it) }
        } catch (e: SubsonicException) {
            // Hidden here anyway; the server lets them go on its own.
        }
        wake()
    }
}

// Follows one download's log while it is open: often while it runs, and
// for a minute once it has finished, since lyrics are looked for once the
// song is in; then no more. A log that finished longer ago than that is
// read once. Behind the app it waits until the app is in front again.
class DownloadLogWatch(
    private val load: suspend (String) -> Acquisition,
    private val scope: CoroutineScope,
    private val pollMs: Long = LOG_POLL_MS,
    private val graceMs: Long = LOG_FINISHED_GRACE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _row = MutableStateFlow<Acquisition?>(null)
    val row: StateFlow<Acquisition?> = _row

    private val _problem = MutableStateFlow<String?>(null)

    // Why the log could not be read, in words, while it cannot.
    val problem: StateFlow<String?> = _problem

    private val front = MutableStateFlow(true)

    // Whether the app is in front; behind it, the log is not asked for.
    var foreground: Boolean
        get() = front.value
        set(value) {
            front.value = value
        }

    private var job: Job? = null

    // The download followed, or null once the log closes.
    @Volatile
    private var followed: String? = null

    // One read at a time, so an older answer never lands after a newer one.
    private val reading = Mutex()

    // Whether the log is still being asked for.
    val following: Boolean get() = job?.isActive == true

    // Follows the download with this key until it has finished a while,
    // another is followed, or the log closes.
    fun follow(key: String) {
        job?.cancel()
        _row.value = null
        _problem.value = null
        followed = key
        job = scope.launch {
            // How long it has been seen finished here.
            var finishedFor = 0L
            while (isActive) {
                front.first { it }
                try {
                    val now = reading.withLock { load(key).also { _row.value = it } }
                    _problem.value = null
                    if (now.stage == AcquisitionStage.Done || now.stage == AcquisitionStage.Failed) {
                        val age = ageMs(now.updatedAt, clock()) ?: 0L
                        if (finishedFor >= graceMs || age >= graceMs) break
                        finishedFor += pollMs
                    }
                } catch (e: SubsonicException) {
                    _problem.value = if (e is SubsonicException.NotFound) "This download is no longer on the server" else "Could not reach the server"
                    if (e is SubsonicException.NotFound) break
                }
                kotlinx.coroutines.delay(pollMs)
            }
        }
    }

    // Reads the download again now when it is the one followed, as after an
    // action on it, so the log shows what came of it at once. A read that
    // fails changes nothing; the log's own reads say what is wrong.
    suspend fun readAgain(key: String) {
        if (followed != key) return
        try {
            reading.withLock {
                val now = load(key)
                if (followed == key) {
                    _row.value = now
                    _problem.value = null
                }
            }
        } catch (e: SubsonicException) {
            // Kept as it was.
        }
    }

    fun close() {
        job?.cancel()
        job = null
        followed = null
        _row.value = null
        _problem.value = null
    }
}

// What Find songs needs from the app: the server's three calls. `anyway`
// is null when it is not to be sent at all.
interface FindSource {
    suspend fun start(id: String): FoundSongs

    suspend fun get(search: String): FoundSongs

    suspend fun pick(search: String, copy: FoundCandidate, anyway: Boolean?): PickResult
}

// A Find songs search, followed until every source has answered, and the
// copy picked from it.
class FindSongsWatch(
    private val source: FindSource,
    private val scope: CoroutineScope,
    private val pollMs: Long = FIND_POLL_MS,
) {
    private val _found = MutableStateFlow<FoundSongs?>(null)

    // The search as the server last said it.
    val found: StateFlow<FoundSongs?> = _found

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem

    private val _picked = MutableStateFlow<PickResult?>(null)

    // What the last pick did.
    val picked: StateFlow<PickResult?> = _picked

    private val _question = MutableStateFlow<PickQuestion?>(null)

    // A pick waiting for an answer (see AskKind), while its search is the
    // one on screen.
    val question: StateFlow<PickQuestion?> = _question

    // Whether the server asks before a copy replaces the library's
    // (octoAcquisitions 3). Only then is `anyway` sent: false to ask, which
    // never fetches a library song, and true once the person said yes. An
    // older server never gets it and says no in words instead.
    @Volatile
    var asksFirst: Boolean = false

    private var job: Job? = null

    // Starts a search for a song by its id on the server.
    fun search(id: String) {
        job?.cancel()
        _found.value = null
        _problem.value = null
        _picked.value = null
        _question.value = null
        job = scope.launch {
            var now = try {
                source.start(id)
            } catch (e: SubsonicException) {
                _problem.value = e.message ?: "Could not start the search"
                return@launch
            }
            _found.value = now
            while (isActive && now.searching) {
                kotlinx.coroutines.delay(pollMs)
                now = try {
                    source.get(now.id)
                } catch (e: SubsonicException) {
                    _problem.value = e.message ?: "Could not reach the server"
                    return@launch
                }
                _found.value = now
            }
        }
    }

    // Fetches one copy from the search `search` (the id the server gave
    // it), and answers what the server did. Never while the search runs,
    // nor from a list that another search has replaced: a copy's place
    // there could name another copy by then. What the server did is shown
    // only while its search is still the one on screen.
    // A server that asks first answers a library song's pick with a
    // question instead, which waits in `question` for replaceAnyway or
    // keepMine.
    suspend fun pick(search: String, copy: FoundCandidate): PickResult {
        _question.value = null
        return send(search, copy, if (asksFirst) false else null)
    }

    // Sends the pick the question was about again with anyway=true, to
    // replace the library's copy. Null when that question is no longer the
    // one waiting (answered already, or its search gone), and nothing is
    // sent.
    suspend fun replaceAnyway(question: PickQuestion): PickResult? {
        if (!_question.compareAndSet(question, null)) return null
        return send(question.search, question.copy, true)
    }

    // Leaves the library's copy as it is: nothing is sent. Given a
    // question, only that one is let go, not one asked since.
    fun keepMine(question: PickQuestion? = null) {
        if (question == null) _question.value = null else _question.compareAndSet(question, null)
    }

    private suspend fun send(search: String, copy: FoundCandidate, anyway: Boolean?): PickResult {
        val now = _found.value
        val refused = when {
            now == null || now.id != search -> FIND_LIST_CHANGED
            now.searching -> FIND_PICK_WAIT
            else -> null
        }
        if (refused != null) return PickResult(PICK_SKIPPED, refused).also { _picked.value = it }
        val result = try {
            source.pick(search, copy, anyway)
        } catch (e: SubsonicException) {
            PickResult(PICK_SKIPPED, e.message ?: "The server could not be asked")
        }
        if (showing(search)) {
            val song = _found.value?.song
            val asked = when {
                result.confirm -> PickQuestion(
                    search, copy, result.detail?.takeIf(String::isNotBlank) ?: REPLACE_ANYWAY_FALLBACK,
                    AskKind.Confirm, result.compare, song?.libraryId, song?.title.orEmpty(),
                )
                result.ready -> PickQuestion(search, copy, replaceQuestion(copy), AskKind.Ready, result.compare, song?.libraryId, song?.title.orEmpty())
                else -> null
            }
            if (asked != null) {
                _picked.value = null
                _question.value = asked
            } else {
                _picked.value = result
            }
        }
        return result
    }

    // Whether the search `search` is still the one followed: not closed,
    // and not replaced by another.
    fun showing(search: String): Boolean = _found.value?.id == search

    fun close() {
        job?.cancel()
        job = null
        _found.value = null
        _problem.value = null
        _picked.value = null
        _question.value = null
    }
}
