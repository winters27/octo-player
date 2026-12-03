package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Test

class CrashCutsTest {
    @Test
    fun unitCutsNeverSplitAPair() {
        assertEquals("a", Cuts.cutUnits("a🎵b", 2))
        assertEquals("a🎵", Cuts.cutUnits("a🎵b", 3))
        assertEquals("é", Cuts.cutUnits("éé", 1))
        assertEquals("🎵", Cuts.tailUnits("a🎵", 2))
        assertEquals("", Cuts.tailUnits("a🎵", 1))
    }

    @Test
    fun aWordCutBreaksAtTheLastSpaceWithinTheLimit() {
        assertEquals("one two", Cuts.cutAtWord("one two three", 8))
        assertEquals("short", Cuts.cutAtWord("short", 10))
        assertEquals("abcde", Cuts.cutAtWord("abcdefghij klm", 5))
        assertEquals(" ab", Cuts.cutAtWord(" abc def", 3))
        assertEquals("ab", Cuts.cutAtWord("ab  cd efg", 5))
    }

    @Test
    fun byteCutsCountUtf8AndKeepWholeCharacters() {
        assertEquals(10, Cuts.utf8Size("aé中🎵"))
        assertEquals("aé", Cuts.cutBytes("aé中🎵", 5))
        assertEquals("中", Cuts.cutBytes("中中", 4))
        assertEquals("", Cuts.cutBytes("🎵", 3))
        assertEquals("plain", Cuts.cutBytes("plain", 10))
    }

    @Test
    fun oneLineTrimAndBreaks() {
        assertEquals("a  b c d", Cuts.singleLine(" a\r\nb\tc d "))
        assertEquals("a\nb\nc\nd", Cuts.normalizeBreaks("a\r\nb\rc\nd"))
        assertEquals("a", Cuts.trim("  a 　"))
    }

    @Test
    fun tokensKeepLettersDigitsAndDots() {
        assertEquals("1.14+beta__", Cuts.cleanToken("1.14+beta/é", true, 40))
        assertEquals("1.14_x", Cuts.cleanToken("1.14+x", false, 40))
        assertEquals("abc", Cuts.cleanToken("abcdef", false, 3))
        assertEquals("_a", Cuts.cleanToken("🎵a", false, 5))
    }
}
