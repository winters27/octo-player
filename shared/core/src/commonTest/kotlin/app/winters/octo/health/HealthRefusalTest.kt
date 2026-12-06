package app.winters.octo.health

import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.subsonic.LibraryActions
import app.winters.octo.subsonic.SplitNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Who can fix a check (no username first, then unknown or owner only, then an
// admin's blockers, then a listener's), and the words for it.
class HealthRefusalTest {
    private val everything = listOf("remove", "restore", "retag", "undo", "joinAlbum", "lookup", "cover", "upgrade")

    private fun actions(
        names: List<String> = everything,
        enabled: Boolean = true,
        allowed: Boolean = true,
        dryRun: Boolean = false,
        admin: Boolean = true,
        adminKnown: Boolean = true,
        personalEdits: Boolean = false,
        caller: String = "named",
        upgrade: String? = null,
        sources: String = "",
    ) = ActionsRead.Read(
        LibraryActions(
            enabled = enabled, allowed = allowed, dryRun = dryRun, actions = names, admin = admin, adminKnown = adminKnown,
            personalEdits = personalEdits, caller = caller, upgrade = upgrade, upgradeSources = sources,
        ),
    )

    private fun refusals(read: ActionsRead) = HealthCheck.entries.associateWith { refusalFor(it, read) }

    @Test
    fun aServerThatIsNotOctoSaysNothingAboutFixing() {
        assertTrue(refusals(ActionsRead.NotOcto).values.all { it == null })
    }

    // The read not answered or failed: unknown for every check.
    @Test
    fun aReadNotAnsweredOrFailedIsUnknownForEveryCheck() {
        for (read in listOf(ActionsRead.NotRead, ActionsRead.Failed)) assertTrue(refusals(read).values.all { it == Refusal.Unknown })
    }

    @Test
    fun aSignInWithNoUsernameIsToldToSignInWhateverTheCheck() {
        val unnamed = refusals(actions(caller = "unnamed"))
        assertTrue(unnamed.toString(), unnamed.values.all { it == Refusal.NoUsername })
        assertEquals("Sign in with your username to fix these here.", Refusal.NoUsername.words(HealthCheck.NoYear))
    }

    // A listener is told only the owner can, except for No length, which a
    // listener may ask for when it is on.
    @Test
    fun aListenerIsToldOnlyTheOwnerCanFixExceptForNoLength() {
        val listener = refusals(actions(admin = false, upgrade = "on"))
        for ((check, refusal) in listener) {
            if (check == HealthCheck.NoLength) assertNull(refusal) else assertEquals(check.name, Refusal.OwnerOnly, refusal)
        }
    }

    @Test
    fun anAdminTheServerCouldNotPlaceIsToldUnknownNotOwnerOnly() {
        val unplaced = refusals(actions(admin = false, adminKnown = false, upgrade = "on"))
        for ((check, refusal) in unplaced) {
            if (check == HealthCheck.NoLength) assertNull(refusal) else assertEquals(check.name, Refusal.Unknown, refusal)
        }
    }

    @Test
    fun aFreshServerNamesEveryThingInTheAdminsWay() {
        val fresh = actions(names = emptyList(), enabled = false, allowed = false, dryRun = true)
        val refusal = refusalFor(HealthCheck.Duplicates, fresh)
        assertEquals(Refusal.AdminBlockers(off = true, actionOff = true, notAllowed = true, rehearsal = true), refusal)
        assertEquals(
            "To fix these copies here, open Library actions on Octo's dashboard and turn library actions and the Delete action on, " +
                "add yourself to the allowed list and turn rehearsal off.",
            refusal!!.words(HealthCheck.Duplicates),
        )
    }

    @Test
    fun oneBlockerReadsWithNoCommaAndTwoWithAnAnd() {
        val deleteOff = refusalFor(HealthCheck.Duplicates, actions(names = everything - "remove"))
        assertEquals(
            "To fix these copies here, open Library actions on Octo's dashboard and turn on the Delete action.",
            deleteOff!!.words(HealthCheck.Duplicates),
        )
        val two = refusalFor(HealthCheck.Duplicates, actions(names = everything - "remove", allowed = false))
        assertEquals(
            "To fix these copies here, open Library actions on Octo's dashboard and turn on the Delete action and add yourself to the allowed list.",
            two!!.words(HealthCheck.Duplicates),
        )
        val betterOff = refusalFor(HealthCheck.NoLength, actions(enabled = false, upgrade = "off"))
        assertEquals(
            "To find better copies of these songs here, open Library actions on Octo's dashboard and turn library actions and the Better quality action on.",
            betterOff!!.words(HealthCheck.NoLength),
        )
    }

    @Test
    fun anAdminWithNoSourceIsToldWhichSourcesAreNeeded() {
        val named = refusalFor(HealthCheck.NoLength, actions(upgrade = "noSource", sources = "Soulseek or Lidarr"))
        assertEquals(Refusal.NoSource("Soulseek or Lidarr"), named)
        assertEquals("Finding a higher quality copy needs Soulseek or Lidarr set up on this server.", named!!.words(HealthCheck.NoLength))
        assertEquals(
            "Finding a higher quality copy needs a download source set up on this server.",
            refusalFor(HealthCheck.NoLength, actions(upgrade = "noSource"))!!.words(HealthCheck.NoLength),
        )
    }

    @Test
    fun anActionNoSettingCanFixIsSaidPlainly() {
        assertEquals(Refusal.CannotCovers, refusalFor(HealthCheck.NoCover, actions(names = everything - "cover")))
        assertEquals(Refusal.CannotTags, refusalFor(HealthCheck.NoYear, actions(names = everything - "retag")))
        assertEquals(Refusal.CannotTags, refusalFor(HealthCheck.SplitAlbums, actions(names = everything - "joinAlbum")))
        assertEquals(Refusal.CannotTags, refusalFor(HealthCheck.NoTrackNumber, actions(names = everything - "lookup")))
        // Positive twin: everything there, nothing refused.
        assertTrue(refusals(actions(upgrade = "on")).values.all { it == null })
    }

    @Test
    fun aListenerAskingForBetterCopiesIsToldWhatStopsThem() {
        fun listener(check: HealthCheck = HealthCheck.NoLength, enabled: Boolean = true, allowed: Boolean = true, dryRun: Boolean = false, upgrade: String? = "on", sources: String = "") =
            refusalFor(check, actions(admin = false, enabled = enabled, allowed = allowed, dryRun = dryRun, upgrade = upgrade, sources = sources))
        assertEquals(Refusal.OffListener, listener(enabled = false))
        assertEquals(Refusal.NotListedListener, listener(allowed = false))
        assertEquals(Refusal.RehearsalListener, listener(dryRun = true))
        assertEquals(Refusal.ActionOffListener, listener(upgrade = "off"))
        assertEquals(Refusal.NoSourceListener("Soulseek"), listener(upgrade = "noSource", sources = "Soulseek"))
        assertEquals("Your server's owner has not set up Soulseek here.", listener(upgrade = "noSource", sources = "Soulseek")!!.words(HealthCheck.NoLength))
        assertNull(listener())
    }

    // An older server that leaves out whether Better quality is on and does
    // not list the action: songs with no length are Unknown for an admin and a
    // listener, never "turn Better quality on"; the other checks are offered.
    @Test
    fun anOlderServerThatDoesNotSayWhetherBetterQualityIsOnIsUnknownForSongsWithNoLength() {
        val silent = everything - "upgrade"
        assertEquals(Refusal.Unknown, refusalFor(HealthCheck.NoLength, actions(names = silent)))
        assertEquals(Refusal.Unknown, refusalFor(HealthCheck.NoLength, actions(names = silent, admin = false)))
        assertNull(refusalFor(HealthCheck.Duplicates, actions(names = silent)))
        assertNull(refusalFor(HealthCheck.SplitAlbums, actions(names = silent)))
    }

    @Test
    fun aPageThatMixesSongsNamesWhichSongsTheRefusalIsAbout() {
        assertEquals(
            "Songs on your Octo server: only your server's owner can fix these copies, from Library health in the Octo app or on Octo's dashboard.",
            Refusal.OwnerOnly.sentence(HealthCheck.Duplicates, mixed = true),
        )
        assertEquals(
            "Only your server's owner can fix these copies, from Library health in the Octo app or on Octo's dashboard.",
            Refusal.OwnerOnly.sentence(HealthCheck.Duplicates),
        )
    }

    @Test
    fun theHandLineFollowsHowTheServerGroupsAlbums() {
        val tags = "By hand: Give every song of the album the same album title, album artist, year and MusicBrainz release id with a tag editor, then let the server rescan."
        val folder = "By hand: Put the album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."
        val only = "By hand: Put the album's songs in one folder, then let the server rescan."
        assertEquals(tags, HealthCheck.SplitAlbums.handLine(AlbumRule.Tags))
        assertEquals(folder, HealthCheck.SplitAlbums.handLine(AlbumRule.Folder))
        assertEquals(folder, HealthCheck.SplitAlbums.handLine(AlbumRule.Unknown))
        assertEquals(only, HealthCheck.SplitAlbums.handLine(AlbumRule.FolderOnly))
        // A server that has not said how it groups albums: today's advice.
        assertEquals("By hand: ${HealthCheck.SplitAlbums.advice()}", HealthCheck.SplitAlbums.handLine(null))
        // Other checks keep today's advice, whatever the rule.
        assertEquals("By hand: ${HealthCheck.Duplicates.advice()}", HealthCheck.Duplicates.handLine(AlbumRule.Tags))
    }

    @Test
    fun aPageSaysWhatTheFixesDoOrWhyNotAndTheHandLineApart() {
        val check = HealthCheck.NoYear
        val offered = checkWords(check, null, null, fixable = true)
        assertEquals("${check.meaning()} ${check.fixMeaning(2)}", offered.primary)
        assertNull(offered.hand)
        // A local-only page, or a server that is not Octo: today's advice, no hand line.
        val plain = checkWords(check, null, null, fixable = false)
        assertEquals("${check.meaning()} ${check.advice()}", plain.primary)
        assertNull(plain.hand)
        val refused = checkWords(check, Refusal.OwnerOnly, null, fixable = false)
        assertEquals("${check.meaning()} ${Refusal.OwnerOnly.sentence(check)}", refused.primary)
        assertEquals("By hand: ${check.advice()}", refused.hand)
        assertEquals(HealthCheck.SplitAlbums.handLine(AlbumRule.Folder), checkWords(HealthCheck.SplitAlbums, Refusal.OwnerOnly, AlbumRule.Folder, false).hand)
        // No refusal and nothing offered: the advice follows the server's rule too.
        val split = HealthCheck.SplitAlbums
        assertEquals("${split.meaning()} ${split.handAdvice(AlbumRule.FolderOnly)}", checkWords(split, null, AlbumRule.FolderOnly, false).primary)
    }

    // Red when a check with one finding still says "these", or albums all kept apart by libraries
    // are still sent to folders and release ids by hand.
    @Test
    fun aPageSaysThisForOneFindingAndMovesAlbumsKeptApartByLibrariesIntoOne() {
        val one = checkWords(HealthCheck.NoLength, Refusal.OwnerOnly, null, fixable = false, count = 1)
        assertTrue(one.primary, one.primary.endsWith("Only your server's owner can find a better copy of this song, from Library health in the Octo app or on Octo's dashboard."))
        val many = checkWords(HealthCheck.NoLength, Refusal.OwnerOnly, null, fixable = false, count = 3)
        assertTrue(many.primary, many.primary.contains("find better copies of these songs"))
        // Copies stay plural.
        assertTrue(checkWords(HealthCheck.Duplicates, Refusal.Unknown, null, fixable = false, count = 1).primary.contains("fix these copies"))
        val move = "Move each album's songs into one library, then let the server rescan."
        val split = HealthCheck.SplitAlbums
        assertEquals("By hand: $move", checkWords(split, Refusal.OwnerOnly, AlbumRule.Folder, false, crossLibrary = true).hand)
        assertEquals(split.handLine(AlbumRule.Folder), checkWords(split, Refusal.OwnerOnly, AlbumRule.Folder, false).hand)
        assertEquals("${split.meaning(2, crossLibrary = true)} $move", checkWords(split, null, AlbumRule.Folder, false, crossLibrary = true).primary)
        // One album: "this album" and "the album's songs".
        assertEquals("By hand: Move the album's songs into one library, then let the server rescan.", checkWords(split, Refusal.OwnerOnly, AlbumRule.Folder, false, count = 1, crossLibrary = true).hand)
        assertTrue(checkWords(split, null, AlbumRule.Folder, false, count = 1, crossLibrary = true).primary.startsWith("This album shows up as more than one album, because its songs are in different libraries"))
        // A mixed page keeps the tags sentence.
        assertEquals(split.meaning(), checkWords(split, Refusal.OwnerOnly, AlbumRule.Folder, false).primary.substringBefore(" Only your server's owner"))
        // Only split albums have the library advice.
        assertEquals(HealthCheck.NoYear.handLine(null), checkWords(HealthCheck.NoYear, Refusal.OwnerOnly, null, false, crossLibrary = true).hand)
    }

    // Red when the page's own meaning sentence says "these" for one finding. The words are the
    // server's `meaning_for` for one finding.
    @Test
    fun aCheckWithOneFindingMeansThisSongOrThisAlbum() {
        assertEquals("This album shows up as more than one album, because its songs' tags do not agree.", HealthCheck.SplitAlbums.meaning(1))
        assertEquals("This song has no year, so year filters leave it out and it sorts last by year.", HealthCheck.NoYear.meaning(1))
        assertEquals("This song has no picture, so it shows a blank square.", HealthCheck.NoCover.meaning(1))
        assertEquals("The server could not tell how long this song is, which usually means the file is damaged or cut short.", HealthCheck.NoLength.meaning(1))
        for (check in HealthCheck.entries) {
            assertEquals(check.meaning(), check.meaning(2))
            assertEquals(check.meaning(), check.meaning(0))
        }
        assertEquals(HealthCheck.Duplicates.meaning(), HealthCheck.Duplicates.meaning(1))
        assertEquals(HealthCheck.NoAlbumArtist.meaning(), HealthCheck.NoAlbumArtist.meaning(1))
        // And the page says it: with a refusal, without one, and while waiting for the server.
        assertTrue(checkWords(HealthCheck.NoGenre, Refusal.OwnerOnly, null, false, count = 1).primary.startsWith(HealthCheck.NoGenre.meaning(1)))
        assertTrue(checkWords(HealthCheck.NoGenre, null, null, true, count = 1).primary.startsWith(HealthCheck.NoGenre.meaning(1)))
        assertTrue(checkWords(HealthCheck.NoGenre, null, null, true).primary.startsWith(HealthCheck.NoGenre.meaning()))
    }

    // Red when an album kept apart by libraries guesses "something else" again, or loses the
    // differences that can be named.
    @Test
    fun anAlbumKeptApartByLibrariesNamesOnlyRealDifferences() {
        fun album(vararg differences: AlbumDifferenceValues) =
            SplitAlbum("Mezzanine", "Massive Attack", listOf(AlbumPart("a", listOf(1)), AlbumPart("b", listOf(2))), differences.toList())
        val other = AlbumDifferenceValues(AlbumDifference.Other, emptyList())
        val year = AlbumDifferenceValues(AlbumDifference.Year, listOf("1998", "1999"))
        assertEquals("", album(other).crossLibrarySummary())
        assertEquals("", album().crossLibrarySummary())
        assertEquals(year.words(), album(other, year).crossLibrarySummary())
        assertEquals(album(year).summary(), album(year).crossLibrarySummary())
        assertTrue(album(other).summary().startsWith("Something else in the tags differs"))
    }

    @Test
    fun aSplitAlbumWhoseOnlyDifferenceIsSomethingElseSaysItsPartsAreInDifferentFolders() {
        val album = SplitAlbum(
            "Mezzanine", "Massive Attack", listOf(AlbumPart("a", listOf(1)), AlbumPart("b", listOf(2))),
            listOf(AlbumDifferenceValues(AlbumDifference.Other, emptyList())),
        )
        assertEquals(SPLIT_BY_FOLDER, album.summary(AlbumRule.Folder))
        // A server that groups only by folder: the line is true there too.
        assertEquals(SPLIT_BY_FOLDER, album.summary(AlbumRule.FolderOnly))
        // Red when the folder line shows for a rule that groups by tags, or one not said.
        assertEquals(AlbumDifferenceValues(AlbumDifference.Other, emptyList()).words(), album.summary(AlbumRule.Tags))
        assertEquals(album.summary(), album.summary(AlbumRule.Unknown))
        assertEquals(album.summary(), album.summary(null))
        // Another difference as well: the folder line does not hide it.
        val more = album.copy(differences = listOf(AlbumDifferenceValues(AlbumDifference.Year, listOf("1998", "1999")), AlbumDifferenceValues(AlbumDifference.Other, emptyList())))
        assertEquals(more.summary(), more.summary(AlbumRule.Folder))
    }

    @Test
    fun theJoinSheetsRuleLineIsOnlyForAlbumsGroupedByFolder() {
        assertTrue(joinRuleLine(AlbumRule.Folder)!!.startsWith("Your library server groups albums by folder."))
        assertTrue(joinRuleLine(AlbumRule.FolderOnly)!!.startsWith("Your library server groups albums only by folder."))
        assertNull(joinRuleLine(AlbumRule.Tags))
        assertNull(joinRuleLine(AlbumRule.Unknown))
        assertNull(joinRuleLine(null))
    }

    // splitNotes

    private fun note(vararg songs: String, reason: String = "crossLibrary") = SplitNote(songs.toList(), reason)

    @Test
    fun aRowTakesTheNoteItsServerIdsOverlap() {
        val index = CrossLibraryIndex(listOf(note("a", "b"), note("x", "y")))
        assertTrue(index.covers(listOf("b", "q")))
        assertTrue(index.covers(listOf("x")))
        assertFalse(index.covers(listOf("q", "r")))
        assertFalse(index.covers(emptyList()))
    }

    // Red when a row overlapping two notes takes the first.
    @Test
    fun aRowOverlappingTwoNotesTakesNone() {
        val index = CrossLibraryIndex(listOf(note("a", "b"), note("x", "y")))
        assertFalse(index.covers(listOf("a", "x")))
    }

    @Test
    fun aNoteWithAReasonTheAppDoesNotKnowIsLeftOut_AndNoNotesIsNone() {
        assertFalse(CrossLibraryIndex(listOf(note("a", reason = "someDay"))).covers(listOf("a")))
        assertFalse(CrossLibraryIndex.None.covers(listOf("a")))
        assertEquals(CrossLibraryIndex(listOf(note("a"))), CrossLibraryIndex(listOf(note("a"))))
    }

    @Test
    fun aManagedFamilyMemberWithPersonalEditsUsesListenerRefusalsAndZeroBlockersWhenAllowed() {
        val allowed = refusals(actions(admin = false, adminKnown = false, personalEdits = true, upgrade = "on"))
        assertTrue(allowed.toString(), allowed.values.all { it == null })

        // Not listed: parameterized per check.
        val notListedDup = refusalFor(HealthCheck.Duplicates, actions(admin = false, personalEdits = true, allowed = false))
        assertEquals(Refusal.NotListedListener, notListedDup)
        assertEquals(
            "Your server's owner can add you to the library actions allowed list to fix these copies here.",
            notListedDup!!.words(HealthCheck.Duplicates),
        )
        assertEquals(
            "Your server's owner can add you to the library actions allowed list to join this album here.",
            Refusal.NotListedListener.words(HealthCheck.SplitAlbums, count = 1),
        )

        // Delete off vs Better quality off: parameterized per check.
        val deleteOff = refusalFor(HealthCheck.Duplicates, actions(names = everything - "remove", admin = false, personalEdits = true))
        assertEquals(Refusal.ActionOffListener, deleteOff)
        assertEquals("Your server's owner has not turned on Delete here.", deleteOff!!.words(HealthCheck.Duplicates))
        assertEquals("Your server's owner has not turned on Better quality here.", Refusal.ActionOffListener.words(HealthCheck.NoLength))

        // Library actions off, rehearsal, missing server capabilities.
        assertEquals(Refusal.OffListener, refusalFor(HealthCheck.NoYear, actions(admin = false, personalEdits = true, enabled = false)))
        assertEquals(Refusal.RehearsalListener, refusalFor(HealthCheck.NoYear, actions(admin = false, personalEdits = true, dryRun = true)))
        assertEquals(Refusal.CannotCovers, refusalFor(HealthCheck.NoCover, actions(names = everything - "cover", admin = false, personalEdits = true)))
        assertEquals(Refusal.CannotTags, refusalFor(HealthCheck.NoYear, actions(names = everything - "retag", admin = false, personalEdits = true)))
    }
}
