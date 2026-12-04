package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectorLinesTest {
    @Test
    fun aLineIsAClosedWordAndACount() {
        assertEquals("2026-12-03T10:00:00 collector stored n=2", CollectorLines.line("2026-12-03T10:00:00", CollectorEvent.Stored, 2))
        assertEquals("2026-12-03T10:00:00 collector write_failed n=0", CollectorLines.line("2026-12-03T10:00:00", CollectorEvent.WriteFailed, 0))
    }

    @Test
    fun everyWordIsLowercaseLettersAndUnderscoresOnly() {
        CollectorEvent.entries.forEach { assertTrue(it.word, Regex("[a-z_]+").matches(it.word)) }
        assertEquals(8, CollectorEvent.entries.size)
    }
}
