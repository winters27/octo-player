import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Testing
@testable import OctoKit

@Suite struct SongFixClientTests {
    @Test func extensionConstantMatchesContract() {
        #expect(songFixExtension == "octoSongFix")
    }

    @Test func optionsDecodesFullLibraryPayloadAndRoundTrips() async throws {
        let server = FakeServer()
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFixOptions":{"id":"tr-42","origin":"library","canReplace":true,"canRequestFix":false,"canEditMetadata":true,"canPickManually":true,"canPickStreamVersion":false,"canOpenManage":true,"roleReason":"Owner","serverMode":"octo","putBack":{"available":true,"action":"upgrade","swappedAt":"2026-12-08T10:00:00Z","wasSummary":"MP3 320 kbps","nowSummary":"FLAC 16-bit 44.1 kHz","summary":"Swapped 2 hours ago"},"activeFix":{"fixId":"fx-1","id":"tr-42","issue":"instrumental","mismatch":null,"state":"checking","stageText":"Checking candidate 2 of 5","candidateIndex":2,"candidateTotal":5,"reloadMode":"restart","revision":"12","detail":"Checking vocals","putBackAvailable":true,"searchId":null},"metadataPaths":{"canLookupTags":true,"canSwapCover":true,"canChooseLyrics":true,"canOpenManage":true}}}}"#)

        let options = try await server.client().songFixOptions(id: "tr-42")
        let asked = try #require(server.requests.last)
        #expect(asked.method == "GET")
        #expect(asked.endpoint == "getSongFixOptions")
        #expect(asked.query["id"] == "tr-42")

        #expect(options.id == "tr-42")
        #expect(options.origin == .library)
        #expect(options.canReplace)
        #expect(!options.canRequestFix)
        #expect(options.canEditMetadata)
        #expect(options.canPickManually)
        #expect(!options.canPickStreamVersion)
        #expect(options.canOpenManage)
        #expect(options.roleReason == "Owner")
        #expect(options.serverMode == "octo")
        #expect(options.putBack == PutBackInfo(
            available: true,
            action: "upgrade",
            swappedAt: "2026-12-08T10:00:00Z",
            wasSummary: "MP3 320 kbps",
            nowSummary: "FLAC 16-bit 44.1 kHz",
            summary: "Swapped 2 hours ago"
        ))
        #expect(options.activeFix == SongFixSnapshot(
            fixId: "fx-1",
            id: "tr-42",
            issue: .instrumental,
            mismatch: nil,
            state: "checking",
            stageText: "Checking candidate 2 of 5",
            candidateIndex: 2,
            candidateTotal: 5,
            reloadMode: .restart,
            revision: "12",
            detail: "Checking vocals",
            putBackAvailable: true,
            searchId: nil
        ))
        #expect(options.metadataPaths == MetadataPaths(
            canLookupTags: true,
            canSwapCover: true,
            canChooseLyrics: true,
            canOpenManage: true
        ))

        let encoded = try JSONEncoder().encode(options)
        let decoded = try JSONDecoder().decode(SongFixOptions.self, from: encoded)
        #expect(decoded == options)
    }

    @Test func optionsAndSnapshotHandleStreamOriginAndLenientDefaults() async throws {
        let server = FakeServer()
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","songFixOptions":{"id":"ext-9","origin":"stream","canPickStreamVersion":true,"activeFix":{"fixId":"fx-2","id":"ext-9","state":"done","reloadMode":"futureMode","revision":17}}}}"#)

        let options = try await server.client().songFixOptions(id: "ext-9")
        #expect(options.origin == .stream)
        #expect(options.canPickStreamVersion)
        #expect(!options.canReplace)
        #expect(options.putBack == nil)
        #expect(options.metadataPaths == MetadataPaths())
        #expect(options.activeFix?.reloadMode == FixReloadMode.none)
        #expect(options.activeFix?.revision == "17")
    }

    @Test func fixSongSendsPostFormBodyAndDecodesSnapshot() async throws {
        let server = FakeServer()
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","songFix":{"fixId":"fx-9","id":"tr-42","issue":"wrongVersion","mismatch":"clean","state":"manualPick","reloadMode":"none","putBackAvailable":false,"searchId":"srch-9"}}}"#)
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","songFix":{"fixId":"fx-10","id":"tr-42","issue":"instrumental","state":"requested","reloadMode":"none","detail":"Waiting for owner"}}}"#)
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","songFix":{"fixId":"fx-11","id":"tr-42","state":"done","reloadMode":"restart","revision":"22","putBackAvailable":false}}}"#)

        let client = server.client()
        let manual = try await client.fixSong(
            id: "tr-42",
            action: .replace,
            issue: .wrongVersion,
            mismatch: .clean,
            manualPick: true
        )
        #expect(manual.searchId == "srch-9")
        #expect(manual.hasManualPickSearch)
        #expect(manual.isTerminal)
        let req1 = server.requests[0]
        #expect(req1.method == "POST")
        #expect(req1.path == "/rest/fixSong")
        #expect(req1.headers["Content-Type"] == "application/x-www-form-urlencoded")
        #expect(req1.query["action"] == nil)
        #expect(req1.query["issue"] == nil)
        #expect(req1.text.contains("id=tr-42"))
        #expect(req1.text.contains("action=replace"))
        #expect(req1.text.contains("issue=wrongVersion"))
        #expect(req1.text.contains("mismatch=clean"))
        #expect(req1.text.contains("manualPick=true"))

        let requested = try await client.fixSong(
            id: "tr-42",
            action: .requestFix,
            issue: .instrumental,
            note: "  Plays beat only  "
        )
        #expect(requested.isRequested)
        #expect(requested.isTerminal)
        let req2 = server.requests[1]
        #expect(req2.method == "POST")
        #expect(req2.text.contains("action=requestFix"))
        #expect(req2.text.contains("issue=instrumental"))
        #expect(req2.text.contains("note=Plays%20beat%20only"))
        #expect(!req2.text.contains("manualPick="))

        let restored = try await client.fixSong(
            id: "tr-42",
            action: .putBack,
            issue: .metadata,
            note: "   "
        )
        #expect(restored.isDone)
        #expect(restored.reloadMode == .restart)
        #expect(restored.revision == "22")
        let req3 = server.requests[2]
        #expect(req3.method == "POST")
        #expect(req3.text.contains("action=putBack"))
        #expect(!req3.text.contains("issue="))
        #expect(!req3.text.contains("note="))
    }

    @Test func songFixStatusQueriesByFixIdOrSongIdAndThrowsOnServerError() async throws {
        let server = FakeServer()
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","songFix":{"fixId":"fx-7","id":"tr-42","state":"done","reloadMode":"keepPosition","revision":"rev-9","putBackAvailable":true}}}"#)
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","songFix":{"fixId":"fx-7","id":"tr-42","state":"searching","candidateIndex":1,"candidateTotal":4}}}"#)
        server.error(70, "Song not found")

        let client = server.client()
        let byFix = try await client.songFixStatus(fixId: "fx-7")
        #expect(byFix.isDone)
        #expect(byFix.reloadMode == .keepPosition)
        #expect(byFix.revision == "rev-9")
        #expect(server.requests[0].endpoint == "getSongFixStatus")
        #expect(server.requests[0].query["fixId"] == "fx-7")
        #expect(server.requests[0].query["id"] == nil)

        let bySong = try await client.songFixStatus(songId: "tr-42")
        #expect(bySong.isActive)
        #expect(server.requests[1].query["id"] == "tr-42")
        #expect(server.requests[1].query["fixId"] == nil)

        await #expect(throws: SubsonicError.notFound("Song not found")) {
            _ = try await client.songFixStatus(fixId: "fx-missing")
        }
    }
}

@Suite struct FamilyFixRequestTests {
    @Test func decodesFamilyFixRequestAndLegacyRequestsBackwardCompatibly() async throws {
        let server = FakeServer()
        server.enqueue(#"{"subsonic-response":{"status":"ok","version":"1.16.1","familyRequests":{"request":[{"id":"r-fix","username":"alex","displayName":"Alex","kind":"Fix","target":"tr-1","title":"Wick Man","artist":"Drake","quality":"Best","state":"Pending","note":"Beat only","fix":{"issue":"wrongVersion","mismatch":"clean","songId":"tr-1"}},{"id":"r-old","username":"alex","displayName":"Alex","kind":"Song","target":"ext-1","title":"Legacy","artist":"Artist","quality":"Flac","state":"Pending"}]}}}"#)

        let requests = try await server.client().familyRequests()
        #expect(requests.count == 2)

        let fixRequest = requests[0]
        #expect(fixRequest.kind == .fix)
        #expect(FamilyRequestKind.fix.rawValue == "Fix")
        #expect(fixRequest.fix == FixRequestSpec(issue: "wrongVersion", mismatch: "clean", songId: "tr-1"))

        let legacyRequest = requests[1]
        #expect(legacyRequest.kind == .song)
        #expect(legacyRequest.fix == nil)

        let spec = try #require(fixRequest.fix)
        let encoded = try JSONEncoder().encode(spec)
        let decoded = try JSONDecoder().decode(FixRequestSpec.self, from: encoded)
        #expect(decoded == spec)
    }

    @Test func requestKindLineRendersSongFixIssueWithoutQualityLabel() {
        let cases: [(FixRequestSpec?, String)] = [
            (FixRequestSpec(issue: "instrumental", songId: "tr-1"), "Song fix · Instrumental or no vocals"),
            (FixRequestSpec(issue: "qualityGlitch", songId: "tr-1"), "Song fix · Glitchy, cut off, or low quality"),
            (FixRequestSpec(issue: "wrongVersion", mismatch: "clean", songId: "tr-1"), "Song fix · Wrong version · Clean instead of explicit"),
            (FixRequestSpec(issue: "wrongVersion", mismatch: "liveOrAcoustic", songId: "tr-1"), "Song fix · Wrong version · Live or acoustic"),
            (FixRequestSpec(issue: "wrongVersion", mismatch: "remixOrSpeed", songId: "tr-1"), "Song fix · Wrong version · Remix or speed change"),
            (FixRequestSpec(issue: "wrongVersion", mismatch: "differentSong", songId: "tr-1"), "Song fix · Wrong version · Different song"),
            (FixRequestSpec(issue: "wrongVersion", mismatch: nil, songId: "tr-1"), "Song fix · Wrong version"),
            (nil, "Song fix"),
        ]
        for (spec, expected) in cases {
            let req = FamilyRequest(title: "Wick Man", artist: "Drake", kind: .fix, quality: .flac, fix: spec)
            let line = requestKindLine(req)
            #expect(line == expected)
            #expect(!line.contains("FLAC"))
            #expect(!line.contains("MP3"))
            #expect(!line.contains("Best"))
        }

        let normalSong = FamilyRequest(title: "Song", kind: .song, quality: .flac)
        #expect(requestKindLine(normalSong) == "Song · FLAC")
    }
}

@Suite struct VersionsSongOptionalEntryTests {
    private let sampleAnswer = StreamVersions(
        id: "ext-9",
        playsFrom: PLAYS_FROM_STREAM,
        playing: StreamVersionPlaying(videoId: "v1", title: "Original", picked: PICKED_PERSON, mine: true),
        version: [StreamVersion(videoId: "v2", title: "Official Audio", kind: VERSION_KIND_RELEASE)],
        ids: ["ext-9"]
    )

    @Test func nonPlayingVersionsSongDefaultsEntryIdToNilAndIgnoresEntryChanged() {
        let song = VersionsSong(songId: "ext-9", title: "Track", artist: "Artist")
        #expect(song.entryId == nil)

        let listed = StreamVersionsSheetState.closed
            .on(.open(song))
            .on(.listed(sampleAnswer))

        #expect(listed.on(.entryChanged("q:99")) == listed)
        #expect(listed.on(.entryChanged(nil)) == listed)

        let picked = listed.on(.pick(videoId: "v2", playingEntryId: "q:99", playingSongId: "other-song"))
        guard case .shown(let shownPick) = picked else {
            Issue.record("expected shown state after non-playing pick")
            return
        }
        #expect(shownPick.checking == "v2")

        let undone = listed.on(.undo(playingEntryId: nil, playingSongId: nil))
        guard case .shown(let shownUndo) = undone else {
            Issue.record("expected shown state after non-playing undo")
            return
        }
        #expect(shownUndo.checking == STREAM_VERSION_AUTO)
    }

    @Test func playingVersionsSongStillAutoClosesAndChecksPlayingEntry() {
        let song = VersionsSong(entryId: "q:3", songId: "ext-9", title: "Track", artist: "Artist")
        let listed = StreamVersionsSheetState.closed
            .on(.open(song))
            .on(.listed(sampleAnswer))

        #expect(listed.on(.pick(videoId: "v2", playingEntryId: "q:4", playingSongId: "ext-9")) == listed)
        #expect(listed.on(.entryChanged("q:4")) == .closed)
    }
}

@Suite struct SongFixMenuRulesTests {
    private func familyMember(role: FamilyRole, add: AddToLibrary) -> FamilyMe {
        var me = FamilyMe()
        me.roleName = role.rawValue
        me.managed = role != .owner && role != .unmanaged
        me.abilities.addToLibrary = add
        return me
    }

    @Test func offersSongFixEnforcesRolesExtensionsAndTrackKinds() {
        let both = ["octoSongFix:1", "octoStreamVersions:1"]
        let fixOnly = ["octoSongFix:1"]
        let versionsOnly = ["octoStreamVersions:1"]

        #expect(!offersSongFix(extensions: both, signedIn: false, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true))
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: false, isFind: false, isStation: false, savesOutside: true))
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: true, isFind: false, isStation: true, savesOutside: true))
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, isOpenedFile: true))

        let kid = familyMember(role: .kid, add: .request)
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: kid))
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: kid))

        let saveOnlyListener = familyMember(role: .listener, add: .saveOnly)
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: saveOnlyListener))
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: saveOnlyListener))

        let requestListener = familyMember(role: .listener, add: .request)
        #expect(offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: requestListener))
        #expect(!offersSongFix(extensions: versionsOnly, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: requestListener))
        #expect(!offersSongFix(extensions: both, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: requestListener))

        let saveOnlyMember = familyMember(role: .member, add: .saveOnly)
        #expect(offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: saveOnlyMember))
        #expect(offersSongFix(extensions: versionsOnly, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: saveOnlyMember))

        let member = familyMember(role: .member, add: .direct)
        #expect(offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: member))
        #expect(offersSongFix(extensions: versionsOnly, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: member))

        let owner = familyMember(role: .owner, add: .direct)
        #expect(offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: owner))
        #expect(!offersSongFix(extensions: versionsOnly, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: true, familyMe: owner))
        #expect(offersSongFix(extensions: versionsOnly, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: owner))
        #expect(offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: owner))
        #expect(!offersSongFix(extensions: [], signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true, familyMe: owner))
    }

    @Test func songActionsIncludesFixSongInInfoGroupWhenEnabled() {
        let libraryActions = songActions(find: false, radio: false, findSongs: false, fixSong: true)
        #expect(libraryActions.contains(.fixSong))
        #expect(songMenuGroups(libraryActions)[3] == [.info, .fixSong])

        let findActions = songActions(find: true, radio: false, fixSong: true)
        #expect(findActions == [.playNext, .addToQueue, .download, .info, .fixSong])

        #expect(!songActions(find: false, radio: false).contains(.fixSong))

        let allGrouped = songMenuGroups(SongAction.allCases).flatMap { $0 }
        #expect(allGrouped.count == SongAction.allCases.count)
    }
}

@Suite struct SongFixSheetStateTests {
    private let target = SongFixTarget(songId: "tr-42", title: "Wick Man", artist: "Drake", entryId: "q:1")

    private func ownerOptions(putBackAvailable: Bool = true, activeFix: SongFixSnapshot? = nil) -> SongFixOptions {
        SongFixOptions(
            id: "tr-42",
            origin: .library,
            canReplace: true,
            canRequestFix: false,
            canEditMetadata: true,
            canPickManually: true,
            canPickStreamVersion: false,
            canOpenManage: false,
            serverMode: "octo",
            putBack: PutBackInfo(available: putBackAvailable, summary: "Swapped yesterday"),
            activeFix: activeFix,
            metadataPaths: MetadataPaths(canLookupTags: true, canSwapCover: true, canChooseLyrics: true, canOpenManage: false)
        )
    }

    @Test func offlineOpenAndRetryFlow() {
        let offline = SongFixSheetState.closed.on(.open(target, online: false))
        #expect(offline.phase == .offline)
        #expect(offline.progressLine == SongFixWords.offlineMessage)
        #expect(!offline.isPolling)

        let retried = offline.on(.retryOptions(online: true))
        #expect(retried.phase == .loadingOptions)
    }

    @Test func staleOptionsIgnoredAndActiveFixAutoResumesPolling() {
        let loading = SongFixSheetState.closed.on(.open(target, online: true))
        let stale = SongFixOptions(id: "other-song", origin: .library, canReplace: true)
        #expect(loading.on(.optionsLoaded(stale)) == loading)

        let active = SongFixSnapshot(
            fixId: "fx-5",
            id: "tr-42",
            issue: .instrumental,
            state: "checking",
            candidateIndex: 2,
            candidateTotal: 4
        )
        let resumed = loading.on(.optionsLoaded(ownerOptions(activeFix: active)))
        #expect(resumed.phase == .running)
        #expect(resumed.selectedIssue == .instrumental)
        #expect(resumed.isPolling)
        #expect(resumed.progressLine == "Checking candidate 2 of 4...")
    }

    @Test func putBackFlowTriggersReloadExactlyOnce() {
        let chooser = SongFixSheetState.closed
            .on(.open(target, online: true))
            .on(.optionsLoaded(ownerOptions(putBackAvailable: true)))
        #expect(chooser.canPutBack)

        let submitting = chooser.on(.submitPutBack)
        #expect(submitting.phase == .submitting(action: .putBack))

        let done = submitting.on(.fixAccepted(SongFixSnapshot(
            fixId: "fx-pb",
            id: "tr-42",
            state: "done",
            reloadMode: .restart,
            revision: "10"
        )))
        #expect(done.phase == .done)
        #expect(!done.isPolling)
        #expect(done.shouldReloadPlayback)
        #expect(done.pendingReloadMode == .restart)
        #expect(done.shouldEvictCaches)

        let consumed = done.on(.consumeReload)
        #expect(!consumed.shouldReloadPlayback)
        #expect(consumed.pendingReloadMode == nil)
        #expect(!consumed.shouldEvictCaches)
    }

    @Test func fourIssuePathsAndWrongVersionChips() {
        let chooser = SongFixSheetState.closed
            .on(.open(target, online: true))
            .on(.optionsLoaded(ownerOptions(putBackAvailable: false)))

        let wrongVersion = chooser.on(.selectIssue(.wrongVersion))
        #expect(wrongVersion.needsMismatchChoice)
        #expect(!wrongVersion.canSubmitPrimary)
        #expect(!wrongVersion.canPickManually)

        let withChip = wrongVersion.on(.selectMismatch(.clean))
        #expect(!withChip.needsMismatchChoice)
        #expect(withChip.primaryAction == .replace)
        #expect(withChip.canSubmitPrimary)
        #expect(withChip.canPickManually)

        let instrumental = withChip.on(.selectIssue(.instrumental))
        #expect(instrumental.selectedMismatch == nil)
        #expect(instrumental.canSubmitPrimary)

        let quality = instrumental.on(.selectIssue(.qualityGlitch))
        #expect(quality.canSubmitPrimary)

        let metadata = quality.on(.selectIssue(.metadata))
        #expect(metadata.showsMetadataActions)
        #expect(!metadata.canSubmitPrimary)
        #expect(!metadata.canPickManually)
    }

    @Test func manualPickReturnsSearchIdAndDoesNotTriggerReload() {
        let ready = SongFixSheetState.closed
            .on(.open(target, online: true))
            .on(.optionsLoaded(ownerOptions()))
            .on(.selectIssue(.instrumental))
            .on(.submitManualPick)
            .on(.fixAccepted(SongFixSnapshot(
                fixId: "fx-m",
                id: "tr-42",
                issue: .instrumental,
                state: "manualPick",
                reloadMode: .none,
                searchId: "srch-77"
            )))

        #expect(ready.phase == .manualPickReady(searchId: "srch-77"))
        #expect(!ready.isPolling)
        #expect(!ready.shouldReloadPlayback)
        #expect(!ready.shouldEvictCaches)
    }

    @Test func familyFixRequestSubmitsWithoutReload() {
        let memberOptions = SongFixOptions(
            id: "tr-42",
            origin: .library,
            canReplace: false,
            canRequestFix: true,
            canEditMetadata: false,
            canPickManually: false
        )
        let state = SongFixSheetState.closed
            .on(.open(target, online: true))
            .on(.optionsLoaded(memberOptions))
            .on(.selectIssue(.instrumental))
            .on(.setRequestNote("No vocals after 0:30"))

        #expect(state.primaryAction == .requestFix)
        #expect(!state.canPutBack)

        let submitted = state.on(.submitPrimary)
        #expect(submitted.phase == .submitting(action: .requestFix))

        let done = submitted.on(.fixAccepted(SongFixSnapshot(
            fixId: "fx-req",
            id: "tr-42",
            issue: .instrumental,
            state: "requested",
            reloadMode: .none
        )))
        #expect(done.phase == .requested)
        #expect(!done.isPolling)
        #expect(!done.shouldReloadPlayback)
        #expect(!done.shouldEvictCaches)
        #expect(done.progressLine == SongFixWords.requestSent)
    }

    @Test func pollingLifecycleSurvivesTransientErrorsEnforcesCapAndStopsOnClose() {
        let running = SongFixSheetState.closed
            .on(.open(target, online: true))
            .on(.optionsLoaded(ownerOptions()))
            .on(.selectMismatch(.liveOrAcoustic))
            .on(.submitPrimary)
            .on(.fixAccepted(SongFixSnapshot(
                fixId: "fx-99",
                id: "tr-42",
                issue: .wrongVersion,
                mismatch: .liveOrAcoustic,
                state: "searching",
                stageText: "Searching peers"
            )))

        #expect(running.isPolling)

        let dropped = running.on(.pollFailed(message: nil))
        #expect(dropped.phase == .running)
        #expect(dropped.isPolling)
        #expect(dropped.snapshot?.fixId == "fx-99")
        #expect(dropped.selectedIssue == .wrongVersion)
        #expect(dropped.selectedMismatch == .liveOrAcoustic)
        #expect(dropped.pollNotice == SongFixWords.lostConnectionCheckingAgain)

        let stalePoll = dropped.on(.pollUpdated(SongFixSnapshot(fixId: "fx-other", id: "tr-42", state: "done", reloadMode: .restart)))
        #expect(stalePoll == dropped)

        let recovered = dropped.on(.pollUpdated(SongFixSnapshot(
            fixId: "fx-99",
            id: "tr-42",
            state: "checking",
            candidateIndex: 1,
            candidateTotal: 3
        )))
        #expect(recovered.pollNotice == nil)
        #expect(recovered.isPolling)
        #expect(recovered.progressLine == "Checking candidate 1 of 3...")

        let timedOut = recovered.on(.pollTick(elapsedSeconds: SongFixSheetState.maxPollDurationSeconds))
        #expect(!timedOut.isPolling)
        #expect(timedOut.pollNotice == SongFixWords.pollTimedOut)

        let closed = recovered.on(.close)
        #expect(closed == .closed)
        #expect(!closed.isPolling)
    }

    @Test func streamOriginEmbedsVersionsPickerForNonPlayingSong() {
        let nonPlaying = SongFixTarget(songId: "ext-9", title: "Outside", artist: "Artist", entryId: nil, isFind: true)
        let streamOptions = SongFixOptions(
            id: "ext-9",
            origin: .stream,
            canPickStreamVersion: true
        )
        let opened = SongFixSheetState.closed
            .on(.open(nonPlaying, online: true))
            .on(.optionsLoaded(streamOptions))

        #expect(opened.phase == .streamPicker)
        #expect(opened.streamVersions.song?.entryId == nil)

        let answer = StreamVersions(
            id: "ext-9",
            playsFrom: PLAYS_FROM_STREAM,
            playing: StreamVersionPlaying(videoId: "v1", picked: PICKED_OCTO),
            version: [StreamVersion(videoId: "v2", title: "Studio", kind: VERSION_KIND_RELEASE)],
            ids: ["ext-9"]
        )
        let listed = opened
            .on(.streamVersions(.listed(answer)))
            .on(.streamVersions(.entryChanged("q:99")))
        #expect(listed.phase == .streamPicker)

        let picked = listed.on(.streamVersions(.pick(videoId: "v2", playingEntryId: "q:99", playingSongId: "other")))
        if case .shown(let shown) = picked.streamVersions {
            #expect(shown.checking == "v2")
        } else {
            Issue.record("expected embedded streamVersions to enter checking state")
        }
    }

    @Test func activeStateAllowlistTreatsUnknownAndEmptyStatesAsTerminalAndFailed() {
        let activeStates = [
            "queued", "waiting", "working", "searching", "downloading",
            "checking", "replacing", "running", "pending",
            "inprogress", "in_progress", "verifying", "active",
        ]
        for stateName in activeStates {
            let active = SongFixSnapshot(fixId: "fx-1", id: "tr-42", state: stateName)
            #expect(active.isActive, "expected \(stateName) to be active")
            #expect(!active.isTerminal, "expected \(stateName) not to be terminal")

            let withSearch = SongFixSnapshot(fixId: "fx-1", id: "tr-42", state: stateName, searchId: "srch-1")
            #expect(!withSearch.isActive)
            #expect(withSearch.isTerminal)
        }

        for terminalState in ["rejected", "", "   ", "unknownFutureState"] {
            let snap = SongFixSnapshot(fixId: "fx-1", id: "tr-42", state: terminalState, detail: "Refused by server")
            #expect(!snap.isActive)
            #expect(snap.isTerminal)
        }

        let submitting = SongFixSheetState.closed
            .on(.open(target, online: true))
            .on(.optionsLoaded(ownerOptions()))
            .on(.selectIssue(.instrumental))
            .on(.submitPrimary)

        let rejected = submitting.on(.fixAccepted(SongFixSnapshot(
            fixId: "fx-rej",
            id: "tr-42",
            state: "rejected",
            detail: "Policy rejected"
        )))
        #expect(rejected.phase == .failed(message: "Policy rejected"))
        #expect(!rejected.isPolling)

        let emptyState = submitting.on(.fixAccepted(SongFixSnapshot(
            fixId: "fx-empty",
            id: "tr-42",
            state: ""
        )))
        #expect(emptyState.phase == .failed(message: SongFixWords.fixFailedDefault))
        #expect(!emptyState.isPolling)
    }

    @Test func activeSnapshotWithEmptyFixIdFailsInsteadOfStallingInRunning() {
        let loading = SongFixSheetState.closed.on(.open(target, online: true))
        let badActive = SongFixSnapshot(fixId: "   ", id: "tr-42", state: "searching")
        let loaded = loading.on(.optionsLoaded(ownerOptions(activeFix: badActive)))
        #expect(loaded.phase == .chooser)
        #expect(!loaded.isPolling)

        let submitting = loaded
            .on(.selectIssue(.instrumental))
            .on(.submitPrimary)

        let emptyFixId = submitting.on(.fixAccepted(SongFixSnapshot(
            fixId: "",
            id: "tr-42",
            state: "searching"
        )))
        #expect(emptyFixId.phase == .failed(message: SongFixWords.fixFailedDefault))
        #expect(!emptyFixId.isPolling)

        let blankFixId = submitting.on(.fixAccepted(SongFixSnapshot(
            fixId: "   ",
            id: "tr-42",
            state: "checking",
            detail: "Server did not return a job id"
        )))
        #expect(blankFixId.phase == .failed(message: "Server did not return a job id"))
        #expect(!blankFixId.isPolling)
    }

    @Test func requestFixReturningDoneEntersRequestedWithoutReload() {
        let memberOptions = SongFixOptions(
            id: "tr-42",
            origin: .library,
            canReplace: false,
            canRequestFix: true,
            canEditMetadata: false,
            canPickManually: false
        )
        let submitted = SongFixSheetState.closed
            .on(.open(target, online: true))
            .on(.optionsLoaded(memberOptions))
            .on(.selectIssue(.qualityGlitch))
            .on(.submitPrimary)

        let done = submitted.on(.fixAccepted(SongFixSnapshot(
            fixId: "fx-req-done",
            id: "tr-42",
            issue: .qualityGlitch,
            state: "done",
            reloadMode: .restart
        )))
        #expect(done.phase == .requested)
        #expect(!done.isPolling)
        #expect(!done.shouldReloadPlayback)
        #expect(!done.shouldEvictCaches)
        #expect(done.progressLine == SongFixWords.requestSent)
    }
}

@Suite struct SongFixWordsTests {
    @Test func allUserFacingCopyObeysWordingAndSpellingRules() {
        var strings = SongFixWords.allStaticCopy
        for issue in FixIssue.allCases {
            strings.append(SongFixWords.issueTitle(issue))
            strings.append(SongFixWords.issueDetail(issue))
            if let label = SongFixWords.issueLabel(issue: issue.rawValue, mismatch: nil) {
                strings.append(label)
            }
        }
        for kind in WrongVersionKind.allCases {
            strings.append(SongFixWords.wrongVersionLabel(kind))
            if let label = SongFixWords.issueLabel(issue: FixIssue.wrongVersion.rawValue, mismatch: kind.rawValue) {
                strings.append(label)
            }
            let req = FamilyRequest(kind: .fix, fix: FixRequestSpec(issue: FixIssue.wrongVersion.rawValue, mismatch: kind.rawValue))
            strings.append(requestKindLine(req))
        }
        strings.append(SongFixWords.checkingCandidate(index: 2, total: 5))
        strings.append(SongFixWords.replacedToast(title: "Wick Man"))
        strings.append(SongFixWords.putBackToast(title: "Wick Man"))
        strings.append(SongFixWords.putBackSummary(PutBackInfo(available: true, wasSummary: "FLAC 16-bit", nowSummary: "MP3 320")))
        strings.append(SongFixWords.putBackSummary(PutBackInfo(available: true, wasSummary: "FLAC 16-bit")))
        strings.append(SongFixWords.putBackSummary(PutBackInfo(available: true)))

        let banned = ["preview", "dry run", "http {", "quarantine", "slskd", "lossless"]
        let british = ["favourite", "colour", "catalogue", "cancelled", "organise"]

        for text in strings {
            #expect(!text.contains("\u{2014}"), "em dash found in: \(text)")
            #expect(!text.contains("\u{2013}"), "en dash found in: \(text)")
            let lowered = text.lowercased()
            for word in banned {
                #expect(!lowered.contains(word), "banned word \(word) found in: \(text)")
            }
            for word in british {
                #expect(!lowered.contains(word), "UK spelling \(word) found in: \(text)")
            }
        }
    }
}

@Suite struct SongFixReloadPlanTests {
    @Test func streamRefRestartedClearsSizeAndIncrementsRestarts() throws {
        let original = StreamRef(
            sourceId: "server:a",
            serverId: "tr-7",
            mimeType: "audio/flac",
            bitrate: 1000,
            size: 42_000_000,
            restarts: 0
        )
        let restarted = original.restarted()
        #expect(restarted.size == nil)
        #expect(restarted.restarts == 1)

        let uri = streamUri(restarted)
        #expect(!uri.contains("size="))
        #expect(uri.contains("restart=1"))

        let parsed = try #require(parseStreamUri(uri))
        #expect(parsed.size == nil)
        #expect(parsed.restarts == 1)
        #expect(parsed.serverId == "tr-7")
    }

    @Test func rewritesAllMatchingFileAndStreamQueueItemsAndIgnoresOthers() throws {
        let streamFixed = streamUri(StreamRef(
            sourceId: "server:a",
            serverId: "tr-7",
            mimeType: "audio/flac",
            bitrate: 1000,
            size: 30_000_000,
            restarts: 1
        ))
        let streamOtherSong = streamUri(StreamRef(
            sourceId: "server:a",
            serverId: "tr-9",
            mimeType: "audio/flac",
            bitrate: 900,
            size: 12_000_000
        ))
        let streamOtherServer = streamUri(StreamRef(
            sourceId: "server:b",
            serverId: "tr-7",
            mimeType: "audio/flac",
            bitrate: 1000,
            size: 30_000_000
        ))

        let queue = [
            SongFixQueueEntry(id: "q:1", entryId: "q:1", songId: "tr-7", sourceId: "server:a", uri: "file:///offline/tr-7.flac", mimeType: "audio/flac"),
            SongFixQueueEntry(id: "q:2", entryId: "q:2", songId: "tr-7", sourceId: "server:a", uri: streamFixed),
            SongFixQueueEntry(id: "q:3", entryId: "q:3", songId: "tr-9", sourceId: "server:a", uri: streamOtherSong),
            SongFixQueueEntry(id: "q:4", entryId: "q:4", songId: "tr-7", sourceId: "server:b", uri: streamOtherServer),
            SongFixQueueEntry(id: "q:5", entryId: "q:5", songId: "tr-7", sourceId: "server:a", uri: "https://radio.example/live.mp3"),
        ]

        #expect(queue[0].isFileUri)
        #expect(!queue[0].isStreamUri)
        #expect(queue[1].isStreamUri)
        #expect(!queue[1].isFileUri)

        let plan = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:1",
            preloadedEntryId: "q:2",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )

        #expect(plan.rewrittenEntryIds == ["q:1", "q:2"])
        #expect(plan.rewrittenEntries.count == 2)

        let first = plan.rewrittenEntries[0]
        #expect(first.updatedRef.size == nil)
        #expect(first.updatedRef.restarts == 1)
        #expect(try #require(parseStreamUri(first.updatedUri)).size == nil)
        #expect(try #require(parseStreamUri(first.updatedUri)).sourceId == "server:a")

        let second = plan.rewrittenEntries[1]
        #expect(second.updatedRef.size == nil)
        #expect(second.updatedRef.restarts == 2)
        #expect(try #require(parseStreamUri(second.updatedUri)).size == nil)
        #expect(try #require(parseStreamUri(second.updatedUri)).restarts == 2)

        #expect(plan.invalidateSpareDeck)
        #expect(plan.refreshFollowing)
        #expect(plan.reloadCurrent)
        #expect(plan.currentEntryToReload == "q:1")
    }

    @Test func invalidatesSpareDeckForPreloadedOrNextWithoutInterruptingCurrentTrack() {
        let queue = [
            SongFixQueueEntry(id: "q:1", entryId: "q:1", songId: "tr-1", sourceId: "server:a", uri: streamUri(StreamRef(sourceId: "server:a", serverId: "tr-1", mimeType: "audio/flac", bitrate: nil))),
            SongFixQueueEntry(id: "q:2", entryId: "q:2", songId: "tr-7", sourceId: "server:a", uri: "file:///offline/tr-7.flac"),
            SongFixQueueEntry(id: "q:3", entryId: "q:3", songId: "tr-7", sourceId: "server:a", uri: streamUri(StreamRef(sourceId: "server:a", serverId: "tr-7", mimeType: "audio/flac", bitrate: nil, size: 15_000_000))),
        ]

        let preloadedPlan = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:1",
            preloadedEntryId: "q:2",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )
        #expect(preloadedPlan.rewrittenEntryIds == ["q:2", "q:3"])
        #expect(preloadedPlan.forgetReadsEntryIds == ["q:2", "q:3"])
        #expect(preloadedPlan.invalidateSpareDeck)
        #expect(preloadedPlan.refreshFollowing)
        #expect(!preloadedPlan.reloadCurrent)
        #expect(preloadedPlan.currentEntryToReload == nil)

        let nextOnlyPlan = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:1",
            nextEntryId: "q:2",
            preloadedEntryId: nil,
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )
        #expect(nextOnlyPlan.invalidateSpareDeck)
        #expect(!nextOnlyPlan.reloadCurrent)

        let distantPlan = SongFixReloadPlan.plan(
            queue: [queue[0], queue[2]],
            currentEntryId: "q:1",
            nextEntryId: "q:99",
            preloadedEntryId: "q:99",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )
        #expect(distantPlan.rewrittenEntryIds == ["q:3"])
        #expect(!distantPlan.invalidateSpareDeck)
        #expect(!distantPlan.reloadCurrent)
    }

    @Test func preservesWasPlayingAndReloadModeAndSkipsWhenTrackChanged() {
        let queue = [
            SongFixQueueEntry(id: "q:1", entryId: "q:1", songId: "tr-7", sourceId: "server:a", uri: streamUri(StreamRef(sourceId: "server:a", serverId: "tr-7", mimeType: "audio/flac", bitrate: nil, size: 10_000_000))),
            SongFixQueueEntry(id: "q:9", entryId: "q:9", songId: "tr-9", sourceId: "server:a", uri: streamUri(StreamRef(sourceId: "server:a", serverId: "tr-9", mimeType: "audio/flac", bitrate: nil))),
        ]

        let pausedKeep = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:1",
            wasPlaying: false,
            fixedSongIds: ["tr-7"],
            reloadMode: .keepPosition,
            sourceId: "server:a"
        )
        #expect(pausedKeep.reloadCurrent)
        #expect(pausedKeep.currentEntryToReload == "q:1")
        #expect(!pausedKeep.preservePlaybackState)
        #expect(pausedKeep.preservePosition)

        let playingRestart = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:1",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )
        #expect(playingRestart.reloadCurrent)
        #expect(playingRestart.preservePlaybackState)
        #expect(!playingRestart.preservePosition)

        let noReload = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:1",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .none,
            sourceId: "server:a"
        )
        #expect(!noReload.reloadCurrent)
        #expect(noReload.rewrittenEntryIds == ["q:1"])

        let switchedTrack = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:9",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a",
            keptOfflineSongIds: ["tr-7", "tr-9"]
        )
        #expect(!switchedTrack.reloadCurrent)
        #expect(switchedTrack.currentEntryToReload == nil)
        #expect(switchedTrack.dropCacheSongIds == ["tr-7"])
        #expect(switchedTrack.refetchOfflineSongIds == ["tr-7"])
    }

    @Test func appliesStreamCacheEvictionAndWriteFence() {
        var index = StreamCacheIndex(enabled: true)
        let fixedKeys = [
            "server:a|tr-7|audio/flac|raw|30000000",
            "server:a|tr-7|audio/mpeg|320",
        ]
        let untouchedKeys = [
            "server:a|tr-9|audio/flac|raw|12000000",
            "server:b|tr-7|audio/flac|raw|30000000",
        ]
        for key in fixedKeys + untouchedKeys {
            index.wrote(key, offset: 0, count: 4096, freshFile: true, nowMs: 100)
        }

        var fence = StreamWriteFence()
        let beforeGen = fence.generation(of: fixedKeys[0])
        #expect(fence.admits(fixedKeys[0], generation: beforeGen))

        let plan = SongFixReloadPlan.plan(
            queue: [],
            currentEntryId: nil,
            wasPlaying: false,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )
        let dropped = plan.applyCacheEviction(sourceId: "server:a", index: &index, fence: &fence)

        #expect(Set(dropped) == Set(fixedKeys))
        #expect(Set(index.entries.keys) == Set(untouchedKeys))
        #expect(!fence.admits(fixedKeys[0], generation: beforeGen))
        #expect(!fence.admits(fixedKeys[1], generation: beforeGen))
        #expect(fence.admits(fixedKeys[0], generation: fence.generation(of: fixedKeys[0])))
        #expect(fence.admits(untouchedKeys[0], generation: 0))
    }

    @Test func invalidatesCatalogStoreOfflineDownloadsForFixedSongsOnly() async throws {
        let store = try CatalogStore(path: ":memory:")
        let fixedRow = KeptDownload(
            trackId: "lib:7",
            sourceId: "server:a",
            serverId: "tr-7",
            path: "/offline/tr-7.flac",
            sizeBytes: 30_000_000,
            format: "audio/flac",
            state: .done,
            progress: 1,
            addedAt: 100,
            reason: "song",
            title: "Wick Man",
            artist: "Drake",
            fileSize: 30_000_000
        )
        let otherRow = KeptDownload(
            trackId: "lib:9",
            sourceId: "server:a",
            serverId: "tr-9",
            path: "/offline/tr-9.flac",
            sizeBytes: 20_000_000,
            format: "audio/flac",
            state: .done,
            progress: 1,
            addedAt: 101,
            reason: "song",
            title: "Other",
            artist: "Drake",
            fileSize: 20_000_000
        )
        try await store.upsertDownloads([fixedRow, otherRow])

        let plan = SongFixReloadPlan.plan(
            queue: [],
            currentEntryId: nil,
            wasPlaying: false,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )
        let stalePaths = try await plan.invalidateOfflineDownloads(sourceId: "server:a", in: store)
        #expect(stalePaths == ["/offline/tr-7.flac"])

        let updatedFixed = try #require(try await store.download("server:a", "tr-7"))
        #expect(updatedFixed.state == .queued)
        #expect(updatedFixed.progress == 0)
        #expect(updatedFixed.path.isEmpty)
        #expect(updatedFixed.sizeBytes == 0)
        #expect(updatedFixed.fileSize == nil)
        #expect(updatedFixed.reason == "song")

        let untouched = try #require(try await store.download("server:a", "tr-9"))
        #expect(untouched.state == .done)
        #expect(untouched.path == "/offline/tr-9.flac")
        #expect(untouched.fileSize == 20_000_000)
    }

    @Test func fileUriRequiresMatchingSourceIdAndNeverRewritesNilOrOtherSource() {
        let queue = [
            SongFixQueueEntry(id: "q:nil", entryId: "q:nil", songId: "tr-7", sourceId: nil, uri: "file:///local/tr-7.flac", mimeType: "audio/flac"),
            SongFixQueueEntry(id: "q:dev", entryId: "q:dev", songId: "tr-7", sourceId: "device", uri: "file:///var/mobile/tr-7.m4a", mimeType: "audio/mp4"),
            SongFixQueueEntry(id: "q:other", entryId: "q:other", songId: "tr-7", sourceId: "server:b", uri: "file:///offline/b/tr-7.flac", mimeType: "audio/flac"),
            SongFixQueueEntry(id: "q:match", entryId: "q:match", songId: "tr-7", sourceId: "server:a", uri: "file:///offline/a/tr-7.flac", mimeType: "audio/flac"),
        ]

        let plan = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:nil",
            preloadedEntryId: "q:other",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )
        #expect(plan.rewrittenEntryIds == ["q:match"])
        #expect(!plan.reloadCurrent)
        #expect(plan.currentEntryToReload == nil)
        #expect(!plan.invalidateSpareDeck)
    }

    @Test func repeatOneWithReloadModeNoneStillInvalidatesSpareDeck() {
        let queue = [
            SongFixQueueEntry(
                id: "q:1",
                entryId: "q:1",
                songId: "tr-7",
                sourceId: "server:a",
                uri: streamUri(StreamRef(sourceId: "server:a", serverId: "tr-7", mimeType: "audio/flac", bitrate: 1000, size: 20_000_000))
            ),
        ]

        let plan = SongFixReloadPlan.plan(
            queue: queue,
            currentEntryId: "q:1",
            nextEntryId: nil,
            preloadedEntryId: "q:1",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .none,
            sourceId: "server:a"
        )
        #expect(plan.rewrittenEntryIds == ["q:1"])
        #expect(!plan.reloadCurrent)
        #expect(plan.currentEntryToReload == nil)
        #expect(plan.invalidateSpareDeck)
        #expect(plan.refreshFollowing)
    }

    @Test func mergedDeviceTrackLocalFileIsNeverRewrittenWhileOfflineDownloadOfSourceIsRewritten() async throws {
        let store = try CatalogStore(path: ":memory:")
        let offlineFolder = "/var/mobile/Application Support/Octo"
        let mineName = downloadFileName(
            artist: "Drake",
            title: "Wick Man",
            sourceId: "server:a",
            serverId: "tr-7",
            format: "audio/flac"
        )
        let minePath = "\(offlineFolder)/\(mineName)"
        let fallbackName = downloadFileName(
            artist: "Drake",
            title: "Wick Man",
            sourceId: "server:a",
            serverId: "tr-7",
            format: "audio/mpeg",
            madeSmaller: true
        )
        let fallbackPath = "\(offlineFolder)/\(fallbackName)"
        let otherName = downloadFileName(
            artist: "Drake",
            title: "Wick Man",
            sourceId: "server:b",
            serverId: "tr-7",
            format: "audio/flac"
        )
        let otherPath = "\(offlineFolder)/\(otherName)"

        try await store.upsertDownloads([
            KeptDownload(
                trackId: "device:42",
                sourceId: "server:a",
                serverId: "tr-7",
                path: minePath,
                sizeBytes: 30_000_000,
                format: "audio/flac",
                state: .done,
                progress: 1,
                addedAt: 100,
                reason: "song",
                title: "Wick Man",
                artist: "Drake",
                fileSize: 30_000_000
            ),
            KeptDownload(
                trackId: "device:42",
                sourceId: "server:b",
                serverId: "tr-7",
                path: otherPath,
                sizeBytes: 28_000_000,
                format: "audio/flac",
                state: .done,
                progress: 1,
                addedAt: 101,
                reason: "song",
                title: "Wick Man",
                artist: "Drake",
                fileSize: 28_000_000
            ),
        ])

        let localItem = QueueItem(
            trackId: "device:42",
            uri: "file:///var/mobile/Media/Wick%20Man.m4a",
            title: "Wick Man",
            artist: "Drake",
            mimeType: "audio/mp4",
            song: Song(id: "tr-7", title: "Wick Man"),
            entryId: "q:local"
        )
        let offlineDbItem = QueueItem(
            trackId: "device:42",
            uri: URL(fileURLWithPath: minePath).absoluteString,
            title: "Wick Man",
            artist: "Drake",
            mimeType: "audio/flac",
            song: Song(id: "device:42", title: "Wick Man"),
            entryId: "q:offline-db"
        )
        let offlineFolderItem = QueueItem(
            trackId: "device:42",
            uri: URL(fileURLWithPath: fallbackPath).absoluteString,
            title: "Wick Man",
            artist: "Drake",
            mimeType: "audio/mpeg",
            song: Song(id: "device:42", title: "Wick Man"),
            entryId: "q:offline-folder"
        )
        let otherServerItem = QueueItem(
            trackId: "device:42",
            uri: URL(fileURLWithPath: otherPath).absoluteString,
            title: "Wick Man",
            artist: "Drake",
            mimeType: "audio/flac",
            song: Song(id: "device:42", title: "Wick Man"),
            entryId: "q:offline-other"
        )

        let queueItems = [localItem, offlineDbItem, offlineFolderItem, otherServerItem]
        let downloads = try await store.downloads(forTrack: "device:42")
        var offlineMap: [String: String] = [:]
        for item in queueItems {
            if let matched = SongFixQueueEntry.matchOfflineDownload(
                fileUri: item.uri,
                sourceId: "server:a",
                downloads: downloads,
                offlineFolderPath: offlineFolder,
                candidateServerIds: ["tr-7"]
            ) {
                offlineMap[item.entryId ?? item.id] = matched
            }
        }

        #expect(offlineMap["q:local"] == nil)
        #expect(offlineMap["q:offline-db"] == "tr-7")
        #expect(offlineMap["q:offline-folder"] == "tr-7")
        #expect(offlineMap["q:offline-other"] == nil)

        let resolvedEntries = SongFixQueueEntry.resolve(
            queueItems: queueItems,
            sourceId: "server:a",
            offlineServerIdsByEntryId: offlineMap
        )
        let plan = SongFixReloadPlan.plan(
            queue: resolvedEntries,
            currentEntryId: "q:local",
            preloadedEntryId: "q:offline-db",
            wasPlaying: true,
            fixedSongIds: ["tr-7"],
            reloadMode: .restart,
            sourceId: "server:a"
        )

        #expect(plan.rewrittenEntryIds == ["q:offline-db", "q:offline-folder"])
        #expect(!plan.reloadCurrent)
        #expect(plan.currentEntryToReload == nil)
        #expect(plan.invalidateSpareDeck)
        for rewrite in plan.rewrittenEntries {
            let parsed = try #require(parseStreamUri(rewrite.updatedUri))
            #expect(parsed.sourceId == "server:a")
            #expect(parsed.serverId == "tr-7")
            #expect(parsed.size == nil)
            #expect(parsed.restarts == 1)
        }
    }
}
