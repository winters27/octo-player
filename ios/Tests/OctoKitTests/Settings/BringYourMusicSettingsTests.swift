import Foundation
import Testing
@testable import OctoKit

/// Settings name the page Bring your music in every language, and people who type the old word
/// or the service still find it.
@Suite struct BringYourMusicSettingsTests {
    @Test func theRowIsCalledBringYourMusic() {
        #expect(OctoStrings.shared.forLocale(.en).get("action.import") == "Bring your music")
        #expect(OctoStrings.shared.forLocale(.ru).get("action.import") == "Перенос музыки")
        #expect(OctoStrings.shared.forLocale(.en).get("imports.bring_button") == "Bring my music")
        #expect(OctoStrings.shared.forLocale(.ru).get("imports.bring_button") == "Перенести музыку")
    }

    @Test func oldWordsAndServicesStillFindIt() {
        for typed in ["import", "bring your music", "tunemymusic", "apple music", "yandex", "перенос", "импорт"] {
            #expect(searchSettings(typed).contains { $0.id == "import" }, "\(typed)")
        }
    }
}
