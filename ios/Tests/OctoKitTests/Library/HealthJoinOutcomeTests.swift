import Foundation
import Testing
@testable import OctoKit

/// What the server's new fields decode to, how a join run reads its answers, and which split
/// albums are left out of Fix all.
@Suite struct HealthJoinOutcomeTests {
    // MARK: Decoding

    private func decodeActions(_ body: String) throws -> FileActions {
        let json = #"{"subsonic-response":{"status":"ok","libraryActions":\#(body)}}"#
        return try SubsonicClient.decode(Data(json.utf8), key: "libraryActions")
    }

    private func decodeAnswer(_ body: String) throws -> FileActionResult {
        let json = #"{"subsonic-response":{"status":"ok","libraryAction":\#(body)}}"#
        return try SubsonicClient.decode(Data(json.utf8), key: "libraryAction")
    }

    // Fails without the change: the fields do not exist. The twin below reads an older server.
    @Test func aNewServersPermissionsDecodeEveryNewField() throws {
        let read = try decodeActions("""
        {"enabled":true,"allowed":true,"dryRun":false,"actions":["remove","upgrade","joinAlbum"],"keepDays":30,
        "upgradeSource":"Soulseek","admin":false,"adminKnown":false,"caller":"unnamed","upgrade":"noSource",
        "upgradeSources":"Soulseek or Lidarr","albumRule":"folderOnly",
        "splitNotes":[{"songs":["a","b"],"reason":"crossLibrary"},{"songs":["c"],"reason":"somethingNew"}]}
        """)
        #expect(!read.admin)
        #expect(!read.adminKnown)
        #expect(read.caller == .unnamed)
        #expect(read.upgrade == .noSource)
        #expect(read.upgradeSources == "Soulseek or Lidarr")
        #expect(read.albumRule == .folderOnly)
        #expect(read.splitNotes == [SplitNote(songs: ["a", "b"], reason: .crossLibrary), SplitNote(songs: ["c"], reason: .other)])
    }

    @Test func anOlderServersPermissionsReadWithTheAbsentValues() throws {
        let read = try decodeActions(#"{"enabled":true,"allowed":true,"dryRun":false,"actions":["remove"],"keepDays":30}"#)
        #expect(read.admin)
        #expect(read.adminKnown)
        #expect(read.caller == .named)
        #expect(read.upgrade == nil)
        #expect(read.upgradeSources == "")
        #expect(read.albumRule == nil)
        #expect(read.splitNotes.isEmpty)
        #expect(read.canRemove)
    }

    @Test func wordsThisAppDoesNotKnowReadAsUnknownNeverAsAnError() throws {
        let read = try decodeActions(#"{"enabled":true,"allowed":true,"dryRun":false,"actions":[],"caller":"robot","upgrade":"maybe","albumRule":"weird"}"#)
        #expect(read.caller == .named)
        #expect(read.upgrade == nil)
        #expect(read.albumRule == .unknown)
        let answer = try decodeAnswer(#"{"id":"x","action":"joinAlbum","state":"applied","merges":"perhaps","mergeReason":"cosmic"}"#)
        #expect(answer.merges == .unknown)
        #expect(answer.mergeReason == .other)
    }

    @Test func aJoinAnswerDecodesItsFlagAndPredictionAndAnOlderOneHasNone() throws {
        let new = try decodeAnswer(#"{"id":"x","action":"joinAlbum","state":"skipped","detail":"d","unchanged":true,"merges":"no","mergeReason":"releaseIds"}"#)
        #expect(new.unchanged == true)
        #expect(new.merges == JoinMerges.no)
        #expect(new.mergeReason == .releaseIds)
        let old = try decodeAnswer(#"{"id":"x","action":"joinAlbum","state":"applied"}"#)
        #expect(old.unchanged == nil)
        #expect(old.merges == nil)
        #expect(old.mergeReason == nil)
    }

    @Test func aRealFixNeedsAnAdminAndTheJoinStepSaysItMergesByTags() {
        let list = ["joinAlbum", "remove"]
        #expect(FileActions(enabled: true, allowed: true, dryRun: false, actions: list, admin: true).canJoinAlbums)
        #expect(!FileActions(enabled: true, allowed: true, dryRun: false, actions: list, admin: false).canJoinAlbums)
        let step = FixStep.joinAlbum(id: "t", title: "T", like: "lead")
        #expect(step.with.map { "\($0.0)=\($0.1)" } == ["like=lead", "merges=1"])
        #expect(FixStep.remove(id: "t", title: "T").with.isEmpty)
    }

    // MARK: Running joins

    private func join(_ id: String, like: String) -> FixStep { .joinAlbum(id: id, title: "Song \(id)", like: like) }

    private func answer(_ state: String, _ detail: String? = nil, unchanged: Bool? = nil, merges: JoinMerges? = nil,
                        reason: MergeReason? = nil) -> (FixStep) -> FileActionResult {
        { FileActionResult(id: $0.id, action: $0.action, state: state, detail: detail, unchanged: unchanged, merges: merges, mergeReason: reason) }
    }

    private let folderLine = "1 album still shows apart: your library server groups albums by folder. "
        + "Put each album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."

    @Test @MainActor func joinsThatMergeSayMovedAndNothingIsLeftApart() async {
        let steps = [join("a", like: "L"), join("b", like: "L")]
        let outcome = await runFix(steps, send: answer("applied", "Moved onto Album.", merges: .yes))
        #expect(outcome.summary() == "Moved 2 songs onto their album.")
        // Twin: an older server says nothing about merging and reads as today.
        let older = await runFix(steps, send: answer("applied"))
        #expect(older.summary() == "Moved 2 songs onto their album.")
    }

    @Test @MainActor func joinsThatStillShowApartSayGaveTheTagsAndWhyEachAlbum() async {
        let steps = [join("a", like: "L"), join("b", like: "L")]
        let outcome = await runFix(steps, send: answer("applied", merges: .no, reason: .folder))
        #expect(outcome.summary() == "Gave 2 songs their album's tags. \(folderLine)")
        #expect(outcome.joinAnswers.count == 2)
        // One song that merged among them is enough to say gave, since the album still shows apart.
        let mixed = await runFix(steps, send: { step in
            step.id == "a" ? answer("applied", merges: .yes)(step) : answer("applied", merges: .no, reason: .folder)(step)
        })
        #expect(mixed.summary() == "Gave 2 songs their album's tags. \(folderLine)")
    }

    @Test @MainActor func albumsAreCountedByTheirLeadAndEachReasonHasItsOwnLine() async {
        let steps = [join("a", like: "L1"), join("b", like: "L1"), join("c", like: "L2"), join("d", like: "L3"), join("e", like: "L4")]
        let outcome = await runFix(steps, send: { step in
            switch step.id {
            case "c": answer("applied", merges: .no, reason: .releaseIds)(step)
            case "d": answer("applied", merges: .no, reason: .folderOnly)(step)
            case "e": answer("applied", merges: .unknown)(step)
            default: answer("applied", merges: .no, reason: .folder)(step)
            }
        })
        #expect(outcome.summary() == "Gave 5 songs their album's tags. \(folderLine) "
            + "1 album still shows apart: your library server groups albums only by folder. Put each album's songs in one folder, then let the server rescan. "
            + "1 album still shows apart: their songs do not all have the same MusicBrainz release id. "
            + "Give every song of each album the same release id with a tag editor, then let the server rescan. "
            + "If an album still shows apart after the server's next scan, put its songs in one folder, or give them one MusicBrainz release id with a tag editor.")
        let three = await runFix([join("a", like: "L1"), join("b", like: "L2"), join("c", like: "L3")], send: answer("applied", merges: .no, reason: .folder))
        #expect(three.summary().contains("3 albums still show apart: your library server groups albums by folder."))
    }

    /// Fails without the change: the after-lines come back as one string, so a sheet cannot set
    /// each reason apart. The summary is those lines joined with a space.
    @Test @MainActor func eachReasonAnAlbumStillShowsApartIsItsOwnLineAndTheSummaryJoinsThem() async {
        let steps = [join("a", like: "L1"), join("b", like: "L2"), join("c", like: "L3")]
        let outcome = await runFix(steps, send: { step in
            switch step.id {
            case "b": answer("applied", merges: .no, reason: .releaseIds)(step)
            case "c": answer("applied", merges: .unknown)(step)
            default: answer("applied", merges: .no, reason: .folder)(step)
            }
        })
        let lines = outcome.summaryLines()
        #expect(lines.count == 4)
        #expect(lines[0] == "Gave 3 songs their album's tags.")
        #expect(lines[1] == folderLine)
        #expect(lines[2].hasPrefix("1 album still shows apart: their songs do not all have the same MusicBrainz release id."))
        #expect(lines[3].hasPrefix("If an album still shows apart after the server's next scan"))
        #expect(lines.joined(separator: " ") == outcome.summary())
        #expect(Array(lines.dropFirst()) == afterLines(outcome.joinAnswers))
        // A run with nothing apart is its one line.
        let clean = await runFix([join("a", like: "L")], send: answer("applied", merges: .yes))
        #expect(clean.summaryLines() == ["Moved 1 song onto their album."])
    }

    @Test @MainActor func aJoinThatChangedNothingIsUnchangedByItsFlagWhateverItsWords() async {
        let step = join("a", like: "L")
        // Fails without the change: these words carry none of 1.13.0's markers, so it was a failure.
        let flagged = await runFix([step], send: answer("skipped", "Same tags as the album.", unchanged: true, merges: .yes))
        #expect(flagged.unchanged == [step])
        #expect(flagged.failed.isEmpty)
        #expect(flagged.summary() == "Nothing needed changing.")
        // The flag wins over the words, too.
        let denied = await runFix([step], send: answer("skipped", "Already in another folder.", unchanged: false))
        #expect(denied.unchanged.isEmpty)
        #expect(denied.failed.count == 1)
        // Twin: no flag, today's markers still work.
        let marker = await runFix([step], send: answer("skipped", "Nothing to change: it is fine."))
        #expect(marker.unchanged == [step])
    }

    @Test @MainActor func unchangedJoinsThatStillShowApartSayTheTagsMatchedAndWhy() async {
        let outcome = await runFix([join("a", like: "L")], send: answer("skipped", "Same.", unchanged: true, merges: .no, reason: .folder))
        #expect(outcome.summary() == "The album tags already matched. \(folderLine)")
    }

    @Test @MainActor func aCrossLibraryJoinIsSaidOnceByTheAfterLineNotAsAFailure() async {
        let outcome = await runFix([join("a", like: "L")], send: answer("skipped", crossLibraryJoinLine, merges: .no, reason: .libraries))
        #expect(outcome.failed.isEmpty)
        #expect(outcome.summary() == "Nothing was done. 1 album still shows apart: "
            + "their songs are in different libraries on your server, so they cannot become one album there.")
    }

    // Fails with the head read from any join's "no": a cross-library skip beside an unchanged join
    // that merged is not an album whose tags already matched.
    @Test @MainActor func aCrossLibrarySkipBesideAnUnchangedJoinNeededNothing() async {
        let steps = [join("a", like: "L"), join("b", like: "M")]
        let outcome = await runFix(steps, send: { step in
            step.id == "a" ? answer("skipped", crossLibraryJoinLine, merges: .no, reason: .libraries)(step)
                : answer("skipped", "Same.", unchanged: true, merges: .yes)(step)
        })
        #expect(outcome.summary() == "Nothing needed changing. 1 album still shows apart: "
            + "their songs are in different libraries on your server, so they cannot become one album there.")
    }

    @Test @MainActor func aJoinThePredictionCannotTellLeavesTheUnknownSentenceAfterTheHead() async {
        let outcome = await runFix([join("a", like: "L")], send: answer("applied", merges: .unknown))
        #expect(outcome.summary() == "Gave 1 song their album's tags. "
            + "If an album still shows apart after the server's next scan, put its songs in one folder, or give them one MusicBrainz release id with a tag editor.")
    }

    @Test @MainActor func joinsAreCountedOnTheJoinStepsAlone() async {
        let steps: [FixStep] = [.retag(id: "r", title: "R", tags: ["year": "1999"]), join("a", like: "L"), join("b", like: "L")]
        let outcome = await runFix(steps, send: answer("applied", merges: .yes))
        #expect(outcome.summary() == "Changed the tags of 1 song, moved 2 songs onto their album.")
    }

    // MARK: Version skew and the old app's two-line notice

    /// The run line as 1.13.0 composed it for steps that all failed (copied from its
    /// `FixOutcome.summary`: the head, then one line for one failure or a count and the first).
    private func oldSummary(_ failed: [(FixStep, String)]) -> String {
        let miss: String = switch failed.count {
        case 0: ""
        case 1: " \(failed[0].0.title): \(failed[0].1)"
        default: " \(countText(failed.count, "song", "songs")) could not be done, like \(failed[0].0.title): \(failed[0].1)"
        }
        return "Nothing was done.\(miss)"
    }

    @Test @MainActor func theOldServersLineIsAFailureWhoseWordsShowExactlyAsIn113() async {
        let one = [join("a", like: "L")]
        let outcome = await runFix(one, send: answer("skipped", oldJoinLine))
        #expect(outcome.unchanged.isEmpty)
        #expect(outcome.failed.map(\.1) == [oldJoinLine])
        #expect(outcome.summary() == oldSummary(outcome.failed))
        #expect(outcome.summary() == "Nothing was done. Song a: Join it on Octo's dashboard.")
        let many = [join("a", like: "L"), join("b", like: "L"), join("c", like: "L")]
        let all = await runFix(many, send: answer("skipped", oldJoinLine))
        #expect(all.summary() == oldSummary(all.failed))
        #expect(all.summary() == "Nothing was done. 3 songs could not be done, like Song a: Join it on Octo's dashboard.")
        // The longest shape, with a 40-character title, is "Nothing was done. 3 songs could
        // not be done, like <40 characters>: Join it on Octo's dashboard."
        #expect(!["nothing to change", "already", "picture of its own", "has a picture"].contains { oldJoinLine.lowercased().contains($0) })
    }

    // MARK: Cross-library albums

    /// Two split albums, Alpha (a1 a2 | a3) and Beta (b1 b2 | b3), each song on the server as "s" + its id.
    private func twoSplits() -> (PhoneHealth, [String: String], alpha: Int, beta: Int) {
        let tracks = [
            HealthRows.track("a1", "One", album: "Alpha", albumId: "ax"), HealthRows.track("a2", "Two", album: "Alpha", albumId: "ax"),
            HealthRows.track("a3", "Three", album: "Alpha", albumId: "ay"),
            HealthRows.track("b1", "Four", album: "Beta", albumId: "bx"), HealthRows.track("b2", "Five", album: "Beta", albumId: "bx"),
            HealthRows.track("b3", "Six", album: "Beta", albumId: "by"),
        ]
        let health = phoneHealth(tracks, albums: [], copies: [])
        let ids = Dictionary(uniqueKeysWithValues: tracks.map { ($0.id, "s\($0.id)") })
        return (health, ids, health.report.splitAlbums.firstIndex { $0.title == "Alpha" } ?? -1,
                health.report.splitAlbums.firstIndex { $0.title == "Beta" } ?? -1)
    }

    /// Fails without the change: the page cannot tell that every album is kept apart by libraries,
    /// and says to fix folders and release ids that cannot help. Also the singular who line.
    @Test func everyAlbumKeptApartByLibrariesSendsTheHandLineToLibraries() {
        let (health, ids, _, _) = twoSplits()
        let both = [SplitNote(songs: ["sa1"], reason: .crossLibrary), SplitNote(songs: ["sb2"], reason: .crossLibrary)]
        #expect(health.allCrossLibrary(serverIds: ids, notes: both))
        #expect(!health.allCrossLibrary(serverIds: ids, notes: [both[0]]))
        #expect(!health.allCrossLibrary(serverIds: ids, notes: []))
        let move = "By hand: Move each album's songs into one library, then let the server rescan."
        #expect(checkWords(check: .splitAlbums, refusal: .ownerOnly, rule: .folder, fixable: false, mixed: false, crossLibrary: true).hand == move)
        #expect(checkWords(check: .splitAlbums, refusal: .ownerOnly, rule: .folder, fixable: false, mixed: false).hand == handLine(.splitAlbums, rule: .folder))
        let one = checkWords(check: .noLength, refusal: .ownerOnly, rule: nil, fixable: false, mixed: false, count: 1)
        #expect(one.primary.hasSuffix("Only your server's owner can find a better copy of this song, from Library health in the Octo app or on Octo's dashboard."))
        let many = checkWords(check: .noLength, refusal: .ownerOnly, rule: nil, fixable: false, mixed: false, count: 3)
        #expect(many.primary.contains("find better copies of these songs"))
        #expect(checkWords(check: .duplicates, refusal: .unknown, rule: nil, fixable: false, mixed: false, count: 1).primary.contains("fix these copies"))
    }

    /// Fails without the change: a split albums page whose every album is kept apart by libraries
    /// says someone can join it. Under every refusal it says only what the albums mean, with
    /// nothing after it for the page to draw, then the by-hand line. Twin: a page with an album
    /// that is not kept apart keeps its who line.
    @Test func aPageWhoseAlbumsAreAllKeptApartByLibrariesHasNoWhoLine() {
        let meaning = HealthCheck.splitAlbums.meaningFor(count: 1, crossLibrary: true)
        let hand = "By hand: Move the album's songs into one library, then let the server rescan."
        let refusals: [HealthRefusal] = [.ownerOnly, .unknown, .noUsername, .offListener, .cannotTags,
                                         .adminBlockers(AdminBlockers(off: true, action: nil, notListed: true, rehearsal: true))]
        for refusal in refusals {
            let words = checkWords(check: .splitAlbums, refusal: refusal, rule: .folder, fixable: false, mixed: false, count: 1, crossLibrary: true)
            #expect(words == CheckWords(primary: meaning, hand: hand), "\(refusal)")
        }
        let kept = checkWords(check: .splitAlbums, refusal: .ownerOnly, rule: .folder, fixable: false, mixed: false, count: 1)
        #expect(kept.primary.hasSuffix(" Only your server's owner can join this album, from Library health in the Octo app or on Octo's dashboard."))
    }

    /// Fails without the change: a fill-in check with one song still reads "The others can be
    /// looked up", on its page and over its preview.
    @Test func aNoYearCheckWithOneSongSaysThatSongCanBeLookedUp() {
        let one = "Fills in the tag where the rest of the album agrees on it. If it does not, the song can be looked up the way a download is tagged, "
            + "and every change is shown before it is written."
        #expect(HealthCheck.noYear.fixMeaning(count: 1) == one)
        #expect(checkWords(check: .noYear, refusal: nil, rule: nil, fixable: true, mixed: false, count: 1).primary
            == "\(HealthCheck.noYear.meaningFor(count: 1)) \(one)")
        #expect(HealthCheck.noYear.fixMeaning(count: 2).contains("The others can be looked up"))
    }

    /// Fails without the change: an album kept apart by libraries still says its parts are in
    /// different folders. Twin: the other album, and the same album with no note, say it.
    @Test func anAlbumKeptApartByLibrariesLeavesTheFolderReasonOut() {
        let (health, ids, alpha, beta) = twoSplits()
        let folder = SplitAlbum<LibraryTrack>(title: "A", artist: "B", parts: [], differences: [AlbumDifferenceValues(kind: .other, values: [])])
            .summary(rule: .folder)
        func details(_ crossed: Set<Int>) -> [String] {
            health.lines(.splitAlbums, rule: .folder, serverIds: ids, crossLibrary: crossed).compactMap {
                if case .heading(_, let detail) = $0 { detail } else { nil }
            }
        }
        #expect(details([])[alpha] == folder)
        let crossed = details([alpha])
        #expect(crossed[alpha].isEmpty)
        #expect(!crossed[alpha].contains("Something else in the tags differs"))
        let named = SplitAlbum<LibraryTrack>(title: "A", artist: "B", parts: [], differences: [
            AlbumDifferenceValues(kind: .other, values: []), AlbumDifferenceValues(kind: .year, values: ["1998", "1999"]),
        ])
        #expect(named.crossLibrarySummary == AlbumDifferenceValues(kind: .year, values: ["1998", "1999"]).words)
        #expect(named.crossLibrarySummary != named.summary)
        #expect(crossed[beta] == folder)
    }

    /// Fails without the change: the page's own meaning sentence says "these" for one finding.
    @Test func aCheckWithOneFindingMeansThisSongOrThisAlbum() {
        #expect(HealthCheck.splitAlbums.meaningFor(count: 1) == "This album shows up as more than one album, because its songs' tags do not agree.")
        #expect(HealthCheck.noYear.meaningFor(count: 1) == "This song has no year, so year filters leave it out and it sorts last by year.")
        #expect(HealthCheck.noCover.meaningFor(count: 1) == "This song has no picture, so it shows a blank square.")
        for check in HealthCheck.allCases {
            #expect(check.meaningFor(count: 2) == check.meaning)
            #expect(check.meaningFor(count: 0) == check.meaning)
        }
        #expect(HealthCheck.duplicates.meaningFor(count: 1) == HealthCheck.duplicates.meaning)
        #expect(HealthCheck.noAlbumArtist.meaningFor(count: 1) == HealthCheck.noAlbumArtist.meaning)
        #expect(checkWords(check: .noGenre, refusal: .ownerOnly, rule: nil, fixable: false, mixed: false, count: 1)
            .primary.hasPrefix(HealthCheck.noGenre.meaningFor(count: 1)))
        #expect(checkWords(check: .noGenre, refusal: nil, rule: nil, fixable: true, mixed: false, count: 1)
            .primary.hasPrefix(HealthCheck.noGenre.meaningFor(count: 1)))
    }

    @Test func aSplitAlbumMatchesANoteWhenItsServerIdsOverlapTheNotesSongs() {
        let (health, ids, alpha, beta) = twoSplits()
        #expect(alpha >= 0 && beta >= 0 && alpha != beta)
        let note = SplitNote(songs: ["sa1", "sa3"], reason: .crossLibrary)
        #expect(health.crossLibraryAlbums(serverIds: ids, notes: [note]) == [alpha])
        // One shared song is enough.
        #expect(health.crossLibraryAlbums(serverIds: ids, notes: [SplitNote(songs: ["sb2", "elsewhere"], reason: .crossLibrary)]) == [beta])
        // Twin: no overlap, no notes, a reason this app does not know.
        #expect(health.crossLibraryAlbums(serverIds: ids, notes: [SplitNote(songs: ["zzz"], reason: .crossLibrary)]).isEmpty)
        #expect(health.crossLibraryAlbums(serverIds: ids, notes: []).isEmpty)
        #expect(health.crossLibraryAlbums(serverIds: ids, notes: [SplitNote(songs: ["sa1"], reason: .other)]).isEmpty)
    }

    @Test func anAlbumOverlappingTwoNotesTakesNoneAndASongTheServerLacksCountsForNothing() {
        let (health, ids, alpha, beta) = twoSplits()
        let both = [SplitNote(songs: ["sa1"], reason: .crossLibrary), SplitNote(songs: ["sa3"], reason: .crossLibrary)]
        #expect(health.crossLibraryAlbums(serverIds: ids, notes: both).isEmpty)
        // Beta still matches its own note beside Alpha's two.
        let withBeta = both + [SplitNote(songs: ["sb1"], reason: .crossLibrary)]
        #expect(health.crossLibraryAlbums(serverIds: ids, notes: withBeta) == [beta])
        // Alpha's song the server has no copy of cannot match.
        var lacking = ids
        lacking["a1"] = nil
        lacking["a2"] = nil
        lacking["a3"] = nil
        #expect(health.crossLibraryAlbums(serverIds: lacking, notes: [SplitNote(songs: ["sa1"], reason: .crossLibrary)]).isEmpty)
        #expect(alpha != beta)
    }

    @Test func fixAllLeavesCrossLibraryAlbumsOutOfItsStepsAndItsCount() {
        let (health, ids, alpha, _) = twoSplits()
        let all = FileActions(enabled: true, allowed: true, dryRun: false, actions: ["joinAlbum"], admin: true)
        let offers = healthOffers(all)
        let source = HealthRows.server
        let full = health.fixAllPreview(.splitAlbums, offers: offers, source: source, serverIds: ids)
        #expect(full.count == 2)
        let left = health.fixAllPreview(.splitAlbums, offers: offers, source: source, serverIds: ids, crossLibrary: [alpha])
        #expect(left.count == 1)
        #expect(left.steps.count == 1)
        #expect(health.joinAll(serverIds: ids).count == 2)
        #expect(health.joinAll(serverIds: ids, leaving: [alpha]).count == 1)
    }

    // MARK: The split row

    private func other(_ extra: [AlbumDifferenceValues] = []) -> SplitAlbum<LibraryTrack> {
        let track = HealthRows.track("a1", "One", album: "Alpha", albumId: "ax")
        return SplitAlbum(title: "Alpha", artist: "Artist", parts: [AlbumPart(albumId: "ax", songs: [track])],
                          differences: [AlbumDifferenceValues(kind: .other, values: [])] + extra)
    }

    @Test func aFolderRulePutsTheFolderLineWhereOtherWasTheOnlyDifference() {
        let album = other()
        let usual = album.summary
        #expect(usual == "Something else in the tags differs, often a release date or an album id on only some songs.")
        #expect(album.summary(rule: .folder) == splitFolderLine)
        #expect(album.summary(rule: .folderOnly) == splitFolderLine)
        // Twins: another rule, no rule, or another difference beside Other.
        #expect(album.summary(rule: .tags) == usual)
        #expect(album.summary(rule: .unknown) == usual)
        #expect(album.summary(rule: nil) == usual)
        let two = other([AlbumDifferenceValues(kind: .year, values: ["1998", "1999"])])
        #expect(two.summary(rule: .folder) == two.summary)
    }

    @Test func theRowsFolderLineShowsOnlyForAnAlbumWithASongOnTheServer() {
        let health = PhoneHealth(report: HealthReport(checked: 1, splitAlbums: [other()]))
        func detail(_ ids: [String: String]) -> String? {
            if case .some(.heading(_, let detail)) = health.lines(.splitAlbums, rule: .folder, serverIds: ids).first { detail } else { nil }
        }
        #expect(detail(["a1": "sa1"]) == splitFolderLine)
        #expect(detail([:]) == other().summary)
    }
}
