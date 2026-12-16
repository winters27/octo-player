import Foundation

/// When Favorites offers Siri's "Play my Liked songs in Octo": once Liked songs were started by
/// hand `playsBeforeShowing` times, and never again once the tip was closed.
public final class LikedSongsSiriTip {
    public static let playsKey = "siri_tip_liked_plays"
    public static let dismissedKey = "siri_tip_liked_dismissed"
    public static let playsBeforeShowing = 3

    private let defaults: UserDefaults

    public init(defaults: UserDefaults) {
        self.defaults = defaults
    }

    public var manualPlays: Int { defaults.integer(forKey: Self.playsKey) }
    public var dismissed: Bool { defaults.bool(forKey: Self.dismissedKey) }

    public var shows: Bool { Self.shows(manualPlays: manualPlays, dismissed: dismissed) }

    public static func shows(manualPlays: Int, dismissed: Bool) -> Bool {
        !dismissed && manualPlays >= playsBeforeShowing
    }

    /// Counts one start of Liked songs from Favorites. Counting stops once the tip shows or was closed.
    public func noteManualPlay() {
        guard !dismissed, manualPlays < Self.playsBeforeShowing else { return }
        defaults.set(manualPlays + 1, forKey: Self.playsKey)
    }

    public func dismiss() {
        defaults.set(true, forKey: Self.dismissedKey)
    }
}
