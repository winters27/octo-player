package app.winters.octo.diagnostics

// What the collector says in the memory log.
enum class CollectorEvent(val word: String) {
    Stored("stored"),
    Skipped("skipped"),
    Threw("threw"),
    Held("held"),
    Released("released"),
    Dropped("dropped"),
    WriteFailed("write_failed"),
    RunFailed("run_failed"),
}

// `<time> collector <word> n=<count>`: a closed word and a number.
object CollectorLines {
    fun line(time: String, event: CollectorEvent, count: Int): String = "$time collector ${event.word} n=$count"
}
