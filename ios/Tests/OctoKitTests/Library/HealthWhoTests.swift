import Foundation
import Testing
@testable import OctoKit

/// Who can fix what Library health found, in the refusal order, and the words that say so.
@Suite struct HealthWhoTests {
    /// An Octo server's answer: everything on by default, with the actions a full admin has.
    private func actions(enabled: Bool = true, allowed: Bool = true, dryRun: Bool = false, remove: Bool = true,
                         admin: Bool = true, adminKnown: Bool = true, caller: CallerKind = .named,
                         upgrade: UpgradeState? = .on, sources: String = "Soulseek", without: Set<String> = []) -> FileActions {
        var names = ["restore", "retag", "undo", "joinAlbum", "lookup", "cover"]
        if remove { names.append("remove") }
        if upgrade == .on { names.append("upgrade") }
        return FileActions(enabled: enabled, allowed: allowed, dryRun: dryRun, actions: names.filter { !without.contains($0) },
                           admin: admin, adminKnown: adminKnown, caller: caller, upgrade: upgrade, upgradeSources: sources)
    }

    // MARK: The order

    // Fails without the change: there is no refusal to ask for. The twin is the admin with everything on.
    @Test func anAdminWithEverythingOnIsRefusedNothing() {
        for check in HealthCheck.allCases { #expect(healthRefusal(check, actions()) == nil, "\(check)") }
    }

    @Test func theReadComesFirstThenTheUsernameThenOwnerOnly() {
        #expect(healthRefusal(.duplicates, read: .notOcto) == nil)
        #expect(healthRefusal(.duplicates, read: .notRead) == .unknown)
        #expect(healthRefusal(.noLength, read: .failed) == .unknown)
        #expect(healthRefusal(.duplicates, read: .read(actions())) == nil)
        // 0b beats everything after it, for NoLength too.
        #expect(healthRefusal(.duplicates, actions(admin: false, caller: .unnamed)) == .noUsername)
        #expect(healthRefusal(.noLength, actions(admin: false, caller: .unnamed)) == .noUsername)
        // 1 and 2.
        #expect(healthRefusal(.duplicates, actions(admin: false)) == .ownerOnly)
        #expect(healthRefusal(.noYear, actions(admin: false, adminKnown: false)) == .unknown)
        // NoLength skips 1 and 2: a listener can fix it, an unknown admin too.
        #expect(healthRefusal(.noLength, actions(admin: false)) == nil)
        #expect(healthRefusal(.noLength, actions(admin: false, adminKnown: false)) == nil)
    }

    // MARK: An admin

    @Test func anAdminIsToldEveryBlockerThatIsOn() {
        #expect(healthRefusal(.noYear, actions(enabled: false)) == .adminBlockers(AdminBlockers(off: true)))
        #expect(healthRefusal(.noYear, actions(allowed: false)) == .adminBlockers(AdminBlockers(notListed: true)))
        #expect(healthRefusal(.noYear, actions(dryRun: true)) == .adminBlockers(AdminBlockers(rehearsal: true)))
        // Delete off is the copies check's own blocker, and joins Library actions off as one.
        #expect(healthRefusal(.duplicates, actions(remove: false)) == .adminBlockers(AdminBlockers(action: .delete)))
        #expect(healthRefusal(.duplicates, actions(enabled: false, remove: false))
            == .adminBlockers(AdminBlockers(off: true, action: .delete)))
        #expect(healthRefusal(.noLength, actions(upgrade: .off)) == .adminBlockers(AdminBlockers(action: .betterQuality)))
        // Twin: Delete off means nothing to a check that never removes.
        #expect(healthRefusal(.noYear, actions(remove: false)) == nil)
    }

    @Test func theBlockersReadAsOneSentenceInOrder() {
        func said(_ check: HealthCheck, _ blockers: AdminBlockers) -> String { whoCanFix(check, .adminBlockers(blockers)) }
        #expect(said(.noYear, AdminBlockers(off: true))
            == "To fill these tags in here, open Library actions on Octo's dashboard and turn library actions on.")
        #expect(said(.noYear, AdminBlockers(off: true, rehearsal: true))
            == "To fill these tags in here, open Library actions on Octo's dashboard and turn library actions on and turn rehearsal off.")
        #expect(said(.duplicates, AdminBlockers(off: true, action: .delete, notListed: true, rehearsal: true))
            == "To fix these copies here, open Library actions on Octo's dashboard and turn library actions and the Delete action on, "
            + "add yourself to the allowed list and turn rehearsal off.")
        #expect(said(.noLength, AdminBlockers(off: true, action: .betterQuality))
            == "To find better copies of these songs here, open Library actions on Octo's dashboard and turn library actions and the Better quality action on.")
        #expect(said(.noLength, AdminBlockers(action: .betterQuality))
            == "To find better copies of these songs here, open Library actions on Octo's dashboard and turn on the Better quality action.")
        #expect(said(.duplicates, AdminBlockers(action: .delete))
            == "To fix these copies here, open Library actions on Octo's dashboard and turn on the Delete action.")
        #expect(said(.splitAlbums, AdminBlockers(notListed: true))
            == "To join these albums here, open Library actions on Octo's dashboard and add yourself to the allowed list.")
    }

    @Test func anAdminIsToldWhenNoSettingHelps() {
        #expect(healthRefusal(.noCover, actions(without: ["cover"])) == .cannotCovers)
        #expect(healthRefusal(.noYear, actions(without: ["retag"])) == .cannotTags)
        #expect(healthRefusal(.noYear, actions(without: ["undo"])) == .cannotTags)
        #expect(healthRefusal(.splitAlbums, actions(without: ["joinAlbum"])) == .cannotTags)
        #expect(healthRefusal(.noTrackNumber, actions(without: ["lookup"])) == .cannotTags)
        // Twins: the action there.
        #expect(healthRefusal(.noCover, actions()) == nil)
        #expect(healthRefusal(.noTrackNumber, actions()) == nil)
    }

    @Test func noSourceIsAnAdminsBlockersFirstThenTheSourcesNeeded() {
        #expect(healthRefusal(.noLength, actions(upgrade: .noSource, sources: "Soulseek or Lidarr"))
            == .noSource(sources: "Soulseek or Lidarr"))
        #expect(healthRefusal(.noLength, actions(dryRun: true, upgrade: .noSource)) == .adminBlockers(AdminBlockers(rehearsal: true)))
        #expect(whoCanFix(.noLength, .noSource(sources: "Soulseek or Lidarr"))
            == "Finding a higher quality copy needs Soulseek or Lidarr set up on this server.")
        #expect(whoCanFix(.noLength, .noSource(sources: "")) == "Finding a higher quality copy needs a download source set up on this server.")
    }

    // MARK: A listener

    @Test func aListenerIsToldWhatStopsBetterQualityForThem() {
        #expect(healthRefusal(.noLength, actions(enabled: false, admin: false, upgrade: .off)) == .offListener)
        #expect(healthRefusal(.noLength, actions(allowed: false, admin: false)) == .notListedListener)
        #expect(healthRefusal(.noLength, actions(dryRun: true, admin: false)) == .rehearsalListener)
        #expect(healthRefusal(.noLength, actions(admin: false, upgrade: .off)) == .actionOffListener)
        #expect(healthRefusal(.noLength, actions(admin: false, upgrade: .noSource, sources: "Lidarr")) == .noSourceListener(sources: "Lidarr"))
        // Twin: on, and nothing stands in the way.
        #expect(healthRefusal(.noLength, actions(admin: false)) == nil)
    }

    @Test func aServerThatNeverSaidUpgradeIsReadFromItsActions() {
        let on = FileActions(enabled: true, allowed: true, dryRun: false, actions: ["upgrade"], admin: true)
        #expect(on.upgradeState == .on)
        #expect(healthRefusal(.noLength, on) == nil)
        let silent = FileActions(enabled: true, allowed: true, dryRun: false, actions: [], admin: true)
        #expect(silent.upgradeState == nil)
        // Cannot say why: only where to go.
        #expect(healthRefusal(.noLength, silent) == .unknown)
        #expect(healthRefusal(.noLength, FileActions(enabled: true, allowed: true, dryRun: false, actions: [], admin: false)) == .unknown)
    }

    // MARK: The sentences

    @Test func everyRefusalSaysItsSentenceFromTheTable() {
        #expect(whoCanFix(.duplicates, .ownerOnly)
            == "Only your server's owner can fix these copies, from Library health in the Octo app or on Octo's dashboard.")
        #expect(whoCanFix(.splitAlbums, .unknown) == "Your server's owner can join these albums from Library health on Octo's dashboard.")
        #expect(whoCanFix(.noYear, .noUsername) == "Sign in with your username to fix these here.")
        #expect(whoCanFix(.noYear, .offListener)
            == "Library actions are off on this server, so nothing can be fixed from here. "
            + "Your server's owner can turn them on under Library actions on Octo's dashboard.")
        #expect(whoCanFix(.noCover, .cannotCovers) == "This server cannot look covers up.")
        #expect(whoCanFix(.noYear, .cannotTags) == "This server cannot change these tags.")
        #expect(whoCanFix(.duplicates, .cannotRemove) == "This server cannot remove songs.")
        #expect(whoCanFix(.noLength, .noSourceListener(sources: "Soulseek")) == "Your server's owner has not set up Soulseek here.")
        #expect(whoCanFix(.noLength, .noSourceListener(sources: "")) == "Your server's owner has not set up a download source here.")
        #expect(whoCanFix(.noLength, .notListedListener)
            == "Your server's owner can add you to the library actions allowed list to find better copies of these songs here.")
        #expect(whoCanFix(.noLength, .rehearsalListener)
            == "Library actions are in rehearsal mode on this server, so your server's owner has paused fixes for now.")
        #expect(whoCanFix(.noLength, .actionOffListener) == "Your server's owner has not turned on Better quality here.")
    }

    @Test func everyCheckHasItsVerb() {
        let verbs = Dictionary(uniqueKeysWithValues: HealthCheck.allCases.map { ($0, $0.verb) })
        #expect(verbs[.duplicates] == "fix these copies")
        #expect(verbs[.splitAlbums] == "join these albums")
        #expect(verbs[.noTrackNumber] == "look these songs up")
        #expect(verbs[.noAlbumArtist] == "fill these tags in")
        #expect(verbs[.noYear] == "fill these tags in")
        #expect(verbs[.noGenre] == "fill these tags in")
        #expect(verbs[.noCover] == "find these covers")
        #expect(verbs[.noLength] == "find better copies of these songs")
    }

    @Test func aMixedPageSaysWhoseSongsTheSentenceSpeaksOfAndLowersItsFirstLetter() {
        #expect(whoCanFix(.noYear, .noUsername, mixed: true) == "Songs on your Octo server: sign in with your username to fix these here.")
        #expect(whoCanFix(.duplicates, .ownerOnly, mixed: true)
            == "Songs on your Octo server: only your server's owner can fix these copies, from Library health in the Octo app or on Octo's dashboard.")
        #expect(whoCanFix(.noYear, .adminBlockers(AdminBlockers(rehearsal: true)), mixed: true)
            == "Songs on your Octo server: to fill these tags in here, open Library actions on Octo's dashboard and turn rehearsal off.")
        // Twin: not mixed, no prefix.
        #expect(whoCanFix(.noYear, .noUsername, mixed: false) == "Sign in with your username to fix these here.")
    }

    // MARK: The page's words

    @Test func aRefusedCheckSaysWhatItMeansWhoCanFixItAndTheHandEditApart() {
        let words = checkWords(check: .noYear, refusal: .ownerOnly, rule: nil, fixable: false, mixed: false)
        #expect(words.primary == "\(HealthCheck.noYear.meaning) Only your server's owner can fill these tags in, "
            + "from Library health in the Octo app or on Octo's dashboard.")
        #expect(words.hand == "By hand: Add the missing tag with a tag editor, then let the server rescan.")
    }

    @Test func theHandLineForSplitAlbumsFollowsTheServersRule() {
        func hand(_ rule: AlbumRule?) -> String? {
            checkWords(check: .splitAlbums, refusal: .ownerOnly, rule: rule, fixable: false, mixed: false).hand
        }
        #expect(hand(.tags) == "By hand: Give every song of the album the same album title, album artist, year and MusicBrainz release id "
            + "with a tag editor, then let the server rescan.")
        let folder = "By hand: Put the album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."
        #expect(hand(.folder) == folder)
        #expect(hand(.unknown) == folder)
        // No rule read: the check's own advice.
        #expect(hand(nil) == "By hand: \(HealthCheck.splitAlbums.advice)")
        #expect(hand(.folderOnly) == "By hand: Put the album's songs in one folder, then let the server rescan.")
    }

    @Test func aFixableCheckKeepsTodaysWordsAndHasNoHandLine() {
        let words = checkWords(check: .noCover, refusal: nil, rule: nil, fixable: true, mixed: false)
        #expect(words == CheckWords(primary: "\(HealthCheck.noCover.meaning) \(HealthCheck.noCover.fixMeaning(count: 2))"))
        #expect(words.hand == nil)
    }

    @Test func aCheckWithNoSongOnTheServerKeepsTodaysAdviceEvenForSplitAlbums() {
        let words = checkWords(check: .splitAlbums, refusal: nil, rule: nil, fixable: false, mixed: false)
        #expect(words.primary == "\(HealthCheck.splitAlbums.meaning) \(HealthCheck.splitAlbums.advice)")
        #expect(words.hand == nil)
        // The same check with a rule read says it by the rule.
        let ruled = checkWords(check: .splitAlbums, refusal: nil, rule: .folderOnly, fixable: false, mixed: false)
        #expect(ruled.primary == "\(HealthCheck.splitAlbums.meaning) Put the album's songs in one folder, then let the server rescan.")
    }

    // MARK: The wait, the offers, the Octo server

    @Test func aReadStillToComeIsNothingUntilTheWaitIsOverThenFailed() {
        #expect(settleRead(.notRead, waited: false) == nil)
        #expect(settleRead(.notRead, waited: true) == .failed)
        #expect(settleRead(.notOcto, waited: false) == .notOcto)
        #expect(settleRead(.failed, waited: false) == .failed)
        #expect(settleRead(.read(actions()), waited: false) == .read(actions()))
    }

    @Test func aRefusalOffersNothingAndNoRefusalOffersWhatTheServerAllows() {
        let all = actions()
        #expect(healthOffers(all, refusal: .ownerOnly) == HealthOffers())
        #expect(healthOffers(all, refusal: nil) == healthOffers(all))
        #expect(healthOffers(all, refusal: nil).fixesAll(.duplicates))
        #expect(!healthOffers(all, refusal: .unknown).fixesAll(.duplicates))
    }

    @Test func everyOctoServerIsReadNotOnlyOnesListingLibraryActions() {
        #expect(listsOctoAcquisitions(["octoAcquisitions:1", "songLyrics:1"]))
        #expect(listsOctoAcquisitions(["octoAcquisitions"]))
        #expect(!listsOctoAcquisitions(["songLyrics:1", "formPost:1"]))
        #expect(!listsOctoAcquisitions(["octoAcquisitionsX:1"]))
    }

    @Test func serverRowsCountTheSongsOfACheckTheSignedInServerHas() {
        let tracks = [HealthRows.track("a", "A", album: "X", albumId: "x"), HealthRows.track("b", "B", album: "X", albumId: "x"),
                      HealthRows.track("c", "C", album: "X", albumId: "y")]
        let health = phoneHealth(tracks, albums: [], copies: [])
        let none = health.serverRows(.splitAlbums, serverIds: [:])
        #expect(none == ServerRows(onServer: 0, total: 3))
        #expect(!none.hasServer)
        let some = health.serverRows(.splitAlbums, serverIds: ["a": "na"])
        #expect(some.hasServer && some.mixed)
        let all = health.serverRows(.splitAlbums, serverIds: ["a": "na", "b": "nb", "c": "nc"])
        #expect(all.hasServer && !all.mixed)
    }
}
