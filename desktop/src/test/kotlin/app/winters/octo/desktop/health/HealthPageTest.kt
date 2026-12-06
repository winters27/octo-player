package app.winters.octo.desktop.health

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.library.SongColumn
import app.winters.octo.health.CROSS_LIBRARY_LINE
import app.winters.octo.health.CrossLibraryIndex
import app.winters.octo.health.FIX_OTHER_SERVER
import app.winters.octo.health.FixOutcome
import app.winters.octo.desktop.pages.aboutWords
import app.winters.octo.desktop.pages.fixesAsked
import app.winters.octo.desktop.pages.personalFixCounts
import app.winters.octo.health.Refusal
import app.winters.octo.health.meaning
import app.winters.octo.health.handLine
import app.winters.octo.health.SPLIT_BY_FOLDER
import app.winters.octo.health.refusalFor
import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.subsonic.SplitNote
import app.winters.octo.health.FixStep
import app.winters.octo.health.HealthCheck
import app.winters.octo.health.duplicateFix
import app.winters.octo.health.steps
import app.winters.octo.health.SubsonicHealth
import app.winters.octo.health.checkLibrary
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The Library health page's logic: its rows, its columns, the report kept
// off the window's thread, and its fixes, asked of the server by id and
// never by a rating.
@OptIn(ExperimentalCoroutinesApi::class)
class HealthPageTest {
    private val server = FakeServer()

    @After
    fun stop() = server.close()

    private fun client() = server.client()

    private fun song(id: String, title: String, seconds: Int = 200, suffix: String = "flac", bitRate: Int = 900, album: String = "Album", albumId: String = "al", year: Int? = 2020, track: Int? = 1) =
        Song(id = id, title = title, artist = "Artist", album = album, albumId = albumId, duration = seconds, suffix = suffix, bitRate = bitRate, bitDepth = if (suffix == "flac") 16 else null, samplingRate = 44_100, year = year, genre = "Rock", track = track, displayAlbumArtist = "Artist", coverArt = "c", path = "Artist/$album/$title.$suffix")

    private val library = listOf(
        song("mp3", "Holocene", suffix = "mp3", bitRate = 320, track = 1),
        song("flac", "Holocene", track = 1),
        song("towers", "Towers", track = 2),
        song("a1", "One", album = "Split", albumId = "x", track = 1),
        song("b2", "Two", album = "Split", albumId = "y", year = null, track = 2),
    )

    private val allowed = """"libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"""

    private fun extensions(vararg names: String) =
        server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[${names.joinToString(",") { """{"name":"$it","versions":[1]}""" }}]""")

    // The server answers on the network's own threads, which the test's
    // clock does not wait for.
    private suspend fun awaitActions(model: HealthModel) {
        repeat(300) { if (model.actions == null) withContext(Dispatchers.IO) { Thread.sleep(10) } }
    }

    // Rows

    @Test
    fun copiesSitUnderTheSongWithTheOneToKeepFirst() {
        val rows = healthRows(checkLibrary(library, SubsonicHealth), HealthCheck.Duplicates)

        assertEquals(listOf("flac", "mp3"), rows.songs.map { it.id })
        assertEquals(listOf("1", "2"), rows.numbers)
        assertEquals(mapOf(0 to "Holocene by Artist"), rows.titles)
        assertEquals("2 copies. Same title, artist and length. Keep the first, FLAC, 16-bit, 44.1 kHz.", rows.details[0])
    }

    @Test
    fun aSplitAlbumSaysWhatDiffersAndNumbersByTrack() {
        val rows = healthRows(checkLibrary(library, SubsonicHealth), HealthCheck.SplitAlbums)

        assertEquals(listOf("a1", "b2"), rows.songs.map { it.id })
        assertEquals(listOf("1", "2"), rows.numbers)
        assertEquals("Split by Artist, shown as 2 albums", rows.titles[0])
        assertEquals("The year differs: 2020, none.", rows.details[0])
    }

    @Test
    fun aMissingTagListsItsSongsWithNoHeadings() {
        val rows = healthRows(checkLibrary(library, SubsonicHealth), HealthCheck.NoYear)

        assertEquals(listOf("b2"), rows.songs.map { it.id })
        assertTrue(rows.titles.isEmpty())
        assertEquals(listOf("1"), rows.numbers)
    }

    @Test
    fun eachCheckShowsTheColumnThatMatters() {
        assertTrue(SongColumn.Format in healthColumns(HealthCheck.Duplicates))
        assertTrue(SongColumn.Year in healthColumns(HealthCheck.SplitAlbums))
        assertTrue(SongColumn.Genre in healthColumns(HealthCheck.NoGenre))
        assertTrue(SongColumn.Year in healthColumns(HealthCheck.NoYear))
    }

    // The model

    @Test
    fun theReportIsWorkedOutOnTheWorkerAndOnlyOnce() = runTest {
        val worker = Executors.newSingleThreadExecutor { Thread(it, "health-worker") }
        val seen = ConcurrentHashMap.newKeySet<String>()
        // The songs note which threads read them.
        val watched = object : AbstractList<Song>() {
            override val size get() = library.size
            override fun get(index: Int): Song {
                seen += Thread.currentThread().name
                return library[index]
            }
        }
        try {
            val model = HealthModel({ null }, this, worker.asCoroutineDispatcher())
            model.check(watched)
            advanceUntilIdle()
            repeat(200) { if (model.report == null) withContext(Dispatchers.IO) { Thread.sleep(10) } }

            assertEquals(5, model.report!!.checked)
            assertEquals(HealthCheck.Duplicates, model.shown)
            // Only the worker read the songs, never the caller.
            assertTrue(seen.toString(), seen.isNotEmpty() && seen.all { it.startsWith("health-worker") })
            // The same songs again are not checked again.
            val first = model.report
            seen.clear()
            model.check(watched)
            advanceUntilIdle()
            assertTrue(first === model.report)
            assertTrue(seen.isEmpty())
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun aPickedCheckWithNothingLeftFallsBackToTheFirst() = runTest {
        val model = HealthModel({ null }, this, Dispatchers.Unconfined)
        model.check(library)
        advanceUntilIdle()
        model.picked = HealthCheck.NoGenre
        assertEquals(HealthCheck.Duplicates, model.shown)
        model.picked = HealthCheck.SplitAlbums
        assertEquals(HealthCheck.SplitAlbums, model.shown)
    }

    @Test
    fun nothingCanBeDeletedOnAServerWithoutTheExtension() = runTest {
        extensions("formPost")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.check(library)
        model.askServer()
        advanceUntilIdle()

        assertNull(model.actions)
        assertFalse(model.canDelete)
        assertTrue(server.calls.none { it.url.encodedPath.endsWith("getLibraryActions") })
    }

    @Test
    fun aRehearsingServer_OrAUserWhoIsNotAnAdmin_OffersNoDelete() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed.replace("\"dryRun\":false", "\"dryRun\":true"), type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitActions(model)
        assertEquals(true, model.actions?.dryRun)
        assertFalse(model.canDelete)

        server.answer("getLibraryActions", allowed.replace("\"keepDays\":30", "\"keepDays\":30,\"admin\":false"), type = "octo")
        val second = HealthModel({ client }, this, Dispatchers.Unconfined)
        second.askServer()
        advanceUntilIdle()
        awaitActions(second)
        assertEquals(false, second.actions?.admin)
        assertFalse(second.canDelete)
    }

    // Waits for the run to finish on the network's threads.
    private suspend fun awaitRun(model: HealthModel, outcome: () -> FixOutcome?) {
        repeat(300) { if (outcome() == null || model.running != null) withContext(Dispatchers.Default) { Thread.sleep(10) } }
    }

    @Test
    fun fixingCopiesFillsTheKeptOneFirst_ThenRemovesTheOther_ByIdAndNeverByARating() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed.replace("[\"remove\"]", "[\"remove\",\"retag\",\"undo\",\"restore\"]"), type = "octo")
        server.answerBy("libraryAction") { request ->
            val id = request.url.queryParameter("id")
            val action = request.url.queryParameter("action")
            server.ok(""""libraryAction":{"id":"$id","action":"$action","state":"applied","detail":"Done."}""", type = "octo")
        }
        val withTags = library.map { if (it.id == "mp3") it.copy(genre = "Folk", year = 2011) else if (it.id == "flac") it.copy(genre = null) else it }
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.check(withTags)
        model.askServer()
        advanceUntilIdle()
        awaitActions(model)

        val group = model.report!!.duplicates.single()
        val fix = duplicateFix(group, SubsonicHealth)
        var outcome: FixOutcome? = null
        model.run("Fixing copies", fix.steps(SubsonicHealth), HealthCheck.Duplicates) { outcome = it }
        advanceUntilIdle()
        awaitRun(model) { outcome }

        val calls = server.calls.filter { it.url.encodedPath.endsWith("libraryAction") }
        assertEquals(listOf("flac" to "retag", "mp3" to "remove"), calls.map { it.url.queryParameter("id") to it.url.queryParameter("action") })
        assertEquals("Folk", calls[0].url.queryParameter("genre"))
        assertEquals("true", calls[1].url.queryParameter("copy"))
        // Nothing went near a rating.
        assertTrue(server.calls.none { it.url.encodedPath.endsWith("setRating") || it.url.queryParameter("rating") != null })
        // The set is down to one copy, so it is no longer a duplicate.
        assertTrue(model.report!!.duplicates.isEmpty())
        assertEquals(setOf("flac"), model.changed)
        assertEquals(listOf(FixStep.Restore("mp3", "Holocene"), FixStep.Undo("flac", "Holocene")), outcome!!.undo)
        assertEquals("Removed 1 song, changed the tags of 1 song.", outcome!!.summary())
    }

    @Test
    fun aRehearsalChangesNothingAndSaysSo() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed, type = "octo")
        server.answer("libraryAction", """"libraryAction":{"id":"mp3","action":"remove","state":"rehearsed","detail":"Dry run"}""", type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.check(library)
        model.askServer()
        advanceUntilIdle()
        awaitActions(model)

        var outcome: FixOutcome? = null
        model.run("Deleting", listOf(FixStep.Remove("mp3", "Holocene"))) { outcome = it }
        advanceUntilIdle()
        awaitRun(model) { outcome }

        assertTrue(outcome!!.rehearsed)
        assertTrue("dry run" in outcome!!.summary())
        assertEquals(1, model.report!!.duplicates.size)
    }

    @Test
    fun aSongGivenItsYearLeavesNoYear_ButNotTheOtherChecks() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed.replace("[\"remove\"]", "[\"retag\",\"undo\"]"), type = "octo")
        server.answer("libraryAction", """"libraryAction":{"id":"b2","action":"retag","state":"applied","detail":"Changed the year."}""", type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.check(library)
        model.askServer()
        advanceUntilIdle()
        awaitActions(model)
        assertEquals(1, model.report!!.count(HealthCheck.NoYear))

        var outcome: FixOutcome? = null
        model.run("Filling in tags", listOf(FixStep.Retag("b2", "Two", mapOf("year" to "2020"))), HealthCheck.NoYear) { outcome = it }
        advanceUntilIdle()
        awaitRun(model) { outcome }

        assertEquals(0, model.report!!.count(HealthCheck.NoYear))
        // Its album is still split until the server's list says otherwise.
        assertEquals(1, model.report!!.count(HealthCheck.SplitAlbums))
    }

    @Test
    fun theTrashIsReadAndAPutBackSongLeavesIt() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed.replace("[\"remove\"]", "[\"remove\",\"restore\"]"), type = "octo")
        server.answer("getLibraryTrash", """"libraryTrash":{"keepDays":30,"songs":[{"id":"gone","title":"Gone","artist":"Artist","album":"Album","goneAt":"2026-11-04T00:00:00Z"}]}""", type = "octo")
        server.answer("libraryAction", """"libraryAction":{"id":"gone","action":"restore","state":"applied","detail":"Put back in your library."}""", type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitActions(model)
        assertTrue(model.actions!!.canRestore)

        model.readTrash()
        advanceUntilIdle()
        repeat(300) { if (model.trash == null) withContext(Dispatchers.Default) { Thread.sleep(10) } }
        assertEquals(listOf("Gone"), model.trash!!.songs.map { it.title })

        var outcome: FixOutcome? = null
        model.run("Putting back", listOf(FixStep.Restore("gone", "Gone"))) { outcome = it }
        advanceUntilIdle()
        awaitRun(model) { outcome }

        assertTrue(model.trash!!.songs.isEmpty())
        assertEquals("Put back 1 song.", outcome!!.summary())
    }

    @Test
    fun aRunEndingAfterAnotherServerTookItsPlaceShowsNothing_AndItsUndoIsNotSent() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed, type = "octo")
        val answer = CountDownLatch(1)
        server.answerBy("libraryAction") { request ->
            answer.await(5, TimeUnit.SECONDS)
            server.ok(""""libraryAction":{"id":"${request.url.queryParameter("id")}","action":"remove","state":"applied","detail":"Done."}""", type = "octo")
        }
        val first = client()
        var signedIn: SubsonicClient? = first
        val model = HealthModel({ signedIn }, this, Dispatchers.Unconfined)
        model.check(library)
        advanceUntilIdle()

        var outcome: FixOutcome? = null
        assertNull(model.run("Deleting", listOf(FixStep.Remove("mp3", "Holocene"))) { outcome = it })
        advanceUntilIdle()
        repeat(300) { if ("libraryAction" !in server.endpoints()) withContext(Dispatchers.Default) { Thread.sleep(10) } }

        // Another server is signed in to while the first still answers.
        signedIn = client()
        model.forget()
        answer.countDown()
        repeat(30) { withContext(Dispatchers.Default) { Thread.sleep(10) } }
        advanceUntilIdle()

        assertNull("Its result is not this server's to show", outcome)
        assertNull(model.running)
        assertTrue(model.changed.isEmpty())

        // Its Undo is for the first server, so it is not sent to this one.
        assertEquals(FIX_OTHER_SERVER, model.run("Putting it back", listOf(FixStep.Restore("mp3", "Holocene")), on = first))
        assertNull(model.running)
        assertEquals(1, server.endpoints().count { it == "libraryAction" })
    }

    @Test
    fun aSecondFixWhileOneRunsSaysWhy() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed, type = "octo")
        val answer = CountDownLatch(1)
        server.answerBy("libraryAction") { request ->
            answer.await(5, TimeUnit.SECONDS)
            server.ok(""""libraryAction":{"id":"${request.url.queryParameter("id")}","action":"remove","state":"applied","detail":"Done."}""", type = "octo")
        }
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.check(library)
        advanceUntilIdle()

        var outcome: FixOutcome? = null
        assertNull(model.run("Fixing copies", listOf(FixStep.Remove("mp3", "Holocene"))) { outcome = it })
        assertEquals(
            "Fixing copies is still going (0 of 1). Try again once it is done.",
            model.run("Deleting", listOf(FixStep.Remove("towers", "Towers"))),
        )
        answer.countDown()
        advanceUntilIdle()
        awaitRun(model) { outcome }
        assertEquals(listOf("mp3"), server.calls.filter { it.url.encodedPath.endsWith("libraryAction") }.map { it.url.queryParameter("id") })
    }

    // The one read, who can fix it, joins that still show apart

    private suspend fun awaitRead(model: HealthModel) {
        repeat(300) { if (model.actionsRead == ActionsRead.NotRead) withContext(Dispatchers.IO) { Thread.sleep(10) } }
    }

    // Red when a server that is not Octo is asked for its actions, or its read waits.
    @Test
    fun aServerThatIsNotOctoIsNotOctoAtOnceAndNeverAsked() = runTest {
        extensions("formPost")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitRead(model)
        assertEquals(ActionsRead.NotOcto, model.actionsRead)
        assertEquals(ActionsRead.NotOcto, model.readSettled)
        assertNull(model.actions)
        assertTrue(server.calls.none { it.url.encodedPath.endsWith("getLibraryActions") })
    }

    // Red when an answer with no actions in it reads as "actions off".
    @Test
    fun anOctoServerWhoseAnswerHoldsNoActionsIsAFailedRead() = runTest {
        extensions("octoAcquisitions")
        server.answer("getLibraryActions", """"other":1""", type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitRead(model)
        assertEquals(ActionsRead.Failed, model.actionsRead)
        assertEquals(Refusal.Unknown, refusalFor(HealthCheck.Duplicates, model.actionsRead))
    }

    // Positive twin: an Octo server with library actions off is read as that, and the owner is told what to switch on.
    @Test
    fun anOctoServerWithLibraryActionsOffIsReadNotFailed() = runTest {
        extensions("octoAcquisitions")
        server.answer("getLibraryActions", allowed.replace("\"enabled\":true", "\"enabled\":false"), type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitRead(model)
        assertEquals(false, model.actions?.enabled)
        assertFalse(model.canDelete)
        assertEquals(Refusal.AdminBlockers(off = true, actionOff = false, notAllowed = false, rehearsal = false), refusalFor(HealthCheck.Duplicates, model.actionsRead))
    }

    // Red when a failed refresh turns a good read into a refusal.
    @Test
    fun aFailedRefreshKeepsWhatWasRead() = runTest {
        extensions("octoAcquisitions")
        server.answer("getLibraryActions", allowed, type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitRead(model)
        val first = model.actionsRead
        assertTrue(first is ActionsRead.Read)
        server.answer("getLibraryActions", """"other":1""", type = "octo")
        model.readNow()
        assertEquals(first, model.actionsRead)
    }

    // Red when the page waits for ever, or says the answer is in when it is not.
    @Test
    fun aReadThatDoesNotAnswerInTimeIsSettledAsNotRead() = runTest {
        val release = CountDownLatch(1)
        server.answerBy("getOpenSubsonicExtensions") {
            release.await(5, TimeUnit.SECONDS)
            server.ok(""""openSubsonicExtensions":[{"name":"octoAcquisitions","versions":[1]}]""", type = "octo")
        }
        server.answer("getLibraryActions", allowed, type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined, actionsWaitMs = 50)
        model.askServer()
        assertNull(model.readSettled)
        advanceTimeBy(60)
        assertEquals(ActionsRead.NotRead, model.readSettled)
        release.countDown()
        advanceUntilIdle()
        awaitRead(model)
        assertTrue(model.readSettled is ActionsRead.Read)
    }

    @Test
    fun aSignInWithNoUsernameOffersNothingAndIsToldToSignIn() = runTest {
        extensions("octoAcquisitions")
        server.answer("getLibraryActions", allowed.replace("\"keepDays\":30", "\"keepDays\":30,\"caller\":\"unnamed\""), type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitRead(model)
        assertNull(model.actions)
        assertFalse(model.canDelete)
        assertEquals(Refusal.NoUsername, refusalFor(HealthCheck.Duplicates, model.actionsRead))
    }

    private val splitAnswer = """"libraryAction":{"id":"b2","action":"joinAlbum","state":"applied","detail":"Done.","merges":"%s"%s}"""

    private suspend fun kotlinx.coroutines.test.TestScope.joined(merges: String, reason: String): HealthModel {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer("getLibraryActions", allowed.replace("[\"remove\"]", "[\"joinAlbum\",\"retag\",\"undo\"]"), type = "octo")
        server.answer("libraryAction", splitAnswer.format(merges, if (reason.isEmpty()) "" else ",\"mergeReason\":\"$reason\""), type = "octo")
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.check(library)
        model.askServer()
        advanceUntilIdle()
        awaitRead(model)
        assertEquals(1, model.report!!.count(HealthCheck.SplitAlbums))
        var outcome: FixOutcome? = null
        model.run("Joining albums", listOf(FixStep.JoinAlbum("b2", "Two", "a1")), HealthCheck.SplitAlbums) { outcome = it }
        advanceUntilIdle()
        awaitRun(model) { outcome }
        return model
    }

    // Red when a join the server says still shows apart leaves its check.
    @Test
    fun aJoinThatStillShowsApartIsNotSettledOutOfItsCheckButCanBeUndone() = runTest {
        val model = joined("no", "folder")
        assertEquals(1, model.report!!.count(HealthCheck.SplitAlbums))
        assertTrue("b2" in model.changed)
    }

    // Positive twin: a join the server says merged leaves the check.
    @Test
    fun aJoinThatMergedIsSettledOutOfItsCheck() = runTest {
        val model = joined("yes", "")
        assertEquals(0, model.report!!.count(HealthCheck.SplitAlbums))
        assertTrue("b2" in model.changed)
    }

    // The rows

    private val sameYear = listOf(
        song("s1", "One", album = "Same", albumId = "p", track = 1),
        song("s2", "Two", album = "Same", albumId = "q", track = 2),
    )

    // Red when the folder line shows without the folder rule, or not with it.
    @Test
    fun aSplitAlbumUnderTheFolderRuleSaysItsPartsAreInDifferentFolders() {
        val report = checkLibrary(sameYear, SubsonicHealth)
        assertEquals(SPLIT_BY_FOLDER, healthRows(report, HealthCheck.SplitAlbums, AlbumRule.Folder).details[0])
        assertTrue(healthRows(report, HealthCheck.SplitAlbums).details[0]!!.startsWith("Something else in the tags differs"))
        assertTrue(healthRows(report, HealthCheck.SplitAlbums, AlbumRule.Tags).details[0]!!.startsWith("Something else in the tags differs"))
    }

    // Red when the page stops passing its count and its libraries to the words: one finding is
    // "this album", every album kept apart by libraries has no who line (nobody can join it) and
    // goes into one library by hand, and a page with an album that is not keeps its who line and
    // the folder line.
    @Test
    fun theAboutWordsTakeTheCountAndWhetherEveryAlbumIsKeptApartByLibraries() {
        val report = checkLibrary(sameYear, SubsonicHealth)
        val check = HealthCheck.SplitAlbums
        val every = CrossLibraryIndex(listOf(SplitNote(listOf("s2"), "crossLibrary")))
        val one = aboutWords(check, Refusal.OwnerOnly, AlbumRule.Folder, false, report, every)
        assertEquals(check.meaning(1, crossLibrary = true), one.primary)
        assertNull(one.who)
        assertEquals("By hand: Move the album's songs into one library, then let the server rescan.", one.hand)
        val none = aboutWords(check, Refusal.OwnerOnly, AlbumRule.Folder, false, report, CrossLibraryIndex.None)
        assertEquals(check.handLine(AlbumRule.Folder), none.hand)
        val elsewhere = aboutWords(check, Refusal.OwnerOnly, AlbumRule.Folder, false, report, CrossLibraryIndex(listOf(SplitNote(listOf("zzz"), "crossLibrary"))))
        assertEquals(check.handLine(AlbumRule.Folder), elsewhere.hand)
        // Two albums, one kept apart by libraries: plural, and the folder line.
        val two = checkLibrary(sameYear + listOf(song("s3", "Three", album = "Other", albumId = "r", track = 1), song("s4", "Four", album = "Other", albumId = "t", track = 2)), SubsonicHealth)
        val mixed = aboutWords(check, Refusal.OwnerOnly, AlbumRule.Folder, false, two, every)
        assertTrue(mixed.primary, "can join these albums" in mixed.primary)
        assertEquals(check.handLine(AlbumRule.Folder), mixed.hand)
    }

    // Red when a fill-in check with one song still says "the others can be looked up": the page's
    // words take the check's count, so one song reads that it can be looked up itself.
    @Test
    fun aNoYearCheckWithOneSongSaysThatSongCanBeLookedUp() {
        val report = checkLibrary(library, SubsonicHealth)
        assertEquals(1, report.count(HealthCheck.NoYear))
        val about = aboutWords(HealthCheck.NoYear, null, null, true, report, CrossLibraryIndex.None)
        assertEquals(
            "${HealthCheck.NoYear.meaning(1)} Fills in the tag where the rest of the album agrees on it. " +
                "If it does not, the song can be looked up the way a download is tagged, and every change is shown before it is written.",
            about.primary,
        )
    }

    // Red when the refusal is again only buried in the meaning's paragraph: it comes apart as its
    // own sentence, the end of the primary words, so the page can set it in a note of its own.
    @Test
    fun theAboutWordsKeepTheRefusalApartFromTheMeaning() {
        val report = checkLibrary(sameYear, SubsonicHealth)
        val check = HealthCheck.SplitAlbums
        val refused = aboutWords(check, Refusal.OwnerOnly, AlbumRule.Folder, false, report, CrossLibraryIndex.None)
        val who = refused.who!!
        assertTrue(refused.primary, refused.primary.endsWith(" $who"))
        assertEquals(check.meaning(1), refused.primary.removeSuffix(" $who"))
        assertEquals(null, aboutWords(check, null, AlbumRule.Folder, true, report, CrossLibraryIndex.None).who)
    }

    @Test
    fun anAlbumTheServerHoldsInTwoLibrariesSaysSo() {
        val report = checkLibrary(sameYear, SubsonicHealth)
        val cross = CrossLibraryIndex(listOf(SplitNote(listOf("s2"), "crossLibrary")))
        val album = report.splitAlbums.single()
        assertTrue(album.isCrossLibrary(cross))
        assertTrue(healthRows(report, HealthCheck.SplitAlbums, AlbumRule.Folder, cross).details[0]!!.endsWith(CROSS_LIBRARY_LINE))
        // Red when the folder reason comes back: an album kept apart by libraries is apart for that alone.
        // And the false claim stays out: this album's tags agree, so only the note is left.
        assertEquals(CROSS_LIBRARY_LINE, healthRows(report, HealthCheck.SplitAlbums, AlbumRule.Folder, cross).details[0])
        assertFalse(healthRows(report, HealthCheck.SplitAlbums, AlbumRule.Folder, cross).details[0]!!.contains("Something else in the tags differs"))
        assertFalse(healthRows(report, HealthCheck.SplitAlbums, AlbumRule.Folder, cross).details[0]!!.contains(SPLIT_BY_FOLDER))
        // Positive twin: another album's note leaves it as it was.
        val other = CrossLibraryIndex(listOf(SplitNote(listOf("zzz"), "crossLibrary")))
        assertFalse(album.isCrossLibrary(other))
        assertEquals(SPLIT_BY_FOLDER, healthRows(report, HealthCheck.SplitAlbums, AlbumRule.Folder, other).details[0])
        // A row overlapping two notes takes none.
        val two = CrossLibraryIndex(listOf(SplitNote(listOf("s1"), "crossLibrary"), SplitNote(listOf("s2"), "crossLibrary")))
        assertFalse(album.isCrossLibrary(two))
    }

    // Red when the page's paragraph asks the fixes only while no run is going: it then switches
    // to the by-hand advice as a run starts, and back when it ends.
    @Test
    fun theParagraphAsksTheSameBeforeDuringAndAfterARun() {
        for (running in listOf(false, true, false)) assertTrue(fixesAsked(running = running, whileRunning = true))
        // The header keeps its own call: its buttons give way to the progress line.
        assertTrue(fixesAsked(running = false, whileRunning = false))
        assertFalse(fixesAsked(running = true, whileRunning = false))
    }

    // Red when a run of one step counts "0 of 1", fills a ring that cannot, or offers a Stop that
    // cannot stop a step already sent; a run of several keeps its count, ring and Stop.
    @Test
    fun aRunOfOneStepSaysWhatItDoesAndAMultiStepRunCounts() {
        val one = FixProgress("Putting back", 0, 1)
        assertEquals("Putting back…", one.words)
        assertEquals(null, one.fraction)
        assertFalse(one.stoppable)
        val many = FixProgress("Putting back", 1, 4)
        assertEquals("Putting back: 1 of 4", many.words)
        assertEquals(0.25f, many.fraction!!, 0.0001f)
        assertTrue(many.stoppable)
    }

    @Test
    fun personalEditsCountsOnlyFullyPersonalSetsAndFallsBackToOwnerOnlyWhenOnlySharedFindingsExist() = runTest {
        extensions("octoAcquisitions", "octoLibraryActions")
        server.answer(
            "getLibraryActions",
            """"libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"admin":false,"personalEdits":true,"actions":["remove","retag","joinAlbum","lookup","undo","restore","cover"],"keepDays":30}""",
            type = "octo",
        )
        val client = client()
        val model = HealthModel({ client }, this, Dispatchers.Unconfined)
        model.askServer()
        advanceUntilIdle()
        awaitActions(model)
        assertTrue(model.actions!!.personalOnly)
        assertTrue(model.actions!!.canRemoveDuplicates)
        // Global delete from disk stays admin-only.
        assertFalse(model.canDelete)

        val personalDup = listOf(
            song("p1", "Own", suffix = "flac").copy(octoPersonal = true),
            song("p2", "Own", suffix = "mp3", bitRate = 320).copy(octoPersonal = true),
        )
        val mixedDup = listOf(
            song("m1", "Mixed", suffix = "flac").copy(octoPersonal = true),
            song("m2", "Mixed", suffix = "mp3", bitRate = 320).copy(octoPersonal = false),
        )
        val splitMixed = listOf(
            song("sm1", "One", album = "MixedAlbum", albumId = "mx1", track = 1).copy(octoPersonal = true),
            song("sm2", "Two", album = "MixedAlbum", albumId = "mx2", year = null, track = 2).copy(octoPersonal = false),
        )
        val noLenShared = listOf(
            song("nl1", "Cut", seconds = 0).copy(octoPersonal = false),
        )

        val report = checkLibrary(personalDup + mixedDup + splitMixed + noLenShared, SubsonicHealth)
        // Duplicates: 1 all-personal set, 1 mixed (non-personal) set.
        assertEquals(1 to 1, personalFixCounts(HealthCheck.Duplicates, report))
        // SplitAlbums: 0 all-personal albums, 1 mixed album -> falls back to OwnerOnly!
        assertEquals(0 to 1, personalFixCounts(HealthCheck.SplitAlbums, report))
        val splitWords = aboutWords(HealthCheck.SplitAlbums, null, AlbumRule.Tags, fixable = false, report = report, cross = CrossLibraryIndex.None, personalOnly = true)
        assertTrue(splitWords.primary, splitWords.primary.contains("Only your server's owner"))
        assertTrue(splitWords.hand != null)
        // NoLength: unfiltered and exempt from OwnerOnly fallback.
        assertEquals(1 to 0, personalFixCounts(HealthCheck.NoLength, report))
        val noLenWords = aboutWords(HealthCheck.NoLength, null, null, fixable = true, report = report, cross = CrossLibraryIndex.None, personalOnly = true)
        assertFalse(noLenWords.primary, noLenWords.primary.contains("Only your server's owner"))
    }
}
