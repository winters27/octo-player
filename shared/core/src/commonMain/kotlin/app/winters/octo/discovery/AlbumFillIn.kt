package app.winters.octo.discovery

import app.winters.octo.i18n.OctoStrings
import kotlinx.coroutines.delay
import kotlin.random.Random

// An album's songs filling in while its page is open. An Octo server answers
// an album page at once with the library's songs and marks the answer
// octoFillInPending while it looks up the songs the library lacks. The page
// says so, holds the missing songs' places, asks again on a widening
// schedule, tops up a queue still playing the album when they come, and says
// so quietly when they did not come in time. The same rules as OctoKit's
// AlbumFillIn.swift.

/** The waits before each further ask while an album is still filling in: sooner at first, about 15 s in all. */
val ALBUM_FILL_IN_WAITS_MS: List<Long> = listOf(1_500L, 2_000L, 3_000L, 4_000L, 5_000L)

/** At most this many places held for songs still to come on one album page. */
const val ALBUM_FILL_IN_MOST_WAITING = 50

/** A jump in track numbers wider than this is a tagging quirk, not songs to wait for. */
const val ALBUM_FILL_IN_WIDEST_GAP = 20

/** Where an album page's fill-in stands. */
enum class AlbumFillInPhase {
    /** Nothing to say: the songs came, none were missing, or the server does not fill in. */
    Settled,

    /** Octo is still finding the songs the library lacks. */
    Finding,

    /** Still finding them when the asks ran out or one failed. */
    GaveUp,
}

/** The quiet line under an album's details for `phase`, or null for none. */
fun albumFillInLine(phase: AlbumFillInPhase): String? = when (phase) {
    AlbumFillInPhase.Settled -> null
    AlbumFillInPhase.Finding -> OctoStrings.t("album.fill_in_finding")
    AlbumFillInPhase.GaveUp -> OctoStrings.t("album.fill_in_gave_up")
}

/** What a screen reader says for the place held for track `track` while it is found. */
fun albumFillInSlotSpoken(track: Int): String = OctoStrings.t("album.fill_in_slot", "number" to track)

/**
 * Whether an album page asks its server for the songs the library lacks: always, an album with
 * none of its songs in the library included (one opened from search), unless the library holds
 * more of it than the page holds whole (`most`), which reads its listing a page at a time.
 */
fun asksAlbumFillIn(librarySongs: Int, most: Int = Int.MAX_VALUE): Boolean = librarySongs in 0..most

/**
 * Asks for an album's listing and, while the server marks it still filling in, asks again after
 * each of `waitsMs`. Each answer is handed to `show`; `phase` hears Finding while the answer shown
 * is still filling in, Settled once one is not, and GaveUp when the waits run out or an ask fails
 * (null) while still filling in. A first ask that fails shows nothing and says nothing.
 * Cancellation propagates untouched.
 */
suspend fun <A : Any> pollAlbumFillIn(
    waitsMs: List<Long> = ALBUM_FILL_IN_WAITS_MS,
    pending: (A) -> Boolean,
    ask: suspend () -> A?,
    show: suspend (A) -> Unit,
    phase: (AlbumFillInPhase) -> Unit = {},
) {
    val first = ask() ?: return
    show(first)
    followAlbumFillIn(first, waitsMs, pending, ask, show, phase)
}

/** The same from an album already shown (`first`): asks only while it is still filling in. */
suspend fun <A : Any> followAlbumFillIn(
    first: A,
    waitsMs: List<Long> = ALBUM_FILL_IN_WAITS_MS,
    pending: (A) -> Boolean,
    ask: suspend () -> A?,
    show: suspend (A) -> Unit,
    phase: (AlbumFillInPhase) -> Unit = {},
) {
    if (!pending(first)) {
        phase(AlbumFillInPhase.Settled)
        return
    }
    phase(AlbumFillInPhase.Finding)
    for (wait in waitsMs) {
        delay(wait)
        val next = ask() ?: break
        show(next)
        if (!pending(next)) {
            phase(AlbumFillInPhase.Settled)
            return
        }
    }
    phase(AlbumFillInPhase.GaveUp)
}

/** One row of an album page while it fills in: a song shown, or the place of one still to come. */
sealed interface AlbumSlot<out S> {
    data class Held<S>(val song: S) : AlbumSlot<S>

    data class Waiting(val disc: Int, val track: Int) : AlbumSlot<Nothing>
}

/**
 * An album's rows while it fills in: its `songs` in album order, with a place held at each
 * missing track number (a jump wider than ALBUM_FILL_IN_WIDEST_GAP is left alone), and places at
 * the end up to `listed`, the song count its listing names. Places only go between numbered songs
 * when at least half the songs carry a number; at most ALBUM_FILL_IN_MOST_WAITING are held.
 */
fun <S> albumSlots(songs: List<S>, listed: Int, disc: (S) -> Int?, track: (S) -> Int?): List<AlbumSlot<S>> {
    val numbered = songs.isNotEmpty() && songs.count { (track(it) ?: 0) > 0 } * 2 >= songs.size
    val slots = ArrayList<AlbumSlot<S>>(maxOf(songs.size, listed))
    var budget = ALBUM_FILL_IN_MOST_WAITING
    var onDisc: Int? = null
    var next = 1
    for (song in songs) {
        val d = disc(song) ?: 1
        if (d != onDisc) {
            onDisc = d
            next = 1
        }
        val n = track(song)?.takeIf { numbered && it > 0 }
        if (n != null) {
            val gap = n - next
            if (gap in 1..minOf(ALBUM_FILL_IN_WIDEST_GAP, budget)) {
                for (missing in next until n) slots += AlbumSlot.Waiting(d, missing)
                budget -= gap
            }
            next = maxOf(next, n + 1)
        } else if (!numbered) {
            next++
        }
        slots += AlbumSlot.Held(song)
    }
    val tail = minOf(listed - slots.size, budget)
    for (extra in 0 until tail) slots += AlbumSlot.Waiting(onDisc ?: 1, next + extra)
    return slots
}

/**
 * The places in an album's slots by the song row they sit beside, each by track number: `after`
 * row i for places that follow a song on the same disc, `before` row i for places that open the
 * album or a disc. A place after a row keeps its spot when its song arrives as a row of its own,
 * so a list that draws them there moves nothing under the finger.
 */
class SlotPlaces(val before: Map<Int, List<Int>>, val after: Map<Int, List<Int>>) {
    val isEmpty: Boolean get() = before.isEmpty() && after.isEmpty()
}

fun <S> slotPlaces(slots: List<AlbumSlot<S>>, disc: (S) -> Int?): SlotPlaces {
    val before = HashMap<Int, MutableList<Int>>()
    val after = HashMap<Int, MutableList<Int>>()
    var row = -1
    var onDisc: Int? = null
    var opening = ArrayList<Int>()
    for (slot in slots) {
        when (slot) {
            is AlbumSlot.Held -> {
                row++
                if (opening.isNotEmpty()) {
                    before[row] = opening
                    opening = ArrayList()
                }
                onDisc = disc(slot.song) ?: 1
            }
            is AlbumSlot.Waiting -> {
                if (row >= 0 && slot.disc == onDisc) after.getOrPut(row) { ArrayList() }.add(slot.track) else opening.add(slot.track)
            }
        }
    }
    if (opening.isNotEmpty() && row >= 0) after.getOrPut(row) { ArrayList() }.addAll(opening)
    return SlotPlaces(before, after)
}

/** Songs to put into the queue right after the entry playing song `after`. */
data class QueueTopUp<S>(val after: String, val songs: List<S>)

/**
 * Whether the queue still plays what an album page showed (`shown`, by id): the song on now
 * (`current`) is one of them and every one of them is still queued (`queued`).
 */
fun stillPlayingFromAlbum(shown: Collection<String>, queued: Collection<String>, current: String?): Boolean =
    current != null && shown.isNotEmpty() && current in shown && queued.toHashSet().containsAll(shown)

/**
 * Where the songs an album's fill-in brought go in a queue still playing it. `album` is the album
 * now, in album order; `queued` every song the queue holds; `current` the song on now and
 * `upcoming` those still to come, in the order they play. Songs already queued stay as they are.
 *
 * In order, each new song goes right after the album song before it, in album order, as long as
 * that one is still to come or on now; songs whose place is in the part already heard are left
 * out. Songs that open the album, before any song the queue holds, were never heard while the song
 * on now is the first of the album the queue holds: then they go right after it, ahead of any
 * others placed there. Shuffled, each new song goes right after the song on now or one still to come, picked by
 * `pick` (given how many there are to pick from).
 */
fun <S> albumQueueTopUp(
    album: List<S>,
    id: (S) -> String,
    queued: Set<String>,
    current: String,
    upcoming: List<String>,
    shuffled: Boolean,
    pick: (Int) -> Int = { Random.nextInt(it) },
): List<QueueTopUp<S>> {
    val spots = listOf(current) + upcoming
    if (shuffled) {
        return album.filter { id(it) !in queued }.map { QueueTopUp(spots[pick(spots.size).coerceIn(spots.indices)], listOf(it)) }
    }
    val live = spots.toHashSet()
    val runs = ArrayList<QueueTopUp<S>>()
    val opening = ArrayList<S>()
    var firstQueued: String? = null
    var anchor: String? = null
    var run = ArrayList<S>()
    fun close() {
        val at = anchor
        if (at != null && run.isNotEmpty()) runs.add(QueueTopUp(at, run))
        run = ArrayList()
    }
    for (song in album) {
        val songId = id(song)
        if (songId in queued) {
            close()
            if (firstQueued == null) firstQueued = songId
            anchor = songId.takeIf { it in live }
        } else if (firstQueued == null) {
            opening.add(song)
        } else if (anchor != null) {
            run.add(song)
        }
    }
    close()
    if (opening.isEmpty() || firstQueued != current) return runs
    val onNow = runs.indexOfFirst { it.after == current }
    if (onNow < 0) return listOf(QueueTopUp(current, opening)) + runs
    return runs.mapIndexed { at, placed -> if (at == onNow) QueueTopUp(current, opening + placed.songs) else placed }
}
