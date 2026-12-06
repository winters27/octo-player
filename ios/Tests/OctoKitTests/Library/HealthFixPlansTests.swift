import Foundation
import Testing
@testable import OctoKit

/// Library health's fixes planned from the phone's report: what shows for which server, and the
/// steps each fix sends, by the server's own ids.
@Suite struct HealthFixPlansTests {
    typealias R = HealthRows
    let server = HealthRows.server
    let all = ["remove", "restore", "retag", "undo", "joinAlbum", "lookup", "cover", "upgrade"]

    private func actions(_ names: [String], admin: Bool = true, dryRun: Bool = false) -> FileActions {
        FileActions(enabled: true, allowed: true, dryRun: dryRun, actions: names, admin: admin)
    }

    /// Holocene twice on the server: a FLAC on Bon Iver with no genre, and an MP3 on a single of
    /// its own.
    private func twice(source: String = HealthRows.server) -> PhoneHealth {
        let tracks = [R.track("t1", "Holocene", album: "Bon Iver"), R.track("t2", "Holocene", album: "Holocene")]
        let copies = [
            R.copy("flac", "Holocene", merged: "t1", source: source, album: "Bon Iver", genre: ""),
            R.copy("mp3", "Holocene", merged: "t2", source: source, mime: "audio/mpeg", bitrate: 320, depth: nil, album: "Holocene",
                   genre: "Folk"),
        ]
        return phoneHealth(tracks, albums: [], copies: copies)
    }

    @Test func aServerWithEveryActionOffersEveryFix() {
        let offers = healthOffers(actions(all))
        #expect(offers == HealthOffers(fixDuplicates: true, edit: true, join: true, lookUp: true, covers: true, upgrade: true,
                                       restore: true, remove: true))
        for check in HealthCheck.allCases { #expect(offers.fixesAll(check), "\(check)") }
        #expect(offers.looksUp(.noYear))
        #expect(offers.looksUp(.noTrackNumber))
        #expect(!offers.looksUp(.noCover))
        #expect(!offers.looksUp(.duplicates))
    }

    @Test func noServerANonAdminOrARehearsalOffersNothingToChange() {
        #expect(healthOffers(nil) == HealthOffers())
        #expect(healthOffers(actions(all, admin: false)) == HealthOffers(upgrade: true))
        #expect(healthOffers(actions(all, dryRun: true)) == HealthOffers())
    }

    @Test func anOlderServerThatOnlyRemovesOffersDuplicatesWithoutTheirFills() {
        let offers = healthOffers(actions(["remove"]))
        #expect(offers.fixDuplicates)
        #expect(offers.remove)
        #expect(!offers.edit)
        #expect(!offers.restore)
        #expect(!offers.fixesAll(.noYear))
        #expect(!offers.fixesAll(.splitAlbums))
        // A look-up is only offered when what it finds can be written.
        #expect(!healthOffers(actions(["lookup"])).lookUp)
    }

    @Test func aSetOfCopiesKeepsTheBestFillsItAndRemovesTheOtherOnTheServer() throws {
        let health = twice()
        let plan = try #require(health.duplicatePlan(0, source: server))
        #expect(plan.keep.nativeId == "flac")
        #expect(plan.remove.map(\.nativeId) == ["mp3"])
        #expect(plan.fills == [TagChange("genre", now: nil, value: "Folk", from: "mp3")])
        #expect(plan.serverSteps(plan.fills, edit: true)
            == [.retag(id: "flac", title: "Holocene", tags: ["genre": "Folk"]), .remove(id: "mp3", title: "Holocene", copy: true)])
        // A server that cannot write tags only removes.
        #expect(plan.serverSteps(plan.fills, edit: false) == [.remove(id: "mp3", title: "Holocene", copy: true)])
        let everything = health.fixAllDuplicates(source: server, edit: true)
        #expect(everything.count == 1)
        #expect(everything.first?.1 == plan.serverSteps(plan.fills, edit: true))
    }

    @Test func keepingAnotherCopyRemovesTheBestAndAPickedValueIsWritten() throws {
        let health = twice()
        let mp3 = try #require(health.copyIn(0, trackId: "t2"))
        let plan = try #require(health.duplicatePlan(0, source: server, keep: mp3))
        #expect(plan.keep.nativeId == "mp3")
        #expect(plan.remove.map(\.nativeId) == ["flac"])
        // The albums disagree; picking the FLAC's album writes it.
        let album = try #require(plan.differs.first { $0.tag == "album" })
        #expect(album.value(of: "mp3") == "Holocene")
        #expect(album.value(of: "flac") == "Bon Iver")
        #expect(plan.picked(["album": "flac"]) == [TagChange("album", now: "Holocene", value: "Bon Iver", from: "flac")])
        // Picking the kept copy's own value changes nothing.
        #expect(plan.picked(["album": "mp3"]).isEmpty)
    }

    @Test func copiesOnAnotherSourceGetNoFix() {
        let health = twice(source: "server:other")
        #expect(health.report.duplicates.count == 1)
        #expect(health.duplicatePlan(0, source: server) == nil)
        #expect(health.duplicatePlan(0, source: nil) == nil)
        #expect(health.fixAllDuplicates(source: server, edit: true).isEmpty)
    }

    @Test func aSplitAlbumJoinsOntoItsLargestPartLedBySongTheServerHas() throws {
        let tracks = [
            R.track("a", "One", album: "It Was Fun", albumId: "x"),
            R.track("b", "Two", album: "It Was Fun", albumId: "x"),
            R.track("c", "Three", album: "It Was Fun", albumId: "y"),
        ]
        let health = phoneHealth(tracks, albums: [], copies: [])
        let ids = ["a": "na", "b": "nb", "c": "nc"]
        let (join, steps) = try #require(health.joinPlan(0, serverIds: ids))
        #expect(join.words == "Moves 1 song onto It Was Fun, the part with 2 songs.")
        #expect(steps == [.joinAlbum(id: "nc", title: "Three", like: "na")])
        // A lead the server does not have gives way to the next song.
        var withoutA = ids
        withoutA["a"] = nil
        #expect(health.joinPlan(0, serverIds: withoutA)?.1 == [.joinAlbum(id: "nc", title: "Three", like: "nb")])
        // Nothing to move on the server: no join.
        var withoutC = ids
        withoutC["c"] = nil
        #expect(health.joinPlan(0, serverIds: withoutC) == nil)
        #expect(health.joinAll(serverIds: ids) == steps)
        #expect(health.fixAllPreview(.splitAlbums, offers: healthOffers(actions(["joinAlbum"])), source: server, serverIds: ids).count == 1)
    }

    @Test func anAlbumFiledUnderEachOfItsArtistsJoinsOntoTheLargerPart() throws {
        let title = "$ome $exy $ongs 4 U"
        let tracks = [
            R.track("p1", "CELIBACY", artist: "PARTYNEXTDOOR", album: title, albumId: "pnd"),
            R.track("p2", "CN TOWER", artist: "PARTYNEXTDOOR", album: title, albumId: "pnd"),
            R.track("p3", "NOKIA", artist: "Drake", album: title, albumId: "pnd"),
            R.track("d1", "GIMME A HUG", artist: "Drake", album: title, albumId: "drake", year: nil),
        ]
        let health = phoneHealth(tracks, albums: [], copies: [])
        let ids = ["p1": "np1", "p2": "np2", "p3": "np3", "d1": "nd1"]
        let (join, steps) = try #require(health.joinPlan(0, serverIds: ids))
        #expect(health.report.splitAlbums.first?.reasons.first?.words
            == "One album filed under two artists: the part by PARTYNEXTDOOR has NOKIA by Drake.")
        #expect(steps == [.joinAlbum(id: "nd1", title: "GIMME A HUG", like: "np1")])
        #expect(join.words == "Moves 1 song onto \(title), the part with 3 songs. Their album artist becomes PARTYNEXTDOOR.")
    }

    @Test func aSourcesReleaseGroupTiesPartsByDifferentArtists() {
        let tracks = [
            R.track("z1", "Time", artist: "Hans Zimmer", album: "Inception", albumId: "zimmer"),
            R.track("b1", "Old Souls", artist: "Lorne Balfe", album: "Inception", albumId: "balfe"),
        ]
        let group = "5b5f2a1e-1111-4111-8111-111111111111"
        let copies = [R.copy("z", "Time", merged: "z1", album: "Inception", releaseGroup: group),
                      R.copy("b", "Old Souls", merged: "b1", album: "Inception", releaseGroup: group)]
        #expect(phoneHealth(tracks, albums: [], copies: []).report.splitAlbums.isEmpty)
        #expect(phoneHealth(tracks, albums: [], copies: copies).report.splitAlbums.first?.reasons.first?.basis == .sameReleaseGroup)
    }

    @Test func aMissingYearIsFilledFromItsAlbumAndACoverLookedFor() {
        let tracks = [
            R.track("a", "One", albumId: "x"),
            R.track("b", "Two", albumId: "x", year: nil, artwork: nil),
            R.track("c", "Three", albumId: "x"),
            // Alone on its album, with nothing to take a year from.
            R.track("d", "Four", album: "Single", albumId: "s", year: nil),
        ]
        let health = phoneHealth(tracks, albums: [], copies: [])
        let ids = ["a": "na", "b": "nb", "c": "nc", "d": "nd"]
        #expect(health.fillSteps(.noYear, serverIds: ids) == [.retag(id: "nb", title: "Two", tags: ["year": "2020"])])
        // A song the server does not have is left alone.
        var withoutB = ids
        withoutB["b"] = nil
        #expect(health.fillSteps(.noYear, serverIds: withoutB).isEmpty)
        #expect(health.coverSteps(serverIds: ids) == [.addCover(id: "nb", title: "Two")])
        let preview = health.fixAllPreview(.noYear, offers: healthOffers(actions(["retag", "undo"])), source: server, serverIds: ids)
        #expect(preview.count == 1)
        #expect(preview.lines.map { "\($0.0)|\($0.1 ?? "")" } == ["Two|Year: 2020"])
        // Not offered at all: nothing planned.
        #expect(health.fixAllPreview(.noYear, offers: healthOffers(actions(["remove"])), source: server, serverIds: ids).count == 0)
    }

    @Test func fixAllForDuplicatesPreviewsEachSet() {
        let preview = twice().fixAllPreview(.duplicates, offers: healthOffers(actions(["remove", "retag", "undo"])), source: server,
                                            serverIds: [:])
        #expect(preview.count == 1)
        #expect(preview.lines.map { "\($0.0)|\($0.1 ?? "")" }
            == ["Keeps Holocene (FLAC, 16-bit, 44.1 kHz)|Removes Holocene (MP3, 320 kbps). Fills in Genre: Folk."])
        #expect(preview.steps == [.retag(id: "flac", title: "Holocene", tags: ["genre": "Folk"]), .remove(id: "mp3", title: "Holocene", copy: true)])
    }

    @Test func aBulkLookUpTakesAtMostABatchOfSongsTheServerHas() {
        let songs = (1...30).map { R.track("t\($0)", "Song \($0)") }
        var ids: [String: String] = [:]
        for song in songs.dropFirst() { ids[song.id] = "n\(song.id)" }
        let batch = lookupBatch(songs, serverIds: ids)
        #expect(batch.count == lookupBatchSize)
        #expect(batch.first.map { "\($0.0.id)|\($0.1)" } == "t2|nt2")
        #expect(retagStep("n1", title: "One", changes: []) == nil)
        #expect(retagStep("n1", title: "One", changes: [TagChange("track", now: nil, value: "3"), TagChange("year", now: "1997", value: "1998")])
            == .retag(id: "n1", title: "One", tags: ["track": "3", "year": "1998"]))
    }

    @Test func theServerIdsAndDeleteStepsAreTheCopiesThere() {
        let copies = [R.copy("b", "Song", merged: "t1"), R.copy("a", "Song", merged: "t1"), R.copy("c", "Other", merged: "t2", source: "device")]
        #expect(serverSongIds(copies, sourceId: server) == ["t1": "a"])
        #expect(serverSongIds(copies, sourceId: nil).isEmpty)
        #expect(deleteSteps(["t1", "t1", "t2"], copies: copies, sourceId: server)
            == [.remove(id: "a", title: "Song"), .remove(id: "b", title: "Song")])
        #expect(listsLibraryActions(["octoLibraryActions:2"]))
        #expect(!listsLibraryActions(["octoTopSongs"]))
        #expect(canRunAll(actions(["remove", "restore"]), [.restore(id: "a", title: "A")]))
        #expect(!canRunAll(actions(["remove"]), [.restore(id: "a", title: "A")]))
        #expect(!canRunAll(nil, [.remove(id: "a", title: "A")]))
    }

    /// Fails without the change: the waiting page never showed on a signed-in Octo server, since the
    /// rows were told from an answer that had not come, so the by-hand advice came first.
    @Test func aPendingReadWithServerRowsShowsThePendingPageAndOthersDoNot() {
        #expect(checkPageStage(hasServer: true, read: .notRead, waited: false) == .pending)
        // Answered, failed, or waited for as long as it may: the settled page.
        #expect(checkPageStage(hasServer: true, read: .notOcto, waited: false) == .settled)
        #expect(checkPageStage(hasServer: true, read: .failed, waited: false) == .settled)
        #expect(checkPageStage(hasServer: true, read: .notRead, waited: true) == .settled)
        // A library of this phone's own songs never waits for a server.
        #expect(checkPageStage(hasServer: false, read: .notRead, waited: false) == .settled)
    }

    /// Fails without the change: with the read answered the page must be the fixable one, with its
    /// buttons and the fix's own words, not the pending page nor a refusal. A read still out, with
    /// the same server rows, is the pending page.
    @Test func aReadAnsweredWithActionsGivesTheFixablePageAndAPendingOneThePendingPage() {
        let actions = FileActions(enabled: true, allowed: true, dryRun: false, actions: ["remove", "retag", "joinAlbum"], admin: true)
        let read = ActionsRead.read(actions)
        #expect(checkPageStage(hasServer: true, read: .notRead, waited: false) == .pending)
        #expect(checkPageStage(hasServer: true, read: read, waited: false) == .settled)
        #expect(healthRefusal(.duplicates, read: read) == nil)
        #expect(healthOffers(actions).fixDuplicates)
        let words = checkWords(check: .duplicates, refusal: nil, rule: nil, fixable: true, mixed: false, count: 2)
        #expect(words.primary == "\(HealthCheck.duplicates.meaning) \(HealthCheck.duplicates.fixMeaning(count: 2))")
        #expect(words.hand == nil)
    }

    @Test func personalEditsUnlocksHealthWithoutGlobalDeleteAndFiltersNonPersonalUnits() throws {
        let member = FileActions(enabled: true, allowed: true, dryRun: false, actions: all, admin: false, adminKnown: false, upgrade: .on, personalEdits: true)
        #expect(!member.canRemove)
        #expect(member.canRemoveDuplicates)
        #expect(member.personalOnly)
        #expect(member.canRun(.remove(id: "a", title: "A", copy: true)))
        for check in HealthCheck.allCases {
            #expect(healthRefusal(check, read: .read(member)) == nil, "\(check)")
        }
        #expect(healthOffers(member).fixDuplicates)
        #expect(healthOffers(member).join)

        // Two duplicate sets: one all-personal, one mixed.
        let tracks = [
            R.track("p1", "Own", album: "OwnA"), R.track("p2", "Own", album: "OwnB"),
            R.track("m1", "Mixed", album: "MixA"), R.track("m2", "Mixed", album: "MixB"),
        ]
        var p1 = R.copy("pf", "Own", merged: "p1", source: server, album: "OwnA"); p1.personal = true
        var p2 = R.copy("pm", "Own", merged: "p2", source: server, mime: "audio/mpeg", bitrate: 320, depth: nil, album: "OwnB"); p2.personal = true
        var m1 = R.copy("mf", "Mixed", merged: "m1", source: server, album: "MixA"); m1.personal = true
        var m2 = R.copy("mm", "Mixed", merged: "m2", source: server, mime: "audio/mpeg", bitrate: 320, depth: nil, album: "MixB"); m2.personal = false
        let health = phoneHealth(tracks, albums: [], copies: [p1, p2, m1, m2])
        let allIds = serverSongIds(health.copies, sourceId: server)
        let personalIds = serverSongIds(health.copies, sourceId: server, personalOnly: true)
        #expect(allIds.count == 4)
        #expect(personalIds.count == 3)

        let preview = health.fixAllPreview(.duplicates, offers: healthOffers(member), source: server, serverIds: personalIds, personalOnly: true)
        #expect(preview.count == 1)
        let counts = health.personalFixCounts(.duplicates, source: server, serverIds: allIds)
        #expect(counts.personal == 1)
        #expect(counts.shared == 1)

        // Split albums: one all-personal, one mixed (personal + shared), plus shared-only noYear and noLength.
        let splitTracks = [
            R.track("sp1", "One", album: "Mine", albumId: "a1"),
            R.track("sp2", "Two", album: "Mine", albumId: "a2"),
            R.track("sm1", "Three", album: "Half", albumId: "b1"),
            R.track("sm2", "Four", album: "Half", albumId: "b2"),
            R.track("sy1", "SharedYear", album: "Other", albumId: "c1", year: nil),
            R.track("sl1", "NoDur", album: "Other", albumId: "c1", seconds: 0),
        ]
        var csp1 = R.copy("nsp1", "One", merged: "sp1", source: server, album: "Mine"); csp1.personal = true
        var csp2 = R.copy("nsp2", "Two", merged: "sp2", source: server, album: "Mine"); csp2.personal = true
        var csm1 = R.copy("nsm1", "Three", merged: "sm1", source: server, album: "Half"); csm1.personal = true
        var csm2 = R.copy("nsm2", "Four", merged: "sm2", source: server, album: "Half"); csm2.personal = false
        var csy1 = R.copy("nsy1", "SharedYear", merged: "sy1", source: server, album: "Other"); csy1.personal = false
        var csl1 = R.copy("nsl1", "NoDur", merged: "sl1", source: server, album: "Other"); csl1.personal = false
        let splitHealth = phoneHealth(splitTracks, albums: [], copies: [csp1, csp2, csm1, csm2, csy1, csl1])
        let sAll = serverSongIds(splitHealth.copies, sourceId: server)
        let sPersonal = serverSongIds(splitHealth.copies, sourceId: server, personalOnly: true)
        let sNonPersonal = nonPersonalServerTrackIds(splitHealth.copies, sourceId: server)

        let splitCounts = splitHealth.personalFixCounts(.splitAlbums, source: server, serverIds: sAll,
                                                        personalIds: sPersonal, nonPersonalIds: sNonPersonal)
        #expect(splitCounts.personal == 1)
        #expect(splitCounts.shared == 1)
        let splitPreview = splitHealth.fixAllPreview(.splitAlbums, offers: healthOffers(member), source: server,
                                                     serverIds: sPersonal, personalOnly: true, nonPersonalIds: sNonPersonal)
        #expect(splitPreview.count == 1)
        #expect(splitHealth.joinPlan(0, serverIds: sPersonal, source: nil, personalOnly: true) == nil)

        // Shared-only missing year triggers OwnerOnly fallback (0 personal, 1 shared); noLength is exempt.
        let yearCounts = splitHealth.personalFixCounts(.noYear, source: server, serverIds: sAll,
                                                       personalIds: sPersonal, nonPersonalIds: sNonPersonal)
        #expect(yearCounts.personal == 0)
        #expect(yearCounts.shared == 1)
        let lenCounts = splitHealth.personalFixCounts(.noLength, source: server, serverIds: sAll,
                                                      personalIds: sPersonal, nonPersonalIds: sNonPersonal)
        #expect(lenCounts.personal == 1)
        #expect(lenCounts.shared == 0)

        // Parameterized listener refusals.
        let notListed = FileActions(enabled: true, allowed: false, dryRun: false, actions: all, admin: false, personalEdits: true)
        #expect(healthRefusal(.duplicates, read: .read(notListed)) == .notListedListener)
        #expect(whoCanFix(.duplicates, .notListedListener) == "Your server's owner can add you to the library actions allowed list to fix these copies here.")
        let noDelete = FileActions(enabled: true, allowed: true, dryRun: false, actions: ["retag"], admin: false, personalEdits: true)
        #expect(healthRefusal(.duplicates, read: .read(noDelete)) == .actionOffListener)
        #expect(whoCanFix(.duplicates, .actionOffListener) == "Your server's owner has not turned on Delete here.")
        #expect(whoCanFix(.noLength, .actionOffListener) == "Your server's owner has not turned on Better quality here.")
    }
}
