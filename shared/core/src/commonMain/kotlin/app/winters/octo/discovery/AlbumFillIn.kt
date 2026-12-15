package app.winters.octo.discovery

import kotlinx.coroutines.delay

// How many more times an album page asks while Octo is still looking up the
// songs the library lacks, and how long it waits between asks.
const val ALBUM_FILL_IN_TRIES = 3
const val ALBUM_FILL_IN_GAP_MS = 1_500L

// Asks for an album's listing and, while the server marks it still filling in,
// asks up to `tries` more times, `gapMs` apart. Each answer is handed to `show`;
// null (offline, refused, or not applicable) stops without replacing what was
// already shown. Cancellation propagates untouched.
suspend fun <A : Any> pollAlbumFillIn(
    tries: Int = ALBUM_FILL_IN_TRIES,
    gapMs: Long = ALBUM_FILL_IN_GAP_MS,
    pending: (A) -> Boolean,
    ask: suspend () -> A?,
    show: suspend (A) -> Unit,
) {
    repeat(1 + tries) { tried ->
        if (tried > 0) delay(gapMs)
        val answer = ask() ?: return
        show(answer)
        if (!pending(answer)) return
    }
}

// Follow-up polling starting from an already-loaded album `first`: asks up to
// `tries` more times, `gapMs` apart, while the latest answer is still filling
// in. Null stops without replacing what is shown.
suspend fun <A : Any> followAlbumFillIn(
    first: A,
    tries: Int = ALBUM_FILL_IN_TRIES,
    gapMs: Long = ALBUM_FILL_IN_GAP_MS,
    pending: (A) -> Boolean,
    ask: suspend () -> A?,
    show: suspend (A) -> Unit,
) {
    var latest = first
    repeat(tries) {
        if (!pending(latest)) return
        delay(gapMs)
        val next = ask() ?: return
        latest = next
        show(next)
    }
}
