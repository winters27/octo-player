package app.winters.octo.health

import app.winters.octo.subsonic.LIBRARY_JOIN_MERGES
import app.winters.octo.subsonic.LibraryActionResult
import app.winters.octo.subsonic.MergeReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

// What a run of joins says when the server tells whether each song shows with
// its album: the head, the after-lines, and which answers count as unchanged.
// Each scenario is run twice, step by step as the phone tallies and as the
// desktop's whole run does; both must say the same.
class FixTallyJoinTest {
    private fun join(id: String, lead: String) = FixStep.JoinAlbum(id, "Song $id", lead)

    private fun applied(step: FixStep, merges: String? = null, reason: String? = null) =
        LibraryActionResult(step.id, step.action, "applied", "Done.", merges = merges, mergeReason = reason)

    private fun skipped(step: FixStep, detail: String, unchanged: Boolean = false, merges: String? = null, reason: String? = null) =
        LibraryActionResult(step.id, step.action, "skipped", detail, unchanged = unchanged, merges = merges, mergeReason = reason)

    private suspend fun summaryOf(steps: List<FixStep>, answer: (FixStep) -> LibraryActionResult): String {
        var tally = FixTally()
        for (step in steps) tally = tally.plus(step, sendStep(step, { answer(it) }, { it.message.orEmpty() }))
        val whole = runFix(steps, { answer(it) }).summary()
        assertEquals("the phone's tally and the desktop's run say the same", tally.summary(), whole)
        return whole
    }

    private val folder = "your library server groups albums by folder. Put each album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."

    @Test
    fun aJoinSendsTheMergesMarker() {
        assertEquals(mapOf("like" to "l", LIBRARY_JOIN_MERGES to "1"), join("a", "l").with)
    }

    // Red on today's tally, which reads "moved" for a join the server says still shows apart.
    @Test
    fun joinsThatStillShowApartAreGivenTagsNotMovedAndSayWhy() = runTest {
        val steps = listOf(join("a", "l"), join("b", "l"))
        assertEquals(
            "Gave 2 songs their album's tags. 1 album still shows apart: $folder",
            summaryOf(steps) { applied(it, "no", "folder") },
        )
    }

    // Positive twin: every song shows with its album, nothing more is said.
    @Test
    fun joinsThatMergeAreMovedAndAddNothing() = runTest {
        assertEquals("Moved 2 songs onto their album.", summaryOf(listOf(join("a", "l"), join("b", "l"))) { applied(it, "yes") })
    }

    // Red when an older server's join, which says nothing about the album, reads as given tags.
    @Test
    fun anOlderServersJoinsReadAsTheyAlwaysDid() = runTest {
        assertEquals("Moved 1 song onto their album.", summaryOf(listOf(join("a", "l"))) { applied(it) })
    }

    // Red when two songs joined onto one lead count as two albums.
    @Test
    fun anAlbumIsCountedOncePerLeadAndEachReasonHasItsLine() = runTest {
        val steps = listOf(join("a", "l1"), join("b", "l1"), join("c", "l2"), join("d", "l3"))
        val said = summaryOf(steps) { step ->
            when (step.id) {
                "c" -> applied(step, "no", "releaseIds")
                "d" -> applied(step, "no", "folderOnly")
                else -> applied(step, "no", "folder")
            }
        }
        assertEquals(
            "Gave 4 songs their album's tags. " +
                afterLine(MergeReason.Folder, 1) + " " +
                afterLine(MergeReason.FolderOnly, 1) + " " +
                afterLine(MergeReason.ReleaseIds, 1),
            said,
        )
        val two = summaryOf(listOf(join("a", "l1"), join("b", "l2"))) { applied(it, "no", "folder") }
        assertEquals("Gave 2 songs their album's tags. 2 albums still show apart: $folder", two)
    }

    @Test
    fun anAlbumWhoseSongsDisagreeIsCountedAtItsWorst() = runTest {
        val steps = listOf(join("a", "l"), join("b", "l"))
        val said = summaryOf(steps) { if (it.id == "a") applied(it, "yes") else applied(it, "no", "releaseIds") }
        assertEquals("Gave 2 songs their album's tags. " + afterLine(MergeReason.ReleaseIds, 1), said)
    }

    // A join that could not tell, or a reason this app does not know, gets the
    // general line; a "no" with no reason at all gets none, as on the server.
    @Test
    fun anAnswerTheServerCouldNotGiveAReasonForGetsTheGeneralLine() = runTest {
        val unknown = "Gave 1 song their album's tags. $UNSURE_AFTER"
        assertEquals(unknown, summaryOf(listOf(join("a", "l"))) { applied(it, "unknown") })
        assertEquals(unknown, summaryOf(listOf(join("a", "l"))) { applied(it, "maybe") })
        assertEquals(unknown, summaryOf(listOf(join("a", "l"))) { applied(it, "no", "weather") })
        assertEquals("Gave 1 song their album's tags.", summaryOf(listOf(join("a", "l"))) { applied(it, "no") })
    }

    // Red when a join that wrote nothing and could not tell adds the general
    // line: only a join that wrote can leave its album in doubt.
    @Test
    fun anUnchangedJoinThatCouldNotTellAddsNoLine() = runTest {
        val steps = listOf(join("a", "l1"), join("b", "l2"))
        val said = summaryOf(steps) { if (it.id == "a") applied(it, "yes") else skipped(it, "Same.", unchanged = true, merges = "unknown") }
        assertEquals("Moved 1 song onto their album.", said)
        assertEquals("Nothing needed changing.", summaryOf(listOf(join("b", "l2"))) { skipped(it, "Same.", unchanged = true, merges = "unknown") })
    }

    // Red when the head reads from any join's "no": a cross-library skip beside
    // an unchanged join that merged is not an album whose tags already matched.
    @Test
    fun aCrossLibrarySkipBesideAnUnchangedJoinNeededNothing() = runTest {
        val said = summaryOf(listOf(join("a", "l1"), join("b", "l2"))) {
            if (it.id == "a") skipped(it, CROSS_LIBRARY_LINE, merges = "no", reason = "libraries") else skipped(it, "Same.", unchanged = true, merges = "yes")
        }
        assertEquals("Nothing needed changing. " + afterLine(MergeReason.Libraries, 1), said)
    }

    // Red when an album whose songs answered two reasons is counted under one of them.
    @Test
    fun anAlbumWhoseSongsAnswerTwoReasonsIsCountedUnderBoth() = runTest {
        val said = summaryOf(listOf(join("a", "l"), join("b", "l"))) { if (it.id == "a") applied(it, "no", "folder") else applied(it, "no", "releaseIds") }
        assertEquals("Gave 2 songs their album's tags. " + afterLine(MergeReason.Folder, 1) + " " + afterLine(MergeReason.ReleaseIds, 1), said)
    }

    // Red on today's tally: "Nothing needed changing" hides that the album still shows apart.
    @Test
    fun unchangedJoinsOfAnAlbumStillApartSayTheTagsMatchedAndWhyItShowsApart() = runTest {
        val said = summaryOf(listOf(join("a", "l"))) {
            skipped(it, "Nothing to change: its album tags match the album's. Your library server groups albums only by folder, so it still shows apart.", true, "no", "folderOnly")
        }
        assertEquals("The album tags already matched. " + afterLine(MergeReason.FolderOnly, 1), said)
    }

    @Test
    fun unchangedJoinsOfAnAlbumThatShowsTogetherSayNothingNeededChanging() = runTest {
        assertEquals(
            "Nothing needed changing.",
            summaryOf(listOf(join("a", "l"))) { skipped(it, "Nothing to change: its album tags match the album's.", true, "yes") },
        )
        // An older server's unchanged join: its own words, found by the old rule.
        assertEquals("Nothing needed changing.", summaryOf(listOf(join("a", "l"))) { skipped(it, "Its album tags already match.") })
    }

    // The flag counts a skipped join as unchanged even when its words hold none of the old markers.
    @Test
    fun theServersUnchangedFlagCountsEvenWithNoMarkerWords() = runTest {
        assertEquals("Nothing needed changing.", summaryOf(listOf(join("a", "l"))) { skipped(it, "Same tags on both.", unchanged = true) })
    }

    // The old-app line has none of the old markers: it is a failure, with its words.
    @Test
    fun theOldAppLineIsAFailureWithItsWordsAndNoAfterLine() = runTest {
        assertEquals(
            "Nothing was done. Song a: Join it on Octo's dashboard.",
            summaryOf(listOf(join("a", "l"))) { skipped(it, "Join it on Octo's dashboard.") },
        )
    }

    // Cross-library albums are left out beforehand; one that is sent anyway is
    // apart, not failed: the after-line says it once, and it is not counted
    // among what could not be done. Red when it reads as a failure.
    @Test
    fun aCrossLibraryAnswerIsApartAndSaidOnceByTheAfterLine() = runTest {
        assertEquals(
            "Nothing was done. " + afterLine(MergeReason.Libraries, 1),
            summaryOf(listOf(join("a", "l"))) { skipped(it, CROSS_LIBRARY_LINE, merges = "no", reason = "libraries") },
        )
    }

    // Joins count target steps only: an undo that the server answers with merges changes nothing.
    @Test
    fun anUndoNeverAddsAnAfterLine() = runTest {
        assertEquals("Undid the changes to 1 song.", summaryOf(listOf(FixStep.Undo("a", "A"))) { applied(it, "no", "folder") })
    }

    // Red when the desktop's notice cannot get the after-lines apart from the summary.
    @Test
    fun theAfterLinesAreAlsoGivenApartFromTheSummary() = runTest {
        val outcome = runFix(listOf(join("a", "l")), { applied(it, "no", "folder") })
        val after = outcome.tally().afterWords()
        assertEquals("1 album still shows apart: $folder", after)
        assertEquals("Gave 1 song their album's tags. $after", outcome.summary())
        assertEquals("", runFix(listOf(join("a", "l")), { applied(it, "yes") }).tally().afterWords())
    }

    @Test
    fun theLibrariesLineReadsWhenAnAlbumIsAfterAllCrossLibrary() {
        assertEquals(
            "1 album still shows apart: their songs are in different libraries on your server, so they cannot become one album there.",
            afterLine(MergeReason.Libraries, 1),
        )
        assertEquals(emptyList<String>(), afterLines(emptyMap(), unsure = false))
    }

    // Red when the after-lines go back to one string, so a window cannot set each reason
    // apart, or the summary stops being the lines joined with a space.
    @Test
    fun eachReasonAnAlbumStillShowsApartIsItsOwnLineAndTheSummaryJoinsThem() {
        val lines = afterLines(mapOf(MergeReason.Folder to 1, MergeReason.Libraries to 2), unsure = true)
        assertEquals(listOf(afterLine(MergeReason.Folder, 1), afterLine(MergeReason.Libraries, 2), UNSURE_AFTER), lines)
        val tally = FixTally(joined = 1, apart = mapOf(MergeReason.Folder to setOf("a"), MergeReason.Libraries to setOf("b", "c")), unsure = true)
        assertEquals(listOf("Moved 1 song onto their album.") + lines, tally.summaryLines())
        assertEquals(tally.summaryLines().joinToString(" "), tally.summary())
        assertEquals(lines.joinToString(" "), tally.afterWords())
        // Red when the details lose the one-line-per-reason list the notice sets on lines of their own.
        assertEquals(lines, tally.afterList())
        // A run with nothing apart is its one line.
        assertEquals(listOf("Moved 1 song onto their album."), FixTally(joined = 1).summaryLines())
    }
}
