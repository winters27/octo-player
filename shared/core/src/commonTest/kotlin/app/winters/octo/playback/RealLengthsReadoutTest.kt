package app.winters.octo.playback

import kotlin.test.Test
import kotlin.test.assertEquals

// The memory log reads how many real lengths are kept from one count the
// lengths keep up to date, and the cap is the number every app uses.
class RealLengthsReadoutTest {
    @Test
    fun theKeptCountFollowsEachLearn() {
        val lengths = RealLengths()
        lengths.learn("a", listedMs = 100_000, playerMs = 200_000)
        lengths.learn("b", listedMs = 100_000, playerMs = 200_000)
        assertEquals(2, RealLengths.kept.get())
        // Learned again with the same length: nothing changes.
        lengths.learn("a", listedMs = 100_000, playerMs = 200_000)
        assertEquals(2, RealLengths.kept.get())
        assertEquals(5_000, REAL_LENGTHS_KEPT)
    }
}
