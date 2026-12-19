package app.winters.octo.desktop.player

import app.winters.octo.playback.NoSource
import app.winters.octo.playback.QueueSource
import app.winters.octo.playback.insertIntoShuffle
import app.winters.octo.playback.movedSource
import app.winters.octo.playback.removeFromShuffle
import app.winters.octo.playback.shuffleRankFor
import app.winters.octo.radio.partitionUpcomingForRetune
import app.winters.octo.subsonic.Song
import kotlin.random.Random

// One place in the queue. The key tells two plays of the same song apart;
// `source` says where it came from: the listener's own pick, the list it
// was played from, or Autoplay.
data class QueueEntry(val key: Long, val song: Song, val source: QueueSource = NoSource)

enum class RepeatMode { Off, All, One }

// How many queue edits can be taken back, most recent first.
const val UNDO_DEPTH = 20

// How many already-played entries are kept behind the current song when
// Autoplay or a live station refills the queue.
const val MAX_PLAYED_HISTORY = 100

// The queue as two lists, the way the phone app keeps it: the songs in
// queue order, and `order`, the queue positions in the order they play.
// Unshuffled the two agree. Songs put in land by the shared ShuffleQueue
// rules, so "Play next" plays next and "Add to queue" plays after the
// listener's own songs, shuffled or not. Edits the listener makes can be
// taken back (undo), one at a time, as long as nothing else changed the
// queue since. Not thread safe; the player that owns it keeps calls in order.
class PlayQueue(private val random: Random = Random.Default) {
    private val entries = ArrayList<QueueEntry>()
    private var order = IntArray(0)
    private var nextKey = 1L

    // The queue position playing, or -1 for none.
    var current: Int = -1
        private set

    var shuffled: Boolean = false
        private set

    private var cachedSongs: List<QueueEntry>? = null
    private var cachedUpcoming: List<QueueEntry>? = null
    private var cachedPlayed: List<QueueEntry>? = null

    private fun invalidateSnapshots() {
        cachedSongs = null
        cachedUpcoming = null
        cachedPlayed = null
    }

    val songs: List<QueueEntry>
        get() = cachedSongs ?: entries.toList().also { cachedSongs = it }

    // Every entry key held now or that an undo could bring back.
    val heldKeys: Set<Long>
        get() = HashSet<Long>().apply {
            entries.forEach { add(it.key) }
            undos.forEach { undo -> undo.before.entries.forEach { add(it.key) } }
        }

    val size: Int get() = entries.size

    // Queue positions in the order they play.
    val playOrder: List<Int> get() = order.toList()

    val currentEntry: QueueEntry? get() = entries.getOrNull(current)

    // Where the current song is in the play order.
    private val rank: Int get() = order.indexOf(current)

    // The entries still to play after the current one, in play order.
    val upcoming: List<QueueEntry>
        get() = cachedUpcoming
            ?: (if (current < 0) order.map { entries[it] } else order.drop(rank + 1).map { entries[it] })
                .also { cachedUpcoming = it }

    // The entries already played before the current one, in play order.
    val played: List<QueueEntry>
        get() = cachedPlayed
            ?: (if (current < 0) emptyList() else order.take(rank).map { entries[it] })
                .also { cachedPlayed = it }

    // Starts afresh with these songs, playing from `start`. Shuffled, the
    // chosen song plays first and the rest follow in a random order.
    fun replace(songs: List<Song>, start: Int, shuffle: Boolean, source: QueueSource = NoSource) {
        changedElsewhere()
        entries.clear()
        songs.forEach { entries += QueueEntry(nextKey++, it, source) }
        current = if (entries.isEmpty()) -1 else start.coerceIn(0, entries.lastIndex)
        shuffled = shuffle
        order = if (shuffle) shuffledAround(current) else IntArray(entries.size) { it }
        invalidateSnapshots()
    }

    // Puts back a queue saved earlier: the songs in queue order, the play
    // order, and the current position. Unshuffled, or with a play order
    // that does not fit the songs, they play in queue order. `sources` go
    // with the songs when they were saved too.
    fun restore(songs: List<Song>, playOrder: List<Int>, start: Int, shuffle: Boolean, sources: List<QueueSource>? = null) {
        changedElsewhere()
        entries.clear()
        songs.forEachIndexed { i, song -> entries += QueueEntry(nextKey++, song, sources?.getOrNull(i) ?: NoSource) }
        current = if (entries.isEmpty()) -1 else start.coerceIn(0, entries.lastIndex)
        val fits = playOrder.size == entries.size && playOrder.sorted() == entries.indices.toList()
        shuffled = shuffle && fits
        order = if (shuffled) playOrder.toIntArray() else IntArray(entries.size) { it }
        invalidateSnapshots()
    }

    fun setShuffle(on: Boolean) {
        if (on == shuffled) return
        changedElsewhere()
        shuffled = on
        order = if (on) shuffledAround(current) else IntArray(entries.size) { it }
        invalidateSnapshots()
    }

    // The current song first, the rest in a random order.
    private fun shuffledAround(first: Int): IntArray {
        val rest = entries.indices.filter { it != first }.shuffled(random)
        return (if (first >= 0) listOf(first) + rest else rest).toIntArray()
    }

    // Puts songs right after the current one, in both orders.
    fun playNext(songs: List<Song>, source: QueueSource = QueueSource.You) {
        if (songs.isEmpty()) return
        edit(undoable = source == QueueSource.You) {
            val at = if (current < 0) entries.size else current + 1
            insert(at, songs, source, shuffleRankFor(order, at, entries.size, current, playNext = true))
        }
    }

    // Puts songs at the end of the queue; shuffled, they play after
    // everything still to come. The listener's own can be taken back;
    // songs a radio or Autoplay adds cannot.
    fun add(songs: List<Song>, source: QueueSource = QueueSource.You) {
        if (songs.isEmpty()) return
        edit(undoable = source == QueueSource.You) {
            insert(entries.size, songs, source, order.size)
            if (source != QueueSource.You) trimPlayedHistory()
        }
    }

    private fun trimPlayedHistory() {
        if (current < 0) return
        val currentRank = rank
        val excess = currentRank - MAX_PLAYED_HISTORY
        if (excess <= 0) return
        val wanted = HashSet<Long>(excess * 2)
        for (r in 0 until excess) {
            wanted.add(entries[order[r]].key)
        }
        takeOutMany(wanted)
    }

    // Puts songs among those to come, just before the entry `before` (at
    // the end for null or an entry not to come), as a drop does. Wherever
    // they land, they are the listener's own, and can be taken back, unless
    // `source` names the list they belong to (an album's songs that arrived
    // while it played).
    fun insertBefore(songs: List<Song>, before: Long?, source: QueueSource = QueueSource.You) {
        if (songs.isEmpty()) return
        edit(undoable = source == QueueSource.You) {
            val target = upcoming.firstOrNull { it.key == before }
            val position = target?.let { t -> entries.indexOfFirst { it.key == t.key } } ?: entries.size
            val placed = if (target != null) order.indexOf(position) else order.size
            insert(position, songs, source, placed)
        }
    }

    // Songs go in at queue position `at`, after the first `placed` entries
    // of the play order.
    private fun insert(at: Int, songs: List<Song>, source: QueueSource, placed: Int) {
        order = insertIntoShuffle(order, at, songs.size, placed)
        entries.addAll(at, songs.map { QueueEntry(nextKey++, it, source) })
        if (current >= at) current += songs.size
        // Nothing was playing: the first song put in is up.
        if (current < 0 && entries.isNotEmpty()) current = order.first()
        invalidateSnapshots()
    }

    // Takes an entry out. When it is the one playing, the next in the play
    // order takes its place (or the one before, at the end). Answers
    // whether the current entry changed.
    fun remove(key: Long): Boolean = remove(listOf(key))

    // Takes these entries out, as one edit that can be taken back. Answers
    // whether the current entry changed.
    fun remove(keys: Collection<Long>): Boolean {
        val wanted = keys.toHashSet()
        if (entries.none { it.key in wanted }) return false
        val playingKey = currentEntry?.key
        edit(undoable = true) { takeOutMany(wanted) }
        return currentEntry?.key != playingKey
    }

    // Takes out every song still to come; the one playing plays on.
    fun clearUpcoming(): Boolean {
        if (current < 0) return false
        val coming = upcoming
        if (coming.isEmpty()) return false
        val wanted = HashSet<Long>(coming.size * 2)
        coming.forEach { wanted.add(it.key) }
        edit(undoable = true) { takeOutMany(wanted) }
        return true
    }

    fun replaceUpcomingMatching(
        isReplaceable: (QueueEntry) -> Boolean,
        replacement: List<Song>,
        source: QueueSource,
        pinnedKeys: Set<Long> = emptySet(),
    ): Boolean {
        if (current < 0) return false
        val coming = upcoming
        val partition = partitionUpcomingForRetune(coming) { it.key !in pinnedKeys && isReplaceable(it) }
        if (partition.replaceable.isEmpty() && replacement.isEmpty()) return false
        edit(undoable = false) {
            val anchorKey = partition.leadingPinned.lastOrNull()?.key ?: currentEntry?.key
            if (partition.replaceable.isNotEmpty()) {
                val wanted = HashSet<Long>(partition.replaceable.size * 2)
                partition.replaceable.forEach { wanted.add(it.key) }
                takeOutMany(wanted)
            }
            if (replacement.isNotEmpty()) {
                val anchorPos = anchorKey?.let { k -> entries.indexOfFirst { it.key == k } } ?: current
                val insertAt = if (anchorPos >= 0) anchorPos + 1 else entries.size
                val anchorRank = if (anchorPos >= 0) order.indexOf(anchorPos) else rank
                val placed = if (anchorRank >= 0) anchorRank + 1 else order.size
                insert(insertAt, replacement, source, placed)
            }
        }
        return true
    }

    // Takes out the songs played before the current one.
    fun removePlayed(): Boolean {
        val gone = played
        if (gone.isEmpty()) return false
        val wanted = HashSet<Long>(gone.size * 2)
        gone.forEach { wanted.add(it.key) }
        edit(undoable = true) { takeOutMany(wanted) }
        return true
    }

    private fun takeOutMany(wanted: Set<Long>) {
        if (entries.isEmpty() || wanted.isEmpty()) return
        val keptIndices = IntArray(entries.size) { -1 }
        val keptEntries = ArrayList<QueueEntry>(entries.size)
        for (i in entries.indices) {
            val entry = entries[i]
            if (entry.key !in wanted) {
                keptIndices[i] = keptEntries.size
                keptEntries.add(entry)
            }
        }
        if (keptEntries.size == entries.size) return
        val oldRank = if (current >= 0) rank else -1
        var nextCurrent = if (current >= 0) keptIndices[current] else -1
        if (current >= 0 && nextCurrent < 0 && oldRank >= 0) {
            for (r in (oldRank + 1) until order.size) {
                val mapped = keptIndices[order[r]]
                if (mapped >= 0) { nextCurrent = mapped; break }
            }
            if (nextCurrent < 0) {
                for (r in (oldRank - 1) downTo 0) {
                    val mapped = keptIndices[order[r]]
                    if (mapped >= 0) { nextCurrent = mapped; break }
                }
            }
        }
        val nextOrder = IntArray(keptEntries.size)
        var write = 0
        for (pos in order) {
            val mapped = keptIndices[pos]
            if (mapped >= 0) nextOrder[write++] = mapped
        }
        entries.clear()
        entries.addAll(keptEntries)
        order = nextOrder
        current = nextCurrent
        invalidateSnapshots()
    }

    // Moves one of the songs still to come, counted from the first one
    // after the current song, to another place among them. Unshuffled that
    // is a move in the queue itself; shuffled it changes only the play order,
    // which is the order the listener sees and drags in.
    fun moveUpcoming(from: Int, to: Int) {
        val coming = upcoming
        val moving = coming.getOrNull(from) ?: return
        if (to !in coming.indices || from == to) return
        val rest = coming.filter { it.key != moving.key }
        move(listOf(moving.key), rest.getOrNull(to)?.key, adopt = false)
    }

    // Moves entries (any but the one playing, songs already played too) to
    // play just before the entry `before`, or last for null. They keep their
    // order among themselves and, landing inside a run of one source, join
    // it (movedSource), so a song dragged in among the listener's own
    // becomes theirs. `before` must be a song still to come. Unshuffled
    // the queue itself changes; shuffled only the play order. Answers
    // whether anything moved.
    fun move(keys: Collection<Long>, before: Long?, adopt: Boolean = true): Boolean {
        val playingKey = currentEntry?.key
        val wanted = keys.toSet() - setOfNotNull(playingKey, before)
        val sequence = order.map { entries[it] }
        val moving = sequence.filter { it.key in wanted }
        if (moving.isEmpty()) return false
        val rest = sequence.filter { it.key !in wanted }
        // The first place after the song playing.
        val firstFree = if (playingKey == null) 0 else rest.indexOfFirst { it.key == playingKey } + 1
        val at = if (before == null) rest.size else rest.indexOfFirst { it.key == before }.takeIf { it >= firstFree } ?: return false
        val beforeSource = rest.getOrNull(at - 1)?.takeIf { at - 1 >= firstFree }?.source
        val afterSource = rest.getOrNull(at)?.source
        val placed = moving.map { if (adopt) it.copy(source = movedSource(it.source, beforeSource, afterSource)) else it }
        val result = rest.subList(0, at) + placed + rest.subList(at, rest.size)
        if (result == sequence) return false
        edit(undoable = true) {
            val byKey = placed.associateBy { it.key }
            if (!shuffled) {
                entries.clear()
                entries += result
                order = IntArray(entries.size) { it }
            } else {
                entries.replaceAll { byKey[it.key] ?: it }
                val position = entries.withIndex().associate { (i, e) -> e.key to i }
                order = result.map { position.getValue(it.key) }.toIntArray()
            }
            current = playingKey?.let { k -> entries.indexOfFirst { it.key == k } } ?: -1
            invalidateSnapshots()
        }
        return true
    }

    // Plays the entry with this key next, straight away.
    fun jumpTo(key: Long): Boolean {
        val position = entries.indexOfFirst { it.key == key }
        if (position < 0) return false
        current = position
        invalidateSnapshots()
        return true
    }

    // The next queue position by the play order, or null at the end. With
    // repeat all the end wraps round; repeat one is the player's business.
    fun nextPosition(repeat: RepeatMode): Int? {
        if (entries.isEmpty()) return null
        val r = rank
        return when {
            r + 1 < order.size -> order[r + 1]
            repeat == RepeatMode.All -> order.first()
            else -> null
        }
    }

    fun previousPosition(repeat: RepeatMode): Int? {
        if (entries.isEmpty()) return null
        val r = rank
        return when {
            r > 0 -> order[r - 1]
            repeat == RepeatMode.All -> order.last()
            else -> null
        }
    }

    fun moveTo(position: Int) {
        if (position in entries.indices) {
            current = position
            invalidateSnapshots()
        }
    }

    fun clear() {
        changedElsewhere()
        entries.clear()
        order = IntArray(0)
        current = -1
        invalidateSnapshots()
    }

    // Gives every entry of one song a new copy of it (with its real length,
    // say), the queue's own and the ones an undo would bring back. Keys,
    // order and what can be undone stay as they are. Answers whether any
    // entry changed.
    fun updateSong(id: String, change: (Song) -> Song): Boolean {
        fun List<QueueEntry>.updated() = map { if (it.song.id == id) it.copy(song = change(it.song)) else it }
        val now = entries.updated()
        if (now == entries) return false
        entries.clear()
        entries += now
        val kept = undos.map { Undo(Snapshot(it.before.entries.updated(), it.before.order, it.before.shuffled, it.before.playing), it.stampBefore, it.stampAfter) }
        undos.clear()
        undos += kept
        invalidateSnapshots()
        return true
    }

    // ---- Undo ----

    // The queue as it was before an edit: its entries, play order and
    // shuffle, and the entry that was playing.
    private class Snapshot(val entries: List<QueueEntry>, val order: IntArray, val shuffled: Boolean, val playing: Long?)

    // An edit that can be taken back, and the queue's stamp just after it,
    // so an undo never acts on a queue something else has changed since.
    private class Undo(val before: Snapshot, val stampBefore: Long, val stampAfter: Long)

    // Changes every time the queue itself changes (not when a song ends
    // and the next starts), and never goes back to a number used before.
    private var stamps = 0L
    private var stamp = 0L
    private val undos = ArrayDeque<Undo>()

    // Whether the most recent edit can be taken back now.
    val canUndo: Boolean get() = undos.lastOrNull()?.stampAfter == stamp

    private fun edit(undoable: Boolean, change: () -> Unit) {
        val before = Snapshot(entries.toList(), order.copyOf(), shuffled, currentEntry?.key)
        val stampBefore = stamp
        change()
        stamp = ++stamps
        if (!undoable) {
            undos.clear()
            return
        }
        undos.addLast(Undo(before, stampBefore, stamp))
        while (undos.size > UNDO_DEPTH) undos.removeFirst()
    }

    // A change that cannot be taken back, like a new queue or shuffle: the
    // edits before it cannot be either.
    private fun changedElsewhere() {
        stamp = ++stamps
        undos.clear()
    }

    // Takes back the most recent edit, putting every song back where it was.
    // The song playing now plays on, wherever it lands; if the edit had put
    // it in, the one playing before comes back instead. Answers null when
    // there is nothing to take back, else whether the current entry changed.
    fun undo(): Boolean? {
        val last = undos.lastOrNull()
        if (last == null || last.stampAfter != stamp) {
            undos.clear()
            return null
        }
        undos.removeLast()
        val playingKey = currentEntry?.key
        val before = last.before
        entries.clear()
        entries += before.entries
        order = before.order.copyOf()
        shuffled = before.shuffled
        val keep = playingKey?.let { k -> entries.indexOfFirst { it.key == k } }?.takeIf { it >= 0 }
        current = keep ?: before.playing?.let { k -> entries.indexOfFirst { it.key == k } } ?: -1
        stamp = last.stampBefore
        invalidateSnapshots()
        return currentEntry?.key != playingKey
    }
}
