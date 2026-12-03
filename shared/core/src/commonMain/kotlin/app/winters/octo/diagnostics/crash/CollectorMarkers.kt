package app.winters.octo.diagnostics.crash

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class MarkerEntry(val tries: Int = 0, val markedAt: Long = 0, val counted: Boolean = false)

@Serializable
data class MarkerMap(val items: Map<String, MarkerEntry> = emptyMap())

private val collectorJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

// The marker map: the items a collector run is working on, so a death in the
// middle of one is noticed at the next start.
class CollectorMarkers(private val file: File) {
    private val lock = Any()

    // The map; empty when the file is missing or does not parse.
    fun read(): MarkerMap = synchronized(lock) {
        runCatching { collectorJson.decodeFromString(MarkerMap.serializer(), file.readText(Charsets.UTF_8)) }.getOrDefault(MarkerMap())
    }

    fun write(map: MarkerMap): Boolean = synchronized(lock) {
        AtomicFile.write(file, collectorJson.encodeToString(MarkerMap.serializer(), map))
    }

    // Marks the item for its next attempt: `markedAt` is now and `counted` is
    // cleared, `tries` stays. Only here is a counted throw forgiven.
    fun mark(key: String, now: Long): Boolean = change { items ->
        items + (key to (items[key] ?: MarkerEntry()).copy(markedAt = now, counted = false))
    }

    // The item threw: one more try, counted, so a start that finds it open does
    // not count it again.
    fun threw(key: String): Boolean = change { items ->
        val entry = items[key] ?: MarkerEntry()
        items + (key to entry.copy(tries = entry.tries + 1, counted = true))
    }

    // The item is done: its entry goes.
    fun clear(key: String): Boolean = change { items -> items - key }

    private fun change(edit: (Map<String, MarkerEntry>) -> Map<String, MarkerEntry>): Boolean = synchronized(lock) {
        write(MarkerMap(edit(read().items)))
    }
}

// What an app can tell about a death in the middle of an item.
interface DeathEvidence {
    // A crash note written after `markedAt` with a frame in the collector's own
    // classes: the item itself killed the process, at any time after.
    fun proofSince(markedAt: Long): Boolean

    // A death the collector does not explain away at a time from `markedAt` to
    // `until`: an unrelated crash note, a native crash, an ANR or a low-memory
    // kill.
    fun explainedBetween(markedAt: Long, until: Long): Boolean
}

// Counts only the deaths nothing else explains.
object PoisonGuard {
    const val EXPLAINED_WINDOW_MS = 10_000L
    const val MAX_TRIES = 3

    // The map after the start checks, and the items to skip.
    data class Start(val map: MarkerMap, val skip: Set<String>)

    // For each entry: one a throw already counted is left as it is; otherwise the
    // process died in the middle of it, and then proof skips it at once, a death
    // explained within `markedAt + windowMs` counts no try, and any other (also a
    // marker still open past the window) is one more try. An item with
    // MAX_TRIES tries is skipped. A skipped item's entry goes.
    fun atStart(map: MarkerMap, evidence: DeathEvidence, windowMs: Long = EXPLAINED_WINDOW_MS): Start {
        val items = LinkedHashMap<String, MarkerEntry>()
        val skip = LinkedHashSet<String>()
        for ((key, entry) in map.items) {
            var next = entry
            if (!entry.counted) {
                if (evidence.proofSince(entry.markedAt)) {
                    skip.add(key)
                    continue
                }
                if (!evidence.explainedBetween(entry.markedAt, entry.markedAt + windowMs)) next = entry.copy(tries = entry.tries + 1)
            }
            if (next.tries >= MAX_TRIES) {
                skip.add(key)
                continue
            }
            items[key] = next
        }
        return Start(MarkerMap(items), skip)
    }
}

// The watermark file: where each source's scan starts, when the first run was,
// and the keys of items already stored while a watermark was held.
@Serializable
data class CollectorState(
    val firstRunAt: Long = 0,
    val after: Map<String, Long> = emptyMap(),
    val doneKeys: Map<String, List<String>> = emptyMap(),
) {
    companion object {
        const val FIRST_RUN_DAYS = 7L

        // The state of a first run: every source starts 7 days back.
        fun firstRun(now: Long, sources: List<String>): CollectorState =
            CollectorState(now, sources.associateWith { now - FIRST_RUN_DAYS * 86_400_000L })
    }
}

class CollectorStateFile(private val file: File) {
    // The state; null (a first run) when the file is missing or does not parse.
    fun read(): CollectorState? =
        runCatching { collectorJson.decodeFromString(CollectorState.serializer(), file.readText(Charsets.UTF_8)) }.getOrNull()

    fun write(state: CollectorState): Boolean = AtomicFile.write(file, collectorJson.encodeToString(CollectorState.serializer(), state))
}

// One item of a source: a stable key and the time the source's watermark moves
// to when the item is done.
data class PassItem(val key: String, val at: Long)

enum class PassEnd { Done, WriteFailed }

class CollectorPass(
    private val markers: CollectorMarkers,
    private val stateFile: CollectorStateFile,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    // Runs one source: its items newer than its watermark, oldest first. Each
    // item is marked, collected and, when `collect` returns, the watermark moves
    // to it and the mark goes. An item that throws (a cancellation excepted) gets
    // a counted try and the run goes on; from then on no item of this source moves
    // the watermark in this run, and the keys of the items stored meanwhile go to
    // `doneKeys`, so the next run neither rebuilds nor sends them again. A key in
    // `skip` (the poison guard's) moves the watermark like a done item. A failed
    // mark, state or clear write ends the run with nothing moved further.
    fun run(source: String, start: CollectorState, items: List<PassItem>, skip: Set<String>, collect: (PassItem) -> Unit): Pair<CollectorState, PassEnd> {
        var state = start
        var held = false
        val done = state.doneKeys[source].orEmpty().toMutableSet()
        val after = state.after[source] ?: 0L

        fun save(): Boolean {
            state = state.copy(doneKeys = state.doneKeys + (source to done.toList()))
            return stateFile.write(state)
        }

        fun finish(item: PassItem): Boolean {
            if (held) {
                done.add(item.key)
            } else {
                state = state.copy(after = state.after + (source to maxOf(item.at, state.after[source] ?: 0L)))
                done.remove(item.key)
            }
            return save()
        }

        for (item in items.filter { it.at > after }.sortedBy { it.at }) {
            if (item.key in done || item.key in skip) {
                if (!finish(item)) return state to PassEnd.WriteFailed
                continue
            }
            if (!markers.mark(item.key, clock())) return state to PassEnd.WriteFailed
            try {
                collect(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!markers.threw(item.key)) return state to PassEnd.WriteFailed
                held = true
                continue
            }
            if (!finish(item)) return state to PassEnd.WriteFailed
            if (!markers.clear(item.key)) return state to PassEnd.WriteFailed
        }
        if (!held && done.isNotEmpty()) {
            done.clear()
            if (!save()) return state to PassEnd.WriteFailed
        }
        return state to PassEnd.Done
    }

    companion object {
        // The launches before this process: a launch that started at or after the
        // process's own start is the running one, so a fresh launch record never
        // counts it as a previous launch.
        fun <T> excludeRunning(launches: List<T>, processStartMs: Long, startedAt: (T) -> Long): List<T> =
            launches.filter { startedAt(it) < processStartMs }
    }
}
