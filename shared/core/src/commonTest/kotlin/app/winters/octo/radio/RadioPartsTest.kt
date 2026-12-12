package app.winters.octo.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

// A radio mixed in two parts keeps the discovery share of a radio mixed at
// once: the first part makes at most ten picks, the rest the others.
class RadioPartsTest {
    private val now = 1_800_000_000_000L

    private fun song(id: String, artist: String) = RadioSong(id, id, listOf(artist), "al-$id", listOf("Rock"), 1995, 200_000)

    @Test
    fun theDiscoveryShareHoldsAcrossBothPartsOfARadio() {
        val seed = song("seed", "Seed")
        val library = (0 until 60).map { song("lib$it", "L$it") }
        val outside = (0 until 50).map { song("out$it", "O$it") }
        val suggested = library.take(50).zip(outside).flatMap { (owned, found) -> listOf(found, owned) }
        val firstPart = suggested.take(10)
        val tuning = RadioTuning(discoveryPercent = 50)
        repeat(20) { run ->
            val random = Random(run)
            val head = radioMix(
                RadioInput(listOf(seed), listOf(seed) + library, firstPart, listOf(seed), now = now, tuning = tuning),
                firstRadioPicks(50),
                random,
            )
            val rest = radioMix(
                RadioInput(listOf(seed), listOf(seed) + library, suggested, listOf(seed) + head, head.mapTo(HashSet()) { it.id }, now, tuning),
                50 - head.size,
                random,
            )
            val radio = head + rest
            val share = radio.count { it.id.startsWith("out") }.toDouble() / radio.size
            assertEquals(50, radio.size)
            assertEquals(radio.size, radio.distinctBy { it.id }.size)
            assertTrue("run $run: $share", share in 0.4..0.6)
        }
    }

    @Test
    fun theFirstPartMakesAtMostTenPicks() {
        assertEquals(10, firstRadioPicks(50))
        assertEquals(4, firstRadioPicks(4))
    }
}
