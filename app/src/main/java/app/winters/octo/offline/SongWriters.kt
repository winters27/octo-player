package app.winters.octo.offline

import java.util.concurrent.atomic.AtomicInteger

// The write generation of each song that has a saved copy's writer open
// now, and how many writers it has open. A song's generation goes up when
// its saved copies are let go (fence): a writer opened before writes
// nothing more. A song with no writer open keeps nothing, since a writer
// opened later reads the generation then and writes, as it would after any
// fence. The entry goes when its last writer closes, and only then, so a
// writer still open never sees its song's generation return to an old one.
class SongWriters {
    private class Entry(var open: Int, var generation: Long)

    private val songs = HashMap<String, Entry>()

    // A writer of the song opens: counted until it closes. Answers the
    // generation it writes for.
    fun opened(song: String): Long = synchronized(songs) {
        val entry = songs.getOrPut(song) { Entry(open = 0, generation = 0L) }
        entry.open++
        held.set(songs.size)
        entry.generation
    }

    // The song's generation now: 0 when no writer of it is open.
    fun generation(song: String): Long = synchronized(songs) { songs[song]?.generation ?: 0L }

    // Raises the generation of a song being written; a song not being
    // written has nothing to fence.
    fun fence(song: String) {
        synchronized(songs) {
            val entry = songs[song] ?: return
            entry.generation++
        }
    }

    // A writer of the song closed, or failed to open; the song's entry goes
    // with its last writer.
    fun closed(song: String) {
        synchronized(songs) {
            val entry = songs[song] ?: return
            entry.open--
            if (entry.open <= 0) songs.remove(song)
            held.set(songs.size)
        }
    }

    // How many songs have a writer open now.
    val songsWriting: Int get() = synchronized(songs) { songs.size }

    // The fence the store's writers go through (see FencedSink), letting a
    // song's saved copies go again with `drop`.
    fun asFence(drop: (String) -> Unit): SongFence = object : SongFence {
        override fun generation(song: String): Long = this@SongWriters.generation(song)

        override fun opened(song: String): Long = this@SongWriters.opened(song)

        override fun closed(song: String) = this@SongWriters.closed(song)

        override fun dropAgain(song: String) = drop(song)
    }

    companion object {
        // How many songs have a writer open now, for the memory log.
        val held = AtomicInteger()
    }
}
