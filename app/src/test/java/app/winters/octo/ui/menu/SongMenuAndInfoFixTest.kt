package app.winters.octo.ui.menu

import app.winters.octo.lyrics.Lyrics
import app.winters.octo.lyrics.LyricsSource
import app.winters.octo.playback.supportsStreamVersionFeed
import app.winters.octo.player.LyricsState
import app.winters.octo.player.PlayingSong
import app.winters.octo.player.SongFixController
import app.winters.octo.player.SongFixPort
import app.winters.octo.player.SongFixWatcher
import app.winters.octo.player.StreamVersionsSheet
import app.winters.octo.player.VersionsPort
import app.winters.octo.player.lyricsStateForSong
import app.winters.octo.player.runPutBackUndo
import app.winters.octo.songfix.SONG_FIX_EXTENSION_V1
import app.winters.octo.songfix.SONG_FIX_MAX_POLL_TICKS
import app.winters.octo.songfix.SONG_FIX_POLL_INTERVAL_MS
import app.winters.octo.songfix.STREAM_VERSIONS_EXTENSION_V1
import app.winters.octo.songfix.SongFixSheetState
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.songfix.offersSongFix
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyAbilities
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.FixIssue
import app.winters.octo.subsonic.FixOrigin
import app.winters.octo.subsonic.MetadataPaths
import app.winters.octo.subsonic.PICKED_OCTO
import app.winters.octo.subsonic.PICKED_PERSON
import app.winters.octo.subsonic.PLAYS_FROM_STREAM
import app.winters.octo.subsonic.PutBackInfo
import app.winters.octo.subsonic.ReloadMode
import app.winters.octo.subsonic.SONG_FIX_ACTION_PUT_BACK
import app.winters.octo.subsonic.SONG_FIX_ACTION_REPLACE
import app.winters.octo.subsonic.SONG_FIX_ACTION_REQUEST_FIX
import app.winters.octo.subsonic.STREAM_VERSION_CHANGES_EXTENSION
import app.winters.octo.subsonic.SongFixOptions
import app.winters.octo.subsonic.SongFixSnapshot
import app.winters.octo.subsonic.StreamVersion
import app.winters.octo.subsonic.StreamVersionPlaying
import app.winters.octo.subsonic.StreamVersions
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.VERSION_KIND_VIDEO
import app.winters.octo.subsonic.WrongVersionKind
import app.winters.octo.versions.StreamVersionsSheetState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SongMenuAndInfoFixTest {
    private data class FixCall(
        val id: String,
        val action: String,
        val issue: FixIssue?,
        val mismatch: WrongVersionKind?,
        val manualPick: Boolean,
        val note: String?,
    )

    private data class ReplacedCall(
        val songId: String,
        val title: String,
        val reloadMode: ReloadMode,
        val wasPutBack: Boolean,
        val putBackAvailable: Boolean,
    )

    private class FakeSongFixPort : SongFixPort {
        override val playing = MutableStateFlow<PlayingSong?>(PlayingSong("e1", null))
        var isOnline = true
        var loadOptions: suspend (String) -> SongFixOptions = { id ->
            SongFixOptions(
                id = id,
                origin = FixOrigin.Library,
                canReplace = true,
                canEditMetadata = true,
                canPickManually = true,
                metadataPaths = MetadataPaths(canLookupTags = true, canSwapCover = true, canChooseLyrics = true),
            )
        }
        var submitFix: suspend (FixCall) -> SongFixSnapshot = { call ->
            SongFixSnapshot(id = call.id, state = "done", reloadMode = ReloadMode.Restart, putBackAvailable = true)
        }
        var pollStatus: suspend (String?, String) -> SongFixSnapshot = { fixId, songId ->
            SongFixSnapshot(fixId = fixId, id = songId, state = "done", reloadMode = ReloadMode.Restart, putBackAvailable = true)
        }
        var listVersions: suspend (String) -> StreamVersions = { id ->
            StreamVersions(
                id = id,
                playsFrom = PLAYS_FROM_STREAM,
                playing = StreamVersionPlaying(videoId = "v1", title = "Song", picked = PICKED_OCTO),
                version = listOf(StreamVersion("v2", "Song (alt)", "Channel", 210, VERSION_KIND_VIDEO)),
                ids = listOf(id),
            )
        }
        var chooseVersion: suspend (String, String) -> StreamVersions = { id, video ->
            StreamVersions(
                id = id,
                playsFrom = PLAYS_FROM_STREAM,
                playing = StreamVersionPlaying(videoId = video, title = "Song ($video)", picked = PICKED_PERSON, mine = true),
                version = listOf(StreamVersion("v1", "Song", "Channel", 210, VERSION_KIND_VIDEO)),
                ids = listOf(id),
            )
        }
        var lookupTagsHandler: suspend (String, String) -> String? = { _, _ -> null }
        var fixCoverHandler: suspend (String, String) -> String? = { _, _ -> null }

        val fixCalls = mutableListOf<FixCall>()
        val pollCalls = mutableListOf<Pair<String?, String>>()
        val replacedCalls = mutableListOf<ReplacedCall>()
        val followedManual = mutableListOf<Triple<String, String, String>>()
        val drops = mutableListOf<List<String>>()
        val restarts = mutableListOf<String>()
        val tagLookups = mutableListOf<String>()
        val coverFixes = mutableListOf<String>()
        var feedReads = 0

        override fun online(): Boolean = isOnline

        override suspend fun options(songId: String): SongFixOptions = loadOptions(songId)

        override suspend fun fixSong(
            id: String,
            action: String,
            issue: FixIssue?,
            mismatch: WrongVersionKind?,
            manualPick: Boolean,
            note: String?,
        ): SongFixSnapshot {
            val call = FixCall(id, action, issue, mismatch, manualPick, note)
            fixCalls += call
            return submitFix(call)
        }

        override suspend fun status(fixId: String?, songId: String): SongFixSnapshot {
            pollCalls += fixId to songId
            return pollStatus(fixId, songId)
        }

        override suspend fun listStreamVersions(songId: String): StreamVersions = listVersions(songId)

        override suspend fun chooseStreamVersion(songId: String, video: String): StreamVersions = chooseVersion(songId, video)

        override suspend fun dropNow(ids: List<String>) {
            drops += ids
        }

        override fun restartStream(entryId: String) {
            restarts += entryId
        }

        override suspend fun readFeed() {
            feedReads++
        }

        override fun followManualPick(songId: String, title: String, searchId: String) {
            followedManual += Triple(songId, title, searchId)
        }

        override suspend fun onSongReplaced(
            songId: String,
            title: String,
            reloadMode: ReloadMode,
            wasPutBack: Boolean,
            putBackAvailable: Boolean,
        ) {
            replacedCalls += ReplacedCall(songId, title, reloadMode, wasPutBack, putBackAvailable)
        }

        override suspend fun lookUpTags(songId: String, title: String): String? {
            tagLookups += songId
            return lookupTagsHandler(songId, title)
        }

        override suspend fun fixCoverArt(songId: String, title: String): String? {
            coverFixes += songId
            return fixCoverHandler(songId, title)
        }
    }

    @Test
    fun fixSongUnifiesLibraryAndOutsideMenusWithoutDuplicateVersionRow() {
        val library = songActions(find = false, radio = true, place = MenuPlace(inPlayer = true), fixSong = true)
        assertTrue(SongAction.FixSong in library)
        val libraryInfoGroup = songMenuGroups(library).first { SongAction.Info in it }
        assertEquals(listOf(SongAction.Info, SongAction.FixSong), libraryInfoGroup)

        val outsideInPlayer = songActions(
            find = true,
            radio = true,
            place = MenuPlace(inPlayer = true),
            streamVersions = true,
            fixSong = true,
        )
        assertTrue(SongAction.FixSong in outsideInPlayer)
        assertFalse(SongAction.TryAnotherVersion in outsideInPlayer)

        val outsideInList = songActions(
            find = true,
            radio = false,
            place = MenuPlace(inPlayer = false),
            streamVersions = false,
            fixSong = true,
        )
        assertTrue(SongAction.FixSong in outsideInList)

        val hidden = songActions(find = false, radio = false, phone = true, fixSong = false)
        assertFalse(SongAction.FixSong in hidden)
    }

    @Test
    fun songInfoAndOffersSongFixHidePhoneRadioKidsAndSaveOnlyListeners() {
        val fullExt = setOf(SONG_FIX_EXTENSION_V1, STREAM_VERSIONS_EXTENSION_V1)
        val legacyExt = setOf(STREAM_VERSIONS_EXTENSION_V1)
        val kid = FamilyMe(roleName = FamilyRole.Kid.name, managed = true)
        val saveOnlyListener = FamilyMe(
            roleName = FamilyRole.Listener.name,
            managed = true,
            abilities = FamilyAbilities(addToLibrary = AddToLibrary.SaveOnly),
        )
        val requestListener = FamilyMe(
            roleName = FamilyRole.Listener.name,
            managed = true,
            abilities = FamilyAbilities(addToLibrary = AddToLibrary.Request),
        )

        assertTrue(songInfoOffersFix(SongSource.Server("Home", null), extensions = fullExt))
        assertTrue(songInfoOffersFix(SongSource.Found, extensions = fullExt))
        assertTrue(songInfoOffersFix(SongSource.Found, extensions = legacyExt))
        assertFalse(songInfoOffersFix(SongSource.Server("Home", null), extensions = legacyExt))
        assertFalse(songInfoOffersFix(SongSource.Phone("Music/track.flac"), extensions = fullExt))
        assertFalse(songInfoOffersFix(SongSource.Server("Home", null), isLiveRadio = true, extensions = fullExt))
        assertFalse(songInfoOffersFix(SongSource.Server("Home", null), familyMe = kid, extensions = fullExt))
        assertFalse(songInfoOffersFix(SongSource.Server("Home", null), familyMe = saveOnlyListener, extensions = fullExt))
        assertTrue(songInfoOffersFix(SongSource.Server("Home", null), familyMe = requestListener, extensions = fullExt))
        assertFalse(songInfoOffersFix(SongSource.Found, familyMe = requestListener, extensions = fullExt))

        assertFalse(offersSongFix(hasServerCopy = false, isFind = false, extensions = fullExt))
        assertFalse(offersSongFix(hasServerCopy = true, isFind = false, isLiveRadio = true, extensions = fullExt))
    }

    @Test
    fun lanOnlyIsOctoGuardIsRemovedFromFeedAndMenuGates() {
        assertTrue(supportsStreamVersionFeed(setOf("$STREAM_VERSION_CHANGES_EXTENSION:1")))
        assertFalse(supportsStreamVersionFeed(emptySet()))
        assertTrue(offersStreamVersions(isOcto = false, extensions = setOf(STREAM_VERSIONS_EXTENSION_V1)))
        assertTrue(offersStreamVersions(extensions = setOf(STREAM_VERSIONS_EXTENSION_V1)))
        assertFalse(offersStreamVersions(isOcto = true, extensions = emptySet()))

        val feedSource = File("src/main/java/app/winters/octo/playback/StreamVersionFeed.kt").readText()
        val menuSource = File("src/main/java/app/winters/octo/ui/menu/SongMenu.kt").readText()
        assertFalse("StreamVersionFeed.kt must gate on extensions, not isOcto", "isOcto &&" in feedSource)
        assertFalse("SongMenu.kt must gate on extensions, not isOcto", "isOcto &&" in menuSource)
    }

    @Test
    fun playerOverlayTopLineRemainsAlbumOnlyWithNoFixOrCloseControls() {
        val overlay = File("src/main/java/app/winters/octo/player/PlayerOverlay.kt").readText()
        val start = overlay.indexOf("private fun TopLine(")
        assertTrue("TopLine must exist in PlayerOverlay.kt", start >= 0)
        val end = overlay.indexOf("private fun AnimatedVisibilityScope.ArtStage(", startIndex = start)
        assertTrue("ArtStage must follow TopLine", end > start)
        val topLineBlock = overlay.substring(start, end)
        assertTrue("TopLine reads albumLabel", "albumLabel" in topLineBlock)
        assertFalse("TopLine must not add Fix controls", "FixSong" in topLineBlock || "SongFix" in topLineBlock)
        assertFalse("TopLine must not add a close button icon", "OctoIcons.Collapse" in topLineBlock || "OctoIcons.Close" in topLineBlock)
    }

    @Test
    fun songFixFilesAddZeroNewHttpClients() {
        val files = listOf(
            File("src/main/java/app/winters/octo/player/SongFixModel.kt"),
            File("src/main/java/app/winters/octo/player/SongFixSheet.kt"),
            File("src/main/java/app/winters/octo/playback/SongFixReload.kt"),
        )
        val forbidden = listOf(
            "OkHttpClient(",
            "OkHttpClient.Builder(",
            "HttpURLConnection",
            "HttpsURLConnection",
            "openConnection(",
            "clients.forServer(",
            "clients.forJoin(",
            "DefaultHttpDataSource",
        )
        for (file in files) {
            assertTrue("${file.path} must exist", file.isFile)
            val text = file.readText()
            for (token in forbidden) {
                assertFalse("${file.name} must not introduce $token", token in text)
            }
        }
    }

    @Test
    fun controllerPutBackPollingTransientErrorAndDetachedWorkingWatch() = runTest {
        val port = FakeSongFixPort()
        port.loadOptions = { id ->
            SongFixOptions(
                id = id,
                origin = FixOrigin.Library,
                canReplace = true,
                canEditMetadata = true,
                canPickManually = true,
                putBack = PutBackInfo(available = true, wasSummary = "FLAC", nowSummary = "MP3"),
                metadataPaths = MetadataPaths(canLookupTags = true, canSwapCover = true, canChooseLyrics = true),
            )
        }
        val watcher = SongFixWatcher(backgroundScope)
        val controller = SongFixController(backgroundScope, port, watcher = watcher)
        val req = SongFixRequest(
            trackId = "track:1",
            serverSongId = "song-1",
            title = "Wick Man",
            artist = "Artist",
            album = "Album",
            durationMs = 210_000L,
            entryId = "e1",
        )

        controller.open(req)
        runCurrent()
        val chooser = controller.state.value as SongFixSheetState.Chooser
        assertNotNull(chooser.putBack)

        controller.putBack()
        runCurrent()
        val putBackDone = controller.state.value as SongFixSheetState.Done
        assertTrue(putBackDone.wasPutBack)
        assertEquals(SONG_FIX_ACTION_PUT_BACK, port.fixCalls.last().action)
        assertEquals(1, port.replacedCalls.size)
        assertTrue(port.replacedCalls.last().wasPutBack)

        var polls = 0
        port.submitFix = { call ->
            SongFixSnapshot(fixId = "fix-42", id = call.id, issue = call.issue, mismatch = call.mismatch, state = "working")
        }
        port.pollStatus = { fixId, songId ->
            polls++
            if (polls == 1) {
                throw IOException("temporary drop")
            }
            SongFixSnapshot(
                fixId = fixId,
                id = songId,
                issue = FixIssue.WrongVersion,
                mismatch = WrongVersionKind.Clean,
                state = "done",
                reloadMode = ReloadMode.KeepPosition,
                putBackAvailable = true,
            )
        }

        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.WrongVersion)
        controller.selectMismatch(WrongVersionKind.Clean)
        controller.findAndReplace()
        runCurrent()
        assertTrue(controller.state.value is SongFixSheetState.Working)
        assertEquals(SONG_FIX_ACTION_REPLACE, port.fixCalls.last().action)
        assertEquals(FixIssue.WrongVersion, port.fixCalls.last().issue)
        assertEquals(WrongVersionKind.Clean, port.fixCalls.last().mismatch)

        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        val lost = controller.state.value as SongFixSheetState.Working
        assertTrue(lost.connectionLost)
        assertEquals("fix-42", lost.snapshot.fixId)

        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        val done = controller.state.value as SongFixSheetState.Done
        assertEquals(ReloadMode.KeepPosition, done.snapshot.reloadMode)
        assertEquals(2, port.replacedCalls.size)
        assertEquals(ReloadMode.KeepPosition, port.replacedCalls.last().reloadMode)

        val pollsAtDone = port.pollCalls.size
        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS * 3)
        runCurrent()
        assertEquals(pollsAtDone, port.pollCalls.size)

        var detachedPolls = 0
        port.submitFix = { call ->
            SongFixSnapshot(fixId = "fix-99", id = call.id, issue = call.issue, state = "working", stageText = "Searching")
        }
        port.pollStatus = { fixId, songId ->
            detachedPolls++
            if (detachedPolls < 3) {
                SongFixSnapshot(fixId = fixId, id = songId, state = "working", stageText = "Checking $detachedPolls")
            } else {
                SongFixSnapshot(
                    fixId = fixId,
                    id = songId,
                    state = "done",
                    reloadMode = ReloadMode.Restart,
                    putBackAvailable = true,
                )
            }
        }
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.Instrumental)
        controller.findAndReplace()
        runCurrent()
        assertTrue(controller.state.value is SongFixSheetState.Working)

        controller.close()
        runCurrent()
        assertEquals(SongFixSheetState.Closed, controller.state.value)

        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        assertEquals(1, detachedPolls)

        controller.open(req)
        runCurrent()
        val reattached = controller.state.value as SongFixSheetState.Working
        assertEquals("fix-99", reattached.snapshot.fixId)
        assertEquals(1, reattached.pollCount)
        assertEquals("Checking 1", reattached.snapshot.stageText)

        controller.close()
        runCurrent()
        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS * 2)
        runCurrent()
        assertEquals(3, detachedPolls)
        assertEquals(3, port.replacedCalls.size)
        assertEquals(
            ReplacedCall("song-1", "Wick Man", ReloadMode.Restart, wasPutBack = false, putBackAvailable = true),
            port.replacedCalls.last(),
        )
        assertNull(watcher.activeFix("song-1"))
    }

    @Test
    fun dismissingWhileSubmittingStillCompletesFixAndStreamVersionAndCancelsOnlyLoadJob() = runTest {
        val port = FakeSongFixPort()
        val watcher = SongFixWatcher(backgroundScope)
        val controller = SongFixController(backgroundScope, port, watcher = watcher)
        val req = SongFixRequest(
            trackId = "track:1",
            serverSongId = "song-1",
            title = "Track One",
            artist = "Artist",
            entryId = "e1",
        )

        var loadCancelled = false
        val loadGate = CompletableDeferred<SongFixOptions>()
        port.loadOptions = {
            try {
                loadGate.await()
            } catch (e: CancellationException) {
                loadCancelled = true
                throw e
            }
        }
        controller.open(req)
        runCurrent()
        controller.close()
        runCurrent()
        assertTrue("Dismissing during loadOptions must cancel loadJob", loadCancelled)

        port.loadOptions = { id ->
            SongFixOptions(
                id = id,
                origin = FixOrigin.Library,
                canReplace = true,
                canPickManually = true,
            )
        }
        val submitDoneGate = CompletableDeferred<SongFixSnapshot>()
        port.submitFix = { submitDoneGate.await() }
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.Instrumental)
        controller.findAndReplace()
        runCurrent()
        controller.close()
        runCurrent()
        assertEquals(SongFixSheetState.Closed, controller.state.value)

        submitDoneGate.complete(
            SongFixSnapshot(id = "song-1", state = "done", reloadMode = ReloadMode.KeepPosition, putBackAvailable = true),
        )
        runCurrent()
        assertEquals(1, port.replacedCalls.size)
        assertEquals(ReloadMode.KeepPosition, port.replacedCalls.single().reloadMode)

        val submitWorkingGate = CompletableDeferred<SongFixSnapshot>()
        port.submitFix = { submitWorkingGate.await() }
        port.pollStatus = { fixId, songId ->
            SongFixSnapshot(fixId = fixId, id = songId, state = "done", reloadMode = ReloadMode.Restart, putBackAvailable = true)
        }
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.QualityGlitch)
        controller.findAndReplace()
        runCurrent()
        controller.close()
        runCurrent()

        submitWorkingGate.complete(SongFixSnapshot(fixId = "fix-bg", id = "song-1", state = "working"))
        runCurrent()
        assertNotNull(watcher.activeFix("song-1"))
        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        assertEquals(2, port.replacedCalls.size)
        assertEquals(ReloadMode.Restart, port.replacedCalls.last().reloadMode)

        val manualGate = CompletableDeferred<SongFixSnapshot>()
        port.submitFix = { manualGate.await() }
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.WrongVersion)
        controller.pickManually()
        runCurrent()
        controller.close()
        runCurrent()
        manualGate.complete(SongFixSnapshot(id = "song-1", state = "searching", searchId = "search-detached"))
        runCurrent()
        assertEquals(listOf(Triple("song-1", "Track One", "search-detached")), port.followedManual)

        port.playing.value = PlayingSong("e-find", "ext-5")
        val chooseGate = CompletableDeferred<StreamVersions>()
        port.chooseVersion = { _, _ -> chooseGate.await() }
        val findReq = SongFixRequest(
            trackId = "find:ext-5",
            serverSongId = "ext-5",
            title = "Outside Song",
            artist = "Band",
            entryId = "e-find",
            isFind = true,
            useStreamFallback = true,
        )
        controller.open(findReq)
        runCurrent()
        controller.pickStreamVersion("v2")
        runCurrent()
        controller.close()
        runCurrent()
        assertEquals(SongFixSheetState.Closed, controller.state.value)

        chooseGate.complete(
            StreamVersions(
                id = "ext-5",
                playsFrom = PLAYS_FROM_STREAM,
                playing = StreamVersionPlaying(videoId = "v2", title = "Alt", picked = PICKED_PERSON, mine = true),
                version = emptyList(),
                ids = listOf("ext-5"),
            ),
        )
        runCurrent()
        assertEquals(listOf(listOf("ext-5")), port.drops)
        assertEquals(listOf("e-find"), port.restarts)
        assertEquals(1, port.feedReads)
    }

    @Test
    fun watcherCancelsOnSignOutAndServerSwitchAndRespectsMaxPollTicks() = runTest {
        val port = FakeSongFixPort()
        port.submitFix = { call -> SongFixSnapshot(fixId = "fix-1", id = call.id, state = "working") }
        port.pollStatus = { fixId, songId -> SongFixSnapshot(fixId = fixId, id = songId, state = "working") }

        val sessionKeys = MutableStateFlow<String?>("srv-1")
        val watcher = SongFixWatcher(backgroundScope, sessionKeys = sessionKeys)
        val controller = SongFixController(backgroundScope, port, watcher = watcher)
        val req = SongFixRequest(
            trackId = "track:1",
            serverSongId = "song-1",
            title = "Song One",
            artist = "Artist",
            entryId = "e1",
        )

        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.Instrumental)
        controller.findAndReplace()
        runCurrent()
        controller.close()
        runCurrent()

        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        assertEquals(1, port.pollCalls.size)

        sessionKeys.value = null
        runCurrent()
        assertNull(watcher.activeFix("song-1"))
        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS * 3)
        runCurrent()
        assertEquals(1, port.pollCalls.size)

        sessionKeys.value = "srv-1"
        runCurrent()
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.Instrumental)
        controller.findAndReplace()
        runCurrent()
        controller.close()
        runCurrent()
        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        assertEquals(2, port.pollCalls.size)

        sessionKeys.value = "srv-2"
        runCurrent()
        assertNull(watcher.activeFix("song-1"))
        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS * 3)
        runCurrent()
        assertEquals(2, port.pollCalls.size)

        port.pollCalls.clear()
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.Instrumental)
        controller.findAndReplace()
        runCurrent()
        controller.close()
        runCurrent()
        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS * (SONG_FIX_MAX_POLL_TICKS + 10))
        runCurrent()
        assertEquals(SONG_FIX_MAX_POLL_TICKS, port.pollCalls.size)
        assertNull(watcher.activeFix("song-1"))
    }

    @Test
    fun putBackUndoGuardsReloadBehindIsDoneAndDistinguishesSubsonicErrors() = runTest {
        val revertedCalls = mutableListOf<Triple<String, String, ReloadMode>>()
        val doneMessages = mutableListOf<String>()
        val errorMessages = mutableListOf<String>()

        runPutBackUndo(
            sourceId = "srv-1",
            songId = "s1",
            putBack = { SongFixSnapshot(id = "s1", state = "done", reloadMode = ReloadMode.KeepPosition) },
            onReverted = { src, id, mode -> revertedCalls += Triple(src, id, mode) },
            showDone = { doneMessages += it },
            showMessage = { errorMessages += it },
        )
        assertEquals(listOf(Triple("srv-1", "s1", ReloadMode.KeepPosition)), revertedCalls)
        assertEquals(listOf(SongFixWords.PUT_BACK_DONE), doneMessages)
        assertTrue(errorMessages.isEmpty())

        runPutBackUndo(
            sourceId = "srv-1",
            songId = "s1",
            putBack = { SongFixSnapshot(id = "s1", state = "failed", detail = "Backup expired") },
            onReverted = { src, id, mode -> revertedCalls += Triple(src, id, mode) },
            showDone = { doneMessages += it },
            showMessage = { errorMessages += it },
        )
        assertEquals(1, revertedCalls.size)
        assertEquals(1, doneMessages.size)
        assertEquals(listOf("Backup expired"), errorMessages)

        runPutBackUndo(
            sourceId = "srv-1",
            songId = "s1",
            putBack = { SongFixSnapshot(id = "s1", state = "failed", detail = "   ") },
            onReverted = { src, id, mode -> revertedCalls += Triple(src, id, mode) },
            showDone = { doneMessages += it },
            showMessage = { errorMessages += it },
        )
        assertEquals(1, revertedCalls.size)
        assertEquals(SongFixWords.FAILED_DETAIL, errorMessages.last())

        runPutBackUndo(
            sourceId = "srv-1",
            songId = "s1",
            putBack = { throw SubsonicException.Unreachable(IOException("offline")) },
            onReverted = { src, id, mode -> revertedCalls += Triple(src, id, mode) },
            showDone = { doneMessages += it },
            showMessage = { errorMessages += it },
        )
        assertEquals(SongFixWords.SUBMIT_UNREACHABLE, errorMessages.last())

        runPutBackUndo(
            sourceId = "srv-1",
            songId = "s1",
            putBack = { throw SubsonicException.NotSubsonic("gateway", status = 502) },
            onReverted = { src, id, mode -> revertedCalls += Triple(src, id, mode) },
            showDone = { doneMessages += it },
            showMessage = { errorMessages += it },
        )
        assertEquals(SongFixWords.SUBMIT_UNREACHABLE, errorMessages.last())

        runPutBackUndo(
            sourceId = "srv-1",
            songId = "s1",
            putBack = { throw SubsonicException.Server(50, "Permission denied") },
            onReverted = { src, id, mode -> revertedCalls += Triple(src, id, mode) },
            showDone = { doneMessages += it },
            showMessage = { errorMessages += it },
        )
        assertEquals("Permission denied", errorMessages.last())
    }

    @Test
    fun metadataActionsGuardStateAgainstSessionSwitch() = runTest {
        val port = FakeSongFixPort()
        val tagGate = CompletableDeferred<String?>()
        val coverGate = CompletableDeferred<String?>()
        port.lookupTagsHandler = { _, _ -> tagGate.await() }
        port.fixCoverHandler = { _, _ -> coverGate.await() }

        val controller = SongFixController(backgroundScope, port)
        val reqA = SongFixRequest(trackId = "track:a", serverSongId = "song-a", title = "Song A", artist = "Artist")
        val reqB = SongFixRequest(trackId = "track:b", serverSongId = "song-b", title = "Song B", artist = "Artist")

        controller.open(reqA)
        runCurrent()
        controller.lookUpTags()
        runCurrent()
        assertTrue(controller.metadataBusy.value)

        controller.open(reqB)
        runCurrent()
        assertFalse(controller.metadataBusy.value)
        assertEquals("song-b", controller.state.value.target?.songId)

        tagGate.complete(null)
        runCurrent()
        assertTrue("Late tag completion from Song A must not close Song B", controller.state.value is SongFixSheetState.Chooser)
        assertEquals("song-b", controller.state.value.target?.songId)
        assertNull(controller.metadataNotice.value)

        controller.fixCoverArt()
        runCurrent()
        assertTrue(controller.metadataBusy.value)

        controller.open(reqA)
        runCurrent()
        assertFalse(controller.metadataBusy.value)
        coverGate.complete("Stale cover error")
        runCurrent()
        assertEquals("song-a", controller.state.value.target?.songId)
        assertNull(controller.metadataNotice.value)
        assertFalse(controller.metadataBusy.value)
    }

    @Test
    fun ownedFindResolvesAdoptedServerSongIdAndLyricsStateMatchesPlayingTrack() = runTest {
        val lookedUp = mutableListOf<String>()
        val adoptedResolved = resolveFixServerSongId(
            trackId = "find:ext-1",
            isFindTrack = true,
            isOwnedFind = true,
            adoptions = mapOf("find:ext-1" to "track:lib-9"),
            lookupServerSongId = { id ->
                lookedUp += id
                if (id == "track:lib-9") "srv-99" else null
            },
        )
        assertEquals("srv-99", adoptedResolved)
        assertEquals(listOf("track:lib-9"), lookedUp)

        val adoptedFallback = resolveFixServerSongId(
            trackId = "find:ext-2",
            isFindTrack = true,
            isOwnedFind = true,
            adoptions = mapOf("find:ext-2" to "track:missing"),
            lookupServerSongId = { null },
        )
        assertEquals("ext-2", adoptedFallback)

        val unownedFind = resolveFixServerSongId(
            trackId = "find:ext-3",
            isFindTrack = true,
            isOwnedFind = false,
            adoptions = mapOf("find:ext-3" to "track:lib-3"),
            lookupServerSongId = { error("Unowned find must not look up library id") },
        )
        assertEquals("ext-3", unownedFind)

        val librarySong = resolveFixServerSongId(
            trackId = "track:lib-4",
            isFindTrack = false,
            isOwnedFind = false,
            adoptions = null,
            lookupServerSongId = { id -> if (id == "track:lib-4") "srv-4" else null },
        )
        assertEquals("srv-4", librarySong)

        val lyrics = Lyrics(synced = false, lines = emptyList(), source = LyricsSource.Server, instrumental = true)
        val liveTrack1 = LyricsState.Found("track:1", lyrics)
        val liveTrack2 = LyricsState.Found("track:2", lyrics)

        assertEquals(liveTrack1, lyricsStateForSong("track:1", "track:1", liveTrack1))
        assertEquals(LyricsState.None, lyricsStateForSong("track:2", "track:1", liveTrack1))
        assertEquals(LyricsState.None, lyricsStateForSong("track:1", null, liveTrack1))
        assertEquals(LyricsState.None, lyricsStateForSong("track:1", "track:1", liveTrack2))
        assertEquals(LyricsState.Loading, lyricsStateForSong("track:1", "track:1", LyricsState.Loading))
    }

    @Test
    fun controllerManualPickFamilyRequestMetadataAndNonPlayingStream() = runTest {
        val port = FakeSongFixPort()
        val controller = SongFixController(backgroundScope, port)
        val req = SongFixRequest(
            trackId = "track:9",
            serverSongId = "song-9",
            title = "Track Nine",
            artist = "Artist",
            album = "Record",
            durationMs = 195_000L,
            entryId = null,
        )

        port.submitFix = { call ->
            SongFixSnapshot(id = call.id, state = "searching", searchId = "search-77")
        }
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.QualityGlitch)
        controller.pickManually()
        runCurrent()
        assertEquals(listOf(Triple("song-9", "Track Nine", "search-77")), port.followedManual)
        assertEquals(SongFixSheetState.Closed, controller.state.value)

        port.loadOptions = { id ->
            SongFixOptions(
                id = id,
                origin = FixOrigin.Library,
                canReplace = false,
                canRequestFix = true,
                roleReason = "Ask the owner to replace shared songs.",
            )
        }
        port.submitFix = { call ->
            SongFixSnapshot(id = call.id, state = "requested")
        }
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.Instrumental)
        controller.updateRequestNote("No vocals after chorus")
        controller.requestFix()
        runCurrent()
        assertTrue(controller.state.value is SongFixSheetState.RequestSent)
        assertEquals(SONG_FIX_ACTION_REQUEST_FIX, port.fixCalls.last().action)
        assertEquals("No vocals after chorus", port.fixCalls.last().note)

        port.loadOptions = { id ->
            SongFixOptions(
                id = id,
                origin = FixOrigin.Library,
                canReplace = true,
                canEditMetadata = true,
                metadataPaths = MetadataPaths(canLookupTags = true, canSwapCover = true, canChooseLyrics = true),
            )
        }
        controller.open(req)
        runCurrent()
        controller.selectIssue(FixIssue.Metadata)
        controller.openLyricsChooser()
        assertEquals("track:9", controller.lyricsTarget.value?.id)
        assertEquals(195_000L, controller.lyricsTarget.value?.durationMs)
        controller.closeLyricsChooser()
        assertNull(controller.lyricsTarget.value)

        controller.lookUpTags()
        runCurrent()
        assertEquals(listOf("song-9"), port.tagLookups)

        controller.open(req)
        runCurrent()
        controller.fixCoverArt()
        runCurrent()
        assertEquals(listOf("song-9"), port.coverFixes)

        port.playing.value = PlayingSong("e-other", "ext-other")
        val nonPlayingFind = SongFixRequest(
            trackId = "find:ext-5",
            serverSongId = "ext-5",
            title = "Outside Track",
            artist = "Band",
            entryId = null,
            isFind = true,
            useStreamFallback = true,
        )
        controller.open(nonPlayingFind)
        runCurrent()
        port.playing.value = PlayingSong("e-third", "ext-third")
        runCurrent()
        val streamState = controller.state.value as SongFixSheetState.StreamVersions
        assertTrue(streamState.versions is StreamVersionsSheetState.Shown)
        controller.pickStreamVersion("v2")
        runCurrent()
        assertEquals(listOf(listOf("ext-5")), port.drops)
        assertTrue("Non-playing outside pick must not restart another track", port.restarts.isEmpty())
        assertEquals(1, port.feedReads)
    }

    @Test
    fun streamVersionPickIncludesSongIdWithAliasesAndWatcherNormalizesBlankFixId() = runTest {
        val port = FakeSongFixPort()
        port.chooseVersion = { _, video ->
            StreamVersions(
                id = "ext-5",
                playsFrom = PLAYS_FROM_STREAM,
                playing = StreamVersionPlaying(videoId = video, title = "Picked", picked = PICKED_PERSON, mine = true),
                version = emptyList(),
                ids = listOf("alias-1"),
            )
        }
        val watcher = SongFixWatcher(backgroundScope)
        val controller = SongFixController(backgroundScope, port, watcher = watcher)
        val findReq = SongFixRequest(
            trackId = "find:ext-5",
            serverSongId = "ext-5",
            title = "Outside Track",
            artist = "Band",
            entryId = "e-ext",
            isFind = true,
            useStreamFallback = true,
        )
        port.playing.value = PlayingSong("e-ext", "ext-5")
        controller.open(findReq)
        runCurrent()
        controller.pickStreamVersion("v2")
        runCurrent()
        assertEquals(listOf(listOf("alias-1", "ext-5")), port.drops)
        assertEquals(listOf("e-ext"), port.restarts)
        assertEquals(1, port.feedReads)

        val directDrops = mutableListOf<List<String>>()
        val directSheet = StreamVersionsSheet(
            scope = backgroundScope,
            port = object : VersionsPort {
                override val playing = MutableStateFlow<PlayingSong?>(PlayingSong("e-ext", "ext-5"))
                override suspend fun list(songId: String) = port.listVersions(songId)
                override suspend fun choose(songId: String, video: String) = port.chooseVersion(songId, video)
                override suspend fun dropNow(ids: List<String>) {
                    directDrops += ids
                }
                override fun restart(entryId: String) {}
                override suspend fun readFeed() {}
            },
        )
        directSheet.open(app.winters.octo.versions.VersionsSong(entryId = "e-ext", songId = "ext-5", title = "Outside Track", artist = "Band"))
        runCurrent()
        directSheet.pick("v2")
        runCurrent()
        assertEquals(listOf(listOf("alias-1", "ext-5")), directDrops)

        var pollStep = 0
        port.submitFix = { call ->
            SongFixSnapshot(fixId = "   ", id = call.id, issue = call.issue, state = "working", stageText = "Starting")
        }
        port.pollStatus = { _, songId ->
            pollStep++
            if (pollStep == 1) {
                SongFixSnapshot(fixId = "fx-real", id = songId, state = "working", stageText = "Checking")
            } else {
                SongFixSnapshot(fixId = "fx-real", id = songId, state = "done", reloadMode = ReloadMode.Restart)
            }
        }
        val libReq = SongFixRequest(
            trackId = "track:9",
            serverSongId = "song-9",
            title = "Track Nine",
            artist = "Artist",
            entryId = "e-lib",
        )
        controller.open(libReq)
        runCurrent()
        controller.selectIssue(FixIssue.Instrumental)
        controller.findAndReplace()
        runCurrent()
        assertTrue(controller.state.value is SongFixSheetState.Working)

        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        val working = controller.state.value as SongFixSheetState.Working
        assertEquals("fx-real", working.snapshot.fixId)

        advanceTimeBy(SONG_FIX_POLL_INTERVAL_MS)
        runCurrent()
        assertTrue(controller.state.value is SongFixSheetState.Done)
    }
}
