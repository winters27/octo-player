package app.winters.octo.desktop

import app.winters.octo.health.FixStep
import app.winters.octo.health.afterLine
import app.winters.octo.health.runFix
import app.winters.octo.subsonic.LibraryActionResult
import app.winters.octo.subsonic.MergeReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// A run's notice says what the run did; the lines about albums that still
// show apart sit in its details.
class HealthNoticeTest {
    private fun join(id: String) = FixStep.JoinAlbum(id, "Song $id", "lead")

    // Red when the after-lines stay in the notice's own line.
    @Test
    fun theAfterLinesMoveIntoTheDetails() = runBlocking {
        val outcome = runFix(listOf(join("a"), join("b")), { LibraryActionResult(it.id, it.action, "applied", "Done.", merges = "no", mergeReason = "folder") })
        val (words, detail) = noticeWords(outcome.summary(), outcome.tally().afterWords())
        assertEquals("Gave 2 songs their album's tags.", words)
        assertEquals(afterLine(MergeReason.Folder, 1), detail)
    }

    // Red when the details run every reason together on one line again, not one reason to a line.
    @Test
    fun theDetailsSetEachReasonOnALineOfItsOwn() = runBlocking {
        val results = mapOf("a" to "folder", "b" to "libraries")
        val outcome = runFix(listOf(join("a"), join("b")), { LibraryActionResult(it.id, it.action, "applied", "Done.", merges = "no", mergeReason = results.getValue(it.id)) })
        val lines = outcome.tally().afterList()
        assertEquals(listOf(afterLine(MergeReason.Folder, 1), afterLine(MergeReason.Libraries, 1)), lines)
    }

    // Positive twin: a run with nothing apart is its whole summary and no details.
    @Test
    fun aRunWithNothingApartKeepsItsWholeSummary() = runBlocking {
        val outcome = runFix(listOf(join("a")), { LibraryActionResult(it.id, it.action, "applied", "Done.", merges = "yes") })
        val (words, detail) = noticeWords(outcome.summary(), outcome.tally().afterWords())
        assertEquals("Moved 1 song onto their album.", words)
        assertNull(detail)
        // A custom line that does not end with the after-lines is left as it is.
        assertEquals("Deleted it" to null, noticeWords("Deleted it", afterLine(MergeReason.Folder, 1)))
    }
}
