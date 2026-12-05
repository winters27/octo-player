package app.winters.octo.desktop.search

// How many of an album's songs its card waits for: the songs its add here
// asked for, else its songs less those the library holds, at least one (a
// card only stands for an album with some). An empty ask reads Done. The
// desktop keeps no rows of past asks, so after a restart the counts decide.
fun albumMissing(expected: Set<String>?, songCount: Int, ownedCount: Int?): Int =
    expected?.size ?: albumMissing(songCount, ownedCount)

fun albumMissing(songCount: Int, ownedCount: Int?): Int = (songCount - (ownedCount ?: 0)).coerceAtLeast(1)

// The one step an album's add is on, from the steps of the songs asked for
// from it: the slowest step any song still on its way is on, with the fill
// the whole album's. Until as many songs are asked for as it lacks, it waits
// while `asking`, else it is not asked. A failed song fails the album only
// once no other is still on its way.
fun albumAddPhase(missing: Int, asked: List<FetchPhase>, asking: Boolean): FetchPhase {
    val live = asked.filter { it != FetchPhase.None }
    if (live.size < missing) return if (asking) FetchPhase.Waiting else FetchPhase.None
    val open = live.filter { it != FetchPhase.Done && it !is FetchPhase.Failed }
    if (open.isEmpty()) return live.firstOrNull { it is FetchPhase.Failed } ?: FetchPhase.Done
    if (open.all { it == FetchPhase.Adding }) return FetchPhase.Adding
    if (open.all { it == FetchPhase.Checking || it == FetchPhase.Adding }) return FetchPhase.Checking
    val started = live.any { it is FetchPhase.Downloading || it == FetchPhase.Checking || it == FetchPhase.Adding || it == FetchPhase.Done }
    if (started) return FetchPhase.Downloading(albumFraction(live))
    if (open.any { it == FetchPhase.Searching }) return FetchPhase.Searching
    return FetchPhase.Waiting
}

// How far a whole album has got. Null while no song says how far.
fun albumFraction(phases: List<FetchPhase>): Float? {
    var known = false
    var sum = 0f
    for (phase in phases) {
        when (phase) {
            is FetchPhase.Downloading -> phase.progress?.let { known = true; sum += it.coerceIn(0f, 1f) }
            FetchPhase.Checking, FetchPhase.Adding, FetchPhase.Done -> { known = true; sum += 1f }
            else -> Unit
        }
    }
    return if (known && phases.isNotEmpty()) sum / phases.size else null
}

// Whether an album card's button shows: until the album is in, then for the
// check's moment when it arrives while shown. One in when first drawn shows none.
fun albumButtonShows(done: Boolean, doneAtFirst: Boolean, held: Boolean): Boolean = !done || (!doneAtFirst && !held)
