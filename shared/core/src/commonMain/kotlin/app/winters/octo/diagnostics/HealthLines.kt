package app.winters.octo.diagnostics

// The memory log's lines, the same forms on both phones: the time first
// (handed in formatted), then the kind as one word, then name=value fields,
// the shared ones first and each phone's own after them in the order given.
// Every value is one word: null or empty prints ?, spaces become _.
object HealthLines {
    private val SPACE = Regex("\\s")

    fun start(
        time: String,
        version: String?,
        os: String,
        osVersion: String?,
        model: String?,
        extra: List<Pair<String, String?>> = emptyList(),
    ): String = join(time, "start", fields(listOf("version" to version, "os" to "${word(os)}_${word(osVersion)}", "model" to model) + extra))

    // The memory line's fields from footprint on, formatted, as the report's
    // "Memory now:" line shows them.
    fun memoryFields(
        footprintMb: Long?,
        availableMb: Long?,
        app: String?,
        playing: Boolean?,
        tapHops: Long?,
        extra: List<Pair<String, String?>> = emptyList(),
    ): List<Pair<String, String>> = (
        listOf(
            "footprint" to footprintMb?.toString(),
            "available" to availableMb?.toString(),
            "app" to app,
            "playing" to playing?.let { if (it) "yes" else "no" },
            "tap" to tapHops?.toString(),
        ) + extra
        ).map { (name, value) -> name to word(value) }

    // The memory line has no kind word: the time, then min= and the fields.
    fun memory(
        time: String,
        min: Long?,
        footprintMb: Long?,
        availableMb: Long?,
        app: String?,
        playing: Boolean?,
        tapHops: Long?,
        extra: List<Pair<String, String?>> = emptyList(),
    ): String = join(
        time,
        "min=${word(min?.toString())}",
        memoryFields(footprintMb, availableMb, app, playing, tapHops, extra).joinToString(" ") { (name, value) -> "$name=$value" },
    )

    // previous is the earlier launch's verdict as one word, or none.
    fun launch(
        time: String,
        kind: String,
        previous: LaunchFacts?,
        extra: List<Pair<String, String?>> = emptyList(),
    ): String {
        val verdict = previous?.let { BugDetails.verdict(it).replace(", ", "_").replace(" ", "_") } ?: "none"
        return join(time, "launch", fields(listOf("kind" to kind, "previous" to verdict) + extra))
    }

    fun phase(time: String, name: String, ms: Long?): String = join(time, "phase", word(name), "ms=${word(ms?.toString())}")

    fun memoryWarning(
        time: String,
        beforeMb: Long?,
        afterMb: Long?,
        extra: List<Pair<String, String?>> = emptyList(),
    ): String = join(time, "memory_warning", fields(listOf("before" to beforeMb?.toString(), "after" to afterMb?.toString()) + extra))

    // <side>:<kind>=<n> by the report's exits order, spaces in a kind as _;
    // null when no count is above 0, so no line is written.
    fun exits(time: String, exits: List<ExitCount>): String? {
        val counts = BugDetails.orderedExits(exits)
        if (counts.isEmpty()) return null
        return join(time, "exits", counts.joinToString(" ") { (side, kind, count) -> "$side:${kind.replace(' ', '_')}=$count" })
    }

    fun crash(time: String, extra: List<Pair<String, String?>> = emptyList()): String = join(time, "crash", fields(extra))

    private fun word(value: String?): String = if (value.isNullOrEmpty()) "?" else value.replace(SPACE, "_")

    private fun fields(pairs: List<Pair<String, String?>>): String = pairs.joinToString(" ") { (name, value) -> "$name=${word(value)}" }

    private fun join(vararg parts: String): String = parts.filter { it.isNotEmpty() }.joinToString(" ")
}
