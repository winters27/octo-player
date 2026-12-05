package app.winters.octo.discovery

import app.winters.octo.catalog.OnlineSongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// How an album card's button reads the steps of the songs asked for.
class AlbumAddPhaseTest {
    private val w = DownloadPhase.Waiting
    private val s = DownloadPhase.Searching
    private val c = DownloadPhase.Checking
    private val a = DownloadPhase.Adding
    private val d = DownloadPhase.Done

    @Test
    fun untilEverySongIsAskedForItWaitsOnlyWhileAsking() {
        assertEquals(DownloadPhase.None, albumAddPhase(3, listOf(w), asking = false))
        assertEquals(DownloadPhase.Waiting, albumAddPhase(3, listOf(w), asking = true))
        assertEquals(DownloadPhase.None, albumAddPhase(2, listOf(DownloadPhase.None, DownloadPhase.None), asking = false))
    }

    @Test
    fun theSlowestStepShows() {
        assertEquals(DownloadPhase.Waiting, albumAddPhase(2, listOf(w, w), false))
        assertEquals(DownloadPhase.Searching, albumAddPhase(2, listOf(w, s), false))
        assertEquals(DownloadPhase.Downloading(0.25f), albumAddPhase(2, listOf(DownloadPhase.Downloading(0.5f), w), false))
        assertEquals(DownloadPhase.Downloading(0.75f), albumAddPhase(2, listOf(DownloadPhase.Downloading(0.5f), a), false))
        assertEquals(DownloadPhase.Checking, albumAddPhase(2, listOf(c, a), false))
        assertEquals(DownloadPhase.Checking, albumAddPhase(3, listOf(c, d, d), false))
        assertEquals(DownloadPhase.Adding, albumAddPhase(2, listOf(a, d), false))
        assertEquals(DownloadPhase.Done, albumAddPhase(2, listOf(d, d), false))
    }

    @Test
    fun oneFailedSongFailsTheAlbum() {
        assertEquals(DownloadPhase.Failed("gone"), albumAddPhase(2, listOf(d, DownloadPhase.Failed("gone")), false))
    }

    // A failed song waits for the rest: the album shows the step the others
    // are on, and fails only once none is still on its way.
    @Test
    fun aFailureShowsOnlyOnceNothingIsOnItsWay() {
        val gone = DownloadPhase.Failed("gone")
        assertEquals(DownloadPhase.Searching, albumAddPhase(3, listOf(gone, s, w), false))
        assertEquals(DownloadPhase.Downloading(1f / 3f), albumAddPhase(3, listOf(gone, s, d), false))
        assertEquals(DownloadPhase.Adding, albumAddPhase(3, listOf(gone, a, d), false))
        assertEquals(gone, albumAddPhase(3, listOf(gone, d, d), false))
    }

    // An add that asked for nothing (every song already owned) is done.
    @Test
    fun anAddThatAskedForNothingIsDone() {
        assertEquals(DownloadPhase.Done, albumAddPhase(albumMissing(emptySet(), null, 10, null), emptyList(), false))
    }

    // What the card waits for: this run's ask, else the album's last ask in
    // the rows, else the server's count. Never `songCount - ownedCount` once
    // an ask is known, so a null `ownedCount` cannot hold the plus up.
    @Test
    fun theMissingCountIsWhatWasAsked() {
        assertEquals(2, albumMissing(setOf("find:1", "find:2"), setOf("find:9", "find:8", "find:7"), 10, null))
        assertEquals(3, albumMissing(null, setOf("find:9", "find:8", "find:7"), 10, null))
        assertEquals(10, albumMissing(null, null, 10, null))
        val asked = setOf("find:1", "find:2")
        assertEquals(DownloadPhase.Waiting, albumAddPhase(albumMissing(asked, null, 10, null), listOf(w, w), false))
    }

    // An album's last ask is the newest of its groups of two or more rows
    // asked for at one moment; one song asked alone is not the album's ask,
    // even when it came later.
    @Test
    fun theLastAskIsTheNewestGroupOfTwoOrMore() {
        val rows = listOf(
            askedRow("find:1", "al", 5), askedRow("find:2", "al", 5), askedRow("find:3", "al", 2),
            askedRow("find:4", "solo", 7),
            askedRow("find:5", "two", 3), askedRow("find:6", "two", 9),
            askedRow("find:7", "pair", 4), askedRow("find:8", "pair", 4), askedRow("find:9", "pair", 8),
        )
        val asks = albumLastAsks(rows)
        assertEquals(setOf("find:1", "find:2"), asks["al"])
        assertNull(asks["solo"])
        assertNull(asks["two"])
        assertEquals(setOf("find:7", "find:8"), asks["pair"])
    }

    @Test
    fun theFillIsTheWholeAlbumsAndUnknownUntilASongSays() {
        assertNull(albumFraction(listOf(DownloadPhase.Downloading(null), w)))
        assertEquals(0.5f, albumFraction(listOf(DownloadPhase.Downloading(null), d))!!, 0.001f)
        assertEquals(DownloadPhase.Downloading(null), albumAddPhase(2, listOf(DownloadPhase.Downloading(null), s), false))
    }

    @Test
    fun theMissingCountIsAtLeastOne() {
        assertEquals(10, albumMissing(10, null))
        assertEquals(3, albumMissing(10, 7))
        assertEquals(1, albumMissing(10, 10))
    }

    @Test
    fun anAlbumsFindsAreItsWalkAndItsRowsAskedFor() {
        val finds = albumFinds(listOf(askedRow("find:1", "al", 1), askedRow("find:2", "al", 1), askedRow("find:3", null, 1)), mapOf("al" to setOf("find:0")))
        assertEquals(setOf("find:0", "find:1", "find:2"), finds["al"])
        assertEquals(1, finds.size)
    }

    // Only the server in use's rows count for its cards.
    @Test
    fun anotherServersRowsAreLeftOut() {
        val rows = listOf(askedRow("find:1", "al", 1), askedRow("find:2", "al", 1, source = "other"))
        assertEquals(listOf("find:1"), rowsHere(rows, "s").map { it.id })
        assertEquals(emptyList<OnlineSongEntity>(), rowsHere(rows, null))
    }
}

// A row asked for at `at` on server `source`, in the positional shape
// `LyricsMatchDownloadTest` builds finds with.
internal fun askedRow(id: String, album: String?, at: Long, source: String = "s") =
    OnlineSongEntity(id, source, id.removePrefix("find:"), "Song", "Artist", "", album, null, 0, null, null, null, 0, requestedAt = at)
