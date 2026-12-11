import OctoKit
import SwiftUI

/// Radio, in two parts that say which is which: song radio, which Octo mixes from your music when a
/// radio is started from a song, album or artist (and for Autoplay), and live radio, the stations
/// on the air.
struct RadioSettingsPage: View {
    var highlight: String?
    @Environment(Session.self) private var session
    @Environment(Player.self) private var player
    @State private var settings = AppSettings.shared

    var body: some View {
        let prefs = settings.player
        let discovery = discoveryRowLook(prefs.radioDiscoveryPercent, libraryOnly: prefs.libraryOnlyChoice, mode: session.outsideMusic,
                                         where: "\(SettingsPage.library.title) settings")
        let conflict = settingsDiscoveryConflict(
            globalDefaultPercent: prefs.radioDiscoveryPercent,
            activeSession: player.activeRadio,
            libraryOnly: prefs.libraryOnly(session.outsideMusic))
        SettingsPageFrame(title: SettingsPage.radio.title, highlight: highlight) {
            SettingsGroup(title: RadioWords.songRadio, footer: RadioWords.songRadioAbout) {
                RowFrame(entry: SettingsIndex.radioDiscovery) {
                    VStack(alignment: .leading, spacing: 10) {
                        DiscoverySliderControl(
                            title: SettingsIndex.radioDiscovery.title,
                            percent: prefs.radioDiscoveryPercent,
                            enabled: discovery.choosable,
                            helperOverride: discovery.choosable ? nil : discovery.helper
                        ) { newPercent in
                            settings.setRadioDiscoveryPercent(newPercent)
                        }
                        if let conflict {
                            HStack(spacing: 8) {
                                Text(conflict.message)
                                    .font(.octoCaption)
                                    .foregroundStyle(OctoColor.textSecondary)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                Button("Apply now") {
                                    player.applyGlobalRadioDefaultNow()
                                }
                                .font(.octoCaption.weight(.semibold))
                                .foregroundStyle(OctoColor.accent)
                                .buttonStyle(.plain)
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 8)
                            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(OctoColor.accent.opacity(0.10)))
                        }
                    }
                }
                ChoiceRow(SettingsIndex.radioAdventure, value: prefs.radioAdventure.label, helper: prefs.radioAdventure.detail,
                          question: SettingsQuestion(
                              SettingsIndex.radioAdventure.title, RadioAdventure.allCases, current: prefs.radioAdventure,
                              answer: { SettingsAnswer($0.label, $0.detail) }, pick: settings.setRadioAdventure))
                ChoiceRow(SettingsIndex.radioVariety, value: prefs.radioVariety.label, helper: prefs.radioVariety.detail,
                          question: SettingsQuestion(
                              SettingsIndex.radioVariety.title, RadioVariety.allCases, current: prefs.radioVariety,
                              answer: { SettingsAnswer($0.label, $0.detail) }, pick: settings.setRadioVariety))
                ToggleRow(SettingsIndex.radioFavorites, isOn: prefs.radioFavorites, helper: RadioWords.favoritesHelp,
                          onChange: settings.setRadioFavorites)
            }
            SettingsGroup(title: RadioWords.liveRadio, footer: RadioWords.liveRadioAbout) {
                LinkRow(SettingsIndex.liveRadioNear, helper: RadioWords.findNearHelp, to: Route.liveRadioNear)
                if session.client != nil {
                    LinkRow(SettingsIndex.radioStations, helper: RadioWords.stationsHelp, to: AccountRoute.radioStations)
                } else {
                    ActionRow(SettingsIndex.radioStations, helper: RadioWords.stationsSignedOut, enabled: false) {}
                }
            }
        }
    }
}
