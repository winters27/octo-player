package app.winters.octo.songfix

import app.winters.octo.server.OCTO_OUTSIDE_MUSIC
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyAbilities
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyRequest
import app.winters.octo.subsonic.FamilyRequestKind
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.FixIssue
import app.winters.octo.subsonic.FixOrigin
import app.winters.octo.subsonic.FixRequestSpec
import app.winters.octo.subsonic.MetadataPaths
import app.winters.octo.subsonic.PICKED_OCTO
import app.winters.octo.subsonic.PICKED_PERSON
import app.winters.octo.subsonic.PLAYS_FROM_STREAM
import app.winters.octo.subsonic.PutBackInfo
import app.winters.octo.subsonic.ReloadMode
import app.winters.octo.subsonic.RequestQuality
import app.winters.octo.subsonic.SONG_FIX_EXTENSION
import app.winters.octo.subsonic.STREAM_VERSIONS_EXTENSION
import app.winters.octo.subsonic.STREAM_VERSION_AUTO
import app.winters.octo.subsonic.SongFixOptions
import app.winters.octo.subsonic.SongFixSnapshot
import app.winters.octo.subsonic.StreamVersion
import app.winters.octo.subsonic.StreamVersionPlaying
import app.winters.octo.subsonic.StreamVersions
import app.winters.octo.subsonic.VERSION_KIND_RELEASE
import app.winters.octo.subsonic.WrongVersionKind
import app.winters.octo.ui.family.requestKindLine
import app.winters.octo.versions.StreamVersionsEvent
import app.winters.octo.versions.StreamVersionsSheetState
import app.winters.octo.versions.VersionsSong
import app.winters.octo.versions.on
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class SongFixSheetStateTest {
    private val libraryTarget = SongFixTarget(
        songId = "tr-1",
        title = "Wick Man",
        artist = "Drake",
        entryId = "e-1",
        isFind = false,
    )

    private val outsideNonPlayingTarget = SongFixTarget(
        songId = "ext-1",
        title = "Glory Box",
        artist = "Portishead",
        entryId = null,
        isFind = true,
    )

    private val ownerOptions = SongFixOptions(
        id = "tr-1",
        origin = FixOrigin.Library,
        canReplace = true,
        canRequestFix = false,
        canEditMetadata = true,
        canPickManually = true,
        canPickStreamVersion = false,
        canOpenManage = true,
        putBack = PutBackInfo(
            available = true,
            action = "upgrade",
            swappedAt = "2026-12-10T10:00:00Z",
            wasSummary = "MP3 320 kbps",
            nowSummary = "FLAC 16-bit 44.1 kHz",
            summary = "Replaced by Better quality upgrade",
        ),
        metadataPaths = MetadataPaths(
            canLookupTags = true,
            canSwapCover = true,
            canChooseLyrics = true,
            canOpenManage = true,
        ),
    )

    private fun familyMe(
        role: FamilyRole,
        addToLibrary: AddToLibrary = AddToLibrary.Direct,
        managed: Boolean = role != FamilyRole.Owner && role != FamilyRole.Unmanaged,
    ) = FamilyMe(
        username = role.name.lowercase(),
        displayName = role.name,
        roleName = role.name,
        managed = managed,
        abilities = FamilyAbilities(addToLibrary = addToLibrary),
    )

    private fun streamAnswer(id: String = "ext-1", picked: String = PICKED_PERSON) = StreamVersions(
        id = id,
        playsFrom = PLAYS_FROM_STREAM,
        playing = StreamVersionPlaying(
            videoId = "v1",
            title = "Glory Box",
            channel = "Portishead",
            duration = 306,
            kind = VERSION_KIND_RELEASE,
            picked = picked,
            mine = picked == PICKED_PERSON,
        ),
        version = listOf(
            StreamVersion("v2", "Glory Box (Official Audio)", "Portishead", 306, VERSION_KIND_RELEASE),
        ),
        ids = listOf(id),
    )

    @Test
    fun putBackFlowCompletesAndComputesReloadDecision() {
        val loaded = SongFixSheetState.Closed
            .on(SongFixEvent.Open(libraryTarget))
            .on(SongFixEvent.OptionsLoaded(ownerOptions)) as SongFixSheetState.Chooser

        assertTrue(loaded.canPutBack)
        assertFalse(loaded.shouldPoll)

        val submitting = loaded.on(SongFixEvent.StartPutBack) as SongFixSheetState.Chooser
        assertTrue(submitting.submitting)
        assertEquals(SongFixSubmitKind.PutBack, submitting.submittingKind)

        val doneRestart = submitting.on(
            SongFixEvent.SnapshotReceived(
                SongFixSnapshot(
                    fixId = "fx-pb-1",
                    id = "tr-1",
                    state = "done",
                    reloadMode = ReloadMode.Restart,
                    revision = "21",
                    putBackAvailable = false,
                ),
            ),
        ) as SongFixSheetState.Done

        assertTrue(doneRestart.wasPutBack)
        assertFalse(doneRestart.shouldPoll)

        val samePlaying = doneRestart.reloadDecision(currentlyPlayingSongId = "tr-1")
        assertTrue(samePlaying.shouldReload)
        assertFalse(samePlaying.preservePosition)
        assertEquals(ReloadMode.Restart, samePlaying.reloadMode)
        assertEquals("21", samePlaying.revision)

        val differentPlaying = doneRestart.reloadDecision(currentlyPlayingSongId = "tr-2")
        assertFalse(differentPlaying.shouldReload)

        val nothingPlaying = doneRestart.reloadDecision(currentlyPlayingSongId = null)
        assertFalse(nothingPlaying.shouldReload)

        val keepPosition = songFixReloadDecision("tr-1", "tr-1", ReloadMode.KeepPosition, "22")
        assertTrue(keepPosition.shouldReload)
        assertTrue(keepPosition.preservePosition)

        val noReload = songFixReloadDecision("tr-1", "tr-1", ReloadMode.None, "23")
        assertFalse(noReload.shouldReload)
        assertFalse(noReload.preservePosition)

        val noPutBackChooser = loaded.copy(options = ownerOptions.copy(putBack = null))
        assertFalse(noPutBackChooser.canPutBack)
        assertSame(noPutBackChooser, noPutBackChooser.on(SongFixEvent.StartPutBack))
    }

    @Test
    fun allFourIssuePathsAndWrongVersionMismatchChipsBehaveCleanly() {
        val chooser = SongFixSheetState.Closed
            .on(SongFixEvent.Open(libraryTarget))
            .on(SongFixEvent.OptionsLoaded(ownerOptions)) as SongFixSheetState.Chooser

        assertFalse(chooser.canSubmitReplace)
        assertSame(chooser, chooser.on(SongFixEvent.StartReplace))

        val instrumental = chooser.on(SongFixEvent.SelectIssue(FixIssue.Instrumental)) as SongFixSheetState.Chooser
        assertTrue(instrumental.canSubmitReplace)
        assertTrue(instrumental.canSubmitManualPick)
        assertFalse(instrumental.showsMismatchChips)
        assertFalse(instrumental.showsMetadataPaths)
        val instrumentalWorking = instrumental
            .on(SongFixEvent.StartReplace)
            .on(
                SongFixEvent.SnapshotReceived(
                    SongFixSnapshot(
                        fixId = "fx-1",
                        id = "tr-1",
                        issue = FixIssue.Instrumental,
                        state = "searching",
                        stageText = "Searching sources",
                        candidateIndex = 1,
                        candidateTotal = 3,
                    ),
                ),
            ) as SongFixSheetState.Working
        assertTrue(instrumentalWorking.shouldPoll)

        val wrongVersion = chooser.on(SongFixEvent.SelectIssue(FixIssue.WrongVersion)) as SongFixSheetState.Chooser
        assertTrue(wrongVersion.showsMismatchChips)
        assertNull(wrongVersion.selectedMismatch)
        WrongVersionKind.entries.forEach { kind ->
            val picked = wrongVersion.on(SongFixEvent.SelectMismatch(kind)) as SongFixSheetState.Chooser
            assertEquals(kind, picked.selectedMismatch)
        }

        val withClean = wrongVersion.on(SongFixEvent.SelectMismatch(WrongVersionKind.Clean)) as SongFixSheetState.Chooser
        val quality = withClean.on(SongFixEvent.SelectIssue(FixIssue.QualityGlitch)) as SongFixSheetState.Chooser
        assertFalse(quality.showsMismatchChips)
        assertNull(quality.selectedMismatch)
        assertTrue(quality.canSubmitReplace)
        val qualityDone = quality
            .on(SongFixEvent.StartReplace)
            .on(
                SongFixEvent.SnapshotReceived(
                    SongFixSnapshot(
                        fixId = "fx-2",
                        id = "tr-1",
                        issue = FixIssue.QualityGlitch,
                        state = "done",
                        reloadMode = ReloadMode.KeepPosition,
                        revision = "31",
                    ),
                ),
            ) as SongFixSheetState.Done
        assertTrue(qualityDone.reloadDecision("tr-1").preservePosition)
        assertFalse(qualityDone.wasPutBack)

        val metadata = chooser.on(SongFixEvent.SelectIssue(FixIssue.Metadata)) as SongFixSheetState.Chooser
        assertTrue(metadata.showsMetadataPaths)
        assertFalse(metadata.isAudioIssue)
        assertFalse(metadata.canSubmitReplace)
        assertFalse(metadata.canSubmitManualPick)
        assertFalse(metadata.canSubmitRequestFix)
        assertSame(metadata, metadata.on(SongFixEvent.StartReplace))
        assertSame(metadata, metadata.on(SongFixEvent.SelectMismatch(WrongVersionKind.Clean)))
    }

    @Test
    fun manualPickHandsOffSearchIdFromChooserAndFromNotFound() {
        val chooser = SongFixSheetState.Closed
            .on(SongFixEvent.Open(libraryTarget))
            .on(SongFixEvent.OptionsLoaded(ownerOptions))
            .on(SongFixEvent.SelectIssue(FixIssue.Instrumental)) as SongFixSheetState.Chooser

        val manual = chooser
            .on(SongFixEvent.StartManualPick)
            .on(
                SongFixEvent.SnapshotReceived(
                    SongFixSnapshot(
                        fixId = "fx-m1",
                        id = "tr-1",
                        issue = FixIssue.Instrumental,
                        state = "manualPick",
                        searchId = "srch-42",
                    ),
                ),
            ) as SongFixSheetState.ManualPick
        assertEquals("srch-42", manual.searchId)
        assertFalse(manual.shouldPoll)

        val notFound = chooser
            .on(SongFixEvent.StartReplace)
            .on(
                SongFixEvent.SnapshotReceived(
                    SongFixSnapshot(
                        fixId = "fx-nf",
                        id = "tr-1",
                        issue = FixIssue.Instrumental,
                        state = "notFound",
                        detail = "No vocal copy passed verification",
                    ),
                ),
            ) as SongFixSheetState.NotFound
        assertFalse(notFound.shouldPoll)

        val fallbackPick = notFound
            .on(SongFixEvent.StartManualPick)
            .on(
                SongFixEvent.SnapshotReceived(
                    SongFixSnapshot(
                        id = "tr-1",
                        issue = FixIssue.Instrumental,
                        state = "searching",
                        searchId = "srch-99",
                    ),
                ),
            ) as SongFixSheetState.ManualPick
        assertEquals("srch-99", fallbackPick.searchId)
        assertFalse(fallbackPick.shouldPoll)

        val back = notFound.on(SongFixEvent.BackToChooser) as SongFixSheetState.Chooser
        assertEquals(FixIssue.Instrumental, back.selectedIssue)
    }

    @Test
    fun familyFixRequestSubmitsWhenCanReplaceIsFalseAndCanRequestFixIsTrue() {
        val sharedOptions = SongFixOptions(
            id = "tr-1",
            origin = FixOrigin.Library,
            canReplace = false,
            canRequestFix = true,
            canEditMetadata = false,
            canPickManually = false,
            metadataPaths = MetadataPaths(canChooseLyrics = true),
        )
        val chooser = SongFixSheetState.Closed
            .on(SongFixEvent.Open(libraryTarget))
            .on(SongFixEvent.OptionsLoaded(sharedOptions))
            .on(SongFixEvent.SelectIssue(FixIssue.WrongVersion))
            .on(SongFixEvent.SelectMismatch(WrongVersionKind.Clean))
            .on(SongFixEvent.UpdateRequestNote("Clean radio edit")) as SongFixSheetState.Chooser

        assertFalse(chooser.canSubmitReplace)
        assertTrue(chooser.canSubmitRequestFix)
        assertSame(chooser, chooser.on(SongFixEvent.StartReplace))
        assertEquals("Clean radio edit", chooser.requestNote)

        val submitting = chooser.on(SongFixEvent.StartRequestFix) as SongFixSheetState.Chooser
        assertEquals(SongFixSubmitKind.RequestFix, submitting.submittingKind)

        val sent = submitting.on(
            SongFixEvent.SnapshotReceived(
                SongFixSnapshot(
                    fixId = "req-1",
                    id = "tr-1",
                    issue = FixIssue.WrongVersion,
                    mismatch = WrongVersionKind.Clean,
                    state = "requested",
                ),
            ),
        ) as SongFixSheetState.RequestSent
        assertFalse(sent.shouldPoll)
        assertEquals("req-1", sent.snapshot.fixId)
    }

    @Test
    fun pollingStopsOnTerminalCloseAndMaxBoundAndPreservesFixIdOnTransientError() {
        val activeSnapshot = SongFixSnapshot(
            fixId = "fx-poll",
            id = "tr-1",
            issue = FixIssue.Instrumental,
            state = "checking",
            candidateIndex = 1,
            candidateTotal = 4,
        )
        val working = SongFixSheetState.Closed
            .on(SongFixEvent.Open(libraryTarget))
            .on(SongFixEvent.OptionsLoaded(ownerOptions.copy(activeFix = activeSnapshot))) as SongFixSheetState.Working

        assertTrue(working.shouldPoll)
        assertEquals("fx-poll", working.snapshot.fixId)

        val lost = working.on(SongFixEvent.PollTransientError) as SongFixSheetState.Working
        assertTrue(lost.connectionLost)
        assertTrue(lost.shouldPoll)
        assertEquals("fx-poll", lost.snapshot.fixId)

        val staleFix = lost.on(
            SongFixEvent.SnapshotReceived(activeSnapshot.copy(fixId = "fx-other", state = "done")),
        )
        assertSame(lost, staleFix)

        val recovered = lost
            .on(SongFixEvent.PollTick)
            .on(
                SongFixEvent.SnapshotReceived(
                    activeSnapshot.copy(candidateIndex = 2, stageText = "Checking copy 2 of 4"),
                ),
            ) as SongFixSheetState.Working
        assertFalse(recovered.connectionLost)
        assertEquals(1, recovered.pollCount)
        assertEquals(2, recovered.snapshot.candidateIndex)

        val closed = recovered.on(SongFixEvent.Close)
        assertSame(SongFixSheetState.Closed, closed)
        assertFalse(closed.shouldPoll)

        val failed = recovered.on(
            SongFixEvent.SnapshotReceived(
                activeSnapshot.copy(state = "failed", detail = "Vocal check unavailable"),
            ),
        ) as SongFixSheetState.Failed
        assertFalse(failed.shouldPoll)
        assertEquals("Vocal check unavailable", failed.message)

        var bounded: SongFixSheetState = working
        repeat(SONG_FIX_MAX_POLL_TICKS) {
            bounded = bounded.on(SongFixEvent.PollTick)
        }
        assertFalse(bounded.shouldPoll)
        assertSame(bounded, bounded.on(SongFixEvent.PollTick))

        val offline = SongFixSheetState.Closed.on(SongFixEvent.Open(libraryTarget, online = false))
        assertTrue(offline is SongFixSheetState.Offline)
        assertFalse(offline.shouldPoll)
        assertTrue(offline.on(SongFixEvent.Retry) is SongFixSheetState.Loading)

        val loadFailed = SongFixSheetState.Closed
            .on(SongFixEvent.Open(libraryTarget))
            .on(SongFixEvent.OptionsFailed(SongFixWords.SERVER_UNREACHABLE)) as SongFixSheetState.LoadFailed
        assertFalse(loadFailed.shouldPoll)
        assertTrue(loadFailed.on(SongFixEvent.Retry) is SongFixSheetState.Loading)
    }

    @Test
    fun blankFixIdNormalizesInWorkingAndGuardsShouldPoll() {
        val blankFixActive = SongFixSnapshot(
            fixId = "",
            id = "tr-1",
            issue = FixIssue.Instrumental,
            state = "searching",
        )
        val workingBlank = SongFixSheetState.Closed
            .on(SongFixEvent.Open(libraryTarget))
            .on(SongFixEvent.OptionsLoaded(ownerOptions.copy(activeFix = blankFixActive))) as SongFixSheetState.Working
        assertTrue(workingBlank.shouldPoll)

        val adoptedFix = workingBlank.on(
            SongFixEvent.SnapshotReceived(
                blankFixActive.copy(fixId = "fx-12", state = "checking", candidateIndex = 1, candidateTotal = 2),
            ),
        ) as SongFixSheetState.Working
        assertEquals("fx-12", adoptedFix.snapshot.fixId)
        assertTrue(adoptedFix.shouldPoll)

        val mismatchedFix = adoptedFix.on(
            SongFixEvent.SnapshotReceived(
                blankFixActive.copy(fixId = "fx-99", state = "done"),
            ),
        )
        assertSame(adoptedFix, mismatchedFix)

        val finishedWithId = adoptedFix.on(
            SongFixEvent.SnapshotReceived(
                blankFixActive.copy(fixId = "fx-12", state = "done", reloadMode = ReloadMode.Restart),
            ),
        ) as SongFixSheetState.Done
        assertEquals("fx-12", finishedWithId.snapshot.fixId)
        assertFalse(finishedWithId.shouldPoll)

        val finishedWithBlankIncoming = adoptedFix.on(
            SongFixEvent.SnapshotReceived(
                blankFixActive.copy(fixId = "   ", state = "done", reloadMode = ReloadMode.KeepPosition),
            ),
        ) as SongFixSheetState.Done
        assertFalse(finishedWithBlankIncoming.shouldPoll)

        val finishedDirectlyFromBlank = workingBlank.on(
            SongFixEvent.SnapshotReceived(
                blankFixActive.copy(fixId = "fx-12", state = "done", reloadMode = ReloadMode.Restart),
            ),
        ) as SongFixSheetState.Done
        assertEquals("fx-12", finishedDirectlyFromBlank.snapshot.fixId)

        val blankTarget = libraryTarget.copy(songId = "  ")
        val unpollableWorking = SongFixSheetState.Working(
            target = blankTarget,
            options = ownerOptions,
            snapshot = blankFixActive.copy(fixId = "   "),
        )
        assertFalse(unpollableWorking.shouldPoll)

        val fixIdOnlyWorking = unpollableWorking.copy(
            snapshot = blankFixActive.copy(fixId = "fx-12"),
        )
        assertTrue(fixIdOnlyWorking.shouldPoll)
    }

    @Test
    fun nonPlayingOutsideStreamIgnoresEntryChangedAndAllowsPickingAndUndoing() {
        val nonPlayingSong = VersionsSong(songId = "ext-1", title = "Glory Box", artist = "Portishead")
        assertNull(nonPlayingSong.entryId)

        val directShown = StreamVersionsSheetState.Closed
            .on(StreamVersionsEvent.Open(nonPlayingSong))
            .on(StreamVersionsEvent.Listed(streamAnswer("ext-1", PICKED_PERSON))) as StreamVersionsSheetState.Shown

        assertSame(directShown, directShown.on(StreamVersionsEvent.EntryChanged("e-other")))
        assertSame(directShown, directShown.on(StreamVersionsEvent.EntryChanged(null)))

        val picking = directShown.on(StreamVersionsEvent.Pick("v2", "e-other", "other-song")) as StreamVersionsSheetState.Shown
        assertEquals("v2", picking.checking)
        val picked = picking.on(StreamVersionsEvent.Picked(streamAnswer("ext-1", PICKED_PERSON))) as StreamVersionsSheetState.Shown
        assertNull(picked.checking)
        val undoing = picked.on(StreamVersionsEvent.Undo("e-other", "other-song")) as StreamVersionsSheetState.Shown
        assertEquals(STREAM_VERSION_AUTO, undoing.checking)

        val playingSong = VersionsSong(entryId = "e-1", songId = "ext-1", title = "Glory Box", artist = "Portishead")
        val playingShown = StreamVersionsSheetState.Closed
            .on(StreamVersionsEvent.Open(playingSong))
            .on(StreamVersionsEvent.Listed(streamAnswer("ext-1", PICKED_OCTO)))
        assertEquals(StreamVersionsSheetState.Closed, playingShown.on(StreamVersionsEvent.EntryChanged("e-2")))

        val streamOptions = SongFixOptions(
            id = "ext-1",
            origin = FixOrigin.Stream,
            canPickStreamVersion = true,
            metadataPaths = MetadataPaths(canChooseLyrics = true),
        )
        val sheetStream = SongFixSheetState.Closed
            .on(SongFixEvent.Open(outsideNonPlayingTarget))
            .on(SongFixEvent.OptionsLoaded(streamOptions))
            .on(SongFixEvent.StreamVersions(StreamVersionsEvent.Listed(streamAnswer("ext-1", PICKED_PERSON)))) as SongFixSheetState.StreamVersions
        assertFalse(sheetStream.shouldPoll)
        assertSame(sheetStream, sheetStream.on(SongFixEvent.EntryChanged("e-99")))
        assertSame(sheetStream, sheetStream.on(SongFixEvent.EntryChanged(null)))
        val sheetPicking = sheetStream.on(
            SongFixEvent.StreamVersions(StreamVersionsEvent.Pick("v2", "e-99", "tr-99")),
        ) as SongFixSheetState.StreamVersions
        assertEquals("v2", (sheetPicking.versions as StreamVersionsSheetState.Shown).checking)

        val playingOutside = outsideNonPlayingTarget.copy(entryId = "e-play")
        val sheetPlaying = SongFixSheetState.Closed
            .on(SongFixEvent.OpenStreamFallback(playingOutside))
            .on(SongFixEvent.StreamVersions(StreamVersionsEvent.Listed(streamAnswer("ext-1", PICKED_OCTO))))
        assertEquals(SongFixSheetState.Closed, sheetPlaying.on(SongFixEvent.EntryChanged("e-next")))
    }

    @Test
    fun offersSongFixEnforcesSourceRoleAndExtensionGating() {
        val both = setOf("$SONG_FIX_EXTENSION:1", "$STREAM_VERSIONS_EXTENSION:1")
        val songFixOnly = setOf("$SONG_FIX_EXTENSION:1")
        val streamOnly = setOf("$STREAM_VERSIONS_EXTENSION:1")

        val owner = familyMe(FamilyRole.Owner, AddToLibrary.Direct, managed = false)
        val coAdmin = familyMe(FamilyRole.CoAdmin, AddToLibrary.Direct)
        val member = familyMe(FamilyRole.Member, AddToLibrary.Direct)
        val listenerRequest = familyMe(FamilyRole.Listener, AddToLibrary.Request)
        val listenerSaveOnly = familyMe(FamilyRole.Listener, AddToLibrary.SaveOnly)
        val kid = familyMe(FamilyRole.Kid, AddToLibrary.Request)

        assertFalse(offersSongFix(hasServerCopy = false, isFind = false, familyMe = owner, extensions = both))
        assertFalse(offersSongFix(hasServerCopy = true, isFind = false, isLiveRadio = true, familyMe = owner, extensions = both))
        assertFalse(offersSongFix(hasServerCopy = false, isFind = true, isLiveRadio = true, familyMe = owner, extensions = both))

        assertTrue(offersSongFix(hasServerCopy = true, isFind = false, familyMe = null, extensions = songFixOnly))
        assertTrue(offersSongFix(hasServerCopy = true, isFind = false, familyMe = owner, extensions = songFixOnly))
        assertTrue(offersSongFix(hasServerCopy = true, isFind = false, familyMe = coAdmin, extensions = songFixOnly))
        assertTrue(offersSongFix(hasServerCopy = true, isFind = false, familyMe = member, extensions = songFixOnly))
        assertFalse(offersSongFix(hasServerCopy = true, isFind = false, familyMe = owner, extensions = streamOnly))
        assertFalse(offersSongFix(hasServerCopy = true, isFind = false, familyMe = owner, extensions = emptySet()))

        assertTrue(offersSongFix(hasServerCopy = false, isFind = true, familyMe = owner, extensions = streamOnly))
        assertTrue(offersSongFix(hasServerCopy = false, isFind = true, familyMe = member, extensions = songFixOnly))
        assertFalse(offersSongFix(hasServerCopy = false, isFind = true, familyMe = owner, extensions = emptySet()))

        assertTrue(offersSongFix(hasServerCopy = true, isFind = false, familyMe = listenerRequest, extensions = both))
        assertFalse(offersSongFix(hasServerCopy = false, isFind = true, familyMe = listenerRequest, extensions = both))

        assertFalse(offersSongFix(hasServerCopy = true, isFind = false, familyMe = listenerSaveOnly, extensions = both))
        assertFalse(offersSongFix(hasServerCopy = false, isFind = true, familyMe = listenerSaveOnly, extensions = both))
        assertFalse(offersSongFix(hasServerCopy = true, isFind = false, familyMe = kid, extensions = both))
        assertFalse(offersSongFix(hasServerCopy = false, isFind = true, familyMe = kid, extensions = both))
    }

    @Test
    fun fixThisSongOnAServerThatSavesNothingKeepsOnlyWhatFetchesNothing() {
        val songFixOnly = setOf("$SONG_FIX_EXTENSION:1")
        val both = setOf("$SONG_FIX_EXTENSION:1", "$STREAM_VERSIONS_EXTENSION:1")
        for (mode in listOf("1", "2")) {
            val saves = setOf("$OCTO_OUTSIDE_MUSIC:$mode")
            assertTrue(offersSongFix(hasServerCopy = true, isFind = false, extensions = songFixOnly + saves))
            assertFalse(offersSongFix(hasServerCopy = false, isFind = true, extensions = songFixOnly + saves))
            assertTrue(offersSongFix(hasServerCopy = false, isFind = true, extensions = both + saves))
        }
        assertTrue(offersSongFix(hasServerCopy = false, isFind = true, extensions = songFixOnly + "$OCTO_OUTSIDE_MUSIC:3"))
        assertFalse(
            offersSongFix(hasServerCopy = false, isFind = true, hasSongFixExtension = true, hasStreamVersionsExtension = false, savesOutside = false),
        )
    }

    @Test
    fun familyWordsRequestKindLineRendersFixRequestsWithoutQualityLabel() {
        val instrumental = FamilyRequest(
            kind = FamilyRequestKind.Fix,
            quality = RequestQuality.Flac,
            fix = FixRequestSpec(issue = "instrumental"),
        )
        assertEquals("Song fix · Instrumental or no vocals", requestKindLine(instrumental))
        assertFalse(requestKindLine(instrumental).contains("FLAC"))

        val clean = FamilyRequest(
            kind = FamilyRequestKind.Fix,
            quality = RequestQuality.Mp3,
            fix = FixRequestSpec(issue = "wrongVersion", mismatch = "clean", songId = "tr-1"),
        )
        assertEquals("Song fix · Wrong version · Clean instead of explicit", requestKindLine(clean))
        assertFalse(requestKindLine(clean).contains("MP3"))

        val live = FamilyRequest(
            kind = FamilyRequestKind.Fix,
            fix = FixRequestSpec(issue = "wrongVersion", mismatch = "liveOrAcoustic"),
        )
        assertEquals("Song fix · Wrong version · Live or acoustic", requestKindLine(live))

        val remix = FamilyRequest(
            kind = FamilyRequestKind.Fix,
            fix = FixRequestSpec(issue = "wrongVersion", mismatch = "remixOrSpeed"),
        )
        assertEquals("Song fix · Wrong version · Remix or speed change", requestKindLine(remix))

        val different = FamilyRequest(
            kind = FamilyRequestKind.Fix,
            fix = FixRequestSpec(issue = "wrongVersion", mismatch = "differentSong"),
        )
        assertEquals("Song fix · Wrong version · Different song", requestKindLine(different))

        val genericWrongVersion = FamilyRequest(
            kind = FamilyRequestKind.Fix,
            fix = FixRequestSpec(issue = "wrongVersion"),
        )
        assertEquals("Song fix · Wrong version", requestKindLine(genericWrongVersion))

        val qualityGlitch = FamilyRequest(
            kind = FamilyRequestKind.Fix,
            quality = RequestQuality.Best,
            fix = FixRequestSpec(issue = "qualityGlitch"),
        )
        assertEquals("Song fix · Glitchy, cut off, or low quality", requestKindLine(qualityGlitch))
        assertFalse(requestKindLine(qualityGlitch).contains("Best"))

        val bareFix = FamilyRequest(kind = FamilyRequestKind.Fix, quality = RequestQuality.Flac, fix = null)
        assertEquals("Song fix", requestKindLine(bareFix))

        val normalSong = FamilyRequest(kind = FamilyRequestKind.Song, quality = RequestQuality.Flac)
        assertEquals("Song · FLAC", requestKindLine(normalSong))
    }

    @Test
    fun songFixWordsUsesUsSpellingAndZeroBannedWordsOrDashes() {
        val reflectedConstants = SongFixWords::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .mapNotNull { field ->
                field.isAccessible = true
                field.get(null) as? String
            }

        assertTrue(reflectedConstants.size >= 40)

        val formattedSamples = buildList {
            addAll(reflectedConstants)
            addAll(SongFixWords.allStaticWords())
            FixIssue.entries.forEach { issue ->
                add(SongFixWords.issueTitle(issue))
                add(SongFixWords.issueDetail(issue))
                add(SongFixWords.fixRequestIssueLabel(FixRequestSpec(issue = issue.wire)))
            }
            WrongVersionKind.entries.forEach { kind ->
                add(SongFixWords.mismatchLabel(kind))
                add(SongFixWords.fixRequestIssueLabel(FixRequestSpec(issue = FixIssue.WrongVersion.wire, mismatch = kind.wire)))
            }
            add(SongFixWords.songLine("Wick Man", "Drake"))
            add(SongFixWords.songLine("Wick Man", ""))
            addNotNull(SongFixWords.candidateProgress(2, 4))
            addNotNull(SongFixWords.candidateProgress(1, null))
            add(SongFixWords.replacedToast("Wick Man"))
            add(SongFixWords.replacedToast(""))
            add(SongFixWords.putBackSummary(PutBackInfo(available = true, wasSummary = "MP3 320 kbps", nowSummary = "FLAC")))
            add(SongFixWords.putBackSummary(PutBackInfo(available = true, wasSummary = "MP3 320 kbps")))
            add(SongFixWords.putBackSummary(PutBackInfo(available = true)))
        }

        val bannedWords = listOf(
            "preview",
            "dry run",
            "http {",
            "quarantine",
            "slskd",
            "lossless",
            "favourite",
            "colour",
            "catalogue",
        )
        val bannedChars = setOf('\u2014', '\u2013', '\u2018', '\u2019', '\u201C', '\u201D')

        formattedSamples.forEach { text ->
            bannedWords.forEach { word ->
                assertFalse("Banned word '$word' found in: $text", text.contains(word, ignoreCase = true))
            }
            assertFalse("Banned dash or curly quote found in: $text", text.any { it in bannedChars })
        }

        assertTrue(SongFixWords.DONE_DETAIL.contains("catalog"))
    }

    private fun MutableList<String>.addNotNull(value: String?) {
        if (value != null) add(value)
    }
}
