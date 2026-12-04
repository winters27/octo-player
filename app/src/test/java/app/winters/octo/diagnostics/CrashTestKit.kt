package app.winters.octo.diagnostics

import app.winters.octo.data.KeptServers
import app.winters.octo.data.StoredServer
import app.winters.octo.diagnostics.crash.CollectorState
import app.winters.octo.diagnostics.crash.CollectorStateFile
import app.winters.octo.diagnostics.crash.CrashFacts
import app.winters.octo.diagnostics.crash.CrashReport
import app.winters.octo.diagnostics.crash.CrashReportStore
import app.winters.octo.diagnostics.crash.CrashReports
import app.winters.octo.diagnostics.crash.JvmCrashText
import java.io.ByteArrayInputStream
import java.io.File

internal const val T0 = 1_764_237_600_000L
internal const val HOUR = 3_600_000L
internal const val DAY = 86_400_000L
internal const val APP_ID = "app.winters.octo"
internal const val THIS_SYSTEM = "Android 16, Pixel 9"

// A kept server: Octo and signed in unless told otherwise.
internal fun octoServer(
    id: String = "s1",
    octo: Boolean = true,
    signedIn: Boolean = true,
    url: String = "https://music.example.com",
    user: String = "winters",
    label: String = "Home",
) = StoredServer(
    serverUrl = url,
    username = user,
    passwordSealed = if (signedIn) "sealed" else "",
    serverType = if (octo) "Octo" else "navidrome",
    isOcto = octo,
    id = id,
    label = label,
)

internal fun kept(vararg servers: StoredServer, active: String? = servers.firstOrNull()?.id) = KeptServers(servers.toList(), active)

// An error whose frames are the given methods of one app class.
internal fun errorWith(message: String = "boom", vararg methods: String, cls: String = "app.winters.octo.player.Engine"): Throwable =
    IllegalStateException(message).apply {
        stackTrace = methods.ifEmpty { arrayOf("start", "run") }
            .mapIndexed { i, m -> StackTraceElement(cls, m, "Engine.kt", 10 + i) }
            .toTypedArray()
    }

internal fun noteText(
    at: Long,
    error: Throwable = errorWith(),
    version: String = "1.13.0",
    build: String = "113",
    system: String = THIS_SYSTEM,
    thread: String = "main",
): String = JvmCrashText.note(localTime(at), thread, at, version, build, system, error)

// Writes the note the way the crash handler does and answers its file.
internal fun writeNote(logs: File, at: Long, error: Throwable = errorWith(), version: String = "1.13.0", build: String = "113", system: String = THIS_SYSTEM): File =
    checkNotNull(CrashNotes.write(logs, at, noteText(at, error, version, build, system).toByteArray(Charsets.UTF_8)))

// One kept launch: when it started, how far it got, and its kind.
internal data class Step(
    val startedAt: Long,
    val phase: String = PHASE_INIT,
    val kind: String = KIND_FOREGROUND,
    val version: String? = "1.13.0",
    val build: String? = "113",
)

// Writes the launch record the way successive starts leave it.
internal fun writeLaunches(logs: File, vararg steps: Step) {
    logs.mkdirs()
    steps.forEach { step ->
        val record = LaunchRecord(File(logs, LAUNCHES_FILE)) { step.startedAt }
        record.begin(localTime(step.startedAt), step.kind, step.version, step.build)
        if (step.phase != PHASE_INIT) record.phase(step.phase)
    }
}

internal fun exitOf(reason: Int, at: Long, pid: Int = 1000, status: Int = 0, importance: Int = 100, trace: ByteArray? = null): ExitItem =
    ExitItem(ExitRecord(reason, status, importance, at, null, pid)) { trace?.let { ByteArrayInputStream(it) } }

internal const val EXIT_CRASH = 4
internal const val EXIT_NATIVE = 5
internal const val EXIT_ANR = 6

// A report made the way the collector makes one, for the tests that store one by hand.
internal fun reportOf(
    kind: String,
    key: String,
    at: Long,
    signature: String = "0123456789abcdef",
    installId: String = "install-1",
    top: List<String> = listOf("line"),
): CrashReport =
    CrashReports.make(
        CrashFacts(
            platform = "android",
            os = null,
            kind = kind,
            installId = installId,
            itemKey = key,
            appVersion = "1.13.0",
            build = "113",
            system = THIS_SYSTEM,
            happenedAtMs = at,
            signature = signature,
            problem = if (kind == "launch") "closes during launch" else "IllegalStateException",
            place = "Engine.start",
            message = null,
            top = top,
            details = "Octo 1.13.0 (113)\n",
        ),
        ScrubNeedles(emptyList(), emptyList(), APP_ID).config(),
    )

// The collector over a folder, with a clock, servers, exit records and a
// switch the test sets, and every memory log word it says kept.
internal class CollectorRig(val logs: File) {
    var now = T0
    var processStart = T0
    var servers: KeptServers = kept(octoServer())
    var switchOn = true
    var exitsOf: (Long) -> List<ExitItem> = { emptyList() }
    val said = mutableListOf<Pair<CollectorEvent, Int>>()
    var sdk = 35

    fun env() = CollectorEnv(
        logs = logs,
        clock = { now },
        processStartMs = processStart,
        sdk = sdk,
        installId = { "install-1" },
        servers = { servers },
        removed = { RemovedValues(emptyList(), emptyList()) },
        deviceName = { "Pixel 9" },
        model = { "Pixel 9" },
        appId = APP_ID,
        switchOn = { switchOn },
        exits = exitsOf,
        thisSystem = THIS_SYSTEM,
        logLines = { emptyList() },
        note = { event, count -> said += event to count },
    )

    fun store(): CrashReportStore = CrashReportStore.at(logs) { now }

    fun run() = kotlinx.coroutines.runBlocking { CrashCollector(env(), store()).run() }

    fun count(event: CollectorEvent) = said.filter { it.first == event }.sumOf { it.second }

    // How many times a word was said; the failure words carry n=0.
    fun times(event: CollectorEvent) = said.count { it.first == event }

    fun state(): CollectorState? = CollectorStateFile(File(logs, "crash-collector.json")).read()

    // A collector state with the first run at `firstRunAt` and every source scanned from seven days before it.
    fun seedState(firstRunAt: Long) {
        logs.mkdirs()
        CollectorStateFile(File(logs, "crash-collector.json")).write(CollectorState.firstRun(firstRunAt, listOf("notes", "exits", "launches")))
    }
}

// Protobuf bytes of AOSP's tombstone.proto, by field number.
internal object Proto {
    fun varint(value: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
        return out.toByteArray()
    }

    private fun tag(number: Int, wire: Int) = varint(((number shl 3) or wire).toLong())

    fun num(number: Int, value: Long) = tag(number, 0) + varint(value)

    fun bytes(number: Int, body: ByteArray) = tag(number, 2) + varint(body.size.toLong()) + body

    fun str(number: Int, text: String) = bytes(number, text.toByteArray(Charsets.UTF_8))

    fun msg(number: Int, vararg parts: ByteArray) = bytes(number, parts.fold(ByteArray(0)) { a, b -> a + b })

    // A fixed 64-bit and a fixed 32-bit field, which the reader skips.
    fun fixed64(number: Int) = tag(number, 1) + ByteArray(8)

    fun fixed32(number: Int) = tag(number, 5) + ByteArray(4)

    fun frame(relPc: Long, function: String?, offset: Long, file: String): ByteArray =
        listOfNotNull(num(1, relPc), function?.let { str(4, it) }, num(5, offset), str(6, file)).fold(ByteArray(0)) { a, b -> a + b }
}

internal const val LIBC = "/apex/com.android.runtime/lib64/bionic/libc.so"
internal const val LIBAUDIO = "/data/app/~~xyz/app.winters.octo-abc/lib/arm64/libaudio.so"

// A SIGABRT in the render thread: libc's abort first, then the app's library.
internal fun tombstoneSample(extraFrames: Int = 0, causes: Int = 1, threadFirst: Boolean = false): ByteArray {
    val frames = buildList {
        add(Proto.msg(4, Proto.frame(0x1234, "abort", 12, LIBC)))
        add(Proto.msg(4, Proto.frame(0x5678, "AudioEngine::render(float*)", 0x40, LIBAUDIO)))
        repeat(extraFrames) { add(Proto.msg(4, Proto.frame(it.toLong(), "extra$it", 1, LIBAUDIO))) }
    }
    val inner = listOf(Proto.num(1, 100), Proto.str(2, "RenderThread")) + frames
    val thread = Proto.msg(16, Proto.num(1, 100), Proto.msg(2, *inner.toTypedArray()))
    val signal = Proto.msg(10, Proto.num(1, 6), Proto.str(2, "SIGABRT"), Proto.str(4, "SI_TKILL"))
    val abort = Proto.str(14, "Fatal signal 6 (SIGABRT), code -1 in tid 4242 at 0x7f12ab34cd (RenderThread)")
    val cause = (1..causes).map { Proto.msg(15, Proto.str(1, "cause $it")) }
    val rest = listOf(Proto.num(6, 100), signal, abort) + cause
    val parts = if (threadFirst) listOf(thread, Proto.fixed64(40), Proto.fixed32(41)) + rest else rest + thread
    return parts.fold(ByteArray(0)) { a, b -> a + b }
}

// An ANR trace whose main thread waits in the app.
internal val ANR_TRACE = """
    ----- pid 4321 at 2026-12-03 10:00:00 -----
    Subject: Input dispatching timed out (ActivityRecord{abc u0 app.winters.octo/.MainActivity t12} does not have a focused window)

    "main" prio=5 tid=1 Waiting
      | group="main" sCount=1
      at java.lang.Object.wait(Native method)
      - waiting on <0x0abc> (a java.lang.Object)
      at app.winters.octo.sync.Waiter.block(Waiter.kt:12)
      at app.winters.octo.MainActivity.onResume(MainActivity.kt:40)

    "Binder:1_1" prio=5 tid=5 Native
      at android.os.BinderProxy.transact(Native method)
""".trimIndent()
