import Foundation
import Testing
@testable import OctoKit

@Suite struct SettingsRowLooksTests {
    @Test func theCurveRowSaysWhyItCannotBeChosenAndWhichSwitchFreesIt() {
        let smart = curveRowLook(.linear, smartTransitions: true)
        #expect(!smart.choosable)
        #expect(smart.value == smartCurveValue)
        // The reason names the switch by the title it has on the page.
        #expect(smart.helper.contains("Turn off Smart transitions"))
        #expect(!smart.helper.contains("Automix"))
        #expect(smart.helper == "Smart transitions picks the curve for each blend. Turn off Smart transitions, just below, to choose one.")
        #expect(curveRowLook(.linear, smartTransitions: false) == RowLook(choosable: true, value: "Linear", helper: FadeCurve.linear.detail))
    }

    @Test func discoveryShowsThePercentAndWhatItMeans() {
        #expect(discoveryRowLook(0, libraryOnly: false, mode: .streamAndSave, where: "Library") ==
            RowLook(choosable: true, value: "0% (Library)", helper: discoveryRatioCopy(0)))
        #expect(discoveryRowLook(50, libraryOnly: false, mode: .streamAndSave, where: "Library") ==
            RowLook(choosable: true, value: "50% (Balanced)", helper: discoveryRatioCopy(50)))
        #expect(discoveryRowLook(75, libraryOnly: false, mode: .streamAndSave, where: "Library") ==
            RowLook(choosable: true, value: "75% (Discovery)", helper: discoveryRatioCopy(75)))
        #expect(discoveryRowLook(100, libraryOnly: false, mode: .streamAndSave, where: "Library") ==
            RowLook(choosable: true, value: "100% (All New)", helper: discoveryRatioCopy(100)))
        #expect(discoveryRowLook(60, libraryOnly: false, mode: .streamAndSave, where: "Library") ==
            RowLook(choosable: true, value: "60%", helper: discoveryRatioCopy(60)))
    }

    @Test func libraryOnlyTakesDiscoveryOverAndSaysWhereToTurnItOff() {
        let look = discoveryRowLook(60, libraryOnly: true, mode: .streamAndSave, where: "Library")
        #expect(!look.choosable)
        #expect(look.value == "0% (Library)")
        #expect(look.helper.hasPrefix("\(LibraryOnlyWords.setting) is on in Library"))
        #expect(look.helper.hasSuffix("Turn it off there to choose."))
    }

    @Test func radioHasASongRadioPartAndALiveRadioPart() {
        let radio = SettingsIndex.all.filter { $0.page == .radio }
        #expect(radio.map(\.title) == ["Discovery", "Adventure", "Artist variety", "Favorites more often", "Find stations near you",
                                       "Stations on your server"])
        #expect(radio.prefix(4).allSatisfy { $0.section == RadioWords.songRadio })
        #expect(radio.suffix(2).allSatisfy { $0.section == RadioWords.liveRadio })
        #expect(SettingsPage.radio.title == "Radio")
        #expect(SettingsPage.allCases.firstIndex(of: .radio) == SettingsPage.allCases.firstIndex(of: .sound)! + 1)
        #expect(!SettingsIndex.all.contains { $0.page == .playback && $0.keywords.contains("song radio") })
    }

    @Test func searchFindsBothPartsOfRadio() {
        let found = searchSettings("live radio").map(\.id)
        #expect(found.contains("live_radio_near"))
        #expect(found.contains("radio_stations"))
        #expect(searchSettings("song radio").map(\.id).contains("radio_discovery"))
        #expect(searchSettings("near me").first?.id == "live_radio_near")
        #expect(searchSettings("accent").first?.id == "accent_color")
        #expect(searchSettings("glass").first?.id == "accent_glass")
        #expect(searchSettings("colour").map(\.id).contains("accent_color"))
    }

    @Test func theRadioLineSaysHowSongRadioIsTuned() {
        var prefs = PlayerPrefs()
        #expect(SettingsSummaries.radio(prefs, mode: .streamAndSave) == "Song radio balanced (50%) · Live radio")
        prefs.radioDiscoveryPercent = 75
        #expect(SettingsSummaries.radio(prefs, mode: .streamAndSave) == "Song radio discovery (75%) · Live radio")
        prefs.radioDiscoveryPercent = 65
        #expect(SettingsSummaries.radio(prefs, mode: .streamAndSave) == "Song radio 65% new · Live radio")
        prefs.libraryOnlyChoice = true
        #expect(SettingsSummaries.radio(prefs, mode: .streamAndSave) == "Song radio from your library · Live radio")
    }

    @Test func noLongDashesOrBritishSpellingInTheNewWords() {
        let words = [smartPicksTheCurve, smartCurveValue, RadioWords.songRadioAbout, RadioWords.liveRadioAbout, RadioWords.findNearHelp,
                     RadioWords.stationsHelp, RadioWords.stationsSignedOut, RadioWords.stationsNotAdmin, GlassTintWords.help,
                     GlassTintWords.same] + AccentChoice.allCases.map(\.help)
        for text in words {
            #expect(!text.contains("\u{2014}") && !text.contains("\u{2013}"), "\(text)")
            for british in ["colour", "centre", "grey", "favourite"] { #expect(!text.lowercased().contains(british), "\(text)") }
        }
    }
}
