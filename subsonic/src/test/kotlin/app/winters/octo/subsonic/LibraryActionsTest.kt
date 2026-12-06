package app.winters.octo.subsonic

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

// Octo's library actions: what the user may do, and taking a song out of
// the library, never by a rating.
class LibraryActionsTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun client() = SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient())

    private fun answer(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    private fun ok(inner: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","openSubsonic":true,$inner}}"""

    @Test
    fun readsWhatTheUserMayDo() = runTest {
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"""))
        val actions = client().libraryActions()

        val request = server.takeRequest()
        assertEquals("/rest/getLibraryActions", request.url.encodedPath)
        assertEquals("winters", request.url.queryParameter("u"))
        assertEquals(LibraryActions(enabled = true, allowed = true, dryRun = false, actions = listOf("remove"), keepDays = 30), actions)
        assertTrue(actions.canRemove)
    }

    @Test
    fun removingNeedsTheSwitchTheAllowlistARealRunAndTheAction() {
        val all = LibraryActions(enabled = true, allowed = true, dryRun = false, actions = listOf("remove"), keepDays = 30)
        assertTrue(all.canRemove)
        assertFalse(all.copy(enabled = false).canRemove)
        assertFalse(all.copy(allowed = false).canRemove)
        assertFalse(all.copy(dryRun = true).canRemove)
        assertFalse(all.copy(actions = emptyList()).canRemove)
        assertFalse(LibraryActions().canRemove)
    }

    @Test
    fun aMissingAnswerMeansNothingIsAllowed() = runTest {
        answer(ok(""""x":1"""))
        assertFalse(client().libraryActions().canRemove)
    }

    @Test
    fun removeAsksForTheSongByIdAndReadsTheOutcome() = runTest {
        answer(ok(""""libraryAction":{"id":"abc","action":"remove","state":"applied","detail":"Removed. It will not be downloaded again."}"""))
        val result = client().libraryAction("abc")

        val request = server.takeRequest()
        assertEquals("/rest/libraryAction", request.url.encodedPath)
        assertEquals("abc", request.url.queryParameter("id"))
        assertEquals("remove", request.url.queryParameter("action"))
        // Nothing about ratings goes with it.
        assertEquals(null, request.url.queryParameter("rating"))
        assertEquals(LibraryActionState.Applied, result.outcome)
        assertEquals("Removed. It will not be downloaded again.", result.detail)
    }

    @Test
    fun readsEveryStateAndToleratesNewOnes() {
        assertEquals(LibraryActionState.Rehearsed, LibraryActionState.of("rehearsed"))
        assertEquals(LibraryActionState.Skipped, LibraryActionState.of(" Skipped "))
        assertEquals(LibraryActionState.Unresolved, LibraryActionState.of("unresolved"))
        assertEquals(LibraryActionState.Failed, LibraryActionState.of("failed"))
        assertEquals(LibraryActionState.Unknown, LibraryActionState.of("pending"))
        assertEquals(LibraryActionState.Unknown, LibraryActionState.of(null))
    }

    @Test
    fun readsTheUpgradeActionAndHowManyRunAtOnce() = runTest {
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove","upgrade"],"keepDays":30,"parallel":3}"""))
        val actions = client().libraryActions()

        assertEquals(listOf("remove", "upgrade"), actions.actions)
        assertEquals(3, actions.parallel)
        assertTrue(actions.canUpgrade)
    }

    @Test
    fun readsWhereTheServerLooksForABetterCopy() = runTest {
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove","upgrade"],"keepDays":30,"parallel":3,"upgradeSource":"Lidarr"}"""))
        assertEquals("Lidarr", client().libraryActions().upgradeSource)
    }

    @Test
    fun noUpgradeSourceMeansNoneIsNamed() = runTest {
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30,"upgradeSource":null}"""))
        assertEquals(null, client().libraryActions().upgradeSource)
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"""))
        assertEquals(null, client().libraryActions().upgradeSource)
    }

    @Test
    fun anOlderServerRunsOneAtATimeAndCannotUpgrade() = runTest {
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"""))
        val actions = client().libraryActions()

        assertEquals(1, actions.parallel)
        assertTrue(actions.canRemove)
        assertFalse(actions.canUpgrade)
    }

    @Test
    fun upgradingNeedsTheSwitchTheAllowlistARealRunAndTheAction() {
        val all = LibraryActions(enabled = true, allowed = true, dryRun = false, actions = listOf("upgrade"))
        assertTrue(all.canUpgrade)
        assertFalse(all.canRemove)
        assertFalse(all.copy(enabled = false).canUpgrade)
        assertFalse(all.copy(allowed = false).canUpgrade)
        // A rehearsal would only fill the queue with songs never swapped.
        assertFalse(all.copy(dryRun = true).canUpgrade)
        assertFalse(all.copy(actions = listOf("remove")).canUpgrade)
        assertFalse(LibraryActions().canUpgrade)
    }

    @Test
    fun anUpgradeIsAskedForByIdAndAnsweredAtOnce() = runTest {
        answer(ok(""""libraryAction":{"id":"abc","action":"upgrade","state":"queued","detail":"Queued."}"""))
        val result = client().libraryAction("abc", LIBRARY_ACTION_UPGRADE)

        val request = server.takeRequest()
        assertEquals("/rest/libraryAction", request.url.encodedPath)
        assertEquals("abc", request.url.queryParameter("id"))
        assertEquals("upgrade", request.url.queryParameter("action"))
        assertEquals(LibraryActionState.Queued, result.outcome)
    }

    @Test
    fun anUpgradeTheServerWillNotDoSaysWhy() = runTest {
        answer(ok(""""libraryAction":{"id":"abc","action":"upgrade","state":"skipped","detail":"It is lossless already."}"""))
        val result = client().libraryAction("abc", LIBRARY_ACTION_UPGRADE)

        assertEquals(LibraryActionState.Skipped, result.outcome)
        assertEquals("It is lossless already.", result.detail)
    }

    @Test
    fun readsTheUpgradesAskedFor() = runTest {
        answer(
            ok(
                """"upgrades":[""" +
                    """{"id":"a","title":"Holocene","artist":"Bon Iver","album":"Bon Iver","state":"working","detail":null,"progress":0.25,"updatedAt":"2026-10-03T12:00:00Z"},""" +
                    """{"id":"b","title":"Towers","artist":"Bon Iver","album":"Bon Iver","state":"notFound","detail":"No Soulseek result was lossless.","progress":null,"updatedAt":"2026-10-03T12:01:00Z"}""" +
                    """]""",
            ),
        )
        val upgrades = client().upgrades()

        val request = server.takeRequest()
        assertEquals("/rest/getUpgrades", request.url.encodedPath)
        assertEquals("winters", request.url.queryParameter("u"))
        assertEquals(2, upgrades.size)
        val (working, missing) = upgrades
        assertEquals(UpgradeStage.Working, working.stage)
        assertEquals(0.25f, working.fraction)
        assertTrue(working.stage.pending)
        assertEquals(UpgradeStage.NotFound, missing.stage)
        assertEquals(null, missing.fraction)
        assertFalse(missing.stage.pending)
        assertEquals("No Soulseek result was lossless.", missing.detail)
    }

    @Test
    fun noUpgradesListedMeansNone() = runTest {
        answer(ok(""""x":1"""))
        assertEquals(emptyList<Upgrade>(), client().upgrades())
    }

    @Test
    fun readsEveryUpgradeStateAndToleratesNewOnes() {
        assertEquals(UpgradeStage.Queued, UpgradeStage.of("queued"))
        assertEquals(UpgradeStage.Waiting, UpgradeStage.of("waiting"))
        assertEquals(UpgradeStage.Working, UpgradeStage.of(" Working "))
        assertEquals(UpgradeStage.Upgraded, UpgradeStage.of("upgraded"))
        assertEquals(UpgradeStage.NotFound, UpgradeStage.of("notFound"))
        assertEquals(UpgradeStage.NotFound, UpgradeStage.of("notfound"))
        assertEquals(UpgradeStage.Rehearsed, UpgradeStage.of("rehearsed"))
        assertEquals(UpgradeStage.Skipped, UpgradeStage.of("skipped"))
        assertEquals(UpgradeStage.Failed, UpgradeStage.of("failed"))
        assertEquals(UpgradeStage.Unknown, UpgradeStage.of("paused"))
        assertEquals(UpgradeStage.Unknown, UpgradeStage.of(null))
        // Only the three the server is still on are worth asking about again.
        assertEquals(
            setOf(UpgradeStage.Queued, UpgradeStage.Waiting, UpgradeStage.Working),
            UpgradeStage.entries.filter { it.pending }.toSet(),
        )
    }

    @Test
    fun aProgressOutsideZeroToOneIsKeptInside() {
        assertEquals(1f, Upgrade(progress = 1.5).fraction)
        assertEquals(0f, Upgrade(progress = -0.5).fraction)
        assertEquals(null, Upgrade(progress = Double.NaN).fraction)
    }

    @Test
    fun aServerErrorIsThrown() = runTest {
        answer("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":10,"message":"Required parameter is missing: id"}}}""")
        try {
            client().libraryAction("")
            fail("expected an error")
        } catch (e: SubsonicException) {
            // expected
        }
    }

    // Version 3

    private val v3 = LibraryActions(
        enabled = true, allowed = true, dryRun = false, keepDays = 30, admin = true,
        actions = listOf("remove", "retag", "joinAlbum", "lookup", "undo", "restore", "cover"),
    )

    @Test
    fun everyFixNeedsAnAdmin_AndAnOlderServerThatDoesNotSayCountsAsOne() = runTest {
        assertTrue(v3.canRemove && v3.canEdit && v3.canRestore && v3.canJoinAlbums && v3.canLookUp && v3.canAddCover)
        val notAdmin = v3.copy(admin = false)
        assertFalse(notAdmin.canRemove || notAdmin.canEdit || notAdmin.canRestore || notAdmin.canJoinAlbums || notAdmin.canLookUp || notAdmin.canAddCover)
        assertFalse(v3.copy(dryRun = true).canEdit)
        // A version 1 server never sends "admin" and never asked for one.
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"""))
        val old = client().libraryActions()
        assertTrue(old.canRemove)
        assertFalse(old.canEdit)
    }

    @Test
    fun retagSendsTheTagsByTheServersNames_AndReadsBeforeAndAfter() = runTest {
        answer(ok(""""libraryAction":{"id":"abc","action":"retag","state":"applied","detail":"Changed the year.","before":{"year":null,"title":"Angel"},"after":{"year":"1998","title":"Angel"}}"""))
        val result = client().libraryAction("abc", LIBRARY_ACTION_RETAG, mapOf(SongTag.YEAR to "1998", SongTag.GENRE to ""))

        val request = server.takeRequest()
        assertEquals("retag", request.url.queryParameter("action"))
        assertEquals("abc", request.url.queryParameter("id"))
        assertEquals("1998", request.url.queryParameter("year"))
        assertEquals("", request.url.queryParameter("genre"))
        assertEquals(LibraryActionState.Applied, result.outcome)
        assertEquals(null, result.before?.get("year"))
        assertEquals("1998", result.after?.get("year"))
    }

    @Test
    fun aLookupReadsTheFileAndWhatWasFound() = runTest {
        answer(ok(""""libraryAction":{"id":"abc","action":"lookup","state":"found","detail":null,"current":{"title":"Angel","year":null},"suggested":{"title":"Angel","year":"1998"},"confidence":"Strong","source":"Fingerprint","release":"'Mezzanine' 1998"}"""))
        val lookup = client().lookUpTags("abc")

        assertEquals("lookup", server.takeRequest().url.queryParameter("action"))
        assertTrue(lookup.found)
        assertTrue(lookup.sure)
        assertEquals(null, lookup.current["year"])
        assertEquals("1998", lookup.suggested["year"])
        assertEquals("Fingerprint", lookup.source)
    }

    @Test
    fun readsTheTrash() = runTest {
        answer(ok(""""libraryTrash":{"keepDays":30,"songs":[{"id":"abc","title":"Angel","artist":"Massive Attack","album":"Mezzanine","removedBy":"winters","removedAt":"2026-10-04T10:00:00Z","goneAt":"2026-11-04T00:00:00Z"}]}"""))
        val trash = client().libraryTrash()

        assertEquals("/rest/getLibraryTrash", server.takeRequest().url.encodedPath)
        assertEquals(30, trash.keepDays)
        assertEquals("Angel", trash.songs.single().title)
        assertEquals("2026-11-04T00:00:00Z", trash.songs.single().goneAt)
    }

    // Who can fix it: who the caller is and what Better quality and the album rule read as

    // Red when an old server's answer, with none of the new fields, reads as
    // anything but "named, admin known, Better quality from its actions".
    @Test
    fun anOlderServerLeavesTheNewFieldsOutAndTheyReadAsWhatItAlwaysMeant() = runTest {
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove","upgrade"],"keepDays":30,"admin":true}"""))
        val old = client().libraryActions()
        assertTrue(old.adminKnown)
        assertTrue(old.named)
        assertEquals("named", old.caller)
        assertEquals(null, old.upgrade)
        assertEquals(UpgradeStatus.On, old.upgradeState)
        assertEquals("", old.upgradeSources)
        assertEquals(null, old.albumRule)
        assertEquals(null, old.albumRuleKind)
        assertEquals(emptyList<SplitNote>(), old.splitNotes)
        answer(ok(""""libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"""))
        assertEquals(null, client().libraryActions().upgradeState)
    }

    @Test
    fun theNewFieldsReadAsTheServerSaysThem() = runTest {
        answer(
            ok(
                """"libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30,"admin":false,"adminKnown":false,""" +
                    """"caller":"unnamed","upgrade":"noSource","upgradeSources":"Soulseek or Lidarr","albumRule":"folderOnly",""" +
                    """"splitNotes":[{"songs":["a","b"],"reason":"crossLibrary"}]}""",
            ),
        )
        val actions = client().libraryActions()
        assertFalse(actions.adminKnown)
        assertFalse(actions.admin)
        assertFalse(actions.named)
        assertEquals(UpgradeStatus.NoSource, actions.upgradeState)
        assertEquals("Soulseek or Lidarr", actions.upgradeSources)
        assertEquals(AlbumRule.FolderOnly, actions.albumRuleKind)
        assertEquals(listOf(SplitNote(listOf("a", "b"), "crossLibrary")), actions.splitNotes)
        assertTrue(actions.splitNotes.single().crossLibrary)
        // A user who may not be an admin can do none of the admin's fixes.
        assertFalse(actions.canRemove)
    }

    // Red when a word this app does not know throws or reads as a known one.
    @Test
    fun aWordTheAppDoesNotKnowReadsAsUnknownNeverThrows() = runTest {
        answer(
            ok(
                """"libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"actions":["upgrade"],"keepDays":30,"caller":"stranger",""" +
                    """"upgrade":"later","albumRule":"cleverly","splitNotes":[{"songs":["a"],"reason":"someDay"}]}""",
            ),
        )
        val actions = client().libraryActions()
        assertTrue(actions.named)
        assertEquals(UpgradeStatus.On, actions.upgradeState)
        assertEquals(AlbumRule.Unknown, actions.albumRuleKind)
        assertFalse(actions.splitNotes.single().crossLibrary)
    }

    @Test
    fun aJoinAskedForSendsTheMergesMarkerAndReadsWhatTheServerSaidOfTheAlbum() = runTest {
        answer(
            ok(
                """"libraryAction":{"id":"abc","action":"joinAlbum","state":"skipped","detail":"Nothing to change: its album tags match the album's.",""" +
                    """"unchanged":true,"merges":"no","mergeReason":"folder"}""",
            ),
        )
        val result = client().joinAlbum("abc", "lead")
        val request = server.takeRequest()
        assertEquals("joinAlbum", request.url.queryParameter("action"))
        assertEquals("lead", request.url.queryParameter("like"))
        assertEquals("1", request.url.queryParameter(LIBRARY_JOIN_MERGES))
        assertTrue(result.unchanged)
        assertEquals(Merge.No, result.merge)
        assertEquals(MergeReason.Folder, result.mergeWhy)
    }

    // Red when an old server's join answer, with no new field, reads as one
    // that said something about the album.
    @Test
    fun anOlderServersJoinAnswerSaysNothingAboutTheAlbum() = runTest {
        answer(ok(""""libraryAction":{"id":"abc","action":"joinAlbum","state":"applied","detail":"Moved onto Mezzanine."}"""))
        val result = client().libraryAction("abc", LIBRARY_ACTION_JOIN_ALBUM, mapOf("like" to "lead"))
        assertFalse(result.unchanged)
        assertEquals(null, result.merge)
        assertEquals(null, result.mergeWhy)
        assertEquals(LibraryActionState.Applied, result.outcome)
    }

    @Test
    fun anUnknownMergesWordReadsAsUnknownAndAnUnknownReasonAsNone() = runTest {
        answer(ok(""""libraryAction":{"id":"abc","action":"joinAlbum","state":"applied","merges":"maybe","mergeReason":"weather"}"""))
        val result = client().libraryAction("abc", LIBRARY_ACTION_JOIN_ALBUM, mapOf("like" to "lead"))
        assertEquals(Merge.Unknown, result.merge)
        assertEquals(null, result.mergeWhy)
    }

    @Test
    fun everyKnownMergeAndReasonWordReadsBack() {
        assertEquals(listOf(Merge.Yes, Merge.No, Merge.Unknown), listOf("yes", "no", "unknown").map { Merge.of(it) })
        assertEquals(
            listOf(MergeReason.Folder, MergeReason.FolderOnly, MergeReason.ReleaseIds, MergeReason.Libraries),
            listOf("folder", "folderOnly", "releaseIds", "libraries").map { MergeReason.of(it) },
        )
        assertEquals(listOf(AlbumRule.Tags, AlbumRule.Folder, AlbumRule.FolderOnly, AlbumRule.Unknown), listOf("tags", "folder", "folderOnly", "unknown").map { AlbumRule.of(it) })
    }

    @Test
    fun personalEditsUnlocksHealthCapabilitiesWithoutGlobalDeleteFromDisk() = runTest {
        answer(
            ok(
                """"libraryActions":{"enabled":true,"allowed":true,"dryRun":false,"admin":false,"personalEdits":true,""" +
                    """"actions":["remove","retag","joinAlbum","lookup","undo","restore","cover"],"keepDays":30}""",
            ),
        )
        val member = client().libraryActions()
        assertFalse(member.admin)
        assertTrue(member.personalEdits)
        assertTrue(member.personalOnly)
        // Global "Delete from disk" stays admin-only.
        assertFalse(member.canRemove)
        // Scoped Library health actions are enabled for the member's personal library.
        assertTrue(member.canRemoveDuplicates)
        assertTrue(member.canEdit)
        assertTrue(member.canRestore)
        assertTrue(member.canJoinAlbums)
        assertTrue(member.canLookUp)
        assertTrue(member.canAddCover)
        // Rehearsal still disables them.
        val dry = member.copy(dryRun = true)
        assertFalse(dry.canRemoveDuplicates || dry.canEdit || dry.canRestore || dry.canJoinAlbums || dry.canLookUp || dry.canAddCover)
    }
}
