package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeedlesTest {
    @Test
    fun serversComeFirstEachHostBeforeItsParentThenUsersDevicesAndComputers() {
        val out = Needles.from(
            NeedleCandidates(listOf("music.example.com", "nas"), listOf("brandon_w"), listOf("Brandon's Pixel"), listOf("DESKTOP-4F2K")),
            "Pixel 8 Pro",
            "fedora",
        )
        assertEquals(
            listOf("server:music.example.com", "server:example.com", "server:nas", "user:brandon_w", "user:Brandon's Pixel", "user:DESKTOP-4F2K"),
            out,
        )
    }

    @Test
    fun shortValuesCodeWordsGenericDevicesAndTheOsIdAreDropped() {
        val out = Needles.from(
            NeedleCandidates(listOf("ab", "Octo"), listOf("Admin", "OWNER"), listOf("iPhone", "Octo device", "Octo for Linux", "Pixel 8"), listOf("fedora")),
            "Pixel 8 Pro",
            "fedora",
        )
        assertEquals(emptyList<String>(), out)
    }

    @Test
    fun aValueAlreadyKeptInAnyCaseIsNotKeptTwice() {
        assertEquals(listOf("user:brandon_w"), Needles.from(NeedleCandidates(emptyList(), listOf("brandon_w", "BRANDON_W"), emptyList(), emptyList())))
    }

    @Test
    fun codeWordsAreComparedAsAsciiOnly() {
        assertTrue(Needles.asciiEquals("ADMIN", "admin"))
        assertFalse(Needles.asciiEquals("\u212A", "k"))
        assertFalse(Needles.usable("ab"))
        assertFalse(Needles.usable("  Server "))
        assertTrue(Needles.usable("brandon_w"))
    }

    @Test
    fun aFolderNeedsARootAndALevelBelowIt() {
        assertEquals("/srv/media", Needles.cleanFolder(" /srv/media/ "))
        assertEquals("C:\\Users\\Mary", Needles.cleanFolder("C:\\Users\\Mary\\"))
        assertEquals("\\\\nas\\music", Needles.cleanFolder("\\\\nas\\music"))
        assertNull(Needles.cleanFolder("/"))
        assertNull(Needles.cleanFolder("C:\\"))
        assertNull(Needles.cleanFolder("relative/path"))
        assertNull(Needles.cleanFolder(""))
    }

    @Test
    fun aParentDomainNeedsThreeLabelsAndIsNeverAnIpNumber() {
        assertEquals("example.co.uk", Needles.parentDomain("music.example.co.uk"))
        assertNull(Needles.parentDomain("example.com"))
        assertNull(Needles.parentDomain("10.0.0.5"))
        assertNull(Needles.parentDomain("a..b.c"))
    }

    @Test
    fun theValueOfAnEntryDropsItsMark() {
        assertEquals("a.b", Needles.valueOf("server:a.b"))
        assertEquals("bw x", Needles.valueOf("user:bw x"))
        assertEquals("plain", Needles.valueOf("plain"))
    }
}
