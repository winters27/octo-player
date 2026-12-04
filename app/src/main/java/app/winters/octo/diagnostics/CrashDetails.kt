package app.winters.octo.diagnostics

internal object CrashDetails {
    const val ROLLED = "The memory log has rolled past this crash."

    private val STAMP = Regex("""^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d """)

    // The memory log's lines from the `start` line of the launch that began at
    // `startedAt` up to the stamp of `happenedAt`. The words ROLLED alone when
    // the lines are gone (no launch, or no start line at or after its stamp).
    fun memoryLogFor(lines: List<String>, startedAt: Long?, happenedAt: Long): List<String> {
        if (startedAt == null) return listOf(ROLLED)
        val from = localTime(startedAt)
        val to = localTime(happenedAt)
        val stamped = lines.filter { STAMP.containsMatchIn(it) }
        val begin = stamped.indexOfFirst { it.take(19) >= from && it.startsWith("start ", 20) }
        if (begin < 0) return listOf(ROLLED)
        return stamped.drop(begin).takeWhile { it.take(19) <= to }.ifEmpty { listOf(ROLLED) }
    }

    // `first` is the launch the log starts at and `last` the newest launch
    // listed; for one crash both are the launch holding it, for a launch loop
    // the first and last launch of the run. `crash` is the section's text.
    fun text(
        version: String,
        build: String,
        system: String,
        crash: String?,
        entries: List<LaunchEntry>,
        first: LaunchEntry?,
        last: LaunchEntry?,
        happenedAt: Long,
        logLines: List<String>,
        needles: ScrubNeedles,
    ): String {
        val shown = if (last == null) emptyList() else LaunchSpans.upTo(entries, last).map { it.facts().copy(current = false) }
        return BugDetails.text(
            BugDetailsInput(
                version = version,
                build = build,
                system = system,
                upMinutes = null,
                memoryNow = emptyList(),
                settings = emptyList(),
                launches = shown,
                exits = emptyList(),
                logLines = memoryLogFor(logLines, first?.startedAt, happenedAt),
                crash = crash,
                needles = needles,
                leftOut = setOf(BugDetailsSection.UpTime, BugDetailsSection.MemoryNow, BugDetailsSection.Settings, BugDetailsSection.Exits),
            ),
        )
    }
}
