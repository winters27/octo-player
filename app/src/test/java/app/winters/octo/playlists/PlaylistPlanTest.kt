package app.winters.octo.playlists

import app.winters.octo.catalog.TrackEntity
import app.winters.octo.discovery.id
import app.winters.octo.discovery.resolveSongs
import app.winters.octo.subsonic.Playlist
import app.winters.octo.subsonic.Song
import app.winters.octo.ui.playlist.phoneOnlyNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistPlanTest {
    private fun server(id: String, name: String = id, stamp: String = "t1|3") = ServerPlaylist(id, name, stamp)

    private fun linked(
        serverId: String,
        name: String = serverId,
        edited: Boolean = false,
        syncedName: String = name,
        syncedStamp: String = "t1|3",
    ) = LinkedPlaylist("local-$serverId", serverId, name, edited, syncedName, syncedStamp)

    private fun plan(
        server: List<ServerPlaylist> = emptyList(),
        linked: List<LinkedPlaylist> = emptyList(),
        others: Set<String> = emptySet(),
        waiting: List<String> = emptyList(),
        deleted: Set<String> = emptySet(),
    ) = planPlaylists(server, others, linked, waiting, deleted)

    // Planning

    @Test
    fun agreeingSidesNeedNothing() {
        assertEquals(emptyList<PlaylistStep>(), plan(listOf(server("a")), listOf(linked("a"))))
    }

    @Test
    fun aNewServerPlaylistIsImported() {
        assertEquals(listOf(PlaylistStep.Import("a", "t1|3")), plan(listOf(server("a"))))
    }

    @Test
    fun aServerChangeIsTakenWithItsName() {
        val steps = plan(listOf(server("a", name = "Renamed", stamp = "t2|4")), listOf(linked("a")))
        assertEquals(listOf(PlaylistStep.Pull("local-a", "a", "t2|4", keepName = false)), steps)
    }

    @Test
    fun aPhoneChangeIsSent() {
        val steps = plan(listOf(server("a")), listOf(linked("a", edited = true)))
        assertEquals(listOf(PlaylistStep.Push("local-a", "a")), steps)
    }

    @Test
    fun whenBothChangedTheServerWinsForSongs() {
        // Songs edited on both sides, the name left alone here: the server's
        // songs and name are taken.
        val steps = plan(listOf(server("a", name = "Server name", stamp = "t2|5")), listOf(linked("a", edited = true)))
        assertEquals(listOf(PlaylistStep.Pull("local-a", "a", "t2|5", keepName = false)), steps)
    }

    @Test
    fun whenBothChangedANameChangedHereWins() {
        val here = linked("a", name = "Phone name", edited = true, syncedName = "a")
        val steps = plan(listOf(server("a", name = "Server name", stamp = "t2|5")), listOf(here))
        assertEquals(listOf(PlaylistStep.Pull("local-a", "a", "t2|5", keepName = true)), steps)
    }

    @Test
    fun theSameNewNameOnBothSidesNeedsNoRename() {
        val here = linked("a", name = "Same", edited = true, syncedName = "a")
        val steps = plan(listOf(server("a", name = "Same", stamp = "t2|5")), listOf(here))
        assertEquals(listOf(PlaylistStep.Pull("local-a", "a", "t2|5", keepName = false)), steps)
    }

    @Test
    fun aSongCountChangeAloneCountsAsAChange() {
        val steps = plan(listOf(server("a", stamp = "t1|4")), listOf(linked("a")))
        assertEquals(listOf(PlaylistStep.Pull("local-a", "a", "t1|4", keepName = false)), steps)
    }

    @Test
    fun deletedOnTheServerGoesFromThePhone() {
        assertEquals(listOf(PlaylistStep.Remove("local-a")), plan(linked = listOf(linked("a"))))
    }

    @Test
    fun deletedOnTheServerButEditedHereStaysOnThePhone() {
        assertEquals(listOf(PlaylistStep.Unlink("local-a")), plan(linked = listOf(linked("a", edited = true))))
    }

    @Test
    fun aPlaylistNoLongerKeptInStepStaysOnThePhone() {
        // Still on the server, but now read-only (or a station): never deleted here.
        assertEquals(listOf(PlaylistStep.Unlink("local-a")), plan(linked = listOf(linked("a")), others = setOf("a")))
    }

    @Test
    fun deletedHereIsDeletedThereAndNotImportedBack() {
        val steps = plan(listOf(server("a"), server("b")), deleted = setOf("a", "gone"))
        assertEquals(
            setOf(PlaylistStep.DeleteOnServer("a"), PlaylistStep.ForgetDeletion("gone"), PlaylistStep.Import("b", "t1|3")),
            steps.toSet(),
        )
    }

    @Test
    fun playlistsWaitingForTheServerAreMade() {
        assertEquals(listOf(PlaylistStep.Create("p1")), plan(waiting = listOf("p1")))
    }

    @Test
    fun aPushThatFindsTheServerChangedSettlesLikeASync() {
        val here = linked("a", edited = true)
        assertEquals(PlaylistStep.Push("local-a", "a"), planLinked(server("a"), here))
        assertEquals(PlaylistStep.Pull("local-a", "a", "t9|1", keepName = false), planLinked(server("a", stamp = "t9|1"), here))
        assertEquals(PlaylistStep.Unlink("local-a"), planLinked(null, here))
        assertNull(planLinked(server("a"), linked("a")))
    }

    // Which server playlists come over

    private fun listed(
        id: String,
        owner: String? = "winters",
        readonly: Boolean = false,
        public: Boolean = false,
        octoGroup: String? = null,
        octoList: String? = null,
        octoSmart: Boolean = false,
        duration: Int = 0,
    ) = Playlist(
        id = id,
        name = id,
        owner = owner,
        public = public,
        duration = duration,
        readonly = readonly,
        octoList = octoList,
        octoGroup = octoGroup,
        octoSmart = octoSmart,
    )

    @Test
    fun smartAndPublicPlaylistsAreImportedWhileOctoListsStationsAndOthersPrivateAreSkipped() {
        val all = listOf(
            listed("mine"),
            listed("or7", readonly = true),
            listed("orStation"),
            listed("or00000000000000000001", readonly = true),
            listed("og00000000000000000002", readonly = true),
            listed("smart", readonly = true),
            listed("nsp-file", owner = null, readonly = true),
            listed("octo-smart", readonly = true, octoSmart = true),
            listed("theirs-private", owner = "someone"),
            listed("theirs-public", owner = "someone", public = true),
            listed("noOwner", owner = null),
            listed("orchestra"),
            listed("og1", readonly = true, octoList = "newReleases"),
            listed("liked-list", readonly = true, octoList = "liked"),
        )
        val kept = importable(all, stationIds = setOf("orStation", "or7"), username = "Winters").map { it.id }
        assertEquals(listOf("mine", "smart", "nsp-file", "octo-smart", "theirs-public", "noOwner", "orchestra"), kept)
    }

    @Test
    fun octoGroupMarkedListsAreNeverImportedAndDisableIdGuessing() {
        val all = listOf(
            listed("mine"),
            listed("smart-nav", readonly = true),
            listed("octo-smart", readonly = true, octoSmart = true),
            listed("og00000000000000000001", readonly = true, octoGroup = "genre"),
            listed("og00000000000000000002", readonly = true, octoGroup = "liked"),
            listed("or00000000000000000003", readonly = true, octoGroup = "station"),
            listed("og00000000000000000004", readonly = true),
        )
        assertEquals(listOf("mine", "smart-nav", "octo-smart", "og00000000000000000004"), importable(all, emptySet(), "winters").map { it.id })
        assertTrue(stationSuspects(all).isEmpty())
    }

    @Test
    fun onlyUnmarkedPlaylistsThatLookLikeStationsAreSuspects() {
        val all = listOf(
            listed("or1", readonly = true),
            listed("or2"),
            listed("or00000000000000000001", readonly = true),
            listed("orSmart", readonly = true, octoSmart = true),
            listed("abc"),
        )
        assertEquals(listOf("or1", "or2"), stationSuspects(all).map { it.id })
    }

    @Test
    fun isServerReadOnlyDistinguishesSmartPublicImportedAndFamilyLists() {
        assertFalse(isServerReadOnly(listed("mine"), "winters"))
        assertTrue(isServerReadOnly(listed("smart", readonly = true), "winters"))
        assertTrue(isServerReadOnly(listed("octoSmart", readonly = false, octoSmart = true), "winters"))
        assertTrue(isServerReadOnly(listed("theirsPublic", owner = "alex", public = true), "winters"))
        assertTrue(isServerReadOnly(Playlist("imp", "imp", owner = "winters", readonly = true, octoImport = true), "winters"))
        assertFalse(isServerReadOnly(listed("fam", owner = "Family", readonly = true), "winters"))
    }

    @Test
    fun anUnknownUserOwnsEverything() {
        assertEquals(1, importable(listOf(listed("x", owner = "someone")), emptySet(), username = "").size)
    }

    @Test
    fun familySmartAndPublicPlaylistsComeOverButNotOthersPrivateOnes() {
        val all = listOf(
            listed("fam", owner = "Family"),
            listed("famRo", owner = "Family", readonly = true),
            listed("theirsPrivate", owner = "sam"),
            listed("theirsPublic", owner = "sam", public = true),
            listed("ownRo", owner = "alex", readonly = true),
        )
        assertEquals(listOf("fam", "famRo", "theirsPublic", "ownRo"), importable(all, emptySet(), username = "alex").map { it.id })
    }

    @Test
    fun theServersFamilyFlagDecidesOverTheOwner() {
        val flagged = Playlist(id = "f", name = "f", owner = "sam", octoFamily = true)
        val notFlagged = Playlist(id = "n", name = "n", owner = "Family", octoFamily = false)
        assertEquals(listOf("f"), importable(listOf(flagged, notFlagged), emptySet(), username = "alex").map { it.id })
    }

    @Test
    fun aPullOnlyPlaylistFollowsTheServerOnStampNameOrLocalEdit() {
        val same = ServerPlaylist("s", "n", "old|3|600")
        val link = LinkedPlaylist("l", "s", "n", edited = true, syncedName = "n", syncedStamp = "old|3|600", family = false, pullOnly = true)
        assertEquals(PlaylistStep.Pull("l", "s", "old|3|600", keepName = false), planLinked(same, link))
        val quiet = link.copy(edited = false)
        assertNull(planLinked(same, quiet))
        assertEquals(PlaylistStep.Pull("l", "s", "old|3|750", keepName = false), planLinked(ServerPlaylist("s", "n", "old|3|750"), quiet))
        assertEquals(PlaylistStep.Pull("l", "s", "old|3|600", keepName = false), planLinked(ServerPlaylist("s", "Renamed", "old|3|600"), quiet))
        assertEquals(PlaylistStep.Remove("l"), planLinked(null, quiet))
    }

    @Test
    fun aFamilySendThatLandedIsRecognizedByCounts() {
        assertTrue(familySendLanded(listOf("a", "b"), listOf("a", "b", "x", "c"), FamilyChanges(emptyList(), listOf("c"))))
        assertFalse(familySendLanded(listOf("a", "b"), listOf("a", "b"), FamilyChanges(emptyList(), listOf("c"))))
        assertTrue(familySendLanded(listOf("a", "b", "a"), listOf("a", "b"), FamilyChanges(listOf(2), emptyList())))
        assertFalse(familySendLanded(listOf("a", "b", "a"), listOf("a", "b", "a"), FamilyChanges(listOf(2), emptyList())))
    }

    @Test
    fun aNewPlaylistsCandidatesAreTheUsersOwnWritableOnesByThatName() {
        val own = Playlist(id = "own", name = "Road trip", owner = "alex")
        val family = Playlist(id = "fam", name = "Road trip", owner = "Family")
        val smart = Playlist(id = "sm", name = "Road trip", owner = "alex", readonly = true, octoSmart = true)
        val ro = Playlist(id = "ro", name = "Road trip", owner = "alex", readonly = true)
        val pub = Playlist(id = "pub", name = "Road trip", owner = "sam", public = true)
        val found = newestNamedCandidates(listOf(own, family, smart, ro, pub), "Road trip", "alex", emptySet())
        assertEquals(listOf("own"), found.map { it.id })
        assertEquals(emptyList<Playlist>(), newestNamedCandidates(listOf(own, family, smart, ro, pub), "Road trip", "alex", setOf("own")))
    }

    @Test
    fun aFamilyPlaylistChangedOnBothSidesIsPushedNotPulled() {
        val newer = ServerPlaylist("s", "n", "new")
        val family = LinkedPlaylist("l", "s", "n", edited = true, syncedName = "n", syncedStamp = "old", family = true)
        assertEquals(PlaylistStep.Push("l", "s"), planLinked(newer, family))
        val step = planLinked(newer, family.copy(family = false))
        assertTrue(step is PlaylistStep.Pull)
    }

    @Test
    fun familyChangesAreTheCountsTheListenerChanged() {
        val a = familyChanges(listOf("a", "b", "c"), listOf("a", "c", "d"), listOf("a", "b", "c", "e"))
        assertEquals(FamilyChanges(listOf(1), listOf("d")), a)
        assertTrue(familyChanges(listOf("a", "b"), listOf("a"), listOf("a")).none)
        assertEquals(FamilyChanges(listOf(2), emptyList()), familyChanges(listOf("a", "a"), listOf("a"), listOf("a", "x", "a")))
        assertTrue(familyChanges(listOf("a", "b"), listOf("b", "a"), listOf("a", "b")).none)
        assertEquals(FamilyChanges(emptyList(), listOf("a", "a")), familyChanges(emptyList(), listOf("a", "a"), listOf("a")))
        assertEquals(FamilyChanges(emptyList(), listOf("b")), familyChanges(listOf("a"), listOf("a", "b"), listOf("x", "a", "y")))
    }

    @Test
    fun aSecondPushStartsFromWhatTheFirstKept() {
        val first = familySend(listOf("a", "b"), listOf("a", "b", "d"), listOf("a", "b", "Y"), 3, false)
        assertEquals(FamilyChanges(emptyList(), listOf("d")), first.changes)
        assertEquals(listOf("a", "b", "d"), first.baseAfterSend)
        val second = familySend(first.baseAfterSend, listOf("a", "b", "d", "e"), listOf("a", "b", "Y", "d"), 4, false)
        assertEquals(FamilyChanges(emptyList(), listOf("e")), second.changes)
    }

    @Test
    fun aRemovalIsSentWhenTheCountsAgree() {
        val send = familySend(listOf("a", "b"), listOf("a"), listOf("a", "b"), 2, false)
        assertEquals(FamilyChanges(listOf(1), emptyList()), send.changes)
        assertEquals(listOf("a"), send.baseAfterSend)
        assertTrue(send.held.isEmpty())
    }

    @Test
    fun aRemovalWaitsWhenOctoListsFewerSongsThanItHolds() {
        val send = familySend(listOf("a", "b"), listOf("a", "c"), listOf("a", "b"), 3, false)
        assertEquals(FamilyChanges(emptyList(), listOf("c")), send.changes)
        assertEquals(listOf("a", "b", "c"), send.baseAfterSend)
        assertEquals(listOf("b"), send.held)
    }

    @Test
    fun aRemovalWaitsWhenTheCountIsNotRead() {
        val send = familySend(listOf("a", "b"), listOf("a"), listOf("a", "b"), null, false)
        assertTrue(send.changes.none)
        assertEquals(listOf("a", "b"), send.baseAfterSend)
        assertEquals(listOf("b"), send.held)
    }

    @Test
    fun aRemovalWaitsWhileItIsNotKnownIfTheListenerHearsOnlyCleanSongs() {
        val send = familySend(listOf("a", "b"), listOf("a"), listOf("a", "b"), 2, null)
        assertTrue(send.changes.none)
        assertEquals(listOf("b"), send.held)
    }

    @Test
    fun aListenerWhoHearsOnlyCleanSongsHasRemovalsDropped() {
        val send = familySend(listOf("a", "b"), listOf("a"), listOf("a", "b"), 2, true)
        assertTrue(send.changes.none)
        assertEquals(listOf("a"), send.baseAfterSend)
        assertTrue(send.held.isEmpty())
    }

    @Test
    fun withoutARemovalNothingIsHeld() {
        val send = familySend(listOf("a"), listOf("a", "b"), listOf("a"), null, null)
        assertEquals(FamilyChanges(emptyList(), listOf("b")), send.changes)
        assertEquals(listOf("a", "b"), send.baseAfterSend)
        assertTrue(send.held.isEmpty())
    }

    @Test
    fun aHeldSongLosesItsLastRowFromTheServer() {
        val rows = listOf(Row("t1", "a"), Row("t2", "b"), Row("t3", "a"))
        assertEquals(listOf(Row("t1", "a"), Row("t2", "b")), withoutHeld(rows, listOf("a")))
    }

    @Test
    fun keptSongsReadBackAsTheyWereWritten() {
        assertNull(syncedSongsOf(null))
        assertEquals(listOf("a", "b"), syncedSongsOf("a\n\nb"))
        assertEquals(listOf("a", "b"), syncedSongsOf(syncedSongsText(listOf("a", "b"))))
    }

    @Test
    fun rowsKeepTheIdsOfTheSameSongInOrder() {
        val ids = keptRowIds(listOf(1L to "t1", 2L to "t2", 3L to "t1"), listOf(Row("t1"), Row("t3"), Row("t1"), Row("t2")))
        assertEquals(listOf<Long?>(1L, null, 3L, 2L), ids)
    }

    @Test
    fun theStampFollowsTimeCountAndReadOnlyDuration() {
        assertEquals("2026-09-26T10:00:00Z|12", stampOf("2026-09-26T10:00:00Z", 12))
        assertEquals("2026-09-26T10:00:00Z|12|3600", stampOf("2026-09-26T10:00:00Z", 12, duration = 3600))
        assertEquals("|0", stampOf(null, 0))
        assertEquals("2026-09-26T10:00:00Z", changedOf("2026-09-26T10:00:00Z|12|3600"))
        assertNull(changedOf("|12|3600"))
        val own = Playlist("m", "Mine", owner = "winters", songCount = 10, duration = 1200, changed = "t1")
        val smart = Playlist("s", "Smart", owner = "winters", songCount = 10, duration = 1200, changed = "t1", readonly = true)
        assertEquals("t1|10", playlistStamp(own, "winters"))
        assertEquals("t1|10|1200", playlistStamp(smart, "winters"))
    }

    // Entries

    private fun track(id: String, title: String, artist: String) = TrackEntity(
        id = id, sourceId = "device", nativeId = id, title = title, searchKey = title.lowercase(), sortKey = title.lowercase(),
        artist = artist, artistId = "a", album = "Album", albumId = "al", trackNo = null, discNo = null, year = null,
        durationMs = 200_000, addedAt = 0, mimeType = null, sizeBytes = null, artwork = null, uri = null,
    )

    private fun song(id: String, title: String, artist: String) = Song(id = id, title = title, artist = artist, duration = 200)

    @Test
    fun serverEntriesBecomeLibrarySongsOrFindsInOrderWithRepeats() {
        val songs = listOf(
            song("s1", "One More Time", "Daft Punk"),
            song("e1", "Genesis", "Justice"),
            song("s1", "One More Time", "Daft Punk"),
            song("s2", "Digital Love", "Daft Punk"),
        )
        val phone = track("p2", "Digital Love", "Daft Punk")
        val ids = resolveSongs(songs, "server:x", mapOf("s1" to "lib1"), listOf(phone), 0).map { it.id }
        val rows = serverRows(songs.map { it.id }, ids)
        assertEquals(
            listOf(Row("lib1", "s1"), Row("find:e1", "e1"), Row("lib1", "s1"), Row("p2", "s2")),
            rows,
        )
    }

    @Test
    fun eachRowGoesBackAsTheRightServerSong() {
        // The copy it came from, while the song still has it.
        assertEquals("s2", serverSongFor(Row("lib", "s2"), listOf("s1", "s2")))
        // Otherwise the song's copy, the same one every time.
        assertEquals("s1", serverSongFor(Row("lib"), listOf("s3", "s1")))
        assertEquals("s1", serverSongFor(Row("lib", "gone"), listOf("s1")))
        // A find is a server song itself.
        assertEquals("e1", serverSongFor(Row("find:e1"), emptyList()))
        // A phone song that came from the server goes back as that song.
        assertEquals("s9", serverSongFor(Row("p9", "s9"), emptyList()))
        // Only on the phone: left out of the server's copy.
        assertNull(serverSongFor(Row("p1"), emptyList()))
    }

    @Test
    fun songsOnlyOnThePhoneKeepTheirPlaceAfterAPull() {
        val phoneOnly = setOf("p1", "p2", "p3")
        val local = listOf(Row("p1"), Row("a"), Row("p2"), Row("b"), Row("c"), Row("p3"))
        val server = listOf(Row("c", "sc"), Row("a", "sa"), Row("d", "sd"))
        val merged = withPhoneOnly(server, local) { it.trackId in phoneOnly }
        assertEquals(listOf("p1", "c", "p3", "a", "p2", "d"), merged.map { it.trackId })
    }

    @Test
    fun aPhoneSongAfterOneTheServerDroppedFollowsTheOneBefore() {
        val local = listOf(Row("a"), Row("b"), Row("p1"))
        val server = listOf(Row("a", "sa"))
        val merged = withPhoneOnly(server, local) { it.trackId == "p1" }
        assertEquals(listOf("a", "p1"), merged.map { it.trackId })
    }

    @Test
    fun withNothingOnlyOnThePhoneTheServersListIsTakenAsIs() {
        val server = listOf(Row("b", "sb"), Row("a", "sa"), Row("b", "sb"))
        assertTrue(withPhoneOnly(server, listOf(Row("a"), Row("b"))) { false } == server)
    }

    @Test
    fun thePhoneOnlyLineCountsSongs() {
        assertEquals("1 song only on this phone, not in the server's copy", phoneOnlyNote(1))
        assertEquals("3 songs only on this phone, not in the server's copy", phoneOnlyNote(3))
    }

    // Brandon: a playlist that no longer exists should not be shown. The
    // phone's copy of the server's playlists is brought up to date when the
    // playlists come on screen, at most once a minute.
    @Test
    fun theServersPlaylistsAreLookedAtAgainOnceAMinuteOld() {
        val now = 10_000_000L
        assertTrue("never looked at", playlistsStale(now, 0L))
        assertTrue(playlistsStale(now, now - PLAYLISTS_FRESH_MS))
        assertTrue(!playlistsStale(now, now - PLAYLISTS_FRESH_MS + 1))
        assertTrue(!playlistsStale(now, now))
    }
}
