// An artist's albums filling in while their page is open. An Octo server answers at once with the
// albums it has ready and marks the answer while it is still finding more: `followAlbums` asks it
// again until the list is whole, and `joinShelves` takes the longer list in without moving
// anything on screen. The iPhone keeps the same rules in OctoKit's ArtistAlbums.swift.
package app.winters.octo.discovery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.takeWhile

class AlbumFollowing(val tries: Int = 8, private val gapMs: Long = 1_500, private val longestGaps: Int = 3) {
    fun gapBefore(ask: Int): Long = gapMs * minOf(ask, longestGaps)
}

suspend fun <A : Any> followAlbums(
    first: A,
    moreComing: (A) -> Boolean,
    following: AlbumFollowing = AlbumFollowing(),
    pageOpen: Flow<Boolean> = flowOf(true),
    ask: suspend () -> A?,
    show: suspend (A) -> Unit,
) {
    var latest = first
    for (asked in 1..following.tries) {
        if (!moreComing(latest)) return
        delay(following.gapBefore(asked))
        pageOpen.first { it }
        latest = ask() ?: return
        show(latest)
    }
}

suspend fun <A : Any> askWhileOn(server: String, serverNow: () -> String?, ask: suspend () -> A?): A? =
    if (serverNow() == server) ask()?.takeIf { serverNow() == server } else null

typealias Shelves<K, T> = List<Pair<K, List<T>>>

class ShelfSpot<K>(val shelf: K, val cards: IntRange)

val ShelfTitle = IntRange.EMPTY

class ShelvesSeen<K>(
    val before: Boolean,
    val cards: Map<K, IntRange>,
    val after: Boolean,
    val scrolls: Boolean = true,
)

fun <K> shelvesSeen(keysOnScreen: List<Any>, scrolls: Boolean, spotOf: (Any) -> ShelfSpot<K>?, comesAfter: (Any) -> Boolean): ShelvesSeen<K> {
    val cards = LinkedHashMap<K, IntRange>()
    var before = false
    var after = false
    keysOnScreen.forEach { key ->
        val spot = spotOf(key)
        when {
            spot != null -> cards[spot.shelf] = cards[spot.shelf]?.stretchedOver(spot.cards) ?: spot.cards
            comesAfter(key) -> after = true
            else -> before = true
        }
    }
    return ShelvesSeen(before, cards, after, scrolls)
}

private fun IntRange.stretchedOver(other: IntRange): IntRange = when {
    isEmpty() -> other
    other.isEmpty() -> this
    else -> minOf(first, other.first)..maxOf(last, other.last)
}

const val CARDS_JOINING_ABOVE = 100

fun <K, T> joinShelves(
    shown: Shelves<K, T>,
    fresh: Shelves<K, T>,
    seen: ShelvesSeen<K>,
    id: (T) -> String,
    name: (T) -> String,
    mayJoinAbove: Int = CARDS_JOINING_ABOVE,
): Shelves<K, T> {
    val shownByShelf = shown.toMap()
    val freshByShelf = fresh.toMap()
    val order = shelfOrder(shown.map { it.first }, fresh.map { it.first })
    val place = order.withIndex().associate { (at, shelf) -> shelf to at }
    val seenPlaces = seen.cards.keys.mapNotNull(place::get)
    var roomAbove = mayJoinAbove
    return order.mapNotNull { shelf ->
        val old = shownByShelf[shelf].orEmpty()
        val new = freshByShelf[shelf].orEmpty()
        val at = place.getValue(shelf)
        val earlierSeen = seen.before || seenPlaces.any { it < at }
        val laterSeen = seen.after || seenPlaces.any { it > at }
        val onScreen = seen.cards[shelf]
        val staysPut = { old.map { album -> new.firstOrNull { id(it) == id(album) } ?: album } }
        val albums = when {
            old.map(id) == new.map(id) -> new
            onScreen != null -> joinAround(old, new, onScreen, id, name)
                ?.takeIf { it.size == old.size || !laterSeen || !seen.scrolls } ?: staysPut()
            !laterSeen -> new
            earlierSeen -> if (seen.scrolls) staysPut() else new
            else -> {
                val added = maxOf(new.size - old.size, 0)
                if (added <= roomAbove) new.also { roomAbove -= added } else staysPut()
            }
        }
        albums.takeIf { it.isNotEmpty() }?.let { shelf to it }
    }
}

private fun <K> shelfOrder(shown: List<K>, fresh: List<K>): List<K> {
    val order = fresh.toMutableList()
    shown.forEachIndexed { at, shelf ->
        if (shelf !in order) order.add(if (at == 0) 0 else order.indexOf(shown[at - 1]) + 1, shelf)
    }
    return order
}

private fun <T> joinAround(old: List<T>, new: List<T>, onScreen: IntRange, id: (T) -> String, name: (T) -> String): List<T>? {
    if (onScreen.isEmpty()) return new
    val newById = new.associateBy(id)
    val oldIds = old.mapTo(HashSet(), id)
    val used = HashSet<String>()
    val kept = old.slice(onScreen.first..minOf(onScreen.last, old.lastIndex)).map { album ->
        val now = newById[id(album)]
            ?: new.firstOrNull { id(it) !in oldIds && id(it) !in used && name(it).equals(name(album), ignoreCase = true) }
            ?: album
        now.also { used += id(it) }
    }
    val rest = new.filter { id(it) !in used }
    if (rest.size < onScreen.first) return null
    return rest.take(onScreen.first) + kept + rest.drop(onScreen.first)
}

fun <K, T> sameAlbums(a: Shelves<K, T>, b: Shelves<K, T>, id: (T) -> String): Boolean =
    a.size == b.size && a.indices.all { at -> a[at].first == b[at].first && a[at].second.map(id) == b[at].second.map(id) }

@Composable
fun <K, T> rememberJoined(
    fresh: Shelves<K, T>,
    grown: Boolean,
    id: (T) -> String,
    name: (T) -> String,
    seen: (shown: Shelves<K, T>) -> ShelvesSeen<K>?,
    vararg page: Any?,
): Shelves<K, T> {
    var shown by remember(*page) { mutableStateOf(fresh) }
    val seenNow by rememberUpdatedState(seen)
    if (!grown || sameAlbums(shown, fresh, id)) {
        LaunchedEffect(shown, fresh) { shown = fresh }
        return fresh
    }
    LaunchedEffect(fresh, *page) {
        snapshotFlow { seenNow(shown) }.filterNotNull()
            .takeWhile { !sameAlbums(shown, fresh, id) }
            .collect { shown = joinShelves(shown, fresh, it, id, name) }
    }
    return shown
}
