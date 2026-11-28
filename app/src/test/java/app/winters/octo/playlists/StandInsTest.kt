package app.winters.octo.playlists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// Stand-ins for list covers, kept by size, the newest always kept and a
// picture too big for the store never emptying it.
class StandInsTest {
    // A picture of `kb` in memory, named so a case can tell them apart.
    private class Picture(val name: String, val kb: Int)

    private fun standIns() = StandIns<Picture>(capKb = 16 * 1024) { it.kb }

    @Test
    fun theStoreNeverPassesItsCap() {
        val store = standIns()
        // 64 page covers 768 px square: 2,304 KB each.
        repeat(64) { store.put("list-$it", Picture("page $it", kb = 2_304)) }
        assertTrue("kept ${store.keptKb} KB", store.keptKb <= 16 * 1024)
        assertEquals("page 63", store["list-63"]?.name)
    }

    @Test
    fun theLastPutIsAlwaysTheStandIn() {
        val store = standIns()
        repeat(200) { store.put("list-$it", Picture("row $it", kb = 124)) }
        val page = Picture("page", kb = 2_400)
        store.put("list-7", page)
        assertSame(page, store["list-7"])
        val row = Picture("row again", kb = 124)
        store.put("list-7", row)
        assertSame(row, store["list-7"])
    }

    @Test
    fun anOversizedPictureEmptiesNothingAndReplacesNoStandIn() {
        val store = standIns()
        val rows = (0 until 10).map { Picture("row $it", kb = 124) }
        rows.forEachIndexed { i, row -> store.put("list-$i", row) }
        // 2048 px square: 16 MB, over a quarter of the cap.
        store.put("list-3", Picture("huge", kb = 2048 * 2048 * 4 / 1024))
        rows.forEachIndexed { i, row -> assertSame(row, store["list-$i"]) }
        assertEquals(10 * 124, store.keptKb)
    }

    @Test
    fun aPictureOfAQuarterOfTheCapIsStillKept() {
        val store = standIns()
        // 1024 px square: exactly a quarter.
        val big = Picture("1024 px", kb = 1024 * 1024 * 4 / 1024)
        store.put("list-1", big)
        assertSame(big, store["list-1"])
    }
}
