package app.winters.octo.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

// The write generations of songs being written: kept only while a writer
// of the song is open.
class SongWritersTest {
    private val song = "server:a|ext-1"

    @Test
    fun fencingSongsWithNoWriterKeepsNothing() {
        val writers = SongWriters()
        repeat(10_000) { writers.fence("server:a|ext-$it") }
        assertEquals(0, writers.songsWriting)
        assertEquals(0L, writers.generation(song))
    }

    @Test
    fun closingOneOfTwoWritersKeepsTheFenceForTheOther() {
        val writers = SongWriters()
        assertEquals(0L, writers.opened(song))
        val second = writers.opened(song)
        writers.fence(song)
        writers.closed(song)
        // The second writer opened before the fence: still stale.
        assertNotEquals(second, writers.generation(song))
        assertEquals(1, writers.songsWriting)
        assertEquals(1, SongWriters.held.get())
        writers.closed(song)
        assertEquals(0, writers.songsWriting)
        assertEquals(0, SongWriters.held.get())
    }

    @Test
    fun aWriterOpenedAfterTheFenceWritesForTheNewGeneration() {
        val writers = SongWriters()
        val before = writers.opened(song)
        writers.fence(song)
        val after = writers.opened(song)
        assertNotEquals(before, after)
        assertEquals(after, writers.generation(song))
    }

    @Test
    fun aCloseWithNoWriterOpenChangesNothing() {
        val writers = SongWriters()
        writers.closed(song)
        assertEquals(0, writers.songsWriting)
    }
}
