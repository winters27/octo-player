/// How ready the app is when an App Intent that started it has waited for it, and the words a
/// play intent says when the app could not take it.
public enum AppReadiness: Sendable, Equatable {
    /// The app's parts exist.
    case ready
    /// The library was saved by a newer version of Octo: nothing is made in this run.
    case newer
    /// The phone was unlocked, and this process still cannot read its settings.
    case notReady
    /// Anything else: locked, the library still opening or failing to, or the wait cut short.
    case waiting

    public static let newerWords = "This library was saved by a newer version of Octo, so it can't be shown here. Install the newer version to see it again."
    public static let notReadyWords = "Octo can't open its library yet. Close Octo and open it again."
    public static let waitingWords = "Octo isn't ready yet. Try again in a moment."

    /// The words a play intent says in this state when there is nothing to play it with.
    public var words: String {
        switch self {
        case .newer: Self.newerWords
        case .notReady: Self.notReadyWords
        case .ready, .waiting: Self.waitingWords
        }
    }
}
