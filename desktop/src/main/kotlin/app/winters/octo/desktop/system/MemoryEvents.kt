package app.winters.octo.desktop.system

import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.SidePanel
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.settings.AppSettings
import java.lang.ref.WeakReference
import java.time.Clock
import java.util.EnumMap
import java.util.TreeMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

// How long a kind's limit counts its lines.
private const val LIMIT_WINDOW_NANOS = 10L * 60L * 1_000_000_000L

// The one thread event lines are written from, in the order they came.
private val EventWriter: Executor by lazy {
    Executors.newSingleThreadExecutor { task -> Thread(task, "Octo memory events").apply { isDaemon = true } }
}

// Lines in the memory log for what changes between its memory lines: event
// lines (`<time> event <kind> <detail>`) and look lines (`<time> look
// <fields>`). A kind writes at most `perWindow` lines in each 10 minutes;
// past that its lines are counted for the next memory line's
// `eventsDropped=`, and when its 10 minutes turn over the newest of them is
// written with "(latest)". Renderer changes and looks are never limited.
// Lines that come before the log is open wait, at most `waitingMax` of them
// (the oldest go first, counted), and follow once it is.
internal class MemoryEvents(
    private val writes: Executor = EventWriter,
    private val nanos: () -> Long = System::nanoTime,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val windowNanos: Long = LIMIT_WINDOW_NANOS,
    private val perWindow: Int = 10,
    private val waitingMax: Int = 64,
) {
    // One kind's lines in its current 10 minutes, and its newest line held back.
    private class Limit(var start: Long, var count: Int = 0, var latest: String? = null)

    private val limits = HashMap<String, Limit>()
    private val dropped = TreeMap<String, Int>()
    private val values = HashMap<Pair<String, String>, String>()
    private val waiting = ArrayDeque<Pair<String, String>>()
    private var log: MemoryLog? = null

    @Volatile private var lastLook: String? = null

    @Volatile private var render: () -> String = { "?" }

    // Opens the log: the lines that waited follow in order, and a file that
    // rolls over starts with the look and the renderers from `render`.
    fun attach(log: MemoryLog, render: () -> String) {
        this.render = render
        log.header = this::header
        synchronized(this) {
            this.log = log
            while (true) {
                val (_, line) = waiting.removeFirstOrNull() ?: break
                writes.execute { log.append(line) }
            }
        }
    }

    // A change of `kind`, written under its limit.
    fun note(kind: String, detail: String) {
        synchronized(this) {
            if (kind !in Unlimited) {
                val now = nanos()
                val limit = limits.getOrPut(kind) { Limit(now) }
                turnOver(kind, limit, now)
                if (limit.count >= perWindow) {
                    limit.latest = detail
                    dropped[kind] = (dropped[kind] ?: 0) + 1
                    return
                }
                limit.count++
            }
            emit(kind, "${nowText(clock)} event $kind $detail")
        }
    }

    // A state of `kind` for `key`, written as `detail` only when `value`
    // differs from the one before; the first is recorded and not written.
    fun noteChange(kind: String, key: String, detail: String, value: String = detail) {
        synchronized(this) {
            val before = values.put(kind to key, value)
            if (before != null && before != value) note(kind, detail)
        }
    }

    // Lets go of a state, so its next value is a first one again.
    fun forget(kind: String, key: String) {
        synchronized(this) { values.remove(kind to key) }
    }

    // The settings that shape the look, written when they change.
    fun look(fields: String) {
        synchronized(this) {
            if (fields == lastLook) return
            lastLook = fields
            emit("look", "${nowText(clock)} look $fields")
        }
    }

    // What was dropped since the last memory line: "0", or `kind:n` for each
    // kind, joined by commas; starts again from nothing. Turns over any kind
    // whose 10 minutes have passed, so its newest state is written.
    fun takeDropped(): String = synchronized(this) {
        val now = nanos()
        limits.forEach { (kind, limit) -> turnOver(kind, limit, now) }
        val text = if (dropped.isEmpty()) "0" else dropped.entries.joinToString(",") { "${it.key}:${it.value}" }
        dropped.clear()
        text
    }

    // Waits until every line given so far is written, at most 10 s.
    fun flush() {
        val done = CountDownLatch(1)
        writes.execute { done.countDown() }
        done.await(10, TimeUnit.SECONDS)
    }

    // The lines a file starts with after a rollover.
    private fun header(): List<String> {
        val time = nowText(clock)
        return listOfNotNull(lastLook?.let { "$time look $it" }, "$time render ${runCatching { render() }.getOrDefault("?")}")
    }

    private fun turnOver(kind: String, limit: Limit, now: Long) {
        if (now - limit.start < windowNanos) return
        limit.latest?.let { emit(kind, "${nowText(clock)} event $kind $it (latest)") }
        limit.start = now
        limit.count = 0
        limit.latest = null
    }

    // Called holding this object's lock, so lines go to the writer in order.
    private fun emit(kind: String, line: String) {
        val open = log
        if (open != null) {
            writes.execute { open.append(line) }
            return
        }
        if (waiting.size >= waitingMax) {
            val (oldest, _) = waiting.removeFirst()
            dropped[oldest] = (dropped[oldest] ?: 0) + 1
        }
        waiting.addLast(kind to line)
    }

    companion object {
        private val Unlimited = setOf("renderer")

        // The app's own.
        val app = MemoryEvents()
    }
}

// Each window's graphics API, as its callback and each memory line's read
// of the window see it: one compare for both, so a change is one `renderer`
// line whichever saw it first, and the window's `onApi` hears every new
// value (the first one too). Windows are held weakly; one that is gone
// reads as none.
internal class RenderApis(private val events: MemoryEvents) {
    enum class Which(val word: String) {
        Main("main"),
        Mini("mini"),
    }

    private class Entry(val window: WeakReference<Any>, val read: (Any) -> String?, val onApi: (String) -> Unit)

    private val windows = EnumMap<Which, Entry>(Which::class.java)
    private val apis = EnumMap<Which, String>(Which::class.java)

    // `read` gives the window's API now; it must not hold the window.
    fun <W : Any> register(which: Which, window: W, read: (W) -> String?, onApi: (String) -> Unit = {}) {
        @Suppress("UNCHECKED_CAST")
        val entry = Entry(WeakReference(window), { w -> read(w as W) }, onApi)
        synchronized(this) {
            windows[which] = entry
            apis.remove(which)
        }
    }

    fun unregister(which: Which, window: Any) {
        synchronized(this) {
            if (windows[which]?.window?.get() === window) {
                windows.remove(which)
                apis.remove(which)
            }
        }
    }

    // A window's API as one of its two readers saw it.
    fun seen(which: Which, api: String) {
        val (before, entry) = synchronized(this) {
            val entry = windows[which] ?: return
            apis.put(which, api) to entry
        }
        if (before == api) return
        entry.onApi(api)
        if (before != null) events.note("renderer", "${which.word} $before->$api")
    }

    // Reads every window's API; on the window's thread.
    fun poll() {
        val alive = synchronized(this) {
            windows.entries.toList().mapNotNull { (which, entry) ->
                val window = entry.window.get()
                if (window == null) {
                    windows.remove(which)
                    apis.remove(which)
                    null
                } else {
                    Triple(which, entry, window)
                }
            }
        }
        alive.forEach { (which, entry, window) -> runCatching { entry.read(window) }.getOrNull()?.let { seen(which, it) } }
    }

    // `DIRECT3D`, with `,mini:<api>` while the mini window is there; "?" for
    // one not read yet.
    fun text(): String = synchronized(this) {
        val main = apis[Which.Main] ?: "?"
        val mini = windows[Which.Mini]?.takeIf { it.window.get() != null }?.let { ",mini:${apis[Which.Mini] ?: "?"}" }.orEmpty()
        main + mini
    }

    companion object {
        // The app's own.
        val app = RenderApis(MemoryEvents.app)
    }
}

// Whether an API name is one of skiko's software ones.
internal fun isSoftwareApi(api: String): Boolean = api == "SOFTWARE_FAST" || api == "SOFTWARE_COMPAT"

// A page's kind for the log: its class's name, never what it holds.
internal fun pageKind(page: Page): String = page::class.simpleName ?: "?"

// The panel beside what shows: the full player's while it is open, else the
// window's side panel.
internal fun panelWord(full: Boolean, playerPanel: SidePanel?, sidePanel: SidePanel?): String =
    (if (full) playerPanel else sidePanel)?.key ?: "none"

// What the window shows, for a memory line; on the window's thread.
internal fun windowFacts(app: AppState, apis: RenderApis = RenderApis.app): WindowFacts {
    apis.poll()
    return WindowFacts(
        full = app.fullPlayer,
        page = pageKind(app.navigator.current.page),
        panel = panelWord(app.fullPlayer, app.playerPanel, app.sidePanel),
        render = apis.text(),
    )
}

// The screen a window is on: its size in the window system's units and its scale.
internal fun screenText(window: java.awt.Window): String? = runCatching {
    val config = window.graphicsConfiguration ?: return null
    val bounds = config.bounds
    "${bounds.width}x${bounds.height} scale=${config.defaultTransform.scaleX}"
}.getOrNull()

// The settings that shape the look, as a look line's fields: one word each.
internal fun lookFields(settings: AppSettings): String {
    val look = settings.appearance
    val system = settings.system
    return "ambience=${look.ambience.name} glow=${look.ambientGlow} washMoving=${look.wash.moving} art=${oneWord(look.animatedArt)} " +
        "sidePanel=${oneWord(settings.sidePanel ?: "none")} miniPlayer=${system.miniPlayerOpen} closeToTray=${system.closeToTray} " +
        "discord=${settings.discord.on} startInTray=${system.startInTray}"
}

private fun oneWord(text: String): String = text.trim().replace(Regex("\\s+"), "_").ifEmpty { "-" }

// `read` run on the window's thread, from any thread: null when that thread
// does not answer within `timeoutMs` or the read throws.
internal fun <T> readOnWindowThread(
    timeoutMs: Long = 2_000L,
    post: (Runnable) -> Unit = SwingUtilities::invokeLater,
    onWindowThread: () -> Boolean = SwingUtilities::isEventDispatchThread,
    read: () -> T,
): T? = runCatching {
    if (onWindowThread()) {
        read()
    } else {
        val answer = CompletableFuture<T?>()
        post(Runnable { answer.complete(runCatching { read() }.getOrNull()) })
        answer.get(timeoutMs, TimeUnit.MILLISECONDS)
    }
}.getOrNull()
