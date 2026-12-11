import Foundation
import Testing
@testable import OctoKit

/// The pure rules the app draws from the server's Outside music mode, each under every mode.
@Suite struct OutsideMusicRulesTests {
    private let saving: [OutsideMusic] = [.streamAndSave, .unreported]
    private let showing: [OutsideMusic] = [.streamOnly, .streamAndSave, .unreported]

    @Test func libraryOnlyHoldsWhileTheServerHasSongsFoundOnlineOff() {
        #expect(effectiveLibraryOnly(false, mode: .off))
        #expect(effectiveLibraryOnly(true, mode: .off))
        for mode in showing {
            #expect(!effectiveLibraryOnly(false, mode: mode))
            #expect(effectiveLibraryOnly(true, mode: mode))
        }
        var prefs = PlayerPrefs()
        #expect(prefs.libraryOnly(.off))
        #expect(!prefs.libraryOnly(.streamOnly))
        #expect(prefs.radioTuning(.off).discoveryPercent == 0)
        #expect(prefs.radioTuning(.streamOnly).discoveryPercent == prefs.radioDiscoveryPercent)
        prefs.libraryOnlyChoice = true
        #expect(prefs.libraryOnly(.streamAndSave))
    }

    @Test func libraryOnlyChoiceKeepsItsStoredName() throws {
        let read = try JSONDecoder().decode(PlayerPrefs.self, from: Data(#"{"libraryOnly": true}"#.utf8))
        #expect(read.libraryOnlyChoice)
        let written = try JSONSerialization.jsonObject(with: JSONEncoder().encode(read)) as? [String: Any]
        #expect(written?["libraryOnly"] as? Bool == true)
        #expect(written?["libraryOnlyChoice"] == nil)
    }

    @Test func songsFoundOnlineLeaveTheQueueOnlyWhenTheServerHasThemOff() {
        let queue = ["s:1", "find:a", "s:2", "find:b"]
        let off = queueAfterMode(queue, mode: .off) { isFind($0) }
        #expect(off.kept == ["s:1", "s:2"])
        #expect(off.left == ["find:a", "find:b"])
        #expect(off.dropped == 2)
        #expect(off.notice == "Songs found online are off on this server, so 2 songs left the queue.")
        for mode in showing {
            let same = queueAfterMode(queue, mode: mode) { isFind($0) }
            #expect(same.kept == queue)
            #expect(same.dropped == 0)
            #expect(same.notice == nil)
        }
        #expect(queueModeNotice(1) == "Songs found online are off on this server, so 1 song left the queue.")
        #expect(queueModeNotice(0) == nil)
        #expect(!keepsInQueue(isFind: true, mode: .off))
        #expect(keepsInQueue(isFind: false, mode: .off))
        #expect(keepsInQueue(isFind: true, mode: .streamOnly))
    }

    @Test func onlyAnAccountWhoseAddsDownloadGetsAlbumAdds() {
        #expect(albumAddShown(.download))
        #expect(!albumAddShown(.save))
        #expect(!albumAddShown(.none))
    }

    @Test func importsFetchOnlyWhileTheServerSaves() {
        for mode in saving {
            #expect(importGetMissingShown(mode))
            #expect(importRetryShown(mode))
            #expect(importMissingNote(mode) == nil)
        }
        #expect(!importGetMissingShown(.streamOnly))
        #expect(!importRetryShown(.streamOnly))
        #expect(importMissingNote(.streamOnly) == "This server doesn't save songs found online, so missing songs play from the internet.")
        #expect(!importGetMissingShown(.off))
        #expect(!importRetryShown(.off))
        #expect(importMissingNote(.off) == "Songs found online are off on this server.")
    }

    @Test func myPlanSaysWhatTheServerDoesWithSongsFoundOnline() {
        var me = FamilyMe()
        me.abilities.addToLibrary = .request
        let can = me.abilities
        let usual = abilityLines(can)
        #expect(familyPlanLines(can, mode: .streamAndSave) == usual)
        #expect(familyPlanLines(can, mode: .unreported) == usual)
        let streamOnly = familyPlanLines(can, mode: .streamOnly)
        #expect(streamOnly.first == AbilityLine("Songs you save play from the internet. This server doesn't keep copies."))
        #expect(Array(streamOnly.dropFirst()) == Array(usual.dropFirst(4)))
        #expect(!streamOnly.contains { $0.text.hasPrefix("Copies in") || $0.text.contains("approv") || $0.text.contains("a week") || $0.text.contains("limit on requests") })
        #expect(familyPlanLines(can, mode: .off).first == AbilityLine("Songs found online are off on this server."))
        me.abilities.addToLibrary = .saveOnly
        #expect(Array(familyPlanLines(me.abilities, mode: .streamOnly).dropFirst()) == Array(abilityLines(me.abilities).dropFirst()))
    }

    @Test func settingsSongsFoundOnlineGroupFollowsTheServer() {
        #expect(librarySongsFoundOnlineGroup(.off) == FoundOnlineGroup(showsSwitch: false, note: "Songs found online are off on this server."))
        #expect(librarySongsFoundOnlineGroup(.streamOnly)
            == FoundOnlineGroup(showsSwitch: true, note: "This server plays songs found online but doesn't save them."))
        for mode in saving {
            #expect(librarySongsFoundOnlineGroup(mode) == FoundOnlineGroup(showsSwitch: true, note: nil))
        }
    }

    @Test func aHeldDiscoverySliderNamesWhatHoldsIt() {
        #expect(discoveryHelperCause(.off, choice: false) == .server)
        #expect(discoveryHelperCause(.off, choice: true) == .server)
        #expect(discoveryHelperCause(.streamOnly, choice: true) == .setting)
        #expect(discoveryHelperCause(.streamAndSave, choice: false) == nil)
        #expect(discoveryLockLine(.server) == "Songs found online are off on this server.")
        #expect(discoveryLockLine(.setting) == "Library songs only is on in Library settings. Turn it off there to choose.")
        #expect(discoveryLockLine(nil) == nil)
        let off = discoveryRowLook(60, libraryOnly: false, mode: .off, where: "Library")
        #expect(!off.choosable)
        #expect(off.value == "0% (Library)")
        #expect(off.helper == "Songs found online are off on this server.")
        #expect(discoveryRowLook(60, libraryOnly: false, mode: .streamOnly, where: "Library").choosable)
        #expect(SettingsSummaries.radio(PlayerPrefs(), mode: .off) == "Song radio from your library · Live radio")
    }

    @Test func everyAddRoutesByWhatItDoes() {
        #expect(outsideRoute(.download) == .askDownload)
        #expect(outsideRoute(.save) == .toggleSave)
        #expect(outsideRoute(.none) == .refuse)
        #expect(mayDownloadOutside(.download))
        #expect(!mayDownloadOutside(.save))
        #expect(!mayDownloadOutside(.none))
    }

    @Test func aRefusalSaysWhyInTheServersWords() {
        #expect(refusalNote(.streamOnly, .none) == "This server plays songs found online but doesn't save them.")
        #expect(refusalNote(.streamOnly, .save) == STREAM_ONLY_SAVE_NOTE)
        #expect(STREAM_ONLY_SAVE_NOTE.contains("Saved"))
        #expect(refusalNote(.off, .none) == "Songs found online are off on this server.")
        #expect(refusalNote(.streamAndSave, .save) == FAMILY_SAVES_NOTE)
        #expect(refusalNote(.unreported, .save) == FAMILY_SAVES_NOTE)
    }

    @Test func aReadThatListsNothingKeepsTheExtensionsReadBefore() {
        #expect(keepExtensions(old: ["octoOutsideMusic:2"], new: []) == ["octoOutsideMusic:2"])
        #expect(keepExtensions(old: ["octoOutsideMusic:2"], new: ["octoOutsideMusic:1"]) == ["octoOutsideMusic:1"])
        #expect(keepExtensions(old: [], new: []) == [])
    }

    @Test func comingBackReadsTheServerAtMostOnceAMinute() {
        let start = Date(timeIntervalSince1970: 1_000_000)
        var reads = ReturnReads()
        #expect(reads.due(at: start))
        #expect(reads.due(at: start), "a check alone never counts as a read")
        reads.sent(at: start)
        #expect(!reads.due(at: start.addingTimeInterval(59)))
        #expect(reads.due(at: start.addingTimeInterval(60)))
    }

    @Test func whatTheServerOffersFollowsTheMode() {
        let saves = "Offers synced lyrics and adding songs you find online to your library."
        #expect(serverOffers(lyrics: true, adds: true, mode: .streamAndSave) == saves)
        #expect(serverOffers(lyrics: true, adds: true, mode: .unreported) == saves)
        #expect(serverOffers(lyrics: true, adds: true, mode: .streamOnly) == "Offers synced lyrics. Plays songs found online. This server doesn't save them.")
        #expect(serverOffers(lyrics: false, adds: true, mode: .streamOnly) == "Plays songs found online. This server doesn't save them.")
        #expect(serverOffers(lyrics: false, adds: true, mode: .off) == "Songs found online are off on this server.")
        #expect(serverOffers(lyrics: false, adds: false, mode: .streamAndSave) == nil)
        #expect(offersOf(["songLyrics:1", "octoAcquisitions:1", "octoOutsideMusic:2"])
            == "Offers synced lyrics. Plays songs found online. This server doesn't save them.")
        #expect(offersOf(["octoAcquisitions:1", "octoOutsideMusic:3"]) == "Offers adding songs you find online to your library.")
    }

    @Test func aSongFoundOnlineIsCachedOnlyWhileTheServerSavesThem() {
        #expect(cachesFoundSongs(.streamAndSave))
        #expect(cachesFoundSongs(.unreported))
        #expect(!cachesFoundSongs(.streamOnly))
        #expect(!cachesFoundSongs(.off))
    }

    @Test func fixThisSongKeepsOnlyTheDetailsWhileNothingIsSaved() {
        #expect(songFixIssues(savesOutside: true) == FixIssue.allCases)
        #expect(songFixIssues(savesOutside: false) == [.metadata])
    }

    @Test func familyEmptyListsSayWhy() {
        #expect(familySavedEmptyLine(.streamOnly) == "Songs and albums found online that you save show here.")
        #expect(familySavedEmptyLine(.off) == "Saved songs found online are hidden while outside music is off.")
        #expect(familyRequestsEmptyLine(.streamAndSave).hasPrefix("No requests yet."))
        #expect(familyRequestsEmptyLine(.streamOnly) == "This server plays songs found online but doesn't save them.")
        #expect(familyRequestsEmptyLine(.off) == "Songs found online are off on this server.")
    }

    @Test func searchHintSaysWhatAnAddDoes() {
        #expect(searchAddHint(.download) == "Tap + to add a song to your library.")
        #expect(searchAddHint(.save) == "Tap the heart to save a song.")
        #expect(searchAddHint(.none) == nil)
    }

    @Test func emptyServerDownloadsSayWhyUnderEveryMode() {
        #expect(downloadsEmptyLine(.streamAndSave) == "Nothing downloading. Songs you add show here, with every step on the way.")
        #expect(downloadsEmptyLine(.unreported) == "Nothing downloading. Songs you add show here, with every step on the way.")
        #expect(downloadsEmptyLine(.streamOnly) == "This server plays songs found online but doesn't save them.")
        #expect(downloadsEmptyLine(.off) == "Songs found online are off on this server.")
    }

    @Test func myPlanDropsApprovingRequestsWhileNothingIsSaved() {
        var can = FamilyMe().abilities
        can.approveRequests = true
        let approves = AbilityLine("Approves the family's requests")
        #expect(familyPlanLines(can, mode: .streamAndSave).contains(approves))
        #expect(familyPlanLines(can, mode: .unreported).contains(approves))
        #expect(!familyPlanLines(can, mode: .streamOnly).contains(approves))
        #expect(!familyPlanLines(can, mode: .off).contains(approves))
    }
}
