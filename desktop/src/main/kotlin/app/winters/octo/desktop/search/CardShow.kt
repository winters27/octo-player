package app.winters.octo.desktop.search

// How search shows one kind's cards (artists or albums): how many of the
// library's and of those found online, how many empty places are held for
// finds still on their way, and whether any were left out, for "See all".
data class CardShow(val library: Int, val outside: Int, val holes: Int, val cut: Boolean)

// A filter shows every card. "All" shows one line of `fit`: the library's
// first, with room kept for some found online (two, or a third of a wider
// line) so they are never all pushed off it. While the server still looks
// (`waiting`), that room is held as empty places, so the library's count
// only grows when the answer comes and "See all" never shows and then goes.
// `more` says the library had more than it sent.
fun cardShow(library: Int, outside: Int, fit: Int, all: Boolean, more: Boolean, waiting: Boolean = false): CardShow {
    if (!all) return CardShow(library, outside, holes = 0, cut = false)
    val across = fit.coerceAtLeast(1)
    val target = maxOf(2, across / 3)
    val room = minOf(if (waiting) maxOf(outside, target) else outside, target, if (library > 0) across - 1 else across)
    val shownLibrary = minOf(library, across - room)
    val shownOutside = minOf(outside, across - shownLibrary)
    val holes = if (waiting) (room - shownOutside).coerceAtLeast(0) else 0
    val cut = if (waiting) more || library > across else more || shownLibrary < library || shownOutside < outside
    return CardShow(shownLibrary, shownOutside, holes, cut)
}
