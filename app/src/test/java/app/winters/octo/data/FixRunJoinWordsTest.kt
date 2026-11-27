package app.winters.octo.data

import app.winters.octo.catalog.WorkOwners
import app.winters.octo.health.FixStep
import app.winters.octo.health.afterLine
import app.winters.octo.listening.timed
import app.winters.octo.subsonic.LibraryActionResult
import app.winters.octo.subsonic.MergeReason
import app.winters.octo.testing.openTestCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// A run of joins through the phone's run book says, in its Done summary, which
// albums still show apart and why.
@RunWith(RobolectricTestRunner::class)
class FixRunJoinWordsTest {
    private val db = openTestCatalog()

    @After
    fun close() = db.close()

    private fun join(id: String, lead: String) = FixStep.JoinAlbum(id, "Song $id", lead)

    // Red on a run book that tallies the join as "moved" whatever the server said.
    @Test
    fun aRunOfJoinsNamesTheAlbumsThatStillShowApart() = timed(60) {
        val runs = FixRuns(db, WorkOwners(), 100)
        val steps = listOf(join("a", "l1"), join("b", "l1"), join("c", "l2"))
        val done = runs.run(stepsOf(steps), send = { step ->
            LibraryActionResult(step.id, step.action, "applied", merges = if (step.id == "c") "yes" else "no", mergeReason = if (step.id == "c") null else "folder")
        })
        assertEquals("Gave 3 songs their album's tags. " + afterLine(MergeReason.Folder, 1), done.summary())
    }

    // Positive twin: every song shows with its album, and the line is today's.
    @Test
    fun aRunOfJoinsThatMergeIsMovedAndSaysNothingMore() = timed(60) {
        val runs = FixRuns(db, WorkOwners(), 100)
        val done = runs.run(stepsOf(listOf(join("a", "l1"), join("b", "l1"))), send = { step ->
            LibraryActionResult(step.id, step.action, "applied", merges = "yes")
        })
        assertEquals("Moved 2 songs onto their album.", done.summary())
    }
}
