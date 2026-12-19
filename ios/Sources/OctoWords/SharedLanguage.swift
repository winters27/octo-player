import Foundation

/// The app's resolved language, kept in the app group so the share extension speaks it too.
public enum SharedLanguage {
    public static let key = "octo.language"

    public static func save(_ locale: OctoLocale, to defaults: UserDefaults?) {
        guard let defaults, defaults.string(forKey: key) != locale.code else { return }
        defaults.set(locale.code, forKey: key)
    }

    public static func read(from defaults: UserDefaults?) -> OctoLocale {
        defaults?.string(forKey: key).flatMap(OctoLocale.init(rawValue:)) ?? .en
    }
}
