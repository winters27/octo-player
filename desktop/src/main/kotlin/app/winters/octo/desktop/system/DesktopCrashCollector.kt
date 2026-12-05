package app.winters.octo.desktop.system

import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.diagnostics.DetailsHeading
import app.winters.octo.diagnostics.DetailsScrub
import app.winters.octo.diagnostics.ScrubNeedles
import app.winters.octo.diagnostics.crash.CollectorMarkers
import app.winters.octo.diagnostics.crash.CollectorPass
import app.winters.octo.diagnostics.crash.CollectorState
import app.winters.octo.diagnostics.crash.CollectorStateFile
import app.winters.octo.diagnostics.crash.CrashFacts
import app.winters.octo.diagnostics.crash.CrashPut
import app.winters.octo.diagnostics.crash.CrashReportStore
import app.winters.octo.diagnostics.crash.CrashReports
import app.winters.octo.diagnostics.crash.CrashRules
import app.winters.octo.diagnostics.crash.CrashSignature
import app.winters.octo.diagnostics.crash.DeathEvidence
import app.winters.octo.diagnostics.crash.JvmCrashText
import app.winters.octo.diagnostics.crash.JvmFrame
import app.winters.octo.diagnostics.crash.JvmNote
import app.winters.octo.diagnostics.crash.PassEnd
import app.winters.octo.diagnostics.crash.PassItem
import app.winters.octo.diagnostics.crash.PoisonGuard
import app.winters.octo.diagnostics.crash.ServerFacts
import kotlinx.coroutines.CancellationException
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs

private class StoreFailed(val key: String, why: String) : CancellationException(why)

class CollectorRun(val stored: Int, val ended: PassEnd?)

// The `os` word the server accepts.
private fun wireOs(os: DesktopOs): String = when (os) {
    DesktopOs.Windows -> "windows"
    DesktopOs.Mac -> "mac"
    DesktopOs.Linux -> "linux"
}

class DesktopCrashCollector(
    private val logs: File,
    private val store: CrashReportStore,
    private val clock: () -> Long,
    private val processStartMs: Long,
    private val installId: () -> String,
    private val serverId: () -> String?,
    private val facts: (String) -> ServerFacts?,
    private val switchOn: () -> Boolean,
    private val needles: () -> ScrubNeedles,
    private val os: DesktopOs,
    private val hsErrFolders: () -> List<File>,
    private val memory: MemoryLog = MemoryLog(logs),
    private val owner: (File) -> Boolean = ::ownedByUser,
) {
    private val notes = File(logs, CrashNote.FOLDER)
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val lock = Any()
    private var running = false
    private var poisonedChecked = false
    private var skipKeys: Set<String> = emptySet()

    companion object {
        val SOURCES = listOf("jvm", "engine", "hsErr")
        const val FOLD_MS = 10_000L
        const val ENGINE_PREFIX = "engine-panic-"
        const val INTERNAL = "app.winters.octo.audio.InternalException"
        private val COLLECTOR_CLASSES = setOf("DesktopCrashCollector", "HsErrScan", "EngineFrames", "JvmCrashText")
    }

    // Single flight: a caller that arrives while a run is going gets null.
    fun run(): CollectorRun? {
        synchronized(lock) {
            if (running) return null
            running = true
        }
        try {
            return runOnce()
        } finally {
            synchronized(lock) { running = false }
        }
    }

    private fun runOnce(): CollectorRun {
        val now = clock()
        notes.mkdirs()
        adoptStaleParts()
        val markers = CollectorMarkers(File(logs, "collecting.json"))
        val stateFile = CollectorStateFile(File(logs, "crash-collector.json"))
        val pass = CollectorPass(markers, stateFile, clock)
        if (!poisonedChecked) {
            val evidence = object : DeathEvidence {
                override fun proofSince(markedAt: Long): Boolean =
                    jvmNotes().any { (n, f) -> n.kind == NoteKind.Crash && n.atMs >= markedAt && hasCollectorFrame(f) }

                override fun explainedBetween(markedAt: Long, until: Long): Boolean =
                    jvmNotes().any { it.first.atMs in markedAt..until }
            }
            val start = PoisonGuard.atStart(markers.read(), evidence)
            markers.write(start.map)
            skipKeys = start.skip
            poisonedChecked = true
        }
        var state = stateFile.read() ?: CollectorState.firstRun(now, SOURCES)
        var stored = 0
        try {
            val jvm = jvmNotes().map { (name, file) -> PassItem(file.name, name.atMs) to file }
            val a = pass.run("jvm", state, jvm.map { it.first }, skipKeys) { item ->
                storeJvm(jvm.first { it.first.key == item.key }.second, item.key)
                stored++
            }
            state = a.first
            if (a.second == PassEnd.WriteFailed) return CollectorRun(stored, a.second)
            val eng = engineNotes().map { f -> PassItem(f.name, engineAt(f.name)) to f }
            val b = pass.run("engine", state, eng.map { it.first }, skipKeys) { item ->
                storeEngine(eng.first { it.first.key == item.key }.second, item.key)
                stored++
            }
            pruneEngineNotes()
            state = b.first
            if (b.second == PassEnd.WriteFailed) return CollectorRun(stored, b.second)
            val hs = HsErrScan.scan(hsErrFolders(), state.after["hsErr"] ?: 0L, now, owner)
            val hsItems = hs.map { h -> PassItem("hserr-${h.file?.name}-${h.timeMs}", h.timeMs) to h }
            val c = pass.run("hsErr", state, hsItems.map { it.first }, skipKeys) { item ->
                storeHsErr(hsItems.first { it.first.key == item.key }.second, item.key)
                stored++
            }
            return CollectorRun(stored, c.second)
        } catch (e: StoreFailed) {
            markers.clear(e.key)
            return CollectorRun(stored, PassEnd.WriteFailed)
        }
    }

    // A `.part` older than this process was left by one that died mid-write:
    // a complete one is renamed and collected, a truncated one is removed. A
    // newer one is being written by this process and is left alone.
    private fun adoptStaleParts() {
        notes.listFiles { f -> f.name.endsWith(".part") && f.lastModified() < processStartMs }.orEmpty().forEach { part ->
            val name = part.name.removeSuffix(".part")
            val complete = runCatching {
                val text = part.readText(Charsets.UTF_8)
                if (name.startsWith(ENGINE_PREFIX)) {
                    text.startsWith("OCTO-ENGINE-PANIC 1") && "\nbacktrace:\n" in text && text.substringAfter("\nbacktrace:\n").isNotBlank()
                } else {
                    NoteName.parse(name) != null && JvmCrashText.parse(text) != null
                }
            }.getOrDefault(false)
            val target = File(notes, name)
            if (complete && !target.exists() && runCatching { part.renameTo(target) }.getOrDefault(false)) return@forEach
            runCatching { part.delete() }
        }
    }

    private fun jvmNotes(): List<Pair<NoteName, File>> =
        notes.listFiles().orEmpty().mapNotNull { f -> NoteName.parse(f.name)?.let { it to f } }.sortedBy { it.first.atMs }

    private fun engineNotes(): List<File> =
        notes.listFiles { f -> f.name.startsWith(ENGINE_PREFIX) && f.name.endsWith(".txt") }.orEmpty().sortedBy { engineAt(it.name) }

    private fun pruneEngineNotes() {
        val list = engineNotes()
        if (list.size <= CrashNote.KEPT_PER_KIND) return
        list.take(list.size - CrashNote.KEPT_PER_KIND).forEach { runCatching { it.delete() } }
    }

    private fun hasCollectorFrame(file: File): Boolean = runCatching {
        val note = JvmCrashText.parse(file.readText(Charsets.UTF_8)) ?: return@runCatching false
        note.resolved().any { frames ->
            frames.any { raw ->
                val cls = JvmFrame.parse(raw).className
                cls.startsWith("app.winters.octo.desktop.system.") && COLLECTOR_CLASSES.any { it in cls }
            }
        }
    }.getOrDefault(false)

    private fun engineAt(name: String): Long = name.removePrefix(ENGINE_PREFIX).substringBefore('-').toLongOrNull() ?: 0L

    private fun innermost(file: File): String? =
        runCatching { JvmCrashText.parse(file.readText(Charsets.UTF_8))?.blocks?.lastOrNull()?.className }.getOrNull()

    private fun put(itemKey: String, facts: CrashFacts) {
        val server = serverId()
        val state = CrashRules.stateAtCollection(server?.let(this.facts), switchOn())
        val report = CrashReports.make(facts, needles().config())
        val result = store.put(report, state, server)
        if (result is CrashPut.Failed) throw StoreFailed(itemKey, result.reason)
    }

    private fun storeJvm(file: File, markerKey: String) {
        val name = NoteName.parse(file.name) ?: return
        val note = JvmCrashText.parse(file.readText(Charsets.UTF_8)) ?: return
        if (innermost(file) == INTERNAL && engineNotes().any { abs(engineAt(it.name) - name.atMs) <= FOLD_MS }) return
        val summary = JvmCrashText.summarize("desktop", name.kind.word, note) ?: return
        val freeze = name.kind == NoteKind.Freeze
        val signature = if (freeze) freezeSignature(note) else summary.signature
        val details = jvmDetails(note, name)
        put(
            markerKey,
            CrashFacts(
                platform = "desktop", os = wireOs(os), kind = name.kind.word, installId = installId(), itemKey = "jvm:${file.name}",
                appVersion = versionOf(note), build = buildOf(note), system = systemOf(note), happenedAtMs = name.atMs,
                signature = signature, problem = if (freeze) "freezes" else summary.problem,
                place = summary.place, placeShort = summary.placeShort, message = summary.message, top = summary.top, details = details,
            ),
        )
    }

    // A freeze's own hash: the first five event-thread frames inside
    // app.winters.octo, folded; with none, its first five.
    internal fun freezeSignature(note: JvmNote): String {
        val frames = note.resolved().last()
        val own = frames.filter { JvmFrame.parse(it).className.startsWith("app.winters.octo") }.ifEmpty { frames }
        val keys = own.take(5).map { raw -> JvmFrame.parse(raw).let { CrashSignature.frameKey(it.className, it.method) } }
        return CrashSignature.hash("desktop", "freeze", keys)
    }

    private fun storeEngine(file: File, markerKey: String) {
        val text = file.readText(Charsets.UTF_8)
        val headLines = text.substringBefore("backtrace:\n").lines().drop(1)
        val head = headLines.mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        val backtrace = text.substringAfter("backtrace:\n", "")
        val atMs = head["at_ms"]?.toLongOrNull() ?: engineAt(file.name)
        val location = EngineFrames.location(head["location"].orEmpty())
        val own = EngineFrames.own(backtrace)
        val signature = CrashSignature.hash("desktop", "panic", listOf(location) + own.take(5))
        val zone = runCatching { ZoneId.of(head["zone"]) }.getOrDefault(ZoneId.systemDefault())
        val startMs = head["process_start_ms"]?.toLongOrNull() ?: processStartMs
        val folded = jvmNotes().filter { (n, f) -> abs(n.atMs - atMs) <= FOLD_MS && innermost(f) == INTERNAL }
            .joinToString("\n") { (_, f) -> JvmCrashText.parse(f.readText(Charsets.UTF_8))?.let(JvmCrashText::render).orEmpty() }
        val body = buildString {
            append(text.substringBefore("backtrace:\n"))
            append("backtrace:\n").append(backtrace)
            if (folded.isNotEmpty()) append("\nRelated error on the Java side:\n").append(folded)
        }
        val noteStamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(atMs), zone).format(stamp)
        val startStamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(startMs), zone).format(stamp)
        put(
            markerKey,
            CrashFacts(
                platform = "desktop", os = wireOs(os), kind = "panic", installId = installId(), itemKey = "engine:${file.name}",
                appVersion = head["version"].orEmpty(), build = head["build"].orEmpty(), system = head["os"].orEmpty(), happenedAtMs = atMs,
                signature = signature, problem = "panic", place = EngineFrames.place(location, own), message = head["message"]?.takeIf { it.isNotBlank() },
                top = own.ifEmpty { listOf(location) }.take(CrashReports.TOP_LINES),
                details = detailsText(head["version"].orEmpty(), head["build"].orEmpty(), head["os"].orEmpty(), startStamp, noteStamp, body),
            ),
        )
    }

    private fun storeHsErr(h: HsErr, markerKey: String) {
        val signature = CrashSignature.hash("desktop", "native", HsErrScan.keyLines(h))
        val startStamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(h.timeMs - h.elapsedSeconds * 1000), ZoneId.systemDefault()).format(stamp)
        val noteStamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(h.timeMs), ZoneId.systemDefault()).format(stamp)
        val body = buildString {
            appendLine(h.signal)
            h.problematic.forEach(::appendLine)
            appendLine(h.jre)
            appendLine("Native frames:")
            h.native.forEach(::appendLine)
            appendLine("Java frames:")
            h.java.forEach(::appendLine)
        }
        val place = h.problematic.getOrNull(1)?.let { Regex("""\[([^\]+]+)""").find(it)?.groupValues?.get(1) } ?: h.problematic.firstOrNull().orEmpty()
        val problem = h.signal.split(' ').firstOrNull { it.startsWith("SIG") || it.startsWith("EXCEPTION_") }?.trimEnd(',', '(') ?: "native crash"
        put(
            markerKey,
            CrashFacts(
                platform = "desktop", os = wireOs(os), kind = "native", installId = installId(), itemKey = "hserr:${h.file?.name}:${h.timeMs}",
                appVersion = h.version.ifBlank { "unknown" }, build = h.build.ifBlank { "0" }, system = h.jre, happenedAtMs = h.timeMs,
                signature = signature, problem = problem, place = place, message = null,
                top = (h.native + h.java).take(CrashReports.TOP_LINES).map { it.trim() },
                details = detailsText(h.version, h.build, h.jre, startStamp, noteStamp, body),
            ),
        )
        h.file?.let { runCatching { it.delete() } }
    }

    // A JVM note's `time=` is local and `at=` is epoch: their difference is the
    // zone's offset at that moment, which puts the process start into the same
    // local form for the memory log's window.
    private fun jvmDetails(note: JvmNote, name: NoteName): String {
        val time = note.header.time ?: LocalDateTime.ofInstant(Instant.ofEpochMilli(name.atMs), ZoneId.systemDefault()).format(stamp)
        val local = runCatching { LocalDateTime.parse(time, stamp).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrDefault(name.atMs)
        val startStamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(name.startMs + (local - name.atMs)), ZoneOffset.UTC).format(stamp)
        return detailsText(versionOf(note), buildOf(note), systemOf(note), startStamp, time, JvmCrashText.render(note))
    }

    // A note whose header lacks a field falls back to what CrashNote writes for it
    // on this machine.
    private fun versionOf(note: JvmNote): String = note.header.version ?: "unknown"

    private fun buildOf(note: JvmNote): String = note.header.build ?: "0"

    private fun systemOf(note: JvmNote): String = note.header.system
        ?: "${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")} java ${System.getProperty("java.version")}"

    private fun detailsText(version: String, build: String, system: String, startStamp: String, noteStamp: String, crash: String): String {
        val raw = buildString {
            appendLine(DetailsHeading.OctoDesktop.line)
            appendLine("Version: $version ($build)")
            appendLine("System: $system")
            appendLine("Process start: $startStamp")
            appendLine("Happened: $noteStamp")
            appendLine()
            appendLine(DetailsHeading.Crash.line)
            appendLine(crash.trimEnd())
            appendLine()
            appendLine(DetailsHeading.MemoryLog.line)
            memory.lines(startStamp, noteStamp).forEach(::appendLine)
        }
        return DetailsScrub.text(raw, needles())
    }
}

// The engine panic's location and own frames from its short backtrace.
object EngineFrames {
    private val HASH = Regex("""::h[0-9a-f]{16}$""")
    private val BRACKET_HASH = Regex("""\[[0-9a-f]{4,16}]""")
    private val REGISTRY = Regex(""".*/registry/src/[^/]+/([A-Za-z0-9_.-]+?)-\d+\.\d+[0-9A-Za-z.+-]*/(src/.*)""")
    private val RUSTC = Regex(""".*/rustc/[0-9a-f]+/library/([A-Za-z0-9_]+)/(src/.*)""")
    private val FRAME = Regex("""^\s*\d+:\s+(.*)$""")

    // The report's place: the first own frame, else the location's file name.
    fun place(location: String, own: List<String>): String = own.firstOrNull() ?: location.substringAfterLast('/')

    // The location without its line and column; a cargo registry path cut to
    // `<crate>/src/<file>.rs` with the version removed; forward slashes.
    fun location(raw: String): String {
        val path = raw.substringBeforeLast(':').substringBeforeLast(':').replace('\\', '/')
        REGISTRY.matchEntire(path)?.let { return "${it.groupValues[1]}/${it.groupValues[2]}" }
        RUSTC.matchEntire(path)?.let { return "${it.groupValues[1]}/${it.groupValues[2]}" }
        return path.substringAfter("audio-engine/", path)
    }

    // The rendered own frames, in order, after the first
    // `__rust_end_short_backtrace` frame, else after the first
    // `core::panicking::` or `std::panicking::` frame.
    fun own(backtrace: String): List<String> {
        val frames = backtrace.lines().mapNotNull { FRAME.matchEntire(it)?.groupValues?.get(1)?.trim() }
        var anchor = frames.indexOfFirst { "__rust_end_short_backtrace" in it }
        if (anchor < 0) anchor = frames.indexOfFirst { it.startsWith("core::panicking::") || it.startsWith("std::panicking::") }
        val after = if (anchor >= 0) frames.drop(anchor + 1) else frames
        return after.mapNotNull(::render)
    }

    // `octo_audio::a::b::f` is `b.f`; `<...::T>::m`, `<...::T as X>::m` and
    // `<X as ...::P>::m` are `T.m` or `X.m`; a frame outside the crate is null.
    internal fun render(frame: String): String? {
        val cleaned = HASH.replace(BRACKET_HASH.replace(frame, ""), "")
        if (cleaned.startsWith("octo_audio::panic_note::")) return null
        val stripped = dropGenerics(cleaned).replace(Regex("""::\{closure#\d+}"""), "")
        if (stripped.startsWith("octo_audio::")) {
            val parts = stripped.split("::")
            return if (parts.size >= 2) "${parts[parts.size - 2]}.${parts.last()}" else null
        }
        if (stripped.startsWith("<")) {
            val close = matching(stripped, 0)
            if (close < 0) return null
            val sides = splitAs(stripped.substring(1, close))
            val method = stripped.substring(close + 1).removePrefix("::").substringAfterLast("::")
            val chosen = sides.firstOrNull { it.startsWith("octo_audio::") } ?: return null
            return "${chosen.substringAfterLast("::")}.$method"
        }
        return null
    }

    // Removes every `::<...>` list at depth 0 of the path.
    private fun dropGenerics(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s.startsWith("::<", i)) {
                var d = 0
                var j = i + 2
                while (j < s.length) {
                    if (s[j] == '<') d++ else if (s[j] == '>') {
                        d--
                        if (d == 0) break
                    }
                    j++
                }
                i = j + 1
                continue
            }
            out.append(s[i])
            i++
        }
        return out.toString()
    }

    private fun matching(s: String, open: Int): Int {
        var d = 0
        for (i in open until s.length) {
            if (s[i] == '<') d++ else if (s[i] == '>') {
                d--
                if (d == 0) return i
            }
        }
        return -1
    }

    // Splits the text inside the outer brackets at depth 0 on " as ".
    private fun splitAs(inner: String): List<String> {
        var d = 0
        for (i in inner.indices) {
            if (inner[i] == '<') d++ else if (inner[i] == '>') d--
            if (d == 0 && inner.startsWith(" as ", i)) return listOf(inner.substring(0, i), inner.substring(i + 4))
        }
        return listOf(inner)
    }
}
