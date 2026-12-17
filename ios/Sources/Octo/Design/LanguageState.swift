import Observation
import OctoKit
import ShareInbox
import SwiftUI

/// The app's active language and resolved locale, mirroring `ThemeState`.
/// Observing `LanguageState` inside SwiftUI views causes instant live re-rendering across the
/// entire app when the user switches languages with zero restart.
@MainActor
@Observable
final class LanguageState {
    static let shared = LanguageState()

    private(set) var language: AppLanguage
    private(set) var locale: OctoLocale

    private init() {
        let stored = AppLanguage.fromCode(AppSettings.shared.player.language)
        self.language = stored
        self.locale = OctoStrings.shared.setLanguage(stored)
    }

    var resolvedSystemLocale: OctoLocale {
        OctoLocale.resolve(AppLanguage.defaultSystemLanguageTag())
    }

    func apply(_ next: AppLanguage) {
        let resolved = OctoStrings.shared.setLanguage(next)
        SharedLanguage.save(resolved, to: UserDefaults(suiteName: OctoAppGroup.name))
        if language != next { language = next }
        if locale != resolved { locale = resolved }
    }

    func syncFromSettings() {
        apply(AppLanguage.fromCode(AppSettings.shared.player.language))
    }

    func t(_ key: String, _ args: [String: String] = [:]) -> String {
        _ = locale
        return OctoStrings.shared.forLocale(locale).get(key, args)
    }

    func p(_ key: String, count: Int, _ args: [String: String] = [:]) -> String {
        _ = locale
        return OctoStrings.shared.forLocale(locale).plural(key, count: count, args)
    }

    func choiceLabel(_ option: AppLanguage) -> String {
        _ = locale
        return OctoStrings.shared.forLocale(locale).choiceLabel(option, resolvedSystemLocale: resolvedSystemLocale)
    }
}

/// Keeps `LanguageState` synced with `AppSettings.shared.player.language` and iOS system locale
/// changes, and injects it into the SwiftUI environment once at the root.
struct KeepLanguage: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @State private var settings = AppSettings.shared
    @State private var language = LanguageState.shared

    func body(content: Content) -> some View {
        content
            .environment(language)
            .onChange(of: settings.player.language, initial: true) { _, code in
                language.apply(AppLanguage.fromCode(code))
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    language.syncFromSettings()
                }
            }
            .onReceive(NotificationCenter.default.publisher(for: NSLocale.currentLocaleDidChangeNotification)) { _ in
                language.syncFromSettings()
            }
    }
}

extension View {
    func keepsLanguage() -> some View { modifier(KeepLanguage()) }
}
