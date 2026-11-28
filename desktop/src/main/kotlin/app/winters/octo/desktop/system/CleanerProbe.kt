package app.winters.octo.desktop.system

import org.jetbrains.skia.Paint
import org.jetbrains.skia.impl.Managed
import java.lang.ref.WeakReference

// The name skiko gives the thread that frees the native side of what the
// collector drops.
internal const val CLEANER_THREAD = "Reference Cleaner"

// Dropped paints followed at once.
private const val RING = 8

// What a memory line says of skiko's cleaner: `probe` how the paint dropped
// at the line before stands (`freed`, `waiting` for the cleaner, still
// `held`, or "-" on a run's first line), `waiting` how many dropped paints
// the cleaner has not freed yet, `live` how many skiko objects are alive
// (">n" when the count stopped at its budget), `cleaner` what its thread is
// doing. A part is null when it could not be read.
internal data class ProbeFields(val probe: String?, val waiting: Int?, val live: String?, val cleaner: String?)

// The parts of skiko the probe reads, found once by reflection; each is null
// when skiko's insides are not what this code knows.
internal class SkikoInternals(
    // The cleanable skiko keeps for one of its objects.
    val cleanableOf: ((Any) -> Any?)?,
    // Whether skiko has freed what a cleanable stands for: once cleaned it
    // links to itself.
    val freed: ((Any) -> Boolean)?,
    // Counts the objects on skiko's live list under the list's own lock,
    // stopping at `maxNodes` or once `budgetNanos` have passed (looked at
    // every 4,096 nodes), and then answering ">n".
    val live: ((budgetNanos: Long, maxNodes: Int) -> String)?,
    // Finds the cleaner's thread.
    val cleanerThread: (() -> Thread?)?,
) {
    companion object {
        val real: SkikoInternals by lazy { resolve() }

        private fun resolve(): SkikoInternals {
            val cleanable = runCatching { Managed::class.java.getDeclaredField("cleanable").apply { isAccessible = true } }.getOrNull()
            val getNext = runCatching {
                Class.forName("org.jetbrains.skia.impl.Cleanable").getMethod("getNext").apply { isAccessible = true }
            }.getOrNull()
            val head = runCatching {
                val cleaner = Managed::class.java.getDeclaredField("CLEANER").apply { isAccessible = true }.get(null)
                cleaner.javaClass.getDeclaredField("list").apply { isAccessible = true }.get(cleaner)
            }.getOrNull()
            var known: WeakReference<Thread>? = null
            return SkikoInternals(
                cleanableOf = cleanable?.let { field -> { managed: Any -> field.get(managed) } },
                freed = getNext?.let { next -> { c: Any -> next.invoke(c) === c } },
                live = if (getNext != null && head != null) {
                    { budgetNanos: Long, maxNodes: Int -> countLive(head, getNext, budgetNanos, maxNodes) }
                } else {
                    null
                },
                cleanerThread = {
                    known?.get() ?: Thread.getAllStackTraces().keys.firstOrNull { it.name == CLEANER_THREAD }?.also { known = WeakReference(it) }
                },
            )
        }

        // Walks the list from its head under the head's monitor, the lock
        // skiko takes to add and remove, so the count is whole.
        private fun countLive(head: Any, getNext: java.lang.reflect.Method, budgetNanos: Long, maxNodes: Int): String {
            val started = System.nanoTime()
            return synchronized(head) {
                var count = 0
                var node = getNext.invoke(head)
                while (node != null) {
                    if (count >= maxNodes) return@synchronized ">$count"
                    if (count % 4096 == 0 && System.nanoTime() - started >= budgetNanos) return@synchronized ">$count"
                    count++
                    node = getNext.invoke(node)
                }
                "$count"
            }
        }
    }
}

// Whether skiko's cleaner frees what the collector drops, read once a memory
// line: each line drops one new paint and looks at the ones dropped before.
// It never asks for a collection and never waits. Used by one caller at a
// time (the memory log's loop).
internal class CleanerProbe(
    private val internals: SkikoInternals,
    private val makeProbe: () -> Any = { Paint() },
    private val track: (Any) -> () -> Any? = { made -> WeakReference(made)::get },
    private val budgetNanos: Long = 20_000_000L,
    private val maxNodes: Int = 2_000_000,
) {
    // A dropped probe: whether it can still be reached, and skiko's cleanable for it.
    private class Out(val alive: () -> Any?, val cleanable: Any)

    private val ring = ArrayDeque<Out>()
    private var last: Out? = null
    private var first = true
    private var sawThread = false

    fun next(): ProbeFields {
        val freed = internals.freed
        val previous = when {
            first -> "-"
            freed == null -> null
            else -> last?.let { runCatching { statusOf(it, freed) }.getOrNull() }
        }
        first = false
        val waiting = freed?.let { isFreed ->
            runCatching {
                ring.removeAll { statusOf(it, isFreed) == "freed" }
                ring.count { statusOf(it, isFreed) == "waiting" }
            }.getOrNull()
        }
        last = runCatching { drop() }.getOrNull()
        val live = internals.live?.let { count -> runCatching { count(budgetNanos, maxNodes) }.getOrNull() }
        val cleaner = runCatching { cleanerText() }.getOrNull()
        return ProbeFields(previous, waiting, live, cleaner)
    }

    // How the last probe dropped stands now, without dropping another.
    fun lastStatus(): String? {
        val freed = internals.freed ?: return null
        return last?.let { statusOf(it, freed) }
    }

    private fun statusOf(out: Out, freed: (Any) -> Boolean): String = when {
        freed(out.cleanable) -> "freed"
        out.alive() == null -> "waiting"
        else -> "held"
    }

    // Makes a probe, keeps only a weak hold on it and skiko's cleanable, and
    // lets it go; never closed.
    private fun drop(): Out? {
        val cleanableOf = internals.cleanableOf ?: return null
        val made = makeProbe()
        val cleanable = cleanableOf(made) ?: return null
        val out = Out(track(made), cleanable)
        if (ring.size >= RING) ring.removeFirst()
        ring.addLast(out)
        return out
    }

    private fun cleanerText(): String? {
        val find = internals.cleanerThread ?: return null
        val thread = find() ?: return if (sawThread) "gone" else null
        sawThread = true
        if (!thread.isAlive) return "gone"
        return cleanerWord(thread.state, thread.stackTrace)
    }

    companion object {
        // The app's own.
        val app: CleanerProbe by lazy { CleanerProbe(SkikoInternals.real) }
    }
}

// The cleaner thread's state as one word: `idle` while it waits on its
// queue for work, else `busy:`, `blocked:` or `waits:` with the first frame
// that is not the JDK's own waiting (class simple name and method).
internal fun cleanerWord(state: Thread.State, frames: Array<StackTraceElement>): String {
    val waiting = state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING
    if (waiting && frames.take(5).any { it.className == "java.lang.ref.ReferenceQueue" && it.methodName == "remove" }) return "idle"
    val frame = frames.firstOrNull { it.className != "java.lang.Object" && !it.className.startsWith("jdk.internal.") }
    val where = frame?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "?"
    return when (state) {
        Thread.State.RUNNABLE -> "busy:$where"
        Thread.State.BLOCKED -> "blocked:$where"
        Thread.State.TERMINATED -> "gone"
        else -> "waits:$where"
    }
}
