package app.winters.octo.catalog

import org.junit.Assert.assertEquals
import org.junit.Test

class KeysTest {
    @Test
    fun accentsAndCaseAreIgnored() {
        assertEquals("beyonce", searchKey("Beyoncé"))
        assertEquals("motley crue", searchKey(" Mötley Crüe "))
    }

    @Test
    fun leadingArticleIsDroppedForSorting() {
        assertEquals("beatles", sortKey("The Beatles"))
        assertEquals("tribe called quest", sortKey("A Tribe Called Quest"))
        // A name that is only an article, or merely starts with the letters, stays whole.
        assertEquals("the", sortKey("The"))
        assertEquals("theory", sortKey("Theory"))
    }

    @Test
    fun naturalKeysOrderNumbersByValue() {
        val names = listOf("Album 10", "Album 2", "The Album 1", "Album 007", "album 2b")
        assertEquals(listOf("The Album 1", "Album 2", "album 2b", "Album 007", "Album 10"), names.sortedBy(::naturalSortKey))
    }

    @Test
    fun asciiFastPathMatchesAccentNormalizationAndHandlesLongDigits() {
        assertEquals("cafe creme", searchKey("café crème"))
        assertEquals("track_01-final!", searchKey("  Track_01-Final! "))
        val wide = listOf("Disk 100000000000", "Disk 99999999999", "Disk 2", "Disk 000")
        assertEquals(listOf("Disk 000", "Disk 2", "Disk 99999999999", "Disk 100000000000"), wide.sortedBy(::naturalSortKey))
    }
}
