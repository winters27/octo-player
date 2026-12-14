package app.winters.octo.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// The server's Outside music mode, read from the extensions it lists.
class OutsideMusicTest {
    @Test
    fun theReportNamesTheMode() {
        assertEquals(OutsideMusic.Unreported, outsideMusicOf(emptyList()))
        assertEquals(OutsideMusic.Unreported, outsideMusicOf(listOf("octoAcquisitions:2", "octoFamily:1")))
        assertEquals(OutsideMusic.Unreported, outsideMusicOf(setOf("octoOutsideMusicX:2")))
        assertEquals(OutsideMusic.Off, outsideMusicOf(listOf("octoOutsideMusic:1")))
        assertEquals(OutsideMusic.StreamOnly, outsideMusicOf(setOf("octoAcquisitions:2", "octoOutsideMusic:2")))
        assertEquals(OutsideMusic.StreamAndSave, outsideMusicOf(listOf("octoOutsideMusic:3")))
    }

    @Test
    fun anythingElseReadsAsStreamAndSave() {
        assertEquals(OutsideMusic.StreamAndSave, outsideMusicOf(listOf("octoOutsideMusic:9")))
        assertEquals(OutsideMusic.StreamAndSave, outsideMusicOf(listOf("octoOutsideMusic:")))
        assertEquals(OutsideMusic.StreamAndSave, outsideMusicOf(listOf("octoOutsideMusic:1", "octoOutsideMusic:2")))
        assertEquals(OutsideMusic.StreamOnly, outsideMusicOf(listOf("octoOutsideMusic:2", "octoOutsideMusic:2")))
    }

    @Test
    fun whatEachModeShowsAndSaves() {
        assertTrue(!OutsideMusic.Off.showsOutside && !OutsideMusic.Off.savesOutside)
        assertTrue(OutsideMusic.StreamOnly.showsOutside && !OutsideMusic.StreamOnly.savesOutside)
        assertTrue(OutsideMusic.StreamAndSave.showsOutside && OutsideMusic.StreamAndSave.savesOutside)
        assertTrue(OutsideMusic.Unreported.showsOutside && OutsideMusic.Unreported.savesOutside)
        assertFalse(OutsideMusic.entries.any { it.savesOutside && !it.showsOutside })
    }
}
