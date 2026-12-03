package app.winters.octo.diagnostics

// The headings the apps' details text writes. A details builder writes a
// heading only through `line`, so the heading table (headings.json) and the
// builders cannot drift apart.
enum class DetailsHeading(val line: String) {
    OctoDesktop("Octo desktop:"),
    LastCrash("Last crash (raw):"),
    Crash("Crash:"),
    OtherThreads("Other threads:"),
    Launches("Last launches (newest last):"),
    Exits("Exits (last report):"),
    MemoryLog("Memory log (newest last):"),
    ;

    companion object {
        // Every heading line: a line equal to one skips the known values.
        val lines: Set<String> = entries.map { it.line }.toSet()

        // The lines of a details text that look like headings: line 1 and any
        // line after a blank line, when it ends with a colon.
        fun shaped(text: String): List<String> {
            val found = ArrayList<String>()
            var afterBlank = true
            for (line in text.split('\n')) {
                if (afterBlank && line.endsWith(":")) found.add(line)
                afterBlank = line.isBlank()
            }
            return found
        }
    }
}
