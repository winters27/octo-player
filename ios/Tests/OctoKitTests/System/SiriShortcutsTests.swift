import Foundation
import Testing
@testable import OctoKit

@Suite struct SiriShortcutsTests {
    // MARK: - A name that fits several things

    @Test func twoScoresWithinTheMarginAreAmbiguous() {
        #expect(ShortcutEntityMatcher.isAmbiguous(topScore: 925, runnerUpScore: 925))
        #expect(ShortcutEntityMatcher.isAmbiguous(topScore: 925, runnerUpScore: 875))
        #expect(!ShortcutEntityMatcher.isAmbiguous(topScore: 925, runnerUpScore: 874))
        #expect(!ShortcutEntityMatcher.isAmbiguous(topScore: 925, runnerUpScore: nil))
    }

    @Test func believeAloneStillPlaysButSaysWhichOne() throws {
        let albums = [
            ShortcutAlbumCandidate(id: "lib:cher", title: "Believe", artist: "Cher", inLibrary: true),
            ShortcutAlbumCandidate(id: "lib:bieber", title: "Believe", artist: "Justin Bieber", inLibrary: true),
            ShortcutAlbumCandidate(id: "lib:other", title: "Discovery", artist: "Daft Punk", inLibrary: true),
        ]
        let titleOnly = try #require(ShortcutEntityMatcher.matchAlbum(albums, title: "Believe"))
        #expect(titleOnly.candidate.id == "lib:cher")
        #expect(titleOnly.isAmbiguous)
        #expect(ShortcutEntityMatcher.bestAlbum(albums, title: "Believe")?.id == titleOnly.candidate.id)

        let withArtist = try #require(ShortcutEntityMatcher.matchAlbum(albums, title: "Believe", artist: "Justin Bieber"))
        #expect(withArtist.candidate.id == "lib:bieber")
        #expect(!withArtist.isAmbiguous)
    }

    @Test func aLibraryAlbumAndADifferentOnlineOneOfTheSameTitleAreAmbiguous() throws {
        let albums = [
            ShortcutAlbumCandidate(id: "online-album:x", title: "Believe", artist: "Cher", inLibrary: false, isOnline: true),
            ShortcutAlbumCandidate(id: "lib:bieber", title: "Believe", artist: "Justin Bieber", inLibrary: true),
        ]
        let match = try #require(ShortcutEntityMatcher.matchAlbum(albums, title: "Believe"))
        #expect(match.candidate.id == "lib:bieber")
        #expect(match.isAmbiguous)
    }

    @Test func anExactTitleAgainstAPrefixIsNotAmbiguous() throws {
        let albums = [
            ShortcutAlbumCandidate(id: "lib:views", title: "Views", artist: "Drake", inLibrary: true),
            ShortcutAlbumCandidate(id: "lib:views-deluxe", title: "Views from the 6", artist: "Drake", inLibrary: true),
        ]
        let match = try #require(ShortcutEntityMatcher.matchAlbum(albums, title: "Views"))
        #expect(match.candidate.id == "lib:views")
        #expect(!match.isAmbiguous)
    }

    @Test func theConfidenceFloorStillRefusesAWrongArtist() {
        let wrongOnly = [ShortcutAlbumCandidate(id: "lib:wrong", title: "Believe", artist: "Other Band", inLibrary: true)]
        #expect(ShortcutEntityMatcher.matchAlbum(wrongOnly, title: "Believe", artist: "Cher") == nil)
    }

    @Test func artistsMatchedTheSameWayAreAmbiguous() throws {
        let artists = [
            ShortcutArtistCandidate(id: "ar:mayer", name: "John Mayer", songCount: 80),
            ShortcutArtistCandidate(id: "ar:legend", name: "John Legend", songCount: 40),
        ]
        let prefix = try #require(ShortcutEntityMatcher.matchArtist(artists, name: "John"))
        #expect(prefix.candidate.id == "ar:mayer")
        #expect(prefix.isAmbiguous)
        let exact = try #require(ShortcutEntityMatcher.matchArtist(artists, name: "john legend"))
        #expect(exact.candidate.id == "ar:legend")
        #expect(!exact.isAmbiguous)
    }

    @Test func playlistsKeepTheirOrderAndSayWhenTwoFit() throws {
        let lists = [
            ShortcutPlaylistCandidate(id: "pl:mix", name: "Gym Mix"),
            ShortcutPlaylistCandidate(id: "pl:hits", name: "Gym Hits"),
            ShortcutPlaylistCandidate(id: "pl:road", name: "Road-Trip!"),
            ShortcutPlaylistCandidate(id: "pl:road-mix", name: "Road Trip Mix"),
        ]
        let gym = try #require(ShortcutEntityMatcher.matchPlaylist(lists, name: "Gym"))
        #expect(gym.candidate.id == "pl:mix")
        #expect(gym.isAmbiguous)
        let road = try #require(ShortcutEntityMatcher.matchPlaylist(lists, name: "road trip"))
        #expect(road.candidate.id == "pl:road")
        #expect(!road.isAmbiguous)
        #expect(ShortcutEntityMatcher.matchPlaylist(lists, name: "Missing") == nil)
    }

    // MARK: - The words said back

    @Test func anAmbiguousAlbumIsNamedWithItsArtistAndAHint() {
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        let kind = ShortcutWords.CollectionKind.album(artist: "Cher")
        #expect(ShortcutWords.collectionDialog(.play, name: "Believe", kind: kind, ambiguous: true, strings: en)
            == "Playing \"Believe\" by Cher. To play a different one, say the artist too.")
        #expect(ShortcutWords.collectionDialog(.play, name: "Believe", kind: kind, ambiguous: false, strings: en) == "Playing \"Believe\".")
        #expect(ShortcutWords.collectionDialog(.play, name: "Believe", kind: kind, ambiguous: true, strings: ru)
            == "Играет «Believe» (Cher). Чтобы включить другой, назовите и исполнителя.")
        #expect(ShortcutWords.collectionDialog(.shuffle, name: "Gym Mix", kind: .playlist, ambiguous: true, strings: en)
            == "Shuffling \"Gym Mix\". To play a different one, say its full name.")
        #expect(ShortcutWords.collectionDialog(.playNext, name: "Drake", kind: .artist, ambiguous: false, strings: en)
            == "Queued \"Drake\" to play next.")
    }

    @Test func addingASongSaysWhatHappenedInEitherLanguage() {
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        #expect(ShortcutWords.addDialog(.downloaded, songTitle: "One More Time", playlist: .added("Party", offline: true), strings: en)
            == "Downloaded \"One More Time\" to your library. Added it to \"Party\" on this device. It will sync when online.")
        #expect(ShortcutWords.addDialog(.alreadyInLibrary, songTitle: nil, playlist: .none, strings: en)
            == "The song is already in your library.")
        #expect(ShortcutWords.addDialog(.requested, songTitle: "Hello", playlist: .alreadyIn("Mix"), strings: ru)
            == "«Hello»: запрошено для медиатеки. Он уже есть в «Mix».")
        #expect(ShortcutWords.createdPlaylistDialog(name: "Gym", songCount: 3, offline: false, skippedCount: 2, skippedNote: nil, strings: ru)
            == "Плейлист «Gym» создан: 3 песни. 2 трека пропущено.")
        #expect(ShortcutWords.createdPlaylistDialog(name: "Gym", songCount: 1, offline: false, skippedCount: 0, skippedNote: nil, strings: en)
            == "Created playlist \"Gym\" with 1 song.")
    }

    @Test func theSleepTimerReplySaysWhenInTheAppsLanguage() {
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        #expect(ShortcutWords.sleepWhen(.counting(remainingMs: 30 * 60_000), strings: en) == "30 minutes left")
        #expect(ShortcutWords.sleepWhen(.counting(remainingMs: 30 * 60_000), strings: ru) == "через 30 минут")
        #expect(ShortcutWords.sleepWhen(.counting(remainingMs: 61_000), strings: ru) == "через 2 минуты")
        #expect(ShortcutWords.sleepWhen(.songs(left: 5), strings: ru) == "после 5 треков")
        #expect(ShortcutWords.sleepWhen(.endOfSong, strings: en) == "at the end of this song")
        #expect(ru.get("siri.sleep_set", ["summary": ShortcutWords.sleepWhen(.counting(remainingMs: 60_000), strings: ru)])
            == "Таймер сна: через 1 минуту.")
    }

    @Test func everySiriReplyKeyHasRealRussian() {
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        let keys = en.stringKeys.filter { $0.hasPrefix("siri.") }
        #expect(keys.count > 100)
        let sameOnPurpose: Set<String> = ["siri.settings_group"]
        for key in keys {
            let russian = ru.rawString(key)
            #expect(russian != nil, "\(key)")
            if !sameOnPurpose.contains(key) {
                #expect(russian != en.rawString(key), "\(key) is a copy of the English")
            }
        }
    }

    // MARK: - The Liked songs tip

    private func withStore(_ body: (UserDefaults) -> Void) {
        let name = "octo.test.siri-tip.\(UUID().uuidString)"
        guard let defaults = UserDefaults(suiteName: name) else {
            Issue.record("no store")
            return
        }
        body(defaults)
        defaults.removePersistentDomain(forName: name)
    }

    @Test func theTipShowsAfterTheThirdPlayByHand() {
        withStore { defaults in
            let tip = LikedSongsSiriTip(defaults: defaults)
            #expect(!tip.shows)
            tip.noteManualPlay()
            tip.noteManualPlay()
            #expect(!tip.shows)
            tip.noteManualPlay()
            #expect(tip.shows)
            #expect(LikedSongsSiriTip(defaults: defaults).shows, "kept across launches")
        }
    }

    @Test func closingTheTipIsForGood() {
        withStore { defaults in
            let tip = LikedSongsSiriTip(defaults: defaults)
            for _ in 0..<3 { tip.noteManualPlay() }
            tip.dismiss()
            #expect(!tip.shows)
            for _ in 0..<10 { tip.noteManualPlay() }
            #expect(!tip.shows)
            #expect(!LikedSongsSiriTip(defaults: defaults).shows)
            #expect(tip.manualPlays == LikedSongsSiriTip.playsBeforeShowing, "counting stops once it showed")
        }
    }

    // MARK: - Wiring

    @Test func destructiveActionsAskFirstWhenTheSourceIsUnsure() throws {
        let intents = try SourceText.read("Octo/System/ShortcutIntents.swift")
        let clear = try SourceText.slice(intents, from: "struct ClearQueueIntent", to: "OctoIntentHost.clearQueue(")
        let gate = try SourceText.slice(clear, from: "if scope == .all {", to: "}")
        #expect(gate.contains("requestConfirmation("))
        #expect(gate.contains("conditions: .lowConfidenceSource"))
        #expect(gate.contains("siri.confirm_clear_queue"))

        let remove = try SourceText.slice(intents, from: "struct RemoveSongFromPlaylistIntent", to: "OctoIntentHost.removeSongFromPlaylist(")
        let perform = try SourceText.slice(remove, from: "func perform()", to: "OctoIntentHost.removeSongFromPlaylist(")
        #expect(perform.contains("requestConfirmation("))
        #expect(perform.contains("conditions: .lowConfidenceSource"))
        #expect(perform.contains("destructive(accept:"))
    }

    @Test func siriAndShortcutsIsFoundInSettings() throws {
        let entry = SettingsIndex.siriShortcuts
        #expect(entry.page == .playback)
        #expect(SettingsIndex.all.contains(entry))
        #expect(OctoStrings.shared.forLocale(.en).get("siri.settings_title") == "Siri and Shortcuts")
        #expect(OctoStrings.shared.forLocale(.ru).get("siri.settings_title") == "Siri и Быстрые команды")
        for words in ["siri", "shortcuts", "voice", "hey siri", "сири", "быстрые команды"] {
            #expect(searchSettings(words).contains(entry), "\(words)")
        }
        let playback = try SourceText.read("Octo/Settings/PlaybackSettingsPage.swift")
        #expect(playback.contains("LinkRow(SettingsIndex.siriShortcuts"))
        let page = try SourceText.read("Octo/Settings/SiriShortcutsPage.swift")
        #expect(page.contains("ShortcutsLink()"))
        let favorites = try SourceText.read("Octo/Screens/LibraryView.swift")
        #expect(favorites.contains("LikedSongsSiriTipRow()"))
        #expect(favorites.components(separatedBy: "LikedSongsSiriTipRow.notePlayed()").count - 1 == 3)
    }

    // MARK: - Russian App Shortcut phrases

    private static func xcodeSupport() throws -> URL {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while dir.path != "/" && !dir.path.isEmpty {
            let candidate = dir.appendingPathComponent("XcodeSupport")
            if FileManager.default.fileExists(atPath: candidate.appendingPathComponent("AppShortcuts.xcstrings").path) { return candidate }
            dir = dir.deletingLastPathComponent()
        }
        throw SourceText.Missing(what: "XcodeSupport/AppShortcuts.xcstrings")
    }

    /// Each phrase of OctoShortcuts.swift in the form App Intents keys it by.
    private static func sourcePhrases() throws -> [String] {
        let provider = try SourceText.read("Octo/System/OctoShortcuts.swift")
        let pattern = try NSRegularExpression(pattern: #""([^"\n]*\\\(\.applicationName\)[^"\n]*)""#)
        let range = NSRange(provider.startIndex..., in: provider)
        return pattern.matches(in: provider, range: range).compactMap { match in
            Range(match.range(at: 1), in: provider).map {
                String(provider[$0])
                    .replacingOccurrences(of: "\\(\\.$item)", with: "${item}")
                    .replacingOccurrences(of: "\\(.applicationName)", with: "${applicationName}")
            }
        }
    }

    private static func russianPhrases() throws -> [String: String] {
        let data = try Data(contentsOf: xcodeSupport().appendingPathComponent("AppShortcuts.xcstrings"))
        let root = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        let strings = try #require(root["strings"] as? [String: Any])
        var russian: [String: String] = [:]
        for (key, value) in strings {
            let unit = ((value as? [String: Any])?["localizations"] as? [String: Any])?["ru"] as? [String: Any]
            if let text = (unit?["stringUnit"] as? [String: Any])?["value"] as? String { russian[key] = text }
        }
        return russian
    }

    @Test func everyAppShortcutPhraseHasARussianOne() throws {
        let phrases = try Self.sourcePhrases()
        #expect(phrases.count == 19)
        let russian = try Self.russianPhrases()
        #expect(Set(russian.keys) == Set(phrases), "the catalog and OctoShortcuts.swift must list the same phrases")
        for phrase in phrases {
            let translated = try #require(russian[phrase], "\(phrase)")
            #expect(translated != phrase)
            #expect(translated.contains("${applicationName}"), "\(phrase)")
            #expect(translated.contains("${item}") == phrase.contains("${item}"), "\(phrase)")
            #expect(!translated.contains("\u{2014}") && !translated.contains("\u{2013}"))
        }
    }

    @Test func theExamplesInSettingsAreTheRealPhrases() throws {
        let russian = try Self.russianPhrases()
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        let pairs = [
            ("siri.phrase_liked", "Play my Liked songs in ${applicationName}"),
            ("siri.phrase_radio", "Start radio from ${item} in ${applicationName}"),
            ("siri.phrase_sleep", "Set a sleep timer in ${applicationName}"),
        ]
        func spoken(_ text: String) -> String {
            text.replacingOccurrences(of: "{artist}", with: "${item}").replacingOccurrences(of: "Octo", with: "${applicationName}")
        }
        for (key, phrase) in pairs {
            #expect(spoken(en.get(key)) == phrase, "\(key)")
            #expect(spoken(ru.get(key)) == russian[phrase], "\(key)")
        }
    }
}
