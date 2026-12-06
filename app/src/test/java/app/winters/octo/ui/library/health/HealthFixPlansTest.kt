package app.winters.octo.ui.library.health

import app.winters.octo.catalog.SourceTrackEntity
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.read
import app.winters.octo.health.CROSS_LIBRARY_LINE
import app.winters.octo.health.CrossLibraryIndex
import app.winters.octo.health.FixStep
import app.winters.octo.health.HealthCheck
import app.winters.octo.health.SPLIT_BY_FOLDER
import app.winters.octo.health.SplitBasis
import app.winters.octo.health.TagChange
import app.winters.octo.health.words
import app.winters.octo.listening.timed
import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.subsonic.LibraryActions
import app.winters.octo.subsonic.SplitNote
import app.winters.octo.testing.openTestCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Library health's fixes planned from the phone's report: what shows for
// which server, and the steps each fix sends, by the server's own ids.
@RunWith(RobolectricTestRunner::class)
class HealthFixPlansTest {
    private val dbs = ArrayList<app.winters.octo.catalog.CatalogDatabase>()

    @After
    fun close() = dbs.forEach { it.close() }

    private val server = "server:home"
    private var seq = 0L

    private fun copy(
        id: String,
        title: String,
        merged: String,
        source: String = server,
        mime: String = "audio/flac",
        bitrate: Int? = 900,
        depth: Int? = 16,
        album: String = "Album",
        genre: String = "Rock",
    ) = SourceTrackEntity(
        id = "$source/$id", sourceId = source, nativeId = id, title = title, searchKey = title.lowercase(), sortKey = title.lowercase(),
        artist = "Artist", artistId = "ar", album = album, albumId = "al-$album", trackNo = 1, discNo = 1, year = 2020,
        durationMs = 200_000, addedAt = 0, mimeType = mime, sizeBytes = null, artwork = "art", uri = null, albumOrder = 0,
        relinkKey = "", genre = genre, bitrate = bitrate, sampleRate = 44_100, bitDepth = depth, mergedId = merged, seq = seq++,
    )

    private fun track(
        id: String,
        title: String,
        album: String = "Album",
        albumId: String = "al-$album",
        year: Int? = 2020,
        genre: String = "Rock",
        artwork: String? = "art",
        trackNo: Int? = 1,
    ) = TrackEntity(
        id = id, sourceId = server, nativeId = id, title = title, searchKey = title.lowercase(), sortKey = title.lowercase(),
        artist = "Artist", artistId = "ar", album = album, albumId = albumId, trackNo = trackNo, discNo = 1, year = year,
        durationMs = 200_000, addedAt = 0, mimeType = "audio/flac", sizeBytes = null, artwork = artwork, uri = null, genre = genre,
    )

    // One copy of each song on the server, named `n` and the song's id,
    // for the songs `ids` names.
    private fun onServer(tracks: List<TrackEntity>, ids: Set<String> = tracks.map { it.id }.toSet()) =
        tracks.filter { it.id in ids }.map { copy("n${it.id}", it.title, merged = it.id, album = it.album, genre = it.genre) }

    // A report of these songs and copies, in a library of its own.
    private suspend fun rig(tracks: List<TrackEntity>, copies: List<SourceTrackEntity>): HealthRig {
        val db = openTestCatalog().also(dbs::add)
        db.putHealth(emptyList(), tracks, copies)
        return HealthRig(db).keys().also { it.built() }
    }

    private val all = listOf("remove", "restore", "retag", "undo", "joinAlbum", "lookup", "cover", "upgrade")
    private fun actions(vararg names: String, admin: Boolean = true, dryRun: Boolean = false) =
        LibraryActions(enabled = true, allowed = true, dryRun = dryRun, actions = names.toList(), admin = admin)

    // Holocene twice on the server: a FLAC on Bon Iver with no genre, and
    // an MP3 on a single of its own.
    private suspend fun twice(source: String = server): HealthRig {
        val tracks = listOf(track("t1", "Holocene", album = "Bon Iver"), track("t2", "Holocene", album = "Holocene"))
        val copies = listOf(
            copy("flac", "Holocene", merged = "t1", source = source, album = "Bon Iver", genre = ""),
            copy("mp3", "Holocene", merged = "t2", source = source, mime = "audio/mpeg", bitrate = 320, depth = null, album = "Holocene", genre = "Folk"),
        )
        return rig(tracks, copies)
    }

    @Test
    fun aServerWithEveryActionOffersEveryFix() {
        val offers = healthOffers(actions(*all.toTypedArray()))

        assertEquals(HealthOffers(true, true, true, true, true, true, true, true), offers)
        HealthCheck.entries.forEach { assertTrue(it.name, offers.fixesAll(it)) }
        assertTrue(offers.looksUp(HealthCheck.NoYear))
        assertTrue(offers.looksUp(HealthCheck.NoTrackNumber))
        assertFalse(offers.looksUp(HealthCheck.NoCover))
        assertFalse(offers.looksUp(HealthCheck.Duplicates))
    }

    @Test
    fun noServerANonAdminOrARehearsalOffersNothingToChange() {
        assertEquals(HealthOffers(), healthOffers(null))
        val notAdmin = healthOffers(actions(*all.toTypedArray(), admin = false))
        assertEquals(HealthOffers(upgrade = true), notAdmin)
        assertEquals(HealthOffers(), healthOffers(actions(*all.toTypedArray(), dryRun = true)))
    }

    @Test
    fun anOlderServerThatOnlyRemovesOffersDuplicatesWithoutTheirFills() {
        val offers = healthOffers(actions("remove"))

        assertTrue(offers.fixDuplicates)
        assertTrue(offers.remove)
        assertFalse(offers.edit)
        assertFalse(offers.restore)
        assertFalse(offers.fixesAll(HealthCheck.NoYear))
        assertFalse(offers.fixesAll(HealthCheck.SplitAlbums))
        // A look-up is only offered when what it finds can be written.
        assertFalse(healthOffers(actions("lookup")).lookUp)
    }

    @Test
    fun aSetOfCopiesKeepsTheBestFillsItAndRemovesTheOtherOnTheServer() = timed(60) {
        val rig = twice()
        val group = (rig.page(HealthCheck.Duplicates, server).first().row as HealthRow.Copies).group
        val plan = duplicatePlan(group, server)!!

        assertEquals("flac", plan.keep.nativeId)
        assertEquals(listOf("mp3"), plan.remove.map { it.nativeId })
        assertEquals(listOf(TagChange("genre", null, "Folk", "mp3")), plan.fills)
        val steps = listOf(FixStep.Retag("flac", "Holocene", mapOf("genre" to "Folk")), FixStep.Remove("mp3", "Holocene", copy = true))
        assertEquals(steps, plan.serverSteps(plan.fills, edit = true))
        // A server that cannot write tags only removes.
        assertEquals(listOf(FixStep.Remove("mp3", "Holocene", copy = true)), plan.serverSteps(plan.fills, edit = false))
        assertEquals(steps, rig.steps(rig.plans.open(HealthCheck.Duplicates, server, edit = true)!!))
    }

    @Test
    fun keepingAnotherCopyRemovesTheBestAndAPickedValueIsWritten() = timed(60) {
        val rig = twice()
        val song = rig.page(HealthCheck.Duplicates, server).map { it.row }.filterIsInstance<HealthRow.Song>().single { it.track.id == "t2" }
        val mp3 = song.copy!!
        val plan = duplicatePlan(song.group!!, server, keep = mp3)!!

        assertEquals("mp3", plan.keep.nativeId)
        assertEquals(listOf("flac"), plan.remove.map { it.nativeId })
        // The albums disagree; picking the FLAC's album writes it.
        val album = plan.differs.single { it.tag == "album" }
        assertEquals(mapOf("mp3" to "Holocene", "flac" to "Bon Iver"), album.values)
        assertEquals(listOf(TagChange("album", "Holocene", "Bon Iver", "flac")), plan.picked(mapOf("album" to "flac")))
        // Picking the kept copy's own value changes nothing.
        assertTrue(plan.picked(mapOf("album" to "mp3")).isEmpty())
    }

    @Test
    fun copiesOnAnotherSourceGetNoFix() = timed(60) {
        val rig = twice(source = "server:other")
        val group = (rig.page(HealthCheck.Duplicates, server).first().row as HealthRow.Copies).group

        assertNull(duplicatePlan(group, server))
        assertNull(duplicatePlan(group, null))
        assertEquals(0, rig.plans.count(HealthCheck.Duplicates, server, edit = true)!!.count)
    }

    @Test
    fun aSplitAlbumJoinsOntoItsLargestPartLedBySongTheServerHas() = timed(120) {
        val tracks = listOf(
            track("a", "One", album = "It Was Fun", albumId = "x"),
            track("b", "Two", album = "It Was Fun", albumId = "x"),
            track("c", "Three", album = "It Was Fun", albumId = "y"),
        )
        val every = rig(tracks, onServer(tracks))
        val plan = every.plans.open(HealthCheck.SplitAlbums, server, edit = true)!!
        assertEquals(1, plan.count)
        assertEquals(listOf("It Was Fun by Artist, shown as 2 albums" to "Moves 1 song onto It Was Fun, the part with 2 songs."), plan.lines)
        assertEquals(listOf(FixStep.JoinAlbum("nc", "Three", like = "na")), every.steps(plan))
        assertTrue((every.page(HealthCheck.SplitAlbums, server).first().row as HealthRow.Split).joinable)
        // A lead the server does not have gives way to the next song.
        val noLead = rig(tracks, onServer(tracks, setOf("b", "c")))
        assertEquals(listOf(FixStep.JoinAlbum("nc", "Three", like = "nb")), noLead.steps(noLead.plans.open(HealthCheck.SplitAlbums, server, edit = true)!!))
        // Nothing to move on the server: no join.
        val nothing = rig(tracks, onServer(tracks, setOf("a", "b")))
        assertEquals(0, nothing.plans.count(HealthCheck.SplitAlbums, server, edit = true)!!.count)
        assertFalse((nothing.page(HealthCheck.SplitAlbums, server).first().row as HealthRow.Split).joinable)
    }

    @Test
    fun anAlbumFiledUnderEachOfItsArtistsJoinsOntoTheLargerPart() = timed(60) {
        val title = "\$ome \$exy \$ongs 4 U"
        val tracks = listOf(
            track("p1", "CELIBACY", album = title, albumId = "pnd").copy(artist = "PARTYNEXTDOOR"),
            track("p2", "CN TOWER", album = title, albumId = "pnd").copy(artist = "PARTYNEXTDOOR"),
            track("p3", "NOKIA", album = title, albumId = "pnd").copy(artist = "Drake"),
            track("d1", "GIMME A HUG", album = title, albumId = "drake", year = null).copy(artist = "Drake"),
        )
        val rig = rig(tracks, onServer(tracks))
        val heading = rig.page(HealthCheck.SplitAlbums, server).first().row as HealthRow.Split

        assertTrue(heading.detail, heading.detail.startsWith("One album filed under two artists: the part by PARTYNEXTDOOR has NOKIA by Drake."))
        val plan = rig.plans.open(HealthCheck.SplitAlbums, server, edit = true)!!
        assertEquals(listOf(FixStep.JoinAlbum("nd1", "GIMME A HUG", like = "np1")), rig.steps(plan))
        assertEquals("Moves 1 song onto $title, the part with 3 songs. Their album artist becomes PARTYNEXTDOOR.", plan.lines.single().second)
    }

    @Test
    fun aSourcesReleaseGroupTiesPartsByDifferentArtists() = timed(60) {
        val tracks = listOf(
            track("z1", "Time", album = "Inception", albumId = "zimmer").copy(artist = "Hans Zimmer"),
            track("b1", "Old Souls", album = "Inception", albumId = "balfe").copy(artist = "Lorne Balfe"),
        )
        val copies = listOf(
            copy("z", "Time", merged = "z1", album = "Inception").copy(mbReleaseGroupId = "5b5f2a1e-1111-4111-8111-111111111111"),
            copy("b", "Old Souls", merged = "b1", album = "Inception").copy(mbReleaseGroupId = "5b5f2a1e-1111-4111-8111-111111111111"),
        )

        assertEquals(0, rig(tracks, emptyList()).built().count(HealthCheck.SplitAlbums))
        val joined = rig(tracks, copies)
        val reasons = joined.db.read("SELECT reasons FROM health_split WHERE owner = '${HealthBuild.OWNER}'") { decodeReasons(it.getString(0)) }.single()
        assertEquals(SplitBasis.SameReleaseGroup, reasons.single().basis)
    }

    @Test
    fun aMissingYearIsFilledFromItsAlbumAndACoverLookedFor() = timed(120) {
        val tracks = listOf(
            track("a", "One", albumId = "x"),
            track("b", "Two", albumId = "x", year = null, artwork = null),
            track("c", "Three", albumId = "x"),
            // Alone on its album, with nothing to take a year from.
            track("d", "Four", album = "Single", albumId = "s", year = null),
        )
        val every = rig(tracks, onServer(tracks))

        val year = every.plans.open(HealthCheck.NoYear, server, edit = true)!!
        assertEquals(1, year.count)
        assertEquals(listOf("Two" to "Year: 2020"), year.lines)
        assertEquals(listOf(FixStep.Retag("nb", "Two", mapOf("year" to "2020"))), every.steps(year))
        assertEquals(listOf(FixStep.AddCover("nb", "Two")), every.steps(every.plans.open(HealthCheck.NoCover, server, edit = true)!!))
        // A song the server does not have is left alone.
        val without = rig(tracks, onServer(tracks, setOf("a", "c", "d")))
        assertEquals(0, without.plans.count(HealthCheck.NoYear, server, edit = true)!!.count)
    }

    @Test
    fun fixAllForDuplicatesPreviewsEachSet() = timed(60) {
        val rig = twice()
        val plan = rig.plans.open(HealthCheck.Duplicates, server, edit = true)!!

        assertEquals(1, plan.count)
        assertEquals(listOf("Keeps Holocene (FLAC, 16-bit, 44.1 kHz)" to "Removes Holocene (MP3, 320 kbps). Fills in Genre: Folk."), plan.lines)
        assertEquals(listOf(FixStep.Retag("flac", "Holocene", mapOf("genre" to "Folk")), FixStep.Remove("mp3", "Holocene", copy = true)), rig.steps(plan))
    }

    @Test
    fun aBulkLookUpTakesAtMostABatchOfSongsTheServerHas() = timed(60) {
        val songs = (1..30).map { track("t$it", "Song %02d".format(it), albumId = "x", trackNo = null) }
        val rig = rig(songs, onServer(songs, songs.drop(1).map { it.id }.toSet()))

        val batch = rig.plans.lookUpBatch(HealthCheck.NoTrackNumber, server)
        assertEquals(LOOKUP_BATCH, batch.size)
        assertEquals("t2" to "nt2", batch.first().let { it.first.id to it.second })
        assertNull(retagStep("n1", "One", emptyList()))
        assertEquals(
            FixStep.Retag("n1", "One", mapOf("track" to "3", "year" to "1998")),
            retagStep("n1", "One", listOf(TagChange("track", null, "3"), TagChange("year", "1997", "1998"))),
        )
    }

    // Who can fix it, the split row's words, cross-library albums

    @Test
    fun theOffersFollowWhatTheRefusalsAllow() {
        val every = actions(*all.toTypedArray())
        assertEquals(healthOffers(every), healthOffers(ActionsRead.Read(every)))
        // Not read, failed, not Octo: nothing to offer.
        for (read in listOf(ActionsRead.NotRead, ActionsRead.Failed, ActionsRead.NotOcto)) assertEquals(HealthOffers(), healthOffers(read))
        // A sign-in with no username is offered nothing, even with everything on.
        assertEquals(HealthOffers(), healthOffers(ActionsRead.Read(every.copy(caller = "unnamed"))))
        // A listener keeps Better quality only, as before.
        assertEquals(HealthOffers(upgrade = true), healthOffers(ActionsRead.Read(every.copy(admin = false))))
        // An admin the server could not place: the same as a listener.
        assertEquals(HealthOffers(upgrade = true), healthOffers(ActionsRead.Read(every.copy(admin = false, adminKnown = false))))
    }

    private suspend fun HealthRig.split(rule: AlbumRule?, cross: CrossLibraryIndex = CrossLibraryIndex.None): HealthRow.Split =
        build.lines(HealthCheck.SplitAlbums, server, rule, cross).after(null, 1).first().row as HealthRow.Split

    private fun splitTracks() = listOf(
        track("a", "One", album = "It Was Fun", albumId = "x"),
        track("b", "Two", album = "It Was Fun", albumId = "x"),
        track("c", "Three", album = "It Was Fun", albumId = "y"),
    )

    // Red when the folder line is missing under the folder rule, or shows without it.
    @Test
    fun aSplitAlbumsRowSaysItsPartsAreInDifferentFoldersUnderTheFolderRule() = timed(120) {
        val tracks = splitTracks()
        val rig = rig(tracks, onServer(tracks))
        val plain = rig.split(null)
        val byFolder = rig.split(AlbumRule.Folder)
        assertEquals(SPLIT_BY_FOLDER, byFolder.detail)
        assertTrue(plain.detail, plain.detail.startsWith("Something else in the tags differs"))
        assertEquals(rig.split(AlbumRule.Tags).detail, plain.detail)
        assertFalse(byFolder.crossLibrary)
        assertTrue(byFolder.joinable)
    }

    // Red when a cross-library album keeps its Join, or its words are missing.
    @Test
    fun anAlbumTheServerHoldsInTwoLibrariesHasItsWordsAndNoJoin() = timed(120) {
        val tracks = splitTracks()
        val rig = rig(tracks, onServer(tracks))
        val cross = CrossLibraryIndex(listOf(SplitNote(listOf("nb"), "crossLibrary")))
        val row = rig.split(AlbumRule.Folder, cross)
        assertTrue(row.crossLibrary)
        assertFalse(row.joinable)
        // The library note is drawn on a line of its own, never run on inside the folder words.
        // Red when the folder reason comes back: the album is apart for its libraries alone.
        // Red when the false claim comes back: this album's tags agree, so it has no words.
        assertEquals("", row.detail)
        assertFalse(row.detail, row.detail.contains("Something else in the tags differs"))
        assertFalse(row.detail, row.detail.contains(SPLIT_BY_FOLDER))
        assertFalse(row.detail, row.detail.contains(CROSS_LIBRARY_LINE))
        // Positive twin: a note about other songs leaves the album joinable.
        val other = rig.split(AlbumRule.Folder, CrossLibraryIndex(listOf(SplitNote(listOf("zzz"), "crossLibrary"))))
        assertFalse(other.crossLibrary)
        assertTrue(other.joinable)
        // A row overlapping two notes takes none.
        val two = rig.split(AlbumRule.Folder, CrossLibraryIndex(listOf(SplitNote(listOf("na"), "crossLibrary"), SplitNote(listOf("nc"), "crossLibrary"))))
        assertFalse(two.crossLibrary)
    }

    // Red when a check is told all its albums are kept apart by libraries while one is not, or
    // when none is.
    @Test
    fun theCheckKnowsWhenEveryAlbumIsKeptApartByLibraries() = timed(120) {
        val tracks = splitTracks()
        val rig = rig(tracks, onServer(tracks))
        suspend fun all(cross: CrossLibraryIndex) = rig.build.lines(HealthCheck.SplitAlbums, server, AlbumRule.Folder, cross).allCrossLibrary()
        assertTrue(all(CrossLibraryIndex(listOf(SplitNote(listOf("nb"), "crossLibrary")))))
        assertFalse(all(CrossLibraryIndex.None))
        assertFalse(all(CrossLibraryIndex(listOf(SplitNote(listOf("zzz"), "crossLibrary")))))
    }

    @Test
    fun fixAllLeavesACrossLibraryAlbumOut() = timed(120) {
        val tracks = splitTracks()
        val rig = rig(tracks, onServer(tracks))
        val cross = CrossLibraryIndex(listOf(SplitNote(listOf("nc"), "crossLibrary")))
        assertEquals(1, rig.plans.count(HealthCheck.SplitAlbums, server, edit = true)!!.count)
        val counted = rig.plans.count(HealthCheck.SplitAlbums, server, edit = true, cross = cross)!!
        assertEquals(0, counted.count)
        assertEquals(cross, counted.cross)
        val plan = rig.plans.open(HealthCheck.SplitAlbums, server, edit = true, counted = counted, cross = cross)!!
        assertEquals(0, plan.count)
        assertEquals(emptyList<FixStep>(), rig.steps(plan))
    }

    @Test
    fun aCheckKnowsWhichOfItsSongsTheServerHas() = timed(120) {
        val tracks = listOf(track("a", "One", year = null), track("b", "Two", year = null))
        val some = rig(tracks, onServer(tracks, setOf("a")))
        assertEquals(ServerRows(any = true, other = true), some.build.loader(HealthCheck.NoYear, "words").serverRows(server))
        assertEquals(ServerRows(any = false, other = true), some.build.loader(HealthCheck.NoYear, "words").serverRows("server:other"))
        val all = rig(tracks, onServer(tracks))
        assertEquals(ServerRows(any = true, other = false), all.build.loader(HealthCheck.NoYear, "words").serverRows(server))
    }

    @Test
    fun personalEditsFiltersMixedDuplicatesSplitAlbumsAndMissingTagsWhileKeepingCanRemoveAdminOnly() = timed(120) {
        val memberActions = LibraryActions(
            enabled = true, allowed = true, dryRun = false, admin = false, personalEdits = true,
            actions = all,
        )
        assertFalse(memberActions.canRemove)
        assertTrue(memberActions.canRemoveDuplicates)
        val offers = healthOffers(ActionsRead.Read(memberActions))
        assertTrue(offers.fixDuplicates && offers.edit && offers.join && offers.lookUp && offers.covers && offers.restore)

        // Two duplicate sets: one all-personal, one mixed (personal + shared).
        val tracks = listOf(
            track("p1", "Own", album = "OwnA", albumId = "ownA"),
            track("p2", "Own", album = "OwnB", albumId = "ownB"),
            track("m1", "Mixed", album = "MixA", albumId = "mixA"),
            track("m2", "Mixed", album = "MixB", albumId = "mixB"),
            // Split album with one personal and one shared song.
            track("s1", "One", album = "Half", albumId = "h1"),
            track("s2", "Two", album = "Half", albumId = "h2"),
            // Split album all personal.
            track("ps1", "Three", album = "Mine", albumId = "m1"),
            track("ps2", "Four", album = "Mine", albumId = "m2"),
            // Missing year: one personal, one shared.
            track("y1", "MyYear", album = "OwnA", albumId = "ownA", year = null),
            track("y2", "SharedYear", album = "MixA", albumId = "mixA", year = null),
        )
        val copies = listOf(
            copy("pf", "Own", merged = "p1", album = "OwnA").copy(personal = true),
            copy("pm", "Own", merged = "p2", mime = "audio/mpeg", bitrate = 320, depth = null, album = "OwnB").copy(personal = true),
            copy("mf", "Mixed", merged = "m1", album = "MixA").copy(personal = true),
            copy("mm", "Mixed", merged = "m2", mime = "audio/mpeg", bitrate = 320, depth = null, album = "MixB").copy(personal = false),
            copy("ns1", "One", merged = "s1", album = "Half").copy(personal = true),
            copy("ns2", "Two", merged = "s2", album = "Half").copy(personal = false),
            copy("nps1", "Three", merged = "ps1", album = "Mine").copy(personal = true),
            copy("nps2", "Four", merged = "ps2", album = "Mine").copy(personal = true),
            copy("ny1", "MyYear", merged = "y1", album = "OwnA").copy(personal = true),
            copy("ny2", "SharedYear", merged = "y2", album = "MixA").copy(personal = false),
        )
        val rig = rig(tracks, copies)

        // Duplicates: admin sees 2, personalOnly sees only the 1 all-personal set.
        assertEquals(2, rig.plans.count(HealthCheck.Duplicates, server, edit = true, personalOnly = false)!!.count)
        assertEquals(1, rig.plans.count(HealthCheck.Duplicates, server, edit = true, personalOnly = true)!!.count)
        assertEquals(PersonalScope(hasPersonal = true, hasShared = true), rig.build.loader(HealthCheck.Duplicates, "words").personalScope(server))

        // SplitAlbums: admin sees 2 joinable, personalOnly sees only the 1 all-personal album ("Mine").
        assertEquals(2, rig.plans.count(HealthCheck.SplitAlbums, server, edit = true, personalOnly = false)!!.count)
        assertEquals(1, rig.plans.count(HealthCheck.SplitAlbums, server, edit = true, personalOnly = true)!!.count)
        val splitRows = rig.build.lines(HealthCheck.SplitAlbums, server, personalOnly = true).after(null, 20)
            .mapNotNull { it.row as? HealthRow.Split }
        assertEquals(1, splitRows.count { it.joinable })
        assertTrue(splitRows.first { it.joinable }.title.startsWith("Mine"))
        assertEquals(PersonalScope(hasPersonal = true, hasShared = true), rig.build.loader(HealthCheck.SplitAlbums, "words").personalScope(server))

        // Missing year: personalOnly only looks up / fills personal songs.
        val personalYearRows = rig.build.lines(HealthCheck.NoYear, server, personalOnly = true).after(null, 20)
            .mapNotNull { it.row as? HealthRow.Song }
        assertEquals("ny1", personalYearRows.first { it.track.id == "y1" }.serverId)
        assertNull(personalYearRows.first { it.track.id == "y2" }.serverId)
        assertEquals(1, rig.plans.count(HealthCheck.NoYear, server, edit = true, personalOnly = true)!!.count)
        assertEquals(PersonalScope(hasPersonal = true, hasShared = true), rig.build.loader(HealthCheck.NoYear, "words").personalScope(server))
    }
}
