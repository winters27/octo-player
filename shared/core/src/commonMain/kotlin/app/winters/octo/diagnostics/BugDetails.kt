package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.crash.NeedleCandidates
import app.winters.octo.diagnostics.crash.Needles

// One launch as the launch record keeps it. The time comes in already
// formatted (yyyy-MM-dd'T'HH:mm:ss, local time); nothing here formats or
// parses a time.
data class LaunchFacts(
    val time: String,
    val kind: String,
    val phase: String,
    val minutes: Long,
    val footprintMb: Long?,
    val current: Boolean,
)

// How many exits of one kind the system reported on one side, front or back.
data class ExitCount(val side: String, val kind: String, val count: Int)

// The known values the scrub replaces in the memory log and the crash text:
// server hosts and labels, user names, device and computer names, and the
// app's package name, whose dot-separated parts are never replaced. `folders`
// are the device's own folders (home, temp, install, kept songs), path
// prefixes and never known values. `model` and `osReleaseId` feed the filter
// in Needles.from.
data class ScrubNeedles(
    val servers: List<String>,
    val users: List<String>,
    val packageName: String,
    val folders: List<String> = emptyList(),
    val devices: List<String> = emptyList(),
    val computers: List<String> = emptyList(),
    val model: String = "",
    val osReleaseId: String? = null,
) {
    // The filtered values, each `server:<value>` or `user:<value>`.
    val entries: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val parts = packageName.split('.').filter { it.isNotEmpty() }
        Needles.from(NeedleCandidates(servers, users, devices, computers), model, osReleaseId)
            .filterNot { entry -> parts.any { Needles.asciiEquals(it, Needles.valueOf(entry)) } }
    }

    fun config(): ScrubConfig = ScrubConfig(needles = entries, folders = folders, headings = DetailsHeading.lines)
}

// The report's sections after its first lines. A section left out is not
// written at all, its heading included.
enum class BugDetailsSection { UpTime, MemoryNow, Settings, Launches, Exits, MemoryLog, Crash }

// Everything a bug report is made from. A null value is one that was not
// read; a section whose part was not read in time is left out.
data class BugDetailsInput(
    val version: String?,
    val build: String?,
    val system: String?,
    val upMinutes: Long?,
    val memoryNow: List<Pair<String, String?>>,
    val settings: List<Pair<String, String?>>,
    val launches: List<LaunchFacts>,
    val exits: List<ExitCount>,
    val logLines: List<String>,
    val crash: String?,
    val needles: ScrubNeedles,
    val leftOut: Set<BugDetailsSection> = emptySet(),
)

// The text of "Details for a bug report", the same on both phones.
object BugDetails {
    val SETTINGS_NAMES: List<String> = listOf(
        "between songs",
        "crossfade seconds",
        "smart automix",
        "skip silence",
        "stream quality",
        "song cache",
        "downloads on Wi-Fi only",
        "animated art",
        "sound shaping",
        "theme",
        "server signed in",
        "family",
        "library songs",
        "downloads",
        "saved songs",
    )

    val EXIT_KINDS: List<String> = listOf(
        "normal",
        "abnormal",
        "watchdog",
        "memory limit",
        "memory pressure",
        "locked file",
        "bad access",
        "illegal instruction",
        "CPU limit",
        "background task timeout",
    )

    const val LAUNCHES_KEPT = 10
    const val LOG_LINES_KEPT = 200
    const val CRASH_CAP_BYTES = 256 * 1024

    private val SIDES = listOf("front", "back")
    private val PHASES_PAST_LAUNCH = setOf("firstFrame", "active")
    private const val NONE = "none reported"
    private const val UNKNOWN = "unknown"
    private const val CUT_LINE = "(cut at 256 KB)"

    // The launch now running is active; a foreground launch that never drew
    // its first frame stopped during launch; any other ran for its minutes.
    fun verdict(launch: LaunchFacts): String = when {
        launch.current -> "active"
        launch.kind == "foreground" && launch.phase !in PHASES_PAST_LAUNCH -> "during launch at ${launch.phase}"
        else -> "ran ${launch.minutes} min, last footprint ${launch.footprintMb?.let { "$it MB" } ?: UNKNOWN}"
    }

    // One "<side> <kind>=<n>" line per side and kind with a count above 0,
    // front before back, kinds in EXIT_KINDS order, or the one line
    // "none reported".
    fun exitLines(exits: List<ExitCount>): List<String> =
        orderedExits(exits).map { (side, kind, count) -> "$side $kind=$count" }.ifEmpty { listOf(NONE) }

    // Adds up entries of the same side and kind and keeps those above 0, in
    // report order. An unknown side or kind is left out.
    internal fun orderedExits(exits: List<ExitCount>): List<Triple<String, String, Long>> {
        val sums = HashMap<Pair<String, String>, Long>()
        for (exit in exits) {
            if (exit.count > 0 && exit.side in SIDES && exit.kind in EXIT_KINDS) {
                sums[exit.side to exit.kind] = (sums[exit.side to exit.kind] ?: 0L) + exit.count
            }
        }
        return SIDES.flatMap { side -> EXIT_KINDS.mapNotNull { kind -> sums[side to kind]?.let { Triple(side, kind, it) } } }
    }

    // The whole file: LF line ends and one final LF. Every line is scrubbed
    // through DetailsScrub.text; the known values are replaced only in the
    // memory log and the crash text. A section left out is not written, its
    // heading included.
    fun text(input: BugDetailsInput): String {
        val values = input.settings.toMap()
        val out = input.leftOut
        val config = input.needles.config()
        val patternsOnly = ScrubConfig(folders = config.folders, headings = config.headings)
        val fixed = buildList {
            add("Octo ${input.version.orUnknown()} (${input.build.orUnknown()})")
            add(input.system.orUnknown())
            if (BugDetailsSection.UpTime !in out) add(input.upMinutes?.let { "Up for ${it / 60} h ${it % 60} min" } ?: "Up for $UNKNOWN")
            if (BugDetailsSection.MemoryNow !in out) {
                add("Memory now: " + input.memoryNow.joinToString(" ") { (name, value) -> "$name=${value.orAsk()}" }.ifEmpty { "?" })
            }
            if (BugDetailsSection.Settings !in out) {
                add("Settings: " + SETTINGS_NAMES.joinToString(", ") { name -> "$name=${values[name].orUnknown()}" })
            }
            if (BugDetailsSection.Launches !in out) {
                add("")
                add(DetailsHeading.Launches.line)
                addAll(input.launches.takeLast(LAUNCHES_KEPT).map { "${it.time} kind=${it.kind} ended=${verdict(it)}" }.ifEmpty { listOf(NONE) })
            }
            if (BugDetailsSection.Exits !in out) {
                add("")
                add(DetailsHeading.Exits.line)
                addAll(exitLines(input.exits))
            }
            if (BugDetailsSection.MemoryLog !in out) {
                add("")
                add(DetailsHeading.MemoryLog.line)
            }
        }.let { DetailsScrub.text(it.joinToString("\n"), patternsOnly).split('\n') }
        val log = if (BugDetailsSection.MemoryLog in out) {
            emptyList()
        } else if (input.logLines.isEmpty()) {
            listOf(NONE)
        } else {
            DetailsScrub.text(input.logLines.takeLast(LOG_LINES_KEPT).joinToString("\n"), config).split('\n')
        }
        val crash = if (BugDetailsSection.Crash in out) {
            emptyList()
        } else {
            listOf("", DetailsHeading.LastCrash.line) + crashLines(input.crash, config)
        }
        return (fixed + log + crash).joinToString("\n", postfix = "\n")
    }

    // The crash text scrubbed through DetailsScrub.text, then cut to whole
    // lines within CRASH_CAP_BYTES (a first line longer than that is cut
    // inside it), ending with the cut line when anything was left out.
    private fun crashLines(crash: String?, config: ScrubConfig): List<String> {
        if (crash.isNullOrBlank()) return listOf(NONE)
        val lines = DetailsScrub.text(crash, config).removeSuffix("\n").split('\n')
        val kept = ArrayList<String>()
        var bytes = 0
        for (line in lines) {
            val size = utf8Size(line) + 1
            if (bytes + size > CRASH_CAP_BYTES) {
                if (kept.isEmpty()) kept.add(cutToBytes(line, CRASH_CAP_BYTES - 1))
                kept.add(CUT_LINE)
                return kept
            }
            kept.add(line)
            bytes += size
        }
        return kept
    }

    private fun utf8Size(text: String): Int {
        var size = 0
        var i = 0
        while (i < text.length) {
            val point = text.codePointAt(i)
            size += codePointSize(point)
            i += Character.charCount(point)
        }
        return size
    }

    private fun codePointSize(point: Int): Int = when {
        point < 0x80 -> 1
        point < 0x800 -> 2
        point < 0x10000 -> 3
        else -> 4
    }

    // The longest start of the line, whole characters only, within the limit.
    private fun cutToBytes(line: String, limit: Int): String {
        var bytes = 0
        var end = 0
        while (end < line.length) {
            val point = line.codePointAt(end)
            val size = codePointSize(point)
            if (bytes + size > limit) break
            bytes += size
            end += Character.charCount(point)
        }
        return line.substring(0, end)
    }

    private fun String?.orUnknown(): String = if (isNullOrEmpty()) UNKNOWN else this

    private fun String?.orAsk(): String = if (isNullOrEmpty()) "?" else this
}
