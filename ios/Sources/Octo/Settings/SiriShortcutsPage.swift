import AppIntents
import _AppIntents_SwiftUI
import Intents
import OctoKit
import SwiftUI

/// Siri and Shortcuts: a few things to say to Siri, in the language Siri speaks, with the artist
/// you have the most songs by in the radio one, and the way into every Octo action in Shortcuts.
struct SiriShortcutsPage: View {
    @State private var topArtist: String?
    @Environment(\.octoPalette) private var palette

    var body: some View {
        let strings = OctoStrings.shared.forLocale(Self.siriLocale())
        SettingsPageFrame(title: SettingsIndex.siriShortcuts.title) {
            SettingsGroup(title: OctoStrings.t("siri.try_saying"), icon: SettingsIcon.voice, footer: OctoStrings.t("siri.page_intro")) {
                PhraseRow(text: AttributedString(strings.get("siri.quoted", ["name": strings.get("siri.phrase_liked")])))
                PhraseRow(text: radioPhrase(strings))
                PhraseRow(text: AttributedString(strings.get("siri.quoted", ["name": strings.get("siri.phrase_sleep")])))
            }
            SettingsGroup(footer: OctoStrings.t("siri.shortcuts_footer")) {
                RowFrame {
                    ShortcutsLink()
                        .shortcutsLinkStyle(.automatic)
                        .frame(maxWidth: .infinity)
                }
            }
        }
        .task { topArtist = await Self.artistWithMostSongs() }
    }

    /// "Start radio from Drake in Octo", the artist in the accent; before the library is read, the
    /// slot says what goes there.
    private func radioPhrase(_ strings: OctoCatalog) -> AttributedString {
        let quoted = strings.get("siri.quoted", ["name": strings.get("siri.phrase_radio")])
        let parts = quoted.components(separatedBy: "{artist}")
        var name = AttributedString(topArtist ?? strings.get("siri.phrase_artist_slot"))
        name.foregroundColor = palette.color(.accent)
        guard parts.count == 2 else { return AttributedString(quoted) }
        return AttributedString(parts[0]) + name + AttributedString(parts[1])
    }

    /// The catalog Siri's own language reads from: Russian for a Russian Siri, else English.
    private static func siriLocale() -> OctoLocale {
        INPreferences.siriLanguageCode().lowercased().hasPrefix("ru") ? .ru : .en
    }

    @MainActor
    private static func artistWithMostSongs() async -> String? {
        guard let library = SystemActions.shared?.player.data?.library else { return nil }
        return await library.artists().max { $0.songCount < $1.songCount }?.name
    }
}

/// One thing to say, in quotes.
private struct PhraseRow: View {
    let text: AttributedString

    var body: some View {
        RowFrame {
            Image(systemName: SettingsIcon.voice)
                .font(.system(size: 14, weight: .semibold))
                .frame(width: 20, height: 20)
                .foregroundStyle(OctoColor.textMuted)
                .accessibilityHidden(true)
            Text(text)
                .font(.octoBody)
                .foregroundStyle(OctoColor.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
