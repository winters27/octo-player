package app.winters.octo.diagnostics

import app.winters.octo.data.KeptServers
import app.winters.octo.diagnostics.crash.CollectorMarkers
import app.winters.octo.diagnostics.crash.CollectorPass
import app.winters.octo.diagnostics.crash.CollectorState
import app.winters.octo.diagnostics.crash.CollectorStateFile
import app.winters.octo.diagnostics.crash.CrashFacts
import app.winters.octo.diagnostics.crash.CrashPut
import app.winters.octo.diagnostics.crash.CrashReport
import app.winters.octo.diagnostics.crash.CrashReportStore
import app.winters.octo.diagnostics.crash.CrashReports
import app.winters.octo.diagnostics.crash.CrashRules
import app.winters.octo.diagnostics.crash.CrashSignature
import app.winters.octo.diagnostics.crash.CrashState
import app.winters.octo.diagnostics.crash.DeathEvidence
import app.winters.octo.diagnostics.crash.JvmCrashText
import app.winters.octo.diagnostics.crash.JvmFrame
import app.winters.octo.diagnostics.crash.PassEnd
import app.winters.octo.diagnostics.crash.PassItem
import app.winters.octo.diagnostics.crash.PoisonGuard
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val SOURCE_NOTES = "notes"
internal const val SOURCE_EXITS = "exits"
internal const val SOURCE_LAUNCHES = "launches"
private val SOURCES = listOf(SOURCE_NOTES, SOURCE_EXITS, SOURCE_LAUNCHES)

// A crash note with a frame in one of these classes was written by the
// collector's own work: the item it was working on killed the process.
private val COLLECTOR_CLASSES = listOf("CrashCollector", "CrashDetails", "TombstoneReader", "AnrTrace", "JvmCrashText")

private const val NOTELESS_WITHIN_MS = 10_000L
private const val SPAN_SLACK_MS = 999L
private const val UNKNOWN = "unknown"
private const val OWN_PACKAGE = "app.winters.octo"
private const val OUT_OF_MEMORY = "java.lang.OutOfMemoryError"
private const val ANDROID_12 = 31

// Everything the collector needs from the app, so a test can hand it fakes.
// `exits` reads Android's exit records (none before Android 11); `note` is
// the only way the collector says anything in the memory log.
class CollectorEnv(
    val logs: File,
    val clock: () -> Long,
    val processStartMs: Long,
    val sdk: Int,
    val installId: () -> String,
    val servers: suspend () -> KeptServers,
    val removed: () -> RemovedValues,
    val deviceName: () -> String,
    val model: () -> String,
    val appId: String,
    val switchOn: suspend () -> Boolean,
    val exits: (sinceMs: Long) -> List<ExitItem>,
    val thisSystem: String,
    val logLines: () -> List<String>,
    val holdMs: Long = 10_000L,
    val note: (CollectorEvent, Int) -> Unit = { _, _ -> },
)

private class StoreFailed(val key: String) : CancellationException("the report could not be stored")

// The launch loop: two or more foreground launches in a row that ended during
// launch, background launches neither counting nor breaking the run.
internal object LaunchLoop {
    class Verdict(val reports: List<List<LaunchEntry>>, val markPast: Long?)

    // `all` is every kept launch; the launch this process began is never
    // considered. A run needs, on Android 11 and later, at least one exit
    // record in its launches' spans and every one of them crash-like; on
    // Android 10, which keeps none, the launches' own record is the proof. A
    // run something already covers is no report. `markPast` is where the
    // launches mark moves: past every launch looked at, except a lone ended
    // launch at the end, which the next one may join.
    fun evaluate(
        all: List<LaunchEntry>,
        processStartMs: Long,
        after: Long,
        records: List<ExitRecord>,
        oomNotes: List<Long>,
        recordsAvailable: Boolean,
        covered: (from: Long, to: Long) -> Boolean,
    ): Verdict {
        val previous = CollectorPass.excludeRunning(all, processStartMs) { it.startedAt }
        val foreground = previous.filter { it.kind == KIND_FOREGROUND && it.startedAt > after }.sortedBy { it.startedAt }
        val runs = ArrayList<List<LaunchEntry>>()
        var open = ArrayList<LaunchEntry>()
        for (launch in foreground) {
            if (launch.endedDuringLaunch) {
                open.add(launch)
            } else {
                if (open.size >= 2) runs.add(open)
                open = ArrayList()
            }
        }
        val trailing = open
        if (trailing.size >= 2) runs.add(trailing)
        val reports = runs.filter { qualifies(it, all, records, oomNotes, recordsAvailable, covered) }
        val markPast = when {
            foreground.isEmpty() -> null
            trailing.size == 1 -> maxOf(after, trailing.first().startedAt - 1)
            else -> foreground.last().startedAt
        }
        return Verdict(reports, markPast)
    }

    private fun qualifies(
        run: List<LaunchEntry>,
        all: List<LaunchEntry>,
        records: List<ExitRecord>,
        oomNotes: List<Long>,
        recordsAvailable: Boolean,
        covered: (Long, Long) -> Boolean,
    ): Boolean {
        val spans = run.map { it.startedAt to LaunchSpans.end(all, it) }
        if (recordsAvailable) {
            val inSpans = records.filter { r -> spans.any { (from, to) -> r.timestamp >= from && r.timestamp < to } }
            if (inSpans.isEmpty() || !inSpans.all { ExitKinds.crashLike(it, oomNotes) }) return false
        }
        return !covered(run.first().startedAt, spans.last().second)
    }
}

@Serializable
private data class Span(val from: Long, val to: Long)

@Serializable
private data class SpanFile(val spans: Map<String, Span> = emptyMap())

private val spanJson = Json { ignoreUnknownKeys = true }

// The exact span of each held launch report, so a later start can check what
// covers it, however long after.
internal class HeldSpans(private val file: File) {
    fun read(): Map<String, Pair<Long, Long>> =
        runCatching { spanJson.decodeFromString(SpanFile.serializer(), file.readText(Charsets.UTF_8)) }.getOrDefault(SpanFile())
            .spans.mapValues { it.value.from to it.value.to }

    fun add(id: String, from: Long, to: Long): Boolean = write(read() + (id to (from to to)))

    fun keepOnly(ids: Set<String>): Boolean = write(read().filterKeys { it in ids })

    private fun write(map: Map<String, Pair<Long, Long>>): Boolean = try {
        writeWholeFile(file, spanJson.encodeToString(SpanFile.serializer(), SpanFile(map.mapValues { Span(it.value.first, it.value.second) })))
        true
    } catch (e: IOException) {
        false
    }
}

// What the notes and exit records say about a death in the middle of an item.
internal class AndroidDeathEvidence(
    notes: List<NoteFile>,
    private val exits: List<ExitRecord>,
    private val oomNotes: List<Long>,
) : DeathEvidence {
    // Each note's time and whether it has a frame in the collector's classes.
    private val marked: List<Pair<Long, Boolean>> = notes.map { n ->
        val text = runCatching { n.file.readText() }.getOrNull()
        n.at to (text?.let { JvmCrashText.parse(it)?.hasFrameIn(COLLECTOR_CLASSES) } == true)
    }

    override fun proofSince(markedAt: Long): Boolean = marked.any { (at, own) -> own && at > markedAt }

    override fun explainedBetween(markedAt: Long, until: Long): Boolean =
        marked.any { (at, own) -> !own && at in markedAt..until } ||
            exits.any { it.timestamp in markedAt..until && ExitKinds.explainsDeath(it, oomNotes) }
}

class CrashCollector(private val env: CollectorEnv, private val store: CrashReportStore) {
    private val markers = CollectorMarkers(File(env.logs, "collecting.json"))
    private val stateFile = CollectorStateFile(File(env.logs, "crash-collector.json"))
    private val pass = CollectorPass(markers, stateFile, env.clock)
    private val held = HeldSpans(File(env.logs, "launch-held.json"))
    private val single = Mutex()

    // What one run reads once, then uses.
    private class Run(
        val now: Long,
        val firstRunAt: Long,
        val kept: KeptServers,
        val installId: String,
        val notes: List<NoteFile>,
        val exits: List<ExitItem>,
        val oomNotes: List<Long>,
        val launches: List<LaunchEntry>,
        val needles: ScrubNeedles,
        val switchOn: Boolean,
        val logLines: List<String>,
    )

    // One run at a time. A failure while reading the inputs, or anything an
    // item did not catch, leaves one memory log word and changes nothing.
    suspend fun run() {
        single.withLock {
            try {
                runOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                env.note(CollectorEvent.RunFailed, 0)
            }
        }
    }

    private fun failed() = env.note(CollectorEvent.WriteFailed, 0)

    private suspend fun runOnce() {
        val now = env.clock()
        val stored = stateFile.read()
        var state = stored ?: CollectorState.firstRun(now, SOURCES)
        val kept = env.servers()
        val installId = env.installId()
        val notes = CrashNotes.list(env.logs)
        val exits = if (ExitKinds.recordsAvailable(env.sdk)) env.exits(0L) else emptyList()
        val oomNotes = CrashNotes.oomAts(env.logs)
        val launches = LaunchRecord(File(env.logs, LAUNCHES_FILE)).entries()
        val needles = needlesOf(kept.servers, env.appId, env.removed(), env.deviceName(), env.model())
        val run = Run(now, state.firstRunAt, kept, installId, notes, exits, oomNotes, launches, needles, env.switchOn(), env.logLines())
        if (stored == null && !stateFile.write(state)) return failed()

        val before = markers.read()
        val start = PoisonGuard.atStart(before, AndroidDeathEvidence(notes, exits.map { it.record }, oomNotes))
        if (start.map != before && !markers.write(start.map)) return failed()
        if (start.skip.isNotEmpty()) env.note(CollectorEvent.Skipped, start.skip.size)

        state = launchLoop(run, state) ?: return
        state = source(SOURCE_NOTES, state, notes.map { PassItem(it.file.name, it.at) }, start.skip) { collectNote(it, run) } ?: return
        val byKey = exits.associateBy { exitKey(it.record) }
        state = source(SOURCE_EXITS, state, exits.map { PassItem(exitKey(it.record), it.record.timestamp) }, start.skip) { item ->
            byKey[item.key]?.let { collectExit(it, run) }
        } ?: return
        settleHeld(run)
    }

    private fun exitKey(r: ExitRecord) = "exit:${r.pid}:${r.timestamp}"

    // Runs one source through the shared pass. A throw in an item is counted
    // by the pass and the run goes on; null ends the run.
    private fun source(name: String, state: CollectorState, items: List<PassItem>, skip: Set<String>, collect: (PassItem) -> Unit): CollectorState? =
        try {
            val (next, end) = pass.run(name, state, items, skip) { item ->
                try {
                    collect(item)
                } catch (e: StoreFailed) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    env.note(CollectorEvent.Threw, 1)
                    throw e
                }
            }
            if (end == PassEnd.WriteFailed) {
                failed()
                null
            } else {
                next
            }
        } catch (e: StoreFailed) {
            markers.clear(e.key)
            failed()
            null
        }

    private fun launchLoop(run: Run, state: CollectorState): CollectorState? {
        val after = state.after[SOURCE_LAUNCHES] ?: 0L
        val verdict = LaunchLoop.evaluate(
            run.launches,
            env.processStartMs,
            after,
            run.exits.map { it.record },
            run.oomNotes,
            ExitKinds.recordsAvailable(env.sdk),
        ) { from, to -> covers(from, to, run) }
        for (loop in verdict.reports) if (!storeHeldLaunch(loop, run)) return null
        val mark = verdict.markPast ?: return state
        if (mark <= after) return state
        val next = state.copy(after = state.after + (SOURCE_LAUNCHES to mark))
        if (!stateFile.write(next)) {
            failed()
            return null
        }
        return next
    }

    // The loop's report, `held` until the items have run: its span is saved
    // first, so a later start can still tell what covers it.
    private fun storeHeldLaunch(loop: List<LaunchEntry>, run: Run): Boolean {
        val first = loop.first()
        val last = loop.last()
        val key = "launch:${first.startedAt}"
        val version = first.version ?: UNKNOWN
        val build = first.build ?: UNKNOWN
        val words = "Octo closed during launch ${loop.size} times in a row. Last phase reached: ${last.phase}."
        val details = CrashDetails.text(version, build, env.thisSystem, words, run.launches, first, last, maxOf(last.lastAliveAt, last.startedAt), run.logLines, run.needles)
        val report = CrashReports.make(
            CrashFacts(
                platform = "android",
                os = null,
                kind = "launch",
                installId = run.installId,
                itemKey = key,
                appVersion = version,
                build = build,
                system = env.thisSystem,
                happenedAtMs = last.startedAt,
                signature = CrashSignature.hash("android", "launch", listOf(last.phase)),
                problem = "closes during launch",
                place = "",
                message = null,
                top = listOf("Closed during launch, last phase reached: ${last.phase}"),
                details = details,
            ),
            run.needles.config(),
        )
        val end = LaunchSpans.end(run.launches, last).let { if (it == Long.MAX_VALUE) run.now else it }
        held.add(report.id, first.startedAt, end)
        return when (store.put(report, CrashState.Held, run.kept.active, releaseAt = run.now + env.holdMs)) {
            is CrashPut.Stored -> {
                env.note(CollectorEvent.Held, 1)
                true
            }
            CrashPut.Duplicate -> true
            is CrashPut.Failed -> {
                failed()
                false
            }
        }
    }

    private fun stamp(text: String): Long = runCatching { Instant.parse(text).toEpochMilli() }.getOrDefault(-1L)

    // Whether a crash or freeze report is, or will be, made for the span: a
    // note written in it, a native crash or ANR record in it, or a stored
    // report that is not a launch report.
    private fun covers(from: Long, to: Long, run: Run): Boolean =
        run.notes.any { it.at >= from && it.at < to } ||
            run.exits.any { (ExitKinds.isNativeCrash(it.record) || ExitKinds.isAnr(it.record)) && it.record.timestamp >= from && it.record.timestamp < to } ||
            store.list().any { rec ->
                val at = stamp(rec.report.happenedAt)
                rec.report.kind != "launch" && at + SPAN_SLACK_MS >= from && at < to
            }

    // Every held launch report: dropped when something covers its saved span,
    // else released (kept or waiting by the keep rule). A held report found at
    // a later start goes the same way.
    private fun settleHeld(run: Run) {
        val spans = held.read()
        for (record in store.list().filter { it.state == CrashState.Held }) {
            val span = spans[record.report.id] ?: continue
            if (covers(span.first, span.second, run) && store.remove(record.report.id)) env.note(CollectorEvent.Dropped, 1)
        }
        val released = store.releaseHeld { rec ->
            CrashRules.stateAtCollection(serverFactsOf(run.kept.find(rec.serverId)), run.switchOn)
        }
        if (released.isNotEmpty()) env.note(CollectorEvent.Released, released.size)
        held.keepOnly(store.list().filter { it.state == CrashState.Held }.map { it.report.id }.toSet())
    }

    private fun put(facts: CrashFacts, key: String, run: Run) {
        val report: CrashReport = CrashReports.make(facts, run.needles.config())
        val state = CrashRules.stateAtCollection(serverFactsOf(run.kept.inUse), run.switchOn)
        when (store.put(report, state, run.kept.active)) {
            is CrashPut.Stored -> env.note(CollectorEvent.Stored, 1)
            CrashPut.Duplicate -> Unit
            is CrashPut.Failed -> throw StoreFailed(key)
        }
    }

    // A crash note: rebuilt from the note alone, with its own version, build
    // and system (an older note takes the version of the launch holding its
    // time). An unreadable note makes no report.
    private fun collectNote(item: PassItem, run: Run) {
        val text = File(env.logs, item.key).readText(Charsets.UTF_8)
        val note = JvmCrashText.parse(text) ?: return
        val summary = JvmCrashText.summarize("android", "crash", note) ?: return
        val at = note.header.atMs ?: item.at
        val launch = LaunchSpans.holding(run.launches, at)
        val version = note.header.version ?: launch?.version ?: UNKNOWN
        val build = note.header.build ?: launch?.build ?: UNKNOWN
        val system = note.header.system ?: env.thisSystem
        val problem = if (note.chain.last().className == OUT_OF_MEMORY) "runs out of memory" else summary.problem
        val details = CrashDetails.text(version, build, system, JvmCrashText.render(note), run.launches, launch, launch, at, run.logLines, run.needles)
        put(
            CrashFacts("android", null, "crash", run.installId, item.key, version, build, system, at, summary.signature, problem, summary.place, summary.placeShort, summary.message, summary.top, details),
            item.key,
            run,
        )
    }

    // An exit record: a native crash (the tombstone from Android 12, the
    // signal alone before), a freeze (any other record with a text trace), or
    // a crash with no note of ours inside its bounds. Everything else makes
    // no report.
    private fun collectExit(exit: ExitItem, run: Run) {
        val r = exit.record
        val key = exitKey(r)
        val launch = LaunchSpans.holding(run.launches, r.timestamp)
        val version = launch?.version ?: UNKNOWN
        val build = launch?.build ?: UNKNOWN
        val system = env.thisSystem
        fun details(text: String) = CrashDetails.text(version, build, system, text, run.launches, launch, launch, r.timestamp, run.logLines, run.needles)
        fun facts(kind: String, signature: String, problem: String, place: String, placeShort: String, message: String?, top: List<String>, text: String) =
            CrashFacts("android", null, kind, run.installId, key, version, build, system, r.timestamp, signature, problem, place, placeShort, message, top, details(text))
        when {
            ExitKinds.isNativeCrash(r) -> {
                val tomb = if (env.sdk >= ANDROID_12) exit.trace(TombstoneReader.MAX_BYTES)?.let(TombstoneReader::read) else null
                val signal = tomb?.signal ?: ExitKinds.signalName(r.status)
                val keyLines = tomb?.let(TombstoneReader::keyLines) ?: TombstoneReader.keyLinesFor(signal)
                val text = tomb?.let(TombstoneReader::render) ?: "Signal: $signal\nThe system kept no tombstone for this crash."
                val top = listOf(signal) + tomb?.frames.orEmpty().take(23).map(TombstoneReader::frameText)
                val message = tomb?.abortMessage?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
                put(
                    facts("native", CrashSignature.hash("android", "native", keyLines), signal, tomb?.let(TombstoneReader::place).orEmpty(), tomb?.let(TombstoneReader::placeShort).orEmpty(), message, top, text),
                    key,
                    run,
                )
            }
            ExitKinds.isCrash(r) -> {
                val oldest = run.notes.minOfOrNull { it.at }
                val noted = run.notes.any { abs(it.at - r.timestamp) <= NOTELESS_WITHIN_MS }
                if (noted || r.timestamp <= run.firstRunAt || (oldest != null && r.timestamp <= oldest)) return
                put(
                    facts(
                        "crash",
                        CrashSignature.hash("android", "crash", listOf("no-note")),
                        "closes unexpectedly",
                        "",
                        "",
                        null,
                        listOf("Octo closed unexpectedly"),
                        "The system recorded a crash with no note from Octo.\nExit status ${r.status}.",
                    ),
                    key,
                    run,
                )
            }
            else -> {
                val bytes = exit.trace(AnrTrace.TRACE_BYTES) ?: return
                val reading = AnrTrace.read(String(bytes, Charsets.UTF_8))
                if (reading.lines.isEmpty()) return
                val frames = reading.frames.map { JvmFrame.parse(it) }
                val own = frames.firstOrNull { it.className.startsWith(OWN_PACKAGE) } ?: frames.firstOrNull()
                val top = listOf("Octo stopped responding (${reading.subjectKind})") + reading.frames.take(23).map { "at $it" }
                put(
                    facts(
                        "freeze",
                        CrashSignature.hash("android", "freeze", AnrTrace.keyLines(reading)),
                        "freezes",
                        own?.let { "${JvmCrashText.typeName(it.className)}.${it.method}" }.orEmpty(),
                        own?.method.orEmpty(),
                        null,
                        top,
                        AnrTrace.render(reading),
                    ),
                    key,
                    run,
                )
            }
        }
    }
}
